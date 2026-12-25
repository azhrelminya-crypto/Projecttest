package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.VisitEntity
import com.example.data.remote.FirestoreServerTimeProvider
import com.example.data.remote.RawVisitDocument
import com.example.data.remote.ServerTimeProbeGateway
import com.example.data.remote.ServerTimeProbeSnapshot
import com.example.data.remote.TrustedServerTimeProvider
import com.example.data.remote.TrustedServerTimeResult
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.VisitFirestoreGateway
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.remote.VisitSyncEngine
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.data.remote.RawVisitApprovalDocument
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.AdministrationFirestoreGateway
import com.example.data.remote.RawAdministrationDocument
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.RemoteUserSnapshotData
import com.example.security.VisitValidator
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.google.firebase.Timestamp
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisitSyncEngineAndRemoteTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var userRepo: UserRepositoryImpl
    private var currentSession: AuthenticatedAuthSession? = null
    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userRepo = UserRepositoryImpl(db.userDao())
    }

    @After
    fun tearDown() {
        db.close()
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
        fullName = "اسم $employeeId",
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
        visitId: String,
        administrationId: String,
        employeeId: String,
        uid: String,
        createdAtMillis: Long = now - 10_000L
    ) = RawVisitDocument(
        documentId = visitId,
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = "موجه $employeeId",
        administrationId = administrationId,
        schoolId = "school_${administrationId}_1",
        schoolName = "مدرسة $administrationId",
        planId = "plan_${administrationId}_1",
        assignmentId = "assign_${administrationId}_1",
        visitDate = createdAtMillis,
        latitude = 30.0444,
        longitude = 31.2357,
        gpsAccuracyMeters = 8.5f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
        notes = "ملاحظة اختبار",
        status = VisitStatus.SUBMITTED,
        isExempted = false,
        createdAtMillis = createdAtMillis
    )

    private fun makeVisitEntity(
        visitId: String,
        uid: String = "uid_sup_a",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        createdAt: Long = now - 5_000L,
        syncStatus: String = VisitSyncStatus.PENDING
    ) = VisitEntity(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = "موجه أ",
        administrationId = administrationId,
        schoolId = "school_a1",
        schoolName = "مدرسة النصر",
        planId = "plan_a1",
        assignmentId = "assign_a1",
        visitDate = createdAt,
        latitude = 30.1234,
        longitude = 31.4321,
        gpsAccuracyMeters = 10f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
        notes = "زيارة محلية",
        status = VisitStatus.SUBMITTED,
        isExempted = false,
        createdAt = createdAt,
        syncStatus = syncStatus
    )

    private fun fakeAuthRepo(outcome: AuthOutcome?): AuthRepository = object : AuthRepository {
        var verifyCalls = 0
        override suspend fun login(employeeId: String, password: String, rememberEmployeeId: Boolean, keepSignedIn: Boolean): AuthOutcome =
            throw UnsupportedOperationException()
        override suspend fun restorePersistentSession(): AuthOutcome? = null
        override suspend fun verifyActiveSession(): AuthOutcome? {
            verifyCalls++
            return outcome
        }
        override suspend fun signOut(): SignOutResult = SignOutResult.Completed
        override fun getRememberedEmployeeId(): String = ""
        override fun isRememberEmployeeIdEnabled(): Boolean = false
        override fun isKeepSignedInEnabled(): Boolean = false
    }

    @Test
    fun `VisitRemoteDataSource enforces role scopes for general admin, manager, and supervisor`() = runBlocking {
        val adminUser = makeUser("uid_ga", "ga001", UserRole.GENERAL_ADMIN, "ALL")
        val mgrUser = makeUser("uid_mgr", "mgra001", UserRole.ADMINISTRATION_MANAGER, "admin_a")
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")

        val allRemoteDocs = listOf(
            makeRawVisit("vis_a1", "admin_a", "supa001", "uid_sup_a"),
            makeRawVisit("vis_a2", "admin_a", "supa002", "uid_sup_a2"),
            makeRawVisit("vis_b1", "admin_b", "supb001", "uid_sup_b")
        )

        var activeProfile = adminUser
        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> {
                    return allRemoteDocs.filter { doc ->
                        (administrationId == null || doc.administrationId == administrationId) &&
                            (supervisorEmployeeId == null || doc.employeeId == supervisorEmployeeId)
                    }
                }
                override suspend fun getVisit(visitId: String): RawVisitDocument? = allRemoteDocs.firstOrNull { it.visitId == visitId }
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = AuthSessionProvider { currentSession },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(activeProfile))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        // General Admin sees all administrations
        currentSession = AuthenticatedAuthSession(adminUser.uid, adminUser.internalEmail, 1L)
        activeProfile = adminUser
        val gaVisits = remoteSource.fetchVisits().getOrThrow()
        assertEquals(3, gaVisits.size)

        // Administration Manager sees only own administration and cannot filter cross-admin
        currentSession = AuthenticatedAuthSession(mgrUser.uid, mgrUser.internalEmail, 2L)
        activeProfile = mgrUser
        val mgrVisits = remoteSource.fetchVisits().getOrThrow()
        assertEquals(listOf("vis_a1", "vis_a2"), mgrVisits.map { it.visitId })
        assertTrue(remoteSource.fetchVisits("admin_b").isFailure)

        // Supervisor sees only own visits
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 3L)
        activeProfile = supUser
        val supVisits = remoteSource.fetchVisits().getOrThrow()
        assertEquals(listOf("vis_a1"), supVisits.map { it.visitId })
    }

    @Test
    fun `refreshVisits uses conflict-safe merge preserving local PENDING visits and immutable createdAt`() = runBlocking {
        val gaUser = makeUser("uid_ga", "ga001", UserRole.GENERAL_ADMIN, "ALL")
        currentSession = AuthenticatedAuthSession(gaUser.uid, gaUser.internalEmail, 1L)

        // Existing local PENDING visit with specific original createdAt
        val originalLocalCreatedAt = now - 50_000L
        val localPending = makeVisitEntity(
            visitId = "vis_conflict",
            createdAt = originalLocalCreatedAt,
            syncStatus = VisitSyncStatus.PENDING
        )
        db.supervisionDao().insertVisit(localPending)

        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = listOf(
                    // Same visitId as local PENDING, different createdAt -> MUST NOT overwrite!
                    makeRawVisit("vis_conflict", "admin_a", "supa001", "uid_sup_a", createdAtMillis = now + 999L),
                    // Brand new remote visit -> SHOULD merge as SYNCED
                    makeRawVisit("vis_remote_new", "admin_b", "supb001", "uid_sup_b", createdAtMillis = now - 10_000L)
                )
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String? = null
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = AuthSessionProvider { currentSession },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(gaUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        val repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource
        )

        val refreshResult = repo.refreshVisits()
        assertTrue(refreshResult.isSuccess)

        val allVisits = db.supervisionDao().getAllVisits().first()
        assertEquals(2, allVisits.size)

        val preservedLocal = allVisits.first { it.visitId == "vis_conflict" }
        assertEquals(VisitSyncStatus.PENDING, preservedLocal.syncStatus)
        assertEquals(originalLocalCreatedAt, preservedLocal.createdAt)
        assertEquals("زيارة محلية", preservedLocal.notes)

        val mergedRemote = allVisits.first { it.visitId == "vis_remote_new" }
        assertEquals(VisitSyncStatus.SYNCED, mergedRemote.syncStatus)
    }

    @Test
    fun `Option 1C defers upload, never calls createVisit, preserves original createdAt, and keeps visit PENDING`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 10L)

        val originalCreatedAt = now - 20_000L
        db.supervisionDao().insertVisit(
            makeVisitEntity("vis_opt1c", createdAt = originalCreatedAt, syncStatus = VisitSyncStatus.PENDING)
        )

        var createCalled = false
        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createCalled = true
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession },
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
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource
            // default DeferredUnverifiedServerTimeProvider (Option 1C)
        )

        assertFalse(engine.isTrustedServerTimeSupported())
        val summary = engine.syncPendingVisits().getOrThrow()

        assertFalse(createCalled)
        assertFalse(summary.isTrustedServerTimeAvailable)
        assertEquals(1, summary.deferredUnverifiedServerTime)
        assertEquals(0, summary.uploadedCount)

        val stored = db.supervisionDao().getVisitById("vis_opt1c")!!
        assertEquals(VisitSyncStatus.PENDING, stored.syncStatus)
        assertEquals(originalCreatedAt, stored.createdAt)
    }

    @Test
    fun `disabled account or OfflineCached blocks sync and preserves local PENDING visit`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a", isActive = false)
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        db.supervisionDao().insertVisit(makeVisitEntity("vis_blocked", syncStatus = VisitSyncStatus.PENDING))

        var createCalled = false
        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createCalled = true
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession }
        )

        val engineWithOfflineAuth = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(AuthOutcome.Success(supUser.copy(isActive = true), AuthVerificationState.OfflineCached)),
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        val offlineSummary = engineWithOfflineAuth.syncPendingVisits().getOrThrow()
        assertTrue(offlineSummary.authBlocked)
        assertFalse(createCalled)
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getVisitById("vis_blocked")!!.syncStatus)

        val engineWithInactiveAuth = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(AuthOutcome.Failure(AuthFailureReason.ACCOUNT_INACTIVE, "الحساب معطل")),
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        val inactiveSummary = engineWithInactiveAuth.syncPendingVisits().getOrThrow()
        assertTrue(inactiveSummary.authBlocked)
        assertFalse(createCalled)
    }

    @Test
    fun `when server time is ahead or behind createdAt, clock-skew visit stays PENDING without mutating createdAt until eligible`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 10L)

        // Device clock slightly ahead of trusted server time `now`
        val futureCreatedAt = now + 60_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_skew", createdAt = futureCreatedAt, syncStatus = VisitSyncStatus.PENDING))

        var currentTrustedServerTime = now
        val createdIds = mutableListOf<String>()
        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createdIds += visitId
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession },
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
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = currentTrustedServerTime
            }
        )

        // Pass 1: createdAt > serverTime -> deferred without mutating createdAt
        val pass1 = engine.syncPendingVisits().getOrThrow()
        assertEquals(1, pass1.deferredClockSkew)
        assertEquals(0, pass1.uploadedCount)
        assertTrue(createdIds.isEmpty())
        val afterPass1 = db.supervisionDao().getVisitById("vis_skew")!!
        assertEquals(VisitSyncStatus.PENDING, afterPass1.syncStatus)
        assertEquals(futureCreatedAt, afterPass1.createdAt)

        // Pass 2: serverTime catches up -> eligible & uploaded
        currentTrustedServerTime = futureCreatedAt + 1_000L
        val pass2 = engine.syncPendingVisits().getOrThrow()
        assertEquals(0, pass2.deferredClockSkew)
        assertEquals(1, pass2.uploadedCount)
        assertEquals(listOf("vis_skew"), createdIds)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_skew")!!.syncStatus)
    }

    @Test
    fun `already existing matching visit on server is treated as idempotent SYNCED`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 10L)
        val visitCreatedAt = now - 10_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_idem", createdAt = visitCreatedAt, syncStatus = VisitSyncStatus.PENDING))

        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument =
                    makeRawVisit(visitId, "admin_a", "supa001", "uid_sup_a", createdAtMillis = visitCreatedAt)
                        .copy(
                            assignmentId = "assign_a1",
                            supervisorName = "موجه أ",
                            schoolId = "school_a1",
                            schoolName = "مدرسة النصر",
                            planId = "plan_a1",
                            visitDate = visitCreatedAt,
                            latitude = 30.1234,
                            longitude = 31.4321,
                            gpsAccuracyMeters = 10f,
                            googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
                            notes = "زيارة محلية"
                        )
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): com.example.data.remote.RawAssignmentRelations =
                    com.example.data.remote.RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): com.example.data.remote.RawAssignmentVisitLockDocument =
                    com.example.data.remote.RawAssignmentVisitLockDocument(assignmentId, "vis_idem", "admin_a", "supa001", "school_a1", true)
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw FirebaseFirestoreException("Already exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession },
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
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        val result = engine.syncPendingVisits().getOrThrow()
        assertEquals(1, result.uploadedCount)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_idem")!!.syncStatus)
    }

    @Test
    fun `FirestoreServerTimeProvider supports repeated probes, validates Source_SERVER metadata, and rejects invalid or cached timestamps`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)

        var writeCount = 0
        var readCount = 0
        var nextSnapshot = ServerTimeProbeSnapshot(
            exists = true,
            employeeId = supUser.employeeId,
            uid = supUser.uid,
            probedAtMillis = now,
            isFromCache = false,
            hasPendingWrites = false
        )

        val provider = FirestoreServerTimeProvider(
            gateway = object : ServerTimeProbeGateway {
                override suspend fun writeProbe(employeeId: String, uid: String) {
                    assertEquals(supUser.employeeId, employeeId)
                    assertEquals(supUser.uid, uid)
                    writeCount++
                }
                override suspend fun readProbeFromServer(employeeId: String): ServerTimeProbeSnapshot {
                    readCount++
                    return nextSnapshot
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession }
        )

        assertTrue(provider.isSupported())
        // First probe
        assertEquals(TrustedServerTimeResult.Verified(now), provider.acquireTrustedServerTime())
        // Repeated probe updates & reads fresh server timestamp
        nextSnapshot = nextSnapshot.copy(probedAtMillis = now + 5_000L)
        assertEquals(TrustedServerTimeResult.Verified(now + 5_000L), provider.acquireTrustedServerTime())
        assertEquals(2, writeCount)
        assertEquals(2, readCount)

        // Cached or pending-writes snapshot must be rejected
        nextSnapshot = nextSnapshot.copy(isFromCache = true)
        assertTrue(provider.acquireTrustedServerTime() is TrustedServerTimeResult.InvalidTimestamp)
        nextSnapshot = nextSnapshot.copy(isFromCache = false, hasPendingWrites = true)
        assertTrue(provider.acquireTrustedServerTime() is TrustedServerTimeResult.InvalidTimestamp)

        // Missing or implausible timestamp must be rejected
        nextSnapshot = nextSnapshot.copy(hasPendingWrites = false, probedAtMillis = null)
        assertTrue(provider.acquireTrustedServerTime() is TrustedServerTimeResult.InvalidTimestamp)
        nextSnapshot = nextSnapshot.copy(probedAtMillis = 1_000L)
        assertTrue(provider.acquireTrustedServerTime() is TrustedServerTimeResult.InvalidTimestamp)

        // Cross-user mismatch in snapshot must be rejected as auth/permission error
        nextSnapshot = nextSnapshot.copy(probedAtMillis = now, uid = "other_uid")
        assertTrue(provider.acquireTrustedServerTime() is TrustedServerTimeResult.AuthOrPermissionDenied)
    }

    @Test
    fun `VisitSyncEngine probes once per batch for multiple pending visits and preserves original createdAt and visitIds`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 10L)

        val createdAt1 = now - 120_000L
        val createdAt2 = now - 60_000L
        val createdAt3 = now - 15_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_batch_1", createdAt = createdAt1))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_batch_2", createdAt = createdAt2))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_batch_3", createdAt = createdAt3))

        var probeWrites = 0
        var probeReads = 0
        val provider = FirestoreServerTimeProvider(
            gateway = object : ServerTimeProbeGateway {
                override suspend fun writeProbe(employeeId: String, uid: String) {
                    probeWrites++
                }
                override suspend fun readProbeFromServer(employeeId: String): ServerTimeProbeSnapshot {
                    probeReads++
                    return ServerTimeProbeSnapshot(
                        exists = true,
                        employeeId = employeeId,
                        uid = supUser.uid,
                        probedAtMillis = now,
                        isFromCache = false,
                        hasPendingWrites = false
                    )
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession }
        )

        val uploadedPayloads = linkedMapOf<String, Map<String, Any>>()
        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    uploadedPayloads[visitId] = data
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession },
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
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = provider
        )

        val summary = engine.syncPendingVisits().getOrThrow()
        assertEquals(1, probeWrites)
        assertEquals(1, probeReads)
        assertEquals(3, summary.uploadedCount)
        assertEquals(listOf("vis_batch_1", "vis_batch_2", "vis_batch_3"), uploadedPayloads.keys.toList())
        assertEquals(Timestamp(Date(createdAt1)), uploadedPayloads["vis_batch_1"]?.get("createdAt"))
        assertEquals(Timestamp(Date(createdAt2)), uploadedPayloads["vis_batch_2"]?.get("createdAt"))
        assertEquals(Timestamp(Date(createdAt3)), uploadedPayloads["vis_batch_3"]?.get("createdAt"))
        assertTrue(db.supervisionDao().getPendingVisitsForSync().isEmpty())
    }

    @Test
    fun `offline probe failure or permission denied probe keeps local visits PENDING without fabricating time`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 10L)

        val originalCreatedAt = now - 30_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_probe_fail", createdAt = originalCreatedAt))

        var probeError: Throwable = FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE)
        val provider = FirestoreServerTimeProvider(
            gateway = object : ServerTimeProbeGateway {
                override suspend fun writeProbe(employeeId: String, uid: String) {
                    throw probeError
                }
                override suspend fun readProbeFromServer(employeeId: String): ServerTimeProbeSnapshot {
                    throw AssertionError("Read should not run when write fails")
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession }
        )

        var createVisitCalls = 0
        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createVisitCalls++
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession }
        )

        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(AuthOutcome.Success(supUser, proof)),
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = provider
        )

        val offlineProbeSummary = engine.syncPendingVisits().getOrThrow()
        assertTrue(offlineProbeSummary.isTrustedServerTimeAvailable)
        assertEquals(1, offlineProbeSummary.failedTransient)
        assertEquals(0, offlineProbeSummary.uploadedCount)
        assertFalse(offlineProbeSummary.authBlocked)
        assertEquals(0, createVisitCalls)

        probeError = FirebaseFirestoreException("Denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val deniedProbeSummary = engine.syncPendingVisits().getOrThrow()
        assertTrue(deniedProbeSummary.authBlocked)
        assertEquals(0, deniedProbeSummary.uploadedCount)
        assertEquals(0, createVisitCalls)

        val local = db.supervisionDao().getVisitById("vis_probe_fail")!!
        assertEquals(VisitSyncStatus.PENDING, local.syncStatus)
        assertEquals(originalCreatedAt, local.createdAt)
    }

    @Test
    fun `role change or revoked assignment blocks upload without probing unnecessarily or deleting local visits`() = runBlocking {
        val managerUser = makeUser("uid_mgr", "supa001", UserRole.ADMINISTRATION_MANAGER, "admin_a")
        currentSession = AuthenticatedAuthSession(managerUser.uid, managerUser.internalEmail, 10L)
        val managerProof = AuthVerificationState.ServerVerified(managerUser.uid, managerUser.employeeId, managerUser.internalEmail, 10L)

        db.supervisionDao().insertVisit(makeVisitEntity("vis_role_or_assign", uid = managerUser.uid, createdAt = now - 5_000L))

        var probeCalls = 0
        val provider = object : TrustedServerTimeProvider {
            override fun isSupported(): Boolean = true
            override suspend fun getTrustedServerTimeMillis(): Long {
                probeCalls++
                return now
            }
        }
        var createCalls = 0
        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String? = null
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createCalls++
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        // 1. Role changed from SUPERVISOR -> blocks before probe
        val roleBlockedEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(AuthOutcome.Success(managerUser, managerProof)),
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = provider
        )
        val roleSummary = roleBlockedEngine.syncPendingVisits().getOrThrow()
        assertTrue(roleSummary.authBlocked)
        assertEquals(0, probeCalls)
        assertEquals(0, createCalls)
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getVisitById("vis_role_or_assign")!!.syncStatus)

        // 2. Active supervisor whose assignment was revoked/missing (null status) -> blocks upload without deleting local visit
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 11L)
        val supProof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 11L)
        db.supervisionDao().insertVisit(makeVisitEntity("vis_revoked_asg", uid = supUser.uid, createdAt = now - 5_000L))

        val revokedAsgEngine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(AuthOutcome.Success(supUser, supProof)),
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = provider
        )
        val revokedSummary = revokedAsgEngine.syncPendingVisits().getOrThrow()
        assertEquals(0, revokedSummary.uploadedCount)
        assertEquals(0, createCalls)
        assertTrue(db.supervisionDao().getVisitById("vis_revoked_asg") != null)
    }

    @Test
    fun `partial batch failure and interrupted upload recover cleanly on next sync without duplicates`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 10L)

        val t1 = now - 40_000L
        val t2 = now - 30_000L
        val t3 = now - 20_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_part_1", createdAt = t1))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_part_2", createdAt = t2))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_part_3", createdAt = t3))

        val serverVisits = linkedMapOf<String, RawVisitDocument>()
        var interruptedVisit2Once = false
        var failVisit3Once = true

        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> =
                    serverVisits.values.toList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = serverVisits[visitId]
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): com.example.data.remote.RawAssignmentRelations =
                    com.example.data.remote.RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): com.example.data.remote.RawAssignmentVisitLockDocument =
                    com.example.data.remote.RawAssignmentVisitLockDocument(assignmentId, "vis_part_2", "admin_a", "supa001", "school_a1", true)
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    when (visitId) {
                        "vis_part_2" -> if (!interruptedVisit2Once) {
                            interruptedVisit2Once = true
                            // Simulate server write committed, then client ACK failed transiently
                            serverVisits[visitId] = makeRawVisit(visitId, "admin_a", "supa001", "uid_sup_a", createdAtMillis = t2)
                                .copy(
                                    assignmentId = "assign_a1",
                                    supervisorName = "موجه أ",
                                    schoolId = "school_a1",
                                    schoolName = "مدرسة النصر",
                                    planId = "plan_a1",
                                    visitDate = t2,
                                    latitude = 30.1234,
                                    longitude = 31.4321,
                                    gpsAccuracyMeters = 10f,
                                    googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
                                    notes = "زيارة محلية"
                                )
                            throw FirebaseFirestoreException("Ack lost", FirebaseFirestoreException.Code.UNAVAILABLE)
                        } else {
                            // Next pass attempts set() -> server rules reject overwrite with PERMISSION_DENIED
                            throw FirebaseFirestoreException("Update denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
                        }
                        "vis_part_3" -> if (failVisit3Once) {
                            failVisit3Once = false
                            throw FirebaseFirestoreException("Offline mid batch", FirebaseFirestoreException.Code.UNAVAILABLE)
                        }
                    }
                    val committedTime = (data["createdAt"] as Timestamp).toDate().time
                    serverVisits[visitId] = makeRawVisit(
                        visitId,
                        "admin_a",
                        "supa001",
                        "uid_sup_a",
                        createdAtMillis = committedTime
                    ).copy(
                        assignmentId = "assign_a1",
                        supervisorName = "موجه أ",
                        schoolId = "school_a1",
                        schoolName = "مدرسة النصر",
                        planId = "plan_a1",
                        visitDate = committedTime,
                        latitude = 30.1234,
                        longitude = 31.4321,
                        gpsAccuracyMeters = 10f,
                        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
                        notes = "زيارة محلية"
                    )
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession },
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
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        // Pass 1: visit 1 commits & becomes SYNCED; visit 2 commits on server but ACK fails; visit 3 fails transiently
        val pass1 = engine.syncPendingVisits().getOrThrow()
        assertEquals(1, pass1.uploadedCount)
        assertEquals(2, pass1.failedTransient)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_part_1")!!.syncStatus)
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getVisitById("vis_part_2")!!.syncStatus)
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getVisitById("vis_part_3")!!.syncStatus)

        // Pass 2: visit 1 skipped; visit 2 verified idempotently via server doc; visit 3 uploaded
        val pass2 = engine.syncPendingVisits().getOrThrow()
        assertEquals(2, pass2.totalPending)
        assertEquals(2, pass2.uploadedCount)
        assertEquals(0, pass2.failedTransient)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_part_2")!!.syncStatus)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_part_3")!!.syncStatus)
        assertEquals(t2, serverVisits["vis_part_2"]?.createdAtMillis)
        assertEquals(t3, serverVisits["vis_part_3"]?.createdAtMillis)
    }

    @Test
    fun `offline visit cannot bypass server assignment lock on reconnection and is not retried as transient error`() = runBlocking {
        val supUser = makeUser("uid_sup_a", "supa001", UserRole.SUPERVISOR, "admin_a")
        currentSession = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val proof = AuthVerificationState.ServerVerified(supUser.uid, supUser.employeeId, supUser.internalEmail, 10L)

        // Device B saved an offline visit for assign_a1 while Device A already owns the server lock via vis_remote_owner
        db.supervisionDao().insertVisit(makeVisitEntity("vis_offline_dup", createdAt = now - 10_000L, syncStatus = VisitSyncStatus.PENDING))

        val remoteOwnerVisit = makeRawVisit(
            visitId = "vis_remote_owner",
            administrationId = "admin_a",
            employeeId = "supa001",
            uid = "uid_sup_a",
            createdAtMillis = now - 20_000L
        ).copy(assignmentId = "assign_a1")

        var remoteLock = com.example.data.remote.RawAssignmentVisitLockDocument(
            assignmentId = "assign_a1",
            visitId = "vis_remote_owner",
            administrationId = "admin_a",
            supervisorId = "supa001",
            schoolId = "school_a1",
            active = true
        )
        var remoteOwnerApproval: com.example.data.remote.RawVisitApprovalDocument? = null
        var createCalls = 0

        val remoteSource = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> =
                    listOf(remoteOwnerVisit)

                override suspend fun queryVisitApprovals(administrationId: String?, supervisorEmployeeId: String?): List<com.example.data.remote.RawVisitApprovalDocument> =
                    listOfNotNull(remoteOwnerApproval)

                override suspend fun getVisit(visitId: String): RawVisitDocument? =
                    if (visitId == "vis_remote_owner") remoteOwnerVisit else null

                override suspend fun getVisitApproval(visitId: String): com.example.data.remote.RawVisitApprovalDocument? =
                    if (visitId == "vis_remote_owner") remoteOwnerApproval else null

                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING

                override suspend fun getAssignmentVisitLock(assignmentId: String): com.example.data.remote.RawAssignmentVisitLockDocument? =
                    if (assignmentId == "assign_a1") remoteLock else null

                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createCalls++
                    // Simulate Firestore rejecting duplicate lock claim via rules (PERMISSION_DENIED)
                    throw FirebaseFirestoreException("Lock held by vis_remote_owner", FirebaseFirestoreException.Code.PERMISSION_DENIED)
                }
            },
            authSessionProvider = AuthSessionProvider { currentSession },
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
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        // Sync pass 1: blocked as permanent duplicate conflict, NOT transient failure
        val summary = engine.syncPendingVisits().getOrThrow()
        assertEquals(0, summary.uploadedCount)
        assertEquals(1, summary.failedPermanent)
        assertEquals(0, summary.failedTransient)
        assertFalse(summary.authBlocked)
        assertTrue(summary.statusMessage.contains("vis_remote_owner"))

        // Remote owning visit was pulled into Room; offline dup marked DUPLICATE_CONFLICT and excluded from pending queue
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_remote_owner")!!.syncStatus)
        assertEquals(VisitSyncStatus.DUPLICATE_CONFLICT, db.supervisionDao().getVisitById("vis_offline_dup")!!.syncStatus)
        assertTrue(db.supervisionDao().getPendingVisitsForSync().isEmpty())

        // Subsequent sync pass does NOT repeatedly retry the duplicate conflict
        val summary2 = engine.syncPendingVisits().getOrThrow()
        assertEquals(0, summary2.totalPending)
        assertEquals(1, createCalls)

        // While remote owner is NOT rejected, assignment remains blocked locally
        assertEquals("vis_remote_owner", db.supervisionDao().getActiveVisitForAssignment("assign_a1")?.visitId)

        // When manager officially REJECTS remote owner visit and refreshVisits syncs approvals into Room -> assignment unlocks!
        remoteOwnerApproval = com.example.data.remote.RawVisitApprovalDocument(
            documentId = "vis_remote_owner",
            visitId = "vis_remote_owner",
            assignmentId = "assign_a1",
            planId = "plan_a1",
            schoolId = "school_a1",
            supervisorId = "supa001",
            administrationId = "admin_a",
            decision = "REJECTED",
            notes = "مرفوضة رسميًا",
            approvedBy = "mgradm1",
            approvedByUid = "uid_mgr",
            approvedByRole = "ADMINISTRATION_MANAGER",
            createdAtMillis = now + 5_000L
        )
        remoteLock = remoteLock.copy(active = false)

        val repo = com.example.data.repository.SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = com.example.data.repository.UserRepositoryImpl(db.userDao()),
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = remoteSource,
            visitSyncEngine = engine
        )
        assertTrue(repo.refreshVisits("admin_a").isSuccess)
        assertEquals("REJECTED", db.supervisionDao().getVisitApprovalByVisitId("vis_remote_owner")?.decision)
        assertEquals(null, db.supervisionDao().getActiveVisitForAssignment("assign_a1"))
    }

    @Test
    fun `GENERAL_SUPERVISOR multi-admin fetch and partial persistence regression tests A through H`() = runBlocking {
        val gsupUser = makeUser("uid_gsup", "gsup001", UserRole.GENERAL_SUPERVISOR, OrgConstants.MINYA_AZHARI_ZONE_ID)
        currentSession = AuthenticatedAuthSession(gsupUser.uid, gsupUser.internalEmail, 1L)

        val queryParamsList = mutableListOf<Pair<String?, String?>>()

        val remoteVisits = listOf(
            RawVisitDocument(
                documentId = "vis_zv_a1", visitId = "vis_zv_a1", uid = "uid_gsup", employeeId = "gsup001",
                supervisorName = "الموجه العام", administrationId = "admin_a", schoolId = "inst_a1",
                schoolName = "معهد أ", planId = "plan_z", assignmentId = "asg_a", visitDate = now,
                latitude = 28.0, longitude = 30.0, gpsAccuracyMeters = 5.0f, googleMapsUrl = "https://maps.google.com/?q=28,30",
                notes = "", status = "SUBMITTED", isExempted = false, createdAtMillis = now
            ),
            RawVisitDocument(
                documentId = "vis_zv_b1", visitId = "vis_zv_b1", uid = "uid_gsup", employeeId = "gsup001",
                supervisorName = "الموجه العام", administrationId = "admin_b", schoolId = "school_b1",
                schoolName = "معهد ب", planId = "plan_z", assignmentId = "asg_b", visitDate = now,
                latitude = 28.1, longitude = 30.1, gpsAccuracyMeters = 5.0f, googleMapsUrl = "https://maps.google.com/?q=28,30",
                notes = "", status = "SUBMITTED", isExempted = false, createdAtMillis = now
            )
        )

        var failApprovals = false
        val visitGateway = object : VisitFirestoreGateway {
            override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> {
                assertNotNull(administrationId) // 5.B: never issued without administrationId
                queryParamsList.add(administrationId to supervisorEmployeeId)
                return remoteVisits.filter { it.administrationId == administrationId && it.employeeId == supervisorEmployeeId }
            }
            override suspend fun queryVisitApprovals(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitApprovalDocument> {
                assertNotNull(administrationId) // 5.B
                if (failApprovals) throw RuntimeException("Approval network failure")
                return listOf(
                    RawVisitApprovalDocument(
                        documentId = "vis_zv_a1", visitId = "vis_zv_a1", assignmentId = "asg_a",
                        planId = "plan_z", schoolId = "inst_a1", supervisorId = "gsup001",
                        administrationId = "admin_a", decision = "APPROVED", notes = "معتمدة",
                        approvedBy = "mgr001", approvedByUid = "uid_mgr", approvedByRole = "ADMINISTRATION_MANAGER",
                        createdAtMillis = now
                    )
                )
            }
            override suspend fun getVisit(visitId: String): RawVisitDocument? = null
            override suspend fun getAssignmentStatus(assignmentId: String): String? = null
            override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
        }

        val adminRemote = AdministrationRemoteDataSource(
            gateway = object : AdministrationFirestoreGateway {
                override suspend fun listAdministrations(): List<RawAdministrationDocument> = listOf(
                    RawAdministrationDocument("admin_a", "admin_a", "شمال المنيا", "م", "", true),
                    RawAdministrationDocument("admin_b", "admin_b", "جنوب المنيا", "م", "", true),
                    RawAdministrationDocument(OrgConstants.MINYA_AZHARI_ZONE_ID, OrgConstants.MINYA_AZHARI_ZONE_ID, "المنطقة", "م", "", true)
                )
                override suspend fun getAdministration(administrationId: String): RawAdministrationDocument? = null
                override suspend fun createAdministration(administrationId: String, data: Map<String, Any>) {}
                override suspend fun updateAdministration(administrationId: String, data: Map<String, Any>) {}
            },
            authSessionProvider = AuthSessionProvider { currentSession },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(gsupUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        val visitRemote = VisitRemoteDataSource(
            gateway = visitGateway,
            authSessionProvider = AuthSessionProvider { currentSession },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(gsupUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            },
            administrationRemoteDataSource = adminRemote
        )

        val repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = UserRepositoryImpl(db.userDao()),
            authSessionProvider = AuthSessionProvider { currentSession },
            visitRemoteDataSource = visitRemote
        )

        // 5.A & 5.B & 5.E: GENERAL_SUPERVISOR fresh install / empty room downloads visits across admin_a and admin_b without unconstrained queries
        val fetchRes = repo.refreshVisits(null)
        assertTrue(fetchRes.isSuccess)
        assertEquals(2, db.supervisionDao().getAllVisits().first().size)
        assertTrue(queryParamsList.any { it.first == "admin_a" })
        assertTrue(queryParamsList.any { it.first == "admin_b" })
        assertFalse(queryParamsList.any { it.first == null })

        // 5.F: If visit retrieval succeeds but approval retrieval fails -> visits are still persisted, failure returned
        failApprovals = true
        val partialFailRes = repo.refreshVisits(null)
        assertTrue(partialFailRes.isFailure)
        assertEquals(2, db.supervisionDao().getAllVisits().first().size) // visits preserved in Room

        // 5.G: APPROVED approval record is displayed as معتمدة even though visits.status remains SUBMITTED
        val visitA = db.supervisionDao().getVisitById("vis_zv_a1")!!
        assertEquals("SUBMITTED", visitA.status) // visits.status remains SUBMITTED
        val approvalA = db.supervisionDao().getVisitApprovalByVisitId("vis_zv_a1")!!
        assertEquals("APPROVED", approvalA.decision)
    }
}
