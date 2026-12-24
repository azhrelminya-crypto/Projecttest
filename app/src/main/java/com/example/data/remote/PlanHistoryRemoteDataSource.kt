package com.example.data.remote

import com.example.domain.model.PlanHistory
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.security.PlanValidationError
import com.example.security.PlanValidationResult
import com.example.security.PlanValidator
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CancellationException

class PlanHistoryRemoteDataSource internal constructor(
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

    suspend fun fetchPlanHistory(
        planIdFilter: String? = null,
        administrationIdFilter: String? = null
    ): Result<List<PlanHistory>> {
        val cleanPlanId = planIdFilter?.trim()?.takeIf { it.isNotEmpty() }
        val cleanAdminId = administrationIdFilter?.trim()?.takeIf { it.isNotEmpty() && it != "ALL" }

        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            val queryAdminId = when (caller.role) {
                UserRole.GENERAL_ADMIN -> cleanAdminId
                UserRole.ADMINISTRATION_MANAGER -> {
                    if (cleanAdminId != null && cleanAdminId != caller.administrationId) {
                        throw PlanRemotePermissionException(
                            "مدير الإدارة لا يملك صلاحية قراءة سجل تغييرات إدارة أخرى."
                        )
                    }
                    caller.administrationId
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> {
                    // مطابق لقواعد firestore.rules (/plan_history): المسموح فقط isAdminOrManagerOf(...)
                    throw PlanRemotePermissionException(
                        "الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية."
                    )
                }
            }

            val rawDocs = gateway.listPlanHistoryDocuments(
                planId = cleanPlanId,
                administrationId = queryAdminId
            )
            val mapped = rawDocs.mapNotNull(PlanFirestoreSupport::mapDocumentToPlanHistory)
            val scoped = PlanFirestoreSupport.enforcePlanHistoryScope(mapped, caller)
                .sortedWith(compareByDescending<PlanHistory> { it.createdAt }.thenByDescending { it.historyId })
            Result.success(scoped)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, PlanFirestoreSupport.COLLECTION_PLAN_HISTORY)
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "سجل تغييرات الخطط"))
        }
    }

    suspend fun recordPlanHistory(history: PlanHistory): Result<PlanHistory> {
        return try {
            val caller = PlanFirestoreSupport.verifyCallerFromServer(authSessionProvider, gateway)
            PlanFirestoreSupport.requireWriteAuthority(caller, history.administrationId)

            val validation = PlanValidator.validatePlanHistoryForCreation(history, caller.employeeId)
            if (validation is PlanValidationResult.Invalid) {
                throw PlanRemoteValidationException(validation.message, validation.errors)
            }

            val payload = PlanFirestoreSupport.buildPlanHistoryCreatePayload(
                historyId = history.historyId,
                planId = history.planId,
                administrationId = history.administrationId,
                action = history.action,
                performedBy = caller.employeeId,
                details = history.details
            )

            gateway.runTransaction { tx ->
                if (tx.getPlanHistory(history.historyId) != null) {
                    throw PlanRemoteConflictException("سجل التغييرات بالمعرّف '${history.historyId}' موجود مسبقًا.")
                }
                val rawPlan = tx.getMonthlyPlan(history.planId)
                    ?: throw PlanRemoteValidationException(
                        message = "الخطة الشهرية المرتبطة بسجل التغييرات غير موجودة على الخادم.",
                        validationErrors = listOf(PlanValidationError.INVALID_PLAN_ID)
                    )
                val plan = PlanFirestoreSupport.mapDocumentToMonthlyPlan(rawPlan)
                    ?: throw PlanRemoteValidationException(
                        message = "بيانات الخطة المرتبطة غير مكتملة.",
                        validationErrors = listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD)
                    )
                if (plan.administrationId != history.administrationId) {
                    throw PlanRemoteValidationException(
                        message = "إدارة سجل التغييرات لا تطابق إدارة الخطة الشهرية.",
                        validationErrors = listOf(PlanValidationError.INVALID_ADMINISTRATION_ID)
                    )
                }

                tx.setPlanHistory(history.historyId, payload)
            }

            Result.success(history.copy(performedBy = caller.employeeId, action = history.action.trim()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, "${PlanFirestoreSupport.COLLECTION_PLAN_HISTORY}/${history.historyId}")
            Result.failure(PlanFirestoreSupport.mapSanitizedException(e, "سجل تغييرات الخطط"))
        }
    }
}
