package com.example

import com.example.data.remote.AdministrationFirestoreGateway
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreGateway
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanRemoteConflictException
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteValidationException
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationDocument
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawSchoolReference
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.domain.model.AdminNotesUpdate
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.PlanDateUtils
import com.example.security.PlanValidationError
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MonthlyPlanRemoteDataSourceTest {

    private data class QueryCall(
        val collection: String,
        val planId: String? = null,
        val administrationId: String? = null,
        val supervisorId: String? = null
    )

    private class FakePlanFirestoreGateway : PlanFirestoreGateway {
        val users = mutableMapOf<String, RemoteUserSnapshotData>()
        val administrations = mutableMapOf<String, RawAdministrationReference>()
        val schools = mutableMapOf<String, RawSchoolReference>()
        val plans = linkedMapOf<String, RawMonthlyPlanDocument>()
        val assignments = linkedMapOf<String, RawPlanAssignmentDocument>()
        val histories = linkedMapOf<String, RawPlanHistoryDocument>()
        val assignmentLocks = linkedMapOf<String, com.example.data.remote.RawAssignmentLockDocument>()
        val monthlyPlanLocks = linkedMapOf<String, com.example.data.remote.RawMonthlyPlanLockDocument>()

        val recordedQueries = mutableListOf<QueryCall>()
        val capturedPlanPayloads = mutableListOf<Map<String, Any>>()
        val capturedAssignmentPayloads = mutableListOf<Map<String, Any>>()
        val capturedHistoryPayloads = mutableListOf<Map<String, Any>>()

        var callerProfileError: Throwable? = null
        var listPlansError: Throwable? = null
        var listAssignmentsError: Throwable? = null
        var listHistoryError: Throwable? = null
        var transactionError: Throwable? = null
        var txGetPlanError: Throwable? = null
        var txGetHistoryError: Throwable? = null
        var txGetMonthlyPlanLockError: Throwable? = null
        var txGetAdminError: Throwable? = null
        var txGetUserError: Throwable? = null
        var txUpdatePlanError: Throwable? = null
        var txSetMonthlyPlanLockError: Throwable? = null
        var txSetHistoryError: Throwable? = null
        val txHistoryReadIds = mutableListOf<String>()
        val txMonthlyPlanLockReadIds = mutableListOf<String>()
        var preCommitHook: (suspend () -> Unit)? = null
        var maxTransactionAttempts: Int = 5
        var serverClockMillis: Long = 1_785_000_000_000L
        private val commitLock = Any()

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            callerProfileError?.let { throw it }
            return users[employeeId] ?: RemoteUserSnapshotData(
                exists = false,
                uid = null,
                employeeId = null,
                fullName = null,
                roleRaw = null,
                administrationId = null,
                specialization = null,
                phone = null,
                internalEmail = null,
                isActive = null,
                isApproved = null,
                rawCreatedAt = null
            )
        }

        override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? {
            recordedQueries += QueryCall(collection = "monthly_plans_get", planId = planId)
            listPlansError?.let { throw it }
            return synchronized(commitLock) { plans[planId] }
        }

        override suspend fun listMonthlyPlanDocuments(
            administrationId: String?,
            supervisorId: String?
        ): List<RawMonthlyPlanDocument> {
            recordedQueries += QueryCall(
                collection = "monthly_plans",
                administrationId = administrationId,
                supervisorId = supervisorId
            )
            listPlansError?.let { throw it }
            return synchronized(commitLock) { plans.values.toList() }.filter { doc ->
                (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? {
            listAssignmentsError?.let { throw it }
            return synchronized(commitLock) { assignments[assignmentId] }
        }

        override suspend fun listPlanAssignmentDocuments(
            planId: String?,
            administrationId: String?,
            supervisorId: String?
        ): List<RawPlanAssignmentDocument> {
            recordedQueries += QueryCall(
                collection = "plan_assignments",
                planId = planId,
                administrationId = administrationId,
                supervisorId = supervisorId
            )
            listAssignmentsError?.let { throw it }
            return synchronized(commitLock) { assignments.values.toList() }.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun listPlanHistoryDocuments(
            planId: String?,
            administrationId: String?
        ): List<RawPlanHistoryDocument> {
            recordedQueries += QueryCall(
                collection = "plan_history",
                planId = planId,
                administrationId = administrationId
            )
            listHistoryError?.let { throw it }
            return synchronized(commitLock) { histories.values.toList() }.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId)
            }
        }

        override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
            transactionError?.let { throw it }

            var attempt = 0
            while (true) {
                attempt++
                val snapshotPlans: LinkedHashMap<String, RawMonthlyPlanDocument>
                val snapshotAssignments: LinkedHashMap<String, RawPlanAssignmentDocument>
                val snapshotHistories: LinkedHashMap<String, RawPlanHistoryDocument>
                val snapshotAssignmentLocks: LinkedHashMap<String, com.example.data.remote.RawAssignmentLockDocument>
                val snapshotMonthlyPlanLocks: LinkedHashMap<String, com.example.data.remote.RawMonthlyPlanLockDocument>
                synchronized(commitLock) {
                    snapshotPlans = LinkedHashMap(plans)
                    snapshotAssignments = LinkedHashMap(assignments)
                    snapshotHistories = LinkedHashMap(histories)
                    snapshotAssignmentLocks = LinkedHashMap(assignmentLocks)
                    snapshotMonthlyPlanLocks = LinkedHashMap(monthlyPlanLocks)
                }

                val stagedPlans = LinkedHashMap<String, RawMonthlyPlanDocument>()
                val stagedAssignments = LinkedHashMap<String, RawPlanAssignmentDocument>()
                val stagedHistories = LinkedHashMap<String, RawPlanHistoryDocument>()
                val stagedAssignmentLocks = LinkedHashMap<String, com.example.data.remote.RawAssignmentLockDocument>()
                val stagedMonthlyPlanLocks = LinkedHashMap<String, com.example.data.remote.RawMonthlyPlanLockDocument>()

                val readPlanIds = linkedMapOf<String, RawMonthlyPlanDocument?>()
                val readAssignmentIds = linkedMapOf<String, RawPlanAssignmentDocument?>()
                val readHistoryIds = linkedMapOf<String, RawPlanHistoryDocument?>()
                val readAssignmentLockIds = linkedMapOf<String, com.example.data.remote.RawAssignmentLockDocument?>()
                val readMonthlyPlanLockIds = linkedMapOf<String, com.example.data.remote.RawMonthlyPlanLockDocument?>()

                val stagedPlanPayloads = mutableListOf<Map<String, Any>>()
                val stagedAssignmentPayloads = mutableListOf<Map<String, Any>>()
                val stagedHistoryPayloads = mutableListOf<Map<String, Any>>()
                var wroteInTx = false

                fun requireReadBeforeWrite() {
                    if (wroteInTx) {
                        throw FirebaseFirestoreException(
                            "Firestore transactions require all reads to be executed before all writes.",
                            FirebaseFirestoreException.Code.INVALID_ARGUMENT
                        )
                    }
                }

                fun resolveTimestamp(raw: Any?): Any? {
                    return if (raw == FieldValue.serverTimestamp()) {
                        synchronized(commitLock) {
                            serverClockMillis += 1000L
                            Timestamp(Date(serverClockMillis))
                        }
                    } else {
                        raw
                    }
                }

                val scope = object : PlanTransactionScope {
                    override fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument? {
                        requireReadBeforeWrite()
                        txGetPlanError?.let { throw it }
                        val doc = snapshotPlans[planId]
                        readPlanIds.putIfAbsent(planId, doc)
                        return doc
                    }

                    override fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument? {
                        requireReadBeforeWrite()
                        val doc = snapshotAssignments[assignmentId]
                        readAssignmentIds.putIfAbsent(assignmentId, doc)
                        return doc
                    }

                    override fun getPlanHistory(historyId: String): RawPlanHistoryDocument? {
                        requireReadBeforeWrite()
                        txHistoryReadIds += historyId
                        txGetHistoryError?.let { throw it }
                        val doc = snapshotHistories[historyId]
                        readHistoryIds.putIfAbsent(historyId, doc)
                        return doc
                    }

                    override fun getAssignmentLock(lockId: String): com.example.data.remote.RawAssignmentLockDocument? {
                        requireReadBeforeWrite()
                        val doc = snapshotAssignmentLocks[lockId]
                        readAssignmentLockIds.putIfAbsent(lockId, doc)
                        return doc
                    }

                    override fun setAssignmentLock(lockId: String, data: Map<String, Any>) {
                        wroteInTx = true
                        stagedAssignmentLocks[lockId] = com.example.data.remote.RawAssignmentLockDocument(
                            documentId = lockId,
                            assignmentId = data["assignmentId"] as? String,
                            administrationId = data["administrationId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            schoolId = data["schoolId"] as? String,
                            dayKey = data["dayKey"] as? String,
                            targetDate = com.example.data.remote.PlanFirestoreSupport.coerceStrictLong(data["targetDate"]),
                            active = data["active"] as? Boolean,
                            rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                        )
                    }

                    override fun getMonthlyPlanLock(lockId: String): com.example.data.remote.RawMonthlyPlanLockDocument? {
                        requireReadBeforeWrite()
                        txMonthlyPlanLockReadIds += lockId
                        txGetMonthlyPlanLockError?.let { throw it }
                        val doc = snapshotMonthlyPlanLocks[lockId]
                        readMonthlyPlanLockIds.putIfAbsent(lockId, doc)
                        return doc
                    }

                    override fun setMonthlyPlanLock(lockId: String, data: Map<String, Any>) {
                        wroteInTx = true
                        txSetMonthlyPlanLockError?.let { throw it }
                        stagedMonthlyPlanLocks[lockId] = com.example.data.remote.RawMonthlyPlanLockDocument(
                            documentId = lockId,
                            planId = data["planId"] as? String,
                            administrationId = data["administrationId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            month = com.example.data.remote.PlanFirestoreSupport.coerceStrictInt(data["month"]),
                            year = com.example.data.remote.PlanFirestoreSupport.coerceStrictInt(data["year"]),
                            active = data["active"] as? Boolean,
                            rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                        )
                    }

                    override fun getAdministration(administrationId: String): RawAdministrationReference {
                        requireReadBeforeWrite()
                        txGetAdminError?.let { throw it }
                        return administrations[administrationId] ?: RawAdministrationReference(false, null, null)
                    }

                    override fun getUser(employeeId: String): RemoteUserSnapshotData {
                        requireReadBeforeWrite()
                        txGetUserError?.let { throw it }
                        return users[employeeId] ?: RemoteUserSnapshotData(
                            exists = false,
                            uid = null,
                            employeeId = null,
                            fullName = null,
                            roleRaw = null,
                            administrationId = null,
                            specialization = null,
                            phone = null,
                            internalEmail = null,
                            isActive = null,
                            isApproved = null,
                            rawCreatedAt = null
                        )
                    }

                    override fun getSchool(schoolId: String): RawSchoolReference {
                        requireReadBeforeWrite()
                        return schools[schoolId] ?: RawSchoolReference(false, null, null, null)
                    }

                    override fun setMonthlyPlan(planId: String, data: Map<String, Any>) {
                        wroteInTx = true
                        stagedPlanPayloads += LinkedHashMap(data)
                        val resolvedCreatedAt = resolveTimestamp(data["createdAt"])
                        val resolvedUpdatedAt = resolveTimestamp(data["updatedAt"])
                        stagedPlans[planId] = RawMonthlyPlanDocument(
                            documentId = planId,
                            planId = data["planId"] as? String,
                            monthRaw = data["month"],
                            yearRaw = data["year"],
                            administrationId = data["administrationId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            status = data["status"] as? String,
                            versionRaw = data["version"],
                            hasAdminNotesField = data.containsKey("adminNotes"),
                            adminNotesRaw = data["adminNotes"],
                            createdBy = data["createdBy"] as? String,
                            rawCreatedAt = resolvedCreatedAt,
                            rawUpdatedAt = resolvedUpdatedAt
                        )
                    }

                    override fun updateMonthlyPlan(planId: String, data: Map<String, Any>) {
                        wroteInTx = true
                        txUpdatePlanError?.let { throw it }
                        stagedPlanPayloads += LinkedHashMap(data)
                        val prev = stagedPlans[planId] ?: snapshotPlans[planId] ?: error("Missing plan $planId")
                        val resolvedUpdatedAt = resolveTimestamp(data["updatedAt"])
                        val deletesNotes = data["adminNotes"] == FieldValue.delete()
                        val hasNotes = if (deletesNotes) false else if (data.containsKey("adminNotes")) true else prev.hasAdminNotesField
                        val notesVal = if (deletesNotes) null else if (data.containsKey("adminNotes")) data["adminNotes"] else prev.adminNotesRaw
                        stagedPlans[planId] = prev.copy(
                            monthRaw = data["month"] ?: prev.monthRaw,
                            yearRaw = data["year"] ?: prev.yearRaw,
                            supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                            status = (data["status"] as? String) ?: prev.status,
                            versionRaw = data["version"] ?: prev.versionRaw,
                            hasAdminNotesField = hasNotes,
                            adminNotesRaw = notesVal,
                            rawUpdatedAt = resolvedUpdatedAt
                        )
                    }

                    override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {
                        wroteInTx = true
                        stagedAssignmentPayloads += LinkedHashMap(data)
                        stagedAssignments[assignmentId] = RawPlanAssignmentDocument(
                            documentId = assignmentId,
                            assignmentId = data["assignmentId"] as? String,
                            planId = data["planId"] as? String,
                            administrationId = data["administrationId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            schoolId = data["schoolId"] as? String,
                            targetDateRaw = data["targetDate"],
                            status = data["status"] as? String,
                            versionRaw = data["version"],
                            hasCompletedVisitIdField = data.containsKey("completedVisitId"),
                            completedVisitIdRaw = data["completedVisitId"],
                            rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                        )
                    }

                    override fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>) {
                        wroteInTx = true
                        stagedAssignmentPayloads += LinkedHashMap(data)
                        val prev = stagedAssignments[assignmentId] ?: snapshotAssignments[assignmentId]
                            ?: error("Missing assignment $assignmentId")
                        stagedAssignments[assignmentId] = prev.copy(
                            schoolId = (data["schoolId"] as? String) ?: prev.schoolId,
                            supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                            targetDateRaw = data["targetDate"] ?: prev.targetDateRaw,
                            status = (data["status"] as? String) ?: prev.status,
                            versionRaw = data["version"] ?: prev.versionRaw,
                            rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                        )
                    }

                    override fun setPlanHistory(historyId: String, data: Map<String, Any>) {
                        wroteInTx = true
                        txSetHistoryError?.let { throw it }
                        stagedHistoryPayloads += LinkedHashMap(data)
                        stagedHistories[historyId] = RawPlanHistoryDocument(
                            documentId = historyId,
                            historyId = data["historyId"] as? String,
                            planId = data["planId"] as? String,
                            administrationId = data["administrationId"] as? String,
                            action = data["action"] as? String,
                            performedBy = data["performedBy"] as? String,
                            details = data["details"] as? String,
                            rawCreatedAt = resolveTimestamp(data["createdAt"])
                        )
                    }
                }

                val result = block(scope)
                preCommitHook?.invoke()

                val conflicted = synchronized(commitLock) {
                    val hasConflict =
                        readPlanIds.any { (id, oldDoc) -> plans[id] != oldDoc } ||
                        readAssignmentIds.any { (id, oldDoc) -> assignments[id] != oldDoc } ||
                        readHistoryIds.any { (id, oldDoc) -> histories[id] != oldDoc } ||
                        readAssignmentLockIds.any { (id, oldDoc) -> assignmentLocks[id] != oldDoc } ||
                        readMonthlyPlanLockIds.any { (id, oldDoc) -> monthlyPlanLocks[id] != oldDoc }
                    if (hasConflict) {
                        true
                    } else {
                        plans.putAll(stagedPlans)
                        assignments.putAll(stagedAssignments)
                        histories.putAll(stagedHistories)
                        assignmentLocks.putAll(stagedAssignmentLocks)
                        monthlyPlanLocks.putAll(stagedMonthlyPlanLocks)
                        capturedPlanPayloads += stagedPlanPayloads
                        capturedAssignmentPayloads += stagedAssignmentPayloads
                        capturedHistoryPayloads += stagedHistoryPayloads
                        false
                    }
                }

                if (!conflicted) {
                    return result
                }
                if (attempt >= maxTransactionAttempts) {
                    throw FirebaseFirestoreException(
                        "Transaction aborted due to concurrent lock modification.",
                        FirebaseFirestoreException.Code.ABORTED
                    )
                }
            }
        }
    }

    private lateinit var gateway: FakePlanFirestoreGateway
    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val authSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? =
            (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private lateinit var planRemote: MonthlyPlanRemoteDataSource
    private lateinit var assignmentRemote: PlanAssignmentRemoteDataSource
    private lateinit var historyRemote: PlanHistoryRemoteDataSource

    private val tsBase = Timestamp(Date(1_780_000_000_000L))

    @Before
    fun setUp() {
        gateway = FakePlanFirestoreGateway()
        planRemote = MonthlyPlanRemoteDataSource(gateway, authSessionProvider)
        assignmentRemote = PlanAssignmentRemoteDataSource(gateway, authSessionProvider)
        historyRemote = PlanHistoryRemoteDataSource(gateway, authSessionProvider)

        // Seed verified staff profiles and administrations/schools
        seedUser("gen01", "uid_gen01", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        seedUser("mgreast", "uid_mgreast", "مدير شرق", UserRole.ADMINISTRATION_MANAGER, "admin_east")
        seedUser("mgrwest", "uid_mgrwest", "مدير غرب", UserRole.ADMINISTRATION_MANAGER, "admin_west")
        seedUser("supeast1", "uid_supeast1", "موجه شرق 1", UserRole.SUPERVISOR, "admin_east")
        seedUser("supeast2", "uid_supeast2", "موجه شرق 2", UserRole.SUPERVISOR, "admin_east")
        seedUser("supwest1", "uid_supwest1", "موجه غرب 1", UserRole.SUPERVISOR, "admin_west")
        seedUser("supinactive", "uid_supinactive", "موجه معطل", UserRole.SUPERVISOR, "admin_east", isActive = false)
        seedUser("supunapproved", "uid_supunapproved", "موجه غير معتمد", UserRole.SUPERVISOR, "admin_east", isApproved = false)

        gateway.administrations["admin_east"] = RawAdministrationReference(true, "admin_east", true)
        gateway.administrations["admin_west"] = RawAdministrationReference(true, "admin_west", true)
        gateway.administrations["admin_disabled"] = RawAdministrationReference(true, "admin_disabled", false)

        gateway.schools["sch_east_1"] = RawSchoolReference(true, "sch_east_1", "admin_east", true)
        gateway.schools["sch_east_2"] = RawSchoolReference(true, "sch_east_2", "admin_east", true)
        gateway.schools["sch_east_inactive"] = RawSchoolReference(true, "sch_east_inactive", "admin_east", false)
        gateway.schools["sch_west_1"] = RawSchoolReference(true, "sch_west_1", "admin_west", true)
    }

    private fun seedUser(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        adminId: String,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ) {
        gateway.users[employeeId] = RemoteUserSnapshotData(
            exists = true,
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            roleRaw = role.name,
            administrationId = adminId,
            specialization = null,
            phone = null,
            internalEmail = "emp.$employeeId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = tsBase
        )
    }

    private fun signInAs(employeeId: String, uid: String, epoch: Long = 10L) {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession(
                uid = uid,
                email = "emp.$employeeId@system.internal",
                sessionEpoch = epoch
            )
        )
    }

    private fun seedExistingPlan(
        planId: String,
        adminId: String,
        supervisorId: String,
        month: Int = 5,
        year: Int = 2026,
        status: String = MonthlyPlanStatus.APPROVED,
        version: Int = 1,
        adminNotes: String? = null
    ) {
        gateway.plans[planId] = RawMonthlyPlanDocument(
            documentId = planId,
            planId = planId,
            monthRaw = month.toLong(),
            yearRaw = year.toLong(),
            administrationId = adminId,
            supervisorId = supervisorId,
            status = status,
            versionRaw = version.toLong(),
            hasAdminNotesField = adminNotes != null,
            adminNotesRaw = adminNotes,
            createdBy = if (adminId == "admin_east") "mgreast" else "mgrwest",
            rawCreatedAt = tsBase,
            rawUpdatedAt = tsBase
        )
        if (status != MonthlyPlanStatus.CANCELLED) {
            val lockId = com.example.data.remote.PlanFirestoreSupport.getMonthlyPlanLockId(adminId, supervisorId, year, month)
            gateway.monthlyPlanLocks[lockId] = com.example.data.remote.RawMonthlyPlanLockDocument(
                documentId = lockId,
                planId = planId,
                administrationId = adminId,
                supervisorId = supervisorId,
                month = month,
                year = year,
                active = true,
                rawUpdatedAt = tsBase
            )
        }
    }

    private fun seedExistingAssignment(
        assignmentId: String,
        planId: String,
        adminId: String,
        supervisorId: String,
        schoolId: String,
        targetDate: Long = 1_781_000_000_000L,
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Int = 1,
        completedVisitId: String? = null
    ) {
        gateway.assignments[assignmentId] = RawPlanAssignmentDocument(
            documentId = assignmentId,
            assignmentId = assignmentId,
            planId = planId,
            administrationId = adminId,
            supervisorId = supervisorId,
            schoolId = schoolId,
            targetDateRaw = targetDate,
            status = status,
            versionRaw = version.toLong(),
            hasCompletedVisitIdField = completedVisitId != null,
            completedVisitIdRaw = completedVisitId,
            rawUpdatedAt = tsBase
        )
        val parentCancelled = gateway.plans[planId]?.status == MonthlyPlanStatus.CANCELLED
        if (status != PlanAssignmentStatus.EXEMPTED && !parentCancelled) {
            val lockId = com.example.data.remote.PlanFirestoreSupport.getAssignmentLockId(adminId, supervisorId, schoolId, targetDate)
            gateway.assignmentLocks[lockId] = com.example.data.remote.RawAssignmentLockDocument(
                documentId = lockId,
                assignmentId = assignmentId,
                administrationId = adminId,
                supervisorId = supervisorId,
                schoolId = schoolId,
                dayKey = PlanDateUtils.toCairoDayKeyString(targetDate),
                targetDate = targetDate,
                active = true,
                rawUpdatedAt = tsBase
            )
        }
    }

    private fun seedExistingHistory(
        historyId: String,
        planId: String,
        adminId: String,
        action: String = "PLAN_CREATED",
        performedBy: String = "mgreast",
        details: String = "سجل"
    ) {
        gateway.histories[historyId] = RawPlanHistoryDocument(
            documentId = historyId,
            historyId = historyId,
            planId = planId,
            administrationId = adminId,
            action = action,
            performedBy = performedBy,
            details = details,
            rawCreatedAt = tsBase
        )
    }

    @Test
    fun mappingDocuments_toDomainModels_succeedsForValidPlansAssignmentsAndHistory() = runBlocking {
        signInAs("gen01", "uid_gen01")
        seedExistingPlan("plan_e1", "admin_east", "supeast1", month = 6, year = 2026, version = 2, adminNotes = "خطة شهر يونيو")
        seedExistingAssignment(
            assignmentId = "as_e1",
            planId = "plan_e1",
            adminId = "admin_east",
            supervisorId = "supeast1",
            schoolId = "sch_east_1",
            status = PlanAssignmentStatus.COMPLETED,
            version = 3,
            completedVisitId = "visit_101"
        )
        seedExistingHistory("hist_e1", "plan_e1", "admin_east", action = "PLAN_APPROVED", performedBy = "gen01", details = "اعتماد الخطة")

        val plans = planRemote.fetchMonthlyPlans().getOrThrow()
        assertEquals(1, plans.size)
        val p = plans.first()
        assertEquals("plan_e1", p.planId)
        assertEquals(6, p.month)
        assertEquals(2026, p.year)
        assertEquals("admin_east", p.administrationId)
        assertEquals("supeast1", p.supervisorId)
        assertEquals(MonthlyPlanStatus.APPROVED, p.status)
        assertEquals(2, p.version)
        assertEquals("خطة شهر يونيو", p.adminNotes)
        assertEquals("mgreast", p.createdBy)
        assertEquals(1_780_000_000_000L, p.createdAt)
        assertEquals(1_780_000_000_000L, p.updatedAt)
        assertTrue(p.hasCompleteFirestoreFields)

        val assignments = assignmentRemote.fetchAssignments().getOrThrow()
        assertEquals(1, assignments.size)
        val a = assignments.first()
        assertEquals("as_e1", a.assignmentId)
        assertEquals("plan_e1", a.planId)
        assertEquals("admin_east", a.administrationId)
        assertEquals("supeast1", a.supervisorId)
        assertEquals("sch_east_1", a.schoolId)
        assertEquals(1_781_000_000_000L, a.targetDate)
        assertEquals(PlanAssignmentStatus.COMPLETED, a.status)
        assertEquals(3, a.version)
        assertEquals("visit_101", a.completedVisitId)
        assertEquals(1_780_000_000_000L, a.updatedAt)
        assertTrue(a.hasCompleteFirestoreFields)

        val histories = historyRemote.fetchPlanHistory().getOrThrow()
        assertEquals(1, histories.size)
        val h = histories.first()
        assertEquals("hist_e1", h.historyId)
        assertEquals("plan_e1", h.planId)
        assertEquals("admin_east", h.administrationId)
        assertEquals("PLAN_APPROVED", h.action)
        assertEquals("gen01", h.performedBy)
        assertEquals("اعتماد الخطة", h.details)
        assertEquals(1_780_000_000_000L, h.createdAt)
    }

    @Test
    fun optionalFieldsAndTimestamps_handledAccuratelyAcrossTimestampDateAndNumber() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        // Plan without adminNotes and with Date / Long timestamps
        gateway.plans["plan_ts_mix"] = RawMonthlyPlanDocument(
            documentId = "plan_ts_mix",
            planId = "plan_ts_mix",
            monthRaw = 7L,
            yearRaw = 2026L,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.DRAFT,
            versionRaw = 1L,
            hasAdminNotesField = false,
            adminNotesRaw = null,
            createdBy = "mgreast",
            rawCreatedAt = Date(1_782_000_000_000L),
            rawUpdatedAt = 1_782_000_500_000L
        )
        // Assignment without completedVisitId
        gateway.assignments["as_no_visit"] = RawPlanAssignmentDocument(
            documentId = "as_no_visit",
            assignmentId = "as_no_visit",
            planId = "plan_ts_mix",
            administrationId = "admin_east",
            supervisorId = "supeast1",
            schoolId = "sch_east_1",
            targetDateRaw = 1_782_100_000_000L,
            status = PlanAssignmentStatus.DUE_TODAY,
            versionRaw = 1L,
            hasCompletedVisitIdField = false,
            completedVisitIdRaw = null,
            rawUpdatedAt = Timestamp(Date(1_782_000_900_000L))
        )

        val loadedPlan = planRemote.fetchMonthlyPlanById("plan_ts_mix").getOrThrow()!!
        assertNull(loadedPlan.adminNotes)
        assertEquals(1_782_000_000_000L, loadedPlan.createdAt)
        assertEquals(1_782_000_500_000L, loadedPlan.updatedAt)

        val loadedAssign = assignmentRemote.fetchAssignments(planIdFilter = "plan_ts_mix").getOrThrow().single()
        assertNull(loadedAssign.completedVisitId)
        assertEquals(1_782_000_900_000L, loadedAssign.updatedAt)

        // Creating a plan with adminNotes = null omits adminNotes key (matches rules) and writes serverTimestamp
        val newPlanNoNotes = MonthlyPlan(
            planId = "plan_new_no_notes",
            month = 8,
            year = 2026,
            administrationId = "admin_east",
            supervisorId = "supeast2",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgreast",
            createdAt = 1_783_000_000_000L,
            updatedAt = 1_783_000_000_000L
        )
        assertTrue(planRemote.createMonthlyPlan(newPlanNoNotes, historyId = "h_nonotes").isSuccess)
        val createPayload = gateway.capturedPlanPayloads.last()
        assertFalse(createPayload.containsKey("adminNotes"))
        assertEquals(FieldValue.serverTimestamp(), createPayload["createdAt"])
        assertEquals(FieldValue.serverTimestamp(), createPayload["updatedAt"])

        // Adding notes then clearing them sends FieldValue.delete() (never null)
        val withNotes = newPlanNoNotes.copy(version = 1, adminNotes = "ملاحظة مؤقتة")
        assertTrue(planRemote.updateMonthlyPlan(withNotes, expectedVersion = 1, historyId = "h_addnote").isSuccess)
        val clearedNotes = withNotes.copy(version = 2, adminNotes = null)
        assertTrue(planRemote.updateMonthlyPlan(clearedNotes, expectedVersion = 2, historyId = "h_clearnote").isSuccess)
        val clearPayload = gateway.capturedPlanPayloads.last()
        assertEquals(FieldValue.delete(), clearPayload["adminNotes"])
        assertNull(planRemote.fetchMonthlyPlanById("plan_new_no_notes").getOrThrow()!!.adminNotes)
    }

    @Test
    fun generalAdmin_readsPlansAssignmentsAndHistoryAcrossAndFilteredByAdministrations() = runBlocking {
        signInAs("gen01", "uid_gen01")
        seedExistingPlan("plan_e", "admin_east", "supeast1")
        seedExistingPlan("plan_w", "admin_west", "supwest1")
        seedExistingAssignment("as_e", "plan_e", "admin_east", "supeast1", "sch_east_1")
        seedExistingAssignment("as_w", "plan_w", "admin_west", "supwest1", "sch_west_1")
        seedExistingHistory("h_e", "plan_e", "admin_east")
        seedExistingHistory("h_w", "plan_w", "admin_west", performedBy = "mgrwest")

        assertEquals(setOf("plan_e", "plan_w"), planRemote.fetchMonthlyPlans().getOrThrow().map { it.planId }.toSet())
        assertEquals(listOf("plan_w"), planRemote.fetchMonthlyPlans(administrationIdFilter = "admin_west").getOrThrow().map { it.planId })

        assertEquals(setOf("as_e", "as_w"), assignmentRemote.fetchAssignments().getOrThrow().map { it.assignmentId }.toSet())
        assertEquals(listOf("as_e"), assignmentRemote.fetchAssignments(administrationIdFilter = "admin_east").getOrThrow().map { it.assignmentId })

        assertEquals(setOf("h_e", "h_w"), historyRemote.fetchPlanHistory().getOrThrow().map { it.historyId }.toSet())
        assertEquals(listOf("h_w"), historyRemote.fetchPlanHistory(administrationIdFilter = "admin_west").getOrThrow().map { it.historyId })
    }

    @Test
    fun administrationManager_scopedToOwnAdministrationForReadsAndWrites() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_e1", "admin_east", "supeast1")
        seedExistingPlan("plan_w1", "admin_west", "supwest1")
        seedExistingAssignment("as_e1", "plan_e1", "admin_east", "supeast1", "sch_east_1")
        seedExistingAssignment("as_w1", "plan_w1", "admin_west", "supwest1", "sch_west_1")
        seedExistingHistory("h_e1", "plan_e1", "admin_east")
        seedExistingHistory("h_w1", "plan_w1", "admin_west", performedBy = "mgrwest")

        gateway.recordedQueries.clear()
        val plans = planRemote.fetchMonthlyPlans().getOrThrow()
        assertEquals(listOf("plan_e1"), plans.map { it.planId })
        assertTrue(gateway.recordedQueries.any { it.collection == "monthly_plans" && it.administrationId == "admin_east" })

        val assignments = assignmentRemote.fetchAssignments(planIdFilter = "plan_e1").getOrThrow()
        assertEquals(listOf("as_e1"), assignments.map { it.assignmentId })
        assertTrue(gateway.recordedQueries.any { it.collection == "plan_assignments" && it.administrationId == "admin_east" && it.planId == "plan_e1" })

        val histories = historyRemote.fetchPlanHistory().getOrThrow()
        assertEquals(listOf("h_e1"), histories.map { it.historyId })
        assertTrue(gateway.recordedQueries.any { it.collection == "plan_history" && it.administrationId == "admin_east" })

        // Cross-administration reads & writes rejected
        assertTrue(planRemote.fetchMonthlyPlans(administrationIdFilter = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planRemote.fetchMonthlyPlanById("plan_w1").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(assignmentRemote.fetchAssignments(administrationIdFilter = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(historyRemote.fetchPlanHistory(administrationIdFilter = "admin_west").exceptionOrNull() is PlanRemotePermissionException)

        val crossAdminPlan = MonthlyPlan(
            planId = "plan_cross_west",
            month = 9,
            year = 2026,
            administrationId = "admin_west",
            supervisorId = "supwest1",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgreast",
            createdAt = 1_785_000_000_000L,
            updatedAt = 1_785_000_000_000L
        )
        assertTrue(planRemote.createMonthlyPlan(crossAdminPlan).exceptionOrNull() is PlanRemotePermissionException)
        assertNull(gateway.plans["plan_cross_west"])
    }

    @Test
    fun supervisor_scopedToOwnAdminAndEmployeeId_cannotReadHistoryOrPerformAnyWrites() = runBlocking {
        signInAs("supeast1", "uid_supeast1")
        seedExistingPlan("plan_e1", "admin_east", "supeast1")
        seedExistingPlan("plan_e2", "admin_east", "supeast2")
        seedExistingPlan("plan_w1", "admin_west", "supwest1")
        seedExistingAssignment("as_e1", "plan_e1", "admin_east", "supeast1", "sch_east_1")
        seedExistingAssignment("as_e2", "plan_e2", "admin_east", "supeast2", "sch_east_2")
        seedExistingHistory("h_e1", "plan_e1", "admin_east")

        gateway.recordedQueries.clear()
        val myPlans = planRemote.fetchMonthlyPlans().getOrThrow()
        assertEquals(listOf("plan_e1"), myPlans.map { it.planId })
        assertTrue(
            gateway.recordedQueries.any {
                it.collection == "monthly_plans" &&
                    it.administrationId == "admin_east" &&
                    it.supervisorId == "supeast1"
            }
        )

        val myAssignments = assignmentRemote.fetchAssignments().getOrThrow()
        assertEquals(listOf("as_e1"), myAssignments.map { it.assignmentId })
        assertTrue(
            gateway.recordedQueries.any {
                it.collection == "plan_assignments" &&
                    it.administrationId == "admin_east" &&
                    it.supervisorId == "supeast1"
            }
        )

        // Supervisor blocked from requesting another supervisor or administration
        assertTrue(planRemote.fetchMonthlyPlans(supervisorIdFilter = "supeast2").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(assignmentRemote.fetchAssignments(administrationIdFilter = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertNull(planRemote.fetchMonthlyPlanById("plan_e2").getOrThrow())

        // Supervisor blocked from plan_history (per firestore.rules)
        assertTrue(historyRemote.fetchPlanHistory().exceptionOrNull() is PlanRemotePermissionException)

        // Supervisor blocked from all write operations
        val planAttempt = MonthlyPlan("p_sup", 7, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "supeast1", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planAttempt).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planRemote.updateMonthlyPlan(planAttempt, expectedVersion = 1).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planRemote.changeMonthlyPlanStatus("plan_e1", "admin_east", MonthlyPlanStatus.IN_PROGRESS, 1).exceptionOrNull() is PlanRemotePermissionException)

        val assignAttempt = PlanAssignment("a_sup", "plan_e1", "admin_east", "supeast1", "sch_east_1", 100L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(assignAttempt).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(assignmentRemote.updateAssignment(assignAttempt, expectedVersion = 1).exceptionOrNull() is PlanRemotePermissionException)

        val historyAttempt = PlanHistory("h_sup", "plan_e1", "admin_east", "NOTE", "supeast1", "test", 10L)
        assertTrue(historyRemote.recordPlanHistory(historyAttempt).exceptionOrNull() is PlanRemotePermissionException)
    }

    @Test
    fun unauthorizedAndInvalidRelationalWrites_areRejected() = runBlocking {
        signInAs("gen01", "uid_gen01")

        // 1. Inactive administration
        val planInactiveAdmin = MonthlyPlan("p_inact_admin", 5, 2026, "admin_disabled", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planInactiveAdmin).exceptionOrNull() is PlanRemoteValidationException)

        // 2. Inactive / unapproved / wrong-admin supervisor
        val planInactiveSup = MonthlyPlan("p_inact_sup", 5, 2026, "admin_east", "supinactive", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planInactiveSup).exceptionOrNull() is PlanRemoteValidationException)

        val planUnapprovedSup = MonthlyPlan("p_unapp_sup", 5, 2026, "admin_east", "supunapproved", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planUnapprovedSup).exceptionOrNull() is PlanRemoteValidationException)

        val planWrongAdminSup = MonthlyPlan("p_wrong_sup", 5, 2026, "admin_east", "supwest1", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(planWrongAdminSup).exceptionOrNull() is PlanRemoteValidationException)

        // 3. Duplicate active plan for same supervisor/month/year
        seedExistingPlan("plan_dup_base", "admin_east", "supeast1", month = 10, year = 2026, status = MonthlyPlanStatus.DRAFT)
        val duplicatePlan = MonthlyPlan("plan_dup_second", 10, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "gen01", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(duplicatePlan).exceptionOrNull() is PlanRemoteConflictException)

        // 4. Invalid status transition (COMPLETED plan cannot change status)
        seedExistingPlan("plan_done", "admin_east", "supeast2", month = 4, year = 2026, status = MonthlyPlanStatus.COMPLETED, version = 3)
        assertTrue(planRemote.changeMonthlyPlanStatus("plan_done", "admin_east", MonthlyPlanStatus.IN_PROGRESS, expectedVersion = 3).exceptionOrNull() is PlanRemoteValidationException)

        // 5. Assignment checks: inactive school, cross-admin school, mismatched plan supervisor, duplicate (plan, school, targetDate), direct COMPLETED
        val badSchoolAssign = PlanAssignment("as_bad_sch", "plan_dup_base", "admin_east", "supeast1", "sch_west_1", 1_790_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(badSchoolAssign).exceptionOrNull() is PlanRemoteValidationException)

        val inactiveSchoolAssign = PlanAssignment("as_inact_sch", "plan_dup_base", "admin_east", "supeast1", "sch_east_inactive", 1_790_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(inactiveSchoolAssign).exceptionOrNull() is PlanRemoteValidationException)

        val wrongSupAssign = PlanAssignment("as_wrong_sup", "plan_dup_base", "admin_east", "supeast2", "sch_east_1", 1_790_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(wrongSupAssign).exceptionOrNull() is PlanRemoteValidationException)

        val directCompletedAssign = PlanAssignment("as_direct_comp", "plan_dup_base", "admin_east", "supeast1", "sch_east_1", 1_790_000_000_000L, PlanAssignmentStatus.COMPLETED, 1, "visit_x", 10L)
        val directCompEx = assignmentRemote.createAssignment(directCompletedAssign).exceptionOrNull() as PlanRemoteValidationException
        assertTrue(directCompEx.validationErrors.contains(PlanValidationError.DIRECT_COMPLETION_NOT_ALLOWED))

        // Duplicate (planId, schoolId, targetDate)
        seedExistingAssignment("as_orig", "plan_dup_base", "admin_east", "supeast1", "sch_east_1", targetDate = 1_790_000_000_000L)
        val dupAssign = PlanAssignment("as_dup_target", "plan_dup_base", "admin_east", "supeast1", "sch_east_1", 1_790_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(dupAssign).exceptionOrNull() is PlanRemoteConflictException)

        // Modifying COMPLETED assignment is rejected
        seedExistingAssignment("as_completed", "plan_dup_base", "admin_east", "supeast1", "sch_east_2", targetDate = 1_790_100_000_000L, status = PlanAssignmentStatus.COMPLETED, version = 2, completedVisitId = "v1")
        val editCompleted = PlanAssignment("as_completed", "plan_dup_base", "admin_east", "supeast1", "sch_east_2", 1_790_200_000_000L, PlanAssignmentStatus.UPCOMING, 2, null, 10L)
        assertTrue(assignmentRemote.updateAssignment(editCompleted, expectedVersion = 2).exceptionOrNull() is PlanRemoteValidationException)
    }

    @Test
    fun optimisticConcurrency_enforcesVersionOnCreateUpdateAndRejectsStaleConflict() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        // Create rejects version != 1
        val badVersionPlan = MonthlyPlan("p_ver2", 5, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 2, null, "mgreast", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(badVersionPlan).exceptionOrNull() is PlanRemoteValidationException)

        // Valid create -> version = 1
        val validPlan = badVersionPlan.copy(version = 1)
        assertEquals(1, planRemote.createMonthlyPlan(validPlan, historyId = "h_v1").getOrThrow().version)

        // Manager A updates version 1 -> 2
        val updatedV2 = planRemote.changeMonthlyPlanStatus(
            planId = "p_ver2",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.PENDING_APPROVAL,
            expectedVersion = 1,
            historyId = "h_v2"
        ).getOrThrow()
        assertEquals(2, updatedV2.version)

        // Stale update with expectedVersion = 1 fails with conflict and does NOT overwrite v2
        val staleUpdate = planRemote.changeMonthlyPlanStatus(
            planId = "p_ver2",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.CANCELLED,
            expectedVersion = 1,
            historyId = "h_stale"
        )
        assertTrue(staleUpdate.exceptionOrNull() is PlanRemoteConflictException)
        val serverPlan = planRemote.fetchMonthlyPlanById("p_ver2").getOrThrow()!!
        assertEquals(2, serverPlan.version)
        assertEquals(MonthlyPlanStatus.PENDING_APPROVAL, serverPlan.status)
        assertNull(gateway.histories["h_stale"])

        // Assignment optimistic concurrency
        val assign1 = PlanAssignment("as_v1", "p_ver2", "admin_east", "supeast1", "sch_east_1", 1_786_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertEquals(1, assignmentRemote.createAssignment(assign1, historyId = "ha_1").getOrThrow().version)

        val assign2 = assignmentRemote.updateAssignment(
            assign1.copy(status = PlanAssignmentStatus.DUE_TODAY),
            expectedVersion = 1,
            historyId = "ha_2"
        ).getOrThrow()
        assertEquals(2, assign2.version)

        val staleAssign = assignmentRemote.updateAssignment(
            assign1.copy(targetDate = 1_786_500_000_000L),
            expectedVersion = 1,
            historyId = "ha_stale"
        )
        assertTrue(staleAssign.exceptionOrNull() is PlanRemoteConflictException)
        assertEquals(2, (gateway.assignments["as_v1"]!!.versionRaw as Number).toInt())
        assertEquals(PlanAssignmentStatus.DUE_TODAY, gateway.assignments["as_v1"]!!.status)
        assertNull(gateway.histories["ha_stale"])
    }

    @Test
    fun planHistory_isRecordedAtomicallyWithMutationsAndRolledBackOnFailure() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        val plan = MonthlyPlan("p_atom", 11, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "mgreast", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(plan, details = "إنشاء أولي", historyId = "hist_create_1").isSuccess)
        val createHist = gateway.histories["hist_create_1"]
        assertNotNull(createHist)
        assertEquals("PLAN_CREATED", createHist!!.action)
        assertEquals("mgreast", createHist.performedBy)

        // Failed update (e.g., invalid supervisor) MUST NOT write plan update OR plan_history
        val brokenUpdate = plan.copy(supervisorId = "supinactive", version = 1)
        assertTrue(planRemote.updateMonthlyPlan(brokenUpdate, expectedVersion = 1, historyId = "hist_fail_1").isFailure)
        assertNull(gateway.histories["hist_fail_1"])
        assertEquals(1, (gateway.plans["p_atom"]!!.versionRaw as Number).toInt())

        // Valid assignment create writes assignment + history atomically
        val assign = PlanAssignment("as_atom", "p_atom", "admin_east", "supeast1", "sch_east_1", 1_791_000_000_000L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(assign, details = "تكليف مدرسة", historyId = "hist_as_1").isSuccess)
        assertNotNull(gateway.assignments["as_atom"])
        assertEquals("ASSIGNMENT_CREATED", gateway.histories["hist_as_1"]!!.action)

        // Failed assignment update (inactive school) rolls back both assignment & history
        val brokenAssignUpdate = assign.copy(schoolId = "sch_east_inactive")
        assertTrue(assignmentRemote.updateAssignment(brokenAssignUpdate, expectedVersion = 1, historyId = "hist_as_fail").isFailure)
        assertNull(gateway.histories["hist_as_fail"])
        assertEquals("sch_east_1", gateway.assignments["as_atom"]!!.schoolId)
    }

    @Test
    fun legacyIncompleteRecords_areRejectedOnWriteAndIgnoredOnReadWithoutFabrication() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        // Legacy MonthlyPlan missing createdBy / createdAt / updatedAt
        val legacyPlan = MonthlyPlan(
            planId = "plan_legacy_incomplete",
            month = 5,
            year = 2026,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.APPROVED,
            version = 1,
            adminNotes = "خطة قديمة",
            createdBy = null,
            createdAt = null,
            updatedAt = null
        )
        assertFalse(legacyPlan.hasCompleteFirestoreFields)
        val createLegacyPlanRes = planRemote.createMonthlyPlan(legacyPlan)
        assertTrue(createLegacyPlanRes.exceptionOrNull() is PlanRemoteValidationException)
        assertEquals(
            listOf(PlanValidationError.INCOMPLETE_LEGACY_RECORD),
            (createLegacyPlanRes.exceptionOrNull() as PlanRemoteValidationException).validationErrors
        )
        val updateLegacyPlanRes = planRemote.updateMonthlyPlan(legacyPlan, expectedVersion = 1)
        assertTrue(updateLegacyPlanRes.exceptionOrNull() is PlanRemoteValidationException)

        // Legacy PlanAssignment missing administrationId / supervisorId / version / updatedAt
        val legacyAssignment = PlanAssignment(
            assignmentId = "as_legacy_incomplete",
            planId = "plan_legacy_incomplete",
            administrationId = null,
            supervisorId = null,
            schoolId = "sch_east_1",
            targetDate = 1_780_000_000_000L,
            status = PlanAssignmentStatus.UPCOMING,
            version = null,
            completedVisitId = null,
            updatedAt = null
        )
        assertFalse(legacyAssignment.hasCompleteFirestoreFields)
        assertTrue(assignmentRemote.createAssignment(legacyAssignment).exceptionOrNull() is PlanRemoteValidationException)
        assertTrue(assignmentRemote.updateAssignment(legacyAssignment, expectedVersion = 1).exceptionOrNull() is PlanRemoteValidationException)
        assertTrue(gateway.plans.isEmpty())
        assertTrue(gateway.assignments.isEmpty())

        // Malformed / incomplete cloud doc missing createdBy/createdAt is skipped on read (no dummy fallback)
        gateway.plans["plan_corrupted"] = RawMonthlyPlanDocument(
            documentId = "plan_corrupted",
            planId = "plan_corrupted",
            monthRaw = 5L,
            yearRaw = 2026L,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.DRAFT,
            versionRaw = 1L,
            hasAdminNotesField = false,
            adminNotesRaw = null,
            createdBy = null,
            rawCreatedAt = null,
            rawUpdatedAt = null
        )
        gateway.assignments["as_corrupted"] = RawPlanAssignmentDocument(
            documentId = "as_corrupted",
            assignmentId = "as_corrupted",
            planId = "plan_corrupted",
            administrationId = "admin_east",
            supervisorId = null,
            schoolId = "sch_east_1",
            targetDateRaw = 1_780_000_000_000L,
            status = PlanAssignmentStatus.UPCOMING,
            versionRaw = null,
            hasCompletedVisitIdField = false,
            completedVisitIdRaw = null,
            rawUpdatedAt = null
        )
        assertTrue(planRemote.fetchMonthlyPlans().getOrThrow().isEmpty())
        assertTrue(assignmentRemote.fetchAssignments().getOrThrow().isEmpty())
    }

    @Test
    fun errorHandling_mapsPermissionsNetworkConflictsSanitizedAndRethrowsCancellation() = runBlocking {
        // Blocked / unauthenticated session
        sessionSnapshot = AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.PENDING_VERIFICATION)
        assertTrue(planRemote.fetchMonthlyPlans().exceptionOrNull() is PlanRemotePermissionException)

        signInAs("mgreast", "uid_mgreast")

        // PERMISSION_DENIED sanitized
        gateway.listPlansError = FirebaseFirestoreException(
            "PERMISSION_DENIED at /monthly_plans/secret_id uid_12345 emp.mgreast@system.internal",
            FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
        val permEx = planRemote.fetchMonthlyPlans().exceptionOrNull()
        assertTrue(permEx is PlanRemotePermissionException)
        assertFalse(permEx!!.message!!.contains("secret_id"))
        assertFalse(permEx.message!!.contains("system.internal"))
        gateway.listPlansError = null

        // UNAVAILABLE & FirebaseNetworkException -> PlanRemoteNetworkException
        gateway.listAssignmentsError = FirebaseFirestoreException("UNAVAILABLE", FirebaseFirestoreException.Code.UNAVAILABLE)
        assertTrue(assignmentRemote.fetchAssignments().exceptionOrNull() is PlanRemoteNetworkException)
        gateway.listAssignmentsError = FirebaseNetworkException("No network")
        assertTrue(assignmentRemote.fetchAssignments().exceptionOrNull() is PlanRemoteNetworkException)
        gateway.listAssignmentsError = null

        // ABORTED transaction -> PlanRemoteConflictException
        seedExistingPlan("plan_tx_err", "admin_east", "supeast1")
        gateway.transactionError = FirebaseFirestoreException("ABORTED", FirebaseFirestoreException.Code.ABORTED)
        assertTrue(
            planRemote.changeMonthlyPlanStatus("plan_tx_err", "admin_east", MonthlyPlanStatus.IN_PROGRESS, expectedVersion = 1)
                .exceptionOrNull() is PlanRemoteConflictException
        )
        gateway.transactionError = null

        // CancellationException must NEVER be swallowed
        gateway.listHistoryError = CancellationException("Coroutine cancelled")
        var cancelledThrown = false
        try {
            historyRemote.fetchPlanHistory()
        } catch (_: CancellationException) {
            cancelledThrown = true
        }
        assertTrue(cancelledThrown)
    }

    @Test
    fun batch2_invalidMonthYearAndPlanUpdateCollision_areRejected() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        val badMonths = listOf(0, 13, -2)
        for (badMonth in badMonths) {
            val badPlan = MonthlyPlan("p_bad_m_$badMonth", badMonth, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "mgreast", 10L, 10L)
            val ex = planRemote.createMonthlyPlan(badPlan).exceptionOrNull() as? PlanRemoteValidationException
            assertNotNull(ex)
            assertTrue(PlanValidationError.INVALID_MONTH in ex!!.validationErrors)
        }

        val badYears = listOf(2023, 2101)
        for (badYear in badYears) {
            val badPlan = MonthlyPlan("p_bad_y_$badYear", 5, badYear, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "mgreast", 10L, 10L)
            val ex = planRemote.createMonthlyPlan(badPlan).exceptionOrNull() as? PlanRemoteValidationException
            assertNotNull(ex)
            assertTrue(PlanValidationError.INVALID_YEAR in ex!!.validationErrors)
        }

        // Update cannot move month/year to collide with another active plan for same supervisor
        seedExistingPlan("plan_oct", "admin_east", "supeast1", month = 10, year = 2026, status = MonthlyPlanStatus.APPROVED)
        seedExistingPlan("plan_nov", "admin_east", "supeast1", month = 11, year = 2026, status = MonthlyPlanStatus.DRAFT)
        val collidingUpdate = planRemote.updateMonthlyPlan(
            plan = MonthlyPlan("plan_nov", 10, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "mgreast", 10L, 20L),
            expectedVersion = 1
        )
        assertTrue(collidingUpdate.exceptionOrNull() is PlanRemoteConflictException)
    }

    @Test
    fun batch2_adminNotesUpdateInChangeStatus_distinguishesClearUnchangedAndSetWithoutDataLoss() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan(
            planId = "plan_notes_1",
            adminId = "admin_east",
            supervisorId = "supeast1",
            month = 7,
            year = 2026,
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = "ملاحظة أولية"
        )

        // 1. Unchanged keeps existing notes
        val step1 = planRemote.changeMonthlyPlanStatus(
            planId = "plan_notes_1",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.PENDING_APPROVAL,
            expectedVersion = 1,
            adminNotes = null,
            adminNotesUpdate = AdminNotesUpdate.Unchanged,
            historyId = "h_notes_1"
        ).getOrThrow()
        assertEquals("ملاحظة أولية", step1.adminNotes)
        assertEquals("ملاحظة أولية", gateway.plans["plan_notes_1"]?.adminNotesRaw)

        // 2. Clear removes adminNotes via FieldValue.delete() and preserves rest of record
        val step2 = planRemote.changeMonthlyPlanStatus(
            planId = "plan_notes_1",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 2,
            adminNotes = null,
            adminNotesUpdate = AdminNotesUpdate.Clear,
            historyId = "h_notes_2"
        ).getOrThrow()
        assertNull(step2.adminNotes)
        assertEquals(FieldValue.delete(), gateway.capturedPlanPayloads.last()["adminNotes"])
        val docAfterClear = gateway.plans["plan_notes_1"]!!
        assertFalse(docAfterClear.hasAdminNotesField)
        assertNull(docAfterClear.adminNotesRaw)
        assertEquals(7, (docAfterClear.monthRaw as Number).toInt())
        assertEquals(2026, (docAfterClear.yearRaw as Number).toInt())
        assertEquals("supeast1", docAfterClear.supervisorId)
        assertEquals("mgreast", docAfterClear.createdBy)

        // 3. Set writes trimmed notes
        val step3 = planRemote.changeMonthlyPlanStatus(
            planId = "plan_notes_1",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.IN_PROGRESS,
            expectedVersion = 3,
            adminNotesUpdate = AdminNotesUpdate.Set("  ملاحظة محدثة  "),
            historyId = "h_notes_3"
        ).getOrThrow()
        assertEquals("ملاحظة محدثة", step3.adminNotes)
        assertEquals("ملاحظة محدثة", gateway.plans["plan_notes_1"]?.adminNotesRaw)
    }

    @Test
    fun batch2_sameDayAssignmentDuplicatesBlockedAcrossActivePlans_whilePermittedCasesSucceed() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_oct", "admin_east", "supeast1", month = 10, year = 2026, status = MonthlyPlanStatus.APPROVED)
        seedExistingPlan("plan_oct_b", "admin_east", "supeast1", month = 11, year = 2026, status = MonthlyPlanStatus.APPROVED)
        seedExistingPlan("plan_cancelled", "admin_east", "supeast1", month = 9, year = 2026, status = MonthlyPlanStatus.CANCELLED)

        val dayMorningUtc = utcMillis(2026, 10, 15, 2, 0)
        val dayNightUtc = utcMillis(2026, 10, 15, 22, 30)
        val nextDayUtc = utcMillis(2026, 10, 16, 12, 0)

        // Seed assignment in CANCELLED plan and EXEMPTED assignment on same day & school (both permitted to coexist)
        seedExistingAssignment("as_cancelled", "plan_cancelled", "admin_east", "supeast1", "sch_east_1", targetDate = dayMorningUtc, status = PlanAssignmentStatus.UPCOMING)
        seedExistingAssignment("as_exempted", "plan_oct", "admin_east", "supeast1", "sch_east_1", targetDate = dayMorningUtc, status = PlanAssignmentStatus.EXEMPTED)

        // First active UPCOMING assignment on 2026/10/15 for sch_east_1 MUST succeed
        val primary = PlanAssignment("as_primary", "plan_oct", "admin_east", "supeast1", "sch_east_1", dayMorningUtc, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        assertTrue(assignmentRemote.createAssignment(primary, historyId = "h_as_p1").isSuccess)

        // Conflicting same calendar day at different hour (22:30 UTC) in same plan -> blocked
        val samePlanDup = PlanAssignment("as_dup_same_plan", "plan_oct", "admin_east", "supeast1", "sch_east_1", dayNightUtc, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        assertTrue(assignmentRemote.createAssignment(samePlanDup, historyId = "h_as_d1").exceptionOrNull() is PlanRemoteConflictException)

        // Conflicting same calendar day for same supervisor & school across a DIFFERENT active plan -> blocked
        val crossPlanDup = PlanAssignment("as_dup_cross_plan", "plan_oct_b", "admin_east", "supeast1", "sch_east_1", dayNightUtc, PlanAssignmentStatus.DUE_TODAY, 1, null, 100L)
        assertTrue(assignmentRemote.createAssignment(crossPlanDup, historyId = "h_as_d2").exceptionOrNull() is PlanRemoteConflictException)

        // Different school on same calendar day -> permitted
        val diffSchoolSameDay = PlanAssignment("as_diff_school", "plan_oct", "admin_east", "supeast1", "sch_east_2", dayNightUtc, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        assertTrue(assignmentRemote.createAssignment(diffSchoolSameDay, historyId = "h_as_ds").isSuccess)

        // New EXEMPTED assignment on same school & day -> permitted
        val newExempted = PlanAssignment("as_new_exempt", "plan_oct", "admin_east", "supeast1", "sch_east_1", dayNightUtc, PlanAssignmentStatus.EXEMPTED, 1, null, 100L)
        assertTrue(assignmentRemote.createAssignment(newExempted, historyId = "h_as_ex").isSuccess)

        // Updating self to another hour on same day -> permitted; updating sch_east_2 to sch_east_1 on same day -> blocked
        assertTrue(assignmentRemote.updateAssignment(primary.copy(targetDate = dayNightUtc), expectedVersion = 1, historyId = "h_as_upd_self").isSuccess)
        val conflictingMove = assignmentRemote.updateAssignment(
            diffSchoolSameDay.copy(schoolId = "sch_east_1", targetDate = dayMorningUtc),
            expectedVersion = 1,
            historyId = "h_as_upd_conflict"
        )
        assertTrue(conflictingMove.exceptionOrNull() is PlanRemoteConflictException)

        // Moving to next calendar day for same school -> permitted
        assertTrue(
            assignmentRemote.updateAssignment(
                diffSchoolSameDay.copy(schoolId = "sch_east_1", targetDate = nextDayUtc),
                expectedVersion = 1,
                historyId = "h_as_upd_nextday"
            ).isSuccess
        )
    }

    @Test
    fun batch2_concurrentSameDayAssignmentCreations_onlyOneSucceedsUnderRaceCondition() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_race_a", "admin_east", "supeast1", month = 10, year = 2026, status = MonthlyPlanStatus.APPROVED)
        seedExistingPlan("plan_race_b", "admin_east", "supeast1", month = 11, year = 2026, status = MonthlyPlanStatus.APPROVED)

        val remoteA = PlanAssignmentRemoteDataSource(gateway, authSessionProvider)
        val remoteB = PlanAssignmentRemoteDataSource(gateway, authSessionProvider)
        gateway.preCommitHook = { delay(25) }

        val dateMorning = utcMillis(2026, 10, 20, 7, 0)
        val dateEvening = utcMillis(2026, 10, 20, 20, 0)

        val a1 = PlanAssignment("as_race_1", "plan_race_a", "admin_east", "supeast1", "sch_east_1", dateMorning, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        val a2 = PlanAssignment("as_race_2", "plan_race_b", "admin_east", "supeast1", "sch_east_1", dateEvening, PlanAssignmentStatus.UPCOMING, 1, null, 100L)

        val (res1, res2) = coroutineScope {
            val d1 = async(Dispatchers.Default) { remoteA.createAssignment(a1, historyId = "h_race_1") }
            val d2 = async(Dispatchers.Default) { remoteB.createAssignment(a2, historyId = "h_race_2") }
            d1.await() to d2.await()
        }

        val results = listOf(res1, res2)
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.exceptionOrNull() is PlanRemoteConflictException })
        assertEquals(1, gateway.assignments.size)
    }

    @Test
    fun phase4_batch2_twoIndependentDevicesRacingViaBarrier_enforcesDeterministicAssignmentAndPlanLocks() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_dev_a", "admin_east", "supeast1", month = 10, year = 2026, status = MonthlyPlanStatus.APPROVED)
        seedExistingPlan("plan_dev_b", "admin_east", "supeast1", month = 11, year = 2026, status = MonthlyPlanStatus.APPROVED)

        val device1AssignmentRemote = PlanAssignmentRemoteDataSource(gateway, authSessionProvider)
        val device2AssignmentRemote = PlanAssignmentRemoteDataSource(gateway, authSessionProvider)

        var arrived = 0
        val barrier = CompletableDeferred<Unit>()
        gateway.preCommitHook = {
            val count = synchronized(gateway) {
                arrived += 1
                arrived
            }
            if (count == 2) {
                barrier.complete(Unit)
            } else if (count < 2) {
                barrier.await()
            }
        }

        val morningCairo = utcMillis(2026, 10, 25, 0, 30)
        val eveningCairo = utcMillis(2026, 10, 25, 23, 30)
        val dev1Asg = PlanAssignment("as_dev_1", "plan_dev_a", "admin_east", "supeast1", "sch_east_1", morningCairo, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        val dev2Asg = PlanAssignment("as_dev_2", "plan_dev_b", "admin_east", "supeast1", "sch_east_1", eveningCairo, PlanAssignmentStatus.UPCOMING, 1, null, 100L)

        val (res1, res2) = coroutineScope {
            val d1 = async(Dispatchers.Default) { device1AssignmentRemote.createAssignment(dev1Asg, historyId = "h_dev_1") }
            val d2 = async(Dispatchers.Default) { device2AssignmentRemote.createAssignment(dev2Asg, historyId = "h_dev_2") }
            d1.await() to d2.await()
        }

        val results = listOf(res1, res2)
        assertEquals(1, results.count { it.isSuccess })
        assertEquals(1, results.count { it.exceptionOrNull() is PlanRemoteConflictException })
        assertEquals(1, gateway.assignments.size)

        val expectedLockId = com.example.data.remote.PlanFirestoreSupport.getAssignmentLockId(
            administrationId = "admin_east",
            supervisorId = "supeast1",
            schoolId = "sch_east_1",
            targetDateMillis = morningCairo
        )
        val lockDoc = gateway.assignmentLocks[expectedLockId]
        assertNotNull(lockDoc)
        assertEquals(true, lockDoc!!.active)
        assertEquals("2026-10-25", lockDoc.dayKey)

        // Independent 2-device barrier race for MonthlyPlan creation
        val device1PlanRemote = MonthlyPlanRemoteDataSource(gateway, authSessionProvider)
        val device2PlanRemote = MonthlyPlanRemoteDataSource(gateway, authSessionProvider)
        var planArrived = 0
        val planBarrier = CompletableDeferred<Unit>()
        gateway.preCommitHook = {
            val count = synchronized(gateway) {
                planArrived += 1
                planArrived
            }
            if (count == 2) {
                planBarrier.complete(Unit)
            } else if (count < 2) {
                planBarrier.await()
            }
        }

        val p1 = MonthlyPlan("p_race_1", 12, 2026, "admin_east", "supeast2", MonthlyPlanStatus.DRAFT, 1, null, "mgreast", 10L, 10L)
        val p2 = MonthlyPlan("p_race_2", 12, 2026, "admin_east", "supeast2", MonthlyPlanStatus.APPROVED, 1, null, "mgreast", 10L, 10L)

        val (pRes1, pRes2) = coroutineScope {
            val j1 = async(Dispatchers.Default) { device1PlanRemote.createMonthlyPlan(p1, historyId = "hp_dev_1") }
            val j2 = async(Dispatchers.Default) { device2PlanRemote.createMonthlyPlan(p2, historyId = "hp_dev_2") }
            j1.await() to j2.await()
        }
        assertEquals(1, listOf(pRes1, pRes2).count { it.isSuccess })
        assertEquals(1, listOf(pRes1, pRes2).count { it.exceptionOrNull() is PlanRemoteConflictException })
        val expectedPlanLockId = com.example.data.remote.PlanFirestoreSupport.getMonthlyPlanLockId("admin_east", "supeast2", 2026, 12)
        assertEquals(true, gateway.monthlyPlanLocks[expectedPlanLockId]?.active)
    }

    @Test
    fun phase4_batch2_lockReleaseLifecycle_exemptedMovedSchoolDayAndCancelledPlanPermitNewCreation() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_lock_life", "admin_east", "supeast1", month = 6, year = 2026, status = MonthlyPlanStatus.APPROVED)

        val day1 = utcMillis(2026, 6, 10, 10, 0)
        val day2 = utcMillis(2026, 6, 11, 10, 0)
        val a1 = PlanAssignment("as_life_1", "plan_lock_life", "admin_east", "supeast1", "sch_east_1", day1, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(a1, historyId = "h_l1").isSuccess)

        val day1Sch1Lock = com.example.data.remote.PlanFirestoreSupport.getAssignmentLockId("admin_east", "supeast1", "sch_east_1", day1)
        val day2Sch1Lock = com.example.data.remote.PlanFirestoreSupport.getAssignmentLockId("admin_east", "supeast1", "sch_east_1", day2)
        val day1Sch2Lock = com.example.data.remote.PlanFirestoreSupport.getAssignmentLockId("admin_east", "supeast1", "sch_east_2", day1)
        assertEquals(true, gateway.assignmentLocks[day1Sch1Lock]?.active)

        // Move a1 to day2 -> old day1 lock released, day2 lock claimed
        val movedToDay2 = assignmentRemote.updateAssignment(a1.copy(targetDate = day2), expectedVersion = 1, historyId = "h_l2").getOrThrow()
        assertEquals(false, gateway.assignmentLocks[day1Sch1Lock]?.active)
        assertEquals(true, gateway.assignmentLocks[day2Sch1Lock]?.active)

        // Move a1 to sch_east_2 on day1 -> day2 lock released, day1/sch_east_2 lock claimed
        val movedToSch2 = assignmentRemote.updateAssignment(movedToDay2.copy(schoolId = "sch_east_2", targetDate = day1), expectedVersion = 2, historyId = "h_l3").getOrThrow()
        assertEquals(false, gateway.assignmentLocks[day2Sch1Lock]?.active)
        assertEquals(true, gateway.assignmentLocks[day1Sch2Lock]?.active)

        // Exempt a1 -> lock released (active = false), allowing new active assignment for sch_east_2 on day1
        assignmentRemote.updateAssignment(movedToSch2.copy(status = PlanAssignmentStatus.EXEMPTED), expectedVersion = 3, historyId = "h_l4").getOrThrow()
        assertEquals(false, gateway.assignmentLocks[day1Sch2Lock]?.active)

        val replacement = PlanAssignment("as_life_2", "plan_lock_life", "admin_east", "supeast1", "sch_east_2", day1, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        assertTrue(assignmentRemote.createAssignment(replacement, historyId = "h_l5").isSuccess)
        assertEquals(true, gateway.assignmentLocks[day1Sch2Lock]?.active)

        // Cancel monthly plan -> monthly plan lock released allowing replacement plan for June 2026
        val juniPlan = MonthlyPlan("plan_june_c", 7, 2026, "admin_east", "supeast2", MonthlyPlanStatus.DRAFT, 1, null, "mgreast", 10L, 10L)
        assertTrue(planRemote.createMonthlyPlan(juniPlan, historyId = "hp_c1").isSuccess)
        val juneLockId = com.example.data.remote.PlanFirestoreSupport.getMonthlyPlanLockId("admin_east", "supeast2", 2026, 7)
        assertEquals(true, gateway.monthlyPlanLocks[juneLockId]?.active)

        planRemote.changeMonthlyPlanStatus("plan_june_c", "admin_east", MonthlyPlanStatus.CANCELLED, expectedVersion = 1, historyId = "hp_c2").getOrThrow()
        assertEquals(false, gateway.monthlyPlanLocks[juneLockId]?.active)

        val julyReplacement = juniPlan.copy(planId = "plan_june_new")
        assertTrue(planRemote.createMonthlyPlan(julyReplacement, historyId = "hp_c3").isSuccess)
        assertEquals(true, gateway.monthlyPlanLocks[juneLockId]?.active)
    }

    @Test
    fun phase4_batch2_adminNotesUnchangedWithEmptyString_preservesNotesAndReturnsUpdatedServerTimestamp() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan(
            planId = "plan_notes_empty_arg",
            adminId = "admin_east",
            supervisorId = "supeast1",
            month = 8,
            year = 2026,
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = "ملاحظة أصلية محفوظة"
        )
        val initialUpdatedAt = gateway.plans["plan_notes_empty_arg"]!!.rawUpdatedAt!!
        val initialMillis = com.example.data.remote.PlanFirestoreSupport.coerceTimestampMillis(initialUpdatedAt)!!

        // Passing adminNotes = "" with AdminNotesUpdate.Unchanged MUST preserve existing notes and NOT touch other fields
        val updated = planRemote.changeMonthlyPlanStatus(
            planId = "plan_notes_empty_arg",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1,
            adminNotes = "",
            adminNotesUpdate = AdminNotesUpdate.Unchanged,
            historyId = "h_unchanged_empty"
        ).getOrThrow()

        assertEquals("ملاحظة أصلية محفوظة", updated.adminNotes)
        assertEquals("ملاحظة أصلية محفوظة", gateway.plans["plan_notes_empty_arg"]!!.adminNotesRaw)
        assertTrue("Returned updatedAt must reflect committed server timestamp", updated.updatedAt!! > initialMillis)
        assertFalse(gateway.capturedPlanPayloads.last().containsKey("adminNotes"))
    }

    @Test
    fun storedEmployeeIds_uppercaseRejectedWithClearValidationError_whileLowercaseAccepted() = runBlocking {
        signInAs("mgreast", "uid_mgreast")

        val validDoc = RawMonthlyPlanDocument(
            documentId = "plan_case_ok",
            planId = "plan_case_ok",
            monthRaw = 6L,
            yearRaw = 2026L,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.DRAFT,
            versionRaw = 1L,
            hasAdminNotesField = false,
            adminNotesRaw = null,
            createdBy = "mgreast",
            rawCreatedAt = tsBase,
            rawUpdatedAt = tsBase
        )
        val validPlan = com.example.data.remote.PlanFirestoreSupport.validateAndMapMonthlyPlan(validDoc).getOrThrow()
        assertEquals("supeast1", validPlan.supervisorId)
        assertEquals("mgreast", validPlan.createdBy)
        assertNotNull(com.example.data.remote.PlanFirestoreSupport.mapDocumentToMonthlyPlan(validDoc))

        val uppercaseSupervisorDoc = validDoc.copy(
            documentId = "plan_upper_sup",
            planId = "plan_upper_sup",
            supervisorId = "SupEast1"
        )
        assertNull(com.example.data.remote.PlanFirestoreSupport.mapDocumentToMonthlyPlan(uppercaseSupervisorDoc))
        val supErr = com.example.data.remote.PlanFirestoreSupport.validateAndMapMonthlyPlan(uppercaseSupervisorDoc)
            .exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(supErr)
        assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), supErr!!.validationErrors)
        assertTrue(supErr.message!!.contains("supervisorId"))

        val uppercaseCreatorDoc = validDoc.copy(
            documentId = "plan_upper_creator",
            planId = "plan_upper_creator",
            createdBy = "MgrEast"
        )
        assertNull(com.example.data.remote.PlanFirestoreSupport.mapDocumentToMonthlyPlan(uppercaseCreatorDoc))
        val creatorErr = com.example.data.remote.PlanFirestoreSupport.validateAndMapMonthlyPlan(uppercaseCreatorDoc)
            .exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(creatorErr)
        assertEquals(listOf(PlanValidationError.INVALID_CREATED_BY), creatorErr!!.validationErrors)
        assertTrue(creatorErr.message!!.contains("createdBy"))

        val paddedSupervisorDoc = validDoc.copy(
            documentId = "plan_padded_sup",
            planId = "plan_padded_sup",
            supervisorId = " supeast1 "
        )
        assertNull(com.example.data.remote.PlanFirestoreSupport.mapDocumentToMonthlyPlan(paddedSupervisorDoc))

        // PlanAssignment also refuses to silently lowercase supervisorId
        val validAssignmentDoc = RawPlanAssignmentDocument(
            documentId = "as_case_ok",
            assignmentId = "as_case_ok",
            planId = "plan_case_ok",
            administrationId = "admin_east",
            supervisorId = "supeast1",
            schoolId = "sch_east_1",
            targetDateRaw = 1_781_000_000_000L,
            status = PlanAssignmentStatus.UPCOMING,
            versionRaw = 1L,
            hasCompletedVisitIdField = false,
            completedVisitIdRaw = null,
            rawUpdatedAt = tsBase
        )
        assertNotNull(com.example.data.remote.PlanFirestoreSupport.mapDocumentToPlanAssignment(validAssignmentDoc))
        assertNull(
            com.example.data.remote.PlanFirestoreSupport.mapDocumentToPlanAssignment(
                validAssignmentDoc.copy(supervisorId = "SupEast1")
            )
        )

        // changeMonthlyPlanStatus surfaces the specific validation error instead of silently correcting
        gateway.plans["plan_upper_sup"] = uppercaseSupervisorDoc
        val changeSupRes = planRemote.changeMonthlyPlanStatus(
            planId = "plan_upper_sup",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1
        )
        val changeSupErr = changeSupRes.exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(changeSupErr)
        assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), changeSupErr!!.validationErrors)

        gateway.plans["plan_upper_creator"] = uppercaseCreatorDoc
        val changeCreatorRes = planRemote.changeMonthlyPlanStatus(
            planId = "plan_upper_creator",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1
        )
        val changeCreatorErr = changeCreatorRes.exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(changeCreatorErr)
        assertEquals(listOf(PlanValidationError.INVALID_CREATED_BY), changeCreatorErr!!.validationErrors)
    }

    @Test
    fun mapSanitizedException_distinguishesPermissionDeniedFromUnauthenticated() {
        val deniedEx = FirebaseFirestoreException(
            "Missing or insufficient permissions.",
            FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
        val unauthEx = FirebaseFirestoreException(
            "Request is missing valid authentication credentials.",
            FirebaseFirestoreException.Code.UNAUTHENTICATED
        )

        val mappedDenied = com.example.data.remote.PlanFirestoreSupport.mapSanitizedException(deniedEx, "الخطة الشهرية")
        val mappedUnauth = com.example.data.remote.PlanFirestoreSupport.mapSanitizedException(unauthEx, "الخطة الشهرية")

        assertTrue(mappedDenied is PlanRemotePermissionException)
        assertTrue(mappedUnauth is PlanRemotePermissionException)
        assertFalse(
            "PERMISSION_DENIED must not report session expiration: ${mappedDenied.message}",
            mappedDenied.message!!.contains("انتهت صلاحية")
        )
        assertTrue(
            "UNAUTHENTICATED must clearly report session expiration: ${mappedUnauth.message}",
            mappedUnauth.message!!.contains("انتهت صلاحية جلسة")
        )
        assertTrue(mappedDenied.message != mappedUnauth.message)
    }

    @Test
    fun changeMonthlyPlanStatus_skipsPlanHistoryReadWhenHistoryIdIsGenerated_andReadsWhenExplicit() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_hist_skip", "admin_east", "supeast1", month = 6, year = 2026, status = MonthlyPlanStatus.DRAFT, version = 1)

        // Newly generated historyId (null or blank) -> MUST NOT call tx.getPlanHistory
        gateway.txHistoryReadIds.clear()
        val res1 = planRemote.changeMonthlyPlanStatus(
            planId = "plan_hist_skip",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.PENDING_APPROVAL,
            expectedVersion = 1,
            historyId = null
        )
        assertTrue(res1.isSuccess)
        assertTrue(
            "Expected no tx.getPlanHistory read for generated historyId, got ${gateway.txHistoryReadIds}",
            gateway.txHistoryReadIds.isEmpty()
        )
        assertEquals(1, gateway.histories.size)

        gateway.txHistoryReadIds.clear()
        val res2 = planRemote.changeMonthlyPlanStatus(
            planId = "plan_hist_skip",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 2,
            historyId = "   "
        )
        assertTrue(res2.isSuccess)
        assertTrue(gateway.txHistoryReadIds.isEmpty())
        assertEquals(2, gateway.histories.size)

        // Explicit historyId -> MUST read tx.getPlanHistory and reject duplicate
        gateway.txHistoryReadIds.clear()
        val res3 = planRemote.changeMonthlyPlanStatus(
            planId = "plan_hist_skip",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.IN_PROGRESS,
            expectedVersion = 3,
            historyId = "hist_explicit_dup"
        )
        assertTrue(res3.isSuccess)
        assertEquals(listOf("hist_explicit_dup"), gateway.txHistoryReadIds)

        gateway.txHistoryReadIds.clear()
        val res4 = planRemote.changeMonthlyPlanStatus(
            planId = "plan_hist_skip",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.COMPLETED,
            expectedVersion = 4,
            historyId = "hist_explicit_dup"
        )
        assertTrue(res4.exceptionOrNull() is PlanRemoteConflictException)
        assertEquals(listOf("hist_explicit_dup"), gateway.txHistoryReadIds)
    }

    @Test
    fun changeMonthlyPlanStatus_logsActualFailingOperationAndCollection() = runBlocking {
        org.robolectric.shadows.ShadowLog.clear()
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_step_log", "admin_east", "supeast1", month = 9, year = 2026, status = MonthlyPlanStatus.DRAFT, version = 1)
        val denied = FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)

        fun lastDiagnostic(): org.json.JSONObject {
            val entry = org.robolectric.shadows.ShadowLog.getLogsForTag("FirestoreError").last()
            val jsonPart = entry.msg.substringAfter("Firestore Diagnostic Log: ")
            return org.json.JSONObject(jsonPart)
        }

        // 1. Failing caller verification read -> GET users
        gateway.callerProfileError = denied
        planRemote.changeMonthlyPlanStatus("plan_step_log", "admin_east", MonthlyPlanStatus.APPROVED, expectedVersion = 1)
        assertEquals("get", lastDiagnostic().getString("operationType"))
        assertEquals("users", lastDiagnostic().getString("collection"))
        gateway.callerProfileError = null

        // 2. Failing explicit history read -> GET plan_history
        gateway.txGetHistoryError = denied
        planRemote.changeMonthlyPlanStatus("plan_step_log", "admin_east", MonthlyPlanStatus.APPROVED, expectedVersion = 1, historyId = "hist_fail_get")
        assertEquals("get", lastDiagnostic().getString("operationType"))
        assertEquals("plan_history", lastDiagnostic().getString("collection"))
        gateway.txGetHistoryError = null

        // 3. Failing lock read on CANCELLED -> GET monthly_plan_locks
        gateway.txGetMonthlyPlanLockError = denied
        planRemote.changeMonthlyPlanStatus("plan_step_log", "admin_east", MonthlyPlanStatus.CANCELLED, expectedVersion = 1)
        assertEquals("get", lastDiagnostic().getString("operationType"))
        assertEquals("monthly_plan_locks", lastDiagnostic().getString("collection"))
        gateway.txGetMonthlyPlanLockError = null

        // 4. Failing administration read -> GET administrations
        gateway.txGetAdminError = denied
        planRemote.changeMonthlyPlanStatus("plan_step_log", "admin_east", MonthlyPlanStatus.APPROVED, expectedVersion = 1)
        assertEquals("get", lastDiagnostic().getString("operationType"))
        assertEquals("administrations", lastDiagnostic().getString("collection"))
        gateway.txGetAdminError = null

        // 5. Failing supervisor read -> GET users
        gateway.txGetUserError = denied
        planRemote.changeMonthlyPlanStatus("plan_step_log", "admin_east", MonthlyPlanStatus.APPROVED, expectedVersion = 1)
        assertEquals("get", lastDiagnostic().getString("operationType"))
        assertEquals("users", lastDiagnostic().getString("collection"))
        gateway.txGetUserError = null

        // 6. Failing plan update write -> UPDATE monthly_plans
        gateway.txUpdatePlanError = denied
        planRemote.changeMonthlyPlanStatus("plan_step_log", "admin_east", MonthlyPlanStatus.APPROVED, expectedVersion = 1)
        assertEquals("update", lastDiagnostic().getString("operationType"))
        assertEquals("monthly_plans", lastDiagnostic().getString("collection"))
        gateway.txUpdatePlanError = null

        // 7. Failing lock release write on cancel -> UPDATE monthly_plan_locks
        gateway.txSetMonthlyPlanLockError = denied
        planRemote.changeMonthlyPlanStatus("plan_step_log", "admin_east", MonthlyPlanStatus.CANCELLED, expectedVersion = 1)
        assertEquals("update", lastDiagnostic().getString("operationType"))
        assertEquals("monthly_plan_locks", lastDiagnostic().getString("collection"))
        gateway.txSetMonthlyPlanLockError = null

        // 8. Failing history create write -> CREATE plan_history
        gateway.txSetHistoryError = denied
        planRemote.changeMonthlyPlanStatus("plan_step_log", "admin_east", MonthlyPlanStatus.APPROVED, expectedVersion = 1)
        assertEquals("create", lastDiagnostic().getString("operationType"))
        assertEquals("plan_history", lastDiagnostic().getString("collection"))
        gateway.txSetHistoryError = null
    }

    @Test
    fun changeMonthlyPlanStatus_skipsMonthlyPlanLockReadForNonCancel_andReadsOnCancel() = runBlocking {
        signInAs("mgreast", "uid_mgreast")
        seedExistingPlan("plan_lock_skip", "admin_east", "supeast1", month = 10, year = 2026, status = MonthlyPlanStatus.DRAFT, version = 1)
        val expectedLockId = com.example.data.remote.PlanFirestoreSupport.getMonthlyPlanLockId("admin_east", "supeast1", 2026, 10)

        // Non-cancel transition skips lock read even if lock read would throw PERMISSION_DENIED
        gateway.txMonthlyPlanLockReadIds.clear()
        gateway.txGetMonthlyPlanLockError = FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val approveRes = planRemote.changeMonthlyPlanStatus(
            planId = "plan_lock_skip",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1
        )
        assertTrue(approveRes.isSuccess)
        assertTrue(gateway.txMonthlyPlanLockReadIds.isEmpty())
        gateway.txGetMonthlyPlanLockError = null

        // Cancel transition still reads and releases the lock atomically
        gateway.txMonthlyPlanLockReadIds.clear()
        val cancelRes = planRemote.changeMonthlyPlanStatus(
            planId = "plan_lock_skip",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.CANCELLED,
            expectedVersion = 2
        )
        assertTrue(cancelRes.isSuccess)
        assertEquals(listOf(expectedLockId), gateway.txMonthlyPlanLockReadIds)
        assertEquals(false, gateway.monthlyPlanLocks[expectedLockId]?.active)
    }

    @Test
    fun generalSupervisor_fetchAssignments_queriesPerActiveAdminWithPlanAndSupervisor_deduplicates_andExcludesOthers() = runBlocking {
        seedUser("gsup01", "uid_gsup01", "موجه عام 1", UserRole.GENERAL_SUPERVISOR, OrgConstants.MINYA_AZHARI_ZONE_ID)
        seedUser("gsup02", "uid_gsup02", "موجه عام 2", UserRole.GENERAL_SUPERVISOR, OrgConstants.MINYA_AZHARI_ZONE_ID)
        signInAs("gsup01", "uid_gsup01")

        // Zone plans for gsup01 and gsup02
        seedExistingPlan("plan_zone_1", OrgConstants.MINYA_AZHARI_ZONE_ID, "gsup01", month = 11, year = 2026)
        seedExistingPlan("plan_zone_2", OrgConstants.MINYA_AZHARI_ZONE_ID, "gsup01", month = 12, year = 2026)
        seedExistingPlan("plan_zone_other", OrgConstants.MINYA_AZHARI_ZONE_ID, "gsup02", month = 12, year = 2026)

        // Assignments across two active educational administrations + another supervisor's assignment
        seedExistingAssignment("asg_gs_east", "plan_zone_1", "admin_east", "gsup01", "sch_east_1", targetDate = 1_790_000_000_000L)
        seedExistingAssignment("asg_gs_west", "plan_zone_2", "admin_west", "gsup01", "sch_west_1", targetDate = 1_790_100_000_000L)
        seedExistingAssignment("asg_other_gs", "plan_zone_other", "admin_east", "gsup02", "sch_east_1", targetDate = 1_790_200_000_000L)
        seedExistingAssignment("asg_other_sup", "plan_zone_1", "admin_east", "supeast1", "sch_east_2", targetDate = 1_790_300_000_000L)

        // Also seed a duplicate doc with identical assignmentId under a different documentId
        gateway.assignments["asg_gs_east_dup"] = gateway.assignments["asg_gs_east"]!!.copy(documentId = "asg_gs_east_dup")

        val adminGateway = object : AdministrationFirestoreGateway {
            override suspend fun listAdministrations(): List<RawAdministrationDocument> = listActiveAdministrations()
            override suspend fun listActiveAdministrations(): List<RawAdministrationDocument> = listOf(
                RawAdministrationDocument("admin_east", "admin_east", "إدارة شرق", "م", "", true),
                RawAdministrationDocument("admin_west", "admin_west", "إدارة غرب", "م", "", true),
                RawAdministrationDocument("admin_disabled", "admin_disabled", "إدارة معطلة", "م", "", false),
                RawAdministrationDocument("ALL", "ALL", "الكل", "م", "", true),
                RawAdministrationDocument(
                    OrgConstants.MINYA_AZHARI_ZONE_ID,
                    OrgConstants.MINYA_AZHARI_ZONE_ID,
                    OrgConstants.MINYA_AZHARI_ZONE_NAME,
                    "م",
                    "",
                    true
                )
            )
            override suspend fun getAdministration(administrationId: String): RawAdministrationDocument? = null
            override suspend fun createAdministration(administrationId: String, data: Map<String, Any>) {}
            override suspend fun updateAdministration(administrationId: String, data: Map<String, Any>) {}
        }
        val userDir = object : UserDirectoryRemoteSource {
            override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                Result.success(gateway.getCallerProfileDocument(employeeId))
            override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                Result.success(emptyList())
        }
        val adminRemote = AdministrationRemoteDataSource(adminGateway, authSessionProvider, userDir)
        val gsAssignmentRemote = PlanAssignmentRemoteDataSource(gateway, authSessionProvider, adminRemote)

        // A, B, C, D, G with null administrationIdFilter and null planIdFilter
        gateway.recordedQueries.clear()
        val fetched = gsAssignmentRemote.fetchAssignments(
            planIdFilter = null,
            administrationIdFilter = null,
            supervisorIdFilter = null
        ).getOrThrow()

        assertEquals(listOf("asg_gs_east", "asg_gs_west"), fetched.map { it.assignmentId })
        assertEquals("admin_east", fetched.first { it.assignmentId == "asg_gs_east" }.administrationId)
        assertEquals("admin_west", fetched.first { it.assignmentId == "asg_gs_west" }.administrationId)

        val assignmentQueries = gateway.recordedQueries.filter { it.collection == "plan_assignments" }
        assertTrue(assignmentQueries.isNotEmpty())
        assertTrue(
            "Every GENERAL_SUPERVISOR assignment query must include planId, administrationId, and supervisorId",
            assignmentQueries.all {
                !it.planId.isNullOrBlank() &&
                    !it.administrationId.isNullOrBlank() &&
                    it.supervisorId == "gsup01"
            }
        )
        assertTrue(
            "No unscoped or excluded admin queries allowed",
            assignmentQueries.none {
                it.administrationId == null ||
                    it.administrationId == "ALL" ||
                    it.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID ||
                    it.administrationId == "admin_disabled"
            }
        )

        // Same behavior when administrationIdFilter == "ALL" and explicit planIdFilter
        gateway.recordedQueries.clear()
        val fetchedAllFilter = gsAssignmentRemote.fetchAssignments(
            planIdFilter = "plan_zone_2",
            administrationIdFilter = "ALL"
        ).getOrThrow()
        assertEquals(listOf("asg_gs_west"), fetchedAllFilter.map { it.assignmentId })
        val filteredQueries = gateway.recordedQueries.filter { it.collection == "plan_assignments" }
        assertTrue(filteredQueries.all { it.planId == "plan_zone_2" && !it.administrationId.isNullOrBlank() && it.supervisorId == "gsup01" })

        // G: Even if gateway returns identical valid assignment documents multiple times across queries, result is deduplicated
        val duplicatingGateway = object : PlanFirestoreGateway by gateway {
            override suspend fun listPlanAssignmentDocuments(
                planId: String?,
                administrationId: String?,
                supervisorId: String?
            ): List<RawPlanAssignmentDocument> {
                val base = gateway.listPlanAssignmentDocuments(planId, administrationId, supervisorId)
                return base + base
            }
        }
        val dupAssignmentRemote = PlanAssignmentRemoteDataSource(duplicatingGateway, authSessionProvider, adminRemote)
        val deduplicated = dupAssignmentRemote.fetchAssignments().getOrThrow()
        assertEquals(listOf("asg_gs_east", "asg_gs_west"), deduplicated.map { it.assignmentId })

        // D: Explicitly requesting another supervisor's assignments is rejected
        assertTrue(gsAssignmentRemote.fetchAssignments(supervisorIdFilter = "gsup02").exceptionOrNull() is PlanRemotePermissionException)
    }

    @Test
    fun generalSupervisor_fetchAssignments_failsExplicitlyWhenAdministrationListFails_neverUnscoped() = runBlocking {
        seedUser("gsup01", "uid_gsup01", "موجه عام 1", UserRole.GENERAL_SUPERVISOR, OrgConstants.MINYA_AZHARI_ZONE_ID)
        signInAs("gsup01", "uid_gsup01")
        seedExistingPlan("plan_zone_1", OrgConstants.MINYA_AZHARI_ZONE_ID, "gsup01", month = 11, year = 2026)
        seedExistingAssignment("asg_gs_east", "plan_zone_1", "admin_east", "gsup01", "sch_east_1")

        var adminError: Throwable = FirebaseFirestoreException(
            "PERMISSION_DENIED: missing permission on administrations",
            FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
        val failingAdminGateway = object : AdministrationFirestoreGateway {
            override suspend fun listAdministrations(): List<RawAdministrationDocument> = throw adminError
            override suspend fun listActiveAdministrations(): List<RawAdministrationDocument> = throw adminError
            override suspend fun getAdministration(administrationId: String): RawAdministrationDocument? = null
            override suspend fun createAdministration(administrationId: String, data: Map<String, Any>) {}
            override suspend fun updateAdministration(administrationId: String, data: Map<String, Any>) {}
        }
        val userDir = object : UserDirectoryRemoteSource {
            override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                Result.success(gateway.getCallerProfileDocument(employeeId))
            override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                Result.success(emptyList())
        }
        val adminRemote = AdministrationRemoteDataSource(failingAdminGateway, authSessionProvider, userDir)
        val gsAssignmentRemote = PlanAssignmentRemoteDataSource(gateway, authSessionProvider, adminRemote)

        gateway.recordedQueries.clear()
        val permRes = gsAssignmentRemote.fetchAssignments()
        assertTrue(permRes.isFailure)
        assertTrue(permRes.exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(gateway.recordedQueries.none { it.collection == "plan_assignments" })

        adminError = FirebaseFirestoreException("UNAVAILABLE", FirebaseFirestoreException.Code.UNAVAILABLE)
        gateway.recordedQueries.clear()
        val netRes = gsAssignmentRemote.fetchAssignments()
        assertTrue(netRes.isFailure)
        assertTrue(netRes.exceptionOrNull() is PlanRemoteNetworkException)
        assertTrue(gateway.recordedQueries.none { it.collection == "plan_assignments" })
    }

    @Test
    fun supervisorAndAdministrationManager_fetchAssignments_queryBehaviorUnchanged() = runBlocking {
        seedExistingPlan("plan_e1", "admin_east", "supeast1")
        seedExistingPlan("plan_w1", "admin_west", "supwest1")
        seedExistingAssignment("as_e1", "plan_e1", "admin_east", "supeast1", "sch_east_1")
        seedExistingAssignment("as_e2", "plan_e1", "admin_east", "supeast2", "sch_east_2")
        seedExistingAssignment("as_w1", "plan_w1", "admin_west", "supwest1", "sch_west_1")

        // SUPERVISOR queries single own administration + own employeeId directly via gateway (no adminRemote required)
        signInAs("supeast1", "uid_supeast1")
        gateway.recordedQueries.clear()
        val supAssignments = assignmentRemote.fetchAssignments().getOrThrow()
        assertEquals(listOf("as_e1"), supAssignments.map { it.assignmentId })
        val supQueries = gateway.recordedQueries.filter { it.collection == "plan_assignments" }
        assertEquals(1, supQueries.size)
        assertEquals("admin_east", supQueries.single().administrationId)
        assertEquals("supeast1", supQueries.single().supervisorId)
        assertNull(supQueries.single().planId)

        // ADMINISTRATION_MANAGER queries single own administration without supervisor restriction
        signInAs("mgreast", "uid_mgreast")
        gateway.recordedQueries.clear()
        val mgrAssignments = assignmentRemote.fetchAssignments().getOrThrow()
        assertEquals(setOf("as_e1", "as_e2"), mgrAssignments.map { it.assignmentId }.toSet())
        val mgrQueries = gateway.recordedQueries.filter { it.collection == "plan_assignments" }
        assertEquals(1, mgrQueries.size)
        assertEquals("admin_east", mgrQueries.single().administrationId)
        assertNull(mgrQueries.single().supervisorId)
    }

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        return GregorianCalendar(PlanDateUtils.UTC_TIME_ZONE).apply {
            clear()
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month - 1)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
}
