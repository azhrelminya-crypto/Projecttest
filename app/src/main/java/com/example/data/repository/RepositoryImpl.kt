package com.example.data.repository

import android.database.sqlite.SQLiteConstraintException
import com.example.data.local.AdministrationEntity
import com.example.data.local.LocalVisitAtomicSaveResult
import com.example.data.local.MonthlyPlanDao
import com.example.data.local.MonthlyPlanEntity
import com.example.data.local.PlanAssignmentDao
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.PlanHistoryDao
import com.example.data.local.SchoolEntity
import com.example.data.local.SupervisionDao
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.data.local.VisitApprovalEntity
import com.example.data.local.VisitEntity
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanRemoteConflictException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteServerException
import com.example.data.remote.PlanRemoteValidationException
import com.example.data.remote.SchoolRemoteDataSource
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.UserDirectoryServerException
import com.example.data.remote.VisitApprovalRemoteDataSource
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.remote.VisitSyncEngine
import com.example.domain.model.AdminNotesUpdate
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApproval
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.model.isAnySupervisor
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.MonthlyPlanRepository
import com.example.domain.repository.PlanAssignmentRepository
import com.example.domain.repository.PlanHistoryRepository
import com.example.domain.repository.SaveVisitFailureReason
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.domain.repository.VisitSyncSummary
import com.example.domain.repository.VisitSyncWorkEnqueuer
import com.example.security.AdministrationValidationResult
import com.example.security.AdministrationValidator
import com.example.security.EmployeeIdAuthMapper
import com.example.security.PlanDateUtils
import com.example.security.PlanValidationError
import com.example.security.PlanValidationResult
import com.example.security.PlanValidator
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.example.security.VisitValidationResult
import com.example.security.VisitValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

internal class UserRepositoryImpl(
    private val userDao: UserDao,
    private val authSessionProvider: AuthSessionProvider? = null,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) : UserRepository {
    override suspend fun getUser(employeeId: String): User? {
        val entity = userDao.getUser(employeeId) ?: return null
        return entityToDomainOrNull(entity)
    }

    override suspend fun saveVerifiedUser(verifiedUser: ServerVerifiedUser) {
        userDao.insertUser(domainToEntity(verifiedUser.user))
    }

    override suspend fun updateLocalVerificationFlags(
        employeeId: String,
        isActive: Boolean?,
        isApproved: Boolean?
    ) {
        val existing = userDao.getUser(employeeId) ?: return
        userDao.updateVerificationFlags(
            employeeId = employeeId,
            isActive = isActive ?: existing.isActive,
            isApproved = isApproved ?: existing.isApproved
        )
    }

    override fun getUsers(roleFilter: UserRole?, administrationFilter: String?): Flow<List<User>> {
        return userDao.getAllUsers().map { entities ->
            val session = (authSessionProvider?.getSessionSnapshot() as? AuthSessionSnapshot.Authenticated)?.session
                ?: return@map emptyList()
            val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
                ?: return@map emptyList()
            val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
            if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
                return@map emptyList()
            }

            val currentUser = userDao.getUser(empId) ?: return@map emptyList()
            if (currentUser.uid != session.uid ||
                currentUser.employeeId != empId ||
                currentUser.internalEmail != expectedEmail
            ) {
                return@map emptyList()
            }

            val currentRole = UserRole.entries.firstOrNull { it.name == currentUser.role }
                ?: return@map emptyList()
            if (!currentUser.isActive ||
                !currentUser.isApproved ||
                !EmployeeIdAuthMapper.isValidAdministrationBinding(currentRole, currentUser.administrationId)
            ) {
                return@map emptyList()
            }

            val allUsers = entities.mapNotNull(::entityToDomainOrNull)
            when (currentRole) {
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> emptyList()
                UserRole.ADMINISTRATION_MANAGER -> {
                    allUsers.filter {
                        it.role == UserRole.SUPERVISOR && it.administrationId == currentUser.administrationId
                    }
                }
                UserRole.GENERAL_ADMIN -> {
                    var filtered = allUsers
                    if (roleFilter != null) {
                        filtered = filtered.filter { it.role == roleFilter }
                    }
                    if (!administrationFilter.isNullOrBlank() && administrationFilter != "ALL") {
                        filtered = filtered.filter { it.administrationId == administrationFilter }
                    }
                    filtered
                }
            }
        }
    }

    override suspend fun refreshUsers(): Result<Unit> {
        val session = when (val snapshot = authSessionProvider?.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val message = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة قيد التحقق السحابي حاليًا؛ تعذر تحديث دليل المستخدمين."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة بعد لحظات."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد لتحديث دليل المستخدمين."
                }
                return Result.failure(UserDirectoryPermissionException(message))
            }
            null -> return Result.failure(
                UserDirectoryPermissionException("يجب تسجيل الدخول بحساب معتمد لتحديث دليل المستخدمين.")
            )
        }

        val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: return Result.failure(UserDirectoryPermissionException("بريد جلسة المصادقة غير صالح."))
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            return Result.failure(UserDirectoryPermissionException("بريد جلسة المصادقة غير مطابق للصيغة المعتمدة."))
        }

        val remote = userRemoteDataSource
        if (remote == null) {
            val localUser = userDao.getUser(empId)
                ?: return Result.failure(UserDirectoryPermissionException("الملف الوظيفي غير موجود محليًا."))
            val localRole = UserRole.entries.firstOrNull { it.name == localUser.role }
                ?: return Result.failure(UserDirectoryPermissionException("الدور الوظيفي غير معروف."))
            if (localUser.uid != session.uid ||
                localUser.internalEmail != expectedEmail ||
                !localUser.isActive ||
                !localUser.isApproved ||
                localRole.isAnySupervisor
            ) {
                return Result.failure(UserDirectoryPermissionException("ليس لديك صلاحية للوصول إلى دليل المستخدمين."))
            }
            return Result.success(Unit)
        }

        val profileResult = remote.fetchCallerProfile(empId)
        if (profileResult.isFailure) {
            val error = profileResult.exceptionOrNull()
                ?: UserDirectoryServerException("تعذر التحقق من الصلاحيات عبر الخادم.")
            if (error is UserDirectoryNetworkException) {
                val localUser = userDao.getUser(empId)
                val localRole = localUser?.let { row -> UserRole.entries.firstOrNull { it.name == row.role } }
                if (localUser == null ||
                    localUser.uid != session.uid ||
                    localUser.internalEmail != expectedEmail ||
                    !localUser.isActive ||
                    !localUser.isApproved ||
                    localRole == null ||
                    localRole.isAnySupervisor
                ) {
                    return Result.failure(
                        UserDirectoryPermissionException("ليس لديك صلاحية للوصول إلى دليل المستخدمين.")
                    )
                }
            }
            return Result.failure(error)
        }

        val snapshotData = profileResult.getOrNull()
            ?: return Result.failure(UserDirectoryServerException("تعذر قراءة الملف الوظيفي من الخادم."))

        val validation = UserProfileValidator.validate(
            data = snapshotData,
            expectedAuthUid = session.uid,
            expectedEmployeeId = empId,
            expectedInternalEmail = expectedEmail
        )
        if (validation is UserProfileValidationResult.Invalid) {
            if (snapshotData.exists &&
                snapshotData.uid == session.uid &&
                snapshotData.employeeId == empId
            ) {
                updateLocalVerificationFlags(
                    employeeId = empId,
                    isActive = snapshotData.isActive ?: false,
                    isApproved = snapshotData.isApproved ?: false
                )
            }
            return Result.failure(UserDirectoryPermissionException(validation.message))
        }

        val verifiedCaller = (validation as UserProfileValidationResult.Valid).user
        userDao.insertUser(domainToEntity(verifiedCaller))

        if (verifiedCaller.role.isAnySupervisor) {
            return Result.failure(
                UserDirectoryPermissionException("الموجه لا يملك صلاحية عرض أو تحديث دليل المستخدمين.")
            )
        }

        val fetchResult = remote.fetchUsers(
            requesterRole = verifiedCaller.role,
            requesterAdministrationId = verifiedCaller.administrationId
        )
        if (fetchResult.isFailure) {
            return Result.failure(
                fetchResult.exceptionOrNull()
                    ?: UserDirectoryServerException("تعذر جلب بيانات المستخدمين من الخادم.")
            )
        }

        return try {
            val list = fetchResult.getOrNull()
                ?: return Result.failure(UserDirectoryServerException("تعذر قراءة قائمة المستخدمين من الخادم."))

            when (verifiedCaller.role) {
                UserRole.GENERAL_ADMIN -> {
                    userDao.replaceAllUsers(list.map(::domainToEntity))
                }
                UserRole.ADMINISTRATION_MANAGER -> {
                    val scopedSupervisors = list.filter {
                        it.role == UserRole.SUPERVISOR && it.administrationId == verifiedCaller.administrationId
                    }
                    userDao.replaceSupervisorsForAdministration(
                        administrationId = verifiedCaller.administrationId,
                        supervisors = scopedSupervisors.map(::domainToEntity)
                    )
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                    return Result.failure(
                        UserDirectoryPermissionException("الموجه لا يملك صلاحية عرض أو تحديث دليل المستخدمين.")
                    )
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(UserDirectoryServerException("تعذر تحديث التخزين المحلي لدليل المستخدمين.", e))
        }
    }

    private fun entityToDomainOrNull(e: UserEntity): User? {
        val role = UserRole.entries.firstOrNull { it.name == e.role } ?: return null
        return User(
            uid = e.uid,
            employeeId = e.employeeId,
            fullName = e.fullName,
            role = role,
            administrationId = e.administrationId,
            specialization = e.specialization,
            phone = e.phone,
            internalEmail = e.internalEmail,
            isActive = e.isActive,
            isApproved = e.isApproved,
            createdAt = e.createdAt
        )
    }

    private fun domainToEntity(u: User): UserEntity {
        return UserEntity(
            employeeId = u.employeeId,
            uid = u.uid,
            fullName = u.fullName,
            role = u.role.name,
            administrationId = u.administrationId,
            specialization = u.specialization,
            phone = u.phone,
            internalEmail = u.internalEmail,
            isActive = u.isActive,
            isApproved = u.isApproved,
            createdAt = u.createdAt
        )
    }
}

