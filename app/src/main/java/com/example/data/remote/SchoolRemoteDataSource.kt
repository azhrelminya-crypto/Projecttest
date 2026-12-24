package com.example.data.remote

import com.example.domain.model.OrgConstants
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.EmployeeIdAuthMapper
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await

internal data class RawSchoolDocument(
    val documentId: String,
    val schoolId: String?,
    val name: String?,
    val type: String?,
    val administrationId: String?,
    val address: String?,
    val latitude: Double?,
    val longitude: Double?,
    val isActive: Boolean?
)

internal interface SchoolFirestoreGateway {
    suspend fun listSchools(administrationIdFilter: String?): List<RawSchoolDocument>
    suspend fun listSchoolsFiltered(
        administrationIdFilter: String?,
        typeFilter: String? = null,
        activeOnly: Boolean = false
    ): List<RawSchoolDocument> = listSchools(administrationIdFilter).filter {
        (typeFilter == null || it.type == typeFilter) && (!activeOnly || it.isActive == true)
    }
    suspend fun getSchool(schoolId: String): RawSchoolDocument?
    suspend fun administrationExists(administrationId: String): Boolean
    suspend fun createSchool(schoolId: String, data: Map<String, Any>)
    suspend fun updateSchool(schoolId: String, data: Map<String, Any>)
}

private class FirebaseSchoolFirestoreGateway(
    private val firestore: FirebaseFirestore
) : SchoolFirestoreGateway {
    override suspend fun listSchools(administrationIdFilter: String?): List<RawSchoolDocument> {
        return listSchoolsFiltered(administrationIdFilter, typeFilter = null, activeOnly = false)
    }

    override suspend fun listSchoolsFiltered(
        administrationIdFilter: String?,
        typeFilter: String?,
        activeOnly: Boolean
    ): List<RawSchoolDocument> {
        var query: com.google.firebase.firestore.Query = firestore.collection("schools")
        if (!administrationIdFilter.isNullOrBlank()) {
            query = query.whereEqualTo("administrationId", administrationIdFilter)
        }
        if (!typeFilter.isNullOrBlank()) {
            query = query.whereEqualTo("type", typeFilter)
        }
        if (activeOnly) {
            query = query.whereEqualTo("isActive", true)
        }
        val snapshot = query.get(Source.SERVER).await()
        return snapshot.documents.map { doc ->
            RawSchoolDocument(
                documentId = doc.id,
                schoolId = doc.getString("schoolId"),
                name = doc.getString("name"),
                type = doc.getString("type"),
                administrationId = doc.getString("administrationId"),
                address = doc.getString("address"),
                latitude = doc.getDouble("latitude"),
                longitude = doc.getDouble("longitude"),
                isActive = doc.getBoolean("isActive")
            )
        }
    }

    override suspend fun getSchool(schoolId: String): RawSchoolDocument? {
        val doc = firestore.collection("schools").document(schoolId).get(Source.SERVER).await()
        if (!doc.exists()) return null
        return RawSchoolDocument(
            documentId = doc.id,
            schoolId = doc.getString("schoolId"),
            name = doc.getString("name"),
            type = doc.getString("type"),
            administrationId = doc.getString("administrationId"),
            address = doc.getString("address"),
            latitude = doc.getDouble("latitude"),
            longitude = doc.getDouble("longitude"),
            isActive = doc.getBoolean("isActive")
        )
    }

    override suspend fun administrationExists(administrationId: String): Boolean {
        val snap = firestore.collection("administrations").document(administrationId).get(Source.SERVER).await()
        return snap.exists()
    }

    override suspend fun createSchool(schoolId: String, data: Map<String, Any>) {
        firestore.collection("schools").document(schoolId).set(data).await()
    }

    override suspend fun updateSchool(schoolId: String, data: Map<String, Any>) {
        firestore.collection("schools").document(schoolId).update(data).await()
    }
}

