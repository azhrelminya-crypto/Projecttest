package com.example.security

import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.OrgConstants
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitStatus
import com.example.domain.model.isAnySupervisor
import com.example.domain.repository.AuthenticatedAuthSession

enum class VisitValidationError {
    UNAUTHENTICATED,
    STALE_AUTH_VERIFICATION,
    INCOMPLETE_LEGACY_RECORD,
    INVALID_VISIT_ID,
    INVALID_UID,
    UID_MISMATCH,
    INVALID_EMPLOYEE_ID,
    EMPLOYEE_ID_MISMATCH,
    INVALID_USER_EMAIL,
    INVALID_SUPERVISOR_NAME,
    INVALID_ADMINISTRATION_ID,
    ADMINISTRATION_MISMATCH,
    INVALID_SCHOOL_ID,
    INVALID_SCHOOL_NAME,
    INVALID_PLAN_ID,
    INVALID_ASSIGNMENT_ID,
    MISSING_ASSIGNMENT_STATUS,
    INVALID_ASSIGNMENT_STATUS,
    ASSIGNMENT_CLOSED_OR_EXEMPTED,
    INVALID_VISIT_DATE,
    INVALID_LATITUDE,
    INVALID_LONGITUDE,
    INVALID_GPS_ACCURACY,
    INVALID_GOOGLE_MAPS_URL,
    INVALID_NOTES,
    INVALID_STATUS,
    MISSING_EXEMPTION_FLAG,
    INVALID_CREATED_AT,
    UNVERIFIED_SERVER_TIME,
    INVALID_TRUSTED_SERVER_TIME,
    CLOCK_SKEW_CREATED_AT,
    SERVER_REVERIFICATION_REQUIRED,
    ACCOUNT_INACTIVE,
    ACCOUNT_NOT_APPROVED,
    UNAUTHORIZED_ROLE,
    PERMISSION_DENIED
}

sealed interface VisitValidationResult {
    data object Valid : VisitValidationResult
    data class Invalid(
        val errors: List<VisitValidationError>,
        val message: String
    ) : VisitValidationResult
}

object VisitValidator {
    /**
     * 2024-01-01T00:00:00Z — used ONLY to sanity-check a supplied trustedServerTimeMillis
     * (never used to reject valid local visits whose device clock was misconfigured).
     */
    const val MIN_PLAUSIBLE_SERVER_TIME_MILLIS = 1_704_067_200_000L

