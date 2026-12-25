package com.example

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.MonthlyPlanEntity
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.SchoolEntity
import com.example.data.local.VisitApprovalEntity
import com.example.data.local.VisitEntity
import com.example.data.location.DeviceLocationProvider
import com.example.data.location.LocationAcquisitionResult
import com.example.data.remote.DeferredUnverifiedServerTimeProvider
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.remote.VisitSyncEngine
import com.example.data.repository.MonthlyPlanRepositoryImpl
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.MonthlyPlanRepository
import com.example.domain.repository.PlanAssignmentRepository
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.RefreshVisitsUseCase
import com.example.domain.usecase.SaveVisitUseCase
import com.example.domain.usecase.SyncPendingVisitsUseCase
import com.example.presentation.supervisor.SupervisorVisitsTabContent
import com.example.presentation.supervisor.SupervisorVisitsViewModel
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SupervisorVisitsViewModelAndGpsTest {

    @get:org.junit.Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var userRepo: UserRepositoryImpl
    private val now = 1_780_000_000_000L

    private val supervisor = User(
        uid = "uid_sup_a",
        employeeId = "supa001",
        fullName = "أحمد علي",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_a",
        specialization = "رياضيات",
        phone = "01012345678",
        internalEmail = "emp.supa001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 86_400_000L
    )

    private val sessionProvider = AuthSessionProvider {
        AuthenticatedAuthSession(supervisor.uid, supervisor.internalEmail, 1L)
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        userRepo = UserRepositoryImpl(db.userDao(), sessionProvider)
        runBlocking {
            val proof = AuthVerificationState.ServerVerified(
                uid = supervisor.uid,
                employeeId = supervisor.employeeId,
                internalEmail = supervisor.internalEmail,
                sessionEpoch = 1L
            )
            userRepo.saveVerifiedUser(ServerVerifiedUser.fromServerVerification(supervisor, proof))
            db.supervisionDao().insertSchool(
                SchoolEntity(
                    schoolId = "school_a1",
                    name = "مدرسة النهضة",
                    type = "SCHOOL",
                    administrationId = "admin_a",
                    address = "القاهرة",
                    latitude = 30.0,
                    longitude = 31.0,
                    isActive = true
                )
            )
            db.monthlyPlanDao().insertMonthlyPlan(
                MonthlyPlanEntity(
                    planId = "plan_open",
                    month = 6,
                    year = 2026,
                    administrationId = "admin_a",
                    supervisorId = "supa001",
                    status = MonthlyPlanStatus.APPROVED,
                    version = 1,
                    adminNotes = null
                )
            )
            db.monthlyPlanDao().insertMonthlyPlan(
                MonthlyPlanEntity(
                    planId = "plan_cancelled",
                    month = 6,
                    year = 2026,
                    administrationId = "admin_a",
                    supervisorId = "supa001",
                    status = MonthlyPlanStatus.CANCELLED,
                    version = 1,
                    adminNotes = null
                )
            )
            db.planAssignmentDao().insertAssignments(
                listOf(
                    PlanAssignmentEntity(
                        assignmentId = "asg_open",
                        planId = "plan_open",
                        administrationId = "admin_a",
                        supervisorId = "supa001",
                        schoolId = "school_a1",
                        targetDate = now,
                        status = PlanAssignmentStatus.DUE_TODAY,
                        version = 1
                    ),
                    PlanAssignmentEntity(
                        assignmentId = "asg_completed",
                        planId = "plan_open",
                        administrationId = "admin_a",
                        supervisorId = "supa001",
                        schoolId = "school_a1",
                        targetDate = now,
                        status = PlanAssignmentStatus.COMPLETED,
                        version = 1
                    ),
                    PlanAssignmentEntity(
                        assignmentId = "asg_in_cancelled_plan",
                        planId = "plan_cancelled",
                        administrationId = "admin_a",
                        supervisorId = "supa001",
                        schoolId = "school_a1",
                        targetDate = now,
                        status = PlanAssignmentStatus.UPCOMING,
                        version = 1
                    )
                )
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        locationProvider: DeviceLocationProvider
    ): SupervisorVisitsViewModel {
        val syncEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = object : AuthRepository {
                override suspend fun login(employeeId: String, password: String, rememberEmployeeId: Boolean, keepSignedIn: Boolean): AuthOutcome =
                    throw UnsupportedOperationException()
                override suspend fun restorePersistentSession(): AuthOutcome? = null
                override suspend fun verifyActiveSession(): AuthOutcome? =
                    AuthOutcome.Success(
                        supervisor,
                        AuthVerificationState.ServerVerified(supervisor.uid, supervisor.employeeId, supervisor.internalEmail, 1L)
                    )
                override suspend fun signOut(): SignOutResult = SignOutResult.Completed
                override fun getRememberedEmployeeId(): String = ""
                override fun isRememberEmployeeIdEnabled(): Boolean = false
                override fun isKeepSignedInEnabled(): Boolean = false
            },
            authSessionProvider = sessionProvider,
            visitRemoteDataSource = VisitRemoteDataSource(
                gateway = object : com.example.data.remote.VisitFirestoreGateway {
                    override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?) = emptyList<com.example.data.remote.RawVisitDocument>()
                    override suspend fun getVisit(visitId: String) = null
                    override suspend fun getAssignmentStatus(assignmentId: String): String? = null
                    override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
                },
                authSessionProvider = sessionProvider
            ),
            trustedServerTimeProvider = DeferredUnverifiedServerTimeProvider
        )
        val supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider,
            visitSyncEngine = syncEngine
        )
        val planRepo = object : MonthlyPlanRepository {
            override fun observeMonthlyPlans(administrationId: String?, supervisorId: String?): Flow<List<MonthlyPlan>> =
                db.monthlyPlanDao().getMonthlyPlansBySupervisor(administrationId!!, supervisorId!!).map { entities ->
                    entities.map {
                        MonthlyPlan(
                            planId = it.planId,
                            month = it.month,
                            year = it.year,
                            administrationId = it.administrationId,
                            supervisorId = it.supervisorId,
                            status = it.status,
                            version = it.version,
                            adminNotes = it.adminNotes,
                            createdBy = it.createdBy,
                            createdAt = it.createdAt,
                            updatedAt = it.updatedAt
                        )
                    }
                }
            override fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlan?> = throw UnsupportedOperationException()
            override suspend fun refreshMonthlyPlans(administrationId: String?, supervisorId: String?) = Result.success(Unit)
            override suspend fun fetchMonthlyPlanDetails(planId: String) = Result.success(null)
            override suspend fun createMonthlyPlan(plan: MonthlyPlan, details: String, historyId: String?) = throw UnsupportedOperationException()
            override suspend fun updateMonthlyPlan(plan: MonthlyPlan, expectedVersion: Int, details: String, historyId: String?) = throw UnsupportedOperationException()
            override suspend fun changeMonthlyPlanStatus(
                planId: String,
                expectedAdministrationId: String,
                targetStatus: String,
                expectedVersion: Int,
                adminNotes: String?,
                details: String,
                historyId: String?,
                adminNotesUpdate: com.example.domain.model.AdminNotesUpdate
            ) = throw UnsupportedOperationException()
        }
        val asgRepo = object : PlanAssignmentRepository {
            override fun observeAssignments(planId: String?, administrationId: String?, supervisorId: String?): Flow<List<PlanAssignment>> =
                db.planAssignmentDao().getAssignmentsBySupervisor(administrationId!!, supervisorId!!).map { entities ->
                    entities.map {
                        PlanAssignment(
                            assignmentId = it.assignmentId,
                            planId = it.planId,
                            administrationId = it.administrationId,
                            supervisorId = it.supervisorId,
                            schoolId = it.schoolId,
                            targetDate = it.targetDate,
                            status = it.status,
                            version = it.version,
                            completedVisitId = it.completedVisitId,
                            updatedAt = it.updatedAt
                        )
                    }
                }
            override suspend fun refreshAssignments(planId: String?, administrationId: String?, supervisorId: String?) = Result.success(Unit)
            override suspend fun fetchAssignmentsForPlan(planId: String) = Result.success(emptyList<PlanAssignment>())
            override suspend fun createAssignment(assignment: PlanAssignment, details: String, historyId: String?) = throw UnsupportedOperationException()
            override suspend fun updateAssignment(assignment: PlanAssignment, expectedVersion: Int, details: String, historyId: String?) = throw UnsupportedOperationException()
        }

        return SupervisorVisitsViewModel(
            supervisionRepository = supervisionRepo,
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo),
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(asgRepo),
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            saveVisitUseCase = SaveVisitUseCase(supervisionRepo),
            syncPendingVisitsUseCase = SyncPendingVisitsUseCase(supervisionRepo),
            deviceLocationProvider = locationProvider,
            authSessionProvider = sessionProvider,
            currentUser = supervisor
        )
    }

    private fun createViewModelWithRemoteApprovals(
        locationProvider: DeviceLocationProvider,
        remoteVisitsProvider: () -> List<com.example.data.remote.RawVisitDocument>,
        remoteApprovalsProvider: () -> List<com.example.data.remote.RawVisitApprovalDocument>
    ): SupervisorVisitsViewModel {
        val remote = VisitRemoteDataSource(
            gateway = object : com.example.data.remote.VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?) =
                    remoteVisitsProvider()
                override suspend fun queryVisitApprovals(administrationId: String?, supervisorEmployeeId: String?) =
                    remoteApprovalsProvider()
                override suspend fun getVisit(visitId: String) = null
                override suspend fun getAssignmentStatus(assignmentId: String): String? = null
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = sessionProvider,
            userRemoteDataSource = object : com.example.data.remote.UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String) = Result.success(
                    com.example.security.RemoteUserSnapshotData(
                        exists = true,
                        uid = supervisor.uid,
                        employeeId = supervisor.employeeId,
                        fullName = supervisor.fullName,
                        roleRaw = supervisor.role.name,
                        administrationId = supervisor.administrationId,
                        specialization = supervisor.specialization,
                        phone = supervisor.phone,
                        internalEmail = supervisor.internalEmail,
                        isActive = true,
                        isApproved = true,
                        rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(supervisor.createdAt))
                    )
                )
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String) =
                    Result.success(emptyList<User>())
            }
        )
        val syncEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = object : AuthRepository {
                override suspend fun login(employeeId: String, password: String, rememberEmployeeId: Boolean, keepSignedIn: Boolean): AuthOutcome =
                    throw UnsupportedOperationException()
                override suspend fun restorePersistentSession(): AuthOutcome? = null
                override suspend fun verifyActiveSession(): AuthOutcome? = null
                override suspend fun signOut(): SignOutResult = SignOutResult.Completed
                override fun getRememberedEmployeeId(): String = ""
                override fun isRememberEmployeeIdEnabled(): Boolean = false
                override fun isKeepSignedInEnabled(): Boolean = false
            },
            authSessionProvider = sessionProvider,
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = DeferredUnverifiedServerTimeProvider
        )
        val supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider,
            visitRemoteDataSource = remote,
            visitSyncEngine = syncEngine
        )
        val planRepo = object : MonthlyPlanRepository {
            override fun observeMonthlyPlans(administrationId: String?, supervisorId: String?): Flow<List<MonthlyPlan>> =
                db.monthlyPlanDao().getMonthlyPlansBySupervisor(administrationId!!, supervisorId!!).map { entities ->
                    entities.map {
                        MonthlyPlan(it.planId, it.month, it.year, it.administrationId, it.supervisorId, it.status, it.version, it.adminNotes, it.createdBy, it.createdAt, it.updatedAt)
                    }
                }
            override fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlan?> = throw UnsupportedOperationException()
            override suspend fun refreshMonthlyPlans(administrationId: String?, supervisorId: String?) = Result.success(Unit)
            override suspend fun fetchMonthlyPlanDetails(planId: String) = Result.success(null)
            override suspend fun createMonthlyPlan(plan: MonthlyPlan, details: String, historyId: String?) = throw UnsupportedOperationException()
            override suspend fun updateMonthlyPlan(plan: MonthlyPlan, expectedVersion: Int, details: String, historyId: String?) = throw UnsupportedOperationException()
            override suspend fun changeMonthlyPlanStatus(planId: String, expectedAdministrationId: String, targetStatus: String, expectedVersion: Int, adminNotes: String?, details: String, historyId: String?, adminNotesUpdate: com.example.domain.model.AdminNotesUpdate) = throw UnsupportedOperationException()
        }
        val asgRepo = object : PlanAssignmentRepository {
            override fun observeAssignments(planId: String?, administrationId: String?, supervisorId: String?): Flow<List<PlanAssignment>> =
                db.planAssignmentDao().getAssignmentsBySupervisor(administrationId!!, supervisorId!!).map { entities ->
                    entities.map {
                        PlanAssignment(it.assignmentId, it.planId, it.administrationId, it.supervisorId, it.schoolId, it.targetDate, it.status, it.version, it.completedVisitId, it.updatedAt)
                    }
                }
            override suspend fun refreshAssignments(planId: String?, administrationId: String?, supervisorId: String?) = Result.success(Unit)
            override suspend fun fetchAssignmentsForPlan(planId: String) = Result.success(emptyList<PlanAssignment>())
            override suspend fun createAssignment(assignment: PlanAssignment, details: String, historyId: String?) = throw UnsupportedOperationException()
            override suspend fun updateAssignment(assignment: PlanAssignment, expectedVersion: Int, details: String, historyId: String?) = throw UnsupportedOperationException()
        }
        return SupervisorVisitsViewModel(
            supervisionRepository = supervisionRepo,
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo),
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(asgRepo),
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            saveVisitUseCase = SaveVisitUseCase(supervisionRepo),
            syncPendingVisitsUseCase = SyncPendingVisitsUseCase(supervisionRepo),
            deviceLocationProvider = locationProvider,
            authSessionProvider = sessionProvider,
            currentUser = supervisor,
            refreshVisitsUseCase = RefreshVisitsUseCase(supervisionRepo)
        )
    }

    @Test
    fun `filters eligible open assignments, requires GPS without fabrication, and saves locally as PENDING under Option 1C`() = runTest {
        var nextLocationResult: LocationAcquisitionResult = LocationAcquisitionResult.LocationServicesDisabled
        val fakeLocationProvider = object : DeviceLocationProvider {
            override fun hasLocationPermission(): Boolean = true
            override fun isLocationEnabled(): Boolean = true
            override suspend fun acquireCurrentLocation(): LocationAcquisitionResult = nextLocationResult
        }

        val vm = createViewModel(fakeLocationProvider)
        repeat(10) {
            advanceUntilIdle()
            if (vm.uiState.value.eligibleAssignments.isNotEmpty()) return@repeat
            Thread.sleep(20)
        }

        // Only asg_open should be eligible
        assertEquals(listOf("asg_open"), vm.uiState.value.eligibleAssignments.map { it.assignmentId })

        // Open via FAB or assignment card
        vm.openRecordDialog(
            PlanAssignment(
                assignmentId = "asg_open",
                planId = "plan_open",
                administrationId = "admin_a",
                supervisorId = "supa001",
                schoolId = "school_a1",
                targetDate = now,
                status = PlanAssignmentStatus.DUE_TODAY,
                version = 1
            )
        )
        assertTrue(vm.uiState.value.isRecordDialogVisible)
        assertEquals("asg_open", vm.uiState.value.selectedAssignmentId)

        // Attempting to submit without GPS is rejected without fabricating coordinates
        vm.submitVisit()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.formErrorMessage)
        assertTrue(db.supervisionDao().getAllVisits().first().isEmpty())

        // GPS disabled reports clear error and keeps coordinates null
        vm.captureLocation()
        advanceUntilIdle()
        assertNull(vm.uiState.value.capturedLatitude)
        assertNotNull(vm.uiState.value.locationErrorMessage)

        // Successful GPS acquisition displays coordinates + accuracy and enables local save
        nextLocationResult = LocationAcquisitionResult.Success(
            latitude = 30.056123,
            longitude = 31.239456,
            accuracyMeters = 6.5f
        )
        vm.captureLocation()
        advanceUntilIdle()
        assertEquals(30.056123, vm.uiState.value.capturedLatitude!!, 0.000001)
        assertEquals(31.239456, vm.uiState.value.capturedLongitude!!, 0.000001)
        assertEquals(6.5f, vm.uiState.value.capturedAccuracyMeters!!, 0.01f)

        vm.onNotesChange("تمت متابعة الفصول الدراسية")
        vm.submitVisit()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isRecordDialogVisible)
        assertTrue(vm.uiState.value.successMessage!!.contains("محليًا"))

        val savedVisits = db.supervisionDao().getAllVisits().first()
        assertEquals(1, savedVisits.size)
        val saved = savedVisits.first()
        assertEquals(VisitSyncStatus.PENDING, saved.syncStatus)
        assertEquals(30.056123, saved.latitude, 0.000001)
        assertEquals(31.239456, saved.longitude, 0.000001)
        assertEquals(6.5f, saved.gpsAccuracyMeters, 0.01f)
        assertTrue(saved.createdAt!! > 0L)

        // Manual sync under Option 1C keeps visit PENDING and reports deferral honestly
        vm.syncNow()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.syncStatusMessage)
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getAllVisits().first().first().syncStatus)
    }

    @Test
    fun `permission denial and permanent denial states are surfaced clearly`() = runTest {
        val fakeLocationProvider = object : DeviceLocationProvider {
            override fun hasLocationPermission(): Boolean = false
            override fun isLocationEnabled(): Boolean = false
            override suspend fun acquireCurrentLocation(): LocationAcquisitionResult =
                LocationAcquisitionResult.PermissionDenied
        }

        val vm = createViewModel(fakeLocationProvider)
        advanceUntilIdle()
        vm.openRecordDialog()

        // First denial (rationale available)
        vm.onPermissionResult(granted = false, shouldShowRationaleAfterDenial = true)
        assertTrue(vm.uiState.value.isPermissionDenied)
        assertFalse(vm.uiState.value.isPermissionPermanentlyDenied)
        assertNotNull(vm.uiState.value.locationErrorMessage)

        // Permanent denial (shouldShowRationale == false)
        vm.onPermissionResult(granted = false, shouldShowRationaleAfterDenial = false)
        assertTrue(vm.uiState.value.isPermissionDenied)
        assertTrue(vm.uiState.value.isPermissionPermanentlyDenied)
        assertTrue(vm.uiState.value.locationErrorMessage!!.contains("بشكل دائم"))
    }

    @Test
    fun `excludes assignments with active visits, rechecks dialog open and submit, shows Arabic message, and unlocks after remote REJECTED`() = runTest {
        val fakeLocationProvider = object : DeviceLocationProvider {
            override fun hasLocationPermission(): Boolean = true
            override fun isLocationEnabled(): Boolean = true
            override suspend fun acquireCurrentLocation(): LocationAcquisitionResult =
                LocationAcquisitionResult.Success(30.056123, 31.239456, 5.0f)
        }

        val remoteVisits = mutableListOf<com.example.data.remote.RawVisitDocument>()
        val remoteApprovals = mutableListOf<com.example.data.remote.RawVisitApprovalDocument>()

        val vm = createViewModelWithRemoteApprovals(
            locationProvider = fakeLocationProvider,
            remoteVisitsProvider = { remoteVisits.toList() },
            remoteApprovalsProvider = { remoteApprovals.toList() }
        )

        repeat(10) {
            advanceUntilIdle()
            if (vm.uiState.value.eligibleAssignments.isNotEmpty()) return@repeat
            Thread.sleep(20)
        }
        assertEquals(listOf("asg_open"), vm.uiState.value.eligibleAssignments.map { it.assignmentId })

        val openAsg = PlanAssignment(
            assignmentId = "asg_open",
            planId = "plan_open",
            administrationId = "admin_a",
            supervisorId = "supa001",
            schoolId = "school_a1",
            targetDate = now,
            status = PlanAssignmentStatus.DUE_TODAY,
            version = 1
        )
        val completedAsg = PlanAssignment(
            assignmentId = "asg_completed",
            planId = "plan_open",
            administrationId = "admin_a",
            supervisorId = "supa001",
            schoolId = "school_a1",
            targetDate = now,
            status = PlanAssignmentStatus.COMPLETED,
            version = 2
        )

        // 1. Open dialog for approved/completed assignment -> blocked with clear Arabic message
        vm.openRecordDialog(completedAsg)
        assertFalse(vm.uiState.value.isRecordDialogVisible)
        assertTrue(vm.uiState.value.errorMessage!!.contains("اعتماد"))

        // 2. Save first visit on asg_open -> becomes excluded from eligibleAssignments
        vm.openRecordDialog(openAsg)
        assertTrue(vm.uiState.value.isRecordDialogVisible)
        vm.captureLocation()
        advanceUntilIdle()
        vm.submitVisit()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isRecordDialogVisible)
        assertTrue(vm.uiState.value.eligibleAssignments.isEmpty())
        val firstVisit = db.supervisionDao().getAllVisits().first().single()

        // 3. Trying to open record dialog again for asg_open while visit is awaiting approval -> blocked with clear Arabic message
        vm.openRecordDialog(openAsg)
        assertFalse(vm.uiState.value.isRecordDialogVisible)
        assertTrue(vm.uiState.value.errorMessage!!.contains("بانتظار المراجعة والاعتماد"))

        // 4. Simulate dialog already open when remote/local active visit exists -> submitVisit rechecks and rejects
        vm.openRecordDialog()
        assertTrue(vm.uiState.value.isRecordDialogVisible)
        assertTrue(vm.uiState.value.eligibleAssignments.isEmpty())
        vm.captureLocation()
        advanceUntilIdle()
        vm.submitVisit()
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.formErrorMessage)
        assertEquals(1, db.supervisionDao().getAllVisits().first().size)
        vm.dismissRecordDialog()

        // 5. Remote REJECTED approval synced into Room -> asg_open becomes eligible again!
        remoteApprovals += com.example.data.remote.RawVisitApprovalDocument(
            documentId = firstVisit.visitId,
            visitId = firstVisit.visitId,
            assignmentId = "asg_open",
            planId = "plan_open",
            schoolId = "school_a1",
            supervisorId = "supa001",
            administrationId = "admin_a",
            decision = "REJECTED",
            notes = "مطلوب إعادة الزيارة",
            approvedBy = "mgradm1",
            approvedByUid = "uid_mgr",
            approvedByRole = "ADMINISTRATION_MANAGER",
            createdAtMillis = now + 5_000L
        )
        vm.refreshData()
        repeat(10) {
            advanceUntilIdle()
            if (vm.uiState.value.eligibleAssignments.isNotEmpty()) return@repeat
            Thread.sleep(20)
        }
        assertEquals(listOf("asg_open"), vm.uiState.value.eligibleAssignments.map { it.assignmentId })

        vm.openRecordDialog(openAsg)
        assertTrue(vm.uiState.value.isRecordDialogVisible)
        vm.captureLocation()
        advanceUntilIdle()
        vm.submitVisit()
        advanceUntilIdle()
        assertFalse(vm.uiState.value.isRecordDialogVisible)
        assertEquals(2, db.supervisionDao().getAllVisits().first().size)
    }

    @Test
    fun `refreshData preserves Room cached visits and renders sanitized Arabic error banner on PERMISSION_DENIED`() = runTest {
        db.supervisionDao().insertVisit(
            VisitEntity(
                visitId = "vis_cached_1",
                uid = supervisor.uid,
                employeeId = supervisor.employeeId,
                supervisorName = supervisor.fullName,
                administrationId = "admin_a",
                schoolId = "school_a1",
                schoolName = "مدرسة النهضة",
                planId = "plan_open",
                assignmentId = "asg_open",
                visitDate = now,
                latitude = 30.05,
                longitude = 31.23,
                gpsAccuracyMeters = 5.0f,
                googleMapsUrl = "https://maps.google.com/?q=30.05,31.23",
                notes = "زيارة مخزنة محليًا",
                status = VisitStatus.SUBMITTED,
                isExempted = false,
                createdAt = now,
                syncStatus = VisitSyncStatus.SYNCED
            )
        )
        db.supervisionDao().upsertVisitApprovals(
            listOf(
                VisitApprovalEntity(
                    visitId = "vis_cached_1",
                    assignmentId = "asg_open",
                    planId = "plan_open",
                    schoolId = "school_a1",
                    supervisorId = supervisor.employeeId,
                    administrationId = "admin_a",
                    decision = "APPROVED",
                    notes = "معتمدة",
                    approvedBy = "mgradm1",
                    approvedByUid = "uid_mgr",
                    approvedByRole = "ADMINISTRATION_MANAGER",
                    createdAt = now + 2_000L
                )
            )
        )

        val fakeLocationProvider = object : DeviceLocationProvider {
            override fun hasLocationPermission(): Boolean = true
            override fun isLocationEnabled(): Boolean = true
            override suspend fun acquireCurrentLocation(): LocationAcquisitionResult =
                LocationAcquisitionResult.Success(30.05, 31.23, 5.0f)
        }

        val vm = createViewModelWithRemoteApprovals(
            locationProvider = fakeLocationProvider,
            remoteVisitsProvider = {
                throw FirebaseFirestoreException(
                    "PERMISSION_DENIED: Missing or insufficient permissions at /visits/secret_doc",
                    FirebaseFirestoreException.Code.PERMISSION_DENIED
                )
            },
            remoteApprovalsProvider = { emptyList() }
        )

        composeRule.setContent {
            MaterialTheme {
                val state by vm.uiState.collectAsStateWithLifecycle()
                SupervisorVisitsTabContent(
                    uiState = state,
                    onRefresh = vm::refreshData,
                    onSyncNow = vm::syncNow,
                    onVisitClick = vm::selectVisitForDetail,
                    onDismissVisitDetail = { vm.selectVisitForDetail(null) },
                    onClearMessages = vm::clearMessages
                )
            }
        }

        repeat(10) {
            advanceUntilIdle()
            if (vm.uiState.value.visits.isNotEmpty() && vm.uiState.value.isRefreshError) return@repeat
            Thread.sleep(20)
        }
        composeRule.waitForIdle()

        val state = vm.uiState.value
        assertEquals(listOf("vis_cached_1"), state.visits.map { it.visitId })
        assertTrue(state.isRefreshError)
        val errMsg = state.errorMessage!!
        assertTrue(errMsg.any { it in '\u0600'..'\u06FF' })
        assertFalse(errMsg.contains("PERMISSION_DENIED", ignoreCase = true))
        assertFalse(errMsg.contains("Missing or insufficient", ignoreCase = true))
        assertFalse(errMsg.contains("Firestore", ignoreCase = true))
        assertFalse(errMsg.contains("Firebase", ignoreCase = true))
        assertFalse(errMsg.contains("secret_doc", ignoreCase = true))

        // Cached visit + approval + sync badges remain visible alongside non-blocking error banner with retry
        composeRule.onNodeWithTag("supervisor_visit_card_vis_cached_1").assertIsDisplayed()
        composeRule.onNodeWithText("معتمدة").assertIsDisplayed()
        composeRule.onNodeWithText("مرفوعة").assertIsDisplayed()
        composeRule.onNodeWithTag("visit_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("retry_refresh_visits_button").assertIsDisplayed()
        assertEquals(1, db.supervisionDao().getAllVisits().first().size)
    }

    @Test
    fun `empty cache with failed refresh shows Arabic error and retry state instead of false empty state, and recovers on retry`() = runTest {
        val fakeLocationProvider = object : DeviceLocationProvider {
            override fun hasLocationPermission(): Boolean = true
            override fun isLocationEnabled(): Boolean = true
            override suspend fun acquireCurrentLocation(): LocationAcquisitionResult =
                LocationAcquisitionResult.Success(30.05, 31.23, 5.0f)
        }

        var shouldFailRemote = true
        val vm = createViewModelWithRemoteApprovals(
            locationProvider = fakeLocationProvider,
            remoteVisitsProvider = {
                if (shouldFailRemote) {
                    throw FirebaseFirestoreException(
                        "PERMISSION_DENIED: Missing or insufficient permissions.",
                        FirebaseFirestoreException.Code.PERMISSION_DENIED
                    )
                } else {
                    listOf(
                        com.example.data.remote.RawVisitDocument(
                            documentId = "vis_remote_recovered",
                            visitId = "vis_remote_recovered",
                            uid = supervisor.uid,
                            employeeId = supervisor.employeeId,
                            supervisorName = supervisor.fullName,
                            administrationId = "admin_a",
                            schoolId = "school_a1",
                            schoolName = "مدرسة النهضة",
                            planId = "plan_open",
                            assignmentId = "asg_open",
                            visitDate = now,
                            latitude = 30.05,
                            longitude = 31.23,
                            gpsAccuracyMeters = 5.0f,
                            googleMapsUrl = "https://maps.google.com/?q=30.05,31.23",
                            notes = "زيارة مسترجعة بعد إعادة المحاولة",
                            status = VisitStatus.SUBMITTED,
                            isExempted = false,
                            createdAtMillis = now
                        )
                    )
                }
            },
            remoteApprovalsProvider = { emptyList() }
        )

        composeRule.setContent {
            MaterialTheme {
                val state by vm.uiState.collectAsStateWithLifecycle()
                SupervisorVisitsTabContent(
                    uiState = state,
                    onRefresh = vm::refreshData,
                    onSyncNow = vm::syncNow,
                    onVisitClick = vm::selectVisitForDetail,
                    onDismissVisitDetail = { vm.selectVisitForDetail(null) },
                    onClearMessages = vm::clearMessages
                )
            }
        }

        repeat(10) {
            advanceUntilIdle()
            if (vm.uiState.value.isRefreshError && !vm.uiState.value.isRefreshing) return@repeat
            Thread.sleep(20)
        }
        composeRule.waitForIdle()

        assertTrue(vm.uiState.value.visits.isEmpty())
        assertTrue(vm.uiState.value.isRefreshError)
        composeRule.onNodeWithTag("visits_refresh_error_state").assertIsDisplayed()
        composeRule.onNodeWithTag("retry_refresh_visits_button").assertIsDisplayed()
        assertTrue(composeRule.onAllNodesWithText("لا توجد زيارات مسجلة محليًا بعد.").fetchSemanticsNodes().isEmpty())
        assertTrue(composeRule.onAllNodesWithText("PERMISSION_DENIED", substring = true).fetchSemanticsNodes().isEmpty())

        // Retry after resolving error recovers and displays fetched visit
        shouldFailRemote = false
        composeRule.onNodeWithTag("retry_refresh_visits_button").performClick()
        repeat(10) {
            advanceUntilIdle()
            if (vm.uiState.value.visits.isNotEmpty() && !vm.uiState.value.isRefreshing) return@repeat
            Thread.sleep(20)
        }
        composeRule.waitForIdle()

        assertFalse(vm.uiState.value.isRefreshError)
        assertEquals(listOf("vis_remote_recovered"), vm.uiState.value.visits.map { it.visitId })
        composeRule.onNodeWithTag("supervisor_visit_card_vis_remote_recovered").assertIsDisplayed()
    }
}
