package com.example.data.remote

import com.example.domain.model.Administration
import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.AdministrationValidationResult
import com.example.security.AdministrationValidator
import com.example.security.EmployeeIdAuthMapper
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

internal data class RawAdministrationDocument(
    val documentId: String,
    val administrationId: String?,
    val name: String?,
    val managerName: String?,
    val contactInfo: String?,
    val isActive: Boolean?
)

internal interface AdministrationFirestoreGateway {
    suspend fun listAdministrations(): List<RawAdministrationDocument>
    suspend fun listActiveAdministrations(): List<RawAdministrationDocument> =
        listAdministrations().filter { it.isActive == true }
    suspend fun getAdministration(administrationId: String): RawAdministrationDocument?
    suspend fun createAdministration(administrationId: String, data: Map<String, Any>)
    suspend fun updateAdministration(administrationId: String, data: Map<String, Any>)
}

private class FirebaseAdministrationFirestoreGateway(
    private val firestore: FirebaseFirestore
) : AdministrationFirestoreGateway {
    override suspend fun listAdministrations(): List<RawAdministrationDocument> {
        val snapshot = firestore.collection("administrations")
            .get(Source.SERVER)
            .await()
        return snapshot.documents.map(::mapSnapshotToRaw)
    }

    override suspend fun listActiveAdministrations(): List<RawAdministrationDocument> {
        val snapshot = firestore.collection("administrations")
            .whereEqualTo("isActive", true)
            .get(Source.SERVER)
            .await()
        return snapshot.documents.map(::mapSnapshotToRaw)
    }

    private fun mapSnapshotToRaw(doc: com.google.firebase.firestore.DocumentSnapshot): RawAdministrationDocument {
        return RawAdministrationDocument(
            documentId = doc.id,
            administrationId = doc.getString("administrationId"),
            name = doc.getString("name"),
            managerName = doc.getString("managerName"),
            contactInfo = doc.getString("contactInfo"),
            isActive = doc.getBoolean("isActive")
        )
    }

    override suspend fun getAdministration(administrationId: String): RawAdministrationDocument? {
        val doc = firestore.collection("administrations")
            .document(administrationId)
            .get(Source.SERVER)
            .await()
        if (!doc.exists()) return null
        return RawAdministrationDocument(
            documentId = doc.id,
            administrationId = doc.getString("administrationId"),
            name = doc.getString("name"),
            managerName = doc.getString("managerName"),
            contactInfo = doc.getString("contactInfo"),
            isActive = doc.getBoolean("isActive")
        )
    }

    override suspend fun createAdministration(administrationId: String, data: Map<String, Any>) {
        firestore.collection("administrations").document(administrationId).set(data).await()
    }

    override suspend fun updateAdministration(administrationId: String, data: Map<String, Any>) {
        firestore.collection("administrations").document(administrationId).update(data).await()
    }
}

class AdministrationRemoteDataSource internal constructor(
    private val gateway: AdministrationFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider? = null,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) {
    internal constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider? = null,
        userRemoteDataSource: UserDirectoryRemoteSource? = null
    ) : this(
        gateway = FirebaseAdministrationFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider,
        userRemoteDataSource = userRemoteDataSource ?: UserRemoteDataSource(firestore)
    )

    private suspend fun verifyCallerFromServer(): User {
        val sessionProvider = authSessionProvider
            ?: throw SecurityException("لا يمكن التحقق من جلسة المصادقة على الخادم لإدارة الإدارات.")
        val userRemote = userRemoteDataSource
            ?: throw SecurityException("مصدر التحقق من صلاحيات المستخدم غير متاح للوصول إلى الإدارات.")

        val session = when (val snapshot = sessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val msg = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة قيد التحقق السحابي؛ تعذر تنفيذ العملية قبل التحقق من الصلاحيات."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة بعد لحظات."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد للوصول إلى الإدارات التعليمية."
                }
                throw SecurityException(msg)
            }
        }

        val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: throw SecurityException("بريد جلسة المصادقة غير صالح.")
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            throw SecurityException("بريد جلسة المصادقة لا يطابق الصيغة المؤسسية المعتمدة.")
        }

        val profileResult = userRemote.fetchCallerProfile(empId)
        if (profileResult.isFailure) {
            throw (profileResult.exceptionOrNull()
                ?: PlanRemoteServerException("تعذر التحقق من صلاحيات المستخدم على الخادم."))
        }
        val profileData = profileResult.getOrNull()
            ?: throw SecurityException("تعذر قراءة الملف الوظيفي من الخادم.")
        val validation = UserProfileValidator.validate(
            data = profileData,
            expectedAuthUid = session.uid,
            expectedEmployeeId = empId,
            expectedInternalEmail = expectedEmail
        )
        return when (validation) {
            is UserProfileValidationResult.Valid -> validation.user
            is UserProfileValidationResult.Invalid -> throw SecurityException(validation.message)
        }
    }

    suspend fun fetchAdministrations(): Result<List<Administration>> {
        return try {
            val caller = verifyCallerFromServer()
            val rawList = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                gateway.listActiveAdministrations()
            } else {
                gateway.listAdministrations()
            }
            val list = rawList.mapNotNull { doc ->
                val id = doc.administrationId ?: doc.documentId
                val name = doc.name ?: return@mapNotNull null
                Administration(
                    administrationId = id,
                    name = name,
                    managerName = doc.managerName ?: "",
                    contactInfo = doc.contactInfo ?: "",
                    isActive = doc.isActive ?: true
                )
            }
            val scoped = when (caller.role) {
                UserRole.GENERAL_ADMIN -> list
                UserRole.GENERAL_SUPERVISOR ->
                    list.filter { it.isActive && it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID }
                UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR ->
                    list.filter { it.administrationId == caller.administrationId }
            }
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "administrations")
            Result.failure(e)
        }
    }

    suspend fun saveAdministration(admin: Administration, isNew: Boolean): Result<Unit> {
        return try {
            val caller = verifyCallerFromServer()
            if (caller.role != UserRole.GENERAL_ADMIN) {
                throw SecurityException("فقط المدير العام (GENERAL_ADMIN) يمكنه إضافة أو تعديل الإدارات التعليمية.")
            }

            val validation = AdministrationValidator.validate(
                administrationId = admin.administrationId,
                name = admin.name,
                managerName = admin.managerName,
                contactInfo = admin.contactInfo
            )
            if (validation is AdministrationValidationResult.Invalid) {
                throw IllegalArgumentException(validation.message)
            }

            val cleanId = admin.administrationId.trim()
            val existingRemote = gateway.getAdministration(cleanId)
            if (isNew && existingRemote != null) {
                throw IllegalArgumentException("الإدارة برقم المعرّف '$cleanId' موجودة مسبقًا على الخادم.")
            }
            if (!isNew && existingRemote == null) {
                throw IllegalArgumentException("الإدارة برقم المعرّف '$cleanId' غير موجودة على الخادم لتعديلها.")
            }

            val data = mutableMapOf<String, Any>(
                "administrationId" to cleanId,
                "name" to admin.name.trim(),
                "managerName" to admin.managerName.trim(),
                "contactInfo" to admin.contactInfo.trim(),
                "isActive" to admin.isActive,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (isNew) {
                data["createdAt"] = FieldValue.serverTimestamp()
                gateway.createAdministration(cleanId, data)
            } else {
                gateway.updateAdministration(cleanId, data)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "administrations/${admin.administrationId}")
            Result.failure(e)
        }
    }
}

