package com.example

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.AppDatabase
import com.example.data.local.LocalVisitAtomicSaveResult
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.UserEntity
import com.example.data.local.VisitApprovalEntity
import com.example.data.local.VisitEntity
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthBackendUser
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.DuplicateAssignmentVisitConflictException
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.RawAssignmentRelations
import com.example.data.remote.RawAssignmentVisitLockDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawVisitApprovalDocument
import com.example.data.remote.RawVisitDocument
import com.example.data.remote.TrustedServerTimeProvider
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.UserProfileServerSource
import com.example.data.remote.VisitApprovalFirestoreGateway
import com.example.data.remote.VisitApprovalRemoteDataSource
import com.example.data.remote.VisitApprovalTransactionScope
import com.example.data.remote.VisitCreateRemoteStatus
import com.example.data.remote.VisitFirestoreGateway
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.remote.VisitSyncEngine
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.data.sync.VisitSyncWorker
import com.example.di.AppContainer
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.MonthlyPlanRepository
import com.example.domain.repository.SaveVisitResult
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.domain.usecase.RefreshVisitsUseCase
import com.example.domain.usecase.SaveVisitUseCase
import com.example.domain.usecase.SubmitVisitDecisionUseCase
import com.example.presentation.admin.ReportsTabContent
import com.example.presentation.admin.ReportsViewModel
import com.example.security.RemoteUserSnapshotData
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisitApprovalAndHardeningTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val now = 1_780_000_000_000L

    private class FakeVisitApprovalStore {
        val visits = linkedMapOf<String, RawVisitDocument>()
        val approvals = linkedMapOf<String, RawVisitApprovalDocument>()
        val assignments = linkedMapOf<String, RawPlanAssignmentDocument>()
        val locks = linkedMapOf<String, RawAssignmentVisitLockDocument>()

        fun gateway(): VisitApprovalFirestoreGateway = object : VisitApprovalFirestoreGateway {
            override suspend fun <T> runTransaction(block: (VisitApprovalTransactionScope) -> T): T {
                val txVisits = LinkedHashMap(visits)
                val txApprovals = LinkedHashMap(approvals)
                val txAssignments = LinkedHashMap(assignments)
                val txLocks = LinkedHashMap(locks)
                var hasWritten = false

                val scope = object : VisitApprovalTransactionScope {
                    override fun getApproval(visitId: String): RawVisitApprovalDocument? {
                        check(!hasWritten) { "All reads must precede writes in Firestore transaction" }
                        return txApprovals[visitId]
                    }

                    override fun getVisit(visitId: String): RawVisitDocument? {
                        check(!hasWritten) { "All reads must precede writes in Firestore transaction" }
                        return txVisits[visitId]
                    }

                    override fun getAssignment(assignmentId: String): RawPlanAssignmentDocument? {
                        check(!hasWritten) { "All reads must precede writes in Firestore transaction" }
                        return txAssignments[assignmentId]
                    }

                    override fun getAssignmentLock(assignmentId: String): RawAssignmentVisitLockDocument? {
                        check(!hasWritten) { "All reads must precede writes in Firestore transaction" }
                        return txLocks[assignmentId]
                    }

                    override fun setApproval(visitId: String, data: Map<String, Any>) {
                        hasWritten = true
                        txApprovals[visitId] = RawVisitApprovalDocument(
                            documentId = visitId,
                            visitId = data["visitId"] as? String,
                            assignmentId = data["assignmentId"] as? String,
                            planId = data["planId"] as? String,
                            schoolId = data["schoolId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            administrationId = data["administrationId"] as? String,
                            decision = data["decision"] as? String,
                            notes = data["notes"] as? String,
                            approvedBy = data["approvedBy"] as? String,
                            approvedByUid = data["approvedByUid"] as? String,
                            approvedByRole = data["approvedByRole"] as? String,
                            createdAtMillis = System.currentTimeMillis()
                        )
                    }

                    override fun updateAssignment(assignmentId: String, data: Map<String, Any>) {
                        hasWritten = true
                        val existing = txAssignments[assignmentId]
                            ?: throw IllegalStateException("Missing assignment $assignmentId")
                        val newCompleted = data["completedVisitId"] as? String
                        txAssignments[assignmentId] = existing.copy(
                            status = (data["status"] as? String) ?: existing.status,
                            hasCompletedVisitIdField = if (data.containsKey("completedVisitId")) true else existing.hasCompletedVisitIdField,
                            completedVisitIdRaw = newCompleted ?: existing.completedVisitIdRaw,
                            versionRaw = (data["version"] as? Number)?.toLong() ?: existing.versionRaw,
                            rawUpdatedAt = System.currentTimeMillis()
                        )
                    }

                    override fun setAssignmentLock(assignmentId: String, data: Map<String, Any>) {
                        hasWritten = true
                        txLocks[assignmentId] = RawAssignmentVisitLockDocument(
                            assignmentId = (data["assignmentId"] as? String) ?: assignmentId,
                            visitId = data["visitId"] as? String,
                            administrationId = data["administrationId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            schoolId = data["schoolId"] as? String,
                            active = data["active"] as? Boolean
                        )
                    }
                }

                val result = block(scope)
                approvals.clear()
                approvals.putAll(txApprovals)
                assignments.clear()
                assignments.putAll(txAssignments)
                locks.clear()
                locks.putAll(txLocks)
                return result
            }
        }
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setMinimumLoggingLevel(android.util.Log.DEBUG).build()
        )
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
    }

    @After
    fun tearDown() {
        (context.applicationContext as? SupervisorApplication)?.setAppContainerForTesting(null)
        db.close()
        Dispatchers.resetMain()
    }

    private fun makeUser(
        uid: String,
        employeeId: String,
        role: UserRole,
        administrationId: String,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ) = User(
        uid = uid,
        employeeId = employeeId,
        fullName = "الاسم $employeeId",
        role = role,
        administrationId = administrationId,
        specialization = null,
        phone = null,
        internalEmail = "emp.$employeeId@system.internal",
        isActive = isActive,
        isApproved = isApproved,
        createdAt = now - 86_400_000L
    )

    private fun toRemoteSnapshot(user: User) = RemoteUserSnapshotData(
        exists = true,
        uid = user.uid,
        employeeId = user.employeeId,
        fullName = user.fullName,
        roleRaw = user.role.name,
        administrationId = user.administrationId,
        specialization = user.specialization,
        phone = user.phone,
        internalEmail = user.internalEmail,
        isActive = user.isActive,
        isApproved = user.isApproved,
        rawCreatedAt = Timestamp(Date(user.createdAt))
    )

    private fun makeRawVisit(
        visitId: String = "vis_1",
        uid: String = "uid_sup_a",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        schoolId: String = "school_a1",
        planId: String = "plan_a1",
        assignmentId: String = "assign_a1",
        status: String = VisitStatus.SUBMITTED,
        createdAtMillis: Long = now - 10_000L
    ) = RawVisitDocument(
        documentId = visitId,
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = "موجه أ",
        administrationId = administrationId,
        schoolId = schoolId,
        schoolName = "مدرسة النصر",
        planId = planId,
        assignmentId = assignmentId,
        visitDate = createdAtMillis,
        latitude = 30.1234,
        longitude = 31.4321,
        gpsAccuracyMeters = 10f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
        notes = "زيارة محلية",
        status = status,
        isExempted = false,
        createdAtMillis = createdAtMillis
    )

    private fun makeVisitEntity(
        visitId: String = "vis_1",
        uid: String = "uid_sup_a",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        schoolId: String = "school_a1",
        planId: String = "plan_a1",
        assignmentId: String? = "assign_a1",
        createdAt: Long = now - 10_000L,
        syncStatus: String = VisitSyncStatus.PENDING,
        status: String = VisitStatus.SUBMITTED
    ) = VisitEntity(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = "موجه أ",
        administrationId = administrationId,
        schoolId = schoolId,
        schoolName = "مدرسة النصر",
        planId = planId,
        assignmentId = assignmentId,
        visitDate = createdAt,
        latitude = 30.1234,
        longitude = 31.4321,
        gpsAccuracyMeters = 10f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
        notes = "زيارة محلية",
        status = status,
        isExempted = false,
        createdAt = createdAt,
        syncStatus = syncStatus
    )

    private fun makeRawAssignment(
        assignmentId: String = "assign_a1",
        planId: String = "plan_a1",
        administrationId: String = "admin_a",
        supervisorId: String = "supa001",
        schoolId: String = "school_a1",
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Long = 3L,
        completedVisitId: String? = null
    ) = RawPlanAssignmentDocument(
        documentId = assignmentId,
        assignmentId = assignmentId,
        planId = planId,
        administrationId = administrationId,
        supervisorId = supervisorId,
        schoolId = schoolId,
        targetDateRaw = now + 86_400_000L,
        status = status,
        versionRaw = version,
        hasCompletedVisitIdField = completedVisitId != null,
        completedVisitIdRaw = completedVisitId,
        rawUpdatedAt = now - 20_000L
    )

    private fun seedStandardStore(
        assignmentVersion: Long = 4L
    ): FakeVisitApprovalStore {
        return FakeVisitApprovalStore().apply {
            visits["vis_1"] = makeRawVisit()
            assignments["assign_a1"] = makeRawAssignment(version = assignmentVersion)
            locks["assign_a1"] = RawAssignmentVisitLockDocument(
                assignmentId = "assign_a1",
                visitId = "vis_1",
                administrationId = "admin_a",
                supervisorId = "supa001",
                schoolId = "school_a1",
                active = true
            )
        }
    }

    private fun buildApprovalDataSource(
        callerUser: User?,
        store: FakeVisitApprovalStore,
        sessionBlockedReason: AuthSessionReadBlockReason? = null
    ): VisitApprovalRemoteDataSource {
        val sessionProvider = object : AuthSessionProvider {
            override fun getCurrentSession(): AuthenticatedAuthSession? =
                if (sessionBlockedReason != null || callerUser == null) {
                    null
                } else {
                    AuthenticatedAuthSession(callerUser.uid, callerUser.internalEmail, 100L)
                }

            override fun getSessionSnapshot(): AuthSessionSnapshot = when {
                sessionBlockedReason != null -> AuthSessionSnapshot.Blocked(sessionBlockedReason)
                callerUser == null -> AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
                else -> AuthSessionSnapshot.Authenticated(
                    AuthenticatedAuthSession(callerUser.uid, callerUser.internalEmail, 100L)
                )
            }
        }
        val userRemote = object : UserDirectoryRemoteSource {
            override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
                val u = callerUser ?: return Result.failure(SecurityException("Unauthenticated"))
                return Result.success(toRemoteSnapshot(u))
            }

            override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                Result.success(emptyList())
        }
        return VisitApprovalRemoteDataSource(
            gateway = store.gateway(),
            authSessionProvider = sessionProvider,
            userRemoteDataSource = userRemote
        )
    }

    private fun fakeAuthRepo(outcome: AuthOutcome) = object : AuthRepository {
        override suspend fun login(
            employeeId: String,
            password: String,
            rememberEmployeeId: Boolean,
            keepSignedIn: Boolean
        ): AuthOutcome = outcome

        override suspend fun restorePersistentSession(): AuthOutcome? = outcome
        override suspend fun verifyActiveSession(): AuthOutcome? = outcome
        override suspend fun signOut(): SignOutResult = SignOutResult.Completed
        override fun getRememberedEmployeeId(): String = ""
        override fun isRememberEmployeeIdEnabled(): Boolean = false
        override fun isKeepSignedInEnabled(): Boolean = false
    }

    private fun fakeMonthlyPlanRepo() = object : MonthlyPlanRepository {
        override fun observeMonthlyPlans(administrationId: String?, supervisorId: String?): Flow<List<MonthlyPlan>> =
            flowOf(emptyList())
        override fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlan?> = flowOf(null)
        override suspend fun refreshMonthlyPlans(administrationId: String?, supervisorId: String?): Result<Unit> =
            Result.success(Unit)
        override suspend fun fetchMonthlyPlanDetails(planId: String): Result<MonthlyPlan?> = Result.success(null)
        override suspend fun createMonthlyPlan(plan: MonthlyPlan, details: String, historyId: String?): Result<MonthlyPlan> =
            throw UnsupportedOperationException()
        override suspend fun updateMonthlyPlan(plan: MonthlyPlan, expectedVersion: Int, details: String, historyId: String?): Result<MonthlyPlan> =
            throw UnsupportedOperationException()
        override suspend fun changeMonthlyPlanStatus(
            planId: String,
            expectedAdministrationId: String,
            targetStatus: String,
            expectedVersion: Int,
            adminNotes: String?,
            details: String,
            historyId: String?,
            adminNotesUpdate: com.example.domain.model.AdminNotesUpdate
        ): Result<MonthlyPlan> = throw UnsupportedOperationException()
    }

    // -------------------------------------------------------------------------
    // 1. Authorized General Admin approval + actual version + permanent closure
    // -------------------------------------------------------------------------

    @Test
    fun `1_authorized_general_admin_approval_uses_actual_server_version_and_permanently_closes_assignment`() = runBlocking {
        val ga = makeUser("uid_ga", "ga001", UserRole.GENERAL_ADMIN, "ALL")
        val store = seedStandardStore(assignmentVersion = 7L)
        db.supervisionDao().insertVisit(makeVisitEntity(syncStatus = VisitSyncStatus.SYNCED))
        db.planAssignmentDao().insertAssignment(
            PlanAssignmentEntity(
                assignmentId = "assign_a1",
                planId = "plan_a1",
                administrationId = "admin_a",
                supervisorId = "supa001",
                schoolId = "school_a1",
                targetDate = now + 86_400_000L,
                status = PlanAssignmentStatus.UPCOMING,
                version = 1, // Deliberately stale local version! Must NOT be used on server.
                completedVisitId = null,
                updatedAt = now - 50_000L
            )
        )

        val approvalDs = buildApprovalDataSource(ga, store)
        val visitRemote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> =
                    store.visits.values.toList()
                override suspend fun queryVisitApprovals(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitApprovalDocument> =
                    store.approvals.values.toList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = store.visits[visitId]
                override suspend fun getVisitApproval(visitId: String): RawVisitApprovalDocument? = store.approvals[visitId]
                override suspend fun getAssignmentStatus(assignmentId: String): String? = store.assignments[assignmentId]?.status
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? = store.locks[assignmentId]
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = AuthSessionProvider { AuthenticatedAuthSession(ga.uid, ga.internalEmail, 1L) },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(ga))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )
        val repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = UserRepositoryImpl(db.userDao()),
            authSessionProvider = AuthSessionProvider { AuthenticatedAuthSession(ga.uid, ga.internalEmail, 1L) },
            visitRemoteDataSource = visitRemote,
            visitApprovalRemoteDataSource = approvalDs,
            planAssignmentDao = db.planAssignmentDao()
        )

        val visitDomain = db.supervisionDao().getAllVisits().first().single().let {
            Visit(
                it.visitId, it.uid, it.employeeId, it.supervisorName, it.administrationId,
                it.schoolId, it.schoolName, it.planId.orEmpty(), it.assignmentId,
                it.visitDate, it.latitude, it.longitude, it.gpsAccuracyMeters,
                it.googleMapsUrl, it.notes, it.status, it.isExempted, it.createdAt, it.syncStatus
            )
        }

        val approvalResult = repo.submitVisitDecision(visitDomain, VisitApprovalDecision.APPROVED, "زيارة مكتملة ومطابقة")
        assertTrue(approvalResult.isSuccess)
        val approval = approvalResult.getOrThrow()
        assertEquals(VisitApprovalDecision.APPROVED, approval.decision)
        assertEquals("ga001", approval.approvedBy)
        assertEquals("GENERAL_ADMIN", approval.approvedByRole)

        // Server assignment updated with actual version 7 + 1 = 8 and permanently closed
        val remoteAssignment = store.assignments["assign_a1"]!!
        assertEquals(PlanAssignmentStatus.COMPLETED, remoteAssignment.status)
        assertEquals("vis_1", remoteAssignment.completedVisitIdRaw)
        assertEquals(8L, remoteAssignment.versionRaw)

        // Visit document remains immutable (SUBMITTED), while visit_approvals holds APPROVED
        assertEquals(VisitStatus.SUBMITTED, store.visits["vis_1"]!!.status)
        assertEquals(VisitApprovalDecision.APPROVED, db.supervisionDao().getVisitApprovalByVisitId("vis_1")?.decision)
        val localAssignment = db.planAssignmentDao().getAssignmentById("assign_a1")!!
        assertEquals(PlanAssignmentStatus.COMPLETED, localAssignment.status)
        assertEquals(8, localAssignment.version)

        // Further visits for the closed assignment are permanently blocked locally!
        val secondSave = db.supervisionDao().saveVisitAtomicallyIfEligible(makeVisitEntity(visitId = "vis_2_blocked"))
        assertTrue(secondSave is LocalVisitAtomicSaveResult.AssignmentAlreadyApproved)
    }

    // -------------------------------------------------------------------------
    // 2. Authorized Administration Manager within own administration (+ ReportsViewModel)
    // -------------------------------------------------------------------------

    @Test
    fun `2_authorized_admin_manager_approves_within_own_administration_and_ReportsViewModel_scopes_and_tracks_approvals`() = runTest {
        val mgrA = makeUser("uid_mgr_a", "mgra001", UserRole.ADMINISTRATION_MANAGER, "admin_a")
        val store = seedStandardStore(assignmentVersion = 3L)
        db.supervisionDao().insertVisit(makeVisitEntity("vis_1", administrationId = "admin_a", syncStatus = VisitSyncStatus.SYNCED))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_other_admin", uid = "uid_sup_b", employeeId = "supb001", administrationId = "admin_b", schoolId = "school_b1", planId = "plan_b1", assignmentId = "assign_b1", syncStatus = VisitSyncStatus.SYNCED))
        db.planAssignmentDao().insertAssignment(makeRawAssignment(version = 3L).let {
            PlanAssignmentEntity("assign_a1", "plan_a1", "admin_a", "supa001", "school_a1", now + 86_400_000L, PlanAssignmentStatus.UPCOMING, 3, null, now)
        })

        val sessionProvider = AuthSessionProvider { AuthenticatedAuthSession(mgrA.uid, mgrA.internalEmail, 10L) }
        val approvalDs = buildApprovalDataSource(mgrA, store)
        val visitRemote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> =
                    store.visits.values.toList()
                override suspend fun queryVisitApprovals(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitApprovalDocument> =
                    store.approvals.values.toList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = store.visits[visitId]
                override suspend fun getVisitApproval(visitId: String): RawVisitApprovalDocument? = store.approvals[visitId]
                override suspend fun getAssignmentStatus(assignmentId: String): String? = store.assignments[assignmentId]?.status
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = sessionProvider,
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(mgrA))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        var refreshedAdminCalls = 0
        val repo = object : com.example.domain.repository.SupervisionRepository by SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = UserRepositoryImpl(db.userDao()),
            authSessionProvider = sessionProvider,
            visitRemoteDataSource = visitRemote,
            visitApprovalRemoteDataSource = approvalDs,
            planAssignmentDao = db.planAssignmentDao()
        ) {
            override suspend fun refreshAdministrations(): Result<Unit> {
                refreshedAdminCalls++
                return Result.success(Unit)
            }
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> = Result.success(Unit)
        }

        val vm = ReportsViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(fakeMonthlyPlanRepo()),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(fakeMonthlyPlanRepo()),
            supervisionRepository = repo,
            getAdministrationsUseCase = GetAdministrationsUseCase(repo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(repo),
            getUsersUseCase = GetUsersUseCase(UserRepositoryImpl(db.userDao())),
            refreshUsersUseCase = RefreshUsersUseCase(UserRepositoryImpl(db.userDao())),
            getSchoolsUseCase = GetSchoolsUseCase(repo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(repo),
            currentUser = mgrA,
            refreshVisitsUseCase = RefreshVisitsUseCase(repo),
            submitVisitDecisionUseCase = SubmitVisitDecisionUseCase(repo)
        )

        repeat(10) {
            advanceUntilIdle()
            if (vm.uiState.value.visits.isNotEmpty()) return@repeat
            Thread.sleep(15)
        }

        // Manager cannot switch to another administration and does NOT list administrations collection
        assertEquals(0, refreshedAdminCalls)
        assertFalse(vm.uiState.value.canSelectAdministrationFilter)
        assertEquals("admin_a", vm.uiState.value.selectedAdministrationFilter)
        vm.setAdministrationFilter("admin_b")
        assertEquals("admin_a", vm.uiState.value.selectedAdministrationFilter)
        assertEquals(listOf("vis_1"), vm.uiState.value.visits.map { it.visitId })

        val visitToApprove = vm.uiState.value.visits.single()
        vm.onVisitDecisionNotesChange("معتمد من مدير الإدارة")
        vm.submitVisitDecision(visitToApprove, VisitApprovalDecision.APPROVED)
        repeat(10) {
            advanceUntilIdle()
            if (vm.uiState.value.visitApprovals.isNotEmpty()) return@repeat
            Thread.sleep(15)
        }

        assertNull(vm.uiState.value.visitDecisionError)
        assertNotNull(vm.uiState.value.successMessage)
        assertEquals(VisitApprovalDecision.APPROVED, vm.uiState.value.visitApprovals.single().decision)
        assertEquals("ADMINISTRATION_MANAGER", store.approvals["vis_1"]?.approvedByRole)
        assertEquals(4L, store.assignments["assign_a1"]?.versionRaw)
        // Visit document itself stays immutable SUBMITTED
        assertEquals(VisitStatus.SUBMITTED, vm.uiState.value.visits.single().status)
    }

    // -------------------------------------------------------------------------
    // 3. Unauthorized approval & rejection attempts
    // -------------------------------------------------------------------------

    @Test
    fun `3_unauthorized_roles_cross_admin_manager_unauthenticated_and_inactive_accounts_are_denied`() = runBlocking {
        // Cross-administration manager (admin_b trying to decide admin_a visit)
        val mgrB = makeUser("uid_mgr_b", "mgrb001", UserRole.ADMINISTRATION_MANAGER, "admin_b")
        val storeCross = seedStandardStore()
        val crossRes = buildApprovalDataSource(mgrB, storeCross).submitVisitDecisionAtomic(
            "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, null
        )
        assertTrue(crossRes.isFailure)
        assertTrue(crossRes.exceptionOrNull() is SecurityException)
        assertTrue(storeCross.approvals.isEmpty())
        assertEquals(true, storeCross.locks["assign_a1"]?.active)

        // Supervisor trying to approve/reject their own visit
        val sup = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        val storeSup = seedStandardStore()
        val supApprove = buildApprovalDataSource(sup, storeSup).submitVisitDecisionAtomic(
            "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, null
        )
        val supReject = buildApprovalDataSource(sup, storeSup).submitVisitDecisionAtomic(
            "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.REJECTED, null
        )
        assertTrue(supApprove.exceptionOrNull() is SecurityException)
        assertTrue(supReject.exceptionOrNull() is SecurityException)
        assertTrue(storeSup.approvals.isEmpty())
        assertEquals(true, storeSup.locks["assign_a1"]?.active)

        // Unauthenticated / unapproved / inactive accounts
        val storeUnauth = seedStandardStore()
        val unauthRes = buildApprovalDataSource(null, storeUnauth).submitVisitDecisionAtomic(
            "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, null
        )
        assertTrue(unauthRes.exceptionOrNull() is SecurityException)

        val inactiveGa = makeUser("uid_ga_dead", "ga999", UserRole.GENERAL_ADMIN, "ALL", isActive = false, isApproved = true)
        val inactiveRes = buildApprovalDataSource(inactiveGa, storeUnauth).submitVisitDecisionAtomic(
            "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.REJECTED, null
        )
        assertTrue(inactiveRes.exceptionOrNull() is SecurityException)
        assertTrue(storeUnauth.approvals.isEmpty())
    }

    // -------------------------------------------------------------------------
    // 4 & 5. Rejection releases correct lock atomically & permits replacement visit
    // -------------------------------------------------------------------------

    @Test
    fun `4_5_rejection_atomically_releases_correct_lock_and_permits_replacement_visit_but_blocks_wrong_lock`() = runBlocking {
        val mgrA = makeUser("uid_mgr_a", "mgra001", UserRole.ADMINISTRATION_MANAGER, "admin_a")

        // Mismatched lock (lock owned by vis_other) must deny REJECTED for vis_1
        val storeWrongLock = seedStandardStore().apply {
            locks["assign_a1"] = RawAssignmentVisitLockDocument("assign_a1", "vis_other", "admin_a", "supa001", "school_a1", true)
        }
        val wrongLockRes = buildApprovalDataSource(mgrA, storeWrongLock).submitVisitDecisionAtomic(
            "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.REJECTED, "رفض"
        )
        assertTrue(wrongLockRes.isFailure)
        assertEquals(true, storeWrongLock.locks["assign_a1"]?.active)
        assertTrue(storeWrongLock.approvals.isEmpty())

        // Valid lock owned by vis_1 -> REJECTED releases lock atomically (active=false), keeps assignment open
        val store = seedStandardStore(assignmentVersion = 5L)
        db.supervisionDao().insertVisit(makeVisitEntity("vis_1", syncStatus = VisitSyncStatus.SYNCED))
        db.planAssignmentDao().insertAssignment(
            PlanAssignmentEntity("assign_a1", "plan_a1", "admin_a", "supa001", "school_a1", now + 86_400_000L, PlanAssignmentStatus.UPCOMING, 5, null, now)
        )
        val approvalDs = buildApprovalDataSource(mgrA, store)
        val supSession = AuthSessionProvider { AuthenticatedAuthSession("uid_sup_a", "emp.supa001@system.internal", 1L) }
        val repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = UserRepositoryImpl(db.userDao()),
            authSessionProvider = AuthSessionProvider { AuthenticatedAuthSession(mgrA.uid, mgrA.internalEmail, 1L) },
            visitApprovalRemoteDataSource = approvalDs,
            planAssignmentDao = db.planAssignmentDao()
        )

        val visit1Domain = db.supervisionDao().getAllVisits().first().single().let {
            Visit(it.visitId, it.uid, it.employeeId, it.supervisorName, it.administrationId, it.schoolId, it.schoolName, it.planId.orEmpty(), it.assignmentId, it.visitDate, it.latitude, it.longitude, it.gpsAccuracyMeters, it.googleMapsUrl, it.notes, it.status, it.isExempted, it.createdAt, it.syncStatus)
        }
        val rejectRes = repo.submitVisitDecision(visit1Domain, VisitApprovalDecision.REJECTED, "الإحداثيات غير واضحة")
        assertTrue(rejectRes.isSuccess)
        assertEquals(false, store.locks["assign_a1"]?.active)
        assertEquals("vis_1", store.locks["assign_a1"]?.visitId)
        assertEquals(PlanAssignmentStatus.UPCOMING, store.assignments["assign_a1"]?.status)
        assertEquals(5L, store.assignments["assign_a1"]?.versionRaw)

        // Supervisor can now save a replacement visit for assign_a1!
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        db.userDao().insertUser(
            UserEntity(
                employeeId = supUser.employeeId,
                uid = supUser.uid,
                fullName = supUser.fullName,
                role = supUser.role.name,
                administrationId = supUser.administrationId,
                specialization = supUser.specialization,
                phone = supUser.phone,
                internalEmail = supUser.internalEmail,
                isActive = supUser.isActive,
                isApproved = supUser.isApproved,
                createdAt = supUser.createdAt
            )
        )
        val supRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = UserRepositoryImpl(db.userDao()),
            authSessionProvider = supSession,
            visitRemoteDataSource = VisitRemoteDataSource(
                gateway = object : VisitFirestoreGateway {
                    override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                    override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                    override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                    override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
                },
                authSessionProvider = supSession
            )
        )
        val saveUseCase = SaveVisitUseCase(supRepo)
        val replacementVisit = Visit(
            visitId = "vis_replacement_2",
            uid = supUser.uid,
            employeeId = supUser.employeeId,
            supervisorName = supUser.fullName,
            administrationId = "admin_a",
            schoolId = "school_a1",
            schoolName = "مدرسة النصر",
            planId = "plan_a1",
            assignmentId = "assign_a1",
            visitDate = now + 2_000L,
            latitude = 30.1235,
            longitude = 31.4322,
            gpsAccuracyMeters = 9f,
            googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1235, 31.4322),
            notes = "زيارة بديلة بعد الرفض",
            status = VisitStatus.SUBMITTED,
            isExempted = false,
            createdAt = now + 2_000L,
            syncStatus = VisitSyncStatus.PENDING
        )
        val saveResult = saveUseCase(replacementVisit, PlanAssignmentStatus.UPCOMING)
        assertTrue(saveResult is SaveVisitResult.Success)
        assertEquals("vis_replacement_2", db.supervisionDao().getActiveVisitForAssignment("assign_a1")?.visitId)
    }

    // -------------------------------------------------------------------------
    // 6 & 7. Repeated decisions & mismatched relationships/status denied
    // -------------------------------------------------------------------------

    @Test
    fun `7_8_repeated_decisions_and_mismatched_assignment_supervisor_school_plan_relationships_are_denied`() = runBlocking {
        val ga = makeUser("uid_ga", "ga001", UserRole.GENERAL_ADMIN, "ALL")

        // 7a: Repeated decision after APPROVED denied
        val storeRepeat = seedStandardStore()
        val ds = buildApprovalDataSource(ga, storeRepeat)
        assertTrue(
            ds.submitVisitDecisionAtomic("vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, "أول قرار").isSuccess
        )
        val secondTry = ds.submitVisitDecisionAtomic(
            "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.REJECTED, "قرار ثان"
        )
        assertTrue(secondTry.isFailure)
        assertEquals(VisitApprovalDecision.APPROVED, storeRepeat.approvals["vis_1"]?.decision)

        // 7b: Repeated decision after REJECTED denied
        val storeRepeatReject = seedStandardStore()
        val dsReject = buildApprovalDataSource(ga, storeRepeatReject)
        assertTrue(
            dsReject.submitVisitDecisionAtomic("vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.REJECTED, "رفض أول").isSuccess
        )
        assertTrue(
            dsReject.submitVisitDecisionAtomic("vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, "إعادة اعتماد").isFailure
        )

        // 8a: Visit status != SUBMITTED denied
        val storeDraft = seedStandardStore().apply {
            visits["vis_1"] = makeRawVisit(status = VisitStatus.APPROVED)
        }
        assertTrue(
            buildApprovalDataSource(ga, storeDraft).submitVisitDecisionAtomic(
                "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, null
            ).isFailure
        )

        // 8b: Mismatched assignment supervisorId / schoolId / planId denied
        val storeWrongSup = seedStandardStore().apply {
            assignments["assign_a1"] = makeRawAssignment(supervisorId = "supa999")
        }
        assertTrue(
            buildApprovalDataSource(ga, storeWrongSup).submitVisitDecisionAtomic(
                "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, null
            ).isFailure
        )

        val storeWrongSchool = seedStandardStore().apply {
            assignments["assign_a1"] = makeRawAssignment(schoolId = "school_a99")
        }
        assertTrue(
            buildApprovalDataSource(ga, storeWrongSchool).submitVisitDecisionAtomic(
                "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.REJECTED, null
            ).isFailure
        )

        val storeWrongPlan = seedStandardStore().apply {
            assignments["assign_a1"] = makeRawAssignment(planId = "plan_other")
        }
        assertTrue(
            buildApprovalDataSource(ga, storeWrongPlan).submitVisitDecisionAtomic(
                "vis_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, null
            ).isFailure
        )
    }

    // -------------------------------------------------------------------------
    // 9 & 10. Permanent conflicts NOT retried vs transient failures remaining retryable (lock untouched)
    // -------------------------------------------------------------------------

    @Test
    fun `9_permanent_duplicate_and_validation_failures_are_never_retried_and_block_new_visits`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 1L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 1L)

        // (a1) Assignment COMPLETED before createVisit -> blocked locally before createVisit (0 create calls)
        // (a2) Server-side DuplicateAssignmentVisitConflictException with owningVisitId = null -> 1 create call
        // (b) Missing assignmentId -> PERMANENT_FAILURE
        // (c) Validation rejection (invalid coordinates & negative accuracy) -> PERMANENT_FAILURE
        db.supervisionDao().insertVisit(makeVisitEntity("vis_dup_closed", assignmentId = "assign_a1", createdAt = now - 40_000L))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_dup_unmerged", assignmentId = "assign_a3", createdAt = now - 30_000L))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_no_asg", assignmentId = null, createdAt = now - 20_000L))
        db.supervisionDao().insertVisit(
            makeVisitEntity("vis_bad_payload", assignmentId = "assign_a2", createdAt = now - 10_000L)
                .copy(latitude = 120.0, longitude = 0.0, gpsAccuracyMeters = -5f)
        )

        var createCalls = 0
        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String =
                    if (assignmentId == "assign_a1") PlanAssignmentStatus.COMPLETED else PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createCalls++
                    if (visitId == "vis_dup_unmerged") {
                        throw DuplicateAssignmentVisitConflictException(
                            assignmentId = "assign_a3",
                            owningVisitId = null,
                            isAssignmentCompletedOrApproved = true,
                            message = "التكليف مغلق."
                        )
                    }
                }
            },
            authSessionProvider = AuthSessionProvider { session },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(supUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(AuthOutcome.Success(supUser, proof)),
            authSessionProvider = AuthSessionProvider { session },
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        val pass1 = engine.syncPendingVisits().getOrThrow()
        assertEquals(4, pass1.totalPending)
        assertEquals(0, pass1.uploadedCount)
        assertEquals(4, pass1.failedPermanent)
        assertEquals(0, pass1.failedTransient)
        assertEquals(1, createCalls)

        assertEquals(VisitSyncStatus.DUPLICATE_CONFLICT, db.supervisionDao().getVisitById("vis_dup_closed")!!.syncStatus)
        assertEquals(VisitSyncStatus.DUPLICATE_CONFLICT, db.supervisionDao().getVisitById("vis_dup_unmerged")!!.syncStatus)
        assertEquals(VisitSyncStatus.PERMANENT_FAILURE, db.supervisionDao().getVisitById("vis_no_asg")!!.syncStatus)
        assertEquals(VisitSyncStatus.PERMANENT_FAILURE, db.supervisionDao().getVisitById("vis_bad_payload")!!.syncStatus)
        assertTrue(db.supervisionDao().getPendingVisitsForSync().isEmpty())

        // Subsequent Sync Now MUST NOT retry any of the 4 permanent items
        val pass2 = engine.syncPendingVisits().getOrThrow()
        assertEquals(0, pass2.totalPending)
        assertEquals(1, createCalls)

        // WorkManager worker finishes cleanly with success (no retry loop!)
        val app = context.applicationContext as SupervisorApplication
        app.setAppContainerForTesting(
            AppContainer(
                context = context,
                customDatabase = db,
                customAuthStateListenable = object : AuthStateListenable {
                    override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
                        listener(supUser.uid)
                        return AutoCloseable {}
                    }
                },
                customAuthBackendClient = object : AuthBackendClient {
                    override val currentUser = AuthBackendUser(supUser.uid, supUser.internalEmail)
                    override suspend fun signInWithEmailAndPassword(email: String, password: String) = currentUser
                    override fun signOut() {}
                },
                customProfileServerSource = object : UserProfileServerSource {
                    override suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData =
                        toRemoteSnapshot(supUser)
                },
                customVisitRemoteDataSource = remote,
                customTrustedServerTimeProvider = object : TrustedServerTimeProvider {
                    override fun isSupported(): Boolean = true
                    override suspend fun getTrustedServerTimeMillis(): Long = now
                }
            )
        )
        val workerResult = TestListenableWorkerBuilder<VisitSyncWorker>(context).setRunAttemptCount(0).build().doWork()
        assertEquals(ListenableWorker.Result.success(), workerResult)
        assertEquals(1, createCalls)

        // DUPLICATE_CONFLICT remains in Room and blocks registering another local visit for assign_a1 & assign_a3
        assertEquals("vis_dup_closed", db.supervisionDao().getActiveVisitForAssignment("assign_a1")?.visitId)
        assertEquals("vis_dup_unmerged", db.supervisionDao().getActiveVisitForAssignment("assign_a3")?.visitId)
        val anotherTry = db.supervisionDao().saveVisitAtomicallyIfEligible(makeVisitEntity("vis_dup_2", assignmentId = "assign_a1"))
        assertTrue(anotherTry is LocalVisitAtomicSaveResult.ActiveVisitConflict)
    }

    @Test
    fun `10_transient_network_failures_including_FAILED_status_remain_retryable_and_never_release_locks`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 1L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 1L)

        // Seed one row already marked FAILED (retryable technical failure) and one PENDING row
        db.supervisionDao().insertVisit(makeVisitEntity("vis_retry_failed", syncStatus = VisitSyncStatus.FAILED, assignmentId = "assign_a1", createdAt = now - 15_000L))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_retry_pending", syncStatus = VisitSyncStatus.PENDING, assignmentId = "assign_a2", createdAt = now - 10_000L))

        assertEquals(2, db.supervisionDao().getPendingVisitsForSync().size)

        val locks = mutableMapOf("assign_a_existing" to RawAssignmentVisitLockDocument("assign_a_existing", "vis_other", "admin_a", "supa001", "school_a1", true))
        var failTransiently = true
        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    if (failTransiently) {
                        if (visitId == "vis_retry_failed") {
                            throw IOException("Connection reset")
                        } else {
                            throw FirebaseFirestoreException("Deadline exceeded", FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)
                        }
                    }
                    val asg = data["assignmentId"] as String
                    locks[asg] = RawAssignmentVisitLockDocument(asg, visitId, "admin_a", "supa001", "school_a1", true)
                }
            },
            authSessionProvider = AuthSessionProvider { session },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(supUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(AuthOutcome.Success(supUser, proof)),
            authSessionProvider = AuthSessionProvider { session },
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        // Technical failure -> remains retryable, never releases any lock
        val failedPass = engine.syncPendingVisits().getOrThrow()
        assertEquals(2, failedPass.failedTransient)
        assertEquals(0, failedPass.failedPermanent)
        assertEquals(true, locks["assign_a_existing"]?.active)
        assertEquals(2, db.supervisionDao().getPendingVisitsForSync().size)

        // Worker returns Result.retry() for transient failures
        val app = context.applicationContext as SupervisorApplication
        app.setAppContainerForTesting(
            AppContainer(
                context = context,
                customDatabase = db,
                customAuthStateListenable = object : AuthStateListenable {
                    override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
                        listener(supUser.uid)
                        return AutoCloseable {}
                    }
                },
                customAuthBackendClient = object : AuthBackendClient {
                    override val currentUser = AuthBackendUser(supUser.uid, supUser.internalEmail)
                    override suspend fun signInWithEmailAndPassword(email: String, password: String) = currentUser
                    override fun signOut() {}
                },
                customProfileServerSource = object : UserProfileServerSource {
                    override suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData =
                        toRemoteSnapshot(supUser)
                },
                customVisitRemoteDataSource = remote,
                customTrustedServerTimeProvider = object : TrustedServerTimeProvider {
                    override fun isSupported(): Boolean = true
                    override suspend fun getTrustedServerTimeMillis(): Long = now
                }
            )
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            TestListenableWorkerBuilder<VisitSyncWorker>(context).setRunAttemptCount(0).build().doWork()
        )

        // Recovery pass: both retryable rows upload successfully
        failTransiently = false
        val recoveryPass = engine.syncPendingVisits().getOrThrow()
        assertEquals(2, recoveryPass.uploadedCount)
        assertEquals(0, recoveryPass.failedTransient)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_retry_failed")!!.syncStatus)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_retry_pending")!!.syncStatus)
        assertTrue(db.supervisionDao().getPendingVisitsForSync().isEmpty())
    }

    // -------------------------------------------------------------------------
    // 11. Same visitId with mismatched payload or conflicting lock rejected
    // -------------------------------------------------------------------------

    @Test
    fun `11_same_visitId_with_mismatched_immutable_payload_or_relations_is_rejected_not_marked_SYNCED`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 1L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 1L)
        val t = now - 10_000L

        db.supervisionDao().insertVisit(makeVisitEntity("vis_mismatch", createdAt = t))

        // Server doc differs ONLY in notes / gps / planId while sharing visitId
        val tamperedServerVisit = makeRawVisit("vis_mismatch", createdAtMillis = t).copy(notes = "ملاحظات مزورة")
        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument = tamperedServerVisit
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument =
                    RawAssignmentVisitLockDocument(assignmentId, "vis_mismatch", "admin_a", "supa001", "school_a1", true)
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
                }
            },
            authSessionProvider = AuthSessionProvider { session },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(supUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        // Direct unit check on matchesExistingVisit for each critical field difference
        val matchingPayload = mapOf<String, Any>(
            "visitId" to "vis_mismatch",
            "uid" to "uid_sup_a",
            "employeeId" to "supa001",
            "supervisorName" to "موجه أ",
            "administrationId" to "admin_a",
            "schoolId" to "school_a1",
            "schoolName" to "مدرسة النصر",
            "planId" to "plan_a1",
            "assignmentId" to "assign_a1",
            "visitDate" to t,
            "latitude" to 30.1234,
            "longitude" to 31.4321,
            "gpsAccuracyMeters" to 10f,
            "googleMapsUrl" to VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
            "notes" to "زيارة محلية",
            "status" to VisitStatus.SUBMITTED,
            "isExempted" to false,
            "createdAt" to Timestamp(Date(t))
        )
        assertTrue(remote.matchesExistingVisit(makeRawVisit("vis_mismatch", createdAtMillis = t), matchingPayload))
        assertFalse(remote.matchesExistingVisit(tamperedServerVisit, matchingPayload))
        assertFalse(remote.matchesExistingVisit(makeRawVisit("vis_mismatch", createdAtMillis = t).copy(latitude = 30.9999), matchingPayload))
        assertFalse(remote.matchesExistingVisit(makeRawVisit("vis_mismatch", createdAtMillis = t).copy(schoolId = "school_a2"), matchingPayload))
        assertFalse(remote.matchesExistingVisit(makeRawVisit("vis_mismatch", createdAtMillis = t).copy(planId = "plan_other"), matchingPayload))

        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(AuthOutcome.Success(supUser, proof)),
            authSessionProvider = AuthSessionProvider { session },
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        val summary = engine.syncPendingVisits().getOrThrow()
        assertEquals(0, summary.uploadedCount)
        assertEquals(1, summary.failedPermanent)
        assertEquals(VisitSyncStatus.PERMANENT_FAILURE, db.supervisionDao().getVisitById("vis_mismatch")!!.syncStatus)
        assertTrue(db.supervisionDao().getPendingVisitsForSync().isEmpty())

        // Also verify: if matching visit exists on server, but an active lock belongs to another visitId, NEVER treat as clean idempotent success
        val activeOtherLockGateway = object : VisitFirestoreGateway {
            override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
            override suspend fun getVisit(visitId: String): RawVisitDocument = makeRawVisit("vis_conflict_lock", createdAtMillis = t)
            override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
            override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
            override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument =
                RawAssignmentVisitLockDocument("assign_a1", "vis_other_owner", "admin_a", "supa001", "school_a1", true)
            override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                throw FirebaseFirestoreException("Exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
            }
        }
        val conflictResult = VisitRemoteDataSource(activeOtherLockGateway).createVisit(
            "vis_conflict_lock",
            matchingPayload.toMutableMap().apply { put("visitId", "vis_conflict_lock") }
        )
        assertTrue(conflictResult.exceptionOrNull() is DuplicateAssignmentVisitConflictException)
    }

    // -------------------------------------------------------------------------
    // 12. ABORTED transaction contention handled safely
    // -------------------------------------------------------------------------

    @Test
    fun `12_ABORTED_transaction_contention_handles_transient_retry_idempotent_commit_and_competing_lock_conflict`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 1L)
        val t = now - 10_000L
        val payload = mapOf<String, Any>(
            "visitId" to "vis_abort",
            "uid" to "uid_sup_a",
            "employeeId" to "supa001",
            "supervisorName" to "موجه أ",
            "administrationId" to "admin_a",
            "schoolId" to "school_a1",
            "schoolName" to "مدرسة النصر",
            "planId" to "plan_a1",
            "assignmentId" to "assign_a1",
            "visitDate" to t,
            "latitude" to 30.1234,
            "longitude" to 31.4321,
            "gpsAccuracyMeters" to 10f,
            "googleMapsUrl" to VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
            "notes" to "زيارة محلية",
            "status" to VisitStatus.SUBMITTED,
            "isExempted" to false,
            "createdAt" to Timestamp(Date(t))
        )

        // (a) Exhausted ABORTED contention without server commit -> stays transient FirebaseFirestoreException(ABORTED)
        val remoteTransientAbort = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Contention", FirebaseFirestoreException.Code.ABORTED)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val transientRes = remoteTransientAbort.createVisit("vis_abort", payload)
        assertEquals(FirebaseFirestoreException.Code.ABORTED, (transientRes.exceptionOrNull() as? FirebaseFirestoreException)?.code)

        // (b) Exhausted ABORTED where server committed exact matching visit & matching lock -> ALREADY_EXISTS_MATCHING
        val remoteCommittedAbort = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument = makeRawVisit("vis_abort", createdAtMillis = t)
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument =
                    RawAssignmentVisitLockDocument("assign_a1", "vis_abort", "admin_a", "supa001", "school_a1", true)
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Contention", FirebaseFirestoreException.Code.ABORTED)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        assertEquals(VisitCreateRemoteStatus.ALREADY_EXISTS_MATCHING, remoteCommittedAbort.createVisit("vis_abort", payload).getOrThrow())

        // (c) Exhausted ABORTED where competing device won the assignment lock -> DuplicateAssignmentVisitConflictException
        val remoteCompetingAbort = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument =
                    RawAssignmentVisitLockDocument("assign_a1", "vis_competitor", "admin_a", "supa001", "school_a1", true)
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Contention", FirebaseFirestoreException.Code.ABORTED)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val competitorRes = remoteCompetingAbort.createVisit("vis_abort", payload)
        val conflict = competitorRes.exceptionOrNull() as? DuplicateAssignmentVisitConflictException
        assertNotNull(conflict)
        assertEquals("vis_competitor", conflict!!.owningVisitId)
    }

    // -------------------------------------------------------------------------
    // UI Test: ReportsTabContent renders approval badges from visit_approvals and dispatches decisions
    // -------------------------------------------------------------------------

    @Test
    fun `compose_ReportsTabContent_displays_approval_status_from_visit_approvals_and_submits_decision`() = runTest {
        val ga = makeUser("uid_ga", "ga001", UserRole.GENERAL_ADMIN, "ALL")
        val store = seedStandardStore(assignmentVersion = 2L)
        db.supervisionDao().insertVisit(makeVisitEntity("vis_1", syncStatus = VisitSyncStatus.SYNCED))
        db.planAssignmentDao().insertAssignment(
            PlanAssignmentEntity("assign_a1", "plan_a1", "admin_a", "supa001", "school_a1", now + 86_400_000L, PlanAssignmentStatus.UPCOMING, 2, null, now)
        )

        val sessionProvider = AuthSessionProvider { AuthenticatedAuthSession(ga.uid, ga.internalEmail, 1L) }
        val repo = object : com.example.domain.repository.SupervisionRepository by SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = UserRepositoryImpl(db.userDao()),
            authSessionProvider = sessionProvider,
            visitRemoteDataSource = VisitRemoteDataSource(
                gateway = object : VisitFirestoreGateway {
                    override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> =
                        store.visits.values.toList()
                    override suspend fun queryVisitApprovals(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitApprovalDocument> =
                        store.approvals.values.toList()
                    override suspend fun getVisit(visitId: String): RawVisitDocument? = store.visits[visitId]
                    override suspend fun getAssignmentStatus(assignmentId: String): String? = store.assignments[assignmentId]?.status
                    override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
                },
                authSessionProvider = sessionProvider,
                userRemoteDataSource = object : UserDirectoryRemoteSource {
                    override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                        Result.success(toRemoteSnapshot(ga))
                    override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                        Result.success(emptyList())
                }
            ),
            visitApprovalRemoteDataSource = buildApprovalDataSource(ga, store),
            planAssignmentDao = db.planAssignmentDao()
        ) {
            override suspend fun refreshAdministrations(): Result<Unit> = Result.success(Unit)
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> = Result.success(Unit)
        }

        val vm = ReportsViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(fakeMonthlyPlanRepo()),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(fakeMonthlyPlanRepo()),
            supervisionRepository = repo,
            getAdministrationsUseCase = GetAdministrationsUseCase(repo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(repo),
            getUsersUseCase = GetUsersUseCase(UserRepositoryImpl(db.userDao())),
            refreshUsersUseCase = RefreshUsersUseCase(UserRepositoryImpl(db.userDao())),
            getSchoolsUseCase = GetSchoolsUseCase(repo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(repo),
            currentUser = ga,
            refreshVisitsUseCase = RefreshVisitsUseCase(repo),
            submitVisitDecisionUseCase = SubmitVisitDecisionUseCase(repo)
        )

        repeat(15) {
            advanceUntilIdle()
            if (vm.uiState.value.visits.isNotEmpty() && !vm.uiState.value.isRefreshing) return@repeat
            Thread.sleep(15)
        }
        assertEquals(1, vm.uiState.value.visits.size)

        composeRule.setContent {
            MaterialTheme {
                ReportsTabContent(viewModel = vm)
            }
        }

        composeRule.onNodeWithTag("tab_visits").performClick()
        advanceUntilIdle()
        composeRule.waitForIdle()
        assertEquals(2, vm.uiState.value.selectedTab)
        composeRule.onNodeWithTag("visit_report_card_vis_1").assertTextContains("بانتظار المراجعة", substring = true)

        // Open visit detail dialog and approve with notes
        composeRule.onNodeWithTag("visit_report_card_vis_1").performClick()
        advanceUntilIdle()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("visit_decision_notes_input").performTextInput("مطابقة ميدانية كاملة")
        composeRule.onNodeWithTag("approve_visit_button").performScrollTo().performClick()

        repeat(50) {
            advanceUntilIdle()
            composeRule.waitForIdle()
            if (vm.uiState.value.visitApprovals.isNotEmpty() &&
                vm.uiState.value.selectedVisitForDetail == null &&
                vm.uiState.value.successMessage != null
            ) {
                return@repeat
            }
            Thread.sleep(20)
        }
        assertEquals(
            "Expected approval in store; err=${vm.uiState.value.visitDecisionError}, submitting=${vm.uiState.value.isSubmittingVisitDecision}, msg=${vm.uiState.value.successMessage}",
            1,
            store.approvals.size
        )
        assertEquals(null, vm.uiState.value.visitDecisionError)
        assertEquals(1, vm.uiState.value.visitApprovals.size)
        assertEquals(null, vm.uiState.value.selectedVisitForDetail)
        composeRule.waitForIdle()

        // Approved status now comes from visit_approvals, dialog closes with success banner, card shows معتمدة
        composeRule.onNodeWithTag("reports_success_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("visit_report_card_vis_1").assertTextContains("معتمدة", substring = true)

        // Re-open the visit card: decision metadata is displayed and approve/reject buttons are hidden
        composeRule.onNodeWithTag("visit_report_card_vis_1").performClick()
        advanceUntilIdle()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("approve_visit_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("reject_visit_button").assertCountEquals(0)
        composeRule.onNodeWithText("متخذ القرار: ga001 (GENERAL_ADMIN)", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        assertEquals(VisitApprovalDecision.APPROVED, store.approvals["vis_1"]?.decision)
    }

    @Test
    fun `fail_closed_remediation_tests_for_relations_and_locks`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 1L)
        val t = now - 10_000L
        val payload = mapOf<String, Any>(
            "visitId" to "vis_fc_1",
            "uid" to "uid_sup_a",
            "employeeId" to "supa001",
            "supervisorName" to "موجه أ",
            "administrationId" to "admin_a",
            "schoolId" to "school_a1",
            "schoolName" to "مدرسة النصر",
            "planId" to "plan_a1",
            "assignmentId" to "assign_a1",
            "visitDate" to t,
            "latitude" to 30.1234,
            "longitude" to 31.4321,
            "gpsAccuracyMeters" to 10f,
            "googleMapsUrl" to VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
            "notes" to "زيارة محلية",
            "status" to VisitStatus.SUBMITTED,
            "isExempted" to false,
            "createdAt" to Timestamp(Date(t))
        )

        // 1. getAssignmentRelations throws IOException -> operation must not succeed and remains retryable (IOException propagates)
        val remoteIoRels = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument = makeRawVisit("vis_fc_1", createdAtMillis = t)
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    throw IOException("Network dropped")
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val res1 = remoteIoRels.createVisit("vis_fc_1", payload)
        assertTrue(res1.isFailure)
        assertTrue(res1.exceptionOrNull() is IOException)

        // 2. getAssignmentRelations throws PERMISSION_DENIED -> operation fails safely without being treated as valid
        val remotePermRels = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument = makeRawVisit("vis_fc_1", createdAtMillis = t)
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    throw FirebaseFirestoreException("Denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val res2 = remotePermRels.createVisit("vis_fc_1", payload)
        assertTrue(res2.isFailure)
        assertTrue((res2.exceptionOrNull() as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED)

        // 3. getAssignmentVisitLock throws IOException -> operation must not return ALREADY_EXISTS_MATCHING
        val remoteIoLock = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument = makeRawVisit("vis_fc_1", createdAtMillis = t)
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? =
                    throw IOException("Lock read timeout")
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val res3 = remoteIoLock.createVisit("vis_fc_1", payload)
        assertTrue(res3.isFailure)
        assertTrue(res3.exceptionOrNull() is IOException)

        // 4. getAssignmentVisitLock throws UNAVAILABLE -> operation remains retryable and lock is untouched
        val remoteUnavailLock = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument = makeRawVisit("vis_fc_1", createdAtMillis = t)
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? =
                    throw FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val res4 = remoteUnavailLock.createVisit("vis_fc_1", payload)
        assertTrue(res4.isFailure)
        assertEquals(FirebaseFirestoreException.Code.UNAVAILABLE, (res4.exceptionOrNull() as? FirebaseFirestoreException)?.code)

        // 5. Duplicate-conflict verification read fails transiently -> does not convert error to PERMANENT_FAILURE (propagates IOException/Unavailable)
        val remoteTransConflict = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String =
                    throw IOException("Transient read failure")
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Precondition", FirebaseFirestoreException.Code.FAILED_PRECONDITION)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val res5 = remoteTransConflict.createVisit("vis_fc_1", payload)
        assertTrue(res5.isFailure)
        assertTrue(res5.exceptionOrNull() is IOException)

        // 8. Successful exact idempotent retries still work when assignment relations and lock are both successfully verified
        val remoteSuccessIdem = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument = makeRawVisit("vis_fc_1", createdAtMillis = t)
                    .copy(assignmentId = "assign_a1", administrationId = "admin_a", employeeId = "supa001", schoolId = "school_a1", planId = "plan_a1")
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument =
                    RawAssignmentVisitLockDocument(assignmentId, "vis_fc_1", "admin_a", "supa001", "school_a1", true)
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val res8 = remoteSuccessIdem.createVisit("vis_fc_1", payload)
        assertEquals(VisitCreateRemoteStatus.ALREADY_EXISTS_MATCHING, res8.getOrThrow())
    }
}
