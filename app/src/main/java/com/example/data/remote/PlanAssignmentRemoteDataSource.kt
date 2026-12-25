package com.example.data.remote

import android.util.Log
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.security.PlanDateUtils
import com.example.security.PlanValidationError
import com.example.security.PlanValidationResult
import com.example.security.PlanValidator
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException

class PlanAssignmentRemoteDataSource internal constructor(
    private val gateway: PlanFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider,
    private val administrationRemoteDataSource: AdministrationRemoteDataSource? = null
) {
    constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider,
        administrationRemoteDataSource: AdministrationRemoteDataSource? = null
    ) : this(
        gateway = FirebasePlanFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider,
        administrationRemoteDataSource = administrationRemoteDataSource ?: AdministrationRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider
        )
    )

    suspend fun fetchAssignments(
        planIdFilter: String? = null,
        administrationIdFilter: String? = null,
        supervisorIdFilter: String? = null
    ): Result<List<PlanAssignment>> {
        val cleanPlanId = planIdFilter?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorId = supervisorIdFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            val rawDocs: List<RawPlanAssignmentDocument> = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                if (cleanAdminId == OrgConstants.MINYA_AZHARI_ZONE_ID) {
                    throw PlanRemotePermissionException(
                        "التكليفات ترتبط بالإدارة التعليمية الأصلية للمعهد وليس بمنطقة المنيا الأزهرية مباشرة."
                    )
                }
                if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                    throw PlanRemotePermissionException(
                        "الموجه العام لا يملك صلاحية قراءة تكليفات موجه آخر."
                    )
                }

                val targetAdminIds: List<String> = if (cleanAdminId != null) {
                    listOf(cleanAdminId)
                } else {
                    val adminRemote = administrationRemoteDataSource
                        ?: throw PlanRemotePermissionException("مصدر الإدارات التعليمية غير متاح للموجه العام.")
                    val adminsResult = adminRemote.fetchAdministrations()
                    if (adminsResult.isFailure) {
                        throw (adminsResult.exceptionOrNull()
                            ?: PlanRemoteServerException("تعذر جلب الإدارات التعليمية النشطة لتحديث التكليفات."))
                    }
                    adminsResult.getOrNull().orEmpty()
                        .filter {
                            it.isActive &&
                                it.administrationId != "ALL" &&
                                it.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
                        }
                        .map { it.administrationId }
                        .distinct()
                }

                if (targetAdminIds.isEmpty()) {
                    return Result.success(emptyList())
                }

                val targetPlanIds: List<String> = if (cleanPlanId != null) {
                    listOf(cleanPlanId)
                } else {
                    gateway.listMonthlyPlanDocuments(
                        administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
                        supervisorId = caller.employeeId
                    ).mapNotNull { doc ->
                        doc.planId?.trim()?.takeIf { it.isNotEmpty() }
                            ?: doc.documentId.trim().takeIf { it.isNotEmpty() }
                    }.distinct()
                }

                if (targetPlanIds.isEmpty()) {
                    return Result.success(emptyList())
                }

                val accumulated = linkedMapOf<String, RawPlanAssignmentDocument>()
                for (adminId in targetAdminIds) {
                    for (planId in targetPlanIds) {
                        val docs = gateway.listPlanAssignmentDocuments(
                            planId = planId,
                            administrationId = adminId,
                            supervisorId = caller.employeeId
                        )
                        for (doc in docs) {
                            val stableId = doc.assignmentId?.trim()?.takeIf { it.isNotEmpty() }
                                ?: doc.documentId
                            val existing = accumulated[stableId]
                            if (existing == null || existing.documentId.trim() != stableId) {
                                accumulated[stableId] = doc
                            }
                        }
                    }
                }
                accumulated.values.toList()
            } else {
                val (queryAdminId, querySupervisorId) = when (caller.role) {
                    UserRole.GENERAL_ADMIN -> cleanAdminId to cleanSupervisorId
                    UserRole.ADMINISTRATION_MANAGER -> {
                        if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                            throw PlanRemotePermissionException(
                                "مدير الإدارة لا يملك صلاحية قراءة تكليفات إدارة تعليمية أخرى."
                            )
                        }
                        caller.administrationId to cleanSupervisorId
                    }
                    UserRole.SUPERVISOR -> {
                        if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                            throw PlanRemotePermissionException(
                                "الموجه لا يملك صلاحية قراءة تكليفات إدارة تعليمية أخرى."
                            )
                        }
                        if (cleanSupervisorId != null && cleanSupervisorId != caller.employeeId) {
                            throw PlanRemotePermissionException(
                                "الموجه لا يملك صلاحية قراءة تكليفات موجه آخر."
                            )
                        }
                        caller.administrationId to caller.employeeId
                    }
                    UserRole.GENERAL_SUPERVISOR -> error("Handled above")
                }

                gateway.listPlanAssignmentDocuments(
                    planId = cleanPlanId,
                    administrationId = queryAdminId,
                    supervisorId = querySupervisorId
                )
            }

            val mapped = rawDocs.mapNotNull(PlanFirestoreSupport::mapDocumentToPlanAssignment)
            val scoped = PlanFirestoreSupport.enforcePlanAssignmentScope(mapped, caller)
                .distinctBy { it.assignmentId }
                .sortedWith(compareBy<PlanAssignment> { it.targetDate }.thenBy { it.assignmentId })
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, PlanFirestoreSupport.COLLECTION_PLAN_ASSIGNMENTS)
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "تكليفات الخطة"))
        }
    }

    suspend fun createAssignment(
        assignment: PlanAssignment,
        details: String = "إضافة تكليف مدرسة إلى الخطة الشهرية",
        historyId: String? = null
    ): Result<PlanAssignment> {
        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            when (caller.role) {
                UserRole.GENERAL_ADMIN, UserRole.ADMINISTRATION_MANAGER -> {
                    assignment.administrationId
                        ?.takeIf { PlanValidator.isValidNonAllAdministrationId(it) }
                        ?.let { PlanFirestoreSupport.requireWriteAuthority(caller, it) }
                }
                UserRole.GENERAL_SUPERVISOR -> {
                    if (assignment.supervisorId != caller.employeeId) {
                        throw PlanRemotePermissionException(
                            "الموجه العام يمكنه فقط إضافة تكليفات لخطته الخاصة."
                        )
                    }
                }
                UserRole.SUPERVISOR -> {
                    throw PlanRemotePermissionException(
                        "الموجه لا يملك صلاحية إنشاء أو تعديل الخطط الشهرية أو التكليفات أو سجل التغييرات."
                    )
                }
            }

            val validation = PlanValidator.validateAssignmentForCreation(assignment)
            if (validation is PlanValidationResult.Invalid) {
                val reason = "ASSIGNMENT_RELATION_INVALID"
                Log.w(
                    "PlanDiagnostic",
                    "Assignment pre-validation failed [$reason]: errors=${validation.errors.map { it.name }}"
                )
                throw PlanRemoteValidationException(validation.message, validation.errors, reason)
            }

            val administrationId = assignment.administrationId!!
            val supervisorId = assignment.supervisorId!!
            val effectiveHistoryId = (historyId?.trim()?.takeIf { it.isNotEmpty() })
                ?: PlanFirestoreSupport.generateHistoryId()
            val assignmentPayload = PlanFirestoreSupport.buildPlanAssignmentCreatePayload(assignment)

            val lockId = PlanFirestoreSupport.getAssignmentLockId(
                administrationId = administrationId,
                supervisorId = supervisorId,
                schoolId = assignment.schoolId,
                targetDateMillis = assignment.targetDate
            )
            val lockPayload = PlanFirestoreSupport.buildAssignmentLockClaimPayload(
                lockId = lockId,
                assignmentId = assignment.assignmentId,
                administrationId = administrationId,
                supervisorId = supervisorId,
                schoolId = assignment.schoolId,
                targetDateMillis = assignment.targetDate
            )

            val planSchoolLockId = PlanFirestoreSupport.getPlanSchoolLockId(assignment.planId, assignment.schoolId)
            val planSchoolLockPayload = PlanFirestoreSupport.buildPlanSchoolLockClaimPayload(
                lockId = planSchoolLockId,
                assignmentId = assignment.assignmentId,
                planId = assignment.planId,
                administrationId = administrationId,
                supervisorId = supervisorId,
                schoolId = assignment.schoolId
            )

            gateway.runTransaction { tx ->
                val skipEmptyReads = caller.role == UserRole.GENERAL_SUPERVISOR
                if (!skipEmptyReads) {
                    if (tx.getPlanAssignment(assignment.assignmentId) != null) {
                        throw PlanRemoteConflictException("التكليف بالمعرّف '${assignment.assignmentId}' موجود مسبقًا.")
                    }
                    if (tx.getPlanHistory(effectiveHistoryId) != null) {
                        throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                    }

                    val existingPlanSchoolLock = tx.getPlanSchoolLock(planSchoolLockId)
                    if (existingPlanSchoolLock != null &&
                        existingPlanSchoolLock.active != false &&
                        !existingPlanSchoolLock.assignmentId.isNullOrBlank() &&
                        existingPlanSchoolLock.assignmentId != assignment.assignmentId
                    ) {
                        val conflictingAssign = tx.getPlanAssignment(existingPlanSchoolLock.assignmentId)
                            ?.let(PlanFirestoreSupport::mapDocumentToPlanAssignment)
                        val isConflictingActive = conflictingAssign != null &&
                            conflictingAssign.planId == assignment.planId &&
                            conflictingAssign.schoolId == assignment.schoolId
                        if (isConflictingActive) {
                            throw PlanRemoteConflictException(
                                "تمت إضافة هذا المعهد/المدرسة بالفعل ضمن نفس الخطة الشهرية حتى لو اختلف التاريخ المستهدف أو حالة التكليف."
                            )
                        }
                    }

                    if (assignment.status != PlanAssignmentStatus.EXEMPTED) {
                        val existingLock = tx.getAssignmentLock(lockId)
                        if (existingLock != null &&
                            existingLock.active != false &&
                            !existingLock.assignmentId.isNullOrBlank() &&
                            existingLock.assignmentId != assignment.assignmentId
                        ) {
                            val conflictingAssign = tx.getPlanAssignment(existingLock.assignmentId)
                                ?.let(PlanFirestoreSupport::mapDocumentToPlanAssignment)
                            val conflictingPlan = conflictingAssign?.let { tx.getMonthlyPlan(it.planId) }
                                ?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
                            val isConflictingActive = conflictingAssign != null &&
                                conflictingAssign.administrationId == administrationId &&
                                conflictingAssign.supervisorId == supervisorId &&
                                conflictingAssign.schoolId == assignment.schoolId &&
                                PlanDateUtils.isSameCanonicalUtcDay(conflictingAssign.targetDate, assignment.targetDate) &&
                                conflictingAssign.status != PlanAssignmentStatus.EXEMPTED &&
                                (conflictingPlan == null || conflictingPlan.status != MonthlyPlanStatus.CANCELLED)
                            if (isConflictingActive) {
                                throw PlanRemoteConflictException(
                                    "يوجد تكليف مسجل بالفعل لهذه المدرسة للموجه نفسه في اليوم التقويمي المحدد."
                                )
                            }
                        }
                    }
                } else if (assignment.status != PlanAssignmentStatus.EXEMPTED) {
                    // For GENERAL_SUPERVISOR, check plan-level uniqueness via owner-scoped list outside oracle
                    val existingInPlan = tx.getMonthlyPlan(assignment.planId)
                    if (existingInPlan == null) {
                        throw PlanRemoteValidationException(
                            message = "الخطة الشهرية المرتبطة بالتكليف غير موجودة على الخادم.",
                            validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID),
                            diagnosticReason = "ASSIGNMENT_RELATION_INVALID"
                        )
                    }
                }

                val parentPlan = validateAssignmentRelationsInTransaction(
                    tx = tx,
                    caller = caller,
                    planId = assignment.planId,
                    administrationId = administrationId,
                    supervisorId = supervisorId,
                    schoolId = assignment.schoolId
                )

                val historyRecord = PlanHistory(
                    historyId = effectiveHistoryId,
                    planId = assignment.planId,
                    administrationId = parentPlan.administrationId,
                    action = "ASSIGNMENT_CREATED",
                    performedBy = caller.employeeId,
                    details = details,
                    createdAt = assignment.updatedAt ?: 1L
                )
                val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
                if (historyValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
                }
                val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                    historyId = effectiveHistoryId,
                    planId = assignment.planId,
                    administrationId = parentPlan.administrationId,
                    action = historyRecord.action,
                    performedBy = caller.employeeId,
                    details = details
                )

                tx.setPlanAssignment(assignment.assignmentId, assignmentPayload)
                tx.setPlanSchoolLock(planSchoolLockId, planSchoolLockPayload)
                if (assignment.status != PlanAssignmentStatus.EXEMPTED) {
                    tx.setAssignmentLock(lockId, lockPayload)
                }
                tx.setPlanHistory(effectiveHistoryId, historyPayload)
            }

            val committed = try {
                if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                    gateway.listPlanAssignmentDocuments(
                        planId = assignment.planId,
                        administrationId = null,
                        supervisorId = caller.employeeId
                    ).mapNotNull(PlanFirestoreSupport::mapDocumentToPlanAssignment)
                        .firstOrNull { it.assignmentId == assignment.assignmentId }
                } else {
                    gateway.getPlanAssignmentDocument(assignment.assignmentId)
                        ?.let(PlanFirestoreSupport::mapDocumentToPlanAssignment)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            Result.success(committed ?: assignment.copy(version = 1))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, "${PlanFirestoreSupport.COLLECTION_PLAN_ASSIGNMENTS}/${assignment.assignmentId}")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "التكليف"))
        }
    }

    suspend fun updateAssignment(
        assignment: PlanAssignment,
        expectedVersion: Int,
        details: String = "تحديث بيانات التكليف",
        historyId: String? = null
    ): Result<PlanAssignment> {
        var verifiedCaller: User? = null
        var transactionStarted = false
        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            verifiedCaller = caller
            when (caller.role) {
                UserRole.GENERAL_ADMIN, UserRole.ADMINISTRATION_MANAGER -> {
                    assignment.administrationId
                        ?.takeIf { PlanValidator.isValidNonAllAdministrationId(it) }
                        ?.let { PlanFirestoreSupport.requireWriteAuthority(caller, it) }
                }
                UserRole.GENERAL_SUPERVISOR -> {
                    if (assignment.supervisorId != caller.employeeId) {
                        throw PlanRemotePermissionException(
                            "الموجه العام يمكنه فقط تعديل تكليفات خطته الخاصة."
                        )
                    }
                }
                UserRole.SUPERVISOR -> {
                    throw PlanRemotePermissionException(
                        "الموجه لا يملك صلاحية إنشاء أو تعديل الخطط الشهرية أو التكليفات أو سجل التغييرات."
                    )
                }
            }

            val baseValidation = PlanValidator.validateAssignmentForUpdate(assignment)
            if (baseValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(baseValidation.message, baseValidation.errors)
            }
            if (expectedVersion < 1) {
                throw PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            }

            val administrationId = assignment.administrationId!!
            val supervisorId = assignment.supervisorId!!

            val effectiveHistoryId = (historyId?.trim()?.takeIf { it.isNotEmpty() })
                ?: PlanFirestoreSupport.generateHistoryId()

            val newLockId = PlanFirestoreSupport.getAssignmentLockId(
                administrationId = administrationId,
                supervisorId = supervisorId,
                schoolId = assignment.schoolId,
                targetDateMillis = assignment.targetDate
            )
            val newLockPayload = PlanFirestoreSupport.buildAssignmentLockClaimPayload(
                lockId = newLockId,
                assignmentId = assignment.assignmentId,
                administrationId = administrationId,
                supervisorId = supervisorId,
                schoolId = assignment.schoolId,
                targetDateMillis = assignment.targetDate
            )

            val isGeneralSupervisor = caller.role == UserRole.GENERAL_SUPERVISOR
            val preflightOldLockId: String?
            val preflightOldPlanSchoolLockId: String?
            val preflightOldWasExempted: Boolean
            val preflightOldAssignmentLock: RawAssignmentLockDocument?
            val preflightOldPlanSchoolLock: RawPlanSchoolLockDocument?
            if (isGeneralSupervisor) {
                val preflightExistingRaw = gateway.listPlanAssignmentDocuments(
                    planId = assignment.planId,
                    administrationId = administrationId,
                    supervisorId = caller.employeeId
                ).firstOrNull { it.assignmentId == assignment.assignmentId }
                if (preflightExistingRaw == null) {
                    val fallbackExistingRaw = try {
                        gateway.getPlanAssignmentDocument(assignment.assignmentId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (PlanFirestoreSupport.isPermissionDeniedFirestoreException(e) ||
                            PlanFirestoreSupport.isNotFoundFirestoreException(e) ||
                            e is PlanRemotePermissionException
                        ) {
                            null
                        } else {
                            throw e
                        }
                    }
                    val fallbackSupervisorMatch = fallbackExistingRaw != null &&
                        fallbackExistingRaw.supervisorId == caller.employeeId
                    val fallbackAdminId = fallbackExistingRaw?.administrationId
                    val fallbackPlanId = fallbackExistingRaw?.planId
                    when {
                        fallbackSupervisorMatch && !fallbackAdminId.isNullOrBlank() && fallbackAdminId != administrationId -> {
                            throw PlanRemotePermissionException("لا يمكن نقل التكليف إلى إدارة تعليمية أخرى.")
                        }
                        fallbackSupervisorMatch && !fallbackPlanId.isNullOrBlank() && fallbackPlanId != assignment.planId -> {
                            throw PlanRemoteValidationException(
                                message = "لا يمكن تغيير الخطة المرتبطة بتكليف قائم.",
                                validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                            )
                        }
                        else -> {
                            throw PlanRemoteConflictException("التكليف المطلوب تحديثه غير موجود أو غير متاح.")
                        }
                    }
                }
                val preflightExisting = PlanFirestoreSupport.mapDocumentToPlanAssignment(preflightExistingRaw)
                    ?: throw PlanRemoteValidationException(
                        message = "بيانات التكليف الحالية على الخادم غير مكتملة.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )
                if (preflightExisting.administrationId != administrationId) {
                    throw PlanRemotePermissionException("لا يمكن نقل التكليف إلى إدارة تعليمية أخرى.")
                }
                val oldAdminId = preflightExisting.administrationId!!
                val oldSupervisorId = preflightExisting.supervisorId!!
                val calcOldLockId = PlanFirestoreSupport.getAssignmentLockId(
                    administrationId = oldAdminId,
                    supervisorId = oldSupervisorId,
                    schoolId = preflightExisting.schoolId,
                    targetDateMillis = preflightExisting.targetDate
                )
                val calcOldPlanSchoolLockId = PlanFirestoreSupport.getPlanSchoolLockId(
                    preflightExisting.planId,
                    preflightExisting.schoolId
                )
                val newPlanSchoolLockIdForPreflight = PlanFirestoreSupport.getPlanSchoolLockId(
                    preflightExisting.planId,
                    assignment.schoolId
                )
                val oldWasExempted = preflightExisting.status == PlanAssignmentStatus.EXEMPTED
                val needOldAssignmentLockPreflight = !oldWasExempted &&
                    (calcOldLockId != newLockId || assignment.status == PlanAssignmentStatus.EXEMPTED)
                val needOldPlanSchoolLockPreflight = calcOldPlanSchoolLockId != newPlanSchoolLockIdForPreflight

                preflightOldLockId = calcOldLockId
                preflightOldPlanSchoolLockId = calcOldPlanSchoolLockId
                preflightOldWasExempted = oldWasExempted
                preflightOldAssignmentLock = if (needOldAssignmentLockPreflight) {
                    gateway.findAssignmentLockForOwner(
                        lockId = calcOldLockId,
                        administrationId = oldAdminId,
                        supervisorId = oldSupervisorId
                    )
                } else {
                    null
                }
                preflightOldPlanSchoolLock = if (needOldPlanSchoolLockPreflight) {
                    gateway.findPlanSchoolLockForOwner(
                        lockId = calcOldPlanSchoolLockId,
                        administrationId = oldAdminId,
                        supervisorId = oldSupervisorId
                    )
                } else {
                    null
                }
            } else {
                preflightOldLockId = null
                preflightOldPlanSchoolLockId = null
                preflightOldWasExempted = false
                preflightOldAssignmentLock = null
                preflightOldPlanSchoolLock = null
            }

            transactionStarted = true
            val updatedAssignment = gateway.runTransaction { tx ->
                val existingRaw = tx.getPlanAssignment(assignment.assignmentId)
                    ?: throw PlanRemoteConflictException("التكليف المطلوب تحديثه غير موجود على الخادم.")
                val existing = PlanFirestoreSupport.mapDocumentToPlanAssignment(existingRaw)
                    ?: throw PlanRemoteValidationException(
                        message = "بيانات التكليف الحالية على الخادم غير مكتملة.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )

                if (existing.administrationId != administrationId) {
                    throw PlanRemotePermissionException("لا يمكن نقل التكليف إلى إدارة تعليمية أخرى.")
                }
                if (existing.planId != assignment.planId) {
                    throw PlanRemoteValidationException(
                        message = "لا يمكن تغيير الخطة المرتبطة بتكليف قائم.",
                        validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                    )
                }

                val statusCheck = PlanValidator.validateAssignmentForUpdate(
                    assignment = assignment,
                    currentServerStatus = existing.status
                )
                if (statusCheck is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(statusCheck.message, statusCheck.errors)
                }

                val currentServerVersion = existing.version
                    ?: throw PlanRemoteValidationException(
                        message = "رقم إصدار التكليف الحالي مفقود على الخادم.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )
                if (currentServerVersion != expectedVersion) {
                    throw PlanRemoteConflictException(
                        "تم تعديل التكليف من جلسة أخرى؛ الإصدار الحالي ($currentServerVersion) لا يطابق المتوقع ($expectedVersion)."
                    )
                }

                if (caller.role != UserRole.GENERAL_SUPERVISOR && tx.getPlanHistory(effectiveHistoryId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                }

                val oldLockId = PlanFirestoreSupport.getAssignmentLockId(
                    administrationId = existing.administrationId!!,
                    supervisorId = existing.supervisorId!!,
                    schoolId = existing.schoolId,
                    targetDateMillis = existing.targetDate
                )
                val oldPlanSchoolLockId = PlanFirestoreSupport.getPlanSchoolLockId(existing.planId, existing.schoolId)
                val newPlanSchoolLockId = PlanFirestoreSupport.getPlanSchoolLockId(existing.planId, assignment.schoolId)

                if (isGeneralSupervisor) {
                    if (oldLockId != preflightOldLockId ||
                        oldPlanSchoolLockId != preflightOldPlanSchoolLockId ||
                        (existing.status == PlanAssignmentStatus.EXEMPTED) != preflightOldWasExempted
                    ) {
                        throw PlanRemoteConflictException(
                            "تغيرت بيانات التكليف أو حالة القفل أثناء المعالجة؛ يرجى إعادة المحاولة."
                        )
                    }
                }

                val existingOldLock = if (isGeneralSupervisor) {
                    preflightOldAssignmentLock
                } else {
                    tx.getAssignmentLock(oldLockId)
                }

                val existingOldPlanSchoolLock = if (isGeneralSupervisor) {
                    preflightOldPlanSchoolLock
                } else {
                    tx.getPlanSchoolLock(oldPlanSchoolLockId)
                }

                if (caller.role != UserRole.GENERAL_SUPERVISOR) {
                    val existingNewPlanSchoolLock = if (newPlanSchoolLockId == oldPlanSchoolLockId) {
                        existingOldPlanSchoolLock
                    } else {
                        tx.getPlanSchoolLock(newPlanSchoolLockId)
                    }
                    if (existingNewPlanSchoolLock != null &&
                        existingNewPlanSchoolLock.active != false &&
                        !existingNewPlanSchoolLock.assignmentId.isNullOrBlank() &&
                        existingNewPlanSchoolLock.assignmentId != assignment.assignmentId
                    ) {
                        val conflictingAssign = tx.getPlanAssignment(existingNewPlanSchoolLock.assignmentId)
                            ?.let(PlanFirestoreSupport::mapDocumentToPlanAssignment)
                        val isConflictingActive = conflictingAssign != null &&
                            conflictingAssign.planId == existing.planId &&
                            conflictingAssign.schoolId == assignment.schoolId
                        if (isConflictingActive) {
                            throw PlanRemoteConflictException(
                                "تمت إضافة هذا المعهد/المدرسة بالفعل ضمن نفس الخطة الشهرية حتى لو اختلف التاريخ المستهدف أو حالة التكليف."
                            )
                        }
                    }
                }

                if (assignment.status != PlanAssignmentStatus.EXEMPTED && caller.role != UserRole.GENERAL_SUPERVISOR) {
                    val existingNewLock = if (newLockId == oldLockId) {
                        existingOldLock
                    } else {
                        tx.getAssignmentLock(newLockId)
                    }
                    if (existingNewLock != null &&
                        existingNewLock.active != false &&
                        !existingNewLock.assignmentId.isNullOrBlank() &&
                        existingNewLock.assignmentId != assignment.assignmentId
                    ) {
                        val conflictingAssign = tx.getPlanAssignment(existingNewLock.assignmentId)
                            ?.let(PlanFirestoreSupport::mapDocumentToPlanAssignment)
                        val conflictingPlan = conflictingAssign?.let { tx.getMonthlyPlan(it.planId) }
                            ?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
                        val isConflictingActive = conflictingAssign != null &&
                            conflictingAssign.administrationId == administrationId &&
                            conflictingAssign.supervisorId == supervisorId &&
                            conflictingAssign.schoolId == assignment.schoolId &&
                            PlanDateUtils.isSameCanonicalUtcDay(conflictingAssign.targetDate, assignment.targetDate) &&
                            conflictingAssign.status != PlanAssignmentStatus.EXEMPTED &&
                            (conflictingPlan == null || conflictingPlan.status != MonthlyPlanStatus.CANCELLED)
                        if (isConflictingActive) {
                            throw PlanRemoteConflictException(
                                "يوجد تكليف مسجل بالفعل لهذه المدرسة للموجه نفسه في اليوم التقويمي المحدد."
                            )
                        }
                    }
                }

                val parentPlan = validateAssignmentRelationsInTransaction(
                    tx = tx,
                    caller = caller,
                    planId = existing.planId,
                    administrationId = administrationId,
                    supervisorId = supervisorId,
                    schoolId = assignment.schoolId
                )

                val historyRecord = PlanHistory(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = parentPlan.administrationId,
                    action = "ASSIGNMENT_UPDATED",
                    performedBy = caller.employeeId,
                    details = details,
                    createdAt = assignment.updatedAt ?: 1L
                )
                val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
                if (historyValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
                }

                val nextVersion = currentServerVersion + 1
                val updatePayload = PlanFirestoreSupport.buildPlanAssignmentUpdatePayload(
                    assignment = assignment,
                    nextVersion = nextVersion
                )
                val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = parentPlan.administrationId,
                    action = historyRecord.action,
                    performedBy = caller.employeeId,
                    details = details
                )

                tx.updatePlanAssignment(existing.assignmentId, updatePayload)

                val shouldReleaseOldLock = existingOldLock != null &&
                    existingOldLock.active != false &&
                    existingOldLock.assignmentId == existing.assignmentId &&
                    (oldLockId != newLockId || assignment.status == PlanAssignmentStatus.EXEMPTED)
                if (shouldReleaseOldLock) {
                    tx.setAssignmentLock(
                        oldLockId,
                        PlanFirestoreSupport.buildAssignmentLockReleasePayload(oldLockId, existingOldLock!!)
                    )
                }

                val shouldReleaseOldPlanSchoolLock = existingOldPlanSchoolLock != null &&
                    existingOldPlanSchoolLock.active != false &&
                    existingOldPlanSchoolLock.assignmentId == existing.assignmentId &&
                    oldPlanSchoolLockId != newPlanSchoolLockId
                if (shouldReleaseOldPlanSchoolLock) {
                    tx.setPlanSchoolLock(
                        oldPlanSchoolLockId,
                        PlanFirestoreSupport.buildPlanSchoolLockReleasePayload(oldPlanSchoolLockId, existingOldPlanSchoolLock!!)
                    )
                }

                tx.setPlanSchoolLock(
                    newPlanSchoolLockId,
                    PlanFirestoreSupport.buildPlanSchoolLockClaimPayload(
                        lockId = newPlanSchoolLockId,
                        assignmentId = assignment.assignmentId,
                        planId = existing.planId,
                        administrationId = administrationId,
                        supervisorId = supervisorId,
                        schoolId = assignment.schoolId
                    )
                )

                if (assignment.status != PlanAssignmentStatus.EXEMPTED) {
                    tx.setAssignmentLock(newLockId, newLockPayload)
                }
                tx.setPlanHistory(effectiveHistoryId, historyPayload)
                assignment.copy(version = nextVersion)
            }

            val committed = try {
                gateway.getPlanAssignmentDocument(assignment.assignmentId)
                    ?.let(PlanFirestoreSupport::mapDocumentToPlanAssignment)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            Result.success(committed ?: updatedAssignment)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "${PlanFirestoreSupport.COLLECTION_PLAN_ASSIGNMENTS}/${assignment.assignmentId}")
            val caller = verifiedCaller
            val adminId = assignment.administrationId
            if (transactionStarted && caller != null && !adminId.isNullOrBlank() &&
                PlanFirestoreSupport.isPermissionDeniedFirestoreException(e)
            ) {
                val conflictEx = recheckAssignmentVersionConflict(
                    caller = caller,
                    planId = assignment.planId,
                    assignmentId = assignment.assignmentId,
                    administrationId = adminId,
                    expectedVersion = expectedVersion,
                    originalError = e
                )
                if (conflictEx != null) {
                    return Result.failure(conflictEx)
                }
            }
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "التكليف"))
        }
    }

    private suspend fun recheckAssignmentVersionConflict(
        caller: User,
        planId: String,
        assignmentId: String,
        administrationId: String,
        expectedVersion: Int,
        originalError: Throwable
    ): PlanRemoteConflictException? {
        if (caller.role !in setOf(UserRole.GENERAL_ADMIN, UserRole.ADMINISTRATION_MANAGER, UserRole.GENERAL_SUPERVISOR)) {
            return null
        }
        val raw = try {
            if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                gateway.listPlanAssignmentDocuments(
                    planId = planId,
                    administrationId = administrationId,
                    supervisorId = caller.employeeId
                ).firstOrNull { it.assignmentId == assignmentId }
            } else {
                gateway.getPlanAssignmentDocument(assignmentId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val serverAssignment = raw?.let(PlanFirestoreSupport::mapDocumentToPlanAssignment) ?: return null
        val scopeMatches = when (caller.role) {
            UserRole.GENERAL_ADMIN -> true
            UserRole.ADMINISTRATION_MANAGER -> serverAssignment.administrationId == caller.administrationId
            UserRole.GENERAL_SUPERVISOR -> serverAssignment.supervisorId == caller.employeeId &&
                serverAssignment.administrationId == administrationId
            UserRole.SUPERVISOR -> false
        }
        val serverVersion = serverAssignment.version ?: return null
        return if (scopeMatches && serverVersion != expectedVersion) {
            PlanRemoteConflictException(
                "تم تعديل التكليف من جلسة أخرى؛ الإصدار الحالي ($serverVersion) لا يطابق المتوقع ($expectedVersion).",
                originalError
            )
        } else {
            null
        }
    }

    private fun validateAssignmentRelationsInTransaction(
        tx: PlanTransactionScope,
        caller: User,
        planId: String,
        administrationId: String,
        supervisorId: String,
        schoolId: String
    ): com.example.domain.model.MonthlyPlan {
        PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, administrationId)

        val rawPlan = tx.getMonthlyPlan(planId)
        if (rawPlan == null) {
            val reason = "ASSIGNMENT_RELATION_INVALID"
            Log.w(
                "PlanDiagnostic",
                "Plan validation failed [$reason]: planStatus=null, adminMatch=false, failedCondition=PLAN_DOCUMENT_MISSING"
            )
            throw PlanRemoteValidationException(
                message = "الخطة الشهرية المرتبطة بالتكليف غير موجودة على الخادم.",
                validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID),
                diagnosticReason = reason
            )
        }

        val plan = PlanFirestoreSupport.mapDocumentToMonthlyPlan(rawPlan)
        if (plan == null) {
            val reason = "ASSIGNMENT_RELATION_INVALID"
            Log.w(
                "PlanDiagnostic",
                "Plan validation failed [$reason]: planStatus=${rawPlan.status}, adminMatch=${rawPlan.administrationId == administrationId}, failedCondition=PLAN_RECORD_INCOMPLETE"
            )
            throw PlanRemoteValidationException(
                message = "بيانات الخطة الشهرية المرتبطة غير صالحة أو غير مكتملة.",
                validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD),
                diagnosticReason = reason
            )
        }

        val isZonePlan = plan.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID
        if (caller.role == UserRole.GENERAL_SUPERVISOR) {
            if (!isZonePlan || plan.supervisorId != caller.employeeId) {
                throw PlanRemotePermissionException(
                    "الموجه العام يمكنه فقط إدارة تكليفات خطته الشهرية التابعة لمنطقة المنيا الأزهرية."
                )
            }
            if (plan.status !in PlanValidator.ZONE_SUPERVISOR_ALLOWED_STATUSES) {
                throw PlanRemotePermissionException(
                    "لا يمكن للموجه العام إضافة أو تعديل تكليفات بعد اعتماد الخطة الشهرية أو تغيير حالتها."
                )
            }
        }
        if (!isZonePlan && plan.administrationId != administrationId) {
            val reason = "PLAN_ADMINISTRATION_MISMATCH"
            Log.w(
                "PlanDiagnostic",
                "Plan validation failed [$reason]: planStatus=${plan.status}, adminMatch=false, failedCondition=PLAN_ADMINISTRATION_MISMATCH"
            )
            throw PlanRemoteValidationException(
                message = "التكليف يتبع إدارة تعليمية مختلفة عن الخطة الشهرية.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID),
                diagnosticReason = reason
            )
        }
        if (isZonePlan && !PlanValidator.isValidEducationalAdministrationId(administrationId)) {
            val reason = "PLAN_ADMINISTRATION_MISMATCH"
            throw PlanRemoteValidationException(
                message = "تكليف الموجه العام يجب أن يرتبط بالإدارة التعليمية الأصلية للمعهد.",
                validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID),
                diagnosticReason = reason
            )
        }

        if (plan.supervisorId != supervisorId) {
            val reason = "ASSIGNMENT_RELATION_INVALID"
            Log.w(
                "PlanDiagnostic",
                "Plan validation failed [$reason]: planStatus=${plan.status}, adminMatch=true, failedCondition=ASSIGNMENT_SUPERVISOR_MISMATCH_WITH_PLAN"
            )
            throw PlanRemoteValidationException(
                message = "الموجه المحدد للتكليف لا يطابق موجه الخطة الشهرية.",
                validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID),
                diagnosticReason = reason
            )
        }

        if (plan.status == MonthlyPlanStatus.CANCELLED || plan.status == MonthlyPlanStatus.COMPLETED) {
            val reason = "PLAN_STATUS_NOT_ASSIGNABLE"
            Log.w(
                "PlanDiagnostic",
                "Plan validation failed [$reason]: planStatus=${plan.status}, adminMatch=true, failedCondition=PLAN_STATUS_NOT_ASSIGNABLE"
            )
            throw PlanRemoteValidationException(
                message = "لا يمكن إضافة أو تعديل تكليفات على خطة منتهية أو ملغاة.",
                validationErrors = listOf(PlanValidationError.INVALID_PLAN_STATUS),
                diagnosticReason = reason
            )
        }

        Log.d(
            "PlanDiagnostic",
            "Plan relation validation passed: planStatus=${plan.status}, isZonePlan=$isZonePlan"
        )

        PlanFirestoreSupport.validateSupervisorInTransaction(tx, supervisorId, plan.administrationId)
        PlanFirestoreSupport.validateSchoolInTransaction(
            tx = tx,
            schoolId = schoolId,
            expectedAdministrationId = administrationId,
            requireInstituteOnly = isZonePlan
        )
        return plan
    }
}