class SchoolRemoteDataSource internal constructor(
    private val gateway: SchoolFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider? = null,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) {
    internal constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider? = null,
        userRemoteDataSource: UserDirectoryRemoteSource? = null
    ) : this(
        gateway = FirebaseSchoolFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider,
        userRemoteDataSource = userRemoteDataSource ?: UserRemoteDataSource(firestore)
    )

    private suspend fun verifyCallerFromServer(): User {
        val sessionProvider = authSessionProvider
            ?: throw SecurityException("لا يمكن التحقق من جلسة المصادقة على الخادم لإدارة المدارس.")
        val userRemote = userRemoteDataSource
            ?: throw SecurityException("مصدر التحقق من صلاحيات المستخدم غير متاح للوصول إلى المدارس.")

        val session = when (val snapshot = sessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val msg = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة قيد التحقق السحابي؛ تعذر تنفيذ العملية قبل التحقق من الصلاحيات."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة بعد لحظات."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد للوصول إلى المدارس."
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

    suspend fun fetchSchools(administrationIdFilter: String? = null): Result<List<School>> {
        val cleanAdminId = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        return try {
            val caller = verifyCallerFromServer()
            val scopedAdminFilter = when (caller.role) {
                UserRole.GENERAL_ADMIN -> cleanAdminId
                UserRole.GENERAL_SUPERVISOR -> {
                    if (cleanAdminId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                        throw SecurityException("المعاهد تتبع الإدارات التعليمية الأصلية وليس منطقة المنيا الأزهرية مباشرة.")
                    }
                    cleanAdminId
                }
                UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        throw SecurityException("ليس لديك صلاحية للوصول إلى مدارس إدارة تعليمية أخرى.")
                    }
                    caller.administrationId
                }
            }

            val rawSchools = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                gateway.listSchoolsFiltered(
                    administrationIdFilter = scopedAdminFilter,
                    typeFilter = OrgConstants.INSTITUTE_TYPE,
                    activeOnly = true
                )
            } else {
                gateway.listSchools(scopedAdminFilter)
            }

            val list = rawSchools.mapNotNull { doc ->
                val id = doc.schoolId ?: doc.documentId
                val name = doc.name ?: return@mapNotNull null
                val administrationId = doc.administrationId ?: return@mapNotNull null
                School(
                    schoolId = id,
                    name = name,
                    type = doc.type ?: "SCHOOL",
                    administrationId = administrationId,
                    address = doc.address ?: "",
                    latitude = doc.latitude ?: 0.0,
                    longitude = doc.longitude ?: 0.0,
                    isActive = doc.isActive ?: true
                )
            }
            val strictlyScoped = when (caller.role) {
                UserRole.GENERAL_ADMIN -> list.filter { scopedAdminFilter == null || it.administrationId == scopedAdminFilter }
                UserRole.GENERAL_SUPERVISOR -> list.filter {
                    it.type == OrgConstants.INSTITUTE_TYPE &&
                        it.isActive &&
                        it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID &&
                        (scopedAdminFilter == null || it.administrationId == scopedAdminFilter)
                }
                UserRole.ADMINISTRATION_MANAGER, UserRole.SUPERVISOR -> list.filter { it.administrationId == caller.administrationId }
            }
            Result.success(strictlyScoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, "schools")
            Result.failure(e)
        }
    }

    suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> {
        return try {
            val caller = verifyCallerFromServer()
            val cleanSchoolId = school.schoolId.trim()
            val cleanAdminId = school.administrationId.trim()

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId.isNotEmpty() && !cleanAdminId.equals(caller.administrationId, ignoreCase = true)) {
                        throw SecurityException("مدير الإدارة يمكنه فقط إدارة المدارس التابعة لإدارته (${caller.administrationId}).")
                    }
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                    throw SecurityException("الموجهون لا يملكون صلاحية إضافة أو تعديل المدارس أو المعاهد.")
                }
            }

            val validation = SchoolValidator.validate(
                schoolId = cleanSchoolId,
                name = school.name,
                type = school.type,
                administrationId = cleanAdminId,
                address = school.address,
                latitude = school.latitude,
                longitude = school.longitude
            )
            if (validation is SchoolValidationResult.Invalid) {
                throw IllegalArgumentException(validation.message)
            }

            val existingRemote = gateway.getSchool(cleanSchoolId)
            if (isNew && existingRemote != null) {
                throw IllegalArgumentException("المدرسة برقم المعرّف '$cleanSchoolId' موجودة مسبقًا على الخادم.")
            }
            if (!isNew) {
                if (existingRemote == null) {
                    throw IllegalArgumentException("المدرسة برقم المعرّف '$cleanSchoolId' غير موجودة على الخادم لتعديلها.")
                }
                val existingAdminId = existingRemote.administrationId?.trim().orEmpty()
                if (existingAdminId.isEmpty()) {
                    throw IllegalArgumentException("بيانات المدرسة الحالية تحتوي على إدارة تعليمية مفقودة أو فارغة.")
                }
                if (caller.role == UserRole.ADMINISTRATION_MANAGER) {
                    if (!existingAdminId.equals(caller.administrationId, ignoreCase = true)) {
                        throw SecurityException("مدير الإدارة يمكنه فقط إدارة المدارس التابعة لإدارته (${caller.administrationId}).")
                    }
                    if (cleanAdminId.isNotEmpty() && !existingAdminId.equals(cleanAdminId, ignoreCase = true)) {
                        throw SecurityException("لا يمكن لمدير الإدارة نقل المدرسة إلى إدارة تعليمية أخرى.")
                    }
                }
                val existingType = existingRemote.type?.trim().orEmpty()
                if (existingType.isNotEmpty() && existingType != school.type) {
                    throw IllegalArgumentException(
                        "لا يمكن تغيير نوع المؤسسة (مدرسة/معهد) بعد إنشائها لحماية سلامة العلاقات والبيانات التاريخية."
                    )
                }
            }

            val targetAdminId = when {
                !isNew && existingRemote != null && existingRemote.administrationId?.trim().orEmpty().equals(cleanAdminId, ignoreCase = true) ->
                    existingRemote.administrationId!!.trim()
                caller.role == UserRole.GENERAL_ADMIN -> cleanAdminId
                isNew -> cleanAdminId
                else -> existingRemote?.administrationId?.trim() ?: cleanAdminId
            }

            if (!gateway.administrationExists(targetAdminId)) {
                throw IllegalArgumentException("الإدارة التعليمية المحددة '$targetAdminId' غير موجودة على الخادم.")
            }

            val data = mutableMapOf<String, Any>(
                "schoolId" to cleanSchoolId,
                "name" to school.name.trim(),
                "administrationId" to targetAdminId,
                "address" to school.address.trim(),
                "latitude" to school.latitude,
                "longitude" to school.longitude,
                "isActive" to school.isActive,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (isNew) {
                data["type"] = school.type
                data["createdAt"] = FieldValue.serverTimestamp()
                gateway.createSchool(cleanSchoolId, data)
            } else {
                gateway.updateSchool(cleanSchoolId, data)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, "schools/${school.schoolId}")
            Result.failure(e)
        }
    }
}