internal class SupervisionRepositoryImpl(
    private val supervisionDao: SupervisionDao,
    private val userRepository: UserRepository,
    private val authSessionProvider: AuthSessionProvider,
    private val administrationRemoteDataSource: AdministrationRemoteDataSource? = null,
    private val schoolRemoteDataSource: SchoolRemoteDataSource? = null,
    private val visitRemoteDataSource: VisitRemoteDataSource? = null,
    private val visitSyncEngine: VisitSyncEngine? = null,
    private val visitSyncWorkEnqueuer: VisitSyncWorkEnqueuer? = null,
    private val visitApprovalRemoteDataSource: VisitApprovalRemoteDataSource? = null,
    private val planAssignmentDao: PlanAssignmentDao? = null
) : SupervisionRepository {
    private val visitSaveMutex = Mutex()

    override fun getVisits(): Flow<List<Visit>> {
        return supervisionDao.getAllVisits().map { list ->
            list.map { e ->
                Visit(
                    visitId = e.visitId,
                    uid = e.uid,
                    employeeId = e.employeeId,
                    supervisorName = e.supervisorName,
                    administrationId = e.administrationId,
                    schoolId = e.schoolId,
                    schoolName = e.schoolName,
                    planId = e.planId,
                    assignmentId = e.assignmentId,
                    visitDate = e.visitDate,
                    latitude = e.latitude,
                    longitude = e.longitude,
                    gpsAccuracyMeters = e.gpsAccuracyMeters,
                    googleMapsUrl = e.googleMapsUrl,
                    notes = e.notes,
                    status = e.status,
                    isExempted = e.isExempted,
                    createdAt = e.createdAt,
                    syncStatus = e.syncStatus
                )
            }
        }
    }

    override fun observeVisitApprovals(): Flow<List<VisitApproval>> {
        return supervisionDao.getAllVisitApprovals().map { list ->
            list.map { e ->
                VisitApproval(
                    visitId = e.visitId,
                    assignmentId = e.assignmentId,
                    planId = e.planId,
                    schoolId = e.schoolId,
                    supervisorId = e.supervisorId,
                    administrationId = e.administrationId,
                    decision = e.decision,
                    notes = e.notes,
                    approvedBy = e.approvedBy,
                    approvedByUid = e.approvedByUid,
                    approvedByRole = e.approvedByRole,
                    createdAt = e.createdAt
                )
            }
        }
    }

    override suspend fun saveVisit(visit: Visit, assignmentStatus: String?): SaveVisitResult {
        val session = when (val snapshot = authSessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val (reason, message) = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        SaveVisitFailureReason.PENDING_AUTH_VERIFICATION to
                            "جلسة المصادقة الحالية لا تزال بانتظار التحقق السحابي؛ تعذر حفظ الزيارة قبل استقرار الحساب."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        SaveVisitFailureReason.AUTH_OPERATION_IN_PROGRESS to
                            "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى الانتظار حتى تستقر الجلسة قبل حفظ الزيارة."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        SaveVisitFailureReason.UNAUTHENTICATED to
                            "يجب تسجيل الدخول بحساب Firebase مصادق عليه قبل حفظ زيارة جديدة."
                }
                return SaveVisitResult.Rejected(
                    reason = reason,
                    message = message
                )
            }
        }

        val sessionEmployeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.INVALID_AUTH_SESSION,
                message = "جلسة المصادقة الحالية لا تحمل بريدًا مؤسسيًا صالحًا."
            )

        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(sessionEmployeeId)
        if (session.email != expectedEmail) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.INVALID_AUTH_SESSION,
                message = "البريد المؤسسي في جلسة المصادقة غير مطابق للصيغة القياسية المعتمدة."
            )
        }

        val verifiedUser = userRepository.getUser(sessionEmployeeId)
            ?: return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.VERIFIED_USER_NOT_FOUND,
                message = "لا يوجد ملف وظيفي موثق محليًا للمستخدم الحالي؛ أعد التحقق من الجلسة."
            )

        if (verifiedUser.uid != session.uid ||
            verifiedUser.employeeId != sessionEmployeeId ||
            verifiedUser.internalEmail != expectedEmail
        ) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.USER_IDENTITY_MISMATCH,
                message = "بيانات الملف الوظيفي الموثق لا تتطابق مع جلسة Firebase Auth الحالية."
            )
        }

        if (!verifiedUser.role.isAnySupervisor ||
            !verifiedUser.isActive ||
            !verifiedUser.isApproved ||
            !EmployeeIdAuthMapper.isValidAdministrationBinding(verifiedUser.role, verifiedUser.administrationId)
        ) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.UNAUTHORIZED_USER,
                message = "الحساب الحالي غير نشط أو غير معتمد أو لا يملك صلاحية موجه لحفظ الزيارات."
            )
        }

        val validation = VisitValidator.validateForAuthenticatedSave(
            visit = visit,
            verifiedUser = verifiedUser,
            currentAuthUid = session.uid,
            assignmentStatus = assignmentStatus
        )

        if (validation is VisitValidationResult.Invalid) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.VALIDATION_FAILED,
                message = validation.message,
                validationErrors = validation.errors
            )
        }

        val entity = VisitEntity(
            visitId = visit.visitId,
            uid = visit.uid,
            employeeId = visit.employeeId,
            supervisorName = visit.supervisorName.trim(),
            administrationId = visit.administrationId,
            schoolId = visit.schoolId,
            schoolName = visit.schoolName.trim(),
            planId = visit.planId,
            assignmentId = visit.assignmentId,
            visitDate = visit.visitDate,
            latitude = visit.latitude,
            longitude = visit.longitude,
            gpsAccuracyMeters = visit.gpsAccuracyMeters,
            googleMapsUrl = visit.googleMapsUrl,
            notes = visit.notes,
            status = visit.status,
            isExempted = visit.isExempted,
            createdAt = visit.createdAt,
            syncStatus = visit.syncStatus
        )

        return visitSaveMutex.withLock {
            try {
                when (val outcome = supervisionDao.saveVisitAtomicallyIfEligible(entity)) {
                    LocalVisitAtomicSaveResult.Saved -> {
                        visitSyncWorkEnqueuer?.enqueuePendingVisitSyncIfNeeded()
                        SaveVisitResult.Success
                    }
                    is LocalVisitAtomicSaveResult.DuplicateVisitId ->
                        rejectExistingConflict(existing = outcome.existing, incoming = entity)
                    is LocalVisitAtomicSaveResult.AssignmentAlreadyApproved ->
                        SaveVisitResult.Rejected(
                            reason = SaveVisitFailureReason.ASSIGNMENT_ALREADY_APPROVED,
                            message = "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
                        )
                    is LocalVisitAtomicSaveResult.AssignmentClosedOrExempted ->
                        if (outcome.status == PlanAssignmentStatus.COMPLETED) {
                            SaveVisitResult.Rejected(
                                reason = SaveVisitFailureReason.ASSIGNMENT_ALREADY_APPROVED,
                                message = "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
                            )
                        } else {
                            SaveVisitResult.Rejected(
                                reason = SaveVisitFailureReason.VALIDATION_FAILED,
                                message = "لا يمكن تسجيل أو حفظ زيارة لتكليف معفى."
                            )
                        }
                    is LocalVisitAtomicSaveResult.ActiveVisitConflict -> {
                        val existingVisit = outcome.existingVisit
                        if (existingVisit.status == VisitStatus.APPROVED) {
                            SaveVisitResult.Rejected(
                                reason = SaveVisitFailureReason.ASSIGNMENT_ALREADY_APPROVED,
                                message = "تم اعتماد زيارة سابقة لهذا التكليف بالفعل، وأُغلق التكليف نهائيًا ولا يمكن تسجيل زيارة جديدة."
                            )
                        } else {
                            SaveVisitResult.Rejected(
                                reason = SaveVisitFailureReason.ACTIVE_VISIT_ALREADY_EXISTS,
                                message = "هذا التكليف لديه بالفعل زيارة مسجلة بانتظار المراجعة والاعتماد (${existingVisit.visitId})، ولا يمكن تسجيل زيارة أخرى قبل صدور قرار رفض رسمي."
                            )
                        }
                    }
                }
            } catch (_: SQLiteConstraintException) {
                val latestExisting = supervisionDao.getVisitById(visit.visitId)
                if (latestExisting != null) {
                    rejectExistingConflict(existing = latestExisting, incoming = entity)
                } else {
                    SaveVisitResult.Rejected(
                        reason = SaveVisitFailureReason.DUPLICATE_VISIT_ID,
                        message = "رفض الحفظ لمنع استبدال سجل زيارة موجود بنفس المعرّف."
                    )
                }
            }
        }
    }

    override suspend fun refreshVisits(administrationId: String?): Result<Unit> {
        val remote = visitRemoteDataSource
            ?: return Result.failure(SecurityException("تعذر التحقق السحابي من بيانات الزيارات؛ الخدمة البعيدة غير متاحة."))
        val cleanAdminFilter = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val result = remote.fetchVisits(cleanAdminFilter)
        if (result.isFailure) {
            return Result.failure(result.exceptionOrNull() ?: Exception("Unknown error"))
        }
        val visitDtos = result.getOrNull().orEmpty()
        val entities = visitDtos.map { v ->
            VisitEntity(
                visitId = v.visitId,
                uid = v.uid,
                employeeId = v.employeeId,
                supervisorName = v.supervisorName,
                administrationId = v.administrationId,
                schoolId = v.schoolId,
                schoolName = v.schoolName,
                planId = v.planId,
                assignmentId = v.assignmentId,
                visitDate = v.visitDate,
                latitude = v.latitude,
                longitude = v.longitude,
                gpsAccuracyMeters = v.gpsAccuracyMeters,
                googleMapsUrl = v.googleMapsUrl,
                notes = v.notes,
                status = v.status,
                isExempted = v.isExempted,
                createdAt = v.createdAt,
                syncStatus = VisitSyncStatus.SYNCED
            )
        }
        return try {
            if (entities.isNotEmpty()) {
                supervisionDao.mergeRemoteVisits(entities)
            }
            val approvalsResult = remote.fetchVisitApprovals(cleanAdminFilter)
            if (approvalsResult.isFailure) {
                return Result.failure(
                    Exception(
                        "تعذر مزامنة قرارات اعتماد الزيارات بالكامل؛ تم الاحتفاظ بالزيارات المنزلة محليًا.",
                        approvalsResult.exceptionOrNull()
                    )
                )
            }
            val approvalEntities = approvalsResult.getOrNull().orEmpty().map { a ->
                VisitApprovalEntity(
                    visitId = a.visitId,
                    assignmentId = a.assignmentId,
                    planId = a.planId,
                    schoolId = a.schoolId,
                    supervisorId = a.supervisorId,
                    administrationId = a.administrationId,
                    decision = a.decision,
                    notes = a.notes,
                    approvedBy = a.approvedBy,
                    approvedByUid = a.approvedByUid,
                    approvedByRole = a.approvedByRole,
                    createdAt = a.createdAt
                )
            }
            if (approvalEntities.isNotEmpty()) {
                supervisionDao.upsertVisitApprovals(approvalEntities)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun submitVisitDecision(
        visit: Visit,
        decision: String,
        notes: String?
    ): Result<VisitApproval> {
        val remote = visitApprovalRemoteDataSource
            ?: return Result.failure(SecurityException("تعذر التحقق السحابي لاعتماد أو رفض الزيارات؛ الخدمة البعيدة غير متاحة."))
        val assignmentId = visit.assignmentId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Result.failure(IllegalArgumentException("الزيارة غير مرتبطة بتكليف صالح."))

        val result = remote.submitVisitDecisionAtomicDetailed(
            visitId = visit.visitId,
            assignmentId = assignmentId,
            planId = visit.planId,
            schoolId = visit.schoolId,
            supervisorId = visit.employeeId,
            administrationId = visit.administrationId,
            decision = decision,
            notes = notes
        )
        if (result.isFailure) {
            return Result.failure(result.exceptionOrNull() ?: Exception("تعذر تسجيل القرار الإداري للزيارة."))
        }

        val commitResult = result.getOrNull()
            ?: return Result.failure(IllegalStateException("استجابة غير مكتملة بعد تسجيل القرار الإداري."))
        val approval = commitResult.approval

        try {
            supervisionDao.upsertVisitApprovals(
                listOf(
                    VisitApprovalEntity(
                        visitId = approval.visitId,
                        assignmentId = approval.assignmentId,
                        planId = approval.planId,
                        schoolId = approval.schoolId,
                        supervisorId = approval.supervisorId,
                        administrationId = approval.administrationId,
                        decision = approval.decision,
                        notes = approval.notes,
                        approvedBy = approval.approvedBy,
                        approvedByUid = approval.approvedByUid,
                        approvedByRole = approval.approvedByRole,
                        createdAt = approval.createdAt
                    )
                )
            )
            if (approval.decision == VisitApprovalDecision.APPROVED && planAssignmentDao != null) {
                val updatedAssignment = commitResult.completedAssignment
                val entityToPersist = if (updatedAssignment != null) {
                    PlanAssignmentEntity(
                        assignmentId = updatedAssignment.assignmentId,
                        planId = updatedAssignment.planId,
                        administrationId = updatedAssignment.administrationId,
                        supervisorId = updatedAssignment.supervisorId,
                        schoolId = updatedAssignment.schoolId,
                        targetDate = updatedAssignment.targetDate,
                        status = updatedAssignment.status,
                        version = updatedAssignment.version,
                        completedVisitId = updatedAssignment.completedVisitId,
                        updatedAt = updatedAssignment.updatedAt
                    )
                } else {
                    planAssignmentDao.getAssignmentById(assignmentId)?.let { existing ->
                        existing.copy(
                            status = PlanAssignmentStatus.COMPLETED,
                            completedVisitId = approval.visitId,
                            version = (existing.version ?: 1) + 1,
                            updatedAt = approval.createdAt
                        )
                    }
                }
                if (entityToPersist != null) {
                    planAssignmentDao.reconcileServerCommittedAssignment(entityToPersist)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Remote transaction committed atomically; never report local cache failure as remote failure.
        }

        return Result.success(approval)
    }

    override suspend fun syncPendingVisits(): Result<VisitSyncSummary> {
        val engine = visitSyncEngine
            ?: return Result.failure(SecurityException("محرك مزامنة الزيارات غير متاح."))
        return engine.syncPendingVisits()
    }

    override fun isTrustedServerTimeSupported(): Boolean {
        return visitSyncEngine?.isTrustedServerTimeSupported() == true
    }

    private fun rejectExistingConflict(existing: VisitEntity, incoming: VisitEntity): SaveVisitResult.Rejected {
        if (existing.uid != incoming.uid ||
            existing.employeeId != incoming.employeeId ||
            existing.administrationId != incoming.administrationId
        ) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.EXISTING_VISIT_IDENTITY_CONFLICT,
                message = "ممنوع استبدال سجل زيارة موجود بسجل تختلف هويته أو هوية منشئه."
            )
        }

        if (existing != incoming) {
            return SaveVisitResult.Rejected(
                reason = SaveVisitFailureReason.EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
                message = "ممنوع تعديل بيانات أو حقول سجل زيارة موجود محليًا."
            )
        }

        return SaveVisitResult.Rejected(
            reason = SaveVisitFailureReason.DUPLICATE_VISIT_ID,
            message = "سجل الزيارة موجود مسبقًا ولا يُسمح بالاستبدال الصامت."
        )
    }

    override fun getAdministrations(): Flow<List<Administration>> {
        return supervisionDao.getAdministrations().map { list ->
            list.map { Administration(it.administrationId, it.name, it.managerName, it.contactInfo, it.isActive) }
        }
    }

    override suspend fun refreshAdministrations(): Result<Unit> {
        val remote = administrationRemoteDataSource
            ?: return Result.failure(SecurityException("تعذر التحقق السحابي من بيانات الإدارات التعليمية؛ الخدمة البعيدة غير متاحة."))
        val result = remote.fetchAdministrations()
        if (result.isFailure) {
            return Result.failure(result.exceptionOrNull() ?: Exception("Unknown error"))
        }
        return try {
            val entities = result.getOrNull().orEmpty().map { admin ->
                AdministrationEntity(
                    administrationId = admin.administrationId,
                    name = admin.name,
                    managerName = admin.managerName,
                    contactInfo = admin.contactInfo,
                    isActive = admin.isActive
                )
            }
            supervisionDao.replaceAllAdministrations(entities)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit> {
        val remote = administrationRemoteDataSource
            ?: return Result.failure(SecurityException("تعذر التحقق السحابي من صلاحيات حفظ الإدارة التعليمية دون الاتصال بالخادم."))

        val validation = AdministrationValidator.validate(
            administrationId = administration.administrationId,
            name = administration.name,
            managerName = administration.managerName,
            contactInfo = administration.contactInfo
        )
        if (validation is AdministrationValidationResult.Invalid) {
            return Result.failure(IllegalArgumentException(validation.message))
        }

        val normalized = Administration(
            administrationId = administration.administrationId.trim(),
            name = administration.name.trim(),
            managerName = administration.managerName.trim(),
            contactInfo = administration.contactInfo.trim(),
            isActive = administration.isActive
        )

        val remoteResult = remote.saveAdministration(normalized, isNew)
        if (remoteResult.isFailure) {
            return Result.failure(remoteResult.exceptionOrNull() ?: Exception("فشل الحفظ السحابي في Firestore."))
        }

        val entity = AdministrationEntity(
            administrationId = normalized.administrationId,
            name = normalized.name,
            managerName = normalized.managerName,
            contactInfo = normalized.contactInfo,
            isActive = normalized.isActive
        )

        try {
            supervisionDao.insertAdministration(entity)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Cloud save committed; do not mark a committed server operation as failed because local cache threw
        }
        return Result.success(Unit)
    }

    override fun getSchools(administrationId: String?): Flow<List<School>> {
        val flow = if (administrationId.isNullOrBlank() || administrationId == "ALL") {
            supervisionDao.getAllSchools()
        } else {
            supervisionDao.getSchools(administrationId)
        }
        return flow.map { list ->
            list.map { e ->
                School(
                    schoolId = e.schoolId,
                    name = e.name,
                    type = e.type,
                    administrationId = e.administrationId,
                    address = e.address,
                    latitude = e.latitude,
                    longitude = e.longitude,
                    isActive = e.isActive
                )
            }
        }
    }

    override suspend fun refreshSchools(administrationId: String?): Result<Unit> {
        val remote = schoolRemoteDataSource
            ?: return Result.failure(SecurityException("تعذر التحقق السحابي من بيانات المدارس؛ الخدمة البعيدة غير متاحة."))
        val cleanAdminFilter = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val result = remote.fetchSchools(cleanAdminFilter)
        if (result.isFailure) {
            return Result.failure(result.exceptionOrNull() ?: Exception("Unknown error"))
        }
        return try {
            val entities = result.getOrNull().orEmpty()
                .filter { cleanAdminFilter == null || it.administrationId == cleanAdminFilter }
                .map { school ->
                    SchoolEntity(
                        schoolId = school.schoolId,
                        name = school.name,
                        type = school.type,
                        administrationId = school.administrationId,
                        address = school.address,
                        latitude = school.latitude,
                        longitude = school.longitude,
                        isActive = school.isActive
                    )
                }
            if (cleanAdminFilter == null) {
                supervisionDao.replaceAllSchools(entities)
            } else {
                supervisionDao.replaceSchoolsForAdministration(cleanAdminFilter, entities)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> {
        val remote = schoolRemoteDataSource
            ?: return Result.failure(SecurityException("تعذر التحقق السحابي من صلاحيات حفظ المدرسة دون الاتصال بالخادم."))

        val validation = SchoolValidator.validate(
            schoolId = school.schoolId,
            name = school.name,
            type = school.type,
            administrationId = school.administrationId,
            address = school.address,
            latitude = school.latitude,
            longitude = school.longitude
        )
        if (validation is SchoolValidationResult.Invalid) {
            return Result.failure(IllegalArgumentException(validation.message))
        }

        val normalized = School(
            schoolId = school.schoolId.trim(),
            name = school.name.trim(),
            type = school.type,
            administrationId = school.administrationId.trim(),
            address = school.address.trim(),
            latitude = school.latitude,
            longitude = school.longitude,
            isActive = school.isActive
        )

        val remoteResult = remote.saveSchool(normalized, isNew)
        if (remoteResult.isFailure) {
            return Result.failure(remoteResult.exceptionOrNull() ?: Exception("فشل الحفظ السحابي للمدرسة في Firestore."))
        }

        val entity = SchoolEntity(
            schoolId = normalized.schoolId,
            name = normalized.name,
            type = normalized.type,
            administrationId = normalized.administrationId,
            address = normalized.address,
            latitude = normalized.latitude,
            longitude = normalized.longitude,
            isActive = normalized.isActive
        )

        try {
            supervisionDao.insertSchool(entity)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Cloud save committed; do not mark a committed server operation as failed because local cache threw
        }
        return Result.success(Unit)
    }

    override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> {
        return supervisionDao.getMonthlyPlans(administrationId).map { list ->
            list.map {
                MonthlyPlan(
                    planId = it.planId,
                    month = it.month,
                    year = it.year,
                    administrationId = it.administrationId,
                    supervisorId = it.supervisorId,
                    status = it.status,
                    version = it.version,
                    adminNotes = it.adminNotes,
                    createdBy = it.createdBy,
                    createdAt = it.createdAt,
                    updatedAt = it.updatedAt
                )
            }
        }
    }
}

internal class MonthlyPlanRepositoryImpl(
    private val monthlyPlanDao: MonthlyPlanDao,
    private val userDao: UserDao,
    private val authSessionProvider: AuthSessionProvider,
    private val monthlyPlanRemoteDataSource: MonthlyPlanRemoteDataSource,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null,
    private val planAssignmentDao: PlanAssignmentDao? = null
) : MonthlyPlanRepository {

    private val cacheMutex = Mutex()
    private var cacheMutationSeq = 0L
    private val committedUpdatesSinceSeq = linkedMapOf<String, Pair<Long, MonthlyPlanEntity>>()
    private val pendingLocalSync = linkedMapOf<String, MonthlyPlanEntity>()

    private suspend fun flushPendingPlansLocked() {
        if (pendingLocalSync.isEmpty()) return
        val iterator = pendingLocalSync.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            try {
                monthlyPlanDao.insertMonthlyPlan(entry.value)
                iterator.remove()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Retain pending plan sync for next cache flush
            }
        }
    }

    private suspend fun persistCommittedPlanLocally(plan: MonthlyPlan) {
        val entity = plan.toEntity()
        cacheMutex.withLock {
            flushPendingPlansLocked()
            cacheMutationSeq += 1L
            committedUpdatesSinceSeq[plan.planId] = cacheMutationSeq to entity
            if (committedUpdatesSinceSeq.size > 200) {
                val oldestKey = committedUpdatesSinceSeq.keys.firstOrNull()
                if (oldestKey != null) committedUpdatesSinceSeq.remove(oldestKey)
            }
            try {
                monthlyPlanDao.insertMonthlyPlan(entity)
                pendingLocalSync.remove(plan.planId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                pendingLocalSync[plan.planId] = entity
            }
        }
    }

    override fun observeMonthlyPlans(
        administrationId: String?,
        supervisorId: String?
    ): Flow<List<MonthlyPlan>> {
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        return combine(monthlyPlanDao.getAllMonthlyPlans(), userDao.getAllUsers()) { entities, users ->
            val caller = PlanRepositoryAuthSupport.resolveVerifiedLocalCaller(authSessionProvider, users)
                ?: return@combine emptyList()

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                    val expectedAdmin = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                        OrgConstants.MINYA_AZHARI_ZONE_ID
                    } else {
                        caller.administrationId
                    }
                    if (cleanAdminId != null && cleanAdminId != expectedAdmin) {
                        return@combine emptyList()
                    }
                    if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                        return@combine emptyList()
                    }
                }
            }

            PlanFirestoreSupport.enforceMonthlyPlanScope(entities.map { it.toDomain() }, caller)
                .filter { plan ->
                    (cleanAdminId == null || plan.administrationId == cleanAdminId) &&
                        (cleanSupervisorId == null || plan.supervisorId == cleanSupervisorId)
                }
        }
    }

    override fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlan?> {
        val trimmedPlanId = planId.trim()
        if (!PlanValidator.isValidId(trimmedPlanId)) {
            return flowOf(null)
        }
        return combine(monthlyPlanDao.observeMonthlyPlanById(trimmedPlanId), userDao.getAllUsers()) { entity, users ->
            val caller = PlanRepositoryAuthSupport.resolveVerifiedLocalCaller(authSessionProvider, users)
                ?: return@combine null
            val plan = entity?.toDomain() ?: return@combine null
            PlanFirestoreSupport.enforceMonthlyPlanScope(listOf(plan), caller).firstOrNull()
        }
    }

    override suspend fun refreshMonthlyPlans(
        administrationId: String?,
        supervisorId: String?
    ): Result<Unit> {
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        when (caller.role) {
            UserRole.GENERAL_ADMIN -> Unit
            UserRole.ADMINISTRATION_MANAGER -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("مدير الإدارة لا يملك صلاحية تحديث خطط إدارة تعليمية أخرى.")
                    )
                }
            }
            UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                val expectedAdmin = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                    OrgConstants.MINYA_AZHARI_ZONE_ID
                } else {
                    caller.administrationId
                }
                if (cleanAdminId != null && cleanAdminId != expectedAdmin) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية تحديث خطط جهة أو إدارة تعليمية أخرى.")
                    )
                }
                if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية تحديث خطط موجه آخر.")
                    )
                }
            }
        }

        val seqBefore = cacheMutex.withLock {
            flushPendingPlansLocked()
            cacheMutationSeq
        }

        val remoteResult = monthlyPlanRemoteDataSource.fetchMonthlyPlans(
            administrationIdFilter = cleanAdminId,
            supervisorIdFilter = cleanSupervisorId
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث الخطط الشهرية من الخادم.")
            )
        }

        return try {
            val fetched = remoteResult.getOrNull().orEmpty()
            val fetchedScoped = PlanFirestoreSupport.enforceMonthlyPlanScope(fetched, caller)

            cacheMutex.withLock {
                val mergedById = linkedMapOf<String, MonthlyPlanEntity>()
                fetchedScoped.forEach { plan ->
                    mergedById[plan.planId] = plan.toEntity()
                }

                fun matchesRefreshScope(entity: MonthlyPlanEntity): Boolean {
                    val scoped = PlanFirestoreSupport.enforceMonthlyPlanScope(listOf(entity.toDomain()), caller)
                    if (scoped.isEmpty()) return false
                    return (cleanAdminId == null || entity.administrationId == cleanAdminId) &&
                        (cleanSupervisorId == null || entity.supervisorId == cleanSupervisorId)
                }

                committedUpdatesSinceSeq.values.forEach { (seq, committedEntity) ->
                    if (seq > seqBefore && matchesRefreshScope(committedEntity)) {
                        val existing = mergedById[committedEntity.planId]
                        if (existing == null || committedEntity.version >= existing.version) {
                            mergedById[committedEntity.planId] = committedEntity
                        }
                    }
                }

                pendingLocalSync.values.forEach { pendingEntity ->
                    if (matchesRefreshScope(pendingEntity)) {
                        val existing = mergedById[pendingEntity.planId]
                        if (existing == null || pendingEntity.version >= existing.version) {
                            mergedById[pendingEntity.planId] = pendingEntity
                        }
                    }
                }

                val mergedEntities = mergedById.values.toList()
                when (caller.role) {
                    UserRole.GENERAL_ADMIN -> {
                        when {
                            cleanAdminId == null && cleanSupervisorId == null -> {
                                monthlyPlanDao.replaceAllMonthlyPlans(mergedEntities)
                            }
                            cleanAdminId != null && cleanSupervisorId == null -> {
                                monthlyPlanDao.replaceMonthlyPlansForAdministration(cleanAdminId, mergedEntities)
                            }
                            cleanAdminId != null && cleanSupervisorId != null -> {
                                monthlyPlanDao.replaceMonthlyPlansForSupervisor(cleanAdminId, cleanSupervisorId, mergedEntities)
                            }
                            else -> {
                                monthlyPlanDao.replaceMonthlyPlansBySupervisorOnly(cleanSupervisorId!!, mergedEntities)
                            }
                        }
                    }
                    UserRole.ADMINISTRATION_MANAGER -> {
                        if (cleanSupervisorId == null) {
                            monthlyPlanDao.replaceMonthlyPlansForAdministration(caller.administrationId, mergedEntities)
                        } else {
                            monthlyPlanDao.replaceMonthlyPlansForSupervisor(
                                administrationId = caller.administrationId,
                                supervisorId = cleanSupervisorId,
                                plans = mergedEntities
                            )
                        }
                    }
                    UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                        monthlyPlanDao.replaceMonthlyPlansForSupervisor(
                            administrationId = caller.administrationId,
                            supervisorId = caller.employeeId,
                            plans = mergedEntities
                        )
                    }
                }

                fetchedScoped.forEach { fetchedPlan ->
                    val pending = pendingLocalSync[fetchedPlan.planId]
                    if (pending != null && fetchedPlan.version >= pending.version) {
                        pendingLocalSync.remove(fetchedPlan.planId)
                    }
                }
                Result.success(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ الخطط الشهرية محليًا.", e))
        }
    }

    override suspend fun fetchMonthlyPlanDetails(planId: String): Result<MonthlyPlan?> {
        val trimmedPlanId = planId.trim()
        if (!PlanValidator.isValidId(trimmedPlanId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        val seqBefore = cacheMutex.withLock {
            flushPendingPlansLocked()
            cacheMutationSeq
        }

        val remoteResult = monthlyPlanRemoteDataSource.fetchMonthlyPlanById(trimmedPlanId)
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر جلب تفاصيل الخطة الشهرية من الخادم.")
            )
        }

        val fetchedPlan = remoteResult.getOrNull() ?: return Result.success(null)
        val scopedPlan = PlanFirestoreSupport.enforceMonthlyPlanScope(listOf(fetchedPlan), caller).firstOrNull()
            ?: return Result.failure(
                PlanRemotePermissionException("ليس لديك صلاحية عرض هذه الخطة الشهرية.")
            )

        val effectivePlan = cacheMutex.withLock {
            val concurrent = committedUpdatesSinceSeq[trimmedPlanId]
            val winner = if (concurrent != null && concurrent.first > seqBefore && concurrent.second.version >= scopedPlan.version) {
                concurrent.second.toDomain()
            } else {
                scopedPlan
            }
            try {
                monthlyPlanDao.insertMonthlyPlan(winner.toEntity())
                pendingLocalSync.remove(trimmedPlanId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                pendingLocalSync[trimmedPlanId] = winner.toEntity()
            }
            winner
        }
        return Result.success(effectivePlan)
    }

    override suspend fun createMonthlyPlan(
        plan: MonthlyPlan,
        details: String,
        historyId: String?
    ): Result<MonthlyPlan> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        val validation = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
            if (plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
                plan.supervisorId != caller.employeeId
            ) {
                return Result.failure(
                    PlanRemotePermissionException(
                        "الموجه العام يمكنه فقط إنشاء خطة شهرية لنفسه تابعة لمنطقة المنيا الأزهرية."
                    )
                )
            }
            PlanValidator.validateZoneSelfPlanForCreation(plan, caller)
        } else {
            try {
                PlanFirestoreSupport.requireWriteAuthority(caller, plan.administrationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result.failure(e)
            }
            PlanValidator.validatePlanForCreation(plan, caller.employeeId)
        }
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }

        val remoteResult = monthlyPlanRemoteDataSource.createMonthlyPlan(
            plan = plan,
            details = details,
            historyId = historyId
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر إنشاء الخطة الشهرية على الخادم.")
            )
        }

        val createdPlan = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد إنشاء الخطة الشهرية."))

        persistCommittedPlanLocally(createdPlan)
        return Result.success(createdPlan)
    }

    override suspend fun createZonePlanWithAssignments(
        plan: MonthlyPlan,
        assignments: List<PlanAssignment>,
        details: String,
        historyId: String?
    ): Result<Pair<MonthlyPlan, List<PlanAssignment>>> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }
        if (caller.role != UserRole.GENERAL_SUPERVISOR ||
            plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
            plan.supervisorId != caller.employeeId
        ) {
            return Result.failure(
                PlanRemotePermissionException(
                    "الموجه العام يمكنه فقط إنشاء خطة شهرية لنفسه تابعة لمنطقة المنيا الأزهرية."
                )
            )
        }
        val validation = PlanValidator.validateZoneSelfPlanForCreation(plan, caller)
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }
        val remoteResult = monthlyPlanRemoteDataSource.createZonePlanWithAssignments(
            plan = plan,
            assignments = assignments,
            details = details,
            historyId = historyId
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر إنشاء الخطة الشهرية والتكليفات بشكل ذري على الخادم.")
            )
        }
        val (committedPlan, committedAssignments) = remoteResult.getOrThrow()
        persistCommittedPlanLocally(committedPlan)
        val asgDao = planAssignmentDao
        if (asgDao != null) {
            for (asg in committedAssignments) {
                try {
                    asgDao.reconcileServerCommittedAssignment(asg.toEntity())
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Server is already committed atomically; next refresh reconciles Room.
                }
            }
        }
        return Result.success(committedPlan to committedAssignments)
    }

    override suspend fun updateMonthlyPlan(
        plan: MonthlyPlan,
        expectedVersion: Int,
        details: String,
        historyId: String?
    ): Result<MonthlyPlan> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        if (caller.role == UserRole.GENERAL_SUPERVISOR) {
            if (plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
                plan.supervisorId != caller.employeeId
            ) {
                return Result.failure(
                    PlanRemotePermissionException(
                        "الموجه العام يمكنه فقط تعديل خطته الشهرية التابعة لمنطقة المنيا الأزهرية."
                    )
                )
            }
        } else {
            try {
                PlanFirestoreSupport.requireWriteAuthority(caller, plan.administrationId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return Result.failure(e)
            }
        }

        if (expectedVersion < 1) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            )
        }

        val validation = PlanValidator.validatePlanForUpdate(plan)
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }
        if (caller.role == UserRole.GENERAL_SUPERVISOR &&
            plan.status !in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES
        ) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "لا يملك الموجه العام صلاحية اعتماد أو إغلاق الخطة الشهرية.",
                    validationErrors = listOf(PlanValidationError.INVALID_STATUS_TRANSITION)
                )
            )
        }

        val remoteResult = monthlyPlanRemoteDataSource.updateMonthlyPlan(
            plan = plan,
            expectedVersion = expectedVersion,
            details = details,
            historyId = historyId
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث الخطة الشهرية على الخادم.")
            )
        }

        val updatedPlan = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد تحديث الخطة الشهرية."))

        persistCommittedPlanLocally(updatedPlan)
        return Result.success(updatedPlan)
    }

    override suspend fun changeMonthlyPlanStatus(
        planId: String,
        expectedAdministrationId: String,
        targetStatus: String,
        expectedVersion: Int,
        adminNotes: String?,
        details: String,
        historyId: String?,
        adminNotesUpdate: AdminNotesUpdate
    ): Result<MonthlyPlan> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        try {
            PlanFirestoreSupport.requireWriteAuthority(caller, expectedAdministrationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }

        if (!PlanValidator.isValidId(planId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }
        if (expectedVersion < 1) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            )
        }
        if (targetStatus !in MonthlyPlanStatus.ALL) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "حالة الخطة الشهرية غير صالحة.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_STATUS)
                )
            )
        }
        if ((adminNotesUpdate is AdminNotesUpdate.Set && adminNotesUpdate.notes.trim().length > 500) ||
            (adminNotes != null && adminNotes.trim().length > 500)
        ) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "ملاحظات الإدارة يجب ألا تتجاوز 500 حرف.",
                    validationErrors = listOf(PlanValidationError.INVALID_ADMIN_NOTES)
                )
            )
        }

        val remoteResult = monthlyPlanRemoteDataSource.changeMonthlyPlanStatus(
            planId = planId,
            expectedAdministrationId = expectedAdministrationId,
            targetStatus = targetStatus,
            expectedVersion = expectedVersion,
            adminNotes = adminNotes,
            details = details,
            historyId = historyId,
            adminNotesUpdate = adminNotesUpdate
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تغيير حالة الخطة الشهرية على الخادم.")
            )
        }

        val updatedPlan = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد تغيير حالة الخطة الشهرية."))

        persistCommittedPlanLocally(updatedPlan)
        return Result.success(updatedPlan)
    }
}

