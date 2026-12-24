package com.example.data.repository

import com.example.data.local.MonthlyPlanEntity
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.PlanHistoryEntity
import com.example.data.local.UserDao
import com.example.data.local.UserEntity
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteServerException
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.EmployeeIdAuthMapper
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import kotlinx.coroutines.CancellationException

internal fun MonthlyPlanEntity.toDomain(): MonthlyPlan {
    return MonthlyPlan(
        planId = planId,
        month = month,
        year = year,
        administrationId = administrationId,
        supervisorId = supervisorId,
        status = status,
        version = version,
        adminNotes = adminNotes,
        createdBy = createdBy,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}

internal fun MonthlyPlan.toEntity(): MonthlyPlanEntity {
    return MonthlyPlanEntity(
        planId = planId,
        month = month,
        year = year,
        administrationId = administrationId,
        supervisorId = supervisorId,
        status = status,
        version = version,
        adminNotes = adminNotes,
        createdBy = createdBy,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}

internal fun PlanAssignmentEntity.toDomain(): PlanAssignment {
    return PlanAssignment(
        assignmentId = assignmentId,
        planId = planId,
        administrationId = administrationId,
        supervisorId = supervisorId,
        schoolId = schoolId,
        targetDate = targetDate,
        status = status,
        version = version,
        completedVisitId = completedVisitId,
        updatedAt = updatedAt
    )
}

internal fun PlanAssignment.toEntity(): PlanAssignmentEntity {
    return PlanAssignmentEntity(
        assignmentId = assignmentId,
        planId = planId,
        administrationId = administrationId,
        supervisorId = supervisorId,
        schoolId = schoolId,
        targetDate = targetDate,
        status = status,
        version = version,
        completedVisitId = completedVisitId,
        updatedAt = updatedAt
    )
}

internal fun PlanHistoryEntity.toDomain(): PlanHistory {
    return PlanHistory(
        historyId = historyId,
        planId = planId,
        administrationId = administrationId,
        action = action,
        performedBy = performedBy,
        details = details,
        createdAt = createdAt
    )
}

internal fun PlanHistory.toEntity(): PlanHistoryEntity {
    return PlanHistoryEntity(
        historyId = historyId,
        planId = planId,
        administrationId = administrationId,
        action = action,
        performedBy = performedBy,
        details = details,
        createdAt = createdAt
    )
}

internal fun User.toEntity(): UserEntity {
    return UserEntity(
        employeeId = employeeId,
        uid = uid,
        fullName = fullName,
        role = role.name,
        administrationId = administrationId,
        specialization = specialization,
        phone = phone,
        internalEmail = internalEmail,
        isActive = isActive,
        isApproved = isApproved,
        createdAt = createdAt
    )
}

internal object PlanRepositoryAuthSupport {

    fun resolveVerifiedLocalCaller(
        authSessionProvider: AuthSessionProvider,
        users: List<UserEntity>
    ): User? {
        val session = (authSessionProvider.getSessionSnapshot() as? AuthSessionSnapshot.Authenticated)?.session
            ?: return null
        val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email) ?: return null
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            return null
        }

        val currentUser = users.firstOrNull { it.employeeId == empId } ?: return null
        if (currentUser.uid != session.uid ||
            currentUser.employeeId != empId ||
            currentUser.internalEmail != expectedEmail ||
            !currentUser.isActive ||
            !currentUser.isApproved
        ) {
            return null
        }

        val role = UserRole.entries.firstOrNull { it.name == currentUser.role } ?: return null
        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(role, currentUser.administrationId)) {
            return null
        }

        return User(
            uid = currentUser.uid,
            employeeId = currentUser.employeeId,
            fullName = currentUser.fullName,
            role = role,
            administrationId = currentUser.administrationId,
            specialization = currentUser.specialization,
            phone = currentUser.phone,
            internalEmail = currentUser.internalEmail,
            isActive = currentUser.isActive,
            isApproved = currentUser.isApproved,
            createdAt = currentUser.createdAt
        )
    }

    suspend fun verifyCallerFromServer(
        authSessionProvider: AuthSessionProvider,
        userDao: UserDao,
        userRemoteDataSource: UserDirectoryRemoteSource?
    ): Result<User> {
        val session = when (val snapshot = authSessionProvider.getSessionSnapshot()) {
            is AuthSessionSnapshot.Authenticated -> snapshot.session
            is AuthSessionSnapshot.Blocked -> {
                val message = when (snapshot.reason) {
                    AuthSessionReadBlockReason.PENDING_VERIFICATION ->
                        "جلسة المصادقة الحالية قيد التحقق السحابي؛ يرجى الانتظار قبل الوصول إلى الخطط."
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS ->
                        "توجد عملية مصادقة قيد التنفيذ حاليًا؛ تعذر تنفيذ العملية الآن."
                    AuthSessionReadBlockReason.UNAUTHENTICATED ->
                        "يجب تسجيل الدخول بحساب معتمد للوصول إلى الخطط الشهرية."
                }
                return Result.failure(PlanRemotePermissionException(message))
            }
        }

        val empId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(session.email)
            ?: return Result.failure(PlanRemotePermissionException("بريد جلسة المصادقة غير صالح."))
        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(empId)
        if (EmployeeIdAuthMapper.normalizeEmailOrNull(session.email) != expectedEmail) {
            return Result.failure(
                PlanRemotePermissionException("بريد جلسة المصادقة لا يطابق الصيغة المؤسسية المعتمدة.")
            )
        }

        if (userRemoteDataSource == null) {
            return Result.failure(
                PlanRemotePermissionException("تعذر التحقق السحابي من صلاحية الحساب الحالي.")
            )
        }

        val profileResult = userRemoteDataSource.fetchCallerProfile(empId)
        if (profileResult.isFailure) {
            val error = profileResult.exceptionOrNull()
            return Result.failure(mapUserDirectoryError(error))
        }

        val snapshotData = profileResult.getOrNull()
            ?: return Result.failure(PlanRemoteServerException("تعذر قراءة الملف الوظيفي من الخادم."))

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
                val existingLocal = userDao.getUser(empId)
                if (existingLocal != null) {
                    userDao.updateVerificationFlags(
                        employeeId = empId,
                        isActive = snapshotData.isActive ?: false,
                        isApproved = snapshotData.isApproved ?: false
                    )
                }
            }
            return Result.failure(PlanRemotePermissionException(validation.message))
        }

        val verifiedUser = (validation as UserProfileValidationResult.Valid).user
        userDao.insertUser(verifiedUser.toEntity())
        return Result.success(verifiedUser)
    }

    private fun mapUserDirectoryError(error: Throwable?): Exception {
        if (error is CancellationException) throw error
        return when (error) {
            is UserDirectoryPermissionException -> PlanRemotePermissionException(
                error.message ?: "ليس لديك صلاحية للوصول إلى الخطط الشهرية."
            )
            is UserDirectoryNetworkException -> PlanRemoteNetworkException(
                error.message ?: "تعذر الاتصال بالخادم حاليًا؛ يرجى التحقق من الشبكة والمحاولة مجددًا.",
                error
            )
            else -> PlanRemoteServerException(
                error?.message ?: "تعذر التحقق من صلاحيات الحساب عبر الخادم حاليًا.",
                error
            )
        }
    }
}
