package com.example.data.repository

import com.example.data.remote.ExceptionRequestRemoteDataSource
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.ExceptionRequestRepository
import com.example.security.EmployeeIdAuthMapper
import com.example.security.ExceptionRequestSubmission
import java.util.UUID

internal class ExceptionRequestRepositoryImpl(
    private val remoteDataSource: ExceptionRequestRemoteDataSource,
    private val authSessionProvider: AuthSessionProvider
) : ExceptionRequestRepository {

    override suspend fun submitExceptionRequest(
        administrationId: String,
        schoolId: String,
        reason: String,
        planId: String?,
        assignmentId: String?,
        exceptionId: String?
    ): Result<String> {
        val snapshot = authSessionProvider.getSessionSnapshot()
        if (snapshot !is AuthSessionSnapshot.Authenticated) {
            return Result.failure(IllegalStateException("يجب تسجيل الدخول أولًا لتقديم طلب استثناء."))
        }
        val employeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(snapshot.session.email)
            ?: return Result.failure(IllegalStateException("تعذر التحقق من الرقم الوظيفي للجلسة الحالية."))

        val resolvedId = exceptionId?.trim()?.takeIf { it.isNotEmpty() }
            ?: "exc_${UUID.randomUUID().toString().replace("-", "").take(20)}"

        val submission = ExceptionRequestSubmission(
            exceptionId = resolvedId,
            supervisorId = employeeId,
            administrationId = administrationId.trim(),
            schoolId = schoolId.trim(),
            reason = reason.trim(),
            planId = planId?.trim()?.takeIf { it.isNotEmpty() },
            assignmentId = assignmentId?.trim()?.takeIf { it.isNotEmpty() }
        )

        return remoteDataSource.submitExceptionRequest(submission).map { resolvedId }
    }
}
