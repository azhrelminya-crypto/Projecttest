package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.VisitEntity
import com.example.data.remote.RawVisitDocument
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.VisitFirestoreGateway
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.MonthlyPlanRepository
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.domain.usecase.RefreshVisitsUseCase
import com.example.presentation.admin.ReportsViewModel
import com.example.security.RemoteUserSnapshotData
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReportsViewModelVisitsTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `General Admin ReportsViewModel fetches remote visits across administrations into Room and displays them`() = runTest {
        val gaUser = User(
            uid = "uid_ga_001",
            employeeId = "ga001",
            fullName = "المدير العام",
            role = UserRole.GENERAL_ADMIN,
            administrationId = "ALL",
            specialization = null,
            phone = null,
            internalEmail = "emp.ga001@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = now - 86_400_000L
        )
        val sessionProvider = AuthSessionProvider {
            AuthenticatedAuthSession(gaUser.uid, gaUser.internalEmail, 1L)
        }
        val userRepo = UserRepositoryImpl(db.userDao(), sessionProvider)

        // Seed one unsynced local visit on admin device (should be preserved alongside remote visits)
        db.supervisionDao().insertVisit(
            VisitEntity(
                visitId = "vis_local_keep",
                uid = "uid_sup_a",
                employeeId = "supa001",
                supervisorName = "موجه أ",
                administrationId = "admin_a",
                schoolId = "school_a1",
                schoolName = "مدرسة أ",
                planId = "plan_a1",
                assignmentId = "assign_a1",
                visitDate = now - 5_000L,
                latitude = 30.01,
                longitude = 31.01,
                gpsAccuracyMeters = 9f,
                googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.01, 31.01),
                notes = "زيارة محلية",
                status = VisitStatus.SUBMITTED,
                isExempted = false,
                createdAt = now - 5_000L,
                syncStatus = VisitSyncStatus.PENDING
            )
        )

        val remoteVisitA = RawVisitDocument(
            documentId = "vis_remote_a",
            visitId = "vis_remote_a",
            uid = "uid_sup_a",
            employeeId = "supa001",
            supervisorName = "موجه أ",
            administrationId = "admin_a",
            schoolId = "school_a2",
            schoolName = "مدرسة أ2",
            planId = "plan_a1",
            assignmentId = "assign_a2",
            visitDate = now - 10_000L,
            latitude = 30.02,
            longitude = 31.02,
            gpsAccuracyMeters = 7f,
            googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.02, 31.02),
            notes = "زيارة إدارة أ",
            status = VisitStatus.SUBMITTED,
            isExempted = false,
            createdAtMillis = now - 10_000L
        )
        val remoteVisitB = RawVisitDocument(
            documentId = "vis_remote_b",
            visitId = "vis_remote_b",
            uid = "uid_sup_b",
            employeeId = "supb001",
            supervisorName = "موجه ب",
            administrationId = "admin_b",
            schoolId = "school_b1",
            schoolName = "مدرسة ب1",
            planId = "plan_b1",
            assignmentId = "assign_b1",
            visitDate = now - 20_000L,
            latitude = 29.95,
            longitude = 31.25,
            gpsAccuracyMeters = 6f,
            googleMapsUrl = VisitValidator.buildGoogleMapsUrl(29.95, 31.25),
            notes = "زيارة إدارة ب",
            status = VisitStatus.SUBMITTED,
            isExempted = false,
            createdAtMillis = now - 20_000L
        )

        val visitRemoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> =
                    listOf(remoteVisitA, remoteVisitB)
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = sessionProvider,
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(
                        RemoteUserSnapshotData(
                            exists = true,
                            uid = gaUser.uid,
                            employeeId = gaUser.employeeId,
                            fullName = gaUser.fullName,
                            roleRaw = gaUser.role.name,
                            administrationId = gaUser.administrationId,
                            specialization = null,
                            phone = null,
                            internalEmail = gaUser.internalEmail,
                            isActive = true,
                            isApproved = true,
                            rawCreatedAt = Timestamp(Date(gaUser.createdAt))
                        )
                    )
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        val supervisionRepo = object : com.example.domain.repository.SupervisionRepository by SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider,
            visitRemoteDataSource = visitRemoteSource
        ) {
            override suspend fun refreshAdministrations(): Result<Unit> = Result.success(Unit)
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> = Result.success(Unit)
        }

        val fakePlanRepo = object : MonthlyPlanRepository {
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

        val viewModel = ReportsViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(fakePlanRepo),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(fakePlanRepo),
            supervisionRepository = supervisionRepo,
            getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepo),
            getUsersUseCase = GetUsersUseCase(userRepo),
            refreshUsersUseCase = RefreshUsersUseCase(userRepo),
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(supervisionRepo),
            currentUser = gaUser,
            refreshVisitsUseCase = RefreshVisitsUseCase(supervisionRepo)
        )

        repeat(10) {
            advanceUntilIdle()
            if (viewModel.uiState.value.visits.size == 3) return@repeat
            Thread.sleep(20)
        }

        val visitIds = viewModel.uiState.value.visits.map { it.visitId }.toSet()
        assertEquals(setOf("vis_local_keep", "vis_remote_a", "vis_remote_b"), visitIds)
    }

    @Test
    fun `Administration Manager Reports includes General Supervisor with visit in own administration without users leak or cross-admin exposure`() = runTest {
        val mgrA = User(
            uid = "uid_mgr_a",
            employeeId = "mgra001",
            fullName = "مدير شرق",
            role = UserRole.ADMINISTRATION_MANAGER,
            administrationId = "admin_a",
            specialization = null,
            phone = null,
            internalEmail = "emp.mgra001@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = now - 86_400_000L
        )
        val supAUser = User(
            uid = "uid_sup_a",
            employeeId = "supa001",
            fullName = "موجه أ",
            role = UserRole.SUPERVISOR,
            administrationId = "admin_a",
            specialization = "علوم",
            phone = "010111",
            internalEmail = "emp.supa001@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = now - 86_400_000L
        )
        db.userDao().insertUser(
            com.example.data.local.UserEntity(
                employeeId = mgrA.employeeId,
                uid = mgrA.uid,
                fullName = mgrA.fullName,
                role = mgrA.role.name,
                administrationId = mgrA.administrationId,
                specialization = mgrA.specialization,
                phone = mgrA.phone,
                internalEmail = mgrA.internalEmail,
                isActive = mgrA.isActive,
                isApproved = mgrA.isApproved,
                createdAt = mgrA.createdAt
            )
        )
        db.userDao().insertUser(
            com.example.data.local.UserEntity(
                employeeId = supAUser.employeeId,
                uid = supAUser.uid,
                fullName = supAUser.fullName,
                role = supAUser.role.name,
                administrationId = supAUser.administrationId,
                specialization = supAUser.specialization,
                phone = supAUser.phone,
                internalEmail = supAUser.internalEmail,
                isActive = supAUser.isActive,
                isApproved = supAUser.isApproved,
                createdAt = supAUser.createdAt
            )
        )

        val gsVisitInAdminA = VisitEntity(
            visitId = "vis_gs_a",
            uid = "uid_gsup_1",
            employeeId = "gsup001",
            supervisorName = "الشيخ حسن الموجه العام",
            administrationId = "admin_a",
            schoolId = "inst_a1",
            schoolName = "معهد النور",
            planId = "plan_zone_1",
            assignmentId = "asg_gs_a",
            visitDate = now - 5_000L,
            latitude = 28.1,
            longitude = 30.7,
            gpsAccuracyMeters = 8f,
            googleMapsUrl = VisitValidator.buildGoogleMapsUrl(28.1, 30.7),
            notes = "زيارة معهد أ",
            status = VisitStatus.SUBMITTED,
            isExempted = false,
            createdAt = now - 5_000L,
            syncStatus = VisitSyncStatus.SYNCED
        )
        val gsVisitInAdminB = VisitEntity(
            visitId = "vis_gs_b",
            uid = "uid_gsup_2",
            employeeId = "gsup_only_b",
            supervisorName = "موجه عام إدارة ب فقط",
            administrationId = "admin_b",
            schoolId = "inst_b1",
            schoolName = "معهد ب",
            planId = "plan_zone_2",
            assignmentId = "asg_gs_b",
            visitDate = now - 6_000L,
            latitude = 28.2,
            longitude = 30.8,
            gpsAccuracyMeters = 8f,
            googleMapsUrl = VisitValidator.buildGoogleMapsUrl(28.2, 30.8),
            notes = "زيارة معهد ب",
            status = VisitStatus.SUBMITTED,
            isExempted = false,
            createdAt = now - 6_000L,
            syncStatus = VisitSyncStatus.SYNCED
        )
        db.supervisionDao().insertVisit(gsVisitInAdminA)
        db.supervisionDao().insertVisit(gsVisitInAdminB)

        val sessionProvider = AuthSessionProvider {
            AuthenticatedAuthSession(mgrA.uid, mgrA.internalEmail, 1L)
        }
        val userRepo = UserRepositoryImpl(db.userDao(), sessionProvider)
        val visitRemoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> =
                    emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = sessionProvider
        )
        val supervisionRepo = object : com.example.domain.repository.SupervisionRepository by SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider,
            visitRemoteDataSource = visitRemoteSource
        ) {
            override suspend fun refreshAdministrations(): Result<Unit> = Result.success(Unit)
            override suspend fun refreshSchools(administrationId: String?): Result<Unit> = Result.success(Unit)
            override suspend fun refreshVisits(administrationId: String?): Result<Unit> =
                Result.success(Unit)
        }
        val fakePlanRepo = object : MonthlyPlanRepository {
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

        val viewModel = ReportsViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(fakePlanRepo),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(fakePlanRepo),
            supervisionRepository = supervisionRepo,
            getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepo),
            getUsersUseCase = GetUsersUseCase(userRepo),
            refreshUsersUseCase = RefreshUsersUseCase(userRepo),
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(supervisionRepo),
            currentUser = mgrA,
            refreshVisitsUseCase = RefreshVisitsUseCase(supervisionRepo)
        )

        repeat(10) {
            advanceUntilIdle()
            if (viewModel.uiState.value.supervisors.size >= 2) return@repeat
            Thread.sleep(20)
        }

        val state = viewModel.uiState.value
        assertEquals(listOf("vis_gs_a"), state.visits.map { it.visitId })
        val supIds = state.supervisors.map { it.employeeId }.toSet()
        assertEquals(setOf("supa001", "gsup001"), supIds)
        val gsupEntry = state.supervisors.first { it.employeeId == "gsup001" }
        assertEquals("الشيخ حسن الموجه العام", gsupEntry.fullName)
        // Must not expose private /users profile fields (uid, internalEmail) and must not fake administrationId as admin_a
        assertEquals("", gsupEntry.uid)
        assertEquals("", gsupEntry.internalEmail)
        assertEquals(com.example.domain.model.OrgConstants.MINYA_AZHARI_ZONE_ID, gsupEntry.administrationId)
        assertEquals(null, db.userDao().getUser("gsup001"))
    }

    @Test
    fun `General Supervisor is blocked from ReportsViewModel`() = runTest {
        val gsup = User(
            uid = "uid_gsup_1",
            employeeId = "gsup001",
            fullName = "الموجه العام",
            role = UserRole.GENERAL_SUPERVISOR,
            administrationId = "MINYA_AZHARI_ZONE",
            specialization = null,
            phone = null,
            internalEmail = "emp.gsup001@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = now - 86_400_000L
        )
        val sessionProvider = AuthSessionProvider {
            AuthenticatedAuthSession(gsup.uid, gsup.internalEmail, 1L)
        }
        val userRepo = UserRepositoryImpl(db.userDao(), sessionProvider)
        val visitRemoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = sessionProvider
        )
        val supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider,
            visitRemoteDataSource = visitRemoteSource
        )
        val fakePlanRepo = object : MonthlyPlanRepository {
            override fun observeMonthlyPlans(administrationId: String?, supervisorId: String?): Flow<List<MonthlyPlan>> = flowOf(emptyList())
            override fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlan?> = flowOf(null)
            override suspend fun refreshMonthlyPlans(administrationId: String?, supervisorId: String?): Result<Unit> = Result.success(Unit)
            override suspend fun fetchMonthlyPlanDetails(planId: String): Result<MonthlyPlan?> = Result.success(null)
            override suspend fun createMonthlyPlan(plan: MonthlyPlan, details: String, historyId: String?): Result<MonthlyPlan> = throw UnsupportedOperationException()
            override suspend fun updateMonthlyPlan(plan: MonthlyPlan, expectedVersion: Int, details: String, historyId: String?): Result<MonthlyPlan> = throw UnsupportedOperationException()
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
        val viewModel = ReportsViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(fakePlanRepo),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(fakePlanRepo),
            supervisionRepository = supervisionRepo,
            getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepo),
            getUsersUseCase = GetUsersUseCase(userRepo),
            refreshUsersUseCase = RefreshUsersUseCase(userRepo),
            getSchoolsUseCase = GetSchoolsUseCase(supervisionRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(supervisionRepo),
            currentUser = gsup
        )
        org.junit.Assert.assertTrue(viewModel.uiState.value.isAccessDenied)
    }
}
