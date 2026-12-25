package com.example.di

import android.content.Context
import androidx.room.Room
import com.example.R
import com.example.data.local.AppDatabase
import com.example.data.local.AuthPreferences
import com.example.data.location.DeviceLocationProvider
import com.example.data.location.FusedDeviceLocationProvider
import com.example.data.remote.FirestoreServerTimeProvider
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthRemoteDataSource
import com.example.data.remote.AuthSdkOperationCoordinator
import com.example.data.remote.AuthSessionTracker
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.ExceptionRequestRemoteDataSource
import com.example.data.remote.FirebaseAuthBackendClient
import com.example.data.remote.FirebaseAuthSessionProvider
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.SchoolRemoteDataSource
import com.example.data.remote.TrustedServerTimeProvider
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.UserRemoteDataSource
import com.example.data.remote.UserProfileServerSource
import com.example.data.remote.VisitApprovalRemoteDataSource
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.remote.VisitSyncEngine
import com.example.data.repository.AuthRepositoryImpl
import com.example.data.repository.ExceptionRequestRepositoryImpl
import com.example.data.repository.MonthlyPlanRepositoryImpl
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.PlanHistoryRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.data.sync.VisitSyncScheduler
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.ExceptionRequestRepository
import com.example.domain.repository.MonthlyPlanRepository
import com.example.domain.repository.PlanAssignmentRepository
import com.example.domain.repository.PlanHistoryRepository
import com.example.domain.repository.SupervisionRepository
import com.example.domain.repository.UserRepository
import com.example.domain.repository.VisitSyncWorkEnqueuer
import com.example.domain.usecase.ChangeMonthlyPlanStatusUseCase
import com.example.domain.usecase.CreateMonthlyPlanUseCase
import com.example.domain.usecase.CreatePlanAssignmentUseCase
import com.example.domain.usecase.CreateSupervisorUseCase
import com.example.domain.usecase.CreateZonePlanWithAssignmentsUseCase
import com.example.domain.usecase.FetchMonthlyPlanDetailsUseCase
import com.example.security.DefaultSecondarySupervisorAuthProvisioner
import com.example.security.SecondarySupervisorAuthProvisioner
import com.example.domain.usecase.FetchPlanAssignmentsForPlanUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.LoginUseCase
import com.example.domain.usecase.ObserveMonthlyPlanByIdUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.ObservePlanHistoryUseCase
import com.example.domain.usecase.ObserveVisitApprovalsUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshPlanAssignmentsUseCase
import com.example.domain.usecase.RefreshPlanHistoryUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.domain.usecase.RefreshVisitsUseCase
import com.example.domain.usecase.SaveAdministrationUseCase
import com.example.domain.usecase.SaveSchoolUseCase
import com.example.domain.usecase.SaveVisitUseCase
import com.example.domain.usecase.SignOutUseCase
import com.example.domain.usecase.SubmitExceptionRequestUseCase
import com.example.domain.usecase.SubmitVisitDecisionUseCase
import com.example.domain.usecase.SyncPendingVisitsUseCase
import com.example.domain.usecase.UpdateMonthlyPlanUseCase
import com.example.domain.usecase.UpdatePlanAssignmentUseCase
import com.example.domain.usecase.VerifySessionUseCase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

