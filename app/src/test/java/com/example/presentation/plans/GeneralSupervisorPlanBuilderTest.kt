package com.example.presentation.plans

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.data.remote.PlanRemoteNetworkException
import com.example.domain.model.AdminNotesUpdate
import com.example.domain.model.Administration
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.repository.MonthlyPlanRepository
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.domain.usecase.ChangeMonthlyPlanStatusUseCase
import com.example.domain.usecase.CreateMonthlyPlanUseCase
import com.example.domain.usecase.CreateZonePlanWithAssignmentsUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlanByIdUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.UpdateMonthlyPlanUseCase
import com.example.security.PlanDateUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeneralSupervisorPlanBuilderTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()
    private val now = 1_750_000_000_000L

    private val generalSupervisor = User(
        uid = "uid_gsup_001",
        employeeId = "gsup001",
        fullName = "الموجه العام للاختبار",
        role = UserRole.GENERAL_SUPERVISOR,
        administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
        specialization = "عام",
        phone = null,
        internalEmail = "emp.gsup001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    private val generalAdmin = User(
        uid = "uid_gadmin_001",
        employeeId = "gadmin001",
        fullName = "المدير العام للاختبار",
        role = UserRole.GENERAL_ADMIN,
        administrationId = "ALL",
        specialization = null,
        phone = null,
        internalEmail = "emp.gadmin001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now
    )

    private val activeAdminA = Administration("admin_a", "إدارة المنيا", "مدير أ", "01000000001", true)
    private val activeAdminB = Administration("admin_b", "إدارة ملوي", "مدير ب", "01000000002", true)
    private val activeAdminEmpty = Administration("admin_empty", "إدارة بلا معاهد", "مدير ج", "01000000003", true)
    private val inactiveAdmin = Administration("admin_inactive", "إدارة غير نشطة", "مدير د", "01000000004", false)
    private val zoneAdminRecord = Administration(OrgConstants.MINYA_AZHARI_ZONE_ID, OrgConstants.MINYA_AZHARI_ZONE_NAME, "المنطقة", "", true)
    private val allAdminRecord = Administration("ALL", "الكل", "الكل", "", true)

    private val instituteA1 = School("inst_a1", "معهد المنيا الأول", OrgConstants.INSTITUTE_TYPE, "admin_a", "المنيا", 28.1, 30.7, true)
    private val instituteA2 = School("inst_a2", "معهد المنيا الثاني", OrgConstants.INSTITUTE_TYPE, "admin_a", "المنيا", 28.1, 30.7, true)
    private val schoolA1 = School("school_a1", "مدرسة المنيا", "SCHOOL", "admin_a", "المنيا", 28.1, 30.7, true)
    private val inactiveInstituteA = School("inst_a_off", "معهد متوقف", OrgConstants.INSTITUTE_TYPE, "admin_a", "المنيا", 28.1, 30.7, false)
    private val instituteB1 = School("inst_b1", "معهد ملوي الأول", OrgConstants.INSTITUTE_TYPE, "admin_b", "ملوي", 27.7, 30.8, true)
    private val schoolB1 = School("school_b1", "مدرسة ملوي", "SCHOOL", "admin_b", "ملوي", 27.7, 30.8, true)
    private val zoneScopedInstitute = School("inst_zone_bad", "معهد بربط غير صحيح", OrgConstants.INSTITUTE_TYPE, OrgConstants.MINYA_AZHARI_ZONE_ID, "المنيا", 28.1, 30.7, true)
    private val allScopedInstitute = School("inst_all_bad", "معهد ALL", OrgConstants.INSTITUTE_TYPE, "ALL", "المنيا", 28.1, 30.7, true)

    private lateinit var superRepo: FakeSupervisionRepository
    private lateinit var planRepo: FakeMonthlyPlanRepository
    private lateinit var userRepo: FakeUserRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        superRepo = FakeSupervisionRepository()
        planRepo = FakeMonthlyPlanRepository()
        userRepo = FakeUserRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun buildViewModel(user: User = generalSupervisor): MonthlyPlansViewModel {
        return MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo),
            observeMonthlyPlanByIdUseCase = ObserveMonthlyPlanByIdUseCase(planRepo),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(planRepo),
            createMonthlyPlanUseCase = CreateMonthlyPlanUseCase(planRepo),
            updateMonthlyPlanUseCase = UpdateMonthlyPlanUseCase(planRepo),
            changeMonthlyPlanStatusUseCase = ChangeMonthlyPlanStatusUseCase(planRepo),
            getAdministrationsUseCase = GetAdministrationsUseCase(superRepo),
            getUsersUseCase = GetUsersUseCase(userRepo),
            currentUser = user,
            initialAdministrationFilter = if (user.role == UserRole.GENERAL_SUPERVISOR) OrgConstants.MINYA_AZHARI_ZONE_ID else null,
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(superRepo),
            getSchoolsUseCase = GetSchoolsUseCase(superRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(superRepo),
            createZonePlanWithAssignmentsUseCase = if (user.role == UserRole.GENERAL_SUPERVISOR) {
                CreateZonePlanWithAssignmentsUseCase(planRepo)
            } else {
                null
            }
        )
    }

    private fun seedAllSampleData() {
        superRepo.adminsFlow.value = listOf(
            activeAdminA,
            activeAdminB,
            activeAdminEmpty,
            inactiveAdmin,
            zoneAdminRecord,
            allAdminRecord
        )
        superRepo.schoolsFlow.value = listOf(
            instituteA1,
            instituteA2,
            schoolA1,
            inactiveInstituteA,
            instituteB1,
            schoolB1,
            zoneScopedInstitute,
            allScopedInstitute
        )
    }

    @Test
    fun `1_loads_active_educational_administrations_and_recovers_from_lookup_failure_via_retry`() = runTest {
        superRepo.nextAdminRefreshResult = Result.failure(PlanRemoteNetworkException("انقطاع الشبكة"))
        superRepo.nextSchoolRefreshResult = Result.failure(PlanRemoteNetworkException("انقطاع الشبكة"))

        val vm = buildViewModel()
        advanceUntilIdle()

        vm.openCreateDialog()
        advanceUntilIdle()

        val failedState = vm.uiState.value
        assertTrue(failedState.isZoneBuilderDialogVisible)
        assertFalse(failedState.isBuilderLoadingLookups)
        assertNotNull(failedState.builderLookupError)
        assertTrue(failedState.administrations.isEmpty())

        // Retry succeeds and populates only valid active educational administrations
        superRepo.nextAdminRefreshResult = Result.success(Unit)
        superRepo.nextSchoolRefreshResult = Result.success(Unit)
        superRepo.adminRefreshAction = {
            superRepo.adminsFlow.value = listOf(activeAdminA, activeAdminB, inactiveAdmin, zoneAdminRecord, allAdminRecord)
        }
        superRepo.schoolRefreshAction = {
            superRepo.schoolsFlow.value = listOf(instituteA1, instituteB1, schoolA1, inactiveInstituteA, zoneScopedInstitute, allScopedInstitute)
        }

        vm.refreshBuilderLookups()
        advanceUntilIdle()

        val recoveredState = vm.uiState.value
        assertFalse(recoveredState.isBuilderLoadingLookups)
        assertNull(recoveredState.builderLookupError)
        val activeAdminIds = recoveredState.administrations.filter { it.isActive }.map { it.administrationId }
        assertEquals(listOf("admin_a", "admin_b"), activeAdminIds)
        assertFalse(recoveredState.administrations.any { it.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID })
        assertFalse(recoveredState.administrations.any { it.administrationId == "ALL" })
        assertEquals("admin_a", recoveredState.builderSelectedAdminId)
        assertEquals("inst_a1", recoveredState.builderSelectedSchoolId)
    }

    @Test
    fun `2_and_3_filters_institutes_by_selected_admin_and_excludes_schools_inactive_and_invalid_admin_ids`() = runTest {
        seedAllSampleData()
        val vm = buildViewModel()
        advanceUntilIdle()

        vm.openCreateDialog()
        advanceUntilIdle()

        val scopedSchoolIds = vm.uiState.value.schools.map { it.schoolId }.toSet()
        assertEquals(setOf("inst_a1", "inst_a2", "inst_b1"), scopedSchoolIds)
        assertFalse(schoolA1.schoolId in scopedSchoolIds)
        assertFalse(schoolB1.schoolId in scopedSchoolIds)
        assertFalse(inactiveInstituteA.schoolId in scopedSchoolIds)
        assertFalse(zoneScopedInstitute.schoolId in scopedSchoolIds)
        assertFalse(allScopedInstitute.schoolId in scopedSchoolIds)

        // Rejects trying to select MINYA_AZHARI_ZONE or ALL or inactive admin
        vm.onBuilderAdminSelected(OrgConstants.MINYA_AZHARI_ZONE_ID)
        assertEquals("", vm.uiState.value.builderSelectedAdminId)
        assertEquals("", vm.uiState.value.builderSelectedSchoolId)

        vm.onBuilderAdminSelected("admin_inactive")
        assertEquals("", vm.uiState.value.builderSelectedAdminId)

        // Selecting admin_b auto-selects only institute belonging to admin_b
        vm.onBuilderAdminSelected("admin_b")
        assertEquals("admin_b", vm.uiState.value.builderSelectedAdminId)
        assertEquals("inst_b1", vm.uiState.value.builderSelectedSchoolId)

        // Attempting to force a SCHOOL or another admin's institute is rejected
        vm.onBuilderMonthInputChange("9")
        vm.onBuilderYearInputChange("2026")
        vm.onBuilderTargetDateInputChange("2026/09/10")

        vm.onBuilderSchoolSelected("school_b1")
        vm.addDraftInstituteAssignment()
        assertNotNull(vm.uiState.value.builderFormError)
        assertTrue(vm.uiState.value.builderDraftItems.isEmpty())

        vm.onBuilderSchoolSelected("inst_a1")
        vm.addDraftInstituteAssignment()
        assertNotNull(vm.uiState.value.builderFormError)
        assertTrue(vm.uiState.value.builderDraftItems.isEmpty())
    }

    @Test
    fun `4_5_6_and_7_multi_admin_selection_preserves_drafts_blocks_duplicates_and_keeps_original_admin_ids`() = runTest {
        seedAllSampleData()
        val vm = buildViewModel()
        advanceUntilIdle()

        vm.openCreateDialog()
        advanceUntilIdle()

        vm.onBuilderPlanIdChange("plan_zone_multi_2026_09")
        vm.onBuilderMonthInputChange("9")
        vm.onBuilderYearInputChange("2026")
        vm.onBuilderStatusChange(MonthlyPlanStatus.PENDING_APPROVAL)

        // Add institute from admin_a
        vm.onBuilderAdminSelected("admin_a")
        vm.onBuilderSchoolSelected("inst_a1")
        vm.onBuilderTargetDateInputChange("2026/09/05")
        vm.addDraftInstituteAssignment()
        assertNull(vm.uiState.value.builderFormError)
        assertEquals(1, vm.uiState.value.builderDraftItems.size)

        // Duplicate same institute (same date) blocked
        vm.addDraftInstituteAssignment()
        assertNotNull(vm.uiState.value.builderFormError)
        assertEquals(1, vm.uiState.value.builderDraftItems.size)

        // Duplicate same institute (different date) blocked
        vm.onBuilderTargetDateInputChange("2026/09/20")
        vm.addDraftInstituteAssignment()
        assertNotNull(vm.uiState.value.builderFormError)
        assertEquals(1, vm.uiState.value.builderDraftItems.size)

        // Switch to admin with zero institutes -> previous selection preserved
        vm.onBuilderAdminSelected("admin_empty")
        assertEquals("admin_empty", vm.uiState.value.builderSelectedAdminId)
        assertEquals("", vm.uiState.value.builderSelectedSchoolId)
        assertEquals(1, vm.uiState.value.builderDraftItems.size)

        // Switch to admin_b -> previous selection from admin_a still preserved
        vm.onBuilderAdminSelected("admin_b")
        assertEquals("inst_b1", vm.uiState.value.builderSelectedSchoolId)
        vm.onBuilderTargetDateInputChange("2026/09/12")
        vm.addDraftInstituteAssignment()
        assertNull(vm.uiState.value.builderFormError)
        assertEquals(2, vm.uiState.value.builderDraftItems.size)

        // Switch back to admin_a and add a second distinct institute (inst_a2)
        vm.onBuilderAdminSelected("admin_a")
        vm.onBuilderSchoolSelected("inst_a2")
        vm.onBuilderTargetDateInputChange("2026/09/18")
        vm.addDraftInstituteAssignment()
        assertEquals(3, vm.uiState.value.builderDraftItems.size)

        // Submit atomically and verify plan + assignment administration IDs
        vm.submitZoneBuilderPlan()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isZoneBuilderDialogVisible)
        val savedPlan = planRepo.lastZonePlan
        val savedAssignments = planRepo.lastZoneAssignments
        assertNotNull(savedPlan)
        assertEquals(OrgConstants.MINYA_AZHARI_ZONE_ID, savedPlan!!.administrationId)
        assertEquals(generalSupervisor.employeeId, savedPlan.supervisorId)
        assertEquals(MonthlyPlanStatus.PENDING_APPROVAL, savedPlan.status)

        assertEquals(3, savedAssignments.size)
        val adminBySchool = savedAssignments.associate { it.schoolId to it.administrationId }
        assertEquals("admin_a", adminBySchool["inst_a1"])
        assertEquals("admin_a", adminBySchool["inst_a2"])
        assertEquals("admin_b", adminBySchool["inst_b1"])
        assertTrue(savedAssignments.none { it.administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID })
        assertTrue(savedAssignments.all { it.planId == savedPlan.planId })
    }

    @Test
    fun `general_admin_keeps_existing_create_dialog_without_zone_builder`() = runTest {
        seedAllSampleData()
        val vm = buildViewModel(user = generalAdmin)
        advanceUntilIdle()

        vm.openCreateDialog()
        assertTrue(vm.uiState.value.isCreateDialogVisible)
        assertFalse(vm.uiState.value.isZoneBuilderDialogVisible)
    }

    @Test
    fun `builder_dialog_shows_retry_button_on_lookup_error_and_groups_same_named_admins_by_id`() {
        var retryClicks = 0
        val sameNameDrafts = listOf(
            ZoneAssignmentDraft(
                draftKey = "inst_a1_key",
                administrationId = "admin_a",
                administrationName = "إدارة مشتركة",
                schoolId = "inst_a1",
                schoolName = "معهد الأول",
                targetDateMillis = PlanDateUtils.parseStrictDateToMillis("2026/09/05")!!
            ),
            ZoneAssignmentDraft(
                draftKey = "inst_b1_key",
                administrationId = "admin_b",
                administrationName = "إدارة مشتركة",
                schoolId = "inst_b1",
                schoolName = "معهد الثاني",
                targetDateMillis = PlanDateUtils.parseStrictDateToMillis("2026/09/12")!!
            )
        )
        val uiState = MonthlyPlansUiState(
            currentUser = generalSupervisor,
            administrations = listOf(
                activeAdminA.copy(name = "إدارة مشتركة"),
                activeAdminB.copy(name = "إدارة مشتركة")
            ),
            schools = listOf(instituteA1, instituteB1),
            isZoneBuilderDialogVisible = true,
            builderSelectedAdminId = "admin_a",
            builderSelectedSchoolId = "inst_a1",
            builderDraftItems = sameNameDrafts,
            builderLookupError = "تعذر الاتصال بالخادم لتحديث الإدارات التعليمية النشطة."
        )

        composeRule.setContent {
            MaterialTheme {
                MultiAdminPlanBuilderDialog(
                    uiState = uiState,
                    onDismiss = {},
                    onPlanIdChange = {},
                    onMonthInputChange = {},
                    onYearInputChange = {},
                    onStatusChange = {},
                    onAdminSelected = {},
                    onSchoolSelected = {},
                    onTargetDateInputChange = {},
                    onAddDraftItem = {},
                    onRemoveDraftItem = {},
                    onSubmit = {},
                    onRefreshLookups = { retryClicks++ }
                )
            }
        }

        composeRule.onNodeWithTag("builder_admin_dropdown").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("builder_institute_dropdown").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("builder_lookup_error").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("builder_retry_lookups_btn").performScrollTo().assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)

        // Distinct cards by administrationId even when display names match
        composeRule.onNodeWithTag("builder_group_admin_admin_a").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("builder_group_admin_admin_b").performScrollTo().assertIsDisplayed()
    }

    private class FakeSupervisionRepository : SupervisionRepository {
        val adminsFlow = MutableStateFlow<List<Administration>>(emptyList())
        val schoolsFlow = MutableStateFlow<List<School>>(emptyList())

        var nextAdminRefreshResult: Result<Unit> = Result.success(Unit)
        var nextSchoolRefreshResult: Result<Unit> = Result.success(Unit)
        var adminRefreshAction: (() -> Unit)? = null
        var schoolRefreshAction: (() -> Unit)? = null

        override fun getVisits(): Flow<List<Visit>> = flowOf(emptyList())
        override suspend fun saveVisit(visit: Visit, assignmentStatus: String?): SaveVisitResult = SaveVisitResult.Success
        override fun getAdministrations(): Flow<List<Administration>> = adminsFlow
        override suspend fun refreshAdministrations(): Result<Unit> {
            adminRefreshAction?.invoke()
            return nextAdminRefreshResult
        }
        override suspend fun saveAdministration(administration: Administration, isNew: Boolean): Result<Unit> = Result.success(Unit)
        override fun getSchools(administrationId: String?): Flow<List<School>> =
            schoolsFlow.map { list ->
                if (administrationId.isNullOrBlank()) list else list.filter { it.administrationId == administrationId }
            }
        override suspend fun refreshSchools(administrationId: String?): Result<Unit> {
            schoolRefreshAction?.invoke()
            return nextSchoolRefreshResult
        }
        override suspend fun saveSchool(school: School, isNew: Boolean): Result<Unit> = Result.success(Unit)
        override fun getMonthlyPlans(administrationId: String): Flow<List<MonthlyPlan>> = flowOf(emptyList())
    }

    private class FakeMonthlyPlanRepository : MonthlyPlanRepository {
        private val plansFlow = MutableStateFlow<List<MonthlyPlan>>(emptyList())
        var lastZonePlan: MonthlyPlan? = null
        var lastZoneAssignments: List<PlanAssignment> = emptyList()

        override fun observeMonthlyPlans(administrationId: String?, supervisorId: String?): Flow<List<MonthlyPlan>> = plansFlow
        override fun observeMonthlyPlanById(planId: String): Flow<MonthlyPlan?> =
            plansFlow.map { list -> list.firstOrNull { it.planId == planId } }
        override suspend fun refreshMonthlyPlans(administrationId: String?, supervisorId: String?): Result<Unit> = Result.success(Unit)
        override suspend fun fetchMonthlyPlanDetails(planId: String): Result<MonthlyPlan?> = Result.success(null)
        override suspend fun createMonthlyPlan(plan: MonthlyPlan, details: String, historyId: String?): Result<MonthlyPlan> = Result.success(plan)
        override suspend fun createZonePlanWithAssignments(
            plan: MonthlyPlan,
            assignments: List<PlanAssignment>,
            details: String,
            historyId: String?
        ): Result<Pair<MonthlyPlan, List<PlanAssignment>>> {
            lastZonePlan = plan
            lastZoneAssignments = assignments
            plansFlow.value = plansFlow.value + plan
            return Result.success(plan to assignments)
        }
        override suspend fun updateMonthlyPlan(plan: MonthlyPlan, expectedVersion: Int, details: String, historyId: String?): Result<MonthlyPlan> = Result.success(plan)
        override suspend fun changeMonthlyPlanStatus(
            planId: String,
            expectedAdministrationId: String,
            targetStatus: String,
            expectedVersion: Int,
            adminNotes: String?,
            details: String,
            historyId: String?,
            adminNotesUpdate: AdminNotesUpdate
        ): Result<MonthlyPlan> = Result.failure(UnsupportedOperationException("Not used"))
    }

    private class FakeUserRepository : UserRepository {
        override suspend fun getUser(employeeId: String): User? = null
        override suspend fun saveVerifiedUser(verifiedUser: ServerVerifiedUser) = Unit
        override suspend fun updateLocalVerificationFlags(employeeId: String, isActive: Boolean?, isApproved: Boolean?) = Unit
        override fun getUsers(roleFilter: UserRole?, administrationFilter: String?): Flow<List<User>> = flowOf(emptyList())
        override suspend fun refreshUsers(): Result<Unit> = Result.success(Unit)
    }
}
