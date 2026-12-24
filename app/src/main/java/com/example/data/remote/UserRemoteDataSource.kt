package com.example.data.remote

import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.security.EmployeeIdAuthMapper
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.util.Locale

class UserDirectoryPermissionException(message: String) : SecurityException(message)

class UserDirectoryNetworkException(message: String, cause: Throwable? = null) : Exception(message, cause)

class UserDirectoryServerException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal data class RawUserDocument(
    val documentId: String,
    val uid: String?,
    val employeeId: String?,
    val fullName: String?,
    val roleRaw: String?,
    val administrationId: String?,
    val specialization: String?,
    val phone: String?,
    val internalEmail: String?,
    val isActive: Boolean?,
    val isApproved: Boolean?,
    val rawCreatedAt: Any?,
    val rawUpdatedAt: Any? = null
)

internal interface UserDirectoryRemoteSource {
    suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData>
    suspend fun fetchUsers(
        requesterRole: UserRole,
        requesterAdministrationId: String
    ): Result<List<User>>
}

internal interface UserDirectoryFirestoreGateway {
    suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData
    suspend fun listAllUserDocuments(): List<RawUserDocument>
    suspend fun listUserDocumentsByAdministration(administrationId: String): List<RawUserDocument>
}

private class FirebaseUserDirectoryFirestoreGateway(
    private val firestore: FirebaseFirestore
) : UserDirectoryFirestoreGateway {

    override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
        val snapshot = firestore.collection("users")
            .document(employeeId)
            .get(Source.SERVER)
            .await()

        return RemoteUserSnapshotData(
            exists = snapshot.exists(),
            uid = snapshot.get("uid") as? String,
            employeeId = snapshot.get("employeeId") as? String,
            fullName = snapshot.get("fullName"),
            roleRaw = snapshot.get("role") as? String,
            administrationId = snapshot.get("administrationId") as? String,
            specialization = snapshot.get("specialization"),
            phone = snapshot.get("phone"),
            internalEmail = snapshot.get("internalEmail") as? String,
            isActive = snapshot.get("isActive") as? Boolean,
            isApproved = snapshot.get("isApproved") as? Boolean,
            rawCreatedAt = snapshot.get("createdAt"),
            rawUpdatedAt = snapshot.get("updatedAt")
        )
    }

    override suspend fun listAllUserDocuments(): List<RawUserDocument> {
        val snapshot = firestore.collection("users")
            .get(Source.SERVER)
            .await()
        return snapshot.documents.map { doc ->
            mapSnapshotToRawDoc(doc)
        }
    }

    override suspend fun listUserDocumentsByAdministration(administrationId: String): List<RawUserDocument> {
        val snapshot = firestore.collection("users")
            .whereEqualTo("administrationId", administrationId)
            .get(Source.SERVER)
            .await()
        return snapshot.documents.map { doc ->
            mapSnapshotToRawDoc(doc)
        }
    }

    private fun mapSnapshotToRawDoc(doc: com.google.firebase.firestore.DocumentSnapshot): RawUserDocument {
        return RawUserDocument(
            documentId = doc.id,
            uid = doc.get("uid") as? String,
            employeeId = doc.get("employeeId") as? String,
            fullName = doc.get("fullName") as? String,
            roleRaw = doc.get("role") as? String,
            administrationId = doc.get("administrationId") as? String,
            specialization = (doc.get("specialization") as? String)?.trim()?.ifEmpty { null },
            phone = (doc.get("phone") as? String)?.trim()?.ifEmpty { null },
            internalEmail = doc.get("internalEmail") as? String,
            isActive = doc.get("isActive") as? Boolean,
            isApproved = doc.get("isApproved") as? Boolean,
            rawCreatedAt = doc.get("createdAt"),
            rawUpdatedAt = doc.get("updatedAt")
        )
    }
}

