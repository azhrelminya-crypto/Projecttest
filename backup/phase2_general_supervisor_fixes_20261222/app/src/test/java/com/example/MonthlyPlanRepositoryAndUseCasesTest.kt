package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.local.MonthlyPlanEntity
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.PlanHistoryEntity
import com.example.data.local.SchoolEntity
import com.example.data.local.UserEntity
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthBackendUser
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreGateway
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanRemoteConflictException
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteValidationException
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawSchoolReference
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.repository.MonthlyPlanRepositoryImpl
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.PlanHistoryRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.model.AdminNotesUpdate
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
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
import android.database.sqlite.SQLiteException
import com.example.data.local.MonthlyPlanDao
import com.example.data.local.PlanAssignmentDao
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
class MonthlyPlanRepositoryAndUseCasesTest {

    private class FakePlanFirestoreGateway : PlanFirestoreGateway {
        val users = mutableMapOf<String, RemoteUserSnapshotData>()
        val administrations = mutableMapOf<String, RawAdministrationReference>()
        val schools = mutableMapOf<String, RawSchoolReference>()
        val plans = linkedMapOf<String, RawMonthlyPlanDocument>()
        val assignments = linkedMapOf<String, RawPlanAssignmentDocument>()
        val histories = linkedMapOf<String, RawPlanHistoryDocument>()
        val assignmentLocks = linkedMapOf<String, com.example.data.remote.RawAssignmentLockDocument>()
        val monthlyPlanLocks = linkedMapOf<String, com.example.data.remote.RawMonthlyPlanLockDocument>()

        var callerProfileError: Throwable? = null
        var listPlansError: Throwable? = null
        var getPlanError: Throwable? = null
        var listAssignmentsError: Throwable? = null
        var listHistoryError: Throwable? = null
        var transactionError: Throwable? = null
        var preCommitHook: (suspend () -> Unit)? = null
        var listHistoryCalls = 0
        var runTransactionCalls = 0
        var maxTransactionAttempts: Int = 5
        var serverClockMillis: Long = 1_785_000_000_000L
        private val commitLock = Any()

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            callerProfileError?.let { throw it }
            return users[employeeId] ?: emptyRemoteUser()
        }

        override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? {
            getPlanError?.let { throw it }
            return synchronized(commitLock) { plans[planId] }
        }

