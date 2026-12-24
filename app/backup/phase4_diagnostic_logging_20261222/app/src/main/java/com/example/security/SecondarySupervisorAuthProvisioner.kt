package com.example.security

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ProvisionSupervisorParams(
    val employeeId: String,
    val fullName: String,
    val administrationId: String,
    val initialPassword: String,
    val specialization: String? = null,
    val phone: String? = null,
    val role: UserRole = UserRole.SUPERVISOR
)

sealed interface ProvisionSupervisorResult {
    data class Success(val user: User) : ProvisionSupervisorResult
    data class Failure(val message: String, val errorReason: String? = null) : ProvisionSupervisorResult
}

interface AuthAccountCreator {
    suspend fun createAccount(email: String, password: String): Result<AccountCreationResult>
    suspend fun deleteAccount(idToken: String): Result<Unit>
}

data class AccountCreationResult(
    val uid: String,
    val idToken: String
)

class RestAuthAccountCreator(
    private val apiKey: String,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()
) : AuthAccountCreator {

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> = withContext(Dispatchers.IO) {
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

        try {
            client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    val json = JSONObject(bodyStr)
                    val uid = json.optString("localId")
                    val idToken = json.optString("idToken")
                    if (uid.isNotBlank()) {
                        Result.success(AccountCreationResult(uid = uid, idToken = idToken))
                    } else {
                        Result.failure(IllegalStateException("استجابة غير صالحة من خادم المصادقة: معرف الحساب مفقود."))
                    }
                } else {
                    val errorMessage = try {
                        val errObj = JSONObject(bodyStr).optJSONObject("error")
                        errObj?.optString("message") ?: "خطأ غير معروف في خادم المصادقة"
                    } catch (_: Exception) {
                        "خطأ في الاتصال بخادم المصادقة (${response.code})"
                    }

                    val friendlyMessage = when {
                        errorMessage.contains("EMAIL_EXISTS") -> "رقم السجل الوظيفي أو البريد مستخدم بالفعل لحساب آخر مسجل."
                        errorMessage.contains("WEAK_PASSWORD") -> "كلمة المرور ضعيفة جدًا؛ يرجى استخدام 6 أحرف على الأقل."
                        errorMessage.contains("OPERATION_NOT_ALLOWED") -> "خدمة إنشاء الحسابات غير مفعّلة في المشروع حاليًا."
                        else -> "تعذر إنشاء حساب المصادقة: $errorMessage"
                    }
                    Result.failure(IllegalStateException(friendlyMessage))
                }
            }
        } catch (e: IOException) {
            Result.failure(IOException("تعذر الاتصال بخادم المصادقة؛ يرجى التحقق من اتصال الإنترنت.", e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deleteAccount(idToken: String): Result<Unit> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank() || idToken.isBlank()) {
            return@withContext Result.success(Unit)
        }

        val url = "https://identitytoolkit.googleapis.com/v1/accounts:delete?key=$apiKey"
        val payload = JSONObject().apply {
            put("idToken", idToken)
        }.toString()

        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (response.isSuccessful) {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException("فشل حذف الحساب الاحتياطي: كود ${response.code}"))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }
}

interface SecondarySupervisorAuthProvisioner {
    suspend fun provisionSupervisor(params: ProvisionSupervisorParams): ProvisionSupervisorResult
}

