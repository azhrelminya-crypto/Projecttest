package com.example.security

import android.util.Log
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

internal object ProvisioningDiagnostics {
    private const val TAG = "SupervisionDiag"

    fun logEvent(
        correlationId: String,
        eventCode: String,
        exception: Throwable? = null,
        errorCode: String? = null,
        sanitizedReason: String? = null
    ) {
        val ts = System.currentTimeMillis()
        val exName = exception?.javaClass?.simpleName ?: "None"
        val code = errorCode ?: "None"
        val reason = sanitizedReason ?: "None"
        try {
            Log.i(TAG, "CORR=$correlationId | EVENT=$eventCode | TS=$ts | EX=$exName | CODE=$code | REASON=$reason")
        } catch (_: Exception) {
            // Ensure logging failure never interrupts execution
        }
    }
}

data class ProvisionSupervisorParams(
    val employeeId: String,
    val fullName: String,
    val administrationId: String,
    val initialPassword: String,
    val specialization: String? = null,
    val phone: String? = null,
    val role: UserRole = UserRole.SUPERVISOR
)

enum class AuthCleanupStatus {
    NOT_NEEDED,
    SUCCEEDED,
    FAILED_ORPHAN_POSSIBLE,
    UNRESOLVED_AMBIGUOUS_WRITE,
    UNABLE_TO_ROLLBACK_MISSING_TOKEN
}

sealed interface ProvisionSupervisorResult {
    data class Success(val user: User) : ProvisionSupervisorResult
    data class Failure(
        val message: String,
        val errorReason: String? = null,
        val correlationId: String? = null,
        val cleanupStatus: AuthCleanupStatus = AuthCleanupStatus.NOT_NEEDED
    ) : ProvisionSupervisorResult
}

interface AuthAccountCreator {
    suspend fun createAccount(email: String, password: String): Result<AccountCreationResult>
    suspend fun deleteAccount(idToken: String): Result<Unit>

    suspend fun createAccount(
        email: String,
        password: String,
        correlationId: String
    ): Result<AccountCreationResult> = createAccount(email, password)

    suspend fun deleteAccount(
        idToken: String,
        correlationId: String
    ): Result<Unit> = deleteAccount(idToken)
}

data class AccountCreationResult(
    val uid: String,
    val idToken: String
)

internal data class TargetProfileReadOutcome(
    val exists: Boolean,
    val fieldStatus: String? = null,
    val uid: String? = null
)

internal interface SupervisorProfileRemoteGateway {
    suspend fun readTargetProfile(employeeId: String): TargetProfileReadOutcome
    suspend fun writeTargetProfile(employeeId: String, payload: Map<String, Any>)
}

private class FirestoreSupervisorProfileGateway(
    private val firestore: FirebaseFirestore
) : SupervisorProfileRemoteGateway {
    override suspend fun readTargetProfile(employeeId: String): TargetProfileReadOutcome {
        val existingDoc = firestore.collection("users")
            .document(employeeId)
            .get(Source.SERVER)
            .await()
        if (!existingDoc.exists()) {
            return TargetProfileReadOutcome(exists = false)
        }
        val fieldStatus = listOf(
            "employeeId" to existingDoc.contains("employeeId"),
            "uid" to existingDoc.contains("uid"),
            "role" to existingDoc.contains("role"),
            "administrationId" to existingDoc.contains("administrationId"),
            "internalEmail" to existingDoc.contains("internalEmail"),
            "createdAt" to existingDoc.contains("createdAt"),
            "isActive" to existingDoc.contains("isActive"),
            "isApproved" to existingDoc.contains("isApproved")
        ).joinToString { "${it.first}=${it.second}" }
        return TargetProfileReadOutcome(
            exists = true,
            fieldStatus = fieldStatus,
            uid = existingDoc.getString("uid")
        )
    }

    override suspend fun writeTargetProfile(employeeId: String, payload: Map<String, Any>) {
        firestore.collection("users").document(employeeId).set(payload).await()
    }
}

