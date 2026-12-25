package com.example.data.remote

import com.example.domain.model.AdminNotesUpdate
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.domain.repository.AuthSessionProvider
import com.example.security.PlanDateUtils
import com.example.security.PlanValidationError
import com.example.security.PlanValidationResult
import com.example.security.PlanValidator
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicReference

class MonthlyPlanRemoteDataSource internal constructor(
    private val gateway: PlanFirestoreGateway,
    private val authSessionProvider: AuthSessionProvider
) {
    constructor(
        firestore: FirebaseFirestore,
        authSessionProvider: AuthSessionProvider
    ) : this(
        gateway = FirebasePlanFirestoreGateway(firestore),
        authSessionProvider = authSessionProvider
    )

    suspend fun fetchMonthlyPlans(
        administrationIdFilter: String? = null,
        supervisorIdFilter: String? = null
    ): Result<List<MonthlyPlan>> {
        val cleanAdminFilter = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }
        val cleanSupervisorFilter = supervisorIdFilter?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            val (queryAdminId, querySupervisorId) = when (caller.role) {
                UserRole.GENERAL_ADMIN -> cleanAdminFilter to cleanSupervisorFilter
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminFilter != null && cleanAdminFilter != caller.administrationId) {
                        throw PlanRemotePermissionException(
                            "مدير الإدارة لا يملك صلاحية قراءة خطط إدارة تعليمية أخرى."
                        )
                    }
                    caller.administrationId to cleanSupervisorFilter
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                    val expectedAdmin = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                        OrgConstants.MINYA_AZHARI_ZONE_ID
                    } else {
                        caller.administrationId
                    }
                    if (cleanAdminFilter != null && cleanAdminFilter != expectedAdmin) {
                        throw PlanRemotePermissionException(
                            "الموجه لا يملك صلاحية قراءة خطط جهة أو إدارة تعليمية أخرى."
                        )
                    }
                    if (cleanSupervisorFilter != null && cleanSupervisorFilter != caller.employeeId) {
                        throw PlanRemotePermissionException(
                            "الموجه لا يملك صلاحية قراءة خطط موجه آخر."
                        )
                    }
                    expectedAdmin to caller.employeeId
                }
            }

            val rawDocs = gateway.listMonthlyPlanDocuments(
                administrationId = queryAdminId,
                supervisorId = querySupervisorId
            )
            val mapped = rawDocs.mapNotNull(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
            val scoped = PlanFirestoreSupport.enforceMonthlyPlanScope(mapped, caller)
                .sortedWith(compareByDescending<MonthlyPlan> { it.year }.thenByDescending { it.month }.thenBy { it.planId })
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS)
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطط الشهرية"))
        }
    }

    suspend fun fetchMonthlyPlanById(planId: String): Result<MonthlyPlan?> {
        val trimmedPlanId = planId.trim()
        if (!PlanValidator.isValidId(trimmedPlanId)) {
            return Result.failure(
                PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            )
        }

        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            if (caller.role.isAnySupervisor) {
                val scopedList = gateway.listMonthlyPlanDocuments(
                    administrationId = caller.administrationId,
                    supervisorId = caller.employeeId
                ).mapNotNull(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
                return Result.success(scopedList.firstOrNull { it.planId == trimmedPlanId })
            }

            val rawDoc = gateway.getMonthlyPlanDocument(trimmedPlanId)
                ?: return Result.success(null)
            val plan = PlanFirestoreSupport.mapDocumentToMonthlyPlan(rawDoc)
                ?: return Result.failure(
                    PlanRemoteValidationException(
                        message = "مستند الخطة الشهرية على الخادم غير مكتمل أو غير صالح.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )
                )

            if (caller.role == UserRole.ADMINISTRATION_MANAGER && plan.administrationId != caller.administrationId) {
                throw PlanRemotePermissionException("مدير الإدارة لا يملك صلاحية عرض خطة إدارة أخرى.")
            }

            Result.success(plan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/$trimmedPlanId")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }

    suspend fun createMonthlyPlan(
        plan: MonthlyPlan,
        details: String = "إنشاء خطة شهرية جديدة",
        historyId: String? = null
    ): Result<MonthlyPlan> {
        val currentStep = AtomicReference(
            OperationType.GET to PlanFirestoreSupport.COLLECTION_USERS
        )
        return try {
            currentStep.set(OperationType.GET to PlanFirestoreSupport.COLLECTION_USERS)
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            val targetPlanPath = if (plan.planId.isNotBlank()) {
                "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}"
            } else {
                PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS
            }
            currentStep.set(OperationType.CREATE to targetPlanPath)
            val planValidation = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                if (plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
                    plan.supervisorId != caller.employeeId
                ) {
                    throw PlanRemotePermissionException(
                        "الموجه العام يمكنه فقط إنشاء خطة شهرية لنفسه تابعة لمنطقة المنيا الأزهرية."
                    )
                }
                PlanValidator.validateZoneSelfPlanForCreation(plan, caller)
            } else {
                PlanFirestoreSupport.requireWriteAuthority(caller, plan.administrationId)
                PlanValidator.validatePlanForCreation(plan, caller.employeeId)
            }
            if (planValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(planValidation.message, planValidation.errors)
            }

            val requestedHistoryId = historyId?.trim()?.takeIf { it.isNotEmpty() }
            val hasExplicitHistoryId = requestedHistoryId != null
            val effectiveHistoryId = requestedHistoryId ?: PlanFirestoreSupport.generateHistoryId()
            val historyRecord = PlanHistory(
                historyId = effectiveHistoryId,
                planId = plan.planId,
                administrationId = plan.administrationId,
                action = "PLAN_CREATED",
                performedBy = caller.employeeId,
                details = details,
                createdAt = plan.createdAt ?: 1L
            )
            val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
            if (historyValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
            }

            val planPayload = PlanFirestoreSupport.buildMonthlyPlanCreatePayload(plan, caller.employeeId)
            val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                historyId = effectiveHistoryId,
                planId = plan.planId,
                administrationId = plan.administrationId,
                action = historyRecord.action,
                performedBy = caller.employeeId,
                details = details
            )

            val planLockId = PlanFirestoreSupport.getMonthlyPlanLockId(plan.administrationId, plan.supervisorId, plan.year, plan.month)
            val planLockPayload = PlanFirestoreSupport.buildMonthlyPlanLockClaimPayload(planLockId, plan)

            gateway.runTransaction { tx ->
                val skipEmptyReads = caller.role == UserRole.GENERAL_SUPERVISOR
                if (!skipEmptyReads) {
                    currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}")
                    if (tx.getMonthlyPlan(plan.planId) != null) {
                        throw PlanRemoteConflictException("الخطة الشهرية بالمعرّف '${plan.planId}' موجودة مسبقًا.")
                    }
                    if (hasExplicitHistoryId) {
                        currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_PLAN_HISTORY}/$effectiveHistoryId")
                        if (tx.getPlanHistory(effectiveHistoryId) != null) {
                            throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                        }
                    }

                    if (plan.status != MonthlyPlanStatus.CANCELLED) {
                        currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLAN_LOCKS}/$planLockId")
                        val existingLock = tx.getMonthlyPlanLock(planLockId)
                        if (existingLock != null &&
                            existingLock.active != false &&
                            !existingLock.planId.isNullOrBlank() &&
                            existingLock.planId != plan.planId
                        ) {
                            currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${existingLock.planId}")
                            val conflictingPlan = tx.getMonthlyPlan(existingLock.planId)
                                ?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
                            val isConflictingActive = conflictingPlan != null &&
                                conflictingPlan.administrationId == plan.administrationId &&
                                conflictingPlan.supervisorId == plan.supervisorId &&
                                conflictingPlan.year == plan.year &&
                                conflictingPlan.month == plan.month &&
                                conflictingPlan.status != MonthlyPlanStatus.CANCELLED
                            if (isConflictingActive) {
                                throw PlanRemoteConflictException(
                                    "توجد خطة شهرية قائمة بالفعل لهذا الموجه في الشهر والسنة المحددين."
                                )
                            }
                        }
                    }
                }

                currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_ADMINISTRATIONS}/${plan.administrationId}")
                PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, plan.administrationId)
                currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_USERS}/${plan.supervisorId}")
                PlanFirestoreSupport.validateSupervisorInTransaction(tx, plan.supervisorId, plan.administrationId)

                currentStep.set(OperationType.CREATE to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}")
                tx.setMonthlyPlan(plan.planId, planPayload)
                if (plan.status != MonthlyPlanStatus.CANCELLED) {
                    currentStep.set(OperationType.WRITE to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLAN_LOCKS}/$planLockId")
                    tx.setMonthlyPlanLock(planLockId, planLockPayload)
                }
                currentStep.set(OperationType.CREATE to "${PlanFirestoreSupport.COLLECTION_PLAN_HISTORY}/$effectiveHistoryId")
                tx.setPlanHistory(effectiveHistoryId, historyPayload)
            }

            val committed = try {
                gateway.getMonthlyPlanDocument(plan.planId)
                    ?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            Result.success(committed ?: plan.copy(version = 1, createdBy = caller.employeeId))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val (failedOperation, failedPath) = currentStep.get()
            handleFirestoreError(e, failedOperation, failedPath)
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }

    suspend fun createZonePlanWithAssignments(
        plan: MonthlyPlan,
        assignments: List<PlanAssignment>,
        details: String = "إعداد خطة شهرية للموجه العام",
        historyId: String? = null
    ): Result<Pair<MonthlyPlan, List<PlanAssignment>>> {
        val currentStep = AtomicReference(OperationType.GET to PlanFirestoreSupport.COLLECTION_USERS)
        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            if (caller.role != UserRole.GENERAL_SUPERVISOR) {
                throw PlanRemotePermissionException("هذه العملية مخصصة للموجه العام (GENERAL_SUPERVISOR) فقط.")
            }
            if (plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
                plan.supervisorId != caller.employeeId
            ) {
                throw PlanRemotePermissionException(
                    "الموجه العام يمكنه فقط إنشاء خطة شهرية لنفسه تابعة لمنطقة المنيا الأزهرية."
                )
            }
            val planValidation = PlanValidator.validateZoneSelfPlanForCreation(plan, caller)
            if (planValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(planValidation.message, planValidation.errors)
            }
            if (assignments.isEmpty()) {
                throw PlanRemoteValidationException(
                    message = "يرجى إضافة معهد واحد على الأقل إلى الخطة الشهرية.",
                    validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID)
                )
            }
            if (assignments.size > MAX_ATOMIC_ZONE_ASSIGNMENTS) {
                throw PlanRemoteValidationException(
                    message = "يتجاوز عدد المعاهد (${assignments.size}) الحد الأقصى للحفظ الذري ($MAX_ATOMIC_ZONE_ASSIGNMENTS معهدًا في معاملة واحدة).",
                    validationErrors = listOf(PlanValidationError.INVALID_ASSIGNMENT_ID)
                )
            }

            // Pre-validate each assignment & forbid duplicate institute within the same plan regardless of targetDate
            val seenSchoolIds = mutableSetOf<String>()
            val seenAssignmentIds = mutableSetOf<String>()
            for (asg in assignments) {
                if (asg.planId != plan.planId) {
                    throw PlanRemoteValidationException(
                        message = "معرّف الخطة في التكليف '${asg.assignmentId}' لا يطابق الخطة '${plan.planId}'.",
                        validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                    )
                }
                if (asg.supervisorId != caller.employeeId) {
                    throw PlanRemotePermissionException("لا يمكن للموجه العام تكليف موجه آخر.")
                }
                if (asg.status == PlanAssignmentStatus.COMPLETED) {
                    throw PlanRemoteValidationException(
                        message = "لا يمكن إنشاء تكليف مكتمل مباشرة.",
                        validationErrors = listOf(PlanValidationError.DIRECT_COMPLETION_NOT_ALLOWED)
                    )
                }
                val asgVal = PlanValidator.validateAssignmentForCreation(asg)
                if (asgVal is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(asgVal.message, asgVal.errors)
                }
                if (!PlanDateUtils.isDateInMonthAndYear(asg.targetDate, plan.month, plan.year)) {
                    throw PlanRemoteValidationException(
                        message = "التاريخ المستهدف للمعهد '${asg.schoolId}' لا يقع ضمن شهر وسنة الخطة.",
                        validationErrors = listOf(PlanValidationError.INVALID_TARGET_DATE)
                    )
                }
                if (!seenAssignmentIds.add(asg.assignmentId)) {
                    throw PlanRemoteConflictException("تكرار معرّف التكليف '${asg.assignmentId}' داخل نفس الطلب.")
                }
                if (!seenSchoolIds.add(asg.schoolId)) {
                    throw PlanRemoteConflictException(
                        "لا يمكن تكرار نفس المعهد (${asg.schoolId}) داخل الخطة الشهرية نفسها حتى لو اختلف التاريخ المستهدف أو حالة التكليف."
                    )
                }
            }

            // Pre-flight validation using single-doc reads (NOT a multi-doc transaction) so invalid
            // schools/administrations fail before any DRAFT plan header or lock is written.
            currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_USERS}/${plan.supervisorId}")
            val supSnapshot = gateway.getUserReference(plan.supervisorId)
            if (!supSnapshot.exists || supSnapshot.uid.isNullOrBlank()) {
                throw PlanRemoteValidationException(
                    message = "ملف الموجه غير موجود على الخادم.",
                    validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID)
                )
            }
            if (supSnapshot.isActive != true || supSnapshot.isApproved != true ||
                supSnapshot.roleRaw != UserRole.GENERAL_SUPERVISOR.name ||
                supSnapshot.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID
            ) {
                throw PlanRemotePermissionException(
                    "حساب الموجه العام غير نشط أو غير معتمد أو غير مرتبط بمنطقة المنيا الأزهرية."
                )
            }

            val uniqueAdminIds = assignments.mapNotNull { it.administrationId }.distinct()
            for (adminId in uniqueAdminIds) {
                currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_ADMINISTRATIONS}/$adminId")
                val adminRef = gateway.getAdministrationReference(adminId)
                if (!adminRef.exists || adminRef.administrationId != adminId || adminRef.isActive != true) {
                    throw PlanRemoteValidationException(
                        message = "الإدارة التعليمية '$adminId' غير موجودة أو غير نشطة.",
                        validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
                    )
                }
            }

            for (asg in assignments) {
                currentStep.set(OperationType.GET to "schools/${asg.schoolId}")
                val schoolRef = gateway.getSchoolReference(asg.schoolId)
                if (!schoolRef.exists || schoolRef.schoolId != asg.schoolId) {
                    throw PlanRemoteValidationException(
                        message = "المعهد '${asg.schoolId}' غير موجود على الخادم.",
                        validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID)
                    )
                }
                if (schoolRef.isActive != true) {
                    throw PlanRemoteValidationException(
                        message = "المعهد '${asg.schoolId}' غير نشط ولا يمكن تكليفه.",
                        validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID)
                    )
                }
                if (schoolRef.type != OrgConstants.INSTITUTE_TYPE) {
                    throw PlanRemoteValidationException(
                        message = "الموجه العام يمكنه تكليف المعاهد الأزهرية (INSTITUTE) فقط؛ '${asg.schoolId}' ليس معهدًا.",
                        validationErrors = listOf(PlanValidationError.INVALID_SCHOOL_ID)
                    )
                }
                if (schoolRef.administrationId != asg.administrationId) {
                    throw PlanRemoteValidationException(
                        message = "الإدارة التعليمية الأصلية للمعهد '${asg.schoolId}' لا تطابق بيانات التكليف.",
                        validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
                    )
                }
            }

            // Step 1: Check existing plan via owner-scoped list (avoids resource == null existence oracle)
            val existingOwnPlan = gateway.listMonthlyPlanDocuments(
                administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
                supervisorId = caller.employeeId
            ).mapNotNull(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
                .firstOrNull { it.planId == plan.planId }

            val requestedTargetStatus = plan.status
            val draftPlan = plan.copy(status = MonthlyPlanStatus.DRAFT, version = 1, createdBy = caller.employeeId)
            val planLockId = PlanFirestoreSupport.getMonthlyPlanLockId(plan.administrationId, plan.supervisorId, plan.year, plan.month)
            val effectiveHistoryId = historyId?.trim()?.takeIf { it.isNotEmpty() }
                ?: PlanFirestoreSupport.generateHistoryId()

            val existingAssignments: List<PlanAssignment> = if (existingOwnPlan != null) {
                if (existingOwnPlan.month != plan.month ||
                    existingOwnPlan.year != plan.year ||
                    existingOwnPlan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
                    existingOwnPlan.supervisorId != caller.employeeId
                ) {
                    throw PlanRemoteConflictException(
                        "الخطة الشهرية بالمعرّف '${plan.planId}' موجودة مسبقًا بمحتوى مختلف؛ لا يمكن إعادة الإنشاء."
                    )
                }
                val fetchedAsgs = gateway.listPlanAssignmentDocuments(
                    planId = plan.planId,
                    administrationId = null,
                    supervisorId = caller.employeeId
                ).mapNotNull(PlanFirestoreSupport::mapDocumentToPlanAssignment)

                val requestedBySchool = assignments.associateBy { it.schoolId }
                for (existingAsg in fetchedAsgs) {
                    val requested = requestedBySchool[existingAsg.schoolId]
                        ?: throw PlanRemoteConflictException(
                            "الخطة '${plan.planId}' تحتوي بالفعل على تكليف لمعهد غير موجود في الطلب الحالي (${existingAsg.schoolId})."
                        )
                    val sameDay = PlanDateUtils.toCanonicalUtcDayKeyString(existingAsg.targetDate) ==
                        PlanDateUtils.toCanonicalUtcDayKeyString(requested.targetDate)
                    if (existingAsg.administrationId != requested.administrationId || !sameDay) {
                        throw PlanRemoteConflictException(
                            "تضارب في التكليف القائم للمعهد '${existingAsg.schoolId}' داخل الخطة '${plan.planId}'."
                        )
                    }
                }

                val expectedKeySet = assignments.map {
                    Triple(it.schoolId, it.administrationId, PlanDateUtils.toCanonicalUtcDayKeyString(it.targetDate))
                }.toSet()
                val actualKeySet = fetchedAsgs.map {
                    Triple(it.schoolId, it.administrationId, PlanDateUtils.toCanonicalUtcDayKeyString(it.targetDate))
                }.toSet()

                if (existingOwnPlan.status == requestedTargetStatus && expectedKeySet == actualKeySet) {
                    return Result.success(existingOwnPlan to fetchedAsgs)
                }
                if (existingOwnPlan.status != MonthlyPlanStatus.DRAFT) {
                    throw PlanRemoteConflictException(
                        "الخطة الشهرية '${plan.planId}' في حالة (${existingOwnPlan.status}) ولا يمكن استكمال إضافة تكليفات إليها."
                    )
                }
                fetchedAsgs
            } else {
                // Header-first atomic transaction: plan header ALWAYS starts in DRAFT (never PENDING_APPROVAL/APPROVED)
                // Exact rules doc access-call budget: users/{empId} (1) + monthly_plan_locks/{mpLock} (1) + monthly_plans/{planId} (1) = 3 <= 20
                val planPayload = PlanFirestoreSupport.buildMonthlyPlanCreatePayload(draftPlan, caller.employeeId)
                val planLockPayload = PlanFirestoreSupport.buildMonthlyPlanLockClaimPayload(planLockId, draftPlan)
                val headerHistoryRecord = PlanHistory(
                    historyId = effectiveHistoryId,
                    planId = plan.planId,
                    administrationId = plan.administrationId,
                    action = "PLAN_CREATED",
                    performedBy = caller.employeeId,
                    details = details,
                    createdAt = plan.createdAt ?: 1L
                )
                val historyValidation = PlanValidator.validatePlanHistoryForCreation(headerHistoryRecord, caller.employeeId)
                if (historyValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
                }
                val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                    historyId = effectiveHistoryId,
                    planId = plan.planId,
                    administrationId = plan.administrationId,
                    action = headerHistoryRecord.action,
                    performedBy = caller.employeeId,
                    details = details
                )
                gateway.runTransaction { tx ->
                    currentStep.set(OperationType.CREATE to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}")
                    tx.setMonthlyPlan(plan.planId, planPayload)
                    tx.setMonthlyPlanLock(planLockId, planLockPayload)
                    tx.setPlanHistory(effectiveHistoryId, historyPayload)
                }
                emptyList()
            }

            // Step 2: Persist remaining assignments in small bounded atomic transactions
            // Each chunk of ZONE_ASSIGNMENT_CHUNK_SIZE (3) stays strictly under Firestore limits:
            //   - Per individual operation: max 6 unique rule lookups (<= 10)
            //   - Per entire transaction: 1 (user) + 1 (plan) + <=3 (admins) + 3 (schools) + 3 (asgs) + 3 (psLocks) + 3 (asLocks) = max 17 (<= 20)
            val alreadyPersistedSchoolIds = existingAssignments.map { it.schoolId }.toHashSet()
            val remainingAssignments = assignments.filter { it.schoolId !in alreadyPersistedSchoolIds }
            val persistedAssignments = existingAssignments.toMutableList()
            val chunks = remainingAssignments.chunked(ZONE_ASSIGNMENT_CHUNK_SIZE)

            chunks.forEachIndexed { chunkIndex, chunk ->
                try {
                    gateway.runTransaction { tx ->
                        for (asg in chunk) {
                            val adminId = asg.administrationId!!
                            val supId = asg.supervisorId!!
                            currentStep.set(OperationType.CREATE to "${PlanFirestoreSupport.COLLECTION_PLAN_ASSIGNMENTS}/${asg.assignmentId}")
                            tx.setPlanAssignment(asg.assignmentId, PlanFirestoreSupport.buildPlanAssignmentCreatePayload(asg))
                            val planSchoolLockId = PlanFirestoreSupport.getPlanSchoolLockId(plan.planId, asg.schoolId)
                            tx.setPlanSchoolLock(
                                planSchoolLockId,
                                PlanFirestoreSupport.buildPlanSchoolLockClaimPayload(
                                    lockId = planSchoolLockId,
                                    assignmentId = asg.assignmentId,
                                    planId = plan.planId,
                                    administrationId = adminId,
                                    supervisorId = supId,
                                    schoolId = asg.schoolId
                                )
                            )
                            if (asg.status != PlanAssignmentStatus.EXEMPTED) {
                                val dayLockId = PlanFirestoreSupport.getAssignmentLockId(adminId, supId, asg.schoolId, asg.targetDate)
                                tx.setAssignmentLock(
                                    dayLockId,
                                    PlanFirestoreSupport.buildAssignmentLockClaimPayload(
                                        lockId = dayLockId,
                                        assignmentId = asg.assignmentId,
                                        administrationId = adminId,
                                        supervisorId = supId,
                                        schoolId = asg.schoolId,
                                        targetDateMillis = asg.targetDate
                                    )
                                )
                            }
                        }
                    }
                    persistedAssignments.addAll(chunk.map { it.copy(version = 1) })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val (failedOp, failedPath) = currentStep.get()
                    handleFirestoreError(e, failedOp, failedPath)
                    val sanitized = PlanFirestoreSupport.mapSanitizedException(e, "تكليفات الخطة الشهرية")
                    throw PartialZonePlanCreationException(
                        planId = plan.planId,
                        committedCount = persistedAssignments.size,
                        totalCount = assignments.size,
                        failedChunkIndex = chunkIndex,
                        message = "تم حفظ مسودة الخطة '${plan.planId}' مع (${persistedAssignments.size}/${assignments.size}) معهدًا فقط، ولم تُرسل للاعتماد. يمكنك إعادة المحاولة لاستكمال الباقي دون تكرار. السبب: ${sanitized.message}",
                        cause = sanitized
                    )
                }
            }

            // Step 3: Finalize DRAFT -> PENDING_APPROVAL ONLY after every intended assignment succeeded
            // Exact rules doc access-call budget: users/{empId} (1) + monthly_plans/{planId} (1) = 2 <= 20
            val finalPlan = if (requestedTargetStatus == MonthlyPlanStatus.PENDING_APPROVAL) {
                val submitHistoryId = PlanFirestoreSupport.generateHistoryId()
                val baseDraft = existingOwnPlan ?: draftPlan
                val toSubmit = baseDraft.copy(
                    status = MonthlyPlanStatus.PENDING_APPROVAL,
                    version = baseDraft.version + 1
                )
                try {
                    gateway.runTransaction { tx ->
                        currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}")
                        val currentRaw = tx.getMonthlyPlan(plan.planId)
                            ?: throw PlanRemoteConflictException("الخطة الشهرية '${plan.planId}' غير موجودة لإتمام الإرسال.")
                        val currentPlan = PlanFirestoreSupport.mapDocumentToMonthlyPlan(currentRaw)
                            ?: throw PlanRemoteValidationException(
                                message = "بيانات الخطة الشهرية الحالية غير مكتملة.",
                                validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                            )
                        if (currentPlan.status == MonthlyPlanStatus.PENDING_APPROVAL) {
                            return@runTransaction currentPlan
                        }
                        if (currentPlan.status != MonthlyPlanStatus.DRAFT) {
                            throw PlanRemoteConflictException(
                                "لا يمكن إرسال الخطة '${plan.planId}' لأنها في حالة (${currentPlan.status})."
                            )
                        }
                        val nextVersion = currentPlan.version + 1
                        val updatePayload = PlanFirestoreSupport.buildMonthlyPlanUpdatePayload(
                            plan = currentPlan.copy(status = MonthlyPlanStatus.PENDING_APPROVAL),
                            nextVersion = nextVersion,
                            existingHasAdminNotes = currentRaw.hasAdminNotesField
                        )
                        val submitHistoryPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                            historyId = submitHistoryId,
                            planId = plan.planId,
                            administrationId = plan.administrationId,
                            action = "PLAN_SUBMITTED",
                            performedBy = caller.employeeId,
                            details = "إرسال الخطة الشهرية للاعتماد بعد اكتمال (${assignments.size}) معهدًا"
                        )
                        currentStep.set(OperationType.UPDATE to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}")
                        tx.updateMonthlyPlan(plan.planId, updatePayload)
                        tx.setPlanHistory(submitHistoryId, submitHistoryPayload)
                        currentPlan.copy(status = MonthlyPlanStatus.PENDING_APPROVAL, version = nextVersion)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val (failedOp, failedPath) = currentStep.get()
                    handleFirestoreError(e, failedOp, failedPath)
                    val sanitized = PlanFirestoreSupport.mapSanitizedException(e, "إرسال الخطة الشهرية")
                    throw PartialZonePlanCreationException(
                        planId = plan.planId,
                        committedCount = persistedAssignments.size,
                        totalCount = assignments.size,
                        failedChunkIndex = chunks.size,
                        message = "تم حفظ جميع المعاهد (${persistedAssignments.size}/${assignments.size}) في مسودة الخطة '${plan.planId}' لكن تعذر تحويل حالتها إلى قيد الاعتماد. أعد المحاولة لإتمام الإرسال فقط. السبب: ${sanitized.message}",
                        cause = sanitized
                    )
                } ?: toSubmit
            } else {
                existingOwnPlan ?: draftPlan
            }

            Result.success(finalPlan to persistedAssignments)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val (failedOperation, failedPath) = currentStep.get()
            handleFirestoreError(e, failedOperation, failedPath)
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }

    companion object {
        const val MAX_ATOMIC_ZONE_ASSIGNMENTS = 100
        /**
         * Max assignments created per Firestore transaction so that total unique rule lookups
         * remain strictly within Firestore's 20-call batch/transaction limit:
         * 1 (users/{empId}) + 1 (monthly_plans/{planId}) + up to 3 (administrations) +
         * 3 (schools) + 3 (plan_assignments) + 3 (plan_school_locks) + 3 (plan_assignment_locks) = 17 <= 20.
         */
        const val ZONE_ASSIGNMENT_CHUNK_SIZE = 3
    }

    suspend fun updateMonthlyPlan(
        plan: MonthlyPlan,
        expectedVersion: Int,
        details: String = "تحديث الخطة الشهرية",
        historyId: String? = null
    ): Result<MonthlyPlan> {
        var verifiedCaller: User? = null
        var transactionStarted = false
        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            verifiedCaller = caller
            if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                if (plan.administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID ||
                    plan.supervisorId != caller.employeeId
                ) {
                    throw PlanRemotePermissionException(
                        "الموجه العام يمكنه فقط تعديل خطته الشهرية التابعة لمنطقة المنيا الأزهرية."
                    )
                }
            } else {
                PlanFirestoreSupport.requireWriteAuthority(caller, plan.administrationId)
            }

            if (expectedVersion < 1) {
                throw PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            }

            val baseValidation = PlanValidator.validatePlanForUpdate(plan)
            if (baseValidation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(baseValidation.message, baseValidation.errors)
            }

            val effectiveHistoryId = (historyId?.trim()?.takeIf { it.isNotEmpty() })
                ?: PlanFirestoreSupport.generateHistoryId()

            val newPlanLockId = PlanFirestoreSupport.getMonthlyPlanLockId(plan.administrationId, plan.supervisorId, plan.year, plan.month)
            val newPlanLockPayload = PlanFirestoreSupport.buildMonthlyPlanLockClaimPayload(newPlanLockId, plan)

            val isGeneralSupervisor = caller.role == UserRole.GENERAL_SUPERVISOR
            val preflightOldPlanLockId: String?
            val preflightOldPlanLock: RawMonthlyPlanLockDocument?
            if (isGeneralSupervisor) {
                val preflightExistingRaw = gateway.listMonthlyPlanDocuments(
                    administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
                    supervisorId = caller.employeeId
                ).firstOrNull { it.planId == plan.planId }
                    ?: throw PlanRemoteConflictException("الخطة الشهرية المطلوب تحديثها غير موجودة على الخادم.")
                val preflightExisting = PlanFirestoreSupport.mapDocumentToMonthlyPlan(preflightExistingRaw)
                    ?: throw PlanRemoteValidationException(
                        message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )
                if (preflightExisting.administrationId != plan.administrationId) {
                    throw PlanRemotePermissionException("لا يمكن نقل الخطة الشهرية إلى إدارة تعليمية أخرى.")
                }
                val calcOldPlanLockId = PlanFirestoreSupport.getMonthlyPlanLockId(
                    preflightExisting.administrationId,
                    preflightExisting.supervisorId,
                    preflightExisting.year,
                    preflightExisting.month
                )
                val needOldLockPreflight = calcOldPlanLockId != newPlanLockId || plan.status == MonthlyPlanStatus.CANCELLED
                preflightOldPlanLockId = calcOldPlanLockId
                preflightOldPlanLock = if (needOldLockPreflight) {
                    gateway.findMonthlyPlanLockForOwner(
                        lockId = calcOldPlanLockId,
                        administrationId = preflightExisting.administrationId,
                        supervisorId = preflightExisting.supervisorId
                    )
                } else {
                    null
                }
            } else {
                preflightOldPlanLockId = null
                preflightOldPlanLock = null
            }

            transactionStarted = true
            val updatedPlan = gateway.runTransaction { tx ->
                val existingRaw = tx.getMonthlyPlan(plan.planId)
                    ?: throw PlanRemoteConflictException("الخطة الشهرية المطلوب تحديثها غير موجودة على الخادم.")
                val existing = PlanFirestoreSupport.mapDocumentToMonthlyPlan(existingRaw)
                    ?: throw PlanRemoteValidationException(
                        message = "بيانات الخطة الحالية على الخادم غير مكتملة.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )

                if (existing.administrationId != plan.administrationId) {
                    throw PlanRemotePermissionException("لا يمكن نقل الخطة الشهرية إلى إدارة تعليمية أخرى.")
                }
                if (existing.createdBy != plan.createdBy) {
                    throw PlanRemoteValidationException(
                        message = "لا يمكن تعديل منشئ الخطة (createdBy).",
                        validationErrors = listOf(PlanValidationError.INVALID_CREATED_BY)
                    )
                }
                if (existing.version != expectedVersion) {
                    throw PlanRemoteConflictException(
                        "تم تعديل الخطة من جلسة أخرى؛ الإصدار الحالي (${existing.version}) لا يطابق المتوقع ($expectedVersion)."
                    )
                }

                val transitionValidation = if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                    PlanValidator.validateZoneSelfPlanForUpdate(plan, existing, caller)
                } else {
                    PlanValidator.validatePlanForUpdate(plan, currentServerStatus = existing.status)
                }
                if (transitionValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(transitionValidation.message, transitionValidation.errors)
                }

                val skipEmptyReads = isGeneralSupervisor
                if (!skipEmptyReads && tx.getPlanHistory(effectiveHistoryId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                }

                val oldPlanLockId = PlanFirestoreSupport.getMonthlyPlanLockId(
                    existing.administrationId,
                    existing.supervisorId,
                    existing.year,
                    existing.month
                )
                if (isGeneralSupervisor && oldPlanLockId != preflightOldPlanLockId) {
                    throw PlanRemoteConflictException(
                        "تغيرت بيانات الخطة أو قفلها أثناء المعالجة؛ يرجى إعادة المحاولة."
                    )
                }
                val existingOldLock = if (isGeneralSupervisor) {
                    preflightOldPlanLock
                } else {
                    tx.getMonthlyPlanLock(oldPlanLockId)
                }

                if (!skipEmptyReads && plan.status != MonthlyPlanStatus.CANCELLED) {
                    val existingNewLock = if (newPlanLockId == oldPlanLockId) {
                        existingOldLock
                    } else {
                        tx.getMonthlyPlanLock(newPlanLockId)
                    }
                    if (existingNewLock != null &&
                        existingNewLock.active != false &&
                        !existingNewLock.planId.isNullOrBlank() &&
                        existingNewLock.planId != plan.planId
                    ) {
                        val conflictingPlan = tx.getMonthlyPlan(existingNewLock.planId)
                            ?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
                        val isConflictingActive = conflictingPlan != null &&
                            conflictingPlan.administrationId == plan.administrationId &&
                            conflictingPlan.supervisorId == plan.supervisorId &&
                            conflictingPlan.year == plan.year &&
                            conflictingPlan.month == plan.month &&
                            conflictingPlan.status != MonthlyPlanStatus.CANCELLED
                        if (isConflictingActive) {
                            throw PlanRemoteConflictException(
                                "توجد خطة شهرية قائمة بالفعل لهذا الموجه في الشهر والسنة المحددين."
                            )
                        }
                    }
                }

                PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, existing.administrationId)
                PlanFirestoreSupport.validateSupervisorInTransaction(tx, plan.supervisorId, existing.administrationId)

                val action = if (existing.status != plan.status) "PLAN_STATUS_CHANGED" else "PLAN_UPDATED"
                val historyRecord = PlanHistory(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = action,
                    performedBy = caller.employeeId,
                    details = details,
                    createdAt = plan.updatedAt ?: 1L
                )
                val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
                if (historyValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
                }

                val nextVersion = existing.version + 1
                val updatePayload = PlanFirestoreSupport.buildMonthlyPlanUpdatePayload(
                    plan = plan,
                    nextVersion = nextVersion,
                    existingHasAdminNotes = existingRaw.hasAdminNotesField
                )
                val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = action,
                    performedBy = caller.employeeId,
                    details = details
                )

                tx.updateMonthlyPlan(existing.planId, updatePayload)

                val shouldReleaseOldLock = existingOldLock != null &&
                    existingOldLock.active != false &&
                    existingOldLock.planId == existing.planId &&
                    (oldPlanLockId != newPlanLockId || plan.status == MonthlyPlanStatus.CANCELLED)
                if (shouldReleaseOldLock) {
                    tx.setMonthlyPlanLock(
                        oldPlanLockId,
                        PlanFirestoreSupport.buildMonthlyPlanLockReleasePayload(oldPlanLockId, existingOldLock!!)
                    )
                }

                if (plan.status != MonthlyPlanStatus.CANCELLED) {
                    tx.setMonthlyPlanLock(newPlanLockId, newPlanLockPayload)
                }
                tx.setPlanHistory(effectiveHistoryId, historyPayload)

                plan.copy(
                    version = nextVersion,
                    createdBy = existing.createdBy,
                    createdAt = existing.createdAt
                )
            }

            val committed = try {
                gateway.getMonthlyPlanDocument(plan.planId)
                    ?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            Result.success(committed ?: updatedPlan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${plan.planId}")
            val caller = verifiedCaller
            if (transactionStarted && caller != null && PlanFirestoreSupport.isPermissionDeniedFirestoreException(e)) {
                val conflictEx = recheckMonthlyPlanVersionConflict(caller, plan.planId, expectedVersion, e)
                if (conflictEx != null) {
                    return Result.failure(conflictEx)
                }
            }
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }

    private suspend fun recheckMonthlyPlanVersionConflict(
        caller: User,
        planId: String,
        expectedVersion: Int,
        originalError: Throwable
    ): PlanRemoteConflictException? {
        if (caller.role !in setOf(UserRole.GENERAL_ADMIN, UserRole.ADMINISTRATION_MANAGER, UserRole.GENERAL_SUPERVISOR)) {
            return null
        }
        val raw = try {
            if (caller.role == UserRole.GENERAL_SUPERVISOR) {
                gateway.listMonthlyPlanDocuments(
                    administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
                    supervisorId = caller.employeeId
                ).firstOrNull { it.planId == planId }
            } else {
                gateway.getMonthlyPlanDocument(planId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val serverPlan = raw?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan) ?: return null
        val scopeMatches = when (caller.role) {
            UserRole.GENERAL_ADMIN -> true
            UserRole.ADMINISTRATION_MANAGER -> serverPlan.administrationId == caller.administrationId
            UserRole.GENERAL_SUPERVISOR -> serverPlan.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID &&
                serverPlan.supervisorId == caller.employeeId
            UserRole.SUPERVISOR -> false
        }
        return if (scopeMatches && serverPlan.version != expectedVersion) {
            PlanRemoteConflictException(
                "تم تعديل الخطة الشهرية من جلسة أخرى؛ الإصدار الحالي (${serverPlan.version}) لا يطابق المتوقع ($expectedVersion).",
                originalError
            )
        } else {
            null
        }
    }

    suspend fun changeMonthlyPlanStatus(
        planId: String,
        expectedAdministrationId: String,
        targetStatus: String,
        expectedVersion: Int,
        adminNotes: String? = null,
        details: String = "تغيير حالة الخطة الشهرية إلى $targetStatus",
        historyId: String? = null,
        adminNotesUpdate: AdminNotesUpdate = AdminNotesUpdate.Unchanged
    ): Result<MonthlyPlan> {
        val currentStep = AtomicReference(
            OperationType.GET to PlanFirestoreSupport.COLLECTION_USERS
        )
        return try {
            currentStep.set(OperationType.GET to PlanFirestoreSupport.COLLECTION_USERS)
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            val targetPlanPath = if (planId.isNotBlank()) {
                "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/$planId"
            } else {
                PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS
            }
            currentStep.set(OperationType.UPDATE to targetPlanPath)
            PlanFirestoreSupport.requireWriteAuthority(caller, expectedAdministrationId)

            if (!PlanValidator.isValidId(planId)) {
                throw PlanRemoteValidationException(
                    message = "معرّف الخطة الشهرية غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                )
            }
            if (expectedVersion < 1) {
                throw PlanRemoteValidationException(
                    message = "الإصدار المتوقع غير صالح.",
                    validationErrors = listOf(PlanValidationError.INVALID_VERSION)
                )
            }
            if ((adminNotesUpdate is AdminNotesUpdate.Set && adminNotesUpdate.notes.trim().length > 500) ||
                (adminNotes != null && adminNotes.trim().length > 500)
            ) {
                throw PlanRemoteValidationException(
                    message = "ملاحظات الإدارة يجب ألا تتجاوز 500 حرف.",
                    validationErrors = listOf(PlanValidationError.INVALID_ADMIN_NOTES)
                )
            }

            val requestedHistoryId = historyId?.trim()?.takeIf { it.isNotEmpty() }
            val hasExplicitHistoryId = requestedHistoryId != null
            val effectiveHistoryId = requestedHistoryId ?: PlanFirestoreSupport.generateHistoryId()

            val updatedPlan = gateway.runTransaction { tx ->
                currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/$planId")
                val existingRaw = tx.getMonthlyPlan(planId)
                    ?: throw PlanRemoteConflictException("الخطة الشهرية غير موجودة على الخادم.")
                val existing = PlanFirestoreSupport.validateAndMapMonthlyPlan(existingRaw).getOrThrow()

                if (existing.administrationId != expectedAdministrationId) {
                    throw PlanRemotePermissionException("لا يمكن تغيير حالة خطة تتبع إدارة أخرى.")
                }
                if (existing.version != expectedVersion) {
                    throw PlanRemoteConflictException(
                        "تعذر تغيير الحالة لوجود إصدار أحدث على الخادم (${existing.version} مقابل $expectedVersion)."
                    )
                }

                val resolvedNotes = PlanFirestoreSupport.resolveAdminNotesUpdate(
                    existingNotes = existing.adminNotes,
                    adminNotes = adminNotes,
                    adminNotesUpdate = adminNotesUpdate
                )
                val candidate = existing.copy(
                    status = targetStatus,
                    adminNotes = resolvedNotes
                )
                val transitionValidation = PlanValidator.validatePlanForUpdate(
                    plan = candidate,
                    currentServerStatus = existing.status
                )
                if (transitionValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(transitionValidation.message, transitionValidation.errors)
                }

                if (hasExplicitHistoryId) {
                    currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_PLAN_HISTORY}/$effectiveHistoryId")
                    if (tx.getPlanHistory(effectiveHistoryId) != null) {
                        throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                    }
                }

                val currentLockId = PlanFirestoreSupport.getMonthlyPlanLockId(
                    existing.administrationId,
                    existing.supervisorId,
                    existing.year,
                    existing.month
                )
                val existingLock = if (targetStatus == MonthlyPlanStatus.CANCELLED) {
                    currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLAN_LOCKS}/$currentLockId")
                    tx.getMonthlyPlanLock(currentLockId)
                } else {
                    null
                }

                currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_ADMINISTRATIONS}/${existing.administrationId}")
                PlanFirestoreSupport.validateActiveAdministrationInTransaction(tx, existing.administrationId)
                currentStep.set(OperationType.GET to "${PlanFirestoreSupport.COLLECTION_USERS}/${existing.supervisorId}")
                PlanFirestoreSupport.validateSupervisorInTransaction(tx, existing.supervisorId, existing.administrationId)

                val historyRecord = PlanHistory(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = "PLAN_STATUS_CHANGED",
                    performedBy = caller.employeeId,
                    details = details,
                    createdAt = existing.updatedAt ?: 1L
                )
                val historyValidation = PlanValidator.validatePlanHistoryForCreation(historyRecord, caller.employeeId)
                if (historyValidation is PlanValidationResult.Invalid) {
                    throw PlanRemoteValidationException(historyValidation.message, historyValidation.errors)
                }

                val nextVersion = existing.version + 1
                val updatePayload = PlanFirestoreSupport.buildMonthlyPlanStatusUpdatePayload(
                    targetStatus = targetStatus,
                    nextVersion = nextVersion,
                    resolvedNotes = resolvedNotes,
                    adminNotesUpdate = adminNotesUpdate,
                    existingHasAdminNotes = existingRaw.hasAdminNotesField
                )
                val historyPayload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                    historyId = effectiveHistoryId,
                    planId = existing.planId,
                    administrationId = existing.administrationId,
                    action = "PLAN_STATUS_CHANGED",
                    performedBy = caller.employeeId,
                    details = details
                )

                currentStep.set(OperationType.UPDATE to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLANS}/${existing.planId}")
                tx.updateMonthlyPlan(existing.planId, updatePayload)
                if (targetStatus == MonthlyPlanStatus.CANCELLED &&
                    existingLock != null &&
                    existingLock.active != false &&
                    existingLock.planId == existing.planId
                ) {
                    currentStep.set(OperationType.UPDATE to "${PlanFirestoreSupport.COLLECTION_MONTHLY_PLAN_LOCKS}/$currentLockId")
                    tx.setMonthlyPlanLock(
                        currentLockId,
                        PlanFirestoreSupport.buildMonthlyPlanLockReleasePayload(currentLockId, existingLock)
                    )
                }
                currentStep.set(OperationType.CREATE to "${PlanFirestoreSupport.COLLECTION_PLAN_HISTORY}/$effectiveHistoryId")
                tx.setPlanHistory(effectiveHistoryId, historyPayload)
                candidate.copy(version = nextVersion)
            }

            val committed = try {
                gateway.getMonthlyPlanDocument(planId)
                    ?.let(PlanFirestoreSupport::mapDocumentToMonthlyPlan)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            Result.success(committed ?: updatedPlan)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val (failedOperation, failedPath) = currentStep.get()
            handleFirestoreError(e, failedOperation, failedPath)
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
        }
    }
}