internal class PlanAssignmentRepositoryImpl(
    private val planAssignmentDao: PlanAssignmentDao,
    private val userDao: UserDao,
    private val authSessionProvider: AuthSessionProvider,
    private val planAssignmentRemoteDataSource: PlanAssignmentRemoteDataSource,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) : PlanAssignmentRepository {

    private val cacheMutex = Mutex()
    private var cacheMutationSeq = 0L
    private val committedUpdatesSinceSeq = linkedMapOf<String, Pair<Long, PlanAssignmentEntity>>()
    private val pendingLocalSync = linkedMapOf<String, PlanAssignmentEntity>()

    private suspend fun flushPendingAssignmentsLocked() {
        if (pendingLocalSync.isEmpty()) return
        val iterator = pendingLocalSync.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            try {
                planAssignmentDao.reconcileServerCommittedAssignment(entry.value)
                iterator.remove()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep queued for subsequent Room retry
            }
        }
    }

    private suspend fun persistCommittedAssignmentLocally(assignment: PlanAssignment) {
        val entity = assignment.toEntity()
        cacheMutex.withLock {
            flushPendingAssignmentsLocked()
            cacheMutationSeq += 1L
            committedUpdatesSinceSeq[assignment.assignmentId] = cacheMutationSeq to entity
            if (committedUpdatesSinceSeq.size > 400) {
                val oldestKey = committedUpdatesSinceSeq.keys.firstOrNull()
                if (oldestKey != null) committedUpdatesSinceSeq.remove(oldestKey)
            }
            try {
                planAssignmentDao.reconcileServerCommittedAssignment(entity)
                pendingLocalSync.remove(assignment.assignmentId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                pendingLocalSync[assignment.assignmentId] = entity
            }
        }
    }

    private fun mergeConcurrentAssignments(
        fetchedScoped: List<PlanAssignment>,
        caller: User,
        seqBefore: Long,
        planIdFilter: String?,
        adminIdFilter: String?,
        supervisorIdFilter: String?
    ): List<PlanAssignmentEntity> {
        val mergedById = linkedMapOf<String, PlanAssignmentEntity>()
        fetchedScoped.forEach { assignment ->
            mergedById[assignment.assignmentId] = assignment.toEntity()
        }

        fun matchesScope(entity: PlanAssignmentEntity): Boolean {
            val scoped = PlanFirestoreSupport.enforcePlanAssignmentScope(listOf(entity.toDomain()), caller)
            if (scoped.isEmpty()) return false
            return (planIdFilter == null || entity.planId == planIdFilter) &&
                (adminIdFilter == null || entity.administrationId == adminIdFilter) &&
                (supervisorIdFilter == null || entity.supervisorId == supervisorIdFilter)
        }

        committedUpdatesSinceSeq.values.forEach { (seq, committedEntity) ->
            if (seq > seqBefore && matchesScope(committedEntity)) {
                val existing = mergedById[committedEntity.assignmentId]
                val committedVer = committedEntity.version ?: 1
                val existingVer = existing?.version ?: 1
                if (existing == null || committedVer >= existingVer) {
                    mergedById[committedEntity.assignmentId] = committedEntity
                }
            }
        }

        pendingLocalSync.values.forEach { pendingEntity ->
            if (matchesScope(pendingEntity)) {
                val existing = mergedById[pendingEntity.assignmentId]
                val pendingVer = pendingEntity.version ?: 1
                val existingVer = existing?.version ?: 1
                if (existing == null || pendingVer >= existingVer) {
                    mergedById[pendingEntity.assignmentId] = pendingEntity
                }
            }
        }

        return mergedById.values.toList()
    }

    override fun observeAssignments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): Flow<List<PlanAssignment>> {
        val cleanPlanId = planId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        return combine(planAssignmentDao.getAllAssignments(), userDao.getAllUsers()) { entities, users ->
            val caller = PlanRepositoryAuthSupport.resolveVerifiedLocalCaller(authSessionProvider, users)
                ?: return@combine emptyList()

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                }
                UserRole.SUPERVISOR -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                    if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                        return@combine emptyList()
                    }
                }
                UserRole.GENERAL_SUPERVISOR -> {
                    if (cleanAdminId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                        return@combine emptyList()
                    }
                    if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                        return@combine emptyList()
                    }
                }
            }

            PlanFirestoreSupport.enforcePlanAssignmentScope(entities.map { it.toDomain() }, caller)
                .filter { assignment ->
                    (cleanPlanId == null || assignment.planId == cleanPlanId) &&
                        (cleanAdminId == null || assignment.administrationId == cleanAdminId) &&
                        (cleanSupervisorId == null || assignment.supervisorId == cleanSupervisorId)
                }
        }
    }

    override suspend fun refreshAssignments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): Result<Unit> {
        val cleanPlanId = planId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorId?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        when (caller.role) {
            UserRole.GENERAL_ADMIN -> Unit
            UserRole.ADMINISTRATION_MANAGER -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("مدير الإدارة لا يملك صلاحية تحديث تكليفات إدارة تعليمية أخرى.")
                    )
                }
            }
            UserRole.SUPERVISOR -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية تحديث تكليفات إدارة تعليمية أخرى.")
                    )
                }
                if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية تحديث تكليفات موجه آخر.")
                    )
                }
            }
            UserRole.GENERAL_SUPERVISOR -> {
                if (cleanAdminId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                    return Result.failure(
                        PlanRemotePermissionException("التكليفات ترتبط بالإدارة التعليمية الأصلية للمعهد وليس بمنطقة المنيا الأزهرية مباشرة.")
                    )
                }
                if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه العام لا يملك صلاحية تحديث تكليفات موجه آخر.")
                    )
                }
            }
        }

        val seqBefore = cacheMutex.withLock {
            flushPendingAssignmentsLocked()
            cacheMutationSeq
        }

        val remoteResult = planAssignmentRemoteDataSource.fetchAssignments(
            planIdFilter = cleanPlanId,
            administrationIdFilter = cleanAdminId,
            supervisorIdFilter = cleanSupervisorId
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث تكليفات الخطط من الخادم.")
            )
        }

        return try {
            val fetched = remoteResult.getOrNull().orEmpty()
            val fetchedScoped = PlanFirestoreSupport.enforcePlanAssignmentScope(fetched, caller)

            cacheMutex.withLock {
                val scopedEntities = mergeConcurrentAssignments(
                    fetchedScoped = fetchedScoped,
                    caller = caller,
                    seqBefore = seqBefore,
                    planIdFilter = cleanPlanId,
                    adminIdFilter = cleanAdminId,
                    supervisorIdFilter = cleanSupervisorId
                )

                when (caller.role) {
                    UserRole.GENERAL_ADMIN -> {
                        when {
                            cleanPlanId == null && cleanAdminId == null && cleanSupervisorId == null -> {
                                planAssignmentDao.replaceAllAssignments(scopedEntities)
                            }
                            cleanPlanId != null && cleanAdminId == null && cleanSupervisorId == null -> {
                                planAssignmentDao.replaceAssignmentsForPlan(cleanPlanId, scopedEntities)
                            }
                            cleanPlanId == null && cleanAdminId != null && cleanSupervisorId == null -> {
                                planAssignmentDao.replaceAssignmentsForAdministration(cleanAdminId, scopedEntities)
                            }
                            cleanPlanId == null && cleanAdminId == null && cleanSupervisorId != null -> {
                                planAssignmentDao.replaceAssignmentsBySupervisorOnly(cleanSupervisorId, scopedEntities)
                            }
                            cleanPlanId != null && cleanAdminId != null && cleanSupervisorId == null -> {
                                planAssignmentDao.replaceAssignmentsForPlanInAdministration(
                                    planId = cleanPlanId,
                                    administrationId = cleanAdminId,
                                    assignments = scopedEntities
                                )
                            }
                            cleanPlanId != null && cleanAdminId == null && cleanSupervisorId != null -> {
                                planAssignmentDao.replaceAssignmentsForPlanAndSupervisor(
                                    planId = cleanPlanId,
                                    supervisorId = cleanSupervisorId,
                                    assignments = scopedEntities
                                )
                            }
                            cleanPlanId == null && cleanAdminId != null && cleanSupervisorId != null -> {
                                planAssignmentDao.replaceAssignmentsForSupervisor(
                                    administrationId = cleanAdminId,
                                    supervisorId = cleanSupervisorId,
                                    assignments = scopedEntities
                                )
                            }
                            else -> {
                                planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                                    planId = cleanPlanId!!,
                                    administrationId = cleanAdminId!!,
                                    supervisorId = cleanSupervisorId!!,
                                    assignments = scopedEntities
                                )
                            }
                        }
                    }
                    UserRole.ADMINISTRATION_MANAGER -> {
                        when {
                            cleanPlanId == null && cleanSupervisorId == null -> {
                                planAssignmentDao.replaceAssignmentsForAdministration(
                                    administrationId = caller.administrationId,
                                    assignments = scopedEntities
                                )
                            }
                            cleanPlanId != null && cleanSupervisorId == null -> {
                                planAssignmentDao.replaceAssignmentsForPlanInAdministration(
                                    planId = cleanPlanId,
                                    administrationId = caller.administrationId,
                                    assignments = scopedEntities
                                )
                            }
                            cleanPlanId == null && cleanSupervisorId != null -> {
                                planAssignmentDao.replaceAssignmentsForSupervisor(
                                    administrationId = caller.administrationId,
                                    supervisorId = cleanSupervisorId,
                                    assignments = scopedEntities
                                )
                            }
                            else -> {
                                planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                                    planId = cleanPlanId!!,
                                    administrationId = caller.administrationId,
                                    supervisorId = cleanSupervisorId!!,
                                    assignments = scopedEntities
                                )
                            }
                        }
                    }
                    UserRole.SUPERVISOR -> {
                        if (cleanPlanId == null) {
                            planAssignmentDao.replaceAssignmentsForSupervisor(
                                administrationId = caller.administrationId,
                                supervisorId = caller.employeeId,
                                assignments = scopedEntities
                            )
                        } else {
                            planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                                planId = cleanPlanId,
                                administrationId = caller.administrationId,
                                supervisorId = caller.employeeId,
                                assignments = scopedEntities
                            )
                        }
                    }
                    UserRole.GENERAL_SUPERVISOR -> {
                        when {
                            cleanPlanId == null && cleanAdminId == null -> {
                                planAssignmentDao.replaceAssignmentsBySupervisorOnly(
                                    supervisorId = caller.employeeId,
                                    assignments = scopedEntities
                                )
                            }
                            cleanPlanId != null && cleanAdminId == null -> {
                                planAssignmentDao.replaceAssignmentsForPlanAndSupervisor(
                                    planId = cleanPlanId,
                                    supervisorId = caller.employeeId,
                                    assignments = scopedEntities
                                )
                            }
                            cleanPlanId == null && cleanAdminId != null -> {
                                planAssignmentDao.replaceAssignmentsForSupervisor(
                                    administrationId = cleanAdminId,
                                    supervisorId = caller.employeeId,
                                    assignments = scopedEntities
                                )
                            }
                            else -> {
                                planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                                    planId = cleanPlanId!!,
                                    administrationId = cleanAdminId!!,
                                    supervisorId = caller.employeeId,
                                    assignments = scopedEntities
                                )
                            }
                        }
                    }
                }

                fetchedScoped.forEach { fetchedAsg ->
                    val pending = pendingLocalSync[fetchedAsg.assignmentId]
                    if (pending != null && (fetchedAsg.version ?: 1) >= (pending.version ?: 1)) {
                        pendingLocalSync.remove(fetchedAsg.assignmentId)
                    }
                }
                Result.success(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ تكليفات الخطط محليًا.", e))
        }
    }

    override suspend fun fetchAssignmentsForPlan(planId: String): Result<List<PlanAssignment>> {
        val trimmedPlanId = planId.trim()
        if (!PlanValidator.isValidId(trimmedPlanId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        val seqBefore = cacheMutex.withLock {
            flushPendingAssignmentsLocked()
            cacheMutationSeq
        }

        val remoteResult = planAssignmentRemoteDataSource.fetchAssignments(planIdFilter = trimmedPlanId)
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر جلب تكليفات الخطة من الخادم.")
            )
        }

        return try {
            val scoped = PlanFirestoreSupport.enforcePlanAssignmentScope(remoteResult.getOrNull().orEmpty(), caller)
            cacheMutex.withLock {
                val entities = mergeConcurrentAssignments(
                    fetchedScoped = scoped,
                    caller = caller,
                    seqBefore = seqBefore,
                    planIdFilter = trimmedPlanId,
                    adminIdFilter = null,
                    supervisorIdFilter = null
                )
                when (caller.role) {
                    UserRole.GENERAL_ADMIN -> {
                        planAssignmentDao.replaceAssignmentsForPlan(trimmedPlanId, entities)
                    }
                    UserRole.ADMINISTRATION_MANAGER -> {
                        planAssignmentDao.replaceAssignmentsForPlanInAdministration(
                            planId = trimmedPlanId,
                            administrationId = caller.administrationId,
                            assignments = entities
                        )
                    }
                    UserRole.SUPERVISOR -> {
                        planAssignmentDao.replaceAssignmentsForPlanInAdministrationForSupervisor(
                            planId = trimmedPlanId,
                            administrationId = caller.administrationId,
                            supervisorId = caller.employeeId,
                            assignments = entities
                        )
                    }
                    UserRole.GENERAL_SUPERVISOR -> {
                        planAssignmentDao.replaceAssignmentsForPlanAndSupervisor(
                            planId = trimmedPlanId,
                            supervisorId = caller.employeeId,
                            assignments = entities
                        )
                    }
                }
                scoped.forEach { fetchedAsg ->
                    val pending = pendingLocalSync[fetchedAsg.assignmentId]
                    if (pending != null && (fetchedAsg.version ?: 1) >= (pending.version ?: 1)) {
                        pendingLocalSync.remove(fetchedAsg.assignmentId)
                    }
                }
                Result.success(entities.map { it.toDomain() })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ تكليفات الخطة محليًا.", e))
        }
    }

    override suspend fun createAssignment(
        assignment: PlanAssignment,
        details: String,
        historyId: String?
    ): Result<PlanAssignment> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        when (caller.role) {
            UserRole.GENERAL_ADMIN, UserRole.ADMINISTRATION_MANAGER -> {
                try {
                    assignment.administrationId
                        ?.takeIf { PlanValidator.isValidNonAllAdministrationId(it) }
                        ?.let { PlanFirestoreSupport.requireWriteAuthority(caller, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return Result.failure(e)
                }
            }
            UserRole.GENERAL_SUPERVISOR -> {
                if (assignment.supervisorId != caller.employeeId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه العام يمكنه فقط إضافة تكليفات لخطته الخاصة.")
                    )
                }
            }
            UserRole.SUPERVISOR -> {
                return Result.failure(
                    PlanRemotePermissionException("الموجه لا يملك صلاحية إنشاء أو تعديل الخطط الشهرية أو التكليفات أو سجل التغييرات.")
                )
            }
        }

        val validation = PlanValidator.validateAssignmentForCreation(assignment)
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }

        val remoteResult = planAssignmentRemoteDataSource.createAssignment(
            assignment = assignment,
            details = details,
            historyId = historyId
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر إنشاء التكليف على الخادم.")
            )
        }

        val created = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد إنشاء التكليف."))

        persistCommittedAssignmentLocally(created)
        return Result.success(created)
    }

    override suspend fun updateAssignment(
        assignment: PlanAssignment,
        expectedVersion: Int,
        details: String,
        historyId: String?
    ): Result<PlanAssignment> {
        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        when (caller.role) {
            UserRole.GENERAL_ADMIN, UserRole.ADMINISTRATION_MANAGER -> {
                try {
                    assignment.administrationId
                        ?.takeIf { PlanValidator.isValidNonAllAdministrationId(it) }
                        ?.let { PlanFirestoreSupport.requireWriteAuthority(caller, it) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return Result.failure(e)
                }
            }
            UserRole.GENERAL_SUPERVISOR -> {
                if (assignment.supervisorId != caller.employeeId) {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه العام يمكنه فقط تعديل تكليفات خطته الخاصة.")
                    )
                }
            }
            UserRole.SUPERVISOR -> {
                return Result.failure(
                    PlanRemotePermissionException("الموجه لا يملك صلاحية إنشاء أو تعديل الخطط الشهرية أو التكليفات أو سجل التغييرات.")
                )
            }
        }

        val existingLocal = try {
            planAssignmentDao.getAssignmentById(assignment.assignmentId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val validation = PlanValidator.validateAssignmentForUpdate(
            assignment = assignment,
            currentServerStatus = existingLocal?.status
        )
        if (validation is PlanValidationResult.Invalid) {
            return Result.failure(PlanRemoteValidationException(validation.message, validation.errors))
        }
        if (expectedVersion < 1) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            )
        }

        val remoteResult = planAssignmentRemoteDataSource.updateAssignment(
            assignment = assignment,
            expectedVersion = expectedVersion,
            details = details,
            historyId = historyId
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث التكليف على الخادم.")
            )
        }

        val updated = remoteResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("استجابة غير مكتملة بعد تحديث التكليف."))

        persistCommittedAssignmentLocally(updated)
        return Result.success(updated)
    }
}