class RestAuthAccountCreator(
    private val apiKey: String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) : AuthAccountCreator {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> =
        createAccount(email, password, UUID.randomUUID().toString().take(8))

    override suspend fun createAccount(
        email: String,
        password: String,
        correlationId: String
    ): Result<AccountCreationResult> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(IllegalStateException("مفتاح واجهة برمجة التطبيقات (API Key) غير مهيأ."))
        }

        val url = "https://identitytoolkit.googleapis.com/v1/accounts:signUp?key=$apiKey"
        val payload = JSONObject().apply {
            put("email", email)
            put("password", password)
            put("returnSecureToken", true)
        }.toString()

        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        val call = client.newCall(request)
        val cancelRequested = AtomicBoolean(false)
        val completed = AtomicBoolean(false)
        val cleanupTriggered = AtomicBoolean(false)
        val createdAccount = AtomicReference<AccountCreationResult?>(null)
        val cleanupCompletion = CompletableDeferred<Result<Unit>>()

        // Non-blocking cleanup enqueue: safe to invoke directly from OkHttp callback threads (no runBlocking).
        fun triggerNonBlockingCleanup(account: AccountCreationResult, reason: String) {
            if (!cleanupTriggered.compareAndSet(false, true)) return
            ProvisioningDiagnostics.logEvent(
                correlationId = correlationId,
                eventCode = "AUTH_ROLLBACK_STARTED",
                sanitizedReason = reason
            )
            if (account.idToken.isBlank()) {
                val err = IllegalStateException("تعذر حذف حساب المصادقة: رمز التوثيق (idToken) مفقود.")
                ProvisioningDiagnostics.logEvent(
                    correlationId = correlationId,
                    eventCode = "AUTH_ROLLBACK_FAILED",
                    exception = err,
                    errorCode = "MISSING_ID_TOKEN",
                    sanitizedReason = reason
                )
                cleanupCompletion.complete(Result.failure(err))
                return
            }
            try {
                val deleteUrl = "https://identitytoolkit.googleapis.com/v1/accounts:delete?key=$apiKey"
                val deletePayload = JSONObject().apply {
                    put("idToken", account.idToken)
                }.toString()
                val deleteRequest = Request.Builder()
                    .url(deleteUrl)
                    .post(deletePayload.toRequestBody(jsonMediaType))
                    .build()
                client.newCall(deleteRequest).enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        ProvisioningDiagnostics.logEvent(
                            correlationId = correlationId,
                            eventCode = "AUTH_ROLLBACK_FAILED",
                            exception = e,
                            errorCode = "NETWORK_IO_ERROR",
                            sanitizedReason = e.message?.take(120) ?: "cancelled_signup_cleanup_failed"
                        )
                        cleanupCompletion.complete(Result.failure(e))
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            if (res.isSuccessful) {
                                ProvisioningDiagnostics.logEvent(
                                    correlationId = correlationId,
                                    eventCode = "AUTH_ROLLBACK_SUCCEEDED",
                                    sanitizedReason = reason
                                )
                                cleanupCompletion.complete(Result.success(Unit))
                            } else {
                                val err = IllegalStateException("فشل حذف الحساب الاحتياطي: كود ${res.code}")
                                ProvisioningDiagnostics.logEvent(
                                    correlationId = correlationId,
                                    eventCode = "AUTH_ROLLBACK_FAILED",
                                    exception = err,
                                    errorCode = "ROLLBACK_REJECTED",
                                    sanitizedReason = "http_${res.code}"
                                )
                                cleanupCompletion.complete(Result.failure(err))
                            }
                        }
                    }
                })
            } catch (rbEx: Throwable) {
                ProvisioningDiagnostics.logEvent(
                    correlationId = correlationId,
                    eventCode = "AUTH_ROLLBACK_FAILED",
                    exception = rbEx,
                    errorCode = rbEx.javaClass.simpleName,
                    sanitizedReason = rbEx.message?.take(120) ?: "cancelled_signup_cleanup_exception"
                )
                cleanupCompletion.complete(Result.failure(rbEx))
            }
        }

        try {
            suspendCancellableCoroutine<Result<AccountCreationResult>> { cont ->
                cont.invokeOnCancellation {
                    cancelRequested.set(true)
                    call.cancel()
                }
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cancelRequested.get() || !cont.isActive || call.isCanceled()) {
                            return
                        }
                        if (completed.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(
                                Result.failure(
                                    IOException("تعذر الاتصال بخادم المصادقة؛ يرجى التحقق من اتصال الإنترنت.", e)
                                )
                            )
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            val bodyStr = try {
                                res.body?.string().orEmpty()
                            } catch (e: IOException) {
                                if (!cancelRequested.get() && cont.isActive && completed.compareAndSet(false, true)) {
                                    cont.resume(
                                        Result.failure(
                                            IOException("تعذر قراءة استجابة خادم المصادقة.", e)
                                        )
                                    )
                                }
                                return
                            }
                            if (res.isSuccessful) {
                                val json = try {
                                    JSONObject(bodyStr)
                                } catch (e: Exception) {
                                    if (!cancelRequested.get() && cont.isActive && completed.compareAndSet(false, true)) {
                                        cont.resume(
                                            Result.failure(
                                                IllegalStateException("استجابة غير صالحة من خادم المصادقة.", e)
                                            )
                                        )
                                    }
                                    return
                                }
                                val uid = json.optString("localId").trim()
                                val idToken = json.optString("idToken").trim()
                                if (uid.isNotBlank() && idToken.isNotBlank()) {
                                    val account = AccountCreationResult(uid = uid, idToken = idToken)
                                    createdAccount.set(account)
                                    if (cancelRequested.get() || !cont.isActive) {
                                        triggerNonBlockingCleanup(account, "cancelled_during_signup_on_response")
                                        return
                                    }
                                    if (completed.compareAndSet(false, true) && cont.isActive) {
                                        cont.resume(Result.success(account))
                                    } else {
                                        triggerNonBlockingCleanup(account, "cancelled_signup_resume_race")
                                    }
                                } else {
                                    if (uid.isNotBlank() && idToken.isBlank()) {
                                        ProvisioningDiagnostics.logEvent(
                                            correlationId = correlationId,
                                            eventCode = "AUTH_SIGNUP_MISSING_ID_TOKEN",
                                            errorCode = "MISSING_ID_TOKEN",
                                            sanitizedReason = "signup_200_uid_present_token_blank"
                                        )
                                    }
                                    if (!cancelRequested.get() && cont.isActive && completed.compareAndSet(false, true)) {
                                        val msg = if (uid.isNotBlank() && idToken.isBlank()) {
                                            "استجابة غير مكتملة من خادم المصادقة: تم إنشاء معرّف الحساب دون رمز التوثيق (idToken)، مما يمنع الحذف التلقائي (المرجع: $correlationId)."
                                        } else {
                                            "استجابة غير صالحة من خادم المصادقة: معرف الحساب أو رمز التوثيق مفقود."
                                        }
                                        cont.resume(Result.failure(IllegalStateException(msg)))
                                    }
                                }
                            } else {
                                if (cancelRequested.get() || !cont.isActive) {
                                    return
                                }
                                val errorMessage = try {
                                    val errObj = JSONObject(bodyStr).optJSONObject("error")
                                    errObj?.optString("message") ?: "خطأ غير معروف في خادم المصادقة"
                                } catch (_: Exception) {
                                    "خطأ في الاتصال بخادم المصادقة (${res.code})"
                                }

                                val friendlyMessage = when {
                                    errorMessage.contains("EMAIL_EXISTS") -> "رقم السجل الوظيفي أو البريد مستخدم بالفعل لحساب آخر مسجل."
                                    errorMessage.contains("WEAK_PASSWORD") -> "كلمة المرور ضعيفة جدًا؛ يرجى استخدام 6 أحرف على الأقل."
                                    errorMessage.contains("OPERATION_NOT_ALLOWED") -> "خدمة إنشاء الحسابات غير مفعّلة في المشروع حاليًا."
                                    else -> "تعذر إنشاء حساب المصادقة: $errorMessage"
                                }
                                if (completed.compareAndSet(false, true) && cont.isActive) {
                                    cont.resume(Result.failure(IllegalStateException(friendlyMessage)))
                                }
                            }
                        }
                    }
                })
            }
        } catch (ce: CancellationException) {
            val account = createdAccount.get()
            if (account != null) {
                triggerNonBlockingCleanup(account, "cancelled_after_signup_response")
                withContext(NonCancellable) {
                    cleanupCompletion.await()
                }
            }
            throw ce
        }
    }

    override suspend fun deleteAccount(idToken: String): Result<Unit> =
        deleteAccount(idToken, UUID.randomUUID().toString().take(8))

    override suspend fun deleteAccount(
        idToken: String,
        correlationId: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("تعذر حذف حساب المصادقة: مفتاح واجهة برمجة التطبيقات (API Key) غير مهيأ.")
            )
        }
        if (idToken.isBlank()) {
            return@withContext Result.failure(
                IllegalStateException("تعذر حذف حساب المصادقة: رمز التوثيق (idToken) مفقود.")
            )
        }

        val url = "https://identitytoolkit.googleapis.com/v1/accounts:delete?key=$apiKey"
        val payload = JSONObject().apply {
            put("idToken", idToken)
        }.toString()

        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        val call = client.newCall(request)
        val completed = AtomicBoolean(false)
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation {
                call.cancel()
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (completed.compareAndSet(false, true) && cont.isActive) {
                        cont.resume(Result.failure(e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use { res ->
                        val result = if (res.isSuccessful) {
                            Result.success(Unit)
                        } else {
                            Result.failure(IllegalStateException("فشل حذف الحساب الاحتياطي: كود ${res.code}"))
                        }
                        if (completed.compareAndSet(false, true) && cont.isActive) {
                            cont.resume(result)
                        }
                    }
                }
            })
        }
    }
}