class UserRemoteDataSource internal constructor(
    private val gateway: UserDirectoryFirestoreGateway
) : UserDirectoryRemoteSource {

    constructor(firestore: FirebaseFirestore) : this(
        gateway = FirebaseUserDirectoryFirestoreGateway(firestore)
    )

    override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
        val normalizedId = EmployeeIdAuthMapper.normalize(employeeId)
        if (!EmployeeIdAuthMapper.isValidNormalizedId(normalizedId)) {
            return Result.failure(
                UserDirectoryPermissionException("رقم السجل الوظيفي للجلسة الحالية غير صالح.")
            )
        }

        return try {
            val snapshotData = gateway.getCallerProfileDocument(normalizedId)
            Result.success(snapshotData)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "users")
            Result.failure(mapSanitizedException(e))
        }
    }

    override suspend fun fetchUsers(
        requesterRole: UserRole,
        requesterAdministrationId: String
    ): Result<List<User>> {
        if (requesterRole.isAnySupervisor) {
            return Result.failure(
                UserDirectoryPermissionException("الموجه لا يملك صلاحية عرض دليل المستخدمين.")
            )
        }

        val normalizedAdminId = requesterAdministrationId.trim()
        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(requesterRole, normalizedAdminId)) {
            return Result.failure(
                UserDirectoryPermissionException("معرّف الإدارة التعليمية للمستخدم الحالي غير صالح.")
            )
        }

        return try {
            val rawDocs = when (requesterRole) {
                UserRole.GENERAL_ADMIN -> gateway.listAllUserDocuments()
                UserRole.ADMINISTRATION_MANAGER -> gateway.listUserDocumentsByAdministration(normalizedAdminId)
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> return Result.failure(
                    UserDirectoryPermissionException("الموجه لا يملك صلاحية عرض دليل المستخدمين.")
                )
            }

            val mappedUsers = rawDocs.mapNotNull(::mapDocumentToUser)
            val scopedUsers = enforceScope(
                users = mappedUsers,
                requesterRole = requesterRole,
                requesterAdministrationId = normalizedAdminId
            )
            Result.success(scopedUsers)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "users")
            Result.failure(mapSanitizedException(e))
        }
    }

    internal fun mapDocumentToUser(doc: RawUserDocument): User? {
        val docId = doc.documentId.trim().lowercase(Locale.ROOT)
        val rawEmployeeId = doc.employeeId?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (docId != rawEmployeeId || !EmployeeIdAuthMapper.isValidNormalizedId(rawEmployeeId)) {
            return null
        }

        val uid = doc.uid?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val fullName = doc.fullName?.trim()?.takeIf { it.length in 2..100 } ?: return null
        val role = UserRole.entries.firstOrNull { it.name == doc.roleRaw } ?: return null
        val administrationId = doc.administrationId?.trim() ?: return null
        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(role, administrationId)) {
            return null
        }

        val internalEmail = EmployeeIdAuthMapper.normalizeEmailOrNull(doc.internalEmail) ?: return null
        if (internalEmail != EmployeeIdAuthMapper.deriveInternalEmail(rawEmployeeId)) {
            return null
        }

        val isActive = doc.isActive ?: return null
        val isApproved = doc.isApproved ?: return null

        val createdAt = when (val ts = doc.rawCreatedAt) {
            is Timestamp -> ts.toDate().time
            is Number -> ts.toLong()
            else -> 0L
        }
        if (createdAt <= 0L) {
            return null
        }

        return User(
            uid = uid,
            employeeId = rawEmployeeId,
            fullName = fullName,
            role = role,
            administrationId = administrationId,
            specialization = doc.specialization?.trim()?.takeIf { it.isNotEmpty() && it.length <= 100 },
            phone = doc.phone?.trim()?.takeIf { it.isNotEmpty() && it.length <= 30 },
            internalEmail = internalEmail,
            isActive = isActive,
            isApproved = isApproved,
            createdAt = createdAt
        )
    }

    internal fun enforceScope(
        users: List<User>,
        requesterRole: UserRole,
        requesterAdministrationId: String
    ): List<User> {
        return when (requesterRole) {
            UserRole.GENERAL_ADMIN -> users
            UserRole.ADMINISTRATION_MANAGER -> users.filter { user ->
                user.role == UserRole.SUPERVISOR && user.administrationId == requesterAdministrationId
            }
            UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> emptyList()
        }
    }

    internal fun mapSanitizedException(exception: Throwable): Exception {
        val causes = generateSequence(exception) { it.cause }
        val firestoreException = causes.filterIsInstance<FirebaseFirestoreException>().firstOrNull()
        val networkException = causes.filterIsInstance<FirebaseNetworkException>().firstOrNull()

        return when {
            firestoreException != null -> when (firestoreException.code) {
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                FirebaseFirestoreException.Code.UNAUTHENTICATED -> {
                    UserDirectoryPermissionException(
                        "ليس لديك صلاحية للوصول إلى دليل المستخدمين أو انتهت صلاحية الجلسة."
                    )
                }
                FirebaseFirestoreException.Code.UNAVAILABLE,
                FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> {
                    UserDirectoryNetworkException(
                        "تعذر الاتصال بالخادم حاليًا؛ يرجى التحقق من اتصال الإنترنت والمحاولة مجددًا.",
                        firestoreException
                    )
                }
                else -> {
                    UserDirectoryServerException(
                        "تعذر تحديث دليل المستخدمين من الخادم حاليًا.",
                        firestoreException
                    )
                }
            }
            networkException != null -> {
                UserDirectoryNetworkException(
                    "تعذر الاتصال بالخادم حاليًا؛ يرجى التحقق من اتصال الإنترنت والمحاولة مجددًا.",
                    networkException
                )
            }
            exception is UserDirectoryPermissionException -> exception
            exception is UserDirectoryNetworkException -> exception
            exception is SecurityException -> {
                UserDirectoryPermissionException("ليس لديك صلاحية للوصول إلى دليل المستخدمين.")
            }
            else -> {
                UserDirectoryServerException("تعذر تحديث دليل المستخدمين من الخادم حاليًا.")
            }
        }
    }
}
