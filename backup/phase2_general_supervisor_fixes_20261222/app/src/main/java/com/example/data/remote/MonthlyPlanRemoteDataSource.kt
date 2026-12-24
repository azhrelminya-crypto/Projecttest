package com.example.data.remote

import com.example.domain.model.AdminNotesUpdate
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanHistory
import com.example.domain.model.UserRole
import com.example.domain.model.isAnySupervisor
import com.example.domain.repository.AuthSessionProvider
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

    suspend fun updateMonthlyPlan(
        plan: MonthlyPlan,
        expectedVersion: Int,
        details: String = "تحديث الخطة الشهرية",
        historyId: String? = null
    ): Result<MonthlyPlan> {
        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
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

                if (tx.getPlanHistory(effectiveHistoryId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '$effectiveHistoryId' موجود مسبقًا.")
                }

                val oldPlanLockId = PlanFirestoreSupport.getMonthlyPlanLockId(
                    existing.administrationId,
                    existing.supervisorId,
                    existing.year,
                    existing.month
                )
                val existingOldLock = tx.getMonthlyPlanLock(oldPlanLockId)

                if (plan.status != MonthlyPlanStatus.CANCELLED) {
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
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "الخطة الشهرية"))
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