interface SecondarySupervisorAuthProvisioner {
    suspend fun provisionSupervisor(params: ProvisionSupervisorParams): ProvisionSupervisorResult
}

internal fun buildSupervisorUserDocument(
    employeeId: String,
    uid: String,
    fullName: String,
    role: UserRole,
    administrationId: String,
    internalEmail: String,
    specialization: String? = null,
    phone: String? = null
): HashMap<String, Any> {
    val userDoc = hashMapOf<String, Any>(
        "employeeId" to employeeId,
        "uid" to uid,
        "fullName" to fullName,
        "role" to role.name,
        "administrationId" to administrationId,
        "internalEmail" to internalEmail,
        "isActive" to true,
        "isApproved" to false,
        "createdAt" to FieldValue.serverTimestamp(),
        "updatedAt" to FieldValue.serverTimestamp()
    )
    if (specialization != null) {
        userDoc["specialization"] = specialization
    }
    if (phone != null) {
        userDoc["phone"] = phone
    }
    return userDoc
}

class DefaultSecondarySupervisorAuthProvisioner internal constructor(
    private val apiKey: String,
    private val firestore: FirebaseFirestore?,
    private val userDao: UserDao?,
    private val accountCreator: AuthAccountCreator = RestAuthAccountCreator(apiKey),
    private val profileRemoteGateway: SupervisorProfileRemoteGateway? = firestore?.let { FirestoreSupervisorProfileGateway(it) },
    private val primaryAdminUidProvider: (() -> String?)? = null
) : SecondarySupervisorAuthProvisioner {

    override suspend fun provisionSupervisor(params: ProvisionSupervisorParams): ProvisionSupervisorResult {
        val correlationId = UUID.randomUUID().toString().take(8)
        ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_STARTED")

        val normId = EmployeeIdAuthMapper.normalize(params.employeeId)
        if (!EmployeeIdAuthMapper.isValidNormalizedId(normId)) {
            ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "INVALID_EMPLOYEE_ID")
            return ProvisionSupervisorResult.Failure(
                message = "صيغة رقم السجل الوظيفي غير صالحة. استخدم حروفًا إنجليزية وأرقامًا فقط (3 إلى 40 حرفًا).",
                errorReason = "INVALID_EMPLOYEE_ID"
            )
        }

        val fullNameTrimmed = params.fullName.trim()
        if (fullNameTrimmed.length < 2 || fullNameTrimmed.length > 100) {
            ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "INVALID_FULL_NAME")
            return ProvisionSupervisorResult.Failure(
                message = "الاسم الكامل للموجه يجب أن يتكون من حرفين إلى 100 حرف.",
                errorReason = "INVALID_FULL_NAME"
            )
        }

        if (!params.role.isAnySupervisor) {
            ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "INVALID_ROLE")
            return ProvisionSupervisorResult.Failure(
                message = "الدور المسموح إنشاؤه من هذه الشاشة هو موجه أو موجه عام فقط.",
                errorReason = "INVALID_ROLE"
            )
        }

        val adminIdTrimmed = if (params.role == UserRole.GENERAL_SUPERVISOR) {
            params.administrationId.trim().ifEmpty { OrgConstants.MINYA_AZHARI_ZONE_ID }
        } else {
            params.administrationId.trim()
        }
        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(params.role, adminIdTrimmed)) {
            ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "INVALID_ADMINISTRATION")
            return ProvisionSupervisorResult.Failure(
                message = if (params.role == UserRole.GENERAL_SUPERVISOR) {
                    "الموجه العام يجب أن يكون تابعًا تنظيميًا لـ ${OrgConstants.MINYA_AZHARI_ZONE_NAME}."
                } else {
                    "يرجى اختيار إدارة تعليمية محددة للموجه (لا يمكن ربطه بجميع الإدارات أو المنطقة مباشرة)."
                },
                errorReason = "INVALID_ADMINISTRATION"
            )
        }

        if (params.initialPassword.length < 6) {
            ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "WEAK_PASSWORD")
            return ProvisionSupervisorResult.Failure(
                message = "كلمة المرور الأولية يجب ألا تقل عن 6 أحرف.",
                errorReason = "WEAK_PASSWORD"
            )
        }

        val specTrimmed = params.specialization?.trim()?.ifEmpty { null }
        if (specTrimmed != null && specTrimmed.length > 100) {
            ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "INVALID_SPECIALIZATION")
            return ProvisionSupervisorResult.Failure(
                message = "طول التخصص يجب ألا يتجاوز 100 حرف.",
                errorReason = "INVALID_SPECIALIZATION"
            )
        }

        val phoneTrimmed = params.phone?.trim()?.ifEmpty { null }
        if (phoneTrimmed != null && phoneTrimmed.length > 30) {
            ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "INVALID_PHONE")
            return ProvisionSupervisorResult.Failure(
                message = "رقم الهاتف يجب ألا يتجاوز 30 حرفًا.",
                errorReason = "INVALID_PHONE"
            )
        }

        // Check if user already exists locally
        val existingLocal = userDao?.getUser(normId)
        if (existingLocal != null) {
            ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "USER_ALREADY_EXISTS_LOCAL")
            return ProvisionSupervisorResult.Failure(
                message = "يوجد موجه أو مستخدم مسجل مسبقًا برقم السجل الوظيفي ($normId).",
                errorReason = "USER_ALREADY_EXISTS"
            )
        }

        // Check server availability and uniqueness on Firestore before provisioning Auth account
        if (profileRemoteGateway != null) {
            try {
                ProvisioningDiagnostics.logEvent(correlationId, "TARGET_PROFILE_READ_STARTED")
                val readOutcome = profileRemoteGateway.readTargetProfile(normId)
                if (readOutcome.exists) {
                    ProvisioningDiagnostics.logEvent(correlationId, "TARGET_PROFILE_READ_EXISTS", sanitizedReason = readOutcome.fieldStatus)
                    ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", sanitizedReason = "USER_ALREADY_EXISTS_SERVER")
                    return ProvisionSupervisorResult.Failure(
                        message = "يوجد موجه أو مستخدم مسجل مسبقًا برقم السجل الوظيفي ($normId) على الخادم.",
                        errorReason = "USER_ALREADY_EXISTS"
                    )
                } else {
                    ProvisioningDiagnostics.logEvent(correlationId, "TARGET_PROFILE_READ_NOT_FOUND")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                    e.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
                ) {
                    ProvisioningDiagnostics.logEvent(correlationId, "TARGET_PROFILE_READ_DENIED", exception = e, errorCode = e.code.name, sanitizedReason = "PERMISSION_DENIED")
                    ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", exception = e, errorCode = e.code.name, sanitizedReason = "PERMISSION_DENIED")
                    return ProvisionSupervisorResult.Failure(
                        message = "ليس لديك صلاحية للتحقق من سجل الموجهين على الخادم أو انتهت الجلسة.",
                        errorReason = "PERMISSION_DENIED"
                    )
                }
                if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                    e.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
                ) {
                    ProvisioningDiagnostics.logEvent(correlationId, "TARGET_PROFILE_READ_FAILED", exception = e, errorCode = e.code.name, sanitizedReason = "NETWORK_UNAVAILABLE")
                    ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", exception = e, errorCode = e.code.name, sanitizedReason = "NETWORK_UNAVAILABLE")
                    return ProvisionSupervisorResult.Failure(
                        message = "يتطلب إضافة موجه جديد اتصالًا نشطًا بالإنترنت للتحقق والحفظ على الخادم.",
                        errorReason = "NETWORK_UNAVAILABLE"
                    )
                }
                ProvisioningDiagnostics.logEvent(correlationId, "TARGET_PROFILE_READ_FAILED", exception = e, errorCode = e.code.name, sanitizedReason = e.message)
            } catch (e: FirebaseNetworkException) {
                ProvisioningDiagnostics.logEvent(correlationId, "TARGET_PROFILE_READ_FAILED", exception = e, sanitizedReason = "NETWORK_UNAVAILABLE")
                ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_FAILED", exception = e, sanitizedReason = "NETWORK_UNAVAILABLE")
                return ProvisionSupervisorResult.Failure(
                    message = "يتطلب إضافة موجه جديد اتصالًا نشطًا بالإنترنت للتحقق والحفظ على الخادم.",
                    errorReason = "NETWORK_UNAVAILABLE"
                )
            } catch (e: Exception) {
                ProvisioningDiagnostics.logEvent(correlationId, "TARGET_PROFILE_READ_FAILED", exception = e, sanitizedReason = e.javaClass.simpleName)
                // Proceed to let Firestore create rule validate if get failed unexpectedly
            }
        }

        ProvisioningDiagnostics.logEvent(correlationId, "PROVISION_VALIDATION_PASSED")

        val internalEmail = EmployeeIdAuthMapper.deriveInternalEmail(normId)

        // 1. Provision Firebase Auth account via secondary REST channel
        ProvisioningDiagnostics.logEvent(correlationId, "AUTH_SIGNUP_STARTED")
        val createAuthResult = accountCreator.createAccount(internalEmail, params.initialPassword, correlationId)
        if (createAuthResult.isFailure) {
            val signupEx = createAuthResult.exceptionOrNull()
            ProvisioningDiagnostics.logEvent(correlationId, "AUTH_SIGNUP_FAILED", exception = signupEx, sanitizedReason = "auth_signup_failed")
            val isMissingToken = signupEx?.message?.contains("idToken") == true
            return ProvisionSupervisorResult.Failure(
                message = signupEx?.message ?: "فشل إنشاء حساب المصادقة للموجه.",
                errorReason = "AUTH_CREATION_FAILED",
                correlationId = correlationId,
                cleanupStatus = if (isMissingToken) AuthCleanupStatus.UNABLE_TO_ROLLBACK_MISSING_TOKEN else AuthCleanupStatus.NOT_NEEDED
            )
        }

        val authData = createAuthResult.getOrThrow()
        val authUid = authData.uid.trim()
        val authIdToken = authData.idToken.trim()
        if (authUid.isBlank() || authIdToken.isBlank()) {
            ProvisioningDiagnostics.logEvent(correlationId, "AUTH_SIGNUP_FAILED", sanitizedReason = "missing_uid_or_id_token")
            val missingTokenWithUid = authUid.isNotBlank() && authIdToken.isBlank()
            return ProvisionSupervisorResult.Failure(
                message = if (missingTokenWithUid) {
                    "استجابة غير مكتملة من خادم المصادقة: وُجد معرّف الحساب دون رمز التوثيق (idToken)، وتعذر التراجع التلقائي (المرجع: $correlationId)."
                } else {
                    "استجابة غير صالحة من خادم المصادقة: بيانات الحساب أو رمز التوثيق مفقودة (المرجع: $correlationId)."
                },
                errorReason = "AUTH_CREATION_FAILED",
                correlationId = correlationId,
                cleanupStatus = if (missingTokenWithUid) {
                    AuthCleanupStatus.UNABLE_TO_ROLLBACK_MISSING_TOKEN
                } else {
                    AuthCleanupStatus.NOT_NEEDED
                }
            )
        }
        ProvisioningDiagnostics.logEvent(correlationId, "AUTH_SIGNUP_SUCCEEDED")

        val primaryAdminUid = primaryAdminUidProvider?.invoke()?.trim()?.takeIf { it.isNotEmpty() }
        if (primaryAdminUid != null && authUid == primaryAdminUid) {
            ProvisioningDiagnostics.logEvent(
                correlationId = correlationId,
                eventCode = "AUTH_SIGNUP_MATCHED_PRIMARY_ADMIN_BLOCKED",
                errorCode = "PRIMARY_ADMIN_PROTECTION",
                sanitizedReason = "refusing_to_bind_or_delete_primary_admin"
            )
            return ProvisionSupervisorResult.Failure(
                message = "تم إيقاف العملية لحماية حساب المدير العام الحالي (المرجع: $correlationId).",
                errorReason = "AUTH_CREATION_FAILED",
                correlationId = correlationId,
                cleanupStatus = AuthCleanupStatus.NOT_NEEDED
            )
        }

        val rollbackExecuted = AtomicBoolean(false)
        val rollbackOutcome = AtomicReference(AuthCleanupStatus.NOT_NEEDED)
        suspend fun executeAuthRollbackOnce(triggerReason: String): AuthCleanupStatus {
            if (!rollbackExecuted.compareAndSet(false, true)) return rollbackOutcome.get()
            // Hard guard: NEVER delete the primary administrator account or any mismatched UID
            val currentPrimaryUid = primaryAdminUidProvider?.invoke()?.trim()?.takeIf { it.isNotEmpty() }
            if (currentPrimaryUid != null && authUid == currentPrimaryUid) {
                ProvisioningDiagnostics.logEvent(
                    correlationId = correlationId,
                    eventCode = "AUTH_ROLLBACK_REFUSED_PRIMARY_ADMIN",
                    errorCode = "PRIMARY_ADMIN_PROTECTION",
                    sanitizedReason = triggerReason
                )
                rollbackOutcome.set(AuthCleanupStatus.FAILED_ORPHAN_POSSIBLE)
                return AuthCleanupStatus.FAILED_ORPHAN_POSSIBLE
            }
            return withContext(NonCancellable) {
                ProvisioningDiagnostics.logEvent(
                    correlationId = correlationId,
                    eventCode = "AUTH_ROLLBACK_STARTED",
                    sanitizedReason = triggerReason
                )
                try {
                    val rbResult = accountCreator.deleteAccount(authIdToken, correlationId)
                    if (rbResult.isSuccess) {
                        ProvisioningDiagnostics.logEvent(
                            correlationId = correlationId,
                            eventCode = "AUTH_ROLLBACK_SUCCEEDED",
                            sanitizedReason = triggerReason
                        )
                        rollbackOutcome.set(AuthCleanupStatus.SUCCEEDED)
                        AuthCleanupStatus.SUCCEEDED
                    } else {
                        val rbEx = rbResult.exceptionOrNull()
                        val rbCode = when (rbEx) {
                            is IOException -> "NETWORK_IO_ERROR"
                            is IllegalStateException -> "ROLLBACK_REJECTED"
                            else -> rbEx?.javaClass?.simpleName ?: "ROLLBACK_FAILED"
                        }
                        ProvisioningDiagnostics.logEvent(
                            correlationId = correlationId,
                            eventCode = "AUTH_ROLLBACK_FAILED",
                            exception = rbEx,
                            errorCode = rbCode,
                            sanitizedReason = rbEx?.message?.take(120) ?: "rollback_call_failed"
                        )
                        rollbackOutcome.set(AuthCleanupStatus.FAILED_ORPHAN_POSSIBLE)
                        AuthCleanupStatus.FAILED_ORPHAN_POSSIBLE
                    }
                } catch (rbEx: Throwable) {
                    val rbCode = when (rbEx) {
                        is IOException -> "NETWORK_IO_ERROR"
                        else -> rbEx.javaClass.simpleName
                    }
                    ProvisioningDiagnostics.logEvent(
                        correlationId = correlationId,
                        eventCode = "AUTH_ROLLBACK_FAILED",
                        exception = rbEx,
                        errorCode = rbCode,
                        sanitizedReason = rbEx.message?.take(120) ?: "rollback_exception"
                    )
                    rollbackOutcome.set(AuthCleanupStatus.FAILED_ORPHAN_POSSIBLE)
                    AuthCleanupStatus.FAILED_ORPHAN_POSSIBLE
                }
            }
        }

        val createdAtMillis = System.currentTimeMillis()
        val createdUser = User(
            uid = authUid,
            employeeId = normId,
            fullName = fullNameTrimmed,
            role = params.role,
            administrationId = adminIdTrimmed,
            specialization = specTrimmed,
            phone = phoneTrimmed,
            internalEmail = internalEmail,
            isActive = true,
            isApproved = false,
            createdAt = createdAtMillis
        )

        fun isAmbiguousWriteError(e: Exception): Boolean = when (e) {
            is FirebaseNetworkException -> true
            is FirebaseFirestoreException -> e.code in setOf(
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED,
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.ABORTED,
                FirebaseFirestoreException.Code.CANCELLED,
                FirebaseFirestoreException.Code.UNKNOWN,
                FirebaseFirestoreException.Code.INTERNAL
            )
            else -> false
        }

        suspend fun saveToRoomCache() {
            userDao?.insertUser(
                UserEntity(
                    employeeId = createdUser.employeeId,
                    uid = createdUser.uid,
                    fullName = createdUser.fullName,
                    role = createdUser.role.name,
                    administrationId = createdUser.administrationId,
                    specialization = createdUser.specialization,
                    phone = createdUser.phone,
                    internalEmail = createdUser.internalEmail,
                    isActive = createdUser.isActive,
                    isApproved = createdUser.isApproved,
                    createdAt = createdUser.createdAt
                )
            )
        }

        // 2. Save User Document to Firestore with isActive=true and isApproved=false
        if (profileRemoteGateway != null) {
            val userDoc = buildSupervisorUserDocument(
                employeeId = normId,
                uid = authUid,
                fullName = fullNameTrimmed,
                role = params.role,
                administrationId = adminIdTrimmed,
                internalEmail = internalEmail,
                specialization = specTrimmed,
                phone = phoneTrimmed
            )

            try {
                currentCoroutineContext().ensureActive()
                ProvisioningDiagnostics.logEvent(correlationId, "FIRESTORE_PROFILE_WRITE_STARTED")
                profileRemoteGateway.writeTargetProfile(normId, userDoc)
                ProvisioningDiagnostics.logEvent(correlationId, "FIRESTORE_PROFILE_WRITE_SUCCEEDED")
            } catch (e: CancellationException) {
                executeAuthRollbackOnce("firestore_write_cancelled")
                throw e
            } catch (e: Exception) {
                val fsCode = (e as? FirebaseFirestoreException)?.code?.name ?: "UNKNOWN"
                ProvisioningDiagnostics.logEvent(
                    correlationId,
                    "FIRESTORE_PROFILE_WRITE_FAILED",
                    exception = e,
                    errorCode = fsCode,
                    sanitizedReason = "firestore_write_failed"
                )

                // On ambiguous errors (e.g., DEADLINE_EXCEEDED / UNAVAILABLE), check server state BEFORE deleting Auth
                // so a committed profile is never left dangling without an Auth account.
                if (isAmbiguousWriteError(e)) {
                    val verifyOutcome = try {
                        withContext(NonCancellable) {
                            profileRemoteGateway.readTargetProfile(normId)
                        }
                    } catch (verifyEx: Throwable) {
                        ProvisioningDiagnostics.logEvent(
                            correlationId = correlationId,
                            eventCode = "AUTH_ROLLBACK_DEFERRED_AMBIGUOUS_WRITE",
                            exception = verifyEx,
                            errorCode = fsCode,
                            sanitizedReason = "verify_read_failed_after_ambiguous_write"
                        )
                        return ProvisionSupervisorResult.Failure(
                            message = "تعذر التحقق مما إذا كان الملف الوظيفي قد حُفظ على الخادم بسبب انقطاع الاتصال. لم يُحذف حساب المصادقة لتجنب إتلاف سجل محفوظ بالفعل. يرجى مراجعة الحساب يدويًا (المرجع: $correlationId).",
                            errorReason = "FIRESTORE_WRITE_AMBIGUOUS",
                            correlationId = correlationId,
                            cleanupStatus = AuthCleanupStatus.UNRESOLVED_AMBIGUOUS_WRITE
                        )
                    }

                    if (verifyOutcome.exists && verifyOutcome.uid == authUid) {
                        ProvisioningDiagnostics.logEvent(
                            correlationId = correlationId,
                            eventCode = "FIRESTORE_WRITE_CONFIRMED_AFTER_AMBIGUOUS_ERROR",
                            errorCode = fsCode,
                            sanitizedReason = "profile_exists_with_matching_uid"
                        )
                        saveToRoomCache()
                        return ProvisionSupervisorResult.Success(createdUser)
                    }

                    if (verifyOutcome.exists && verifyOutcome.uid != authUid) {
                        val cleanup = executeAuthRollbackOnce("profile_owned_by_other_uid")
                        val suffix = if (cleanup != AuthCleanupStatus.SUCCEEDED) {
                            " تنبيه: تعذر تأكيد حذف حساب المصادقة المؤقت (المرجع: $correlationId)."
                        } else ""
                        return ProvisionSupervisorResult.Failure(
                            message = "يوجد موجه مسجل مسبقًا بهذا الرقم الوظيفي.$suffix",
                            errorReason = "USER_ALREADY_EXISTS",
                            correlationId = correlationId,
                            cleanupStatus = cleanup
                        )
                    }
                    // Confirmed !exists -> safe to roll back
                }

                val cleanup = executeAuthRollbackOnce("firestore_write_failed")
                val baseMessage = when (e) {
                    is FirebaseFirestoreException -> when (e.code) {
                        FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                            "تم رفض إنشاء الملف الوظيفي للموجه: تأكد من صلاحية المدير العام ومطابقة البيانات."
                        FirebaseFirestoreException.Code.ALREADY_EXISTS ->
                            "يوجد موجه مسجل مسبقًا بهذا الرقم الوظيفي."
                        FirebaseFirestoreException.Code.UNAVAILABLE,
                        FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ->
                            "تعذر حفظ الملف الوظيفي للموجه بسبب انقطاع الاتصال بالخادم."
                        else -> "فشل حفظ الملف الوظيفي للموجه في الخادم: ${e.message}"
                    }
                    else -> "فشل حفظ الملف الوظيفي للموجه في الخادم: ${e.message}"
                }
                val cleanupNote = if (cleanup == AuthCleanupStatus.FAILED_ORPHAN_POSSIBLE) {
                    " تنبيه: تعذر تأكيد التراجع عن حساب المصادقة، قد يبقى حساب معلق يحتاج مراجعة (المرجع: $correlationId)."
                } else ""
                return ProvisionSupervisorResult.Failure(
                    message = baseMessage + cleanupNote,
                    errorReason = "FIRESTORE_WRITE_FAILED",
                    correlationId = correlationId,
                    cleanupStatus = cleanup
                )
            }
        }

        // 3. Save to local Room cache for immediate UI visibility
        saveToRoomCache()

        return ProvisionSupervisorResult.Success(createdUser)
    }
}