        override suspend fun listMonthlyPlanDocuments(
            administrationId: String?,
            supervisorId: String?
        ): List<RawMonthlyPlanDocument> {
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
            listHistoryCalls++
            listHistoryError?.let { throw it }
            return synchronized(commitLock) { histories.values.toList() }.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId)
            }
        }

        override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
            runTransactionCalls++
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
                        val doc = snapshotMonthlyPlanLocks[lockId]
                        readMonthlyPlanLockIds.putIfAbsent(lockId, doc)
                        return doc
                    }

                    override fun setMonthlyPlanLock(lockId: String, data: Map<String, Any>) {
                        wroteInTx = true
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
                        return administrations[administrationId] ?: RawAdministrationReference(false, null, null)
                    }

                    override fun getUser(employeeId: String): RemoteUserSnapshotData {
                        requireReadBeforeWrite()
                        return users[employeeId] ?: emptyRemoteUser()
                    }

                    override fun getSchool(schoolId: String): RawSchoolReference {
                        requireReadBeforeWrite()
                        return schools[schoolId] ?: RawSchoolReference(false, null, null, null)
                    }

                    override fun setMonthlyPlan(planId: String, data: Map<String, Any>) {
                        wroteInTx = true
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
                            rawCreatedAt = resolveTimestamp(data["createdAt"]),
                            rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                        )
                    }

                    override fun updateMonthlyPlan(planId: String, data: Map<String, Any>) {
                        wroteInTx = true
                        val prev = stagedPlans[planId] ?: snapshotPlans[planId] ?: error("Missing plan $planId")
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
                            rawUpdatedAt = resolveTimestamp(data["updatedAt"])
                        )
                    }

                    override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {
                        wroteInTx = true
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
                        false
                    }
                }
                if (!conflicted) return result
                if (attempt >= maxTransactionAttempts) {
                    throw FirebaseFirestoreException(
                        "Transaction aborted due to concurrent lock modification.",
                        FirebaseFirestoreException.Code.ABORTED
                    )
                }
            }
        }

        private fun emptyRemoteUser(): RemoteUserSnapshotData = RemoteUserSnapshotData(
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

    private class FakeUserDirectoryRemoteSource(
        private val gateway: FakePlanFirestoreGateway
    ) : UserDirectoryRemoteSource {
        var fetchCallerError: Throwable? = null
        var fetchUsersError: Throwable? = null
        var directoryUsers: List<User>? = null

        override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
            fetchCallerError?.let { return Result.failure(it) }
            return try {
                Result.success(gateway.getCallerProfileDocument(employeeId))
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        override suspend fun fetchUsers(
            requesterRole: UserRole,
            requesterAdministrationId: String
        ): Result<List<User>> {
            fetchUsersError?.let { return Result.failure(it) }
            val list = directoryUsers ?: return Result.success(emptyList())
            val scoped = when (requesterRole) {
                UserRole.GENERAL_ADMIN -> list
                UserRole.ADMINISTRATION_MANAGER -> list.filter {
                    it.role == UserRole.SUPERVISOR && it.administrationId == requesterAdministrationId
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> emptyList()
            }
            return Result.success(scoped)
        }
    }

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var gateway: FakePlanFirestoreGateway
    private lateinit var userRemote: FakeUserDirectoryRemoteSource
    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val authSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? =
            (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private lateinit var monthlyPlanRepository: MonthlyPlanRepositoryImpl
    private lateinit var planAssignmentRepository: PlanAssignmentRepositoryImpl
    private lateinit var planHistoryRepository: PlanHistoryRepositoryImpl
    private lateinit var supervisionRepository: SupervisionRepositoryImpl

    private val tsBase = Timestamp(Date(1_780_000_000_000L))

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        gateway = FakePlanFirestoreGateway()
        userRemote = FakeUserDirectoryRemoteSource(gateway)

        val planRemote = MonthlyPlanRemoteDataSource(gateway, authSessionProvider)
        val assignmentRemote = PlanAssignmentRemoteDataSource(gateway, authSessionProvider)
        val historyRemote = PlanHistoryRemoteDataSource(gateway, authSessionProvider)

        monthlyPlanRepository = MonthlyPlanRepositoryImpl(
            monthlyPlanDao = db.monthlyPlanDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            monthlyPlanRemoteDataSource = planRemote,
            userRemoteDataSource = userRemote
        )
        planAssignmentRepository = PlanAssignmentRepositoryImpl(
            planAssignmentDao = db.planAssignmentDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            planAssignmentRemoteDataSource = assignmentRemote,
            userRemoteDataSource = userRemote
        )
        planHistoryRepository = PlanHistoryRepositoryImpl(
            planHistoryDao = db.planHistoryDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            planHistoryRemoteDataSource = historyRemote,
            userRemoteDataSource = userRemote
        )
        val userRepository = UserRepositoryImpl(db.userDao(), authSessionProvider, userRemote)
        supervisionRepository = SupervisionRepositoryImpl(db.supervisionDao(), userRepository, authSessionProvider)

        seedStaff("gen01", "uid_gen01", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        seedStaff("mgreast", "uid_mgreast", "مدير شرق", UserRole.ADMINISTRATION_MANAGER, "admin_east")
        seedStaff("mgrwest", "uid_mgrwest", "مدير غرب", UserRole.ADMINISTRATION_MANAGER, "admin_west")
        seedStaff("supeast1", "uid_supeast1", "موجه شرق 1", UserRole.SUPERVISOR, "admin_east")
        seedStaff("supeast2", "uid_supeast2", "موجه شرق 2", UserRole.SUPERVISOR, "admin_east")
        seedStaff("supwest1", "uid_supwest1", "موجه غرب 1", UserRole.SUPERVISOR, "admin_west")

        gateway.administrations["admin_east"] = RawAdministrationReference(true, "admin_east", true)
        gateway.administrations["admin_west"] = RawAdministrationReference(true, "admin_west", true)
        gateway.schools["sch_east_1"] = RawSchoolReference(true, "sch_east_1", "admin_east", true)
        gateway.schools["sch_east_2"] = RawSchoolReference(true, "sch_east_2", "admin_east", true)
        gateway.schools["sch_west_1"] = RawSchoolReference(true, "sch_west_1", "admin_west", true)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun seedStaff(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ) {
        val email = "emp.$employeeId@system.internal"
        gateway.users[employeeId] = RemoteUserSnapshotData(
            exists = true,
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            roleRaw = role.name,
            administrationId = administrationId,
            specialization = null,
            phone = null,
            internalEmail = email,
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = tsBase
        )
        runBlocking {
            db.userDao().insertUser(
                UserEntity(
                    employeeId = employeeId,
                    uid = uid,
                    fullName = fullName,
                    role = role.name,
                    administrationId = administrationId,
                    specialization = null,
                    phone = null,
                    internalEmail = email,
                    isActive = isActive,
                    isApproved = isApproved,
                    createdAt = 1_780_000_000_000L
                )
            )
        }
    }

    private fun setAuthenticated(employeeId: String, uid: String, epoch: Long = 1L) {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession(
                uid = uid,
                email = "emp.$employeeId@system.internal",
                sessionEpoch = epoch
            )
        )
    }

    private fun putRemotePlan(
        planId: String,
        adminId: String,
        supervisorId: String,
        month: Int = 10,
        year: Int = 2026,
        status: String = MonthlyPlanStatus.APPROVED,
        version: Int = 1,
        createdBy: String = "gen01"
    ) {
        gateway.plans[planId] = RawMonthlyPlanDocument(
            documentId = planId,
            planId = planId,
            monthRaw = month,
            yearRaw = year,
            administrationId = adminId,
            supervisorId = supervisorId,
            status = status,
            versionRaw = version,
            hasAdminNotesField = false,
            adminNotesRaw = null,
            createdBy = createdBy,
            rawCreatedAt = tsBase,
            rawUpdatedAt = tsBase
        )
    }

    private fun putRemoteAssignment(
        assignmentId: String,
        planId: String,
        adminId: String,
        supervisorId: String,
        schoolId: String,
        targetDate: Long = 1_790_000_000_000L,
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
            versionRaw = version,
            hasCompletedVisitIdField = completedVisitId != null,
            completedVisitIdRaw = completedVisitId,
            rawUpdatedAt = tsBase
        )
    }

    private fun putRemoteHistory(
        historyId: String,
        planId: String,
        adminId: String,
        action: String = "PLAN_CREATED",
        performedBy: String = "gen01"
    ) {
        gateway.histories[historyId] = RawPlanHistoryDocument(
            documentId = historyId,
            historyId = historyId,
            planId = planId,
            administrationId = adminId,
            action = action,
            performedBy = performedBy,
            details = "تفاصيل $historyId",
            rawCreatedAt = tsBase
        )
    }

    private fun planEntity(
        planId: String,
        adminId: String,
        supervisorId: String,
        month: Int = 10,
        year: Int = 2026,
        status: String = MonthlyPlanStatus.APPROVED,
        version: Int = 1,
        createdBy: String? = "gen01",
        createdAt: Long? = 100L,
        updatedAt: Long? = 200L
    ) = MonthlyPlanEntity(
        planId = planId,
        month = month,
        year = year,
        administrationId = adminId,
        supervisorId = supervisorId,
        status = status,
        version = version,
        adminNotes = null,
        createdBy = createdBy,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    private fun assignmentEntity(
        assignmentId: String,
        planId: String,
        adminId: String?,
        supervisorId: String?,
        schoolId: String = "sch_east_1",
        targetDate: Long = 1_790_000_000_000L,
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Int? = 1,
        completedVisitId: String? = null,
        updatedAt: Long? = 200L
    ) = PlanAssignmentEntity(
        assignmentId = assignmentId,
        planId = planId,
        administrationId = adminId,
        supervisorId = supervisorId,
        schoolId = schoolId,
        targetDate = targetDate,
        status = status,
        version = version,
        completedVisitId = completedVisitId,
        updatedAt = updatedAt
    )

    private fun historyEntity(
        historyId: String,
        planId: String,
        adminId: String,
        action: String = "PLAN_CREATED",
        performedBy: String = "gen01",
        createdAt: Long = 1_780_000_000_000L
    ) = PlanHistoryEntity(
        historyId = historyId,
        planId = planId,
        administrationId = adminId,
        action = action,
        performedBy = performedBy,
        details = "تفاصيل $historyId",
        createdAt = createdAt
    )

    @Test
    fun scenario1_reactiveRoomFlowsForPlansAssignmentsAndHistory_emitUpdatedData() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")

        assertEquals(emptyList<MonthlyPlan>(), monthlyPlanRepository.observeMonthlyPlans().first())
        assertNull(monthlyPlanRepository.observeMonthlyPlanById("plan_e1").first())

        db.monthlyPlanDao().insertMonthlyPlan(planEntity("plan_e1", "admin_east", "supeast1"))
        db.planAssignmentDao().insertAssignment(assignmentEntity("asg_e1", "plan_e1", "admin_east", "supeast1"))
        db.planHistoryDao().insertPlanHistory(historyEntity("hist_e1", "plan_e1", "admin_east"))

        val plans = monthlyPlanRepository.observeMonthlyPlans().first()
        val detail = monthlyPlanRepository.observeMonthlyPlanById("plan_e1").first()
        val assignments = planAssignmentRepository.observeAssignments(planId = "plan_e1").first()
        val history = planHistoryRepository.observePlanHistory(planId = "plan_e1").first()

        assertEquals(listOf("plan_e1"), plans.map { it.planId })
        assertEquals("plan_e1", detail?.planId)
        assertEquals(listOf("asg_e1"), assignments.map { it.assignmentId })
        assertEquals(listOf("hist_e1"), history.map { it.historyId })
    }

    @Test
    fun scenario2_administrationManagerIsolation_readsRefreshesAndWritesScopedToOwnAdmin() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")

        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_e1", "admin_east", "supeast1"),
                planEntity("plan_w1", "admin_west", "supwest1")
            )
        )
        db.planAssignmentDao().insertAssignments(
            listOf(
                assignmentEntity("asg_e1", "plan_e1", "admin_east", "supeast1", "sch_east_1"),
                assignmentEntity("asg_w1", "plan_w1", "admin_west", "supwest1", "sch_west_1")
            )
        )
        db.planHistoryDao().insertPlanHistories(
            listOf(
                historyEntity("hist_e1", "plan_e1", "admin_east"),
                historyEntity("hist_w1", "plan_w1", "admin_west")
            )
        )
        putRemotePlan("plan_w1", "admin_west", "supwest1")

        // Reads stay isolated to admin_east
        assertEquals(listOf("plan_e1"), monthlyPlanRepository.observeMonthlyPlans().first().map { it.planId })
        assertEquals(emptyList<MonthlyPlan>(), monthlyPlanRepository.observeMonthlyPlans(administrationId = "admin_west").first())
        assertNull(monthlyPlanRepository.observeMonthlyPlanById("plan_w1").first())
        assertEquals(listOf("asg_e1"), planAssignmentRepository.observeAssignments().first().map { it.assignmentId })
        assertEquals(listOf("hist_e1"), planHistoryRepository.observePlanHistory().first().map { it.historyId })

        // Cross-admin refreshes and writes rejected
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans(administrationId = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(monthlyPlanRepository.fetchMonthlyPlanDetails("plan_w1").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planAssignmentRepository.refreshAssignments(administrationId = "admin_west").exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planHistoryRepository.refreshPlanHistory(administrationId = "admin_west").exceptionOrNull() is PlanRemotePermissionException)

        val crossPlan = MonthlyPlan(
            planId = "plan_w_new",
            month = 11,
            year = 2026,
            administrationId = "admin_west",
            supervisorId = "supwest1",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgreast",
            createdAt = 100L,
            updatedAt = 100L
        )
        assertTrue(monthlyPlanRepository.createMonthlyPlan(crossPlan).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(
            monthlyPlanRepository.changeMonthlyPlanStatus(
                planId = "plan_w1",
                expectedAdministrationId = "admin_west",
                targetStatus = MonthlyPlanStatus.IN_PROGRESS,
                expectedVersion = 1
            ).exceptionOrNull() is PlanRemotePermissionException
        )
        assertEquals(0, gateway.runTransactionCalls)
    }

    @Test
    fun scenario3_supervisorIsolation_blocksWritesAndPlanHistory() = runBlocking {
        setAuthenticated("supeast1", "uid_supeast1")

        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_e1", "admin_east", "supeast1"),
                planEntity("plan_e2", "admin_east", "supeast2"),
                planEntity("plan_w1", "admin_west", "supwest1")
            )
        )
        db.planAssignmentDao().insertAssignments(
            listOf(
                assignmentEntity("asg_e1", "plan_e1", "admin_east", "supeast1"),
                assignmentEntity("asg_e2", "plan_e2", "admin_east", "supeast2"),
                assignmentEntity("asg_w1", "plan_w1", "admin_west", "supwest1")
            )
        )
        db.planHistoryDao().insertPlanHistories(
            listOf(historyEntity("hist_e1", "plan_e1", "admin_east"))
        )

        assertEquals(listOf("plan_e1"), monthlyPlanRepository.observeMonthlyPlans().first().map { it.planId })
        assertNull(monthlyPlanRepository.observeMonthlyPlanById("plan_e2").first())
        assertEquals(listOf("asg_e1"), planAssignmentRepository.observeAssignments().first().map { it.assignmentId })

        // Plan history ALWAYS blocked for supervisor
        assertEquals(emptyList<PlanHistory>(), planHistoryRepository.observePlanHistory().first())
        val historyRefresh = planHistoryRepository.refreshPlanHistory()
        assertTrue(historyRefresh.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(0, gateway.listHistoryCalls)

        // All writes blocked for supervisor
        val newPlan = MonthlyPlan("plan_s_new", 11, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, null, "supeast1", 10L, 10L)
        val newAssignment = PlanAssignment("asg_s_new", "plan_e1", "admin_east", "supeast1", "sch_east_1", 100L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)

        assertTrue(monthlyPlanRepository.createMonthlyPlan(newPlan).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(monthlyPlanRepository.updateMonthlyPlan(newPlan, 1).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(monthlyPlanRepository.changeMonthlyPlanStatus("plan_e1", "admin_east", MonthlyPlanStatus.IN_PROGRESS, 1).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planAssignmentRepository.createAssignment(newAssignment).exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(planAssignmentRepository.updateAssignment(newAssignment, 1).exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(0, gateway.runTransactionCalls)
    }

    @Test
    fun scenario4And5_networkOrServerFailure_preservesExistingLocalRoomRecords() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")

        db.monthlyPlanDao().insertMonthlyPlan(planEntity("plan_cached", "admin_east", "supeast1"))
        db.planAssignmentDao().insertAssignment(assignmentEntity("asg_cached", "plan_cached", "admin_east", "supeast1"))
        db.planHistoryDao().insertPlanHistory(historyEntity("hist_cached", "plan_cached", "admin_east"))

        gateway.listPlansError = FirebaseNetworkException("offline")
        gateway.listAssignmentsError = FirebaseFirestoreException("unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        gateway.listHistoryError = FirebaseFirestoreException("denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)

        val planRes = monthlyPlanRepository.refreshMonthlyPlans()
        val asgRes = planAssignmentRepository.refreshAssignments()
        val histRes = planHistoryRepository.refreshPlanHistory()

        assertTrue(planRes.exceptionOrNull() is PlanRemoteNetworkException)
        assertTrue(asgRes.exceptionOrNull() is PlanRemoteNetworkException)
        assertTrue(histRes.exceptionOrNull() is PlanRemotePermissionException)

        assertEquals(listOf("plan_cached"), db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId })
        assertEquals(listOf("asg_cached"), db.planAssignmentDao().getAllAssignments().first().map { it.assignmentId })
        assertEquals(listOf("hist_cached"), db.planHistoryDao().getAllPlanHistory().first().map { it.historyId })

        // Network failure during caller profile check also preserves Room data
        gateway.listPlansError = null
        userRemote.fetchCallerError = UserDirectoryNetworkException("no network")
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans().exceptionOrNull() is PlanRemoteNetworkException)
        assertEquals(listOf("plan_cached"), db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId })
    }

    @Test
    fun scenario6_scopedRefresh_replacesOnlyRequestedScopeWithoutWipingOtherAdminOrSupervisor() = runBlocking {
        // Seed Room with admin_east (supeast1, supeast2) + admin_west (supwest1)
        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_e1_keep", "admin_east", "supeast1", month = 9),
                planEntity("plan_e1_stale", "admin_east", "supeast1", month = 10),
                planEntity("plan_e2_other", "admin_east", "supeast2", month = 10),
                planEntity("plan_w1_other", "admin_west", "supwest1", month = 10)
            )
        )
        db.planAssignmentDao().insertAssignments(
            listOf(
                assignmentEntity("asg_e1_stale", "plan_e1_keep", "admin_east", "supeast1", "sch_east_1"),
                assignmentEntity("asg_e2_other_plan", "plan_e2_other", "admin_east", "supeast2", "sch_east_2"),
                assignmentEntity("asg_w1_other_admin", "plan_w1_other", "admin_west", "supwest1", "sch_west_1")
            )
        )
        db.planHistoryDao().insertPlanHistories(
            listOf(
                historyEntity("hist_e1_stale", "plan_e1_keep", "admin_east"),
                historyEntity("hist_e2_other_plan", "plan_e2_other", "admin_east"),
                historyEntity("hist_w1_other_admin", "plan_w1_other", "admin_west")
            )
        )

        // Server currently has only plan_e1_keep for supeast1 in admin_east
        putRemotePlan("plan_e1_keep", "admin_east", "supeast1", month = 9)
        putRemotePlan("plan_e2_other", "admin_east", "supeast2", month = 10)
        putRemotePlan("plan_w1_other", "admin_west", "supwest1", month = 10)
        putRemoteAssignment("asg_e1_fresh", "plan_e1_keep", "admin_east", "supeast1", "sch_east_1")
        putRemoteHistory("hist_e1_fresh", "plan_e1_keep", "admin_east")

        // Scoped refresh as ADMINISTRATION_MANAGER (admin_east) for supervisorId = supeast1
        setAuthenticated("mgreast", "uid_mgreast")
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans(supervisorId = "supeast1").isSuccess)

        val remainingPlanIds = db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId }.toSet()
        assertEquals(setOf("plan_e1_keep", "plan_e2_other", "plan_w1_other"), remainingPlanIds)

        // Fetch assignments for plan_e1_keep only -> replaces plan_e1_keep assignments in admin_east, preserves plan_e2_other and admin_west
        assertTrue(planAssignmentRepository.fetchAssignmentsForPlan("plan_e1_keep").isSuccess)
        val remainingAssignmentIds = db.planAssignmentDao().getAllAssignments().first().map { it.assignmentId }.toSet()
        assertEquals(setOf("asg_e1_fresh", "asg_e2_other_plan", "asg_w1_other_admin"), remainingAssignmentIds)

        // Refresh history for plan_e1_keep in admin_east -> preserves plan_e2_other and admin_west history
        assertTrue(planHistoryRepository.refreshPlanHistory(planId = "plan_e1_keep").isSuccess)
        val remainingHistoryIds = db.planHistoryDao().getAllPlanHistory().first().map { it.historyId }.toSet()
        assertEquals(setOf("hist_e1_fresh", "hist_e2_other_plan", "hist_w1_other_admin"), remainingHistoryIds)

        // Refresh admin_east whole administration as GENERAL_ADMIN -> leaves admin_west untouched
        setAuthenticated("gen01", "uid_gen01")
        gateway.plans.remove("plan_e2_other")
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans(administrationId = "admin_east").isSuccess)
        val afterAdminRefresh = db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId }.toSet()
        assertEquals(setOf("plan_e1_keep", "plan_w1_other"), afterAdminRefresh)
    }

    @Test
    fun scenario7_incompleteLegacyRecords_readableFromRoomButRejectedOnCloudWrite() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")

        val legacyPlanEntity = planEntity(
            planId = "plan_legacy",
            adminId = "admin_east",
            supervisorId = "supeast1",
            createdBy = null,
            createdAt = null,
            updatedAt = null
        )
        val legacyAssignmentEntity = assignmentEntity(
            assignmentId = "asg_legacy",
            planId = "plan_legacy",
            adminId = null,
            supervisorId = null,
            version = null,
            updatedAt = null
        )
        db.monthlyPlanDao().insertMonthlyPlan(legacyPlanEntity)
        db.planAssignmentDao().insertAssignment(legacyAssignmentEntity)

        val observedPlans = monthlyPlanRepository.observeMonthlyPlans().first()
        assertEquals(1, observedPlans.size)
        val legacyPlan = observedPlans.first()
        assertFalse(legacyPlan.hasCompleteFirestoreFields)
        assertNull(legacyPlan.createdBy)

        val observedAssignments = planAssignmentRepository.observeAssignments().first()
        assertEquals(1, observedAssignments.size)
        val legacyAssignment = observedAssignments.first()
        assertFalse(legacyAssignment.hasCompleteFirestoreFields)

        val createPlanErr = monthlyPlanRepository.createMonthlyPlan(legacyPlan).exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(createPlanErr)
        assertTrue(PlanValidationError.INCOMPLETE_LEGACY_RECORD in createPlanErr!!.validationErrors)

        val updatePlanErr = monthlyPlanRepository.updateMonthlyPlan(legacyPlan, expectedVersion = 1).exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(updatePlanErr)
        assertTrue(PlanValidationError.INCOMPLETE_LEGACY_RECORD in updatePlanErr!!.validationErrors)

        val createAsgErr = planAssignmentRepository.createAssignment(legacyAssignment).exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(createAsgErr)
        assertTrue(PlanValidationError.INCOMPLETE_LEGACY_RECORD in createAsgErr!!.validationErrors)

        val updateAsgErr = planAssignmentRepository.updateAssignment(legacyAssignment, expectedVersion = 1).exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(updateAsgErr)
        assertTrue(PlanValidationError.INCOMPLETE_LEGACY_RECORD in updateAsgErr!!.validationErrors)

        assertEquals(0, gateway.runTransactionCalls)
    }

    @Test
    fun scenario8_roomUpdatedOnlyAfterCloudSuccess_andCompletedAssignmentCannotBeEdited() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")

        val plan = MonthlyPlan(
            planId = "plan_create_1",
            month = 11,
            year = 2026,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgreast",
            createdAt = 1_780_000_000_000L,
            updatedAt = 1_780_000_000_000L
        )

        // Force failure on cloud transaction -> Room must remain empty
        gateway.transactionError = FirebaseFirestoreException("aborted", FirebaseFirestoreException.Code.ABORTED)
        val failedCreate = monthlyPlanRepository.createMonthlyPlan(plan)
        assertTrue(failedCreate.exceptionOrNull() is PlanRemoteConflictException)
        assertNull(db.monthlyPlanDao().getMonthlyPlanById("plan_create_1"))

        // Allow cloud transaction to succeed -> Room receives plan with version 1
        gateway.transactionError = null
        val created = monthlyPlanRepository.createMonthlyPlan(plan).getOrThrow()
        assertEquals(1, created.version)
        assertEquals(1, db.monthlyPlanDao().getMonthlyPlanById("plan_create_1")?.version)

        // Status change succeeds -> Room bumped to version 2
        val approved = monthlyPlanRepository.changeMonthlyPlanStatus(
            planId = "plan_create_1",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1,
            adminNotes = "معتمدة",
            adminNotesUpdate = AdminNotesUpdate.Set("معتمدة")
        ).getOrThrow()
        assertEquals(MonthlyPlanStatus.APPROVED, approved.status)
        assertEquals(2, db.monthlyPlanDao().getMonthlyPlanById("plan_create_1")?.version)

        // Version conflict on update -> Room must stay at version 2
        val conflictUpdate = monthlyPlanRepository.updateMonthlyPlan(
            plan = approved.copy(adminNotes = "تعديل متضارب"),
            expectedVersion = 1
        )
        assertTrue(conflictUpdate.exceptionOrNull() is PlanRemoteConflictException)
        assertEquals(2, db.monthlyPlanDao().getMonthlyPlanById("plan_create_1")?.version)
        assertEquals("معتمدة", db.monthlyPlanDao().getMonthlyPlanById("plan_create_1")?.adminNotes)

        // Completed assignment is immutable
        val completedAsg = assignmentEntity(
            assignmentId = "asg_done",
            planId = "plan_create_1",
            adminId = "admin_east",
            supervisorId = "supeast1",
            status = PlanAssignmentStatus.COMPLETED,
            version = 2,
            completedVisitId = "visit_1"
        )
        db.planAssignmentDao().insertAssignment(completedAsg)
        putRemoteAssignment("asg_done", "plan_create_1", "admin_east", "supeast1", "sch_east_1", status = PlanAssignmentStatus.COMPLETED, version = 2, completedVisitId = "visit_1")

        val editCompletedAttempt = PlanAssignment(
            assignmentId = "asg_done",
            planId = "plan_create_1",
            administrationId = "admin_east",
            supervisorId = "supeast1",
            schoolId = "sch_east_2",
            targetDate = 1_795_000_000_000L,
            status = PlanAssignmentStatus.UPCOMING,
            version = 2,
            completedVisitId = null,
            updatedAt = 1_785_000_000_000L
        )
        val completedErr = planAssignmentRepository.updateAssignment(editCompletedAttempt, expectedVersion = 2)
            .exceptionOrNull() as? PlanRemoteValidationException
        assertNotNull(completedErr)
        assertTrue(PlanValidationError.COMPLETED_ASSIGNMENT_IMMUTABLE in completedErr!!.validationErrors)
        assertEquals(PlanAssignmentStatus.COMPLETED, db.planAssignmentDao().getAssignmentById("asg_done")?.status)
    }

    @Test
    fun scenario9_blockedOrUnauthenticatedSessions_areRejectedAcrossAllReposAndFlows() = runBlocking {
        db.monthlyPlanDao().insertMonthlyPlan(planEntity("plan_e1", "admin_east", "supeast1"))
        db.planAssignmentDao().insertAssignment(assignmentEntity("asg_e1", "plan_e1", "admin_east", "supeast1"))
        db.planHistoryDao().insertPlanHistory(historyEntity("hist_e1", "plan_e1", "admin_east"))

        for (reason in listOf(
            AuthSessionReadBlockReason.UNAUTHENTICATED,
            AuthSessionReadBlockReason.PENDING_VERIFICATION,
            AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS
        )) {
            sessionSnapshot = AuthSessionSnapshot.Blocked(reason)

            assertEquals(emptyList<MonthlyPlan>(), monthlyPlanRepository.observeMonthlyPlans().first())
            assertNull(monthlyPlanRepository.observeMonthlyPlanById("plan_e1").first())
            assertEquals(emptyList<PlanAssignment>(), planAssignmentRepository.observeAssignments().first())
            assertEquals(emptyList<PlanHistory>(), planHistoryRepository.observePlanHistory().first())

            assertTrue(monthlyPlanRepository.refreshMonthlyPlans().exceptionOrNull() is PlanRemotePermissionException)
            assertTrue(monthlyPlanRepository.fetchMonthlyPlanDetails("plan_e1").exceptionOrNull() is PlanRemotePermissionException)
            assertTrue(planAssignmentRepository.refreshAssignments().exceptionOrNull() is PlanRemotePermissionException)
            assertTrue(planAssignmentRepository.fetchAssignmentsForPlan("plan_e1").exceptionOrNull() is PlanRemotePermissionException)
            assertTrue(planHistoryRepository.refreshPlanHistory().exceptionOrNull() is PlanRemotePermissionException)
        }
    }

    @Test
    fun scenario10_preventsStaleLocalRoomRoleEscalationAndUpdatesDeactivatedCaller() = runBlocking {
        // Local Room caches emp01 as GENERAL_ADMIN, while Firestore Source.SERVER says SUPERVISOR in admin_east
        setAuthenticated("emp01", "uid_emp01")
        db.userDao().insertUser(
            UserEntity(
                employeeId = "emp01",
                uid = "uid_emp01",
                fullName = "مستخدم تغير دوره",
                role = UserRole.GENERAL_ADMIN.name,
                administrationId = "ALL",
                specialization = null,
                phone = null,
                internalEmail = "emp.emp01@system.internal",
                isActive = true,
                isApproved = true,
                createdAt = 100L
            )
        )
        gateway.users["emp01"] = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_emp01",
            employeeId = "emp01",
            fullName = "مستخدم تغير دوره",
            roleRaw = UserRole.SUPERVISOR.name,
            administrationId = "admin_east",
            specialization = null,
            phone = null,
            internalEmail = "emp.emp01@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = tsBase
        )

        // Seed Room with another supervisor's plan & west plan
        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_e2", "admin_east", "supeast2"),
                planEntity("plan_w1", "admin_west", "supwest1")
            )
        )
        putRemotePlan("plan_emp01", "admin_east", "emp01")
        putRemotePlan("plan_e2", "admin_east", "supeast2")
        putRemotePlan("plan_w1", "admin_west", "supwest1")

        // Attempting history refresh fails immediately based on server role, and Room user is synced to SUPERVISOR
        val histAttempt = planHistoryRepository.refreshPlanHistory()
        assertTrue(histAttempt.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(UserRole.SUPERVISOR.name, db.userDao().getUser("emp01")?.role)

        // Refreshing monthly plans replaces only emp01's own scope and preserves plan_e2 and plan_w1!
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans().isSuccess)
        val plansInRoom = db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId }.toSet()
        assertEquals(setOf("plan_emp01", "plan_e2", "plan_w1"), plansInRoom)
        assertEquals(listOf("plan_emp01"), monthlyPlanRepository.observeMonthlyPlans().first().map { it.planId })

        // Deactivation on server flips Room flags to inactive and immediately blanks all reactive Flows
        gateway.users["emp01"] = gateway.users["emp01"]!!.copy(isActive = false)
        assertTrue(monthlyPlanRepository.refreshMonthlyPlans().exceptionOrNull() is PlanRemotePermissionException)
        assertFalse(db.userDao().getUser("emp01")!!.isActive)
        assertEquals(emptyList<MonthlyPlan>(), monthlyPlanRepository.observeMonthlyPlans().first())

        // Fails closed when userRemoteDataSource is null
        val noUserRemoteRepo = MonthlyPlanRepositoryImpl(
            monthlyPlanDao = db.monthlyPlanDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            monthlyPlanRemoteDataSource = MonthlyPlanRemoteDataSource(gateway, authSessionProvider),
            userRemoteDataSource = null
        )
        assertTrue(noUserRemoteRepo.refreshMonthlyPlans().exceptionOrNull() is PlanRemotePermissionException)
    }

    @Test
    fun scenario11_supervisionRepositoryCompatibility_andAppContainerUseCaseWiring() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")

        var activeListener: ((String?) -> Unit)? = null
        val fakeListenable = object : AuthStateListenable {
            override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
                activeListener = listener
                return AutoCloseable { activeListener = null }
            }
        }
        val fakeBackendClient = object : AuthBackendClient {
            override var currentUser: AuthBackendUser? =
                AuthBackendUser("uid_gen01", "emp.gen01@system.internal")

            override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser? =
                currentUser

            override fun signOut() {
                currentUser = null
                activeListener?.invoke(null)
            }
        }

        val container = AppContainer(
            context = context,
            customDatabase = db,
            customAuthStateListenable = fakeListenable,
            customAuthBackendClient = fakeBackendClient,
            customUserRemoteDataSource = userRemote,
            customMonthlyPlanRemoteDataSource = MonthlyPlanRemoteDataSource(gateway, authSessionProvider),
            customPlanAssignmentRemoteDataSource = PlanAssignmentRemoteDataSource(gateway, authSessionProvider),
            customPlanHistoryRemoteDataSource = PlanHistoryRemoteDataSource(gateway, authSessionProvider)
        )
        // Mark session tracker active for uid_gen01 inside AppContainer
        container.sessionTracker
        activeListener?.invoke("uid_gen01")

        try {
            // Verify singleton repository and usecase instances
            assertSame(container.monthlyPlanRepository, container.monthlyPlanRepository)
            assertSame(container.planAssignmentRepository, container.planAssignmentRepository)
            assertSame(container.planHistoryRepository, container.planHistoryRepository)

            val newPlan = MonthlyPlan(
                planId = "plan_uc_1",
                month = 12,
                year = 2026,
                administrationId = "admin_east",
                supervisorId = "supeast1",
                status = MonthlyPlanStatus.DRAFT,
                version = 1,
                adminNotes = "ملاحظة أولية",
                createdBy = "gen01",
                createdAt = 1_780_000_000_000L,
                updatedAt = 1_780_000_000_000L
            )
            assertTrue(container.createMonthlyPlanUseCase(newPlan).isSuccess)

            val updatedPlan = container.updateMonthlyPlanUseCase(
                plan = newPlan.copy(adminNotes = "ملاحظة محدثة"),
                expectedVersion = 1
            ).getOrThrow()
            assertEquals(2, updatedPlan.version)

            val approvedPlan = container.changeMonthlyPlanStatusUseCase(
                planId = "plan_uc_1",
                expectedAdministrationId = "admin_east",
                targetStatus = MonthlyPlanStatus.APPROVED,
                expectedVersion = 2
            ).getOrThrow()
            assertEquals(MonthlyPlanStatus.APPROVED, approvedPlan.status)
            assertEquals(3, approvedPlan.version)

            val newAsg = PlanAssignment(
                assignmentId = "asg_uc_1",
                planId = "plan_uc_1",
                administrationId = "admin_east",
                supervisorId = "supeast1",
                schoolId = "sch_east_1",
                targetDate = 1_792_000_000_000L,
                status = PlanAssignmentStatus.UPCOMING,
                version = 1,
                completedVisitId = null,
                updatedAt = 1_780_000_000_000L
            )
            assertTrue(container.createPlanAssignmentUseCase(newAsg).isSuccess)
            val updatedAsg = container.updatePlanAssignmentUseCase(
                assignment = newAsg.copy(schoolId = "sch_east_2"),
                expectedVersion = 1
            ).getOrThrow()
            assertEquals(2, updatedAsg.version)

            assertTrue(container.refreshPlanHistoryUseCase(planId = "plan_uc_1").isSuccess)
            assertEquals(5, container.observePlanHistoryUseCase(planId = "plan_uc_1").first().size)
            assertEquals(1, container.observeMonthlyPlansUseCase("admin_east").first().size)
            assertEquals("plan_uc_1", container.observeMonthlyPlanByIdUseCase("plan_uc_1").first()?.planId)
            assertEquals(1, container.observePlanAssignmentsUseCase(planId = "plan_uc_1").first().size)
            assertTrue(container.refreshMonthlyPlansUseCase().isSuccess)
            assertTrue(container.refreshPlanAssignmentsUseCase().isSuccess)
            assertEquals(1, container.fetchPlanAssignmentsForPlanUseCase("plan_uc_1").getOrThrow().size)
            assertEquals("plan_uc_1", container.fetchMonthlyPlanDetailsUseCase("plan_uc_1").getOrThrow()?.planId)

            // Existing SupervisionRepository.getMonthlyPlans remains intact and functional
            assertEquals(listOf("plan_uc_1"), supervisionRepository.getMonthlyPlans("admin_east").first().map { it.planId })
        } finally {
            container.dispose()
        }
    }

    @Test
    fun batch2_clearingAdminNotes_reflectedInRoomAndFirestoreWithoutLosingOtherFields() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")

        val initialPlan = MonthlyPlan(
            planId = "plan_notes_repo",
            month = 8,
            year = 2026,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = "ملاحظة مبدئية مهمة",
            createdBy = "mgreast",
            createdAt = 1_780_000_000_000L,
            updatedAt = 1_780_000_000_000L
        )
        assertTrue(monthlyPlanRepository.createMonthlyPlan(initialPlan, historyId = "h_n1").isSuccess)
        assertEquals("ملاحظة مبدئية مهمة", db.monthlyPlanDao().getMonthlyPlanById("plan_notes_repo")?.adminNotes)

        // Status change with Unchanged keeps existing notes in Room & Firestore
        val kept = monthlyPlanRepository.changeMonthlyPlanStatus(
            planId = "plan_notes_repo",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.PENDING_APPROVAL,
            expectedVersion = 1,
            adminNotes = null,
            historyId = "h_n2",
            adminNotesUpdate = AdminNotesUpdate.Unchanged
        ).getOrThrow()
        assertEquals("ملاحظة مبدئية مهمة", kept.adminNotes)
        assertEquals("ملاحظة مبدئية مهمة", db.monthlyPlanDao().getMonthlyPlanById("plan_notes_repo")?.adminNotes)

        // Status change with Clear removes notes in Room & Firestore while keeping month/year/supervisor/createdBy
        val cleared = monthlyPlanRepository.changeMonthlyPlanStatus(
            planId = "plan_notes_repo",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 2,
            adminNotes = null,
            historyId = "h_n3",
            adminNotesUpdate = AdminNotesUpdate.Clear
        ).getOrThrow()
        assertNull(cleared.adminNotes)
        assertFalse(gateway.plans["plan_notes_repo"]!!.hasAdminNotesField)
        val roomAfterClear = db.monthlyPlanDao().getMonthlyPlanById("plan_notes_repo")!!
        assertNull(roomAfterClear.adminNotes)
        assertEquals(8, roomAfterClear.month)
        assertEquals(2026, roomAfterClear.year)
        assertEquals("supeast1", roomAfterClear.supervisorId)
        assertEquals("mgreast", roomAfterClear.createdBy)

        // Set notes via updateMonthlyPlan, then clear via updateMonthlyPlan with adminNotes = null
        val withNewNotes = monthlyPlanRepository.updateMonthlyPlan(
            plan = cleared.copy(adminNotes = "ملاحظة جديدة"),
            expectedVersion = 3,
            historyId = "h_n4"
        ).getOrThrow()
        assertEquals("ملاحظة جديدة", db.monthlyPlanDao().getMonthlyPlanById("plan_notes_repo")?.adminNotes)

        val clearedViaEdit = monthlyPlanRepository.updateMonthlyPlan(
            plan = withNewNotes.copy(adminNotes = null),
            expectedVersion = 4,
            historyId = "h_n5"
        ).getOrThrow()
        assertNull(clearedViaEdit.adminNotes)
        assertNull(db.monthlyPlanDao().getMonthlyPlanById("plan_notes_repo")?.adminNotes)
        assertFalse(gateway.plans["plan_notes_repo"]!!.hasAdminNotesField)
        assertEquals(5, db.monthlyPlanDao().getMonthlyPlanById("plan_notes_repo")?.version)
    }

    @Test
    fun batch2_duplicateCalendarDayGuard_worksInRepositoryAndRoomDaoWhilePermittingAllowedCases() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")
        putRemotePlan("plan_oct", "admin_east", "supeast1", month = 10, year = 2026, status = MonthlyPlanStatus.APPROVED)
        putRemotePlan("plan_nov", "admin_east", "supeast1", month = 11, year = 2026, status = MonthlyPlanStatus.APPROVED)
        putRemotePlan("plan_canc", "admin_east", "supeast1", month = 9, year = 2026, status = MonthlyPlanStatus.CANCELLED)

        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_oct", "admin_east", "supeast1", month = 10),
                planEntity("plan_nov", "admin_east", "supeast1", month = 11),
                planEntity("plan_canc", "admin_east", "supeast1", month = 9, status = MonthlyPlanStatus.CANCELLED)
            )
        )

        val dayEarly = utcMillis(2026, 10, 12, 4, 0)
        val dayLate = utcMillis(2026, 10, 12, 23, 0)

        // Direct Room DAO guard check: assignment in CANCELLED plan & EXEMPTED assignment do not block active insert
        assertTrue(
            db.planAssignmentDao().upsertAssignmentIfNoCalendarDayConflict(
                assignmentEntity("as_dao_canc", "plan_canc", "admin_east", "supeast1", "sch_east_1", dayEarly, PlanAssignmentStatus.UPCOMING)
            )
        )
        assertTrue(
            db.planAssignmentDao().upsertAssignmentIfNoCalendarDayConflict(
                assignmentEntity("as_dao_exempt", "plan_oct", "admin_east", "supeast1", "sch_east_1", dayEarly, PlanAssignmentStatus.EXEMPTED)
            )
        )
        assertTrue(
            db.planAssignmentDao().upsertAssignmentIfNoCalendarDayConflict(
                assignmentEntity("as_dao_active", "plan_oct", "admin_east", "supeast1", "sch_east_1", dayEarly, PlanAssignmentStatus.UPCOMING)
            )
        )
        // Second active assignment for same supervisor/school/day (even different hour & plan) MUST return false in Room DAO
        assertFalse(
            db.planAssignmentDao().upsertAssignmentIfNoCalendarDayConflict(
                assignmentEntity("as_dao_dup", "plan_nov", "admin_east", "supeast1", "sch_east_1", dayLate, PlanAssignmentStatus.DUE_TODAY)
            )
        )
        assertNull(db.planAssignmentDao().getAssignmentById("as_dao_dup"))

        // Clean Room for repository-level check
        db.planAssignmentDao().deleteAllAssignments()
        putRemoteAssignment("as_remote_canc", "plan_canc", "admin_east", "supeast1", "sch_east_1", dayEarly, PlanAssignmentStatus.UPCOMING)

        val firstAsg = PlanAssignment("as_repo_1", "plan_oct", "admin_east", "supeast1", "sch_east_1", dayEarly, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        assertTrue(planAssignmentRepository.createAssignment(firstAsg, historyId = "h_r1").isSuccess)

        val dupCrossPlan = PlanAssignment("as_repo_dup", "plan_nov", "admin_east", "supeast1", "sch_east_1", dayLate, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        assertTrue(planAssignmentRepository.createAssignment(dupCrossPlan, historyId = "h_r2").exceptionOrNull() is PlanRemoteConflictException)
        assertNull(db.planAssignmentDao().getAssignmentById("as_repo_dup"))

        // Different school same day -> permitted
        val otherSchool = PlanAssignment("as_repo_other_sch", "plan_oct", "admin_east", "supeast1", "sch_east_2", dayLate, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        assertTrue(planAssignmentRepository.createAssignment(otherSchool, historyId = "h_r3").isSuccess)

        // Updating self same day -> permitted
        assertTrue(
            planAssignmentRepository.updateAssignment(
                firstAsg.copy(targetDate = dayLate, status = PlanAssignmentStatus.DUE_TODAY),
                expectedVersion = 1,
                historyId = "h_r4"
            ).isSuccess
        )
    }

    @Test
    fun batch2_concurrentRepositoryCreateAssignment_serializesRaceAndPreventsDuplicateInRoomAndCloud() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")
        putRemotePlan("plan_c1", "admin_east", "supeast1", month = 10, year = 2026)
        putRemotePlan("plan_c2", "admin_east", "supeast1", month = 11, year = 2026)
        db.monthlyPlanDao().insertMonthlyPlans(
            listOf(
                planEntity("plan_c1", "admin_east", "supeast1", month = 10),
                planEntity("plan_c2", "admin_east", "supeast1", month = 11)
            )
        )

        val repoA = PlanAssignmentRepositoryImpl(
            planAssignmentDao = db.planAssignmentDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            planAssignmentRemoteDataSource = PlanAssignmentRemoteDataSource(gateway, authSessionProvider),
            userRemoteDataSource = userRemote
        )
        val repoB = PlanAssignmentRepositoryImpl(
            planAssignmentDao = db.planAssignmentDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            planAssignmentRemoteDataSource = PlanAssignmentRemoteDataSource(gateway, authSessionProvider),
            userRemoteDataSource = userRemote
        )
        gateway.preCommitHook = { delay(25) }

        val dateA = utcMillis(2026, 10, 22, 6, 0)
        val dateB = utcMillis(2026, 10, 22, 19, 0)
        val asgA = PlanAssignment("as_conc_a", "plan_c1", "admin_east", "supeast1", "sch_east_1", dateA, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        val asgB = PlanAssignment("as_conc_b", "plan_c2", "admin_east", "supeast1", "sch_east_1", dateB, PlanAssignmentStatus.UPCOMING, 1, null, 100L)

        val (resA, resB) = coroutineScope {
            val jobA = async(Dispatchers.Default) { repoA.createAssignment(asgA, historyId = "hc_1") }
            val jobB = async(Dispatchers.Default) { repoB.createAssignment(asgB, historyId = "hc_2") }
            jobA.await() to jobB.await()
        }

        val allResults = listOf(resA, resB)
        assertEquals(1, allResults.count { it.isSuccess })
        assertEquals(1, allResults.count { it.exceptionOrNull() is PlanRemoteConflictException })
        assertEquals(1, gateway.assignments.size)
        assertEquals(1, db.planAssignmentDao().getAllAssignments().first().size)
    }

    @Test
    fun batch2_userDirectoryAndReferenceCacheRefresh_syncsDeletionsAndPreservesCacheOnNetworkError() = runBlocking {
        setAuthenticated("gen01", "uid_gen01")
        val userRepo = UserRepositoryImpl(db.userDao(), authSessionProvider, userRemote)

        val supNew = User(
            uid = "uid_supeast3",
            employeeId = "supeast3",
            fullName = "موجه شرق الجديد",
            role = UserRole.SUPERVISOR,
            administrationId = "admin_east",
            specialization = "علوم",
            phone = "0100009999",
            internalEmail = "emp.supeast3@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = 100L
        )
        // Server has gen01, mgreast, supeast1, supeast3 (supeast2 removed)
        userRemote.directoryUsers = listOf(
            User("uid_gen01", "gen01", "المدير العام", UserRole.GENERAL_ADMIN, "ALL", null, null, "emp.gen01@system.internal", true, true, 100L),
            User("uid_mgreast", "mgreast", "مدير شرق", UserRole.ADMINISTRATION_MANAGER, "admin_east", null, null, "emp.mgreast@system.internal", true, true, 100L),
            User("uid_supeast1", "supeast1", "موجه شرق 1 المحدث", UserRole.SUPERVISOR, "admin_east", null, null, "emp.supeast1@system.internal", true, true, 100L),
            supNew
        )
        assertTrue(userRepo.refreshUsers().isSuccess)

        val refreshedSupIds = userRepo.getUsers(UserRole.SUPERVISOR, "admin_east").first().map { it.employeeId }.toSet()
        assertEquals(setOf("supeast1", "supeast3"), refreshedSupIds)
        assertEquals("موجه شرق 1 المحدث", db.userDao().getUser("supeast1")?.fullName)
        assertNull(db.userDao().getUser("supeast2"))

        // Network failure during subsequent refresh preserves Room user directory
        userRemote.fetchUsersError = UserDirectoryNetworkException("offline")
        assertTrue(userRepo.refreshUsers().exceptionOrNull() is UserDirectoryNetworkException)
        assertEquals(setOf("supeast1", "supeast3"), userRepo.getUsers(UserRole.SUPERVISOR, "admin_east").first().map { it.employeeId }.toSet())

        // Atomic Room DAO replacement for administrations & scoped schools preserves other administrations
        db.supervisionDao().insertAdministration(AdministrationEntity("admin_east", "شرق", "أ", "", true))
        db.supervisionDao().insertAdministration(AdministrationEntity("admin_removed", "محذوفة", "ب", "", true))
        db.supervisionDao().replaceAllAdministrations(
            listOf(AdministrationEntity("admin_east", "شرق محدثة", "أ", "", true))
        )
        val adminsAfter = db.supervisionDao().getAdministrations().first()
        assertEquals(listOf("admin_east"), adminsAfter.map { it.administrationId })
        assertEquals("شرق محدثة", adminsAfter.single().name)

        db.supervisionDao().insertSchool(SchoolEntity("sch_e_old", "قديمة", "SCHOOL", "admin_east", "", 30.0, 31.0, true))
        db.supervisionDao().insertSchool(SchoolEntity("sch_w_keep", "غرب باقية", "SCHOOL", "admin_west", "", 30.0, 31.0, true))
        db.supervisionDao().replaceSchoolsForAdministration(
            "admin_east",
            listOf(SchoolEntity("sch_e_new", "جديدة", "SCHOOL", "admin_east", "", 30.0, 31.0, true))
        )
        val allSchools = db.supervisionDao().getAllSchools().first().map { it.schoolId }.toSet()
        assertEquals(setOf("sch_e_new", "sch_w_keep"), allSchools)
    }

    @Test
    fun phase4_batch2_twoIndependentDeviceRepositories_raceWithBarrier_enforcesDeterministicLock() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")
        putRemotePlan("plan_dev_a", "admin_east", "supeast1", month = 10, year = 2026)
        putRemotePlan("plan_dev_b", "admin_east", "supeast1", month = 11, year = 2026)

        val db2 = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        try {
            seedStaffToDb(db2, "mgreast", "uid_mgreast", "مدير شرق", UserRole.ADMINISTRATION_MANAGER, "admin_east")
            val device1Repo = PlanAssignmentRepositoryImpl(
                planAssignmentDao = db.planAssignmentDao(),
                userDao = db.userDao(),
                authSessionProvider = authSessionProvider,
                planAssignmentRemoteDataSource = PlanAssignmentRemoteDataSource(gateway, authSessionProvider),
                userRemoteDataSource = userRemote
            )
            val device2Repo = PlanAssignmentRepositoryImpl(
                planAssignmentDao = db2.planAssignmentDao(),
                userDao = db2.userDao(),
                authSessionProvider = authSessionProvider,
                planAssignmentRemoteDataSource = PlanAssignmentRemoteDataSource(gateway, authSessionProvider),
                userRemoteDataSource = userRemote
            )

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

            val dayEarly = utcMillis(2026, 10, 22, 0, 30)
            val dayLate = utcMillis(2026, 10, 22, 23, 30)
            val asg1 = PlanAssignment("as_dev_repo_1", "plan_dev_a", "admin_east", "supeast1", "sch_east_1", dayEarly, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
            val asg2 = PlanAssignment("as_dev_repo_2", "plan_dev_b", "admin_east", "supeast1", "sch_east_1", dayLate, PlanAssignmentStatus.UPCOMING, 1, null, 100L)

            val (res1, res2) = coroutineScope {
                val j1 = async(Dispatchers.Default) { device1Repo.createAssignment(asg1, historyId = "hd_1") }
                val j2 = async(Dispatchers.Default) { device2Repo.createAssignment(asg2, historyId = "hd_2") }
                j1.await() to j2.await()
            }

            assertEquals(1, listOf(res1, res2).count { it.isSuccess })
            assertEquals(1, listOf(res1, res2).count { it.exceptionOrNull() is PlanRemoteConflictException })
            assertEquals(1, gateway.assignments.size)
        } finally {
            db2.close()
        }
    }

    @Test
    fun phase4_batch2_firestoreSuccessFollowedByRoomFailure_returnsSuccessAndFlushesPendingSync() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")
        putRemotePlan("plan_room_fail", "admin_east", "supeast1", month = 10, year = 2026)

        var failPlanRoomWrite = true
        val flakyPlanDao = object : MonthlyPlanDao by db.monthlyPlanDao() {
            override suspend fun insertMonthlyPlan(plan: MonthlyPlanEntity) {
                if (failPlanRoomWrite) throw SQLiteException("Simulated Room disk full for plan")
                db.monthlyPlanDao().insertMonthlyPlan(plan)
            }
        }
        var failAssignmentRoomWrite = true
        val flakyAssignmentDao = object : PlanAssignmentDao by db.planAssignmentDao() {
            override suspend fun reconcileServerCommittedAssignment(assignment: PlanAssignmentEntity) {
                if (failAssignmentRoomWrite) throw SQLiteException("Simulated Room disk full for assignment")
                db.planAssignmentDao().reconcileServerCommittedAssignment(assignment)
            }
        }

        val resilientPlanRepo = MonthlyPlanRepositoryImpl(
            monthlyPlanDao = flakyPlanDao,
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            monthlyPlanRemoteDataSource = MonthlyPlanRemoteDataSource(gateway, authSessionProvider),
            userRemoteDataSource = userRemote
        )
        val resilientAsgRepo = PlanAssignmentRepositoryImpl(
            planAssignmentDao = flakyAssignmentDao,
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            planAssignmentRemoteDataSource = PlanAssignmentRemoteDataSource(gateway, authSessionProvider),
            userRemoteDataSource = userRemote
        )

        val plan = MonthlyPlan("plan_rf_1", 11, 2026, "admin_east", "supeast2", MonthlyPlanStatus.DRAFT, 1, "ملاحظة", "mgreast", 10L, 10L)
        val createdPlanRes = resilientPlanRepo.createMonthlyPlan(plan, historyId = "h_rf_p1")
        assertTrue("Cloud-committed plan creation must return success despite Room write error", createdPlanRes.isSuccess)
        assertNotNull(gateway.plans["plan_rf_1"])
        assertNull(db.monthlyPlanDao().getMonthlyPlanById("plan_rf_1"))

        val day = utcMillis(2026, 10, 14, 12, 0)
        val asg = PlanAssignment("as_rf_1", "plan_room_fail", "admin_east", "supeast1", "sch_east_1", day, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        val createdAsgRes = resilientAsgRepo.createAssignment(asg, historyId = "h_rf_a1")
        assertTrue("Cloud-committed assignment creation must return success despite Room write error", createdAsgRes.isSuccess)
        assertNotNull(gateway.assignments["as_rf_1"])
        assertNull(db.planAssignmentDao().getAssignmentById("as_rf_1"))

        // Once Room recovers, refreshing flushes pending commits safely into Room
        failPlanRoomWrite = false
        failAssignmentRoomWrite = false
        assertTrue(resilientPlanRepo.refreshMonthlyPlans().isSuccess)
        assertTrue(resilientAsgRepo.refreshAssignments().isSuccess)
        assertNotNull(db.monthlyPlanDao().getMonthlyPlanById("plan_rf_1"))
        assertNotNull(db.planAssignmentDao().getAssignmentById("as_rf_1"))
    }

    @Test
    fun phase4_batch2_concurrentRefreshAndCreate_preservesConcurrentCommittedWrite() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")
        putRemotePlan("plan_merge_1", "admin_east", "supeast1", month = 10, year = 2026)

        val slowGateway = FakePlanFirestoreGateway().apply {
            users.putAll(gateway.users)
            administrations.putAll(gateway.administrations)
            schools.putAll(gateway.schools)
            plans.putAll(gateway.plans)
        }
        val listGate = CompletableDeferred<Unit>()
        val listStarted = CompletableDeferred<Unit>()
        val controlledRemote = PlanAssignmentRemoteDataSource(
            object : PlanFirestoreGateway by slowGateway {
                override suspend fun listPlanAssignmentDocuments(
                    planId: String?,
                    administrationId: String?,
                    supervisorId: String?
                ): List<RawPlanAssignmentDocument> {
                    val snapshot = slowGateway.listPlanAssignmentDocuments(planId, administrationId, supervisorId)
                    listStarted.complete(Unit)
                    listGate.await()
                    return snapshot
                }
            },
            authSessionProvider
        )
        val repo = PlanAssignmentRepositoryImpl(
            planAssignmentDao = db.planAssignmentDao(),
            userDao = db.userDao(),
            authSessionProvider = authSessionProvider,
            planAssignmentRemoteDataSource = controlledRemote,
            userRemoteDataSource = userRemote
        )

        val refreshJob = coroutineScope {
            val job = async(Dispatchers.Default) { repo.refreshAssignments() }
            listStarted.await()

            val day = utcMillis(2026, 10, 15, 11, 0)
            val newAsg = PlanAssignment("as_concurrent_created", "plan_merge_1", "admin_east", "supeast1", "sch_east_1", day, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
            assertTrue(repo.createAssignment(newAsg, historyId = "h_cm_1").isSuccess)

            listGate.complete(Unit)
            job.await()
        }
        assertTrue(refreshJob.isSuccess)
        assertNotNull(
            "Concurrent create committed after refresh read must NOT be wiped by stale replaceAssignments",
            db.planAssignmentDao().getAssignmentById("as_concurrent_created")
        )
    }

    @Test
    fun phase4_batch2_legacyNullOwnershipAssignments_failConflictCheckClosedAndBackfillSafely() = runBlocking {
        db.monthlyPlanDao().insertMonthlyPlan(planEntity("plan_leg_own", "admin_east", "supeast1", month = 10))
        val day = utcMillis(2026, 10, 19, 12, 0)
        // Legacy assignment with NULL administrationId & supervisorId linked to plan_leg_own
        db.planAssignmentDao().insertAssignment(
            assignmentEntity("as_leg_linked", "plan_leg_own", adminId = null, supervisorId = null, schoolId = "sch_east_1", targetDate = day)
        )
        // Orphan legacy assignment whose plan is missing in monthly_plans
        db.planAssignmentDao().insertAssignment(
            assignmentEntity("as_leg_orphan", "plan_missing", adminId = null, supervisorId = null, schoolId = "sch_east_2", targetDate = day)
        )

        // Same-day assignment for sch_east_1 MUST be blocked by linked NULL-ownership legacy row (via LEFT JOIN)
        assertFalse(
            db.planAssignmentDao().upsertAssignmentIfNoCalendarDayConflict(
                assignmentEntity("as_dup_linked", "plan_leg_own", "admin_east", "supeast1", "sch_east_1", day)
            )
        )
        // Same-day assignment for sch_east_2 MUST fail closed due to unresolvable NULL-ownership orphan row
        assertFalse(
            db.planAssignmentDao().upsertAssignmentIfNoCalendarDayConflict(
                assignmentEntity("as_dup_orphan", "plan_leg_own", "admin_east", "supeast1", "sch_east_2", day)
            )
        )

        // Backfill resolves linked row from its parent plan WITHOUT inventing values for orphan row
        assertEquals(1, db.planAssignmentDao().backfillLegacyPlanAssignmentsOwnership())
        assertEquals(1, db.planAssignmentDao().countUnresolvableLegacyAssignments())
        val repaired = db.planAssignmentDao().getAssignmentById("as_leg_linked")!!
        assertEquals("admin_east", repaired.administrationId)
        assertEquals("supeast1", repaired.supervisorId)
        val orphanAfter = db.planAssignmentDao().getAssignmentById("as_leg_orphan")!!
        assertNull(orphanAfter.administrationId)
        assertNull(orphanAfter.supervisorId)
    }

    @Test
    fun phase4_batch2_adminNotesUnchangedWithEmptyString_preservesNotesAndAdvancesUpdatedAt() = runBlocking {
        setAuthenticated("mgreast", "uid_mgreast")
        val initial = MonthlyPlan("plan_unchanged_empty", 9, 2026, "admin_east", "supeast1", MonthlyPlanStatus.DRAFT, 1, "ملاحظة أصلية", "mgreast", 10L, 10L)
        val created = monthlyPlanRepository.createMonthlyPlan(initial, historyId = "h_ue_1").getOrThrow()

        val afterStatusChange = monthlyPlanRepository.changeMonthlyPlanStatus(
            planId = "plan_unchanged_empty",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1,
            adminNotes = "",
            historyId = "h_ue_2",
            adminNotesUpdate = AdminNotesUpdate.Unchanged
        ).getOrThrow()

        assertEquals("ملاحظة أصلية", afterStatusChange.adminNotes)
        assertEquals("ملاحظة أصلية", db.monthlyPlanDao().getMonthlyPlanById("plan_unchanged_empty")?.adminNotes)
        assertTrue(afterStatusChange.updatedAt!! > created.updatedAt!!)
    }

    private suspend fun seedStaffToDb(
        targetDb: AppDatabase,
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String
    ) {
        targetDb.userDao().insertUser(
            UserEntity(
                employeeId = employeeId,
                uid = uid,
                fullName = fullName,
                role = role.name,
                administrationId = administrationId,
                specialization = null,
                phone = null,
                internalEmail = "emp.$employeeId@system.internal",
                isActive = true,
                isApproved = true,
                createdAt = 1_780_000_000_000L
            )
        )
    }

    private fun utcMillis(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long {
        return GregorianCalendar(PlanDateUtils.CANONICAL_TIME_ZONE).apply {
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