class DefaultSecondarySupervisorAuthProvisioner internal constructor(
    private val apiKey: String,
    private val firestore: FirebaseFirestore?,
    private val userDao: UserDao?,
    private val accountCreator: AuthAccountCreator = RestAuthAccountCreator(apiKey)
) : SecondarySupervisorAuthProvisioner {

    override suspend fun provisionSupervisor(params: ProvisionSupervisorParams): ProvisionSupervisorResult {
        val normId = EmployeeIdAuthMapper.normalize(params.employeeId)
        if (!EmployeeIdAuthMapper.isValidNormalizedId(normId)) {
            return ProvisionSupervisorResult.Failure(
                message = "صيغة رقم السجل الوظيفي غير صالحة. استخدم حروفًا إنجليزية وأرقامًا فقط (3 إلى 40 حرفًا).",
                errorReason = "INVALID_EMPLOYEE_ID"
            )
        }

        val fullNameTrimmed = params.fullName.trim()
        if (fullNameTrimmed.length < 2 || fullNameTrimmed.length > 100) {
            return ProvisionSupervisorResult.Failure(
                message = "الاسم الكامل للموجه يجب أن يتكون من حرفين إلى 100 حرف.",
                errorReason = "INVALID_FULL_NAME"
            )
        }

        if (!params.role.isAnySupervisor) {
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
            return ProvisionSupervisorResult.Failure(
                message = "كلمة المرور الأولية يجب ألا تقل عن 6 أحرف.",
                errorReason = "WEAK_PASSWORD"
            )
        }

        val specTrimmed = params.specialization?.trim()?.ifEmpty { null }
        if (specTrimmed != null && specTrimmed.length > 100) {
            return ProvisionSupervisorResult.Failure(
                message = "طول التخصص يجب ألا يتجاوز 100 حرف.",
                errorReason = "INVALID_SPECIALIZATION"
            )
        }

        val phoneTrimmed = params.phone?.trim()?.ifEmpty { null }
        if (phoneTrimmed != null && phoneTrimmed.length > 30) {
            return ProvisionSupervisorResult.Failure(
                message = "رقم الهاتف يجب ألا يتجاوز 30 حرفًا.",
                errorReason = "INVALID_PHONE"
            )
        }

        // Check if user already exists locally
        val existingLocal = userDao?.getUser(normId)
        if (existingLocal != null) {
            return ProvisionSupervisorResult.Failure(
                message = "يوجد موجه أو مستخدم مسجل مسبقًا برقم السجل الوظيفي ($normId).",
                errorReason = "USER_ALREADY_EXISTS"
            )
        }

        // Check server availability and uniqueness on Firestore before provisioning Auth account
        if (firestore != null) {
            try {
                val existingDoc = firestore.collection("users")
                    .document(normId)
                    .get(Source.SERVER)
                    .await()
                if (existingDoc.exists()) {
                    return ProvisionSupervisorResult.Failure(
                        message = "يوجد موجه أو مستخدم مسجل مسبقًا برقم السجل الوظيفي ($normId) على الخادم.",
                        errorReason = "USER_ALREADY_EXISTS"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: FirebaseFirestoreException) {
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                    e.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
                ) {
                    return ProvisionSupervisorResult.Failure(
                        message = "ليس لديك صلاحية للتحقق من سجل الموجهين على الخادم أو انتهت الجلسة.",
                        errorReason = "PERMISSION_DENIED"
                    )
                }
                if (e.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                    e.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED
                ) {
                    return ProvisionSupervisorResult.Failure(
                        message = "يتطلب إضافة موجه جديد اتصالًا نشطًا بالإنترنت للتحقق والحفظ على الخادم.",
                        errorReason = "NETWORK_UNAVAILABLE"
                    )
                }
            } catch (e: FirebaseNetworkException) {
                return ProvisionSupervisorResult.Failure(
                    message = "يتطلب إضافة موجه جديد اتصالًا نشطًا بالإنترنت للتحقق والحفظ على الخادم.",
                    errorReason = "NETWORK_UNAVAILABLE"
                )
            } catch (_: Exception) {
                // Proceed to let Firestore create rule validate if get failed unexpectedly
            }
        }

        val internalEmail = EmployeeIdAuthMapper.deriveInternalEmail(normId)

        // 1. Provision Firebase Auth account via secondary REST channel
        val createAuthResult = accountCreator.createAccount(internalEmail, params.initialPassword)
        if (createAuthResult.isFailure) {
            return ProvisionSupervisorResult.Failure(
                message = createAuthResult.exceptionOrNull()?.message ?: "فشل إنشاء حساب المصادقة للموجه.",
                errorReason = "AUTH_CREATION_FAILED"
            )
        }

        val authData = createAuthResult.getOrThrow()
        val authUid = authData.uid
        val createdAtMillis = System.currentTimeMillis()

        // 2. Save User Document to Firestore with isActive=true and isApproved=false
        if (firestore != null) {
            val userDoc = hashMapOf<String, Any>(
                "employeeId" to normId,
                "uid" to authUid,
                "fullName" to fullNameTrimmed,
                "role" to params.role.name,
                "administrationId" to adminIdTrimmed,
                "internalEmail" to internalEmail,
                "isActive" to true,
                "isApproved" to false,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (specTrimmed != null) {
                userDoc["specialization"] = specTrimmed
            }
            if (phoneTrimmed != null) {
                userDoc["phone"] = phoneTrimmed
            }

            try {
                firestore.collection("users").document(normId).set(userDoc).await()
            } catch (e: CancellationException) {
                withContext(NonCancellable) {
                    accountCreator.deleteAccount(authData.idToken)
                }
                throw e
            } catch (e: Exception) {
                withContext(NonCancellable) {
                    accountCreator.deleteAccount(authData.idToken)
                }
                val message = when (e) {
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
                return ProvisionSupervisorResult.Failure(
                    message = message,
                    errorReason = "FIRESTORE_WRITE_FAILED"
                )
            }
        }

        // 3. Save to local Room cache for immediate UI visibility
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

        return ProvisionSupervisorResult.Success(createdUser)
    }
}
