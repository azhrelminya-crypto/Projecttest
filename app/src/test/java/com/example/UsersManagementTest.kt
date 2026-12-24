package com.example

import android.content.Context
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.remote.RawUserDocument
import com.example.data.remote.UserDirectoryFirestoreGateway
import com.example.data.remote.UserDirectoryNetworkException
import com.example.data.remote.UserDirectoryPermissionException
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.UserDirectoryServerException
import com.example.data.remote.UserRemoteDataSource
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.Administration
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.usecase.CreateSupervisorUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.presentation.admin.UsersTabContent
import com.example.presentation.admin.UsersUiState
import com.example.presentation.admin.UsersViewModel
import com.example.security.AccountCreationResult
import com.example.security.AuthAccountCreator
import com.example.security.DefaultSecondarySupervisorAuthProvisioner
import com.example.security.ProvisionSupervisorParams
import com.example.security.ProvisionSupervisorResult
import com.example.security.RemoteUserSnapshotData
import com.example.security.SecondarySupervisorAuthProvisioner
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UsersManagementTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private var sessionSnapshot: AuthSessionSnapshot =
        AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)

    private val testAuthSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? {
            return (sessionSnapshot as? AuthSessionSnapshot.Authenticated)?.session
        }

        override fun getSessionSnapshot(): AuthSessionSnapshot = sessionSnapshot
    }

    private class FakeUserDirectoryFirestoreGateway : UserDirectoryFirestoreGateway {
        var callerProfiles: MutableMap<String, RemoteUserSnapshotData> = mutableMapOf()
        var allDocs: List<RawUserDocument> = emptyList()
        var callerProfileError: Throwable? = null
        var listUsersError: Throwable? = null
        var listAllCalls = 0
        var listByAdminCalls = mutableListOf<String>()

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            callerProfileError?.let { throw it }
            return callerProfiles[employeeId] ?: RemoteUserSnapshotData(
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

        override suspend fun listAllUserDocuments(): List<RawUserDocument> {
            listAllCalls++
            listUsersError?.let { throw it }
            return allDocs
        }

        override suspend fun listUserDocumentsByAdministration(administrationId: String): List<RawUserDocument> {
            listByAdminCalls.add(administrationId)
            listUsersError?.let { throw it }
            return allDocs.filter { it.administrationId == administrationId }
        }
    }

    private lateinit var fakeGateway: FakeUserDirectoryFirestoreGateway
    private lateinit var remoteDataSource: UserRemoteDataSource
    private lateinit var userRepository: UserRepositoryImpl
    private lateinit var supervisionRepository: SupervisionRepositoryImpl

    private val createdTs = Timestamp(Date(1_780_000_000_000L))

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        fakeGateway = FakeUserDirectoryFirestoreGateway()
        remoteDataSource = UserRemoteDataSource(fakeGateway)
        userRepository = UserRepositoryImpl(
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            userRemoteDataSource = remoteDataSource
        )
        val defaultAdminGateway = object : com.example.data.remote.AdministrationFirestoreGateway {
            override suspend fun listAdministrations(): List<com.example.data.remote.RawAdministrationDocument> {
                return listOf(
                    com.example.data.remote.RawAdministrationDocument("admin_cairo", "admin_cairo", "إدارة القاهرة", "مدير القاهرة", "", true),
                    com.example.data.remote.RawAdministrationDocument("admin_giza", "admin_giza", "إدارة الجيزة", "مدير الجيزة", "", true)
                )
            }
            override suspend fun getAdministration(administrationId: String): com.example.data.remote.RawAdministrationDocument? = null
            override suspend fun createAdministration(administrationId: String, data: Map<String, Any>) = Unit
            override suspend fun updateAdministration(administrationId: String, data: Map<String, Any>) = Unit
        }
        val defaultAdminRemote = com.example.data.remote.AdministrationRemoteDataSource(
            gateway = defaultAdminGateway,
            authSessionProvider = testAuthSessionProvider,
            userRemoteDataSource = remoteDataSource
        )
        supervisionRepository = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = testAuthSessionProvider,
            administrationRemoteDataSource = defaultAdminRemote
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun makeRawDoc(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String,
        specialization: String? = null,
        phone: String? = null,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ): RawUserDocument {
        return RawUserDocument(
            documentId = employeeId,
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            roleRaw = role.name,
            administrationId = administrationId,
            specialization = specialization,
            phone = phone,
            internalEmail = "emp.$employeeId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = createdTs
        )
    }

    private fun makeSnapshot(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ): RemoteUserSnapshotData {
        return RemoteUserSnapshotData(
            exists = true,
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            roleRaw = role.name,
            administrationId = administrationId,
            specialization = null,
            phone = null,
            internalEmail = "emp.$employeeId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = createdTs
        )
    }

    private fun makeDomainUser(
        employeeId: String,
        uid: String,
        fullName: String,
        role: UserRole,
        administrationId: String,
        specialization: String? = null,
        phone: String? = null,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ): User {
        return User(
            uid = uid,
            employeeId = employeeId,
            fullName = fullName,
            role = role,
            administrationId = administrationId,
            specialization = specialization,
            phone = phone,
            internalEmail = "emp.$employeeId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            createdAt = 1_780_000_000_000L
        )
    }

    private suspend fun seedVerifiedLocalUser(user: User) {
        userRepository.saveVerifiedUser(
            ServerVerifiedUser.fromServerVerification(
                user,
                AuthVerificationState.ServerVerified(
                    uid = user.uid,
                    employeeId = user.employeeId,
                    internalEmail = user.internalEmail,
                    sessionEpoch = 100L
                )
            )
        )
    }

    // 1. GENERAL_ADMIN reads users within scope
    @Test
    fun scenario1_generalAdminCanReadAllUsersWithinScope() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        )
        fakeGateway.callerProfiles["admin01"] = makeSnapshot(
            "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
        )
        fakeGateway.allDocs = listOf(
            makeRawDoc("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"),
            makeRawDoc("mgr01", "uid_mgr1", "مدير إدارة القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
            makeRawDoc("sup01", "uid_sup1", "موجه رياضيات", UserRole.SUPERVISOR, "admin_cairo", "رياضيات", "0100111222"),
            makeRawDoc("sup02", "uid_sup2", "موجه علوم", UserRole.SUPERVISOR, "admin_giza", "علوم", "0100333444")
        )

        val refreshResult = userRepository.refreshUsers()
        assertTrue(refreshResult.isSuccess)
        assertEquals(1, fakeGateway.listAllCalls)
        assertTrue(fakeGateway.listByAdminCalls.isEmpty())

        val allUsers = userRepository.getUsers().first()
        assertEquals(4, allUsers.size)
        assertTrue(allUsers.any { it.role == UserRole.GENERAL_ADMIN })
        assertTrue(allUsers.any { it.role == UserRole.ADMINISTRATION_MANAGER })
        assertTrue(allUsers.count { it.role == UserRole.SUPERVISOR } == 2)
    }

    // 2. Search by name or employeeId only (and never expose/search internalEmail or uid)
    @Test
    fun scenario2_searchMatchesNameAndEmployeeIdOnly_andDetailHidesSensitiveCredentials() {
        val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        val sup1 = makeDomainUser("sup101", "uid_sup101", "أحمد محمود", UserRole.SUPERVISOR, "admin_cairo", "رياضيات", "01012345678")
        val sup2 = makeDomainUser("sup202", "uid_sup202", "سارة حسن", UserRole.SUPERVISOR, "admin_giza", "علوم", "01087654321")

        var searchQueryState = ""
        composeTestRule.setContent {
            var query by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
            var selectedUser by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<User?>(null) }
            UsersTabContent(
                uiState = UsersUiState(
                    users = listOf(sup1, sup2),
                    currentUser = admin,
                    searchQuery = query,
                    selectedUserForDetail = selectedUser
                ),
                onSearchQueryChange = {
                    query = it
                    searchQueryState = it
                },
                onRoleFilterChange = {},
                onAdministrationFilterChange = {},
                onRefresh = {},
                onUserClick = { selectedUser = it },
                onDismissDetail = { selectedUser = null },
                onClearError = {}
            )
        }

        // Panel starts collapsed by default so data list gets maximum space
        composeTestRule.onNodeWithTag("users_filter_toggle_btn").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithTag("user_search_input").fetchSemanticsNodes().isEmpty())

        // Expand panel to access search input
        composeTestRule.onNodeWithTag("users_filter_toggle_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("user_search_input").assertIsDisplayed()

        // Search by fullName
        composeTestRule.onNodeWithTag("user_search_input").performTextInput("أحمد")
        assertEquals("أحمد", searchQueryState)
        composeTestRule.onNodeWithTag("user_item_sup101").assertIsDisplayed()
        composeTestRule.onNodeWithTag("user_item_sup202").assertDoesNotExist()

        // Apply collapses panel and preserves search query + active badge
        composeTestRule.onNodeWithTag("users_filter_apply_btn").performClick()
        composeTestRule.waitForIdle()
        assertTrue(composeTestRule.onAllNodesWithTag("user_search_input").fetchSemanticsNodes().isEmpty())
        composeTestRule.onNodeWithTag("users_filter_active_badge", useUnmergedTree = true).assertIsDisplayed()
        composeTestRule.onNodeWithTag("user_item_sup101").assertIsDisplayed()
        composeTestRule.onNodeWithTag("user_item_sup202").assertDoesNotExist()

        // Reopen panel and verify search query is still preserved
        composeTestRule.onNodeWithTag("users_filter_toggle_btn").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithText("أحمد").assertIsDisplayed()

        // Clear search and search by employeeId
        composeTestRule.onNodeWithTag("clear_user_search_button").performClick()
        composeTestRule.onNodeWithTag("user_search_input").performTextInput("sup202")
        composeTestRule.onNodeWithTag("user_item_sup202").assertIsDisplayed()
        composeTestRule.onNodeWithTag("user_item_sup101").assertDoesNotExist()

        // Searching by internalEmail must NOT match
        composeTestRule.onNodeWithTag("clear_user_search_button").performClick()
        composeTestRule.onNodeWithTag("user_search_input").performTextInput("system.internal")
        composeTestRule.onNodeWithTag("users_empty_state").assertIsDisplayed()

        // Clear search, close panel, open detail dialog, assert sensitive fields are NOT displayed
        composeTestRule.onNodeWithTag("clear_user_search_button").performClick()
        composeTestRule.onNodeWithTag("users_filter_close_btn").performClick()
        composeTestRule.waitForIdle()
        assertTrue(composeTestRule.onAllNodesWithTag("user_search_input").fetchSemanticsNodes().isEmpty())
        composeTestRule.onNodeWithTag("user_item_sup101").performClick()
        composeTestRule.onNodeWithTag("user_detail_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithText("01012345678").assertIsDisplayed()
        assertTrue(composeTestRule.onAllNodesWithText("emp.sup101@system.internal").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("uid_sup101").fetchSemanticsNodes().isEmpty())
    }

    // 3. Filter by role and administration (plus collector cancellation in ViewModel)
    @Test
    fun scenario3_generalAdminFiltersByRoleAndAdministration() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            fakeGateway.callerProfiles["admin01"] = makeSnapshot(
                "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
            )
            fakeGateway.allDocs = listOf(
                makeRawDoc("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"),
                makeRawDoc("mgr01", "uid_mgr1", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
                makeRawDoc("sup01", "uid_sup1", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo", "رياضيات"),
                makeRawDoc("sup02", "uid_sup2", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza", "علوم")
            )

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = admin
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()
                assertEquals(4, viewModel.uiState.value.users.size)

                viewModel.setRoleFilter(UserRole.SUPERVISOR)
                advanceUntilIdle()
                assertEquals(2, viewModel.uiState.value.users.size)
                assertTrue(viewModel.uiState.value.users.all { it.role == UserRole.SUPERVISOR })

                viewModel.setAdministrationFilter("admin_cairo")
                advanceUntilIdle()
                assertEquals(1, viewModel.uiState.value.users.size)
                assertEquals("sup01", viewModel.uiState.value.users.first().employeeId)
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 4. ADMINISTRATION_MANAGER isolation across RemoteDataSource & Repository
    @Test
    fun scenario4_administrationManagerIsolatedAtRemoteAndRepositoryLayers() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
        )
        fakeGateway.callerProfiles["mgrcairo"] = makeSnapshot(
            "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
        )
        fakeGateway.allDocs = listOf(
            makeRawDoc("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
            makeRawDoc("sup_cairo", "uid_sup_c", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo", "رياضيات"),
            makeRawDoc("mgr_cairo_2", "uid_mgr_c2", "مدير إدارة آخر", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
            makeRawDoc("sup_giza", "uid_sup_g", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza", "علوم")
        )

        // Direct RemoteDataSource enforcement: must query by administrationId and strip non-supervisors
        val remoteFetch = remoteDataSource.fetchUsers(UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
        assertTrue(remoteFetch.isSuccess)
        assertEquals(listOf("admin_cairo"), fakeGateway.listByAdminCalls)
        assertEquals(0, fakeGateway.listAllCalls)
        val remoteUsers = remoteFetch.getOrThrow()
        assertEquals(1, remoteUsers.size)
        assertEquals("sup_cairo", remoteUsers.first().employeeId)

        // Repository refresh & Room query enforcement
        val refreshResult = userRepository.refreshUsers()
        assertTrue(refreshResult.isSuccess)
        val visible = userRepository.getUsers(
            roleFilter = UserRole.GENERAL_ADMIN,
            administrationFilter = "admin_giza"
        ).first()
        assertEquals(1, visible.size)
        assertEquals("sup_cairo", visible.first().employeeId)
        assertEquals("admin_cairo", visible.first().administrationId)
        assertEquals(UserRole.SUPERVISOR, visible.first().role)
    }

    // 5. ADMINISTRATION_MANAGER cannot change role or administration filter in ViewModel
    @Test
    fun scenario5_administrationManagerCannotAlterRoleOrAdministrationFilter() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val manager = makeDomainUser(
                "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
            )
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
            )
            fakeGateway.callerProfiles["mgrcairo"] = makeSnapshot(
                "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
            )
            fakeGateway.allDocs = listOf(
                makeRawDoc("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
                makeRawDoc("sup_cairo", "uid_sup_c", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo"),
                makeRawDoc("sup_giza", "uid_sup_g", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza")
            )

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = manager
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()

                // Attempt to widen scope in ViewModel
                viewModel.setRoleFilter(UserRole.GENERAL_ADMIN)
                viewModel.setAdministrationFilter("admin_giza")
                advanceUntilIdle()

                assertEquals(UserRole.SUPERVISOR, viewModel.uiState.value.selectedRoleFilter)
                assertEquals("admin_cairo", viewModel.uiState.value.selectedAdministrationFilter)
                assertEquals(1, viewModel.uiState.value.users.size)
                assertEquals("sup_cairo", viewModel.uiState.value.users.first().employeeId)
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 6. SUPERVISOR blocked at RemoteDataSource, Repository, ViewModel, and UI
    @Test
    fun scenario6_supervisorBlockedAcrossAllLayers() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val supervisor = makeDomainUser(
                "sup01", "uid_sup1", "موجه", UserRole.SUPERVISOR, "admin_cairo"
            )
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_sup1", "emp.sup01@system.internal", 100L)
            )
            seedVerifiedLocalUser(supervisor)
            fakeGateway.callerProfiles["sup01"] = makeSnapshot(
                "sup01", "uid_sup1", "موجه", UserRole.SUPERVISOR, "admin_cairo"
            )

            // Remote layer blocks immediately without querying Firestore
            val remoteResult = remoteDataSource.fetchUsers(UserRole.SUPERVISOR, "admin_cairo")
            assertTrue(remoteResult.isFailure)
            assertTrue(remoteResult.exceptionOrNull() is UserDirectoryPermissionException)
            assertEquals(0, fakeGateway.listAllCalls)
            assertTrue(fakeGateway.listByAdminCalls.isEmpty())

            // Repository blocks both Flow and refresh
            assertTrue(userRepository.getUsers().first().isEmpty())
            val repoRefresh = userRepository.refreshUsers()
            assertTrue(repoRefresh.isFailure)
            assertTrue(repoRefresh.exceptionOrNull() is UserDirectoryPermissionException)

            // ViewModel blocks immediately
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = supervisor
            )
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.isAccessDenied)
            assertTrue(viewModel.uiState.value.users.isEmpty())

            // UI shows access denied state
            composeTestRule.setContent {
                UsersTabContent(
                    uiState = viewModel.uiState.value,
                    onSearchQueryChange = {},
                    onRoleFilterChange = {},
                    onAdministrationFilterChange = {},
                    onRefresh = {},
                    onUserClick = {},
                    onDismissDetail = {},
                    onClearError = {}
                )
            }
            composeTestRule.onNodeWithTag("users_access_denied_state").assertIsDisplayed()
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 7. Unauthorized read attempts & stale Room privilege rejection
    @Test
    fun scenario7_unauthorizedAndStaleRoomPrivilegeRejected() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val cachedAdmin = makeDomainUser(
                "admin01", "uid_admin", "مدير سابق", UserRole.GENERAL_ADMIN, "ALL"
            )
            val cachedSupervisor = makeDomainUser(
                "sup01", "uid_sup1", "موجه", UserRole.SUPERVISOR, "admin_cairo"
            )
            seedVerifiedLocalUser(cachedAdmin)
            seedVerifiedLocalUser(cachedSupervisor)

            // 7a. Unauthenticated or blocked session emits emptyList & rejects refresh
            sessionSnapshot = AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
            assertTrue(userRepository.getUsers().first().isEmpty())
            assertTrue(userRepository.refreshUsers().exceptionOrNull() is UserDirectoryPermissionException)

            sessionSnapshot = AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.PENDING_VERIFICATION)
            assertTrue(userRepository.getUsers().first().isEmpty())
            assertTrue(userRepository.refreshUsers().exceptionOrNull() is UserDirectoryPermissionException)

            // 7b. Stale Room claims GENERAL_ADMIN, but server reports deactivated (isActive = false)
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            fakeGateway.callerProfiles["admin01"] = makeSnapshot(
                "admin01", "uid_admin", "مدير سابق", UserRole.GENERAL_ADMIN, "ALL",
                isActive = false, isApproved = true
            )

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = cachedAdmin
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()

                assertTrue(viewModel.uiState.value.isAccessDenied)
                assertTrue(viewModel.uiState.value.users.isEmpty())
                assertEquals(0, fakeGateway.listAllCalls)
                // Room must also be updated so getUsers() stops trusting stale privilege
                assertTrue(userRepository.getUsers().first().isEmpty())
                assertFalse(userRepository.getUser("admin01")!!.isActive)
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 8. Offline / network failure preserves Room data and marks cached data as stale/unverified
    @Test
    fun scenario8_networkFailurePreservesRoomCacheWithWarningNotice() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val admin = makeDomainUser(
                "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
            )
            val cachedSupervisor = makeDomainUser(
                "sup01", "uid_sup1", "موجه محفوظ محليًا", UserRole.SUPERVISOR, "admin_cairo"
            )
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            seedVerifiedLocalUser(admin)
            seedVerifiedLocalUser(cachedSupervisor)

            fakeGateway.callerProfileError = FirebaseNetworkException("Network unreachable")

            val vmStore = ViewModelStore()
            val viewModel = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = admin
            )
            vmStore.put("users", viewModel)
            try {
                advanceUntilIdle()

                assertTrue(viewModel.uiState.value.isOfflineCachedNotice)
                assertFalse(viewModel.uiState.value.isAccessDenied)
                assertEquals(2, viewModel.uiState.value.users.size)

                composeTestRule.setContent {
                    UsersTabContent(
                        uiState = viewModel.uiState.value,
                        onSearchQueryChange = {},
                        onRoleFilterChange = {},
                        onAdministrationFilterChange = {},
                        onRefresh = {},
                        onUserClick = {},
                        onDismissDetail = {},
                        onClearError = {}
                    )
                }
                composeTestRule.onNodeWithTag("offline_cache_banner").assertIsDisplayed()
                composeTestRule.onNodeWithTag("users_list")
                    .performScrollToNode(hasTestTag("user_item_sup01"))
                composeTestRule.onNodeWithTag("user_item_sup01").assertIsDisplayed()
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 9. Firestore error sanitization: no PII / UID / internalEmail / paths leaked
    @Test
    fun scenario9_firestoreErrorsSanitizedWithoutLeakingPii() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        )
        fakeGateway.callerProfiles["admin01"] = makeSnapshot(
            "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
        )

        // Case A: PERMISSION_DENIED with sensitive PII in underlying exception
        fakeGateway.listUsersError = FirebaseFirestoreException(
            "PERMISSION_DENIED for uid_secret_12345 email emp.secret@system.internal at /users/secret99",
            FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
        val permResult = userRepository.refreshUsers()
        val permEx = permResult.exceptionOrNull()
        assertTrue(permEx is UserDirectoryPermissionException)
        val permMsg = permEx?.message.orEmpty()
        assertFalse(permMsg.contains("uid_secret"))
        assertFalse(permMsg.contains("system.internal"))
        assertFalse(permMsg.contains("/users/secret99"))

        // Case B: UNAVAILABLE -> sanitized network exception
        fakeGateway.listUsersError = FirebaseFirestoreException(
            "UNAVAILABLE at project gen-lang-client-0219230483",
            FirebaseFirestoreException.Code.UNAVAILABLE
        )
        val netResult = userRepository.refreshUsers()
        val netEx = netResult.exceptionOrNull()
        assertTrue(netEx is UserDirectoryNetworkException)
        assertFalse(netEx?.message.orEmpty().contains("gen-lang-client"))

        // Case C: Generic exception -> sanitized server exception
        fakeGateway.listUsersError = IllegalStateException("Unexpected uid_xyz emp.abc@system.internal")
        val srvResult = userRepository.refreshUsers()
        val srvEx = srvResult.exceptionOrNull()
        assertTrue(srvEx is UserDirectoryServerException)
        assertFalse(srvEx?.message.orEmpty().contains("uid_xyz"))
        assertFalse(srvEx?.message.orEmpty().contains("system.internal"))
    }

    @Test
    fun staleSync1_generalAdminRemovesDeletedUsersAfterSuccessfulRefresh() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        )
        val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        val keptSup = makeDomainUser("sup01", "uid_sup1", "موجه قديم", UserRole.SUPERVISOR, "admin_cairo")
        val deletedSup = makeDomainUser("sup_del", "uid_sup_del", "موجه محذوف", UserRole.SUPERVISOR, "admin_cairo")
        val deletedMgr = makeDomainUser("mgr_del", "uid_mgr_del", "مدير محذوف", UserRole.ADMINISTRATION_MANAGER, "admin_giza")
        seedVerifiedLocalUser(admin)
        seedVerifiedLocalUser(keptSup)
        seedVerifiedLocalUser(deletedSup)
        seedVerifiedLocalUser(deletedMgr)

        fakeGateway.callerProfiles["admin01"] = makeSnapshot(
            "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
        )
        fakeGateway.allDocs = listOf(
            makeRawDoc("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"),
            makeRawDoc("sup01", "uid_sup1", "موجه محدّث", UserRole.SUPERVISOR, "admin_cairo")
        )

        val result = userRepository.refreshUsers()
        assertTrue(result.isSuccess)

        val rawRoomUsers = db.userDao().getAllUsers().first()
        assertEquals(2, rawRoomUsers.size)
        assertEquals(setOf("admin01", "sup01"), rawRoomUsers.map { it.employeeId }.toSet())
        assertEquals("موجه محدّث", db.userDao().getUser("sup01")?.fullName)
        assertEquals(null, db.userDao().getUser("sup_del"))
        assertEquals(null, db.userDao().getUser("mgr_del"))
    }

    @Test
    fun staleSync2_adminManagerRemovesDeletedSupervisorsInOwnAdminWithoutTouchingOtherAdmins() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
        )
        val mgrCairo = makeDomainUser("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
        val keptCairoSup = makeDomainUser("sup_c1", "uid_sup_c1", "موجه القاهرة الباقي", UserRole.SUPERVISOR, "admin_cairo")
        val deletedCairoSup = makeDomainUser("sup_c_del", "uid_sup_c_del", "موجه القاهرة المحذوف", UserRole.SUPERVISOR, "admin_cairo")
        val otherAdminSup = makeDomainUser("sup_g1", "uid_sup_g1", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza")
        val otherAdminMgr = makeDomainUser("mgr_g1", "uid_mgr_g1", "مدير الجيزة", UserRole.ADMINISTRATION_MANAGER, "admin_giza")
        val generalAdmin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")

        seedVerifiedLocalUser(mgrCairo)
        seedVerifiedLocalUser(keptCairoSup)
        seedVerifiedLocalUser(deletedCairoSup)
        seedVerifiedLocalUser(otherAdminSup)
        seedVerifiedLocalUser(otherAdminMgr)
        seedVerifiedLocalUser(generalAdmin)

        fakeGateway.callerProfiles["mgrcairo"] = makeSnapshot(
            "mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
        )
        fakeGateway.allDocs = listOf(
            makeRawDoc("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"),
            makeRawDoc("sup_c1", "uid_sup_c1", "موجه القاهرة المحدث", UserRole.SUPERVISOR, "admin_cairo"),
            makeRawDoc("sup_g1", "uid_sup_g1", "موجه الجيزة", UserRole.SUPERVISOR, "admin_giza")
        )

        val result = userRepository.refreshUsers()
        assertTrue(result.isSuccess)

        // Deleted supervisor in own administration is removed
        assertEquals(null, db.userDao().getUser("sup_c_del"))
        // Kept supervisor in own administration is updated
        assertEquals("موجه القاهرة المحدث", db.userDao().getUser("sup_c1")?.fullName)
        // Caller manager and all other administrations' records remain untouched in Room
        val allRoomIds = db.userDao().getAllUsers().first().map { it.employeeId }.toSet()
        assertEquals(setOf("mgrcairo", "sup_c1", "sup_g1", "mgr_g1", "admin01"), allRoomIds)
        // Visible users through repository remain strictly scoped to admin_cairo supervisors
        val visible = userRepository.getUsers().first()
        assertEquals(listOf("sup_c1"), visible.map { it.employeeId })
    }

    @Test
    fun staleSync3_networkFailureDuringListFetchPreservesAllLocalRecords() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        )
        val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        val cachedSup = makeDomainUser("sup01", "uid_sup1", "موجه محفوظ", UserRole.SUPERVISOR, "admin_cairo")
        val cachedMgr = makeDomainUser("mgr01", "uid_mgr1", "مدير محفوظ", UserRole.ADMINISTRATION_MANAGER, "admin_giza")
        seedVerifiedLocalUser(admin)
        seedVerifiedLocalUser(cachedSup)
        seedVerifiedLocalUser(cachedMgr)

        fakeGateway.callerProfiles["admin01"] = makeSnapshot(
            "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
        )
        fakeGateway.listUsersError = FirebaseFirestoreException(
            "UNAVAILABLE",
            FirebaseFirestoreException.Code.UNAVAILABLE
        )

        val result = userRepository.refreshUsers()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is UserDirectoryNetworkException)

        val preservedIds = db.userDao().getAllUsers().first().map { it.employeeId }.toSet()
        assertEquals(setOf("admin01", "sup01", "mgr01"), preservedIds)
    }

    @Test
    fun staleSync4_adminManagerNeverOverwritesOrDeletesOutOfScopeRecords() = runBlocking {
        sessionSnapshot = AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession("uid_mgr_cairo", "emp.mgrcairo@system.internal", 100L)
        )
        val mgrCairo = makeDomainUser("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
        val outOfScopeSup = makeDomainUser("sup_giza", "uid_sup_g", "موجه الجيزة الأصلي", UserRole.SUPERVISOR, "admin_giza")
        val outOfScopeMgr = makeDomainUser("mgr_giza", "uid_mgr_g", "مدير الجيزة الأصلي", UserRole.ADMINISTRATION_MANAGER, "admin_giza")
        seedVerifiedLocalUser(mgrCairo)
        seedVerifiedLocalUser(outOfScopeSup)
        seedVerifiedLocalUser(outOfScopeMgr)

        val rogueRemoteSource = object : UserDirectoryRemoteSource {
            override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
                return Result.success(
                    makeSnapshot("mgrcairo", "uid_mgr_cairo", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
                )
            }

            override suspend fun fetchUsers(
                requesterRole: UserRole,
                requesterAdministrationId: String
            ): Result<List<User>> {
                return Result.success(
                    listOf(
                        makeDomainUser("sup_cairo", "uid_sup_c", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo"),
                        makeDomainUser("sup_giza", "uid_sup_g", "اسم مزيف خارج النطاق", UserRole.SUPERVISOR, "admin_giza"),
                        makeDomainUser("mgr_cairo_other", "uid_mgr_c2", "مدير آخر", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
                    )
                )
            }
        }

        val repoWithRogueRemote = UserRepositoryImpl(
            userDao = db.userDao(),
            authSessionProvider = testAuthSessionProvider,
            userRemoteDataSource = rogueRemoteSource
        )

        val result = repoWithRogueRemote.refreshUsers()
        assertTrue(result.isSuccess)

        // Out-of-scope records in Room were neither overwritten nor deleted
        assertEquals("موجه الجيزة الأصلي", db.userDao().getUser("sup_giza")?.fullName)
        assertEquals("مدير الجيزة الأصلي", db.userDao().getUser("mgr_giza")?.fullName)
        // Non-supervisor in own admin returned by rogue remote was NOT inserted
        assertEquals(null, db.userDao().getUser("mgr_cairo_other"))
        // Valid in-scope supervisor WAS inserted
        assertEquals("موجه القاهرة", db.userDao().getUser("sup_cairo")?.fullName)
    }

    @Test
    fun phase4_batch2_isServerVerifiedRequiresBothUsersAndAdministrationsAndResetsOnRefreshOrFilterChange() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
            seedVerifiedLocalUser(admin)
            fakeGateway.callerProfiles["admin01"] = makeSnapshot(
                "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
            )
            fakeGateway.allDocs = listOf(
                makeRawDoc("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"),
                makeRawDoc("sup01", "uid_sup1", "موجه القاهرة", UserRole.SUPERVISOR, "admin_cairo")
            )

            var failAdminRefresh = true
            val adminGateway = object : com.example.data.remote.AdministrationFirestoreGateway {
                override suspend fun listAdministrations(): List<com.example.data.remote.RawAdministrationDocument> {
                    if (failAdminRefresh) throw FirebaseNetworkException("admin list offline")
                    return listOf(
                        com.example.data.remote.RawAdministrationDocument("admin_cairo", "admin_cairo", "القاهرة", "مدير", "", true)
                    )
                }
                override suspend fun getAdministration(administrationId: String) = null
                override suspend fun createAdministration(administrationId: String, data: Map<String, Any>) = Unit
                override suspend fun updateAdministration(administrationId: String, data: Map<String, Any>) = Unit
            }
            val supRepo = SupervisionRepositoryImpl(
                supervisionDao = db.supervisionDao(),
                userRepository = userRepository,
                authSessionProvider = testAuthSessionProvider,
                administrationRemoteDataSource = com.example.data.remote.AdministrationRemoteDataSource(
                    gateway = adminGateway,
                    authSessionProvider = testAuthSessionProvider,
                    userRemoteDataSource = remoteDataSource
                )
            )

            val vm = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supRepo),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supRepo),
                currentUser = admin
            )
            advanceUntilIdle()

            // Users refreshed, but administrations failed -> isServerVerified must stay FALSE
            assertFalse(vm.uiState.value.isServerVerified)
            assertTrue(vm.uiState.value.isOfflineCachedNotice)

            // Both succeed -> isServerVerified becomes TRUE
            failAdminRefresh = false
            vm.refresh()
            advanceUntilIdle()
            assertTrue(vm.uiState.value.isServerVerified)
            assertFalse(vm.uiState.value.isOfflineCachedNotice)

            // Changing filter resets isServerVerified immediately to FALSE before re-verification completes
            failAdminRefresh = true
            vm.setRoleFilter(UserRole.SUPERVISOR)
            assertFalse(vm.uiState.value.isServerVerified)
            advanceUntilIdle()
            assertFalse(vm.uiState.value.isServerVerified)
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 11. Add Supervisor FAB visibility respects GENERAL_ADMIN role & access state
    @Test
    fun scenario11_addSupervisorFabVisibilityRespectsUserRoleAndAccessState() {
        val generalAdmin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        val manager = makeDomainUser("mgr01", "uid_mgr", "مدير الإدارة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
        val supervisor = makeDomainUser("sup01", "uid_sup", "موجه", UserRole.SUPERVISOR, "admin_cairo")

        var currentUiState by mutableStateOf(
            UsersUiState(
                currentUser = generalAdmin,
                isAccessDenied = false
            )
        )

        composeTestRule.setContent {
            UsersTabContent(
                uiState = currentUiState,
                onSearchQueryChange = {},
                onRoleFilterChange = {},
                onAdministrationFilterChange = {},
                onRefresh = {},
                onUserClick = {},
                onDismissDetail = {},
                onClearError = {},
                onAddSupervisorClick = {}
            )
        }

        // GENERAL_ADMIN sees the (+) FAB
        composeTestRule.onNodeWithTag("add_supervisor_fab").assertIsDisplayed()

        // ADMINISTRATION_MANAGER does NOT see the (+) FAB even if callback is provided
        composeTestRule.runOnIdle {
            currentUiState = UsersUiState(
                currentUser = manager,
                isAccessDenied = false
            )
        }
        composeTestRule.waitForIdle()
        assertEquals(0, composeTestRule.onAllNodesWithTag("add_supervisor_fab").fetchSemanticsNodes().size)

        // SUPERVISOR / isAccessDenied does NOT see the (+) FAB
        composeTestRule.runOnIdle {
            currentUiState = UsersUiState(
                currentUser = supervisor,
                isAccessDenied = true
            )
        }
        composeTestRule.waitForIdle()
        assertEquals(0, composeTestRule.onAllNodesWithTag("add_supervisor_fab").fetchSemanticsNodes().size)
    }

    // 12. Clicking (+) opens dialog and validates fields before invoking SecondarySupervisorAuthProvisioner
    @Test
    fun scenario12_addSupervisorDialogOpensAndValidatesFieldsBeforeProvisioning() {
        val generalAdmin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
        val administrations = listOf(
            Administration(
                administrationId = "admin_cairo",
                name = "إدارة القاهرة التعليمية",
                managerName = "مدير القاهرة",
                contactInfo = "",
                isActive = true
            )
        )
        var provisionerCalled = false

        composeTestRule.setContent {
            var isOpen by remember { mutableStateOf(false) }
            UsersTabContent(
                uiState = UsersUiState(
                    currentUser = generalAdmin,
                    administrations = administrations,
                    isAddSupervisorDialogOpen = isOpen
                ),
                onSearchQueryChange = {},
                onRoleFilterChange = {},
                onAdministrationFilterChange = {},
                onRefresh = {},
                onUserClick = {},
                onDismissDetail = {},
                onClearError = {},
                onAddSupervisorClick = { isOpen = true },
                onDismissAddSupervisorDialog = { isOpen = false },
                onCreateSupervisor = { _, _, _, _, _, _, _ -> provisionerCalled = true }
            )
        }

        // Open dialog via (+) button
        composeTestRule.onNodeWithTag("add_supervisor_fab").performClick()
        composeTestRule.onNodeWithTag("add_supervisor_dialog").assertIsDisplayed()

        // Enter invalid fields: short employeeId ("a"), short fullName ("أ"), short password ("123")
        composeTestRule.onNodeWithTag("supervisor_employee_id_input").performTextInput("a")
        composeTestRule.onNodeWithTag("supervisor_full_name_input").performTextInput("أ")
        composeTestRule.onNodeWithTag("supervisor_password_input").performTextInput("123")
        composeTestRule.onNodeWithTag("save_supervisor_button").performClick()

        composeTestRule.onNodeWithTag("supervisor_employee_id_error").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("supervisor_full_name_error").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("supervisor_password_error").performScrollTo().assertIsDisplayed()
        assertFalse("Provisioner must not be called on invalid form fields", provisionerCalled)
    }

    // 13. Valid form calls SecondarySupervisorAuthProvisioner, creates user with isActive=true & isApproved=false, and refreshes list
    @Test
    fun scenario13_createSupervisorUsesSecondaryProvisionerWithoutLiveFirebaseAndSetsPendingApproval() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
            seedVerifiedLocalUser(admin)
            db.supervisionDao().insertAdministration(
                com.example.data.local.AdministrationEntity(
                    administrationId = "admin_cairo",
                    name = "إدارة القاهرة التعليمية",
                    managerName = "مدير القاهرة",
                    contactInfo = "",
                    isActive = true
                )
            )
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            fakeGateway.callerProfiles["admin01"] = makeSnapshot(
                "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
            )
            fakeGateway.allDocs = listOf(
                makeRawDoc("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
            )

            val recordedEmails = mutableListOf<String>()
            val fakeAccountCreator = object : AuthAccountCreator {
                override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> {
                    recordedEmails += email
                    // Simulate that the new supervisor document exists on server after provisioning
                    // (without touching live Firebase) so refresh() retrieves the newly created supervisor
                    fakeGateway.allDocs = fakeGateway.allDocs + makeRawDoc(
                        employeeId = "sup205",
                        uid = "uid_sup_205",
                        fullName = "أحمد علي الموجه",
                        role = UserRole.SUPERVISOR,
                        administrationId = "admin_cairo",
                        specialization = "رياضيات",
                        isActive = true,
                        isApproved = false
                    )
                    return Result.success(AccountCreationResult(uid = "uid_sup_205", idToken = "fake_token_205"))
                }

                override suspend fun deleteAccount(idToken: String): Result<Unit> = Result.success(Unit)
            }

            val provisioner = DefaultSecondarySupervisorAuthProvisioner(
                apiKey = "fake_api_key_for_test",
                firestore = null, // Do not write to live Firebase during tests
                userDao = db.userDao(),
                accountCreator = fakeAccountCreator
            )
            val createSupervisorUseCase = CreateSupervisorUseCase(provisioner)

            val vmStore = ViewModelStore()
            val vm = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = admin,
                createSupervisorUseCase = createSupervisorUseCase
            )
            vmStore.put("users", vm)
            try {
                advanceUntilIdle()

                composeTestRule.setContent {
                    val uiState by vm.uiState.collectAsState()
                    UsersTabContent(
                        uiState = uiState,
                        onSearchQueryChange = vm::onSearchQueryChange,
                        onRoleFilterChange = vm::setRoleFilter,
                        onAdministrationFilterChange = vm::setAdministrationFilter,
                        onRefresh = vm::refresh,
                        onUserClick = vm::selectUserForDetail,
                        onDismissDetail = { vm.selectUserForDetail(null) },
                        onClearError = vm::clearError,
                        onAddSupervisorClick = vm::openAddSupervisorDialog,
                        onDismissAddSupervisorDialog = vm::closeAddSupervisorDialog,
                        onCreateSupervisor = vm::createSupervisor,
                        onClearSuccess = vm::clearSuccessMessage
                    )
                }

                composeTestRule.onNodeWithTag("add_supervisor_fab").performClick()
                composeTestRule.onNodeWithTag("add_supervisor_dialog").assertIsDisplayed()

                composeTestRule.onNodeWithTag("supervisor_employee_id_input").performTextInput("sup205")
                composeTestRule.onNodeWithTag("supervisor_full_name_input").performTextInput("أحمد علي الموجه")
                composeTestRule.onNodeWithTag("supervisor_role_regular_chip").performScrollTo().performClick()
                composeTestRule.onNodeWithTag("supervisor_admin_dropdown").performScrollTo().performClick()
                composeTestRule.onNodeWithTag("supervisor_admin_option_admin_cairo").performClick()
                composeTestRule.onNodeWithTag("supervisor_password_input").performScrollTo().performTextInput("Pass1234")
                composeTestRule.onNodeWithTag("supervisor_specialization_input").performScrollTo().performTextInput("رياضيات")
                composeTestRule.onNodeWithTag("supervisor_phone_input").performScrollTo().performTextInput("0500000000")
                composeTestRule.onNodeWithTag("save_supervisor_button").performClick()

                advanceUntilIdle()
                composeTestRule.waitForIdle()

                assertEquals(listOf("emp.sup205@system.internal"), recordedEmails)
                val saved = db.userDao().getUser("sup205")
                assertNotNull(saved)
                assertEquals(UserRole.SUPERVISOR.name, saved!!.role)
                assertEquals("admin_cairo", saved.administrationId)
                assertTrue(saved.isActive)
                assertFalse(saved.isApproved)

                assertFalse(vm.uiState.value.isAddSupervisorDialogOpen)
                assertNotNull(vm.uiState.value.successMessage)
                composeTestRule.onNodeWithTag("users_success_banner").assertIsDisplayed()
                assertTrue(vm.uiState.value.users.any { it.employeeId == "sup205" && it.isActive && !it.isApproved })
            } finally {
                vmStore.clear()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    // 14. Provisioning failure shows server error inside dialog, and non-admin cannot open or create
    @Test
    fun scenario14_provisionerErrorShownAndNonAdminBlockedFromCreatingSupervisor() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val admin = makeDomainUser("admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL")
            val manager = makeDomainUser("mgr01", "uid_mgr", "مدير الإدارة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo")
            seedVerifiedLocalUser(admin)
            seedVerifiedLocalUser(manager)
            sessionSnapshot = AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
            )
            fakeGateway.callerProfiles["admin01"] = makeSnapshot(
                "admin01", "uid_admin", "المدير العام", UserRole.GENERAL_ADMIN, "ALL"
            )
            fakeGateway.callerProfiles["mgr01"] = makeSnapshot(
                "mgr01", "uid_mgr", "مدير الإدارة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo"
            )

            var invocationCount = 0
            val failingProvisioner = object : SecondarySupervisorAuthProvisioner {
                override suspend fun provisionSupervisor(params: ProvisionSupervisorParams): ProvisionSupervisorResult {
                    invocationCount++
                    return ProvisionSupervisorResult.Failure("رقم السجل الوظيفي مستخدم بالفعل.")
                }
            }

            val adminVm = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = admin,
                createSupervisorUseCase = CreateSupervisorUseCase(failingProvisioner)
            )
            advanceUntilIdle()

            adminVm.openAddSupervisorDialog()
            assertTrue(adminVm.uiState.value.isAddSupervisorDialogOpen)
            adminVm.createSupervisor("sup301", "موجه تجريبي", "admin_cairo", "Secret123")
            advanceUntilIdle()

            assertEquals(1, invocationCount)
            assertTrue(adminVm.uiState.value.isAddSupervisorDialogOpen)
            assertEquals("رقم السجل الوظيفي مستخدم بالفعل.", adminVm.uiState.value.createSupervisorError)

            // Non-admin (ADMINISTRATION_MANAGER) cannot open dialog or invoke provisioner
            val mgrVm = UsersViewModel(
                getUsersUseCase = GetUsersUseCase(userRepository),
                refreshUsersUseCase = RefreshUsersUseCase(userRepository),
                getAdministrationsUseCase = GetAdministrationsUseCase(supervisionRepository),
                refreshAdministrationsUseCase = RefreshAdministrationsUseCase(supervisionRepository),
                currentUser = manager,
                createSupervisorUseCase = CreateSupervisorUseCase(failingProvisioner)
            )
            advanceUntilIdle()

            mgrVm.openAddSupervisorDialog()
            assertFalse(mgrVm.uiState.value.isAddSupervisorDialogOpen)
            mgrVm.createSupervisor("sup302", "موجه مرفوض", "admin_cairo", "Secret123")
            advanceUntilIdle()
            assertEquals(1, invocationCount)
            assertEquals("ليس لديك صلاحية لإضافة موجه جديد.", mgrVm.uiState.value.createSupervisorError)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