internal class PlanHistoryRepositoryImpl(
    private val planHistoryDao: PlanHistoryDao,
    private val userDao: UserDao,
    private val authSessionProvider: AuthSessionProvider,
    private val planHistoryRemoteDataSource: PlanHistoryRemoteDataSource,
    private val userRemoteDataSource: UserDirectoryRemoteSource? = null
) : PlanHistoryRepository {

    override fun observePlanHistory(
        planId: String?,
        administrationId: String?
    ): Flow<List<PlanHistory>> {
        val cleanPlanId = planId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }

        return combine(planHistoryDao.getAllPlanHistory(), userDao.getAllUsers()) { entities, users ->
            val caller = PlanRepositoryAuthSupport.resolveVerifiedLocalCaller(authSessionProvider, users)
                ?: return@combine emptyList()

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> Unit
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        return@combine emptyList()
                    }
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> return@combine emptyList()
            }

            PlanFirestoreSupport.enforcePlanHistoryScope(entities.map { it.toDomain() }, caller)
                .filter { entry ->
                    (cleanPlanId == null || entry.planId == cleanPlanId) &&
                        (cleanAdminId == null || entry.administrationId == cleanAdminId)
                }
        }
    }

    override suspend fun refreshPlanHistory(
        planId: String?,
        administrationId: String?
    ): Result<Unit> {
        val cleanPlanId = planId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationId?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }

        val callerResult = PlanRepositoryAuthSupport.verifyCallerFromServer(
            authSessionProvider = authSessionProvider,
            userDao = userDao,
            userRemoteDataSource = userRemoteDataSource
        )
        val caller = callerResult.getOrElse { return Result.failure(it) }

        when (caller.role) {
            UserRole.GENERAL_ADMIN -> Unit
            UserRole.ADMINISTRATION_MANAGER -> {
                if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                    return Result.failure(
                        PlanRemotePermissionException("مدير الإدارة لا يملك صلاحية قراءة سجل تغييرات إدارة أخرى.")
                    )
                }
            }
            UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                return Result.failure(
                    PlanRemotePermissionException("الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية.")
                )
            }
        }

        val remoteResult = planHistoryRemoteDataSource.fetchPlanHistory(
            planIdFilter = cleanPlanId,
            administrationIdFilter = cleanAdminId
        )
        if (remoteResult.isFailure) {
            return Result.failure(
                remoteResult.exceptionOrNull()
                    ?: PlanRemoteServerException("تعذر تحديث سجل تغييرات الخطط من الخادم.")
            )
        }

        return try {
            val scopedEntities = PlanFirestoreSupport.enforcePlanHistoryScope(remoteResult.getOrNull().orEmpty(), caller)
                .map { it.toEntity() }

            when (caller.role) {
                UserRole.GENERAL_ADMIN -> {
                    when {
                        cleanPlanId == null && cleanAdminId == null -> {
                            planHistoryDao.replaceAllHistory(scopedEntities)
                        }
                        cleanPlanId != null && cleanAdminId == null -> {
                            planHistoryDao.replaceHistoryForPlan(cleanPlanId, scopedEntities)
                        }
                        cleanPlanId == null && cleanAdminId != null -> {
                            planHistoryDao.replaceHistoryForAdministration(cleanAdminId, scopedEntities)
                        }
                        else -> {
                            planHistoryDao.replaceHistoryForPlanInAdministration(
                                planId = cleanPlanId!!,
                                administrationId = cleanAdminId!!,
                                entries = scopedEntities
                            )
                        }
                    }
                }
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanPlanId == null) {
                        planHistoryDao.replaceHistoryForAdministration(caller.administrationId, scopedEntities)
                    } else {
                        planHistoryDao.replaceHistoryForPlanInAdministration(
                            planId = cleanPlanId,
                            administrationId = caller.administrationId,
                            entries = scopedEntities
                        )
                    }
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                    return Result.failure(
                        PlanRemotePermissionException("الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية.")
                    )
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(PlanRemoteServerException("تعذر حفظ سجل تغييرات الخطط محليًا.", e))
        }
    }
}
