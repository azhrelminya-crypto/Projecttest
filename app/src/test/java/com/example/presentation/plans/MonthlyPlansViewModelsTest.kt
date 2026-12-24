package com.example.presentation.plans

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.domain.model.AdminNotesUpdate
import com.google.firebase.firestore.FirebaseFirestoreException
import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.local.MonthlyPlanEntity
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.PlanHistoryEntity
import com.example.data.local.SchoolEntity
import com.example.data.local.UserEntity
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreGateway
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanRemoteNetworkException
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawSchoolReference
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.repository.MonthlyPlanRepositoryImpl
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.PlanHistoryRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.SupervisionRepository
import com.example.domain.usecase.ChangeMonthlyPlanStatusUseCase
import com.example.domain.usecase.CreateMonthlyPlanUseCase
import com.example.domain.usecase.CreatePlanAssignmentUseCase
import com.example.domain.usecase.FetchPlanAssignmentsForPlanUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlanByIdUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.ObservePlanHistoryUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshPlanHistoryUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.domain.usecase.SaveAdministrationUseCase
import com.example.domain.usecase.SaveSchoolUseCase
import com.example.domain.usecase.UpdateMonthlyPlanUseCase
import com.example.domain.usecase.UpdatePlanAssignmentUseCase
import com.example.presentation.admin.GeneralAdminAdministrationsViewModel
import com.example.presentation.admin.SchoolsViewModel
import com.example.security.PlanDateUtils
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class MonthlyPlansViewModelsTest {

    private val testDispatcher = StandardTestDispatcher()

    private lateinit var context: Context
    private lateinit var db: AppDatabase

    private val now = System.currentTimeMillis()
    private val nowTs = Timestamp(Date(now))

    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val testAuthSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? {
            return (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session
        }

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private class FakePlanFirestoreGateway : PlanFirestoreGateway {
        val users = mutableMapOf<String, RemoteUserSnapshotData>()
        val administrations = mutableMapOf<String, RawAdministrationReference>()
        val schools = mutableMapOf<String, RawSchoolReference>()
        val plans = linkedMapOf<String, RawMonthlyPlanDocument>()
        val assignments = linkedMapOf<String, RawPlanAssignmentDocument>()
        val histories = linkedMapOf<String, RawPlanHistoryDocument>()
        val assignmentLocks = linkedMapOf<String, com.example.data.remote.RawAssignmentLockDocument>()
        val monthlyPlanLocks = linkedMapOf<String, com.example.data.remote.RawMonthlyPlanLockDocument>()

        var listPlansError: Throwable? = null
        var listAssignmentsError: Throwable? = null
        var listHistoryError: Throwable? = null
        var runTransactionError: Throwable? = null

        var delayMillis: Long = 0L

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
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
            return plans[planId]
        }

        override suspend fun listMonthlyPlanDocuments(
            administrationId: String?,
            supervisorId: String?
        ): List<RawMonthlyPlanDocument> {
            if (delayMillis > 0) delay(delayMillis)
            listPlansError?.let { throw it }
            return plans.values.filter { doc ->
                (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? {
            return assignments[assignmentId]
        }

        override suspend fun listPlanAssignmentDocuments(
            planId: String?,
            administrationId: String?,
            supervisorId: String?
        ): List<RawPlanAssignmentDocument> {
            if (delayMillis > 0) delay(delayMillis)
            listAssignmentsError?.let { throw it }
            return assignments.values.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId) &&
                    (supervisorId == null || doc.supervisorId == supervisorId)
            }
        }

        override suspend fun listPlanHistoryDocuments(
            planId: String?,
            administrationId: String?
        ): List<RawPlanHistoryDocument> {
            if (delayMillis > 0) delay(delayMillis)
            listHistoryError?.let { throw it }
            return histories.values.filter { doc ->
                (planId == null || doc.planId == planId) &&
                    (administrationId == null || doc.administrationId == administrationId)
            }
        }

        var serverClockMillis: Long = maxOf(System.currentTimeMillis() + 10_000L, 1_785_000_000_000L)
        var maxTransactionAttempts: Int = 5
        private val commitLock = Any()

        private fun resolveTimestamp(raw: Any?): Any? {
            return if (raw == com.google.firebase.firestore.FieldValue.serverTimestamp()) {
                synchronized(commitLock) {
                    serverClockMillis += 1000L
                    Timestamp(Date(serverClockMillis))
                }
            } else {
                raw
            }
        }

        override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
            if (delayMillis > 0) delay(delayMillis)
            runTransactionError?.let { throw it }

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
                        return users[employeeId] ?: RemoteUserSnapshotData(
                            exists = false, uid = null, employeeId = null, fullName = null, roleRaw = null,
                            administrationId = null, specialization = null, phone = null, internalEmail = null,
                            isActive = null, isApproved = null, rawCreatedAt = null
                        )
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
                            schoolId = data["schoolId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            administrationId = data["administrationId"] as? String,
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
                            hasCompletedVisitIdField = if (data.containsKey("completedVisitId")) true else prev.hasCompletedVisitIdField,
                            completedVisitIdRaw = if (data.containsKey("completedVisitId")) data["completedVisitId"] else prev.completedVisitIdRaw,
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
    }

    private class FakeUserDirectoryRemoteSource(
        private val gateway: FakePlanFirestoreGateway
    ) : UserDirectoryRemoteSource {
        var directoryUsers: List<User>? = null
        var fetchUsersError: Throwable? = null

        override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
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
            val source = directoryUsers ?: return Result.success(emptyList())
            val scoped = when (requesterRole) {
                UserRole.GENERAL_ADMIN -> source
                UserRole.ADMINISTRATION_MANAGER -> source.filter {
                    it.role == UserRole.SUPERVISOR && it.administrationId == requesterAdministrationId
                }
                UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> emptyList()
            }
            return Result.success(scoped)
        }
    }

    private lateinit var fakePlanGateway: FakePlanFirestoreGateway
    private lateinit var userRemote: FakeUserDirectoryRemoteSource
    private lateinit var planRemoteDataSource: MonthlyPlanRemoteDataSource
    private lateinit var assignmentRemoteDataSource: PlanAssignmentRemoteDataSource
    private lateinit var historyRemoteDataSource: PlanHistoryRemoteDataSource

    private lateinit var planRepo: MonthlyPlanRepositoryImpl
    private lateinit var assignmentRepo: PlanAssignmentRepositoryImpl
    private lateinit var historyRepo: PlanHistoryRepositoryImpl
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var supervisionRepo: SupervisionRepositoryImpl

    // UseCases
    private lateinit var observeMonthlyPlansUseCase: ObserveMonthlyPlansUseCase
    private lateinit var observeMonthlyPlanByIdUseCase: ObserveMonthlyPlanByIdUseCase
    private lateinit var refreshMonthlyPlansUseCase: RefreshMonthlyPlansUseCase
    private lateinit var createMonthlyPlanUseCase: CreateMonthlyPlanUseCase
    private lateinit var updateMonthlyPlanUseCase: UpdateMonthlyPlanUseCase
    private lateinit var changeMonthlyPlanStatusUseCase: ChangeMonthlyPlanStatusUseCase

    private lateinit var observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase
    private lateinit var fetchPlanAssignmentsForPlanUseCase: FetchPlanAssignmentsForPlanUseCase
    private lateinit var createPlanAssignmentUseCase: CreatePlanAssignmentUseCase
    private lateinit var updatePlanAssignmentUseCase: UpdatePlanAssignmentUseCase

    private lateinit var observePlanHistoryUseCase: ObservePlanHistoryUseCase
    private lateinit var refreshPlanHistoryUseCase: RefreshPlanHistoryUseCase

    private lateinit var getAdministrationsUseCase: GetAdministrationsUseCase
    private lateinit var getUsersUseCase: GetUsersUseCase
    private lateinit var getSchoolsUseCase: GetSchoolsUseCase

    // Test Users with valid internal emails conforming to emp.<id>@system.internal
    private val adminUser = User(
        uid = "uid_gen01",
        employeeId = "gen01",
        fullName = "المدير العام",
        role = UserRole.GENERAL_ADMIN,
        administrationId = "ALL",
        specialization = null,
        phone = "0100000001",
        internalEmail = "emp.gen01@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    private val managerUser = User(
        uid = "uid_mgreast",
        employeeId = "mgreast",
        fullName = "مدير إدارة شرق",
        role = UserRole.ADMINISTRATION_MANAGER,
        administrationId = "admin_east",
        specialization = null,
        phone = "0100000002",
        internalEmail = "emp.mgreast@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    private val supervisorUser = User(
        uid = "uid_supeast1",
        employeeId = "supeast1",
        fullName = "موجه شرق الأول",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_east",
        specialization = "لغة عربية",
        phone = "0100000003",
        internalEmail = "emp.supeast1@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    private val supervisorWestUser = User(
        uid = "uid_supwest1",
        employeeId = "supwest1",
        fullName = "موجه غرب الأول",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_west",
        specialization = "رياضيات",
        phone = "0100000004",
        internalEmail = "emp.supwest1@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        fakePlanGateway = FakePlanFirestoreGateway()
        userRemote = FakeUserDirectoryRemoteSource(fakePlanGateway)

        planRemoteDataSource = MonthlyPlanRemoteDataSource(fakePlanGateway, testAuthSessionProvider)
        assignmentRemoteDataSource = PlanAssignmentRemoteDataSource(fakePlanGateway, testAuthSessionProvider)
        historyRemoteDataSource = PlanHistoryRemoteDataSource(fakePlanGateway, testAuthSessionProvider)

        userRepo = UserRepositoryImpl(
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            userRemoteDataSource = userRemote
        )

        supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = testAuthSessionProvider
        )

        planRepo = MonthlyPlanRepositoryImpl(
            monthlyPlanDao = db.monthlyPlanDao(),
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            monthlyPlanRemoteDataSource = planRemoteDataSource,
            userRemoteDataSource = userRemote
        )

        assignmentRepo = PlanAssignmentRepositoryImpl(
            planAssignmentDao = db.planAssignmentDao(),
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            planAssignmentRemoteDataSource = assignmentRemoteDataSource,
            userRemoteDataSource = userRemote
        )

        historyRepo = PlanHistoryRepositoryImpl(
            planHistoryDao = db.planHistoryDao(),
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            planHistoryRemoteDataSource = historyRemoteDataSource,
            userRemoteDataSource = userRemote
        )

        runBlocking {
            listOf(adminUser, managerUser, supervisorUser, supervisorWestUser).forEach { u ->
                db.userDao().insertUser(
                    UserEntity(
                        employeeId = u.employeeId,
                        uid = u.uid,
                        fullName = u.fullName,
                        role = u.role.name,
                        administrationId = u.administrationId,
                        specialization = u.specialization,
                        phone = u.phone,
                        internalEmail = u.internalEmail,
                        isActive = u.isActive,
                        isApproved = u.isApproved,
                        createdAt = u.createdAt
                    )
                )
                fakePlanGateway.users[u.employeeId] = RemoteUserSnapshotData(
                    exists = true,
                    uid = u.uid,
                    employeeId = u.employeeId,
                    fullName = u.fullName,
                    roleRaw = u.role.name,
                    administrationId = u.administrationId,
                    specialization = u.specialization,
                    phone = u.phone,
                    internalEmail = u.internalEmail,
                    isActive = u.isActive,
                    isApproved = u.isApproved,
                    rawCreatedAt = nowTs
                )
            }

            db.supervisionDao().insertAdministration(
                AdministrationEntity("admin_east", "إدارة شرق التعليمية", "مدير شرق", "info@east.gov.eg", true)
            )
            db.supervisionDao().insertAdministration(
                AdministrationEntity("admin_west", "إدارة غرب التعليمية", "مدير غرب", "info@west.gov.eg", true)
            )
            fakePlanGateway.administrations["admin_east"] = RawAdministrationReference(true, "admin_east", true)
            fakePlanGateway.administrations["admin_west"] = RawAdministrationReference(true, "admin_west", true)

            db.supervisionDao().insertSchool(
                SchoolEntity("sch_east_1", "مدرسة النور شرق", "ابتدائي", "admin_east", "شارع التحرير", 30.0, 31.0, true)
            )
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_east_2", "مدرسة الفتح شرق", "إعدادي", "admin_east", "شارع الجمهورية", 30.1, 31.1, true)
            )
            fakePlanGateway.schools["sch_east_1"] = RawSchoolReference(true, "sch_east_1", "admin_east", true)
            fakePlanGateway.schools["sch_east_2"] = RawSchoolReference(true, "sch_east_2", "admin_east", true)
        }

        observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo)
        observeMonthlyPlanByIdUseCase = ObserveMonthlyPlanByIdUseCase(planRepo)
        refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(planRepo)
        createMonthlyPlanUseCase = CreateMonthlyPlanUseCase(planRepo)
        updateMonthlyPlanUseCase = UpdateMonthlyPlanUseCase(planRepo)
        changeMonthlyPlanStatusUseCase = ChangeMonthlyPlanStatusUseCase(planRepo)

        observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(assignmentRepo)
        fetchPlanAssignmentsForPlanUseCase = FetchPlanAssignmentsForPlanUseCase(assignmentRepo)
        createPlanAssignmentUseCase = CreatePlanAssignmentUseCase(assignmentRepo)
        updatePlanAssignmentUseCase = UpdatePlanAssignmentUseCase(assignmentRepo)

        observePlanHistoryUseCase = ObservePlanHistoryUseCase(historyRepo)
        refreshPlanHistoryUseCase = RefreshPlanHistoryUseCase(historyRepo)

        getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepo)
        getUsersUseCase = GetUsersUseCase(userRepo)
        getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo)

        setSessionUser(adminUser)
    }

    private fun setSessionUser(user: User) {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession(
                uid = user.uid,
                email = user.internalEmail,
                sessionEpoch = 1L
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
        adminNotes: String? = null,
        createdBy: String = "gen01"
    ) {
        fakePlanGateway.plans[planId] = RawMonthlyPlanDocument(
            documentId = planId,
            planId = planId,
            monthRaw = month,
            yearRaw = year,
            administrationId = adminId,
            supervisorId = supervisorId,
            status = status,
            versionRaw = version,
            hasAdminNotesField = adminNotes != null,
            adminNotesRaw = adminNotes,
            createdBy = createdBy,
            rawCreatedAt = nowTs,
            rawUpdatedAt = nowTs
        )
    }

    private fun putRemoteAssignment(
        assignmentId: String,
        planId: String,
        adminId: String,
        supervisorId: String,
        schoolId: String,
        targetDate: Long,
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Int = 1,
        completedVisitId: String? = null
    ) {
        fakePlanGateway.assignments[assignmentId] = RawPlanAssignmentDocument(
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
            rawUpdatedAt = nowTs
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    // -------------------------------------------------------------------------
    // 1. GENERAL_ADMIN Tests
    // -------------------------------------------------------------------------
    @Test
    fun testGeneralAdminCanManageAllAdministrationsAndTransitions() = runTest {
        setSessionUser(adminUser)
        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        vm.setAdministrationFilter("admin_east")
        assertEquals("admin_east", vm.uiState.value.selectedAdministrationFilter)

        vm.setAdministrationFilter(null)
        assertNull(vm.uiState.value.selectedAdministrationFilter)

        vm.openCreateDialog()
        assertTrue(vm.uiState.value.isCreateDialogVisible)

        vm.onCreatePlanIdChange("plan_east_01")
        vm.onCreateMonthChange(10)
        vm.onCreateYearChange(2026)
        vm.onCreateAdministrationChange("admin_east")
        vm.onCreateSupervisorChange("supeast1")
        vm.onCreateStatusChange(MonthlyPlanStatus.DRAFT)
        vm.onCreateAdminNotesChange("خطة الفصل الدراسي الأول")

        vm.submitCreatePlan()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isCreateDialogVisible)
        assertNotNull(vm.uiState.value.successMessage)
        assertNull(vm.uiState.value.createFormError)

        val created = vm.uiState.value.plans.find { it.planId == "plan_east_01" }
        assertNotNull(created)
        assertEquals(MonthlyPlanStatus.DRAFT, created?.status)
        assertEquals("admin_east", created?.administrationId)

        vm.openChangeStatusDialog(created!!)
        assertTrue(vm.uiState.value.isChangeStatusDialogVisible)
        vm.onTargetStatusSelected(MonthlyPlanStatus.PENDING_APPROVAL)
        vm.onStatusAdminNotesChange("تم تقديم الخطة للاعتماد")
        vm.submitChangePlanStatus()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isChangeStatusDialogVisible)
        val updated = vm.uiState.value.plans.find { it.planId == "plan_east_01" }
        assertEquals(MonthlyPlanStatus.PENDING_APPROVAL, updated?.status)
    }

    // -------------------------------------------------------------------------
    // 2. ADMINISTRATION_MANAGER Tests
    // -------------------------------------------------------------------------
    @Test
    fun testAdministrationManagerLockedToTheirAdministration() = runTest {
        setSessionUser(managerUser)
        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = managerUser,
            initialAdministrationFilter = managerUser.administrationId
        )
        advanceUntilIdle()

        assertEquals("admin_east", vm.uiState.value.selectedAdministrationFilter)

        vm.setAdministrationFilter("admin_west")
        assertEquals("admin_east", vm.uiState.value.selectedAdministrationFilter)

        vm.openCreateDialog()
        assertEquals("admin_east", vm.uiState.value.createPlanAdministrationId)

        vm.onCreateAdministrationChange("admin_west")
        assertEquals("admin_east", vm.uiState.value.createPlanAdministrationId)

        vm.onCreatePlanIdChange("plan_mgr_east_01")
        vm.onCreateMonthChange(11)
        vm.onCreateYearChange(2026)
        vm.onCreateSupervisorChange("supeast1")
        vm.onCreateAdminNotesChange("ملاحظات مدير إدارة شرق")
        vm.submitCreatePlan()
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.successMessage)
        val plan = vm.uiState.value.plans.find { it.planId == "plan_mgr_east_01" }
        assertNotNull(plan)
        assertEquals("admin_east", plan?.administrationId)
    }

    // -------------------------------------------------------------------------
    // 3. SUPERVISOR View-Only & Restrictions Tests
    // -------------------------------------------------------------------------
    @Test
    fun testSupervisorRestrictedToViewOnlyAndCannotPerformAdministrativeActions() = runTest {
        setSessionUser(supervisorUser)

        runBlocking {
            putRemotePlan("plan_sup_east", "admin_east", "supeast1")
            putRemotePlan("plan_sup_west", "admin_west", "supwest1")
            db.monthlyPlanDao().insertMonthlyPlans(listOf(
                MonthlyPlanEntity(
                    planId = "plan_sup_east",
                    month = 10,
                    year = 2026,
                    administrationId = "admin_east",
                    supervisorId = "supeast1",
                    status = MonthlyPlanStatus.APPROVED,
                    version = 1,
                    adminNotes = null,
                    createdBy = "gen01",
                    createdAt = now,
                    updatedAt = now
                ),
                MonthlyPlanEntity(
                    planId = "plan_sup_west",
                    month = 10,
                    year = 2026,
                    administrationId = "admin_west",
                    supervisorId = "supwest1",
                    status = MonthlyPlanStatus.APPROVED,
                    version = 1,
                    adminNotes = null,
                    createdBy = "gen01",
                    createdAt = now,
                    updatedAt = now
                )
            ))
        }

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = supervisorUser,
            initialAdministrationFilter = supervisorUser.administrationId
        )
        advanceUntilIdle()

        assertEquals("admin_east", vm.uiState.value.selectedAdministrationFilter)
        assertEquals("supeast1", vm.uiState.value.selectedSupervisorFilter)

        val visiblePlans = vm.uiState.value.plans
        assertEquals(1, visiblePlans.size)
        assertEquals("plan_sup_east", visiblePlans.first().planId)

        vm.onCreatePlanIdChange("plan_hack_01")
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertNull(db.monthlyPlanDao().getMonthlyPlanById("plan_hack_01"))

        vm.openChangeStatusDialog(visiblePlans.first())
        vm.onTargetStatusSelected(MonthlyPlanStatus.COMPLETED)
        vm.submitChangePlanStatus()
        advanceUntilIdle()
        assertEquals(MonthlyPlanStatus.APPROVED, db.monthlyPlanDao().getMonthlyPlanById("plan_sup_east")?.status)
    }

    // -------------------------------------------------------------------------
    // 4. Plan Assignments ViewModel Tests (Add, Edit, Validations, Supervisor Block)
    // -------------------------------------------------------------------------
    @Test
    fun testPlanAssignmentsManagementAndSupervisorBlocked() = runTest {
        putRemotePlan("plan_east_01", "admin_east", "supeast1")
        setSessionUser(managerUser)

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = managerUser,
            planId = "plan_east_01",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        asgVm.openCreateDialog()
        assertTrue(asgVm.uiState.value.isCreateDialogVisible)

        asgVm.onCreateAssignmentIdChange("asg_001")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        val targetDate = Date(126, 9, 15).time
        asgVm.onCreateTargetDateChange(targetDate)
        asgVm.onCreateStatusChange(PlanAssignmentStatus.UPCOMING)

        asgVm.submitCreateAssignment()
        advanceUntilIdle()

        assertNotNull(asgVm.uiState.value.successMessage)
        assertFalse(asgVm.uiState.value.isCreateDialogVisible)
        assertEquals(1, asgVm.uiState.value.assignments.size)
        assertEquals("asg_001", asgVm.uiState.value.assignments.first().assignmentId)

        val supervisorAsgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = supervisorUser,
            planId = "plan_east_01",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        supervisorAsgVm.openCreateDialog()
        assertFalse(supervisorAsgVm.uiState.value.isCreateDialogVisible)
        assertEquals("الموجه لا يملك صلاحية إضافة تكليفات.", supervisorAsgVm.uiState.value.errorMessage)

        supervisorAsgVm.openEditDialog(asgVm.uiState.value.assignments.first())
        assertFalse(supervisorAsgVm.uiState.value.isEditDialogVisible)
        assertEquals("الموجه لا يملك صلاحية تعديل التكليفات.", supervisorAsgVm.uiState.value.errorMessage)
    }

    // -------------------------------------------------------------------------
    // 5. Plan History ViewModel Tests (Supervisor Block & Cross-Admin Block)
    // -------------------------------------------------------------------------
    @Test
    fun testSupervisorStrictlyBlockedFromPlanHistoryEvenWhenRoomHasLocalRecords() = runTest {
        setSessionUser(supervisorUser)

        runBlocking {
            db.planHistoryDao().insertPlanHistories(listOf(
                PlanHistoryEntity(
                    historyId = "hist_01",
                    planId = "plan_sup_east",
                    administrationId = "admin_east",
                    action = "PLAN_CREATED",
                    performedBy = "gen01",
                    details = "إنشاء الخطة مبدئيًا",
                    createdAt = now
                )
            ))
        }

        val histVm = PlanHistoryViewModel(
            observePlanHistoryUseCase = observePlanHistoryUseCase,
            refreshPlanHistoryUseCase = refreshPlanHistoryUseCase,
            currentUser = supervisorUser,
            planId = "plan_sup_east",
            planAdministrationId = "admin_east"
        )
        advanceUntilIdle()

        assertTrue(histVm.uiState.value.isAccessDenied)
        assertEquals("الموجه لا يملك صلاحية الاطلاع على سجل تغييرات الخطط الشهرية.", histVm.uiState.value.errorMessage)
        assertTrue(histVm.uiState.value.historyEntries.isEmpty())

        histVm.refresh()
        advanceUntilIdle()
        assertTrue(histVm.uiState.value.isAccessDenied)
        assertTrue(histVm.uiState.value.historyEntries.isEmpty())
    }

    @Test
    fun testAdministrationManagerBlockedFromOtherAdministrationHistory() = runTest {
        setSessionUser(managerUser)

        val histVm = PlanHistoryViewModel(
            observePlanHistoryUseCase = observePlanHistoryUseCase,
            refreshPlanHistoryUseCase = refreshPlanHistoryUseCase,
            currentUser = managerUser,
            planId = "plan_west_01",
            planAdministrationId = "admin_west"
        )
        advanceUntilIdle()

        assertTrue(histVm.uiState.value.isAccessDenied)
        assertEquals("مدير الإدارة لا يملك صلاحية عرض سجل تغييرات خطة تتبع إدارة تعليمية أخرى.", histVm.uiState.value.errorMessage)
        assertTrue(histVm.uiState.value.historyEntries.isEmpty())
    }

    // -------------------------------------------------------------------------
    // 6. UI States (Loading, Success, Empty, Error)
    // -------------------------------------------------------------------------
    @Test
    fun testUiStatesLoadingSuccessEmptyAndError() = runTest {
        setSessionUser(adminUser)

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        assertTrue(vm.uiState.value.plans.isEmpty())

        vm.openCreateDialog()
        vm.onCreatePlanIdChange("plan_test_01")
        vm.onCreateMonthChange(5)
        vm.onCreateYearChange(2026)
        vm.onCreateAdministrationChange("admin_east")
        vm.onCreateSupervisorChange("supeast1")
        vm.submitCreatePlan()
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.successMessage)
        assertEquals(1, vm.uiState.value.plans.size)

        fakePlanGateway.listPlansError = com.example.data.remote.PlanRemoteNetworkException("Network disconnected")
        vm.refresh()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.errorMessage!!.contains("تعذر الاتصال بالخادم"))
        assertFalse(vm.uiState.value.isRefreshing)

        vm.clearMessages()
        assertNull(vm.uiState.value.errorMessage)
        assertNull(vm.uiState.value.successMessage)
    }

    // -------------------------------------------------------------------------
    // 7. User Switching with Active Flows
    // -------------------------------------------------------------------------
    @Test
    fun testUserSwitchingFlowIsolationWithoutStateBleed() = runTest {
        putRemotePlan("plan_west_secret", "admin_west", "supwest1")
        setSessionUser(adminUser)
        runBlocking {
            db.monthlyPlanDao().insertMonthlyPlans(listOf(
                MonthlyPlanEntity(
                    planId = "plan_west_secret",
                    month = 10,
                    year = 2026,
                    administrationId = "admin_west",
                    supervisorId = "supwest1",
                    status = MonthlyPlanStatus.APPROVED,
                    version = 1,
                    adminNotes = null,
                    createdBy = "gen01",
                    createdAt = now,
                    updatedAt = now
                )
            ))
        }

        val adminVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()
        assertEquals(1, adminVm.uiState.value.plans.size)

        setSessionUser(managerUser)
        val managerVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = managerUser,
            initialAdministrationFilter = managerUser.administrationId
        )
        advanceUntilIdle()

        assertTrue(managerVm.uiState.value.plans.isEmpty())
        assertEquals("admin_east", managerVm.uiState.value.selectedAdministrationFilter)
    }

    // -------------------------------------------------------------------------
    // 8. Refresh Job Cancellation & Stale Response Prevention
    // -------------------------------------------------------------------------
    @Test
    fun testRefreshJobCancellationAndStaleResponsePrevention() = runTest {
        setSessionUser(adminUser)

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        fakePlanGateway.delayMillis = 500L

        vm.refresh()
        testScheduler.runCurrent()
        assertTrue(vm.uiState.value.isRefreshing)

        vm.refresh()
        testScheduler.runCurrent()
        assertTrue(vm.uiState.value.isRefreshing)

        advanceUntilIdle()
        assertFalse(vm.uiState.value.isRefreshing)
    }

    // -------------------------------------------------------------------------
    // 9. Validation Rejections & Invariants
    // -------------------------------------------------------------------------
    @Test
    fun testInvalidPlanAndAssignmentValidationAndDuplicatePrevention() = runTest {
        setSessionUser(adminUser)

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        // 1. Invalid Month
        vm.openCreateDialog()
        vm.onCreatePlanIdChange("plan_valid_id")
        vm.onCreateMonthChange(13)
        vm.onCreateYearChange(2026)
        vm.onCreateAdministrationChange("admin_east")
        vm.onCreateSupervisorChange("supeast1")
        vm.submitCreatePlan()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.createFormError!!.contains("الشهر"))

        // 2. Invalid Year
        vm.onCreateMonthChange(5)
        vm.onCreateYearChange(2010)
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.createFormError!!.contains("السنة"))

        // 3. Duplicate assignment validation
        vm.onCreateYearChange(2026)
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.plans.find { it.planId == "plan_valid_id" })

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = adminUser,
            planId = "plan_valid_id",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 5,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        val targetDate = Date(126, 4, 10).time
        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_valid_1")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        asgVm.onCreateTargetDateChange(targetDate)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()
        assertEquals(1, asgVm.uiState.value.assignments.size)

        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_valid_2")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        asgVm.onCreateTargetDateChange(targetDate)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()

        assertTrue(asgVm.uiState.value.createFormError!!.contains("تمت إضافة هذا المعهد/المدرسة بالفعل ضمن هذه الخطة الشهرية"))
        assertEquals(1, asgVm.uiState.value.assignments.size)

        // 4. Completed assignment editing blocked
        runBlocking {
            db.planAssignmentDao().insertAssignments(listOf(
                PlanAssignmentEntity(
                    assignmentId = "asg_completed",
                    planId = "plan_valid_id",
                    schoolId = "sch_east_2",
                    supervisorId = "supeast1",
                    administrationId = "admin_east",
                    targetDate = targetDate,
                    status = PlanAssignmentStatus.COMPLETED,
                    version = 1,
                    completedVisitId = "visit_123",
                    updatedAt = now
                )
            ))
        }
        advanceUntilIdle()

        val completedAsg = asgVm.uiState.value.assignments.find { it.assignmentId == "asg_completed" }
        assertNotNull(completedAsg)
        asgVm.openEditDialog(completedAsg!!)
        assertFalse(asgVm.uiState.value.isEditDialogVisible)
        assertTrue(asgVm.uiState.value.errorMessage!!.contains("لا يمكن تعديل تكليف مكتمل"))
    }

    // -------------------------------------------------------------------------
    // 10. Inactive & Unapproved Accounts Rejection (Fix 5 & Fix 6)
    // -------------------------------------------------------------------------
    @Test
    fun testInactiveAndUnapprovedUsersAccessDeniedAcrossAllViewModels() = runTest {
        val inactiveUser = User(
            uid = "uid_inactive",
            employeeId = "inactive01",
            fullName = "مستخدم معطل",
            role = UserRole.ADMINISTRATION_MANAGER,
            administrationId = "admin_east",
            specialization = null,
            phone = "0100000005",
            internalEmail = "emp.inactive01@system.internal",
            isActive = false,
            isApproved = true,
            createdAt = now
        )
        setSessionUser(inactiveUser)

        val plansVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = inactiveUser,
            initialAdministrationFilter = inactiveUser.administrationId
        )
        advanceUntilIdle()
        assertTrue(plansVm.uiState.value.isAccessDenied)
        assertTrue(plansVm.uiState.value.plans.isEmpty())

        plansVm.openCreateDialog()
        assertFalse(plansVm.uiState.value.isCreateDialogVisible)

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = inactiveUser,
            planId = "plan_east_01",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()
        assertTrue(asgVm.uiState.value.isAccessDenied)
        assertTrue(asgVm.uiState.value.assignments.isEmpty())
        assertEquals("الحساب الحالي غير نشط أو غير معتمد للوصول إلى تكليفات الخطة.", asgVm.uiState.value.errorMessage)

        asgVm.openCreateDialog()
        assertFalse(asgVm.uiState.value.isCreateDialogVisible)

        val histVm = PlanHistoryViewModel(
            observePlanHistoryUseCase = observePlanHistoryUseCase,
            refreshPlanHistoryUseCase = refreshPlanHistoryUseCase,
            currentUser = inactiveUser,
            planId = "plan_east_01",
            planAdministrationId = "admin_east"
        )
        advanceUntilIdle()
        assertTrue(histVm.uiState.value.isAccessDenied)
        assertTrue(histVm.uiState.value.historyEntries.isEmpty())
        assertEquals("الحساب الحالي غير نشط أو غير معتمد للوصول إلى سجل تغييرات الخطة.", histVm.uiState.value.errorMessage)
    }

    // -------------------------------------------------------------------------
    // 11. Cross-Administration & Wrong Supervisor Guarding (Fix 5)
    // -------------------------------------------------------------------------
    @Test
    fun testPlanAssignmentsAccessDeniedForCrossAdminAndWrongSupervisor() = runTest {
        // Manager of admin_east cannot access plan in admin_west
        setSessionUser(managerUser)
        val crossAdminAsgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = managerUser,
            planId = "plan_west_01",
            planAdministrationId = "admin_west",
            planSupervisorId = "supwest1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()
        assertTrue(crossAdminAsgVm.uiState.value.isAccessDenied)
        assertEquals("مدير الإدارة لا يملك صلاحية عرض تكليفات خطة تتبع إدارة تعليمية أخرى.", crossAdminAsgVm.uiState.value.errorMessage)

        crossAdminAsgVm.openCreateDialog()
        assertFalse(crossAdminAsgVm.uiState.value.isCreateDialogVisible)

        // Supervisor supeast1 cannot access plan belonging to another supervisor
        setSessionUser(supervisorUser)
        val wrongSupAsgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = supervisorUser,
            planId = "plan_east_other",
            planAdministrationId = "admin_east",
            planSupervisorId = "supother",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()
        assertTrue(wrongSupAsgVm.uiState.value.isAccessDenied)
        assertEquals("الموجه لا يملك صلاحية عرض تكليفات خطة موجه آخر.", wrongSupAsgVm.uiState.value.errorMessage)

        wrongSupAsgVm.openCreateDialog()
        assertFalse(wrongSupAsgVm.uiState.value.isCreateDialogVisible)
    }

    // -------------------------------------------------------------------------
    // 12. Active Plan Status Sync & Blocked Assignments When Completed (Fix 4)
    // -------------------------------------------------------------------------
    @Test
    fun testActivePlanStatusSyncAndBlockedAssignmentsWhenCompletedOrCancelled() = runTest {
        putRemotePlan("plan_sync_01", "admin_east", "supeast1")
        setSessionUser(managerUser)

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            currentUser = managerUser,
            planId = "plan_sync_01",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        // Initially APPROVED: dialog opens
        asgVm.openCreateDialog()
        assertTrue(asgVm.uiState.value.isCreateDialogVisible)
        asgVm.closeCreateDialog()

        // Update plan details to COMPLETED
        val completedPlan = MonthlyPlan(
            planId = "plan_sync_01",
            month = 10,
            year = 2026,
            administrationId = "admin_east",
            supervisorId = "supeast1",
            status = MonthlyPlanStatus.COMPLETED,
            version = 2,
            adminNotes = null,
            createdBy = "gen01",
            createdAt = now,
            updatedAt = now
        )
        asgVm.updatePlanDetails(completedPlan)
        advanceUntilIdle()

        assertEquals(MonthlyPlanStatus.COMPLETED, asgVm.uiState.value.planStatus)

        // Adding assignments is now rejected
        asgVm.openCreateDialog()
        assertFalse(asgVm.uiState.value.isCreateDialogVisible)
        assertEquals("لا يمكن إضافة تكليفات لخطة منتهية أو ملغاة.", asgVm.uiState.value.errorMessage)

        // Submitting create assignment also rejected
        asgVm.onCreateAssignmentIdChange("asg_sync_1")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        asgVm.onCreateTargetDateChange(Date(126, 9, 20).time)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()
        assertEquals("لا يمكن إضافة تكليفات لخطة منتهية أو ملغاة.", asgVm.uiState.value.createFormError)
    }

    // -------------------------------------------------------------------------
    // 13. Permission Error vs Network Error Distinction (Fix 7)
    // -------------------------------------------------------------------------
    @Test
    fun testPermissionVsNetworkErrorHandlingPreservesRoomCache() = runTest {
        putRemotePlan("plan_cache_01", "admin_east", "supeast1")
        setSessionUser(managerUser)

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = managerUser,
            initialAdministrationFilter = managerUser.administrationId
        )
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.plans.size)

        // 1. Network error preserves cached plans in UI
        fakePlanGateway.listPlansError = com.example.data.remote.PlanRemoteNetworkException("Network unreachable")
        vm.refresh()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isAccessDenied)
        assertEquals(1, vm.uiState.value.plans.size)
        assertTrue(vm.uiState.value.errorMessage!!.contains("تعذر الاتصال بالخادم"))

        // 2. Permission error clears data and sets isAccessDenied
        fakePlanGateway.listPlansError = com.example.data.remote.PlanRemotePermissionException("Permission revoked")
        vm.refresh()
        advanceUntilIdle()

        assertTrue(vm.uiState.value.isAccessDenied)
        assertTrue(vm.uiState.value.plans.isEmpty())
        assertEquals("Permission revoked", vm.uiState.value.errorMessage)
    }

    // -------------------------------------------------------------------------
    // Batch 2 ViewModel Tests
    // -------------------------------------------------------------------------

    @Test
    fun batch2_rawMonthYearAndDateInputs_rejectInvalidValuesWithoutRetainingStaleNumbers() = runTest {
        setSessionUser(adminUser)
        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null
        )
        advanceUntilIdle()

        vm.openCreateDialog()
        vm.onCreatePlanIdChange("plan_raw_check")
        vm.onCreateAdministrationChange("admin_east")
        vm.onCreateSupervisorChange("supeast1")

        // Set valid values first, then overwrite with invalid raw inputs -> old valid integers must NOT be kept
        vm.onCreateMonthInputChange("6")
        vm.onCreateYearInputChange("2026")
        assertEquals(6, vm.uiState.value.createPlanMonth)
        assertEquals(2026, vm.uiState.value.createPlanYear)

        for (badMonth in listOf("", "abc", "0", "13")) {
            vm.onCreateMonthInputChange(badMonth)
            assertEquals(-1, vm.uiState.value.createPlanMonth)
            vm.submitCreatePlan()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.createFormError!!.contains("الشهر"))
            assertNull(db.monthlyPlanDao().getMonthlyPlanById("plan_raw_check"))
        }

        vm.onCreateMonthInputChange("7")
        for (badYear in listOf("", "2023", "2101", "abcd")) {
            vm.onCreateYearInputChange(badYear)
            assertEquals(-1, vm.uiState.value.createPlanYear)
            vm.submitCreatePlan()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.createFormError!!.contains("السنة"))
            assertNull(db.monthlyPlanDao().getMonthlyPlanById("plan_raw_check"))
        }

        // Valid inputs now create the plan
        vm.onCreateYearInputChange("2026")
        vm.submitCreatePlan()
        advanceUntilIdle()
        val created = db.monthlyPlanDao().getMonthlyPlanById("plan_raw_check")
        assertNotNull(created)

        // Edit dialog rejects invalid raw month/year and preserves existing plan
        val domainPlan = vm.uiState.value.plans.single { it.planId == "plan_raw_check" }
        vm.openEditDialog(domainPlan)
        vm.onEditMonthInputChange("13")
        assertEquals(-1, vm.uiState.value.editPlanMonth)
        vm.submitUpdatePlan()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.editFormError!!.contains("الشهر"))
        assertEquals(7, db.monthlyPlanDao().getMonthlyPlanById("plan_raw_check")?.month)

        // Assignment ViewModel rejects impossible calendar dates such as 2026/02/30 and 2025/02/29
        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = adminUser,
            planId = "plan_raw_check",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 7,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.DRAFT
        )
        advanceUntilIdle()

        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_bad_date")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        for (badDate in listOf("2026/02/30", "2025/02/29", "2026/04/31", "")) {
            asgVm.onCreateTargetDateInputChange(badDate)
            assertEquals(-1L, asgVm.uiState.value.createTargetDateMillis)
            asgVm.submitCreateAssignment()
            advanceUntilIdle()
            assertTrue(asgVm.uiState.value.createFormError!!.contains("تاريخ"))
        }
    }

    @Test
    fun batch2_supervisorAndSchoolFiltering_strictlyRespectsAdminSchoolAndCallerPermissions() = runTest {
        val supEast2 = User(
            uid = "uid_supeast2", employeeId = "supeast2", fullName = "موجه شرق الثاني",
            role = UserRole.SUPERVISOR, administrationId = "admin_east", specialization = "علوم",
            phone = "0100000010", internalEmail = "emp.supeast2@system.internal",
            isActive = true, isApproved = true, createdAt = now
        )
        val supInactive = User(
            uid = "uid_supinact", employeeId = "supinact", fullName = "موجه معطل",
            role = UserRole.SUPERVISOR, administrationId = "admin_east", specialization = "تاريخ",
            phone = "0100000011", internalEmail = "emp.supinact@system.internal",
            isActive = false, isApproved = true, createdAt = now
        )
        val supUnapproved = User(
            uid = "uid_supunapp", employeeId = "supunapp", fullName = "موجه غير معتمد",
            role = UserRole.SUPERVISOR, administrationId = "admin_east", specialization = "جغرافيا",
            phone = "0100000012", internalEmail = "emp.supunapp@system.internal",
            isActive = true, isApproved = false, createdAt = now
        )

        runBlocking {
            listOf(supEast2, supInactive, supUnapproved).forEach { u ->
                db.userDao().insertUser(
                    UserEntity(u.employeeId, u.uid, u.fullName, u.role.name, u.administrationId, u.specialization, u.phone, u.internalEmail, u.isActive, u.isApproved, u.createdAt)
                )
            }
            db.supervisionDao().insertSchool(
                SchoolEntity("sch_west_1", "مدرسة غرب 1", "SCHOOL", "admin_west", "غرب", 30.2, 31.2, true)
            )
            fakePlanGateway.schools["sch_west_1"] = RawSchoolReference(true, "sch_west_1", "admin_west", true)

            putRemotePlan("p_e1", "admin_east", "supeast1", month = 10, year = 2026)
            putRemotePlan("p_e2", "admin_east", "supeast2", month = 10, year = 2026)
            putRemotePlan("p_w1", "admin_west", "supwest1", month = 10, year = 2026)

            val dayMillis = utcMillis(2026, 10, 15, 12, 0)
            putRemoteAssignment("a_e1", "p_e1", "admin_east", "supeast1", "sch_east_1", dayMillis)
            putRemoteAssignment("a_e2", "p_e2", "admin_east", "supeast2", "sch_east_2", dayMillis)
            putRemoteAssignment("a_w1", "p_w1", "admin_west", "supwest1", "sch_west_1", dayMillis)

            db.planAssignmentDao().insertAssignments(
                listOf(
                    PlanAssignmentEntity(
                        assignmentId = "a_e1",
                        planId = "p_e1",
                        administrationId = "admin_east",
                        supervisorId = "supeast1",
                        schoolId = "sch_east_1",
                        targetDate = dayMillis,
                        status = PlanAssignmentStatus.UPCOMING,
                        version = 1,
                        completedVisitId = null,
                        updatedAt = now
                    ),
                    PlanAssignmentEntity(
                        assignmentId = "a_e2",
                        planId = "p_e2",
                        administrationId = "admin_east",
                        supervisorId = "supeast2",
                        schoolId = "sch_east_2",
                        targetDate = dayMillis,
                        status = PlanAssignmentStatus.UPCOMING,
                        version = 1,
                        completedVisitId = null,
                        updatedAt = now
                    ),
                    PlanAssignmentEntity(
                        assignmentId = "a_w1",
                        planId = "p_w1",
                        administrationId = "admin_west",
                        supervisorId = "supwest1",
                        schoolId = "sch_west_1",
                        targetDate = dayMillis,
                        status = PlanAssignmentStatus.UPCOMING,
                        version = 1,
                        completedVisitId = null,
                        updatedAt = now
                    )
                )
            )
        }

        // 1. GENERAL_ADMIN: admin filter narrows supervisors & schools; school filter narrows filterableSupervisors & plans
        setSessionUser(adminUser)
        val adminVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null,
            getSchoolsUseCase = getSchoolsUseCase,
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase
        )
        advanceUntilIdle()

        // Active & approved supervisors across all admins = supeast1, supeast2, supwest1
        assertEquals(setOf("supeast1", "supeast2", "supwest1"), adminVm.uiState.value.filterableSupervisors.map { it.employeeId }.toSet())

        adminVm.setAdministrationFilter("admin_east")
        advanceUntilIdle()
        assertEquals(setOf("supeast1", "supeast2"), adminVm.uiState.value.filterableSupervisors.map { it.employeeId }.toSet())
        assertEquals(setOf("sch_east_1", "sch_east_2"), adminVm.uiState.value.schools.map { it.schoolId }.toSet())

        adminVm.setSchoolFilter("sch_east_1")
        advanceUntilIdle()
        assertEquals(listOf("supeast1"), adminVm.uiState.value.filterableSupervisors.map { it.employeeId })
        assertEquals(listOf("p_e1"), adminVm.uiState.value.plans.map { it.planId })

        // 2. ADMINISTRATION_MANAGER: cannot see west/inactive/unapproved supervisors, cannot set cross-admin filters
        setSessionUser(managerUser)
        val mgrVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = managerUser,
            initialAdministrationFilter = managerUser.administrationId,
            getSchoolsUseCase = getSchoolsUseCase,
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase
        )
        advanceUntilIdle()

        assertEquals(setOf("supeast1", "supeast2"), mgrVm.uiState.value.filterableSupervisors.map { it.employeeId }.toSet())
        assertEquals(setOf("sch_east_1", "sch_east_2"), mgrVm.uiState.value.schools.map { it.schoolId }.toSet())

        mgrVm.setSupervisorFilter("supwest1")
        assertNull(mgrVm.uiState.value.selectedSupervisorFilter)
        assertNotNull(mgrVm.uiState.value.errorMessage)

        mgrVm.setSchoolFilter("sch_west_1")
        assertNull(mgrVm.uiState.value.selectedSchoolFilter)
        assertNotNull(mgrVm.uiState.value.errorMessage)

        mgrVm.setSupervisorFilter("supeast2")
        advanceUntilIdle()
        assertEquals("supeast2", mgrVm.uiState.value.selectedSupervisorFilter)
        assertEquals(listOf("p_e2"), mgrVm.uiState.value.plans.map { it.planId })

        // 3. SUPERVISOR: locked to own employeeId, filterableSupervisors empty, schools scoped to admin_east
        setSessionUser(supervisorUser)
        val supVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = supervisorUser,
            initialAdministrationFilter = supervisorUser.administrationId,
            getSchoolsUseCase = getSchoolsUseCase,
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase
        )
        advanceUntilIdle()

        assertEquals("supeast1", supVm.uiState.value.selectedSupervisorFilter)
        assertTrue(supVm.uiState.value.filterableSupervisors.isEmpty())
        supVm.setSupervisorFilter("supeast2")
        assertEquals("supeast1", supVm.uiState.value.selectedSupervisorFilter)
        assertEquals(listOf("p_e1"), supVm.uiState.value.plans.map { it.planId })
    }

    @Test
    fun batch2_clearingAdminNotesInViewModelDialogs_clearsInRoomAndFirestoreWithoutLosingOtherFields() = runTest {
        setSessionUser(managerUser)
        putRemotePlan(
            planId = "p_vm_notes",
            adminId = "admin_east",
            supervisorId = "supeast1",
            month = 9,
            year = 2026,
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = "ملاحظة قائمة",
            createdBy = "mgreast"
        )

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = managerUser,
            initialAdministrationFilter = managerUser.administrationId
        )
        advanceUntilIdle()

        // 1. Change status dialog -> clearing notes removes them via FieldValue.delete()
        val initial = vm.uiState.value.plans.single { it.planId == "p_vm_notes" }
        vm.openChangeStatusDialog(initial)
        vm.onTargetStatusSelected(MonthlyPlanStatus.PENDING_APPROVAL)
        vm.onStatusAdminNotesChange("")
        vm.submitChangePlanStatus()
        advanceUntilIdle()

        assertFalse(fakePlanGateway.plans["p_vm_notes"]!!.hasAdminNotesField)
        val afterStatusClear = db.monthlyPlanDao().getMonthlyPlanById("p_vm_notes")!!
        assertNull(afterStatusClear.adminNotes)
        assertEquals(9, afterStatusClear.month)
        assertEquals(2026, afterStatusClear.year)
        assertEquals("supeast1", afterStatusClear.supervisorId)
        assertEquals("mgreast", afterStatusClear.createdBy)

        // 2. Edit dialog adds notes, then clears them with blank string
        vm.openEditDialog(vm.uiState.value.plans.single { it.planId == "p_vm_notes" })
        vm.onEditAdminNotesChange("ملاحظة عبر التعديل")
        vm.submitUpdatePlan()
        advanceUntilIdle()
        assertEquals("ملاحظة عبر التعديل", db.monthlyPlanDao().getMonthlyPlanById("p_vm_notes")?.adminNotes)

        vm.openEditDialog(vm.uiState.value.plans.single { it.planId == "p_vm_notes" })
        vm.onEditAdminNotesChange("   ")
        vm.submitUpdatePlan()
        advanceUntilIdle()
        assertNull(db.monthlyPlanDao().getMonthlyPlanById("p_vm_notes")?.adminNotes)
        assertFalse(fakePlanGateway.plans["p_vm_notes"]!!.hasAdminNotesField)
        assertEquals(4, db.monthlyPlanDao().getMonthlyPlanById("p_vm_notes")?.version)
    }

    @Test
    fun batch2_refreshSelectionListsAndOfflineState_reflectsUpdatesAndRetainsCache() = runTest {
        setSessionUser(adminUser)
        userRemote.directoryUsers = listOf(adminUser, managerUser, supervisorUser, supervisorWestUser)
        putRemotePlan("p_offline_1", "admin_east", "supeast1", month = 10, year = 2026)
        putRemoteAssignment("as_offline_1", "p_offline_1", "admin_east", "supeast1", "sch_east_1", utcMillis(2026, 10, 10, 12, 0))
        fakePlanGateway.histories["h_offline_1"] = RawPlanHistoryDocument(
            documentId = "h_offline_1",
            historyId = "h_offline_1",
            planId = "p_offline_1",
            administrationId = "admin_east",
            action = "PLAN_CREATED",
            performedBy = "gen01",
            details = "تم الإنشاء",
            rawCreatedAt = nowTs
        )

        val refreshUsersUseCase = RefreshUsersUseCase(userRepo)
        val plansVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            initialAdministrationFilter = null,
            refreshUsersUseCase = refreshUsersUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase
        )
        advanceUntilIdle()
        assertTrue(plansVm.uiState.value.isServerVerified)
        assertFalse(plansVm.uiState.value.isOfflineCached)

        // Add new supervisor remotely and refresh -> immediately updates selection lists
        val supNew = User(
            uid = "uid_supnew", employeeId = "supnew", fullName = "موجه شرق مضاف",
            role = UserRole.SUPERVISOR, administrationId = "admin_east", specialization = "فيزياء",
            phone = "010999", internalEmail = "emp.supnew@system.internal", isActive = true, isApproved = true, createdAt = now
        )
        userRemote.directoryUsers = listOf(adminUser, managerUser, supervisorUser, supervisorWestUser, supNew)
        plansVm.refresh()
        advanceUntilIdle()
        assertTrue(plansVm.uiState.value.supervisors.any { it.employeeId == "supnew" })

        // Network failure -> retains Room plans and sets isOfflineCached = true, isServerVerified = false
        fakePlanGateway.listPlansError = PlanRemoteNetworkException("offline")
        plansVm.refresh()
        advanceUntilIdle()
        assertTrue(plansVm.uiState.value.isOfflineCached)
        assertFalse(plansVm.uiState.value.isServerVerified)
        assertFalse(plansVm.uiState.value.isAccessDenied)
        assertEquals(1, plansVm.uiState.value.plans.size)

        // Assignments ViewModel & History ViewModel offline retention + offline banner flags
        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = adminUser,
            planId = "p_offline_1",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()
        assertEquals(1, asgVm.uiState.value.assignments.size)
        assertTrue(asgVm.uiState.value.isServerVerified)

        fakePlanGateway.listAssignmentsError = PlanRemoteNetworkException("offline")
        asgVm.refresh()
        advanceUntilIdle()
        assertTrue(asgVm.uiState.value.isOfflineCached)
        assertFalse(asgVm.uiState.value.isServerVerified)
        assertEquals(1, asgVm.uiState.value.assignments.size)

        val histVm = PlanHistoryViewModel(
            observePlanHistoryUseCase = observePlanHistoryUseCase,
            refreshPlanHistoryUseCase = refreshPlanHistoryUseCase,
            currentUser = adminUser,
            planId = "p_offline_1",
            planAdministrationId = "admin_east"
        )
        advanceUntilIdle()
        assertEquals(1, histVm.uiState.value.historyEntries.size)
        assertTrue(histVm.uiState.value.isServerVerified)

        fakePlanGateway.listHistoryError = PlanRemoteNetworkException("offline")
        histVm.refresh()
        advanceUntilIdle()
        assertTrue(histVm.uiState.value.isOfflineCached)
        assertFalse(histVm.uiState.value.isServerVerified)
        assertEquals(1, histVm.uiState.value.historyEntries.size)

        // GeneralAdminAdministrationsViewModel & SchoolsViewModel refresh & offline state
        val adminsFlow = MutableStateFlow(listOf(Administration("admin_east", "إدارة شرق", "مدير", "", true)))
        val schoolsFlow = MutableStateFlow(listOf(School("sch_east_1", "مدرسة شرق 1", "SCHOOL", "admin_east", "", 30.0, 31.0, true)))
        var failAdminRefresh = false
        var failSchoolRefresh = false
        val fakeSupRepo = object : SupervisionRepository {
            override fun getVisits(): Flow<List<Visit>> = flowOf(emptyList())
            override suspend fun saveVisit(visit: Visit, assignmentStatus: String?): SaveVisitResult = SaveVisitResult.Success
            override fun getAdministrations(): Flow<List<Administration>> = adminsFlow
            override suspend fun refreshAdministrations(): Result<Unit> = if (failAdminRefresh) {
                Result.failure(FirebaseNetworkException("offline"))
            } else Result.success(Unit)
            override suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getSchools(administrationId: String?): Flow<List<School>> = schoolsFlow
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> = if (failSchoolRefresh) {
                Result.failure(FirebaseNetworkException("offline"))
            } else Result.success(Unit)
            override suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> = flowOf(emptyList())
        }

        val adminsVm = GeneralAdminAdministrationsViewModel(
            GetAdministrationsUseCase(fakeSupRepo),
            RefreshAdministrationsUseCase(fakeSupRepo),
            SaveAdministrationUseCase(fakeSupRepo)
        )
        val schoolsVm = SchoolsViewModel(
            GetSchoolsUseCase(fakeSupRepo),
            RefreshSchoolsUseCase(fakeSupRepo),
            SaveSchoolUseCase(fakeSupRepo),
            GetAdministrationsUseCase(fakeSupRepo),
            RefreshAdministrationsUseCase(fakeSupRepo)
        )
        advanceUntilIdle()
        assertTrue(adminsVm.uiState.value.isServerVerified)
        assertTrue(schoolsVm.uiState.value.isServerVerified)

        failAdminRefresh = true
        failSchoolRefresh = true
        adminsVm.refresh()
        schoolsVm.refresh()
        advanceUntilIdle()

        assertTrue(adminsVm.uiState.value.isOfflineCached)
        assertFalse(adminsVm.uiState.value.isServerVerified)
        assertEquals(1, adminsVm.uiState.value.administrations.size)

        assertTrue(schoolsVm.uiState.value.isOfflineCached)
        assertFalse(schoolsVm.uiState.value.isServerVerified)
        assertEquals(1, schoolsVm.uiState.value.schools.size)
    }

    @Test
    fun batch2_sameDayAssignmentAtDifferentHoursBlockedInViewModel_whileExemptedAndOtherSchoolSucceed() = runTest {
        putRemotePlan("p_dup_vm", "admin_east", "supeast1", month = 10, year = 2026)
        setSessionUser(managerUser)

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = managerUser,
            planId = "p_dup_vm",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()

        val morning = utcMillis(2026, 10, 18, 6, 0)
        val lateNight = utcMillis(2026, 10, 18, 22, 0)

        // 1. Primary active assignment on 2026/10/18 06:00 UTC -> succeeds
        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_vm_1")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        asgVm.onCreateTargetDateChange(morning)
        asgVm.onCreateStatusChange(PlanAssignmentStatus.UPCOMING)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()
        assertEquals(1, asgVm.uiState.value.assignments.size)

        // 2. Same school & same calendar day at 22:00 UTC -> blocked
        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_vm_dup")
        asgVm.onCreateSchoolIdChange("sch_east_1")
        asgVm.onCreateTargetDateChange(lateNight)
        asgVm.onCreateStatusChange(PlanAssignmentStatus.DUE_TODAY)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()
        assertNotNull(asgVm.uiState.value.createFormError)
        assertEquals(1, asgVm.uiState.value.assignments.size)

        // 3. EXEMPTED assignment on same school & same day -> permitted
        asgVm.onCreateAssignmentIdChange("asg_vm_exempt")
        asgVm.onCreateStatusChange(PlanAssignmentStatus.EXEMPTED)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()
        assertEquals(2, asgVm.uiState.value.assignments.size)

        // 4. Different school on same calendar day -> permitted
        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_vm_sch2")
        asgVm.onCreateSchoolIdChange("sch_east_2")
        asgVm.onCreateTargetDateChange(lateNight)
        asgVm.onCreateStatusChange(PlanAssignmentStatus.UPCOMING)
        asgVm.submitCreateAssignment()
        advanceUntilIdle()
        assertEquals(3, asgVm.uiState.value.assignments.size)
    }

    @Test
    fun phase4_batch2_statusChangeEmptyOrUnchangedNotesBehavior_preservesUpdatedAtAndOtherFields() = runTest {
        putRemotePlan("p_notes_vm", "admin_east", "supeast1", month = 9, year = 2026, status = MonthlyPlanStatus.DRAFT)
        fakePlanGateway.plans["p_notes_vm"] = fakePlanGateway.plans["p_notes_vm"]!!.copy(
            hasAdminNotesField = true,
            adminNotesRaw = "ملاحظة خطة أصلية"
        )
        setSessionUser(managerUser)

        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = managerUser
        )
        advanceUntilIdle()

        val initialPlan = vm.uiState.value.plans.single { it.planId == "p_notes_vm" }
        vm.openChangeStatusDialog(initialPlan)
        vm.onTargetStatusSelected(MonthlyPlanStatus.PENDING_APPROVAL)
        vm.submitChangePlanStatus()
        advanceUntilIdle()

        val afterUnchanged = vm.uiState.value.plans.single { it.planId == "p_notes_vm" }
        assertEquals("ملاحظة خطة أصلية", afterUnchanged.adminNotes)
        assertTrue(afterUnchanged.updatedAt!! > initialPlan.updatedAt!!)

        // Direct use case call passing empty string with Unchanged also preserves notes
        val preservedEvenWithEmpty = changeMonthlyPlanStatusUseCase(
            planId = "p_notes_vm",
            expectedAdministrationId = "admin_east",
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = afterUnchanged.version,
            adminNotes = "",
            adminNotesUpdate = AdminNotesUpdate.Unchanged
        ).getOrThrow()
        assertEquals("ملاحظة خطة أصلية", preservedEvenWithEmpty.adminNotes)

        // Explicit clear in dialog clears notes only
        vm.openChangeStatusDialog(preservedEvenWithEmpty)
        vm.onTargetStatusSelected(MonthlyPlanStatus.IN_PROGRESS)
        vm.onStatusAdminNotesChange("   ")
        vm.submitChangePlanStatus()
        advanceUntilIdle()

        val afterClear = vm.uiState.value.plans.single { it.planId == "p_notes_vm" }
        assertNull(afterClear.adminNotes)
        assertEquals(9, afterClear.month)
        assertEquals(2026, afterClear.year)
        assertEquals("supeast1", afterClear.supervisorId)
    }

    @Test
    fun phase4_batch2_isServerVerifiedResetsOnRefreshAndScopeChange_andRequiresAllLookupsSuccess() = runTest {
        putRemotePlan("p_ver_1", "admin_east", "supeast1", month = 10, year = 2026)
        setSessionUser(adminUser)

        var failSchoolsRefresh = false
        val fakeSupRepo = object : SupervisionRepository {
            override fun getVisits(): Flow<List<Visit>> = flowOf(emptyList())
            override suspend fun saveVisit(visit: Visit, assignmentStatus: String?): SaveVisitResult = SaveVisitResult.Success
            override fun getAdministrations(): Flow<List<Administration>> = flowOf(
                listOf(Administration("admin_east", "إدارة شرق", "مدير", "", true))
            )
            override suspend fun refreshAdministrations(): Result<Unit> = Result.success(Unit)
            override suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getSchools(administrationId: String?): Flow<List<School>> = flowOf(
                listOf(School("sch_east_1", "مدرسة شرق 1", "SCHOOL", "admin_east", "", 30.0, 31.0, true))
            )
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> = if (failSchoolsRefresh) {
                Result.failure(FirebaseNetworkException("schools offline"))
            } else {
                Result.success(Unit)
            }
            override suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> = flowOf(emptyList())
        }

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = GetSchoolsUseCase(fakeSupRepo),
            currentUser = adminUser,
            planId = "p_ver_1",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 10,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED,
            refreshSchoolsUseCase = RefreshSchoolsUseCase(fakeSupRepo)
        )
        advanceUntilIdle()
        assertTrue(asgVm.uiState.value.isServerVerified)

        // Assignments succeed, schools fail -> must mark isServerVerified = false and isOfflineCached = true
        failSchoolsRefresh = true
        asgVm.refresh()
        advanceUntilIdle()
        assertFalse(asgVm.uiState.value.isServerVerified)
        assertTrue(asgVm.uiState.value.isOfflineCached)

        // Recover schools -> returns to isServerVerified = true
        failSchoolsRefresh = false
        asgVm.refresh()
        advanceUntilIdle()
        assertTrue(asgVm.uiState.value.isServerVerified)
        assertFalse(asgVm.uiState.value.isOfflineCached)

        // MonthlyPlansViewModel: changing administration scope resets isServerVerified until refresh completes
        val plansVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = GetAdministrationsUseCase(fakeSupRepo),
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser,
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(fakeSupRepo),
            refreshUsersUseCase = RefreshUsersUseCase(userRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(fakeSupRepo)
        )
        advanceUntilIdle()
        assertTrue(plansVm.uiState.value.isServerVerified)

        fakePlanGateway.delayMillis = 200L
        plansVm.setAdministrationFilter("admin_east")
        assertFalse(plansVm.uiState.value.isServerVerified)
        advanceUntilIdle()
        assertTrue(plansVm.uiState.value.isServerVerified)
    }

    @Test
    fun fix1_createPlan_changingAdministrationRegeneratesUntouchedPlanIdAndSubmitsConsistentPlan() = runTest {
        setSessionUser(adminUser)
        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser
        )
        advanceUntilIdle()

        vm.openCreateDialog()
        val initialState = vm.uiState.value
        assertEquals("admin_east", initialState.createPlanAdministrationId)
        assertTrue(initialState.createPlanId.startsWith("plan_admin_east_"))
        assertFalse(initialState.isCreatePlanIdManuallyEdited)

        // Changing month/year must NOT regenerate an untouched auto-generated planId
        val planIdBeforeMonthYear = initialState.createPlanId
        vm.onCreateMonthInputChange("8")
        vm.onCreateYearInputChange("2027")
        assertEquals(planIdBeforeMonthYear, vm.uiState.value.createPlanId)
        assertFalse(vm.uiState.value.isCreatePlanIdManuallyEdited)

        // Changing administration MUST regenerate untouched planId with new adminId
        vm.onCreateAdministrationChange("admin_west")
        val afterAdminSwitch = vm.uiState.value
        assertEquals("admin_west", afterAdminSwitch.createPlanAdministrationId)
        assertEquals("supwest1", afterAdminSwitch.createPlanSupervisorId)
        assertTrue(afterAdminSwitch.createPlanId.startsWith("plan_admin_west_2027_8_"))
        assertFalse(afterAdminSwitch.isCreatePlanIdManuallyEdited)

        vm.submitCreatePlan()
        advanceUntilIdle()

        val savedPlan = fakePlanGateway.plans[afterAdminSwitch.createPlanId]
        assertNotNull(savedPlan)
        assertEquals("admin_west", savedPlan!!.administrationId)
        assertEquals("supwest1", savedPlan.supervisorId)
        assertEquals(8, (savedPlan.monthRaw as? Number)?.toInt())
        assertEquals(2027, (savedPlan.yearRaw as? Number)?.toInt())
        assertFalse(vm.uiState.value.isCreateDialogVisible)
    }

    @Test
    fun fix1_createPlan_manualCustomPlanIdPreservedOnAdminChangeAndAllowedOnSubmit() = runTest {
        setSessionUser(adminUser)
        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser
        )
        advanceUntilIdle()

        vm.openCreateDialog()
        vm.onCreatePlanIdChange("custom_dec_plan_01")
        assertTrue(vm.uiState.value.isCreatePlanIdManuallyEdited)

        vm.onCreateAdministrationChange("admin_west")
        assertEquals("custom_dec_plan_01", vm.uiState.value.createPlanId)
        assertEquals("admin_west", vm.uiState.value.createPlanAdministrationId)

        vm.submitCreatePlan()
        advanceUntilIdle()

        val saved = fakePlanGateway.plans["custom_dec_plan_01"]
        assertNotNull(saved)
        assertEquals("admin_west", saved!!.administrationId)

        // Closing and reopening dialog clears manual-edit state
        vm.openCreateDialog()
        assertFalse(vm.uiState.value.isCreatePlanIdManuallyEdited)
        assertTrue(vm.uiState.value.createPlanId.startsWith("plan_"))
        vm.closeCreateDialog()
        assertFalse(vm.uiState.value.isCreatePlanIdManuallyEdited)
    }

    @Test
    fun fix1_createPlan_blocksPlanIdEmbeddingAnotherAdministrationId() = runTest {
        setSessionUser(adminUser)
        val vm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = getAdministrationsUseCase,
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser
        )
        advanceUntilIdle()

        // Case 1: Known different administrationId prefix
        vm.openCreateDialog()
        vm.onCreateAdministrationChange("admin_west")
        vm.onCreatePlanIdChange("plan_admin_east_2026_12_9417")
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.createFormError)
        assertTrue(vm.uiState.value.createFormError!!.contains("إدارة تعليمية أخرى"))
        assertNull(fakePlanGateway.plans["plan_admin_east_2026_12_9417"])

        // Case 2: Case mismatch against selected administrationId
        vm.onCreateAdministrationChange("admin_east")
        vm.onCreatePlanIdChange("plan_ADMIN_EAST_2026_12_1234")
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.createFormError)
        assertNull(fakePlanGateway.plans["plan_ADMIN_EAST_2026_12_1234"])

        // Case 3: Longer admin prefix colliding with selected shorter admin prefix
        vm.onCreatePlanIdChange("plan_admin_east_north_2026_12_1001")
        vm.submitCreatePlan()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.createFormError)
        assertNull(fakePlanGateway.plans["plan_admin_east_north_2026_12_1001"])

        // Case 4: Empty administrations list fallback with structured generated ID
        val emptyAdminsRepo = object : SupervisionRepository {
            override fun getVisits(): Flow<List<Visit>> = flowOf(emptyList())
            override suspend fun saveVisit(visit: Visit, assignmentStatus: String?): SaveVisitResult = SaveVisitResult.Success
            override fun getAdministrations(): Flow<List<Administration>> = flowOf(emptyList())
            override suspend fun refreshAdministrations(): Result<Unit> = Result.success(Unit)
            override suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getSchools(administrationId: String?): Flow<List<School>> = flowOf(emptyList())
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> = Result.success(Unit)
            override suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> = flowOf(emptyList())
        }
        val vmWithoutAdmins = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = observeMonthlyPlansUseCase,
            observeMonthlyPlanByIdUseCase = observeMonthlyPlanByIdUseCase,
            refreshMonthlyPlansUseCase = refreshMonthlyPlansUseCase,
            createMonthlyPlanUseCase = createMonthlyPlanUseCase,
            updateMonthlyPlanUseCase = updateMonthlyPlanUseCase,
            changeMonthlyPlanStatusUseCase = changeMonthlyPlanStatusUseCase,
            getAdministrationsUseCase = GetAdministrationsUseCase(emptyAdminsRepo),
            getUsersUseCase = getUsersUseCase,
            currentUser = adminUser
        )
        advanceUntilIdle()

        vmWithoutAdmins.openCreateDialog()
        vmWithoutAdmins.onCreateAdministrationChange("admin_east")
        vmWithoutAdmins.onCreatePlanIdChange("plan_abokorkas01_2026_12_9417")
        vmWithoutAdmins.submitCreatePlan()
        advanceUntilIdle()
        assertNotNull(vmWithoutAdmins.uiState.value.createFormError)
        assertNull(fakePlanGateway.plans["plan_abokorkas01_2026_12_9417"])
    }

    @Test
    fun fix2_planAssignments_changingAdministrationIdOnSamePlanResetsDialogsFiltersReloadsSchoolsAndCreatesUnderNewAdmin() = runTest {
        setSessionUser(adminUser)
        db.supervisionDao().insertSchool(
            SchoolEntity("sch_west_1", "مدرسة غرب 1", "ابتدائي", "admin_west", "شارع غرب", 30.2, 31.2, true)
        )
        fakePlanGateway.schools["sch_west_1"] = RawSchoolReference(true, "sch_west_1", "admin_west", true)
        putRemotePlan("p_switch_1", "admin_east", "supeast1", month = 12, year = 2026, status = MonthlyPlanStatus.APPROVED)

        val refreshedAdminIds = mutableListOf<String?>()
        val fakeSupRepo = object : SupervisionRepository {
            override fun getVisits(): Flow<List<Visit>> = flowOf(emptyList())
            override suspend fun saveVisit(visit: Visit, assignmentStatus: String?): SaveVisitResult = SaveVisitResult.Success
            override fun getAdministrations(): Flow<List<Administration>> = flowOf(emptyList())
            override suspend fun refreshAdministrations(): Result<Unit> = Result.success(Unit)
            override suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getSchools(administrationId: String?): Flow<List<School>> = flowOf(
                when (administrationId) {
                    "admin_east" -> listOf(School("sch_east_1", "مدرسة النور شرق", "ابتدائي", "admin_east", "", 30.0, 31.0, true))
                    "admin_west" -> listOf(School("sch_west_1", "مدرسة غرب 1", "ابتدائي", "admin_west", "", 30.2, 31.2, true))
                    else -> emptyList()
                }
            )
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> {
                refreshedAdminIds += administrationId
                return Result.success(Unit)
            }
            override suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> = flowOf(emptyList())
        }

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = GetSchoolsUseCase(fakeSupRepo),
            currentUser = adminUser,
            planId = "p_switch_1",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 12,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED,
            refreshSchoolsUseCase = RefreshSchoolsUseCase(fakeSupRepo)
        )
        advanceUntilIdle()

        assertEquals("admin_east", asgVm.uiState.value.planAdministrationId)
        assertEquals(listOf("sch_east_1"), asgVm.uiState.value.availableSchools.map { it.schoolId })

        // Open dialog and populate filters before admin change
        asgVm.openCreateDialog()
        asgVm.onCreateSchoolIdChange("sch_east_1")
        asgVm.onSearchQueryChange("النور")
        asgVm.setSchoolFilter("sch_east_1")
        asgVm.setStatusFilter(PlanAssignmentStatus.UPCOMING)
        assertTrue(asgVm.uiState.value.isCreateDialogVisible)

        // Update server plan and push new administrationId for the same planId
        putRemotePlan("p_switch_1", "admin_west", "supwest1", month = 12, year = 2026, status = MonthlyPlanStatus.APPROVED)
        asgVm.updatePlanDetails(
            MonthlyPlan(
                planId = "p_switch_1",
                month = 12,
                year = 2026,
                administrationId = "admin_west",
                supervisorId = "supwest1",
                status = MonthlyPlanStatus.APPROVED,
                version = 2,
                adminNotes = null,
                createdBy = "gen01",
                createdAt = now,
                updatedAt = now
            )
        )

        // Immediately after switch: dialogs and filters reset, old schools cleared
        val immediate = asgVm.uiState.value
        assertEquals("admin_west", immediate.planAdministrationId)
        assertEquals("supwest1", immediate.planSupervisorId)
        assertFalse(immediate.isCreateDialogVisible)
        assertFalse(immediate.isEditDialogVisible)
        assertEquals("", immediate.createSchoolId)
        assertEquals("", immediate.searchQuery)
        assertNull(immediate.selectedSchoolFilter)
        assertNull(immediate.selectedStatusFilter)
        assertNull(immediate.selectedAssignmentForDetail)
        assertTrue(immediate.availableSchools.isEmpty())

        advanceUntilIdle()
        assertEquals(listOf("sch_west_1"), asgVm.uiState.value.availableSchools.map { it.schoolId })
        assertEquals("admin_west", refreshedAdminIds.last())

        // Creating an assignment now uses the latest administrationId and school list
        asgVm.openCreateDialog()
        asgVm.onCreateAssignmentIdChange("asg_west_after_switch")
        asgVm.onCreateSchoolIdChange("sch_west_1")
        asgVm.submitCreateAssignment()
        advanceUntilIdle()

        val created = fakePlanGateway.assignments["asg_west_after_switch"]
        assertNotNull(created)
        assertEquals("admin_west", created!!.administrationId)
        assertEquals("supwest1", created.supervisorId)
        assertEquals("sch_west_1", created.schoolId)
    }

    @Test
    fun fix2_planAssignments_staleSchoolRefreshAndEmissionsFromOldAdminAreIgnored() = runTest {
        setSessionUser(adminUser)
        putRemotePlan("p_stale_guard", "admin_east", "supeast1", month = 12, year = 2026, status = MonthlyPlanStatus.APPROVED)

        val eastSchoolsFlow = kotlinx.coroutines.flow.MutableStateFlow(
            listOf(School("sch_east_1", "مدرسة شرق", "ابتدائي", "admin_east", "", 30.0, 31.0, true))
        )
        val westSchoolsFlow = kotlinx.coroutines.flow.MutableStateFlow(
            listOf(School("sch_west_1", "مدرسة غرب", "ابتدائي", "admin_west", "", 30.2, 31.2, true))
        )
        val eastRefreshGate = kotlinx.coroutines.CompletableDeferred<Result<Unit>>()

        val fakeSupRepo = object : SupervisionRepository {
            override fun getVisits(): Flow<List<Visit>> = flowOf(emptyList())
            override suspend fun saveVisit(visit: Visit, assignmentStatus: String?): SaveVisitResult = SaveVisitResult.Success
            override fun getAdministrations(): Flow<List<Administration>> = flowOf(emptyList())
            override suspend fun refreshAdministrations(): Result<Unit> = Result.success(Unit)
            override suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getSchools(administrationId: String?): Flow<List<School>> = when (administrationId) {
                "admin_east" -> eastSchoolsFlow
                "admin_west" -> westSchoolsFlow
                else -> flowOf(emptyList())
            }
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> = when (administrationId) {
                "admin_east" -> eastRefreshGate.await()
                else -> Result.success(Unit)
            }
            override suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> = Result.success(Unit)
            override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> = flowOf(emptyList())
        }

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = GetSchoolsUseCase(fakeSupRepo),
            currentUser = adminUser,
            planId = "p_stale_guard",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 12,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED,
            refreshSchoolsUseCase = RefreshSchoolsUseCase(fakeSupRepo)
        )

        // Advance so admin_east refresh is suspended inside eastRefreshGate.await()
        testDispatcher.scheduler.runCurrent()

        // Switch to admin_west while admin_east refresh is still in flight
        putRemotePlan("p_stale_guard", "admin_west", "supwest1", month = 12, year = 2026, status = MonthlyPlanStatus.APPROVED)
        asgVm.updatePlanDetails(
            MonthlyPlan(
                planId = "p_stale_guard",
                month = 12,
                year = 2026,
                administrationId = "admin_west",
                supervisorId = "supwest1",
                status = MonthlyPlanStatus.APPROVED,
                version = 2,
                adminNotes = null,
                createdBy = "gen01",
                createdAt = now,
                updatedAt = now
            )
        )
        advanceUntilIdle()

        // Complete stale admin_east refresh with error and emit stale admin_east schools
        eastRefreshGate.complete(Result.failure(FirebaseNetworkException("stale east failure")))
        eastSchoolsFlow.value = listOf(School("sch_east_late", "مدرسة شرق متأخرة", "ابتدائي", "admin_east", "", 30.0, 31.0, true))
        advanceUntilIdle()

        val state = asgVm.uiState.value
        assertEquals("admin_west", state.planAdministrationId)
        assertEquals(listOf("sch_west_1"), state.availableSchools.map { it.schoolId })
        assertTrue(state.isServerVerified)
        assertFalse(state.isOfflineCached)
        assertNull(state.errorMessage)
    }

    @Test
    fun fix2_planAssignments_adminManagerLosesAccessWhenPlanMovesToOtherAdmin_failClosed() = runTest {
        setSessionUser(managerUser)
        putRemotePlan("p_revoke_1", "admin_east", "supeast1", month = 12, year = 2026, status = MonthlyPlanStatus.APPROVED)

        val asgVm = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = observePlanAssignmentsUseCase,
            fetchPlanAssignmentsForPlanUseCase = fetchPlanAssignmentsForPlanUseCase,
            createPlanAssignmentUseCase = createPlanAssignmentUseCase,
            updatePlanAssignmentUseCase = updatePlanAssignmentUseCase,
            getSchoolsUseCase = getSchoolsUseCase,
            currentUser = managerUser,
            planId = "p_revoke_1",
            planAdministrationId = "admin_east",
            planSupervisorId = "supeast1",
            planMonth = 12,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.APPROVED
        )
        advanceUntilIdle()
        assertFalse(asgVm.uiState.value.isAccessDenied)

        asgVm.openCreateDialog()
        asgVm.onSearchQueryChange("بحث")

        // Plan moves to another administration -> manager must immediately lose access
        asgVm.updatePlanDetails(
            MonthlyPlan(
                planId = "p_revoke_1",
                month = 12,
                year = 2026,
                administrationId = "admin_west",
                supervisorId = "supwest1",
                status = MonthlyPlanStatus.APPROVED,
                version = 2,
                adminNotes = null,
                createdBy = "gen01",
                createdAt = now,
                updatedAt = now
            )
        )

        val deniedState = asgVm.uiState.value
        assertTrue(deniedState.isAccessDenied)
        assertFalse(deniedState.isCreateDialogVisible)
        assertEquals("", deniedState.searchQuery)
        assertTrue(deniedState.assignments.isEmpty())
        assertTrue(deniedState.allSchools.isEmpty())
        assertTrue(deniedState.availableSchools.isEmpty())
        assertNotNull(deniedState.errorMessage)

        // Subsequent emission back to admin_east remains fail-closed inside same VM instance
        asgVm.updatePlanDetails(
            MonthlyPlan(
                planId = "p_revoke_1",
                month = 12,
                year = 2026,
                administrationId = "admin_east",
                supervisorId = "supeast1",
                status = MonthlyPlanStatus.APPROVED,
                version = 3,
                adminNotes = null,
                createdBy = "gen01",
                createdAt = now,
                updatedAt = now
            )
        )
        assertTrue(asgVm.uiState.value.isAccessDenied)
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