    private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_-]{2,64}$")
    private val VALID_GOOGLE_MAPS_URL_REGEX = Regex(
        "^https://(maps\\.google\\.com|www\\.google\\.com/maps|google\\.com/maps|maps\\.app\\.goo\\.gl)(/[^\\s]+|\\?[^\\s]+)$"
    )
    private val ELIGIBLE_ASSIGNMENT_STATUSES = setOf("UPCOMING", "DUE_TODAY", "OVERDUE")
    private val CLOSED_ASSIGNMENT_STATUSES = setOf("COMPLETED", "EXEMPTED")

    fun buildGoogleMapsUrl(latitude: Double, longitude: Double): String {
        require(latitude.isFinite() && latitude in -90.0..90.0) {
            "Latitude must be finite and within -90.0..90.0"
        }
        require(longitude.isFinite() && longitude in -180.0..180.0) {
            "Longitude must be finite and within -180.0..180.0"
        }
        return "https://maps.google.com/?q=$latitude,$longitude"
    }

    fun isValidGoogleMapsUrl(url: String): Boolean {
        if (url.length !in 15..300) return false
        if (url.any { it.isWhitespace() }) return false
        return VALID_GOOGLE_MAPS_URL_REGEX.matches(url)
    }

    fun isAssignmentEligibleForVisit(assignmentStatus: String?): Boolean {
        return assignmentStatus != null && assignmentStatus in ELIGIBLE_ASSIGNMENT_STATUSES
    }

    /**
     * Pure field validation for local visit creation/storage.
     * Intentionally does NOT reject a local visit due to device clock skew against 2024-01-01
     * or an unavailable server clock; only requires a positive creation timestamp (> 0L).
     */
    fun validateForCreation(
        visit: Visit,
        assignmentStatus: String? = null
    ): VisitValidationResult {
        val errors = collectFieldErrors(
            visit = visit,
            assignmentStatus = assignmentStatus,
            requireAssignmentStatus = false,
            requireTrustedServerTime = false,
            trustedServerTimeMillis = null
        )
        return toResult(errors.distinct())
    }

    /**
     * Local offline-capable authenticated save validation.
     * Relies on the last server-verified User profile without requiring network/Firestore
     * and without rejecting valid local visits if the device clock is uncalibrated.
     */
    fun validateForAuthenticatedSave(
        visit: Visit,
        verifiedUser: User,
        currentAuthUid: String,
        assignmentStatus: String? = null
    ): VisitValidationResult {
        val errors = collectUserAndFieldErrors(
            visit = visit,
            user = verifiedUser,
            currentAuthUid = currentAuthUid,
            assignmentStatus = assignmentStatus,
            requireAssignmentStatus = false,
            requireTrustedServerTime = false,
            trustedServerTimeMillis = null
        )
        return toResult(errors.distinct())
    }

    /**
     * Strict pre-sync validation gate.
     * Requires:
     * 1. An active live [AuthenticatedAuthSession] from [AuthSessionProvider] (FirebaseAuth.currentUser).
     * 2. A fresh cloud re-verification outcome from Firestore Source.SERVER
     *    ([AuthOutcome.Success] carrying [AuthVerificationState.ServerVerified]) bound to the
     *    exact live session `uid`, `internalEmail`, and active `sessionEpoch`.
     * 3. Explicit [assignmentStatus] in eligible open states.
     * 4. Explicit [trustedServerTimeMillis] from a trusted server time source (never device clock).
     * Never deletes or modifies local visits or their original `createdAt` when blocked.
     */
    fun validateForSync(
        visit: Visit,
        authOutcome: AuthOutcome?,
        currentAuthSession: AuthenticatedAuthSession?,
        assignmentStatus: String?,
        trustedServerTimeMillis: Long?
    ): VisitValidationResult {
        if (!visit.hasCompleteFirestoreFields) {
            return VisitValidationResult.Invalid(
                errors = listOf(VisitValidationError.INCOMPLETE_LEGACY_RECORD),
                message = "لا يمكن مزامنة سجل زيارة قديم يفتقد الحقول الإلزامية حتى يتم استكمال بياناته والتحقق منها."
            )
        }

        val errors = mutableListOf<VisitValidationError>()

        if (currentAuthSession == null ||
            currentAuthSession.uid.isBlank() ||
            currentAuthSession.sessionEpoch <= 0L
        ) {
            errors += VisitValidationError.UNAUTHENTICATED
            errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
        } else {
            val sessionEmployeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(currentAuthSession.email)
            if (sessionEmployeeId == null ||
                currentAuthSession.email != EmployeeIdAuthMapper.deriveInternalEmail(sessionEmployeeId)
            ) {
                errors += VisitValidationError.INVALID_USER_EMAIL
            }
        }

        when (authOutcome) {
            null -> {
                errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
            }
            is AuthOutcome.Failure -> {
                errors += mapAuthFailureToValidationError(authOutcome.reason)
            }
            is AuthOutcome.Success -> {
                val proof = authOutcome.verificationState as? AuthVerificationState.ServerVerified
                if (proof == null || !authOutcome.isServerVerifiedInSession) {
                    errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
                } else if (currentAuthSession != null) {
                    if (proof.uid != currentAuthSession.uid || authOutcome.user.uid != currentAuthSession.uid) {
                        errors += VisitValidationError.UID_MISMATCH
                        errors += VisitValidationError.STALE_AUTH_VERIFICATION
                    }
                    if (proof.internalEmail != currentAuthSession.email ||
                        authOutcome.user.internalEmail != currentAuthSession.email
                    ) {
                        errors += VisitValidationError.INVALID_USER_EMAIL
                        errors += VisitValidationError.STALE_AUTH_VERIFICATION
                    }
                    if (proof.sessionEpoch != currentAuthSession.sessionEpoch) {
                        errors += VisitValidationError.STALE_AUTH_VERIFICATION
                        errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
                    }
                }
                errors += collectUserAndFieldErrors(
                    visit = visit,
                    user = authOutcome.user,
                    currentAuthUid = currentAuthSession?.uid ?: authOutcome.user.uid,
                    assignmentStatus = assignmentStatus,
                    requireAssignmentStatus = true,
                    requireTrustedServerTime = true,
                    trustedServerTimeMillis = trustedServerTimeMillis
                )
            }
        }

        if (authOutcome !is AuthOutcome.Success) {
            if (currentAuthSession != null && visit.uid != currentAuthSession.uid) {
                errors += VisitValidationError.UID_MISMATCH
            }
            errors += collectFieldErrors(
                visit = visit,
                assignmentStatus = assignmentStatus,
                requireAssignmentStatus = true,
                requireTrustedServerTime = true,
                trustedServerTimeMillis = trustedServerTimeMillis
            )
        }

        return toResult(errors.distinct())
    }

    /**
     * Final pre-write validation gate for a previously prepared Firestore payload.
     * Future sync layers MUST call this gate immediately before writing to Firestore.
     *
     * Note: Checking the client session immediately before a write reduces the race window
     * but does NOT make client validation and Firestore write atomic; server-side Firestore
     * Security Rules (`firestore.rules`) remain the final authoritative defense.
     */
    fun validatePreparedPayloadForWrite(
        preparedUid: String,
        preparedEmployeeId: String,
        preparedInternalEmail: String,
        preparedSessionEpoch: Long,
        preparedVisitId: String,
        payload: Map<String, Any>,
        authOutcome: AuthOutcome?,
        currentAuthSession: AuthenticatedAuthSession?
    ): VisitValidationResult {
        val errors = mutableListOf<VisitValidationError>()

        if (currentAuthSession == null ||
            currentAuthSession.uid.isBlank() ||
            currentAuthSession.sessionEpoch <= 0L
        ) {
            errors += VisitValidationError.UNAUTHENTICATED
            errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
        } else {
            val sessionEmployeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(currentAuthSession.email)
            if (sessionEmployeeId == null ||
                currentAuthSession.email != EmployeeIdAuthMapper.deriveInternalEmail(sessionEmployeeId)
            ) {
                errors += VisitValidationError.INVALID_USER_EMAIL
            }
        }

        if (preparedUid.isBlank() ||
            preparedEmployeeId.isBlank() ||
            preparedInternalEmail.isBlank() ||
            preparedSessionEpoch <= 0L
        ) {
            errors += VisitValidationError.STALE_AUTH_VERIFICATION
            errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
        } else if (currentAuthSession != null) {
            if (preparedUid != currentAuthSession.uid) {
                errors += VisitValidationError.UID_MISMATCH
                errors += VisitValidationError.STALE_AUTH_VERIFICATION
            }
            if (preparedInternalEmail != currentAuthSession.email) {
                errors += VisitValidationError.INVALID_USER_EMAIL
                errors += VisitValidationError.STALE_AUTH_VERIFICATION
            }
            if (preparedSessionEpoch != currentAuthSession.sessionEpoch) {
                errors += VisitValidationError.STALE_AUTH_VERIFICATION
                errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
            }
        }

        if (payload["uid"] != preparedUid) {
            errors += VisitValidationError.UID_MISMATCH
        }
        if (payload["employeeId"] != preparedEmployeeId) {
            errors += VisitValidationError.EMPLOYEE_ID_MISMATCH
        }
        if (payload["visitId"] != preparedVisitId) {
            errors += VisitValidationError.INVALID_VISIT_ID
        }
        if (payload["status"] != VisitStatus.SUBMITTED || payload.containsKey("syncStatus")) {
            errors += VisitValidationError.INVALID_STATUS
        }

        when (authOutcome) {
            null -> {
                errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
            }
            is AuthOutcome.Failure -> {
                errors += mapAuthFailureToValidationError(authOutcome.reason)
            }
            is AuthOutcome.Success -> {
                val proof = authOutcome.verificationState as? AuthVerificationState.ServerVerified
                if (proof == null || !authOutcome.isServerVerifiedInSession) {
                    errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
                } else {
                    if (proof.uid != preparedUid ||
                        (currentAuthSession != null && proof.uid != currentAuthSession.uid)
                    ) {
                        errors += VisitValidationError.UID_MISMATCH
                        errors += VisitValidationError.STALE_AUTH_VERIFICATION
                    }
                    if (proof.employeeId != preparedEmployeeId) {
                        errors += VisitValidationError.EMPLOYEE_ID_MISMATCH
                        errors += VisitValidationError.STALE_AUTH_VERIFICATION
                    }
                    if (proof.internalEmail != preparedInternalEmail ||
                        (currentAuthSession != null && proof.internalEmail != currentAuthSession.email)
                    ) {
                        errors += VisitValidationError.INVALID_USER_EMAIL
                        errors += VisitValidationError.STALE_AUTH_VERIFICATION
                    }
                    if (proof.sessionEpoch != preparedSessionEpoch ||
                        (currentAuthSession != null && proof.sessionEpoch != currentAuthSession.sessionEpoch)
                    ) {
                        errors += VisitValidationError.STALE_AUTH_VERIFICATION
                        errors += VisitValidationError.SERVER_REVERIFICATION_REQUIRED
                    }
                    if (!authOutcome.user.isActive) {
                        errors += VisitValidationError.ACCOUNT_INACTIVE
                    }
                    if (!authOutcome.user.isApproved) {
                        errors += VisitValidationError.ACCOUNT_NOT_APPROVED
                    }
                    if (!authOutcome.user.role.isAnySupervisor) {
                        errors += VisitValidationError.UNAUTHORIZED_ROLE
                    }
                }
            }
        }

        return toResult(errors.distinct())
    }

    private fun mapAuthFailureToValidationError(reason: AuthFailureReason): VisitValidationError =
        when (reason) {
            AuthFailureReason.ACCOUNT_INACTIVE -> VisitValidationError.ACCOUNT_INACTIVE
            AuthFailureReason.ACCOUNT_NOT_APPROVED -> VisitValidationError.ACCOUNT_NOT_APPROVED
            AuthFailureReason.UID_MISMATCH -> VisitValidationError.UID_MISMATCH
            AuthFailureReason.EMPLOYEE_ID_MISMATCH -> VisitValidationError.EMPLOYEE_ID_MISMATCH
            AuthFailureReason.EMAIL_MISMATCH -> VisitValidationError.INVALID_USER_EMAIL
            AuthFailureReason.INVALID_ADMINISTRATION -> VisitValidationError.INVALID_ADMINISTRATION_ID
            AuthFailureReason.UNKNOWN_ROLE -> VisitValidationError.UNAUTHORIZED_ROLE
            AuthFailureReason.PERMISSION_DENIED -> VisitValidationError.PERMISSION_DENIED
            else -> VisitValidationError.SERVER_REVERIFICATION_REQUIRED
        }

    private fun collectUserAndFieldErrors(
        visit: Visit,
        user: User,
        currentAuthUid: String,
        assignmentStatus: String?,
        requireAssignmentStatus: Boolean,
        requireTrustedServerTime: Boolean,
        trustedServerTimeMillis: Long?
    ): List<VisitValidationError> {
        val errors = mutableListOf<VisitValidationError>()

        if (!visit.hasCompleteFirestoreFields) {
            errors += VisitValidationError.INCOMPLETE_LEGACY_RECORD
        }

        if (!user.isActive) {
            errors += VisitValidationError.ACCOUNT_INACTIVE
        }

        if (!user.isApproved) {
            errors += VisitValidationError.ACCOUNT_NOT_APPROVED
        }

        if (!user.role.isAnySupervisor) {
            errors += VisitValidationError.UNAUTHORIZED_ROLE
        }

        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(user.employeeId)
        if (!EmployeeIdAuthMapper.isValidNormalizedId(user.employeeId) || user.internalEmail != expectedEmail) {
            errors += VisitValidationError.INVALID_USER_EMAIL
        }

        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(user.role, user.administrationId)) {
            errors += VisitValidationError.INVALID_ADMINISTRATION_ID
        }

        if (visit.uid != currentAuthUid || visit.uid != user.uid) {
            errors += VisitValidationError.UID_MISMATCH
        }

        if (visit.employeeId != user.employeeId) {
            errors += VisitValidationError.EMPLOYEE_ID_MISMATCH
        }

        if (user.role == UserRole.SUPERVISOR && visit.administrationId != user.administrationId) {
            errors += VisitValidationError.ADMINISTRATION_MISMATCH
        }

        errors += collectFieldErrors(
            visit = visit,
            assignmentStatus = assignmentStatus,
            requireAssignmentStatus = requireAssignmentStatus,
            requireTrustedServerTime = requireTrustedServerTime,
            trustedServerTimeMillis = trustedServerTimeMillis
        )

        return errors
    }

    private fun collectFieldErrors(
        visit: Visit,
        assignmentStatus: String?,
        requireAssignmentStatus: Boolean,
        requireTrustedServerTime: Boolean,
        trustedServerTimeMillis: Long?
    ): List<VisitValidationError> {
        val errors = mutableListOf<VisitValidationError>()

        if (!VALID_ID_REGEX.matches(visit.visitId)) {
            errors += VisitValidationError.INVALID_VISIT_ID
        }

        val uid = visit.uid
        if (uid.isNullOrBlank() || uid.length !in 6..128) {
            errors += VisitValidationError.INVALID_UID
        }

        if (!EmployeeIdAuthMapper.isValidNormalizedId(visit.employeeId)) {
            errors += VisitValidationError.INVALID_EMPLOYEE_ID
        }

        val trimmedSupName = visit.supervisorName.trim()
        if (trimmedSupName.length !in 2..100) {
            errors += VisitValidationError.INVALID_SUPERVISOR_NAME
        }

        if (visit.administrationId == "ALL" ||
            visit.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID ||
            !VALID_ID_REGEX.matches(visit.administrationId)
        ) {
            errors += VisitValidationError.INVALID_ADMINISTRATION_ID
        }

        if (!VALID_ID_REGEX.matches(visit.schoolId)) {
            errors += VisitValidationError.INVALID_SCHOOL_ID
        }

        val trimmedSchoolName = visit.schoolName.trim()
        if (trimmedSchoolName.length !in 2..150) {
            errors += VisitValidationError.INVALID_SCHOOL_NAME
        }

        if (!VALID_ID_REGEX.matches(visit.planId)) {
            errors += VisitValidationError.INVALID_PLAN_ID
        }

        val assignmentId = visit.assignmentId
        if (assignmentId == null || !VALID_ID_REGEX.matches(assignmentId)) {
            errors += VisitValidationError.INVALID_ASSIGNMENT_ID
        }

        // isExempted must never bypass assignment status checks (COMPLETED / EXEMPTED assignments cannot accept visits).
        if (requireAssignmentStatus) {
            when {
                assignmentStatus.isNullOrBlank() ->
                    errors += VisitValidationError.MISSING_ASSIGNMENT_STATUS
                assignmentStatus in CLOSED_ASSIGNMENT_STATUSES ->
                    errors += VisitValidationError.ASSIGNMENT_CLOSED_OR_EXEMPTED
                assignmentStatus !in ELIGIBLE_ASSIGNMENT_STATUSES ->
                    errors += VisitValidationError.INVALID_ASSIGNMENT_STATUS
            }
        } else if (assignmentStatus != null) {
            when {
                assignmentStatus.isBlank() ->
                    errors += VisitValidationError.MISSING_ASSIGNMENT_STATUS
                assignmentStatus in CLOSED_ASSIGNMENT_STATUSES ->
                    errors += VisitValidationError.ASSIGNMENT_CLOSED_OR_EXEMPTED
                assignmentStatus !in ELIGIBLE_ASSIGNMENT_STATUSES ->
                    errors += VisitValidationError.INVALID_ASSIGNMENT_STATUS
            }
        }

        if (visit.visitDate <= 0L) {
            errors += VisitValidationError.INVALID_VISIT_DATE
        }

        if (!visit.latitude.isFinite() || visit.latitude !in -90.0..90.0) {
            errors += VisitValidationError.INVALID_LATITUDE
        }

        if (!visit.longitude.isFinite() || visit.longitude !in -180.0..180.0) {
            errors += VisitValidationError.INVALID_LONGITUDE
        }

        if (!visit.gpsAccuracyMeters.isFinite() || visit.gpsAccuracyMeters < 0f) {
            errors += VisitValidationError.INVALID_GPS_ACCURACY
        }

        if (!isValidGoogleMapsUrl(visit.googleMapsUrl)) {
            errors += VisitValidationError.INVALID_GOOGLE_MAPS_URL
        }

        if (visit.notes.length > 2000) {
            errors += VisitValidationError.INVALID_NOTES
        }

        // Document status of a visit created or uploaded by a supervisor MUST always be SUBMITTED.
        if (visit.status != VisitStatus.SUBMITTED) {
            errors += VisitValidationError.INVALID_STATUS
        }

        if (visit.isExempted == null) {
            errors += VisitValidationError.MISSING_EXEMPTION_FLAG
        }

        val createdAt = visit.createdAt
        if (createdAt == null || createdAt <= 0L) {
            errors += VisitValidationError.INVALID_CREATED_AT
        } else if (requireTrustedServerTime) {
            when {
                trustedServerTimeMillis == null ->
                    errors += VisitValidationError.UNVERIFIED_SERVER_TIME
                trustedServerTimeMillis <= 0L || trustedServerTimeMillis < MIN_PLAUSIBLE_SERVER_TIME_MILLIS ->
                    errors += VisitValidationError.INVALID_TRUSTED_SERVER_TIME
                createdAt > trustedServerTimeMillis + 2_000L ->
                    errors += VisitValidationError.CLOCK_SKEW_CREATED_AT
            }
        }

        return errors
    }

    private fun toResult(errors: List<VisitValidationError>): VisitValidationResult {
        if (errors.isEmpty()) return VisitValidationResult.Valid
        val msg = when (errors.first()) {
            VisitValidationError.UNAUTHENTICATED ->
                "لا توجد جلسة FirebaseAuth نشطة؛ يجب تسجيل الدخول وإعادة التحقق قبل المزامنة مع الاحتفاظ بالزيارات محليًا."
            VisitValidationError.STALE_AUTH_VERIFICATION ->
                "نتيجة التحقق السحابي منتهية أو تعود لجلسة سابقة ولا تطابق جلسة FirebaseAuth الحالية؛ يجب إعادة التحقق قبل المزامنة."
            VisitValidationError.INCOMPLETE_LEGACY_RECORD ->
                "لا يمكن حفظ أو مزامنة سجل زيارة يفتقد الحقول الإلزامية."
            VisitValidationError.SERVER_REVERIFICATION_REQUIRED ->
                "يجب إعادة التحقق من Firebase Authentication وملف المستخدم من الخادم (Source.SERVER) قبل المزامنة؛ تبقى الزيارة محفوظة محليًا."
            VisitValidationError.ACCOUNT_INACTIVE ->
                "الحساب معطل إداريًا؛ تم منع المزامنة مع الاحتفاظ بالزيارات محليًا."
            VisitValidationError.ACCOUNT_NOT_APPROVED ->
                "الحساب غير معتمد أو أُلغيت موافقته؛ تم منع المزامنة مع الاحتفاظ بالزيارات محليًا."
            VisitValidationError.UID_MISMATCH ->
                "لا يمكن حفظ أو رفع الزيارة لاختلاف هوية منشئها (UID) عن الحساب المسجل حاليًا."
            VisitValidationError.EMPLOYEE_ID_MISMATCH ->
                "لا يمكن حفظ أو رفع الزيارة لاختلاف الرقم الوظيفي عن الحساب المسجل حاليًا."
            VisitValidationError.INVALID_USER_EMAIL ->
                "البريد المؤسسي للحساب غير صالح أو لا يطابق الرقم الوظيفي."
            VisitValidationError.ADMINISTRATION_MISMATCH ->
                "لا يمكن حفظ أو رفع الزيارة لاختلاف الإدارة التعليمية عن إدارة الموجه."
            VisitValidationError.UNAUTHORIZED_ROLE ->
                "المصادقة الحالية لا تملك صلاحية موجه (SUPERVISOR أو GENERAL_SUPERVISOR)."
            VisitValidationError.PERMISSION_DENIED ->
                "تم رفض صلاحية الوصول من الخادم؛ يجب إعادة التحقق قبل المزامنة."
            VisitValidationError.MISSING_ASSIGNMENT_STATUS ->
                "بيانات حالة التكليف مطلوبة ولا يمكن المزامنة عند غيابها."
            VisitValidationError.INVALID_ASSIGNMENT_STATUS ->
                "حالة التكليف غير صالحة لاستقبال الزيارة."
            VisitValidationError.ASSIGNMENT_CLOSED_OR_EXEMPTED ->
                "لا يمكن تسجيل أو رفع زيارة لتكليف مكتمل أو معفى."
            VisitValidationError.UNVERIFIED_SERVER_TIME ->
                "يتعذر التحقق من توقيت إنشاء الزيارة لعدم توفر وقت خادم موثوق؛ تبقى الزيارة محفوظة محليًا دون مزامنة."
            VisitValidationError.INVALID_TRUSTED_SERVER_TIME ->
                "وقت الخادم المرجعي غير صالح؛ تبقى الزيارة محفوظة محليًا دون مزامنة."
            VisitValidationError.CLOCK_SKEW_CREATED_AT ->
                "توقيت إنشاء الزيارة متقدم على وقت الخادم الموثوق؛ تبقى الزيارة محفوظة محليًا دون مزامنة ودون تغيير وقت الإنشاء الأصلي."
            VisitValidationError.INVALID_SUPERVISOR_NAME ->
                "اسم الموجه بعد إزالة المسافات يجب أن يكون بين 2 و100 حرف."
            VisitValidationError.INVALID_SCHOOL_NAME ->
                "اسم المدرسة بعد إزالة المسافات يجب أن يكون بين 2 و150 حرفًا."
            VisitValidationError.INVALID_NOTES ->
                "الملاحظات يجب ألا تتجاوز 2000 حرف."
            VisitValidationError.INVALID_LATITUDE ->
                "خط العرض يجب أن يكون بين -90 و90."
            VisitValidationError.INVALID_LONGITUDE ->
                "خط الطول يجب أن يكون بين -180 و180."
            VisitValidationError.INVALID_GPS_ACCURACY ->
                "دقة GPS يجب أن تكون قيمة غير سالبة."
            VisitValidationError.INVALID_GOOGLE_MAPS_URL ->
                "رابط خرائط جوجل لا يطابق الصيغة المعتمدة."
            VisitValidationError.INVALID_STATUS ->
                "حالة الزيارة الجديدة يجب أن تساوي SUBMITTED."
            else ->
                "بيانات الزيارة غير مكتملة أو غير صالحة (${errors.joinToString()})."
        }
        return VisitValidationResult.Invalid(errors = errors, message = msg)
    }
}
