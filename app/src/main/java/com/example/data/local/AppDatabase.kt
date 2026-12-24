package com.example.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

internal data class PlanOwnerIds(
    val administrationId: String,
    val supervisorId: String
)

@Dao
internal interface UserDao {
    @Query("SELECT * FROM users WHERE employeeId = :employeeId")
    suspend fun getUser(employeeId: String): UserEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUser(user: UserEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertUsers(users: List<UserEntity>)

    @Query("UPDATE users SET isActive = :isActive, isApproved = :isApproved WHERE employeeId = :employeeId")
    suspend fun updateVerificationFlags(employeeId: String, isActive: Boolean, isApproved: Boolean)

    @Query("SELECT * FROM users")
    fun getAllUsers(): Flow<List<UserEntity>>

    @Query("SELECT * FROM users WHERE administrationId = :administrationId")
    fun getUsersByAdministration(administrationId: String): Flow<List<UserEntity>>

    @Query("DELETE FROM users")
    suspend fun deleteAllUsers()

    @Query("DELETE FROM users WHERE role = 'SUPERVISOR' AND administrationId = :administrationId")
    suspend fun deleteSupervisorsByAdministration(administrationId: String)

    @Transaction
    suspend fun replaceAllUsers(users: List<UserEntity>) {
        deleteAllUsers()
        if (users.isNotEmpty()) {
            insertUsers(users)
        }
    }

    @Transaction
    suspend fun replaceSupervisorsForAdministration(administrationId: String, supervisors: List<UserEntity>) {
        deleteSupervisorsByAdministration(administrationId)
        if (supervisors.isNotEmpty()) {
            insertUsers(supervisors)
        }
    }
}

internal sealed interface LocalVisitAtomicSaveResult {
    data object Saved : LocalVisitAtomicSaveResult
    data class DuplicateVisitId(val existing: VisitEntity) : LocalVisitAtomicSaveResult
    data class AssignmentClosedOrExempted(val status: String) : LocalVisitAtomicSaveResult
    data class AssignmentAlreadyApproved(val approval: VisitApprovalEntity) : LocalVisitAtomicSaveResult
    data class ActiveVisitConflict(val existingVisit: VisitEntity) : LocalVisitAtomicSaveResult
}

@Dao
internal interface SupervisionDao {
    @Query("SELECT * FROM visits ORDER BY visitDate DESC")
    fun getAllVisits(): Flow<List<VisitEntity>>

    @Query("SELECT * FROM visits WHERE visitId = :visitId LIMIT 1")
    suspend fun getVisitById(visitId: String): VisitEntity?

    @Query("SELECT * FROM visit_approvals ORDER BY createdAt DESC, visitId ASC")
    fun getAllVisitApprovals(): Flow<List<VisitApprovalEntity>>

    @Query("SELECT * FROM visit_approvals WHERE visitId = :visitId LIMIT 1")
    suspend fun getVisitApprovalByVisitId(visitId: String): VisitApprovalEntity?

    @Query(
        """
        SELECT * FROM visit_approvals
        WHERE assignmentId = :assignmentId
          AND decision = 'APPROVED'
          AND approvedByRole IN ('GENERAL_ADMIN', 'ADMINISTRATION_MANAGER')
          AND TRIM(approvedBy) != ''
          AND TRIM(approvedByUid) != ''
        ORDER BY createdAt DESC
        LIMIT 1
        """
    )
    suspend fun getApprovedApprovalForAssignment(assignmentId: String): VisitApprovalEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVisitApprovals(approvals: List<VisitApprovalEntity>)

    @Query("SELECT status FROM plan_assignments WHERE assignmentId = :assignmentId LIMIT 1")
    suspend fun getAssignmentStatusById(assignmentId: String): String?