class AppContainer internal constructor(
    context: Context,
    private val customDatabase: AppDatabase? = null,
    private val customAuthStateListenable: AuthStateListenable? = null,
    private val customAuthBackendClient: AuthBackendClient? = null,
    private val customProfileServerSource: UserProfileServerSource? = null,
    private val customAdministrationRemoteDataSource: AdministrationRemoteDataSource? = null,
    private val customSchoolRemoteDataSource: SchoolRemoteDataSource? = null,
    private val customUserRemoteDataSource: UserDirectoryRemoteSource? = null,
    private val customMonthlyPlanRemoteDataSource: MonthlyPlanRemoteDataSource? = null,
    private val customPlanAssignmentRemoteDataSource: PlanAssignmentRemoteDataSource? = null,
    private val customPlanHistoryRemoteDataSource: PlanHistoryRemoteDataSource? = null,
    private val customSecondarySupervisorAuthProvisioner: SecondarySupervisorAuthProvisioner? = null,
    private val customVisitRemoteDataSource: VisitRemoteDataSource? = null,
    private val customTrustedServerTimeProvider: TrustedServerTimeProvider? = null,
    private val customDeviceLocationProvider: DeviceLocationProvider? = null,
    private val customVisitSyncWorkEnqueuer: VisitSyncWorkEnqueuer? = null,
    private val customVisitApprovalRemoteDataSource: VisitApprovalRemoteDataSource? = null,
    private val customExceptionRequestRemoteDataSource: ExceptionRequestRemoteDataSource? = null
) {
    constructor(context: Context) : this(
        context = context,
        customDatabase = null,
        customAuthStateListenable = null,
        customAuthBackendClient = null,
        customProfileServerSource = null,
        customAdministrationRemoteDataSource = null,
        customSchoolRemoteDataSource = null,
        customUserRemoteDataSource = null,
        customMonthlyPlanRemoteDataSource = null,
        customPlanAssignmentRemoteDataSource = null,
        customPlanHistoryRemoteDataSource = null,
        customSecondarySupervisorAuthProvisioner = null,
        customVisitRemoteDataSource = null,
        customTrustedServerTimeProvider = null,
        customDeviceLocationProvider = null,
        customVisitSyncWorkEnqueuer = null,
        customVisitApprovalRemoteDataSource = null,
        customExceptionRequestRemoteDataSource = null
    )

    private val appContext = context.applicationContext

    private val database: AppDatabase by lazy {
        customDatabase ?: Room.databaseBuilder(
            appContext,
            AppDatabase::class.java,
            "supervision_db"
        )
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
            .build()
    }

    private val firebaseAuth: FirebaseAuth by lazy {
        FirebaseAuth.getInstance()
    }

    private val firestore: FirebaseFirestore by lazy {
        val databaseId = appContext.getString(R.string.firestore_database_id)
        FirebaseFirestore.getInstance(databaseId)
    }

    private val authPreferences: AuthPreferences by lazy {
        AuthPreferences(appContext)
    }

    private val sessionTrackerLazy = lazy {
        if (customAuthStateListenable != null) {
            AuthSessionTracker(authStateListenable = customAuthStateListenable)
        } else {
            AuthSessionTracker(firebaseAuth = firebaseAuth)
        }
    }

    internal val sessionTracker: AuthSessionTracker by sessionTrackerLazy

    internal val authSessionProvider: AuthSessionProvider by lazy {
        if (customAuthBackendClient != null) {
            FirebaseAuthSessionProvider(
                sessionReader = {
                    customAuthBackendClient.currentUser?.let { user -> user.uid to user.email }
                },
                sessionTracker = sessionTracker
            )
        } else {
            FirebaseAuthSessionProvider(auth = firebaseAuth, sessionTracker = sessionTracker)
        }
    }

    private val authSdkCoordinatorLazy = lazy {
        val client = customAuthBackendClient ?: FirebaseAuthBackendClient(firebaseAuth)
        AuthSdkOperationCoordinator(
            authClient = client,
            sessionTracker = sessionTracker
        )
    }

    internal val authSdkCoordinator: AuthSdkOperationCoordinator by authSdkCoordinatorLazy

    internal val authRemoteDataSource: AuthRemoteDataSource by lazy {
        if (customAuthBackendClient != null && customProfileServerSource != null) {
            AuthRemoteDataSource(
                profileSource = customProfileServerSource,
                sessionTracker = sessionTracker,
                coordinator = authSdkCoordinator
            )
        } else {
            AuthRemoteDataSource(
                auth = firebaseAuth,
                db = firestore,
                sessionTracker = sessionTracker,
                coordinator = authSdkCoordinator
            )
        }
    }

    private val userRemoteDataSource: UserDirectoryRemoteSource by lazy {
        customUserRemoteDataSource ?: UserRemoteDataSource(firestore)
    }

    private val administrationRemoteDataSource: AdministrationRemoteDataSource by lazy {
        customAdministrationRemoteDataSource ?: AdministrationRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider,
            userRemoteDataSource = userRemoteDataSource
        )
    }

    private val schoolRemoteDataSource: SchoolRemoteDataSource by lazy {
        customSchoolRemoteDataSource ?: SchoolRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider,
            userRemoteDataSource = userRemoteDataSource
        )
    }

    private val monthlyPlanRemoteDataSource: MonthlyPlanRemoteDataSource by lazy {
        customMonthlyPlanRemoteDataSource ?: MonthlyPlanRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider
        )
    }

    private val planAssignmentRemoteDataSource: PlanAssignmentRemoteDataSource by lazy {
        customPlanAssignmentRemoteDataSource ?: PlanAssignmentRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider,
            administrationRemoteDataSource = administrationRemoteDataSource
        )
    }

    private val planHistoryRemoteDataSource: PlanHistoryRemoteDataSource by lazy {
        customPlanHistoryRemoteDataSource ?: PlanHistoryRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider
        )
    }

    private val visitRemoteDataSource: VisitRemoteDataSource by lazy {
        customVisitRemoteDataSource ?: VisitRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider,
            userRemoteDataSource = userRemoteDataSource
        )
    }

    private val visitApprovalRemoteDataSource: VisitApprovalRemoteDataSource by lazy {
        customVisitApprovalRemoteDataSource ?: VisitApprovalRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider,
            userRemoteDataSource = userRemoteDataSource
        )
    }

    private val exceptionRequestRemoteDataSource: ExceptionRequestRemoteDataSource by lazy {
        customExceptionRequestRemoteDataSource ?: ExceptionRequestRemoteDataSource(
            firestore = firestore,
            authSessionProvider = authSessionProvider
        )
    }

    private val trustedServerTimeProvider: TrustedServerTimeProvider by lazy {
        customTrustedServerTimeProvider ?: FirestoreServerTimeProvider(
            firestore = firestore,
            authSessionProvider = authSessionProvider
        )
    }

    val deviceLocationProvider: DeviceLocationProvider by lazy {
        customDeviceLocationProvider ?: FusedDeviceLocationProvider(appContext)
    }

    private val visitSyncWorkEnqueuer: VisitSyncWorkEnqueuer by lazy {
        customVisitSyncWorkEnqueuer ?: VisitSyncScheduler(
            context = appContext,
            trustedServerTimeProvider = trustedServerTimeProvider
        )
    }

    private val userRepository: UserRepository by lazy {
        UserRepositoryImpl(
            userDao = database.userDao(),
            authSessionProvider = authSessionProvider,
            userRemoteDataSource = userRemoteDataSource
        )
    }

    val authRepository: AuthRepository by lazy {
        AuthRepositoryImpl(
            remoteDataSource = authRemoteDataSource,
            userRepository = userRepository,
            authPreferences = authPreferences
        )
    }

    internal val visitSyncEngine: VisitSyncEngine by lazy {
        VisitSyncEngine(
            supervisionDao = database.supervisionDao(),
            authRepository = authRepository,
            authSessionProvider = authSessionProvider,
            visitRemoteDataSource = visitRemoteDataSource,
            trustedServerTimeProvider = trustedServerTimeProvider
        )
    }

    val supervisionRepository: SupervisionRepository by lazy {
        SupervisionRepositoryImpl(
            supervisionDao = database.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = authSessionProvider,
            administrationRemoteDataSource = administrationRemoteDataSource,
            schoolRemoteDataSource = schoolRemoteDataSource,
            visitRemoteDataSource = visitRemoteDataSource,
            visitSyncEngine = visitSyncEngine,
            visitSyncWorkEnqueuer = visitSyncWorkEnqueuer,
            visitApprovalRemoteDataSource = visitApprovalRemoteDataSource,
            planAssignmentDao = database.planAssignmentDao()
        )
    }

    val monthlyPlanRepository: MonthlyPlanRepository by lazy {
        MonthlyPlanRepositoryImpl(
            monthlyPlanDao = database.monthlyPlanDao(),
            userDao = database.userDao(),
            authSessionProvider = authSessionProvider,
            monthlyPlanRemoteDataSource = monthlyPlanRemoteDataSource,
            userRemoteDataSource = userRemoteDataSource,
            planAssignmentDao = database.planAssignmentDao()
        )
    }

    val planAssignmentRepository: PlanAssignmentRepository by lazy {
        PlanAssignmentRepositoryImpl(
            planAssignmentDao = database.planAssignmentDao(),
            userDao = database.userDao(),
            authSessionProvider = authSessionProvider,
            planAssignmentRemoteDataSource = planAssignmentRemoteDataSource,
            userRemoteDataSource = userRemoteDataSource
        )
    }

    val planHistoryRepository: PlanHistoryRepository by lazy {
        PlanHistoryRepositoryImpl(
            planHistoryDao = database.planHistoryDao(),
            userDao = database.userDao(),
            authSessionProvider = authSessionProvider,
            planHistoryRemoteDataSource = planHistoryRemoteDataSource,
            userRemoteDataSource = userRemoteDataSource
        )
    }

    val exceptionRequestRepository: ExceptionRequestRepository by lazy {
        ExceptionRequestRepositoryImpl(
            remoteDataSource = exceptionRequestRemoteDataSource,
            authSessionProvider = authSessionProvider
        )
    }

    val loginUseCase: LoginUseCase by lazy { LoginUseCase(authRepository) }
    val verifySessionUseCase: VerifySessionUseCase by lazy { VerifySessionUseCase(authRepository) }
    val signOutUseCase: SignOutUseCase by lazy { SignOutUseCase(authRepository) }
    val getAdministrationsUseCase: GetAdministrationsUseCase by lazy { GetAdministrationsUseCase(supervisionRepository) }
    val refreshAdministrationsUseCase: RefreshAdministrationsUseCase by lazy { RefreshAdministrationsUseCase(supervisionRepository) }
    val saveAdministrationUseCase: SaveAdministrationUseCase by lazy { SaveAdministrationUseCase(supervisionRepository) }
    val getSchoolsUseCase: GetSchoolsUseCase by lazy { GetSchoolsUseCase(supervisionRepository) }
    val refreshSchoolsUseCase: RefreshSchoolsUseCase by lazy { RefreshSchoolsUseCase(supervisionRepository) }
    val saveSchoolUseCase: SaveSchoolUseCase by lazy { SaveSchoolUseCase(supervisionRepository) }
    val getUsersUseCase: GetUsersUseCase by lazy { GetUsersUseCase(userRepository) }
    val refreshUsersUseCase: RefreshUsersUseCase by lazy { RefreshUsersUseCase(userRepository) }

    val observeMonthlyPlansUseCase: ObserveMonthlyPlansUseCase by lazy {
        ObserveMonthlyPlansUseCase(monthlyPlanRepository)
    }
    val observeMonthlyPlanByIdUseCase: ObserveMonthlyPlanByIdUseCase by lazy {
        ObserveMonthlyPlanByIdUseCase(monthlyPlanRepository)
    }
    val refreshMonthlyPlansUseCase: RefreshMonthlyPlansUseCase by lazy {
        RefreshMonthlyPlansUseCase(monthlyPlanRepository)
    }
    val fetchMonthlyPlanDetailsUseCase: FetchMonthlyPlanDetailsUseCase by lazy {
        FetchMonthlyPlanDetailsUseCase(monthlyPlanRepository)
    }
    val createMonthlyPlanUseCase: CreateMonthlyPlanUseCase by lazy {
        CreateMonthlyPlanUseCase(monthlyPlanRepository)
    }
    val createZonePlanWithAssignmentsUseCase: CreateZonePlanWithAssignmentsUseCase by lazy {
        CreateZonePlanWithAssignmentsUseCase(monthlyPlanRepository)
    }
    val updateMonthlyPlanUseCase: UpdateMonthlyPlanUseCase by lazy {
        UpdateMonthlyPlanUseCase(monthlyPlanRepository)
    }
    val changeMonthlyPlanStatusUseCase: ChangeMonthlyPlanStatusUseCase by lazy {
        ChangeMonthlyPlanStatusUseCase(monthlyPlanRepository)
    }
    val observePlanAssignmentsUseCase: ObservePlanAssignmentsUseCase by lazy {
        ObservePlanAssignmentsUseCase(planAssignmentRepository)
    }
    val refreshPlanAssignmentsUseCase: RefreshPlanAssignmentsUseCase by lazy {
        RefreshPlanAssignmentsUseCase(planAssignmentRepository)
    }
    val fetchPlanAssignmentsForPlanUseCase: FetchPlanAssignmentsForPlanUseCase by lazy {
        FetchPlanAssignmentsForPlanUseCase(planAssignmentRepository)
    }
    val createPlanAssignmentUseCase: CreatePlanAssignmentUseCase by lazy {
        CreatePlanAssignmentUseCase(planAssignmentRepository)
    }
    val updatePlanAssignmentUseCase: UpdatePlanAssignmentUseCase by lazy {
        UpdatePlanAssignmentUseCase(planAssignmentRepository)
    }
    val observePlanHistoryUseCase: ObservePlanHistoryUseCase by lazy {
        ObservePlanHistoryUseCase(planHistoryRepository)
    }
    val refreshPlanHistoryUseCase: RefreshPlanHistoryUseCase by lazy {
        RefreshPlanHistoryUseCase(planHistoryRepository)
    }

    val secondarySupervisorAuthProvisioner: SecondarySupervisorAuthProvisioner by lazy {
        customSecondarySupervisorAuthProvisioner ?: DefaultSecondarySupervisorAuthProvisioner(
            apiKey = appContext.getString(R.string.google_api_key),
            firestore = firestore,
            userDao = database.userDao(),
            primaryAdminUidProvider = { firebaseAuth.currentUser?.uid }
        )
    }

    val createSupervisorUseCase: CreateSupervisorUseCase by lazy {
        CreateSupervisorUseCase(secondarySupervisorAuthProvisioner)
    }

    val saveVisitUseCase: SaveVisitUseCase by lazy {
        SaveVisitUseCase(supervisionRepository)
    }

    val refreshVisitsUseCase: RefreshVisitsUseCase by lazy {
        RefreshVisitsUseCase(supervisionRepository)
    }

    val observeVisitApprovalsUseCase: ObserveVisitApprovalsUseCase by lazy {
        ObserveVisitApprovalsUseCase(supervisionRepository)
    }

    val submitVisitDecisionUseCase: SubmitVisitDecisionUseCase by lazy {
        SubmitVisitDecisionUseCase(supervisionRepository)
    }

    val syncPendingVisitsUseCase: SyncPendingVisitsUseCase by lazy {
        SyncPendingVisitsUseCase(supervisionRepository)
    }

    val submitExceptionRequestUseCase: SubmitExceptionRequestUseCase by lazy {
        SubmitExceptionRequestUseCase(exceptionRequestRepository)
    }

    fun dispose() {
        if (authSdkCoordinatorLazy.isInitialized()) {
            authSdkCoordinator.dispose()
        }
        if (sessionTrackerLazy.isInitialized()) {
            sessionTracker.dispose()
        }
    }
}