    @Query(
        """
        SELECT * FROM visits
        WHERE assignmentId = :assignmentId
          AND NOT EXISTS (
            SELECT 1 FROM visit_approvals va
            WHERE va.visitId = visits.visitId
              AND va.assignmentId = :assignmentId
              AND va.decision = 'REJECTED'
              AND va.approvedByRole IN ('GENERAL_ADMIN', 'ADMINISTRATION_MANAGER')
              AND TRIM(va.approvedBy) != ''
              AND TRIM(va.approvedByUid) != ''
          )
          AND (
            syncStatus != 'DUPLICATE_CONFLICT'
            OR NOT EXISTS (
              SELECT 1 FROM visits other
              WHERE other.assignmentId = :assignmentId
                AND other.visitId != visits.visitId
                AND other.syncStatus = 'SYNCED'
            )
          )
        ORDER BY createdAt DESC, visitDate DESC
        LIMIT 1
        """
    )
    suspend fun getActiveVisitForAssignment(assignmentId: String): VisitEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVisit(visit: VisitEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertVisitIgnore(visit: VisitEntity): Long

    @Transaction
    suspend fun saveVisitAtomicallyIfEligible(entity: VisitEntity): LocalVisitAtomicSaveResult {
        val existingById = getVisitById(entity.visitId)
        if (existingById != null) {
            return LocalVisitAtomicSaveResult.DuplicateVisitId(existingById)
        }
        val assignmentId = entity.assignmentId
        if (!assignmentId.isNullOrBlank()) {
            val approvedApproval = getApprovedApprovalForAssignment(assignmentId)
            if (approvedApproval != null) {
                return LocalVisitAtomicSaveResult.AssignmentAlreadyApproved(approvedApproval)
            }
            val currentAssignmentStatus = getAssignmentStatusById(assignmentId)
            if (currentAssignmentStatus == "COMPLETED" || currentAssignmentStatus == "EXEMPTED") {
                return LocalVisitAtomicSaveResult.AssignmentClosedOrExempted(currentAssignmentStatus)
            }
            val activeVisit = getActiveVisitForAssignment(assignmentId)
            if (activeVisit != null) {
                return LocalVisitAtomicSaveResult.ActiveVisitConflict(activeVisit)
            }
        }
        insertVisit(entity)
        return LocalVisitAtomicSaveResult.Saved
    }

    @Query("SELECT * FROM visits WHERE syncStatus IN ('PENDING', 'FAILED') ORDER BY createdAt ASC, visitDate ASC")
    suspend fun getPendingVisitsForSync(): List<VisitEntity>

    @Query("SELECT COUNT(*) FROM visits WHERE syncStatus IN ('PENDING', 'FAILED')")
    fun observePendingVisitsCount(): Flow<Int>

    @Query("UPDATE visits SET syncStatus = :syncStatus WHERE visitId = :visitId")
    suspend fun updateVisitSyncStatus(visitId: String, syncStatus: String)

    @Transaction
    suspend fun mergeRemoteVisits(remoteVisits: List<VisitEntity>) {
        // Conflict-safe merge: never delete or overwrite existing local visits (especially PENDING/FAILED/LOCAL_ONLY)
        // and never mutate immutable fields or original createdAt.
        for (remote in remoteVisits) {
            if (getVisitById(remote.visitId) == null) {
                insertVisitIgnore(remote)
            }
        }
    }

    @Transaction
    suspend fun mergeRemoteVisitsAndApprovals(
        remoteVisits: List<VisitEntity>,
        remoteApprovals: List<VisitApprovalEntity>
    ) {
        mergeRemoteVisits(remoteVisits)
        if (remoteApprovals.isNotEmpty()) {
            upsertVisitApprovals(remoteApprovals)
        }
    }

    @Query("SELECT * FROM administrations")
    fun getAdministrations(): Flow<List<AdministrationEntity>>

    @Query("SELECT * FROM administrations WHERE administrationId = :administrationId LIMIT 1")
    suspend fun getAdministrationById(administrationId: String): AdministrationEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAdministration(admin: AdministrationEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAdministrations(admins: List<AdministrationEntity>)

    @Query("DELETE FROM administrations")
    suspend fun deleteAllAdministrations()

    @Transaction
    suspend fun replaceAllAdministrations(admins: List<AdministrationEntity>) {
        deleteAllAdministrations()
        if (admins.isNotEmpty()) {
            insertAdministrations(admins)
        }
    }

    @Query("SELECT * FROM schools WHERE administrationId = :administrationId")
    fun getSchools(administrationId: String): Flow<List<SchoolEntity>>

    @Query("SELECT * FROM schools")
    fun getAllSchools(): Flow<List<SchoolEntity>>

    @Query("SELECT * FROM schools WHERE schoolId = :schoolId LIMIT 1")
    suspend fun getSchoolById(schoolId: String): SchoolEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSchool(school: SchoolEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSchools(schools: List<SchoolEntity>)

    @Query("DELETE FROM schools")
    suspend fun deleteAllSchools()

    @Query("DELETE FROM schools WHERE administrationId = :administrationId")
    suspend fun deleteSchoolsByAdministration(administrationId: String)

    @Transaction
    suspend fun replaceAllSchools(schools: List<SchoolEntity>) {
        deleteAllSchools()
        if (schools.isNotEmpty()) {
            insertSchools(schools)
        }
    }

    @Transaction
    suspend fun replaceSchoolsForAdministration(administrationId: String, schools: List<SchoolEntity>) {
        deleteSchoolsByAdministration(administrationId)
        if (schools.isNotEmpty()) {
            insertSchools(schools)
        }
    }

    @Query("SELECT * FROM monthly_plans WHERE administrationId = :administrationId")
    fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlanEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMonthlyPlan(plan: MonthlyPlanEntity)

    @Query("SELECT * FROM sync_queue")
    suspend fun getSyncQueue(): List<SyncQueueEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertSyncQueue(item: SyncQueueEntity)

    @Query("DELETE FROM sync_queue WHERE queueId = :queueId")
    suspend fun deleteSyncQueueItem(queueId: String)
}

@Dao
internal interface MonthlyPlanDao {
    @Query("SELECT * FROM monthly_plans ORDER BY year DESC, month DESC, planId ASC")
    fun getAllMonthlyPlans(): Flow<List<MonthlyPlanEntity>>

    @Query("SELECT * FROM monthly_plans WHERE administrationId = :administrationId ORDER BY year DESC, month DESC, planId ASC")
    fun getMonthlyPlansByAdministration(administrationId: String): Flow<List<MonthlyPlanEntity>>

    @Query("SELECT * FROM monthly_plans WHERE administrationId = :administrationId AND supervisorId = :supervisorId ORDER BY year DESC, month DESC, planId ASC")
    fun getMonthlyPlansBySupervisor(administrationId: String, supervisorId: String): Flow<List<MonthlyPlanEntity>>

    @Query("SELECT * FROM monthly_plans WHERE planId = :planId LIMIT 1")
    fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlanEntity?>

    @Query("SELECT * FROM monthly_plans WHERE planId = :planId LIMIT 1")
    suspend fun getMonthlyPlanById(planId: String): MonthlyPlanEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMonthlyPlan(plan: MonthlyPlanEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMonthlyPlans(plans: List<MonthlyPlanEntity>)

    @Query("DELETE FROM monthly_plans")
    suspend fun deleteAllMonthlyPlans()

    @Query("DELETE FROM monthly_plans WHERE administrationId = :administrationId")
    suspend fun deleteMonthlyPlansByAdministration(administrationId: String)

    @Query("DELETE FROM monthly_plans WHERE administrationId = :administrationId AND supervisorId = :supervisorId")
    suspend fun deleteMonthlyPlansBySupervisor(administrationId: String, supervisorId: String)

    @Transaction
    suspend fun replaceAllMonthlyPlans(plans: List<MonthlyPlanEntity>) {
        deleteAllMonthlyPlans()
        if (plans.isNotEmpty()) {
            insertMonthlyPlans(plans)
        }
    }

    @Transaction
    suspend fun replaceMonthlyPlansForAdministration(administrationId: String, plans: List<MonthlyPlanEntity>) {
        deleteMonthlyPlansByAdministration(administrationId)
        if (plans.isNotEmpty()) {
            insertMonthlyPlans(plans)
        }
    }

    @Query("DELETE FROM monthly_plans WHERE supervisorId = :supervisorId")
    suspend fun deleteMonthlyPlansBySupervisorOnly(supervisorId: String)

    @Transaction
    suspend fun replaceMonthlyPlansBySupervisorOnly(
        supervisorId: String,
        plans: List<MonthlyPlanEntity>
    ) {
        deleteMonthlyPlansBySupervisorOnly(supervisorId)
        if (plans.isNotEmpty()) {
            insertMonthlyPlans(plans)
        }
    }

    @Transaction
    suspend fun replaceMonthlyPlansForSupervisor(
        administrationId: String,
        supervisorId: String,
        plans: List<MonthlyPlanEntity>
    ) {
        deleteMonthlyPlansBySupervisor(administrationId, supervisorId)
        if (plans.isNotEmpty()) {
            insertMonthlyPlans(plans)
        }
    }
}

@Dao
internal interface PlanAssignmentDao {
    @Query("SELECT * FROM plan_assignments ORDER BY targetDate ASC, assignmentId ASC")
    fun getAllAssignments(): Flow<List<PlanAssignmentEntity>>

    @Query("SELECT * FROM plan_assignments WHERE planId = :planId ORDER BY targetDate ASC, assignmentId ASC")
    fun getAssignmentsByPlan(planId: String): Flow<List<PlanAssignmentEntity>>

    @Query("SELECT * FROM plan_assignments WHERE administrationId = :administrationId ORDER BY targetDate ASC, assignmentId ASC")
    fun getAssignmentsByAdministration(administrationId: String): Flow<List<PlanAssignmentEntity>>

    @Query("SELECT * FROM plan_assignments WHERE administrationId = :administrationId AND supervisorId = :supervisorId ORDER BY targetDate ASC, assignmentId ASC")
    fun getAssignmentsBySupervisor(administrationId: String, supervisorId: String): Flow<List<PlanAssignmentEntity>>

    @Query("SELECT * FROM plan_assignments WHERE assignmentId = :assignmentId LIMIT 1")
    suspend fun getAssignmentById(assignmentId: String): PlanAssignmentEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAssignment(assignment: PlanAssignmentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAssignments(assignments: List<PlanAssignmentEntity>)

    @Query("DELETE FROM plan_assignments")
    suspend fun deleteAllAssignments()

    @Query("DELETE FROM plan_assignments WHERE planId = :planId")
    suspend fun deleteAssignmentsByPlan(planId: String)

    @Query("DELETE FROM plan_assignments WHERE administrationId = :administrationId")
    suspend fun deleteAssignmentsByAdministration(administrationId: String)

    @Query("DELETE FROM plan_assignments WHERE administrationId = :administrationId AND supervisorId = :supervisorId")
    suspend fun deleteAssignmentsBySupervisor(administrationId: String, supervisorId: String)

    @Transaction
    suspend fun replaceAllAssignments(assignments: List<PlanAssignmentEntity>) {
        deleteAllAssignments()
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForPlan(planId: String, assignments: List<PlanAssignmentEntity>) {
        deleteAssignmentsByPlan(planId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForAdministration(administrationId: String, assignments: List<PlanAssignmentEntity>) {
        deleteAssignmentsByAdministration(administrationId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Query("DELETE FROM plan_assignments WHERE supervisorId = :supervisorId")
    suspend fun deleteAssignmentsBySupervisorOnly(supervisorId: String)

    @Query("DELETE FROM plan_assignments WHERE planId = :planId AND administrationId = :administrationId")
    suspend fun deleteAssignmentsByPlanAndAdministration(planId: String, administrationId: String)

    @Query("DELETE FROM plan_assignments WHERE planId = :planId AND supervisorId = :supervisorId")
    suspend fun deleteAssignmentsByPlanAndSupervisor(planId: String, supervisorId: String)

    @Query("DELETE FROM plan_assignments WHERE planId = :planId AND administrationId = :administrationId AND supervisorId = :supervisorId")
    suspend fun deleteAssignmentsByPlanInAdministrationForSupervisor(
        planId: String,
        administrationId: String,
        supervisorId: String
    )

    @Transaction
    suspend fun replaceAssignmentsForSupervisor(
        administrationId: String,
        supervisorId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsBySupervisor(administrationId, supervisorId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsBySupervisorOnly(
        supervisorId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsBySupervisorOnly(supervisorId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForPlanInAdministration(
        planId: String,
        administrationId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsByPlanAndAdministration(planId, administrationId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Transaction
    suspend fun replaceAssignmentsForPlanAndSupervisor(
        planId: String,
        supervisorId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsByPlanAndSupervisor(planId, supervisorId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }

    @Query(
        """
        SELECT pa.* FROM plan_assignments pa
        LEFT JOIN monthly_plans mp ON pa.planId = mp.planId
        WHERE COALESCE(NULLIF(TRIM(pa.administrationId), ''), mp.administrationId) = :administrationId
          AND LOWER(COALESCE(NULLIF(TRIM(pa.supervisorId), ''), mp.supervisorId)) = :supervisorId
          AND pa.schoolId = :schoolId
        """
    )
    suspend fun getAssignmentsForSupervisorAndSchool(
        administrationId: String,
        supervisorId: String,
        schoolId: String
    ): List<PlanAssignmentEntity>

    @Query(
        """
        SELECT pa.* FROM plan_assignments pa
        LEFT JOIN monthly_plans mp ON pa.planId = mp.planId
        WHERE pa.schoolId = :schoolId
          AND pa.status != 'EXEMPTED'
          AND (
            COALESCE(NULLIF(TRIM(pa.administrationId), ''), NULLIF(TRIM(mp.administrationId), '')) IS NULL
            OR COALESCE(NULLIF(TRIM(pa.supervisorId), ''), NULLIF(TRIM(mp.supervisorId), '')) IS NULL
          )
        """
    )
    suspend fun getUnresolvedLegacyAssignmentsForSchool(schoolId: String): List<PlanAssignmentEntity>

    @Query("SELECT administrationId, supervisorId FROM monthly_plans WHERE planId = :planId LIMIT 1")
    suspend fun getPlanOwnerIds(planId: String): PlanOwnerIds?

    @Query("SELECT planId FROM monthly_plans WHERE status = 'CANCELLED'")
    suspend fun getCancelledPlanIds(): List<String>

    @Query("DELETE FROM plan_assignments WHERE assignmentId = :assignmentId")
    suspend fun deleteAssignmentById(assignmentId: String)

    @Query(
        """
        UPDATE plan_assignments
        SET
          administrationId = COALESCE(
            NULLIF(TRIM(administrationId), ''),
            (SELECT mp.administrationId FROM monthly_plans mp WHERE mp.planId = plan_assignments.planId)
          ),
          supervisorId = COALESCE(
            NULLIF(TRIM(supervisorId), ''),
            (SELECT mp.supervisorId FROM monthly_plans mp WHERE mp.planId = plan_assignments.planId)
          )
        WHERE (administrationId IS NULL OR TRIM(administrationId) = '' OR supervisorId IS NULL OR TRIM(supervisorId) = '')
          AND EXISTS (
            SELECT 1 FROM monthly_plans mp
            WHERE mp.planId = plan_assignments.planId
              AND TRIM(mp.administrationId) != ''
              AND TRIM(mp.supervisorId) != ''
          )
        """
    )
    suspend fun backfillLegacyPlanAssignmentsOwnership(): Int

    @Query(
        """
        SELECT COUNT(*) FROM plan_assignments pa
        LEFT JOIN monthly_plans mp ON pa.planId = mp.planId
        WHERE (pa.administrationId IS NULL OR TRIM(pa.administrationId) = '' OR pa.supervisorId IS NULL OR TRIM(pa.supervisorId) = '')
          AND (mp.planId IS NULL OR TRIM(mp.administrationId) = '' OR TRIM(mp.supervisorId) = '')
        """
    )
    suspend fun countUnresolvableLegacyAssignments(): Int

    @Query("SELECT * FROM plan_assignments WHERE planId = :planId AND schoolId = :schoolId")
    suspend fun getAssignmentsForPlanAndSchool(
        planId: String,
        schoolId: String
    ): List<PlanAssignmentEntity>

    @Transaction
    suspend fun upsertAssignmentIfNoCalendarDayConflict(assignment: PlanAssignmentEntity): Boolean {
        var resolvedOwner: PlanOwnerIds? = null
        var adminId = assignment.administrationId?.trim()?.takeIf { it.isNotEmpty() }
        var supId = assignment.supervisorId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

        if (adminId == null || supId == null) {
            resolvedOwner = getPlanOwnerIds(assignment.planId)
            if (adminId == null) {
                adminId = resolvedOwner?.administrationId?.trim()?.takeIf { it.isNotEmpty() }
            }
            if (supId == null) {
                supId = resolvedOwner?.supervisorId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            }
        }

        if (assignment.status != com.example.domain.model.PlanAssignmentStatus.EXEMPTED) {
            if (adminId.isNullOrBlank() || supId.isNullOrBlank()) {
                return false
            }

            val cancelledPlanIds = getCancelledPlanIds().toSet()

            val samePlanCandidates = getAssignmentsForPlanAndSchool(assignment.planId, assignment.schoolId)
            val hasSamePlanDuplicateSchool = samePlanCandidates.any { existing ->
                existing.assignmentId != assignment.assignmentId &&
                    existing.status != com.example.domain.model.PlanAssignmentStatus.EXEMPTED &&
                    existing.planId !in cancelledPlanIds
            }
            if (hasSamePlanDuplicateSchool) {
                return false
            }

            val unresolvedLegacy = getUnresolvedLegacyAssignmentsForSchool(assignment.schoolId)
            val hasUnresolvedSameDayLegacyConflict = unresolvedLegacy.any { existing ->
                existing.assignmentId != assignment.assignmentId &&
                    existing.status != com.example.domain.model.PlanAssignmentStatus.EXEMPTED &&
                    existing.planId !in cancelledPlanIds &&
                    com.example.security.PlanDateUtils.isSameCanonicalUtcDay(existing.targetDate, assignment.targetDate)
            }
            if (hasUnresolvedSameDayLegacyConflict) {
                return false
            }

            val candidates = getAssignmentsForSupervisorAndSchool(adminId, supId, assignment.schoolId)
            val hasConflict = candidates.any { existing ->
                existing.assignmentId != assignment.assignmentId &&
                    existing.status != com.example.domain.model.PlanAssignmentStatus.EXEMPTED &&
                    existing.planId !in cancelledPlanIds &&
                    com.example.security.PlanDateUtils.isSameCanonicalUtcDay(existing.targetDate, assignment.targetDate)
            }
            if (hasConflict) {
                return false
            }
        }
        insertAssignment(assignment)
        return true
    }

    @Transaction
    suspend fun reconcileServerCommittedAssignment(assignment: PlanAssignmentEntity) {
        if (upsertAssignmentIfNoCalendarDayConflict(assignment)) {
            return
        }

        if (assignment.status != com.example.domain.model.PlanAssignmentStatus.EXEMPTED) {
            val cancelledPlanIds = getCancelledPlanIds().toSet()
            getAssignmentsForPlanAndSchool(assignment.planId, assignment.schoolId)
                .filter { existing ->
                    existing.assignmentId != assignment.assignmentId &&
                        existing.status != com.example.domain.model.PlanAssignmentStatus.EXEMPTED &&
                        existing.planId !in cancelledPlanIds
                }.forEach { stale ->
                    deleteAssignmentById(stale.assignmentId)
                }

            val adminId = assignment.administrationId?.trim()?.takeIf { it.isNotEmpty() }
            val supId = assignment.supervisorId?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            if (!adminId.isNullOrBlank() && !supId.isNullOrBlank()) {
                val candidates = getAssignmentsForSupervisorAndSchool(adminId, supId, assignment.schoolId)
                candidates.filter { existing ->
                    existing.assignmentId != assignment.assignmentId &&
                        existing.status != com.example.domain.model.PlanAssignmentStatus.EXEMPTED &&
                        existing.planId !in cancelledPlanIds &&
                        com.example.security.PlanDateUtils.isSameCanonicalUtcDay(existing.targetDate, assignment.targetDate)
                }.forEach { stale ->
                    deleteAssignmentById(stale.assignmentId)
                }
            }
        }
        insertAssignment(assignment)
    }

    @Transaction
    suspend fun replaceAssignmentsForPlanInAdministrationForSupervisor(
        planId: String,
        administrationId: String,
        supervisorId: String,
        assignments: List<PlanAssignmentEntity>
    ) {
        deleteAssignmentsByPlanInAdministrationForSupervisor(planId, administrationId, supervisorId)
        if (assignments.isNotEmpty()) {
            insertAssignments(assignments)
        }
    }
}

@Dao
internal interface PlanHistoryDao {
    @Query("SELECT * FROM plan_history ORDER BY createdAt DESC, historyId DESC")
    fun getAllPlanHistory(): Flow<List<PlanHistoryEntity>>

    @Query("SELECT * FROM plan_history WHERE planId = :planId ORDER BY createdAt DESC, historyId DESC")
    fun getHistoryByPlan(planId: String): Flow<List<PlanHistoryEntity>>

    @Query("SELECT * FROM plan_history WHERE administrationId = :administrationId ORDER BY createdAt DESC, historyId DESC")
    fun getHistoryByAdministration(administrationId: String): Flow<List<PlanHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlanHistory(entry: PlanHistoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPlanHistories(entries: List<PlanHistoryEntity>)

    @Query("DELETE FROM plan_history")
    suspend fun deleteAllPlanHistory()

    @Query("DELETE FROM plan_history WHERE planId = :planId")
    suspend fun deleteHistoryByPlan(planId: String)

    @Query("DELETE FROM plan_history WHERE administrationId = :administrationId")
    suspend fun deleteHistoryByAdministration(administrationId: String)

    @Query("DELETE FROM plan_history WHERE planId = :planId AND administrationId = :administrationId")
    suspend fun deleteHistoryByPlanAndAdministration(planId: String, administrationId: String)

    @Transaction
    suspend fun replaceAllHistory(entries: List<PlanHistoryEntity>) {
        deleteAllPlanHistory()
        if (entries.isNotEmpty()) {
            insertPlanHistories(entries)
        }
    }

    @Transaction
    suspend fun replaceHistoryForPlan(planId: String, entries: List<PlanHistoryEntity>) {
        deleteHistoryByPlan(planId)
        if (entries.isNotEmpty()) {
            insertPlanHistories(entries)
        }
    }

    @Transaction
    suspend fun replaceHistoryForAdministration(administrationId: String, entries: List<PlanHistoryEntity>) {
        deleteHistoryByAdministration(administrationId)
        if (entries.isNotEmpty()) {
            insertPlanHistories(entries)
        }
    }

    @Transaction
    suspend fun replaceHistoryForPlanInAdministration(
        planId: String,
        administrationId: String,
        entries: List<PlanHistoryEntity>
    ) {
        deleteHistoryByPlanAndAdministration(planId, administrationId)
        if (entries.isNotEmpty()) {
            insertPlanHistories(entries)
        }
    }
}

@Database(
    entities = [
        UserEntity::class,
        AdministrationEntity::class,
        SchoolEntity::class,
        MonthlyPlanEntity::class,
        PlanAssignmentEntity::class,
        PlanHistoryEntity::class,
        VisitEntity::class,
        VisitApprovalEntity::class,
        SyncQueueEntity::class
    ],
    version = 4,
    exportSchema = false
)
internal abstract class AppDatabase : RoomDatabase() {
    abstract fun userDao(): UserDao
    abstract fun supervisionDao(): SupervisionDao
    abstract fun monthlyPlanDao(): MonthlyPlanDao
    abstract fun planAssignmentDao(): PlanAssignmentDao
    abstract fun planHistoryDao(): PlanHistoryDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE visits ADD COLUMN uid TEXT")
                db.execSQL("ALTER TABLE visits ADD COLUMN assignmentId TEXT")
                db.execSQL("ALTER TABLE visits ADD COLUMN status TEXT")
                db.execSQL("ALTER TABLE visits ADD COLUMN isExempted INTEGER")
                db.execSQL("ALTER TABLE visits ADD COLUMN createdAt INTEGER")
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE monthly_plans ADD COLUMN createdBy TEXT")
                db.execSQL("ALTER TABLE monthly_plans ADD COLUMN createdAt INTEGER")
                db.execSQL("ALTER TABLE monthly_plans ADD COLUMN updatedAt INTEGER")

                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN administrationId TEXT")
                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN supervisorId TEXT")
                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN version INTEGER")
                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN completedVisitId TEXT")
                db.execSQL("ALTER TABLE plan_assignments ADD COLUMN updatedAt INTEGER")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `plan_history` (
                        `historyId` TEXT NOT NULL,
                        `planId` TEXT NOT NULL,
                        `administrationId` TEXT NOT NULL,
                        `action` TEXT NOT NULL,
                        `performedBy` TEXT NOT NULL,
                        `details` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`historyId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `visit_approvals` (
                        `visitId` TEXT NOT NULL,
                        `assignmentId` TEXT NOT NULL,
                        `planId` TEXT NOT NULL,
                        `schoolId` TEXT NOT NULL,
                        `supervisorId` TEXT NOT NULL,
                        `administrationId` TEXT NOT NULL,
                        `decision` TEXT NOT NULL,
                        `notes` TEXT,
                        `approvedBy` TEXT NOT NULL,
                        `approvedByUid` TEXT NOT NULL,
                        `approvedByRole` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        PRIMARY KEY(`visitId`)
                    )
                    """.trimIndent()
                )
            }
        }
    }
}
