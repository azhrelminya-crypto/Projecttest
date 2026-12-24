package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.AuthPreferences
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthBackendUser
import com.example.data.remote.AuthRemoteDataSource
import com.example.data.remote.AuthSessionTracker
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.FirebaseAuthSessionProvider
import com.example.data.remote.UserProfileServerSource
import com.example.data.remote.VisitFirestoreMapper
import com.example.data.remote.VisitMappingResult
import com.example.data.remote.VisitWriteAuthorizationResult
import com.example.data.repository.AuthRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.SaveVisitFailureReason
import com.example.domain.repository.SaveVisitResult
import com.example.domain.repository.UserRepository
import com.example.security.RemoteUserSnapshotData
import com.example.security.VisitValidationError
import com.example.security.VisitValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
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
import java.io.File
import java.lang.reflect.Modifier
import java.nio.file.Files
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AuthSessionConcurrencyHardeningTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var authPrefs: AuthPreferences
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var fakeListenable: FakeAuthStateListenable
    private lateinit var sessionTracker: AuthSessionTracker
    private lateinit var authBackend: ControllableAuthBackendClient
    private lateinit var profileSource: ControllableProfileServerSource
    private lateinit var remoteDataSource: AuthRemoteDataSource
    private lateinit var sessionProvider: FirebaseAuthSessionProvider
    private lateinit var authRepo: AuthRepositoryImpl
    private lateinit var supervisionRepo: SupervisionRepositoryImpl

    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("supervisor_auth_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        authPrefs = AuthPreferences(context)
        userRepo = UserRepositoryImpl(db.userDao())
        fakeListenable = FakeAuthStateListenable()
        sessionTracker = AuthSessionTracker(fakeListenable)
        authBackend = ControllableAuthBackendClient(fakeListenable)
        profileSource = ControllableProfileServerSource()
        remoteDataSource = AuthRemoteDataSource(
            authClient = authBackend,
            profileSource = profileSource,
            sessionTracker = sessionTracker
        )
        sessionProvider = FirebaseAuthSessionProvider(
            sessionReader = {
                authBackend.currentUser?.let { it.uid to it.email }
            },
            sessionTracker = sessionTracker
        )
        authRepo = AuthRepositoryImpl(
            remoteDataSource = remoteDataSource,
            userRepository = userRepo,
            authPreferences = authPrefs
        )
        supervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider
        )
    }

    @After
    fun tearDown() {
        remoteDataSource.dispose()
        authBackend.close()
        sessionTracker.dispose()
        db.close()
    }

    private suspend fun awaitCondition(timeoutMs: Long = 2_000L, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) {
                delay(5L)
            }
        }
    }

    private fun userSnapshot(
        uid: String = "uid_sup_a",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        role: String = "SUPERVISOR",
        isActive: Boolean = true,
        isApproved: Boolean = true,
        internalEmail: String = "emp.$employeeId@system.internal"
    ) = RemoteUserSnapshotData(
        exists = true,
        uid = uid,
        employeeId = employeeId,
        fullName = "موجه $employeeId",
        roleRaw = role,
        administrationId = administrationId,
        specialization = "رياضيات",
        phone = "01000000001",
        internalEmail = internalEmail,
        isActive = isActive,
        isApproved = isApproved,
        rawCreatedAt = Timestamp(Date(now - 86_400_000L)),
        rawUpdatedAt = null
    )

    private fun makeVisit(
        visitId: String = "visit_conc_001",
        uid: String = "uid_sup_a",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        createdAt: Long = now - 5_000L,
        assignmentId: String = "assign_a1"
    ) = Visit.createNew(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = "موجه $employeeId",
        administrationId = administrationId,
        schoolId = "school_a1",
        schoolName = "مدرسة النيل الابتدائية",
        planId = "plan_a1",
        assignmentId = assignmentId,
        visitDate = createdAt - 500L,
        latitude = 30.0444,
        longitude = 31.2357,
        gpsAccuracyMeters = 5.0f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
        notes = "ملاحظات التزامن",
        isExempted = false,
        createdAt = createdAt,
        syncStatus = VisitSyncStatus.PENDING
    )

    @Test
    fun `1 signOut while Source SERVER read is suspended completes immediately and blocks stale ServerVerified`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        val serverGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val loginDeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            // Wait until Source.SERVER read is suspended
            profileSource.awaitFetchStarted("supa001")

            // Sign out MUST NOT block on the suspended Source.SERVER read
            withTimeout(1_000L) {
                authRepo.signOut()
            }
            assertNull(remoteDataSource.getCurrentSession())
            assertFalse(authRepo.isKeepSignedInEnabled())

            // Now let the stale Source.SERVER read return a valid profile for A
            serverGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))

            val loginOutcome = loginDeferred.await()
            assertTrue(loginOutcome is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (loginOutcome as AuthOutcome.Failure).reason)
            assertNull(remoteDataSource.getCurrentSession())
            assertNull(userRepo.getUser("supa001"))
            assertFalse(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `2 account switch while Source SERVER read is suspended rejects old verification without signing out new account`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Login A first
        val loginA = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true)
        assertTrue(loginA is AuthOutcome.Success)

        // Suspend A's verifyActiveSession on Source.SERVER
        val verifyAGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val verifyADeferred = async { authRepo.verifyActiveSession() }
            profileSource.awaitFetchStarted("supa001")

            // Switch to Account B while A's read is suspended
            authRepo.signOut()
            val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            assertTrue(loginB is AuthOutcome.Success)
            assertTrue((loginB as AuthOutcome.Success).isServerVerifiedInSession)

            // Resume A's read
            verifyAGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a"))
            val verifyAResult = verifyADeferred.await()

            assertTrue(verifyAResult is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (verifyAResult as AuthOutcome.Failure).reason)

            // B must remain signed in, keepSignedIn=true, and B's Room user intact
            val liveSession = sessionProvider.getCurrentSession()
            assertNotNull(liveSession)
            assertEquals("uid_sup_b", liveSession!!.uid)
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertEquals("supb002", authRepo.getRememberedEmployeeId())
            assertNotNull(userRepo.getUser("supb002"))
        }
    }

    @Test
    fun `3 verification of account A completing after account B session started cannot emit ServerVerified or overwrite B`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Start login A and suspend its Source.SERVER read
        val serverAGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            profileSource.awaitFetchStarted("supa001")

            // Start & complete login B (even while A is still pending!)
            val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            assertTrue(loginB is AuthOutcome.Success)
            val bEpoch = ((loginB as AuthOutcome.Success).verificationState as AuthVerificationState.ServerVerified).sessionEpoch

            // Complete A's Source.SERVER read now that B's session has started
            serverAGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a"))
            val loginAResult = loginADeferred.await()

            assertTrue(loginAResult is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (loginAResult as AuthOutcome.Failure).reason)

            // B remains the active session with the exact same epoch and preferences
            val currentSession = sessionProvider.getCurrentSession()!!
            assertEquals("uid_sup_b", currentSession.uid)
            assertEquals(bEpoch, currentSession.sessionEpoch)
            assertEquals("supb002", authRepo.getRememberedEmployeeId())
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertNull(userRepo.getUser("supa001"))
            assertNotNull(userRepo.getUser("supb002"))
        }
    }

    @Test
    fun `4 verification failure of account A after account B started does not sign out B or clear B keepSignedIn`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Case A: Account A verifyActiveSession suspended, B signs in, A fails with ACCOUNT_INACTIVE
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)

        val inactiveGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val verifyA = async { authRepo.verifyActiveSession() }
            profileSource.awaitFetchStarted("supa001")

            val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true)
            assertTrue(loginB is AuthOutcome.Success)
            val signOutCallsBeforeFailure = authBackend.signOutCount

            inactiveGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = false))
            val resA = verifyA.await()

            assertTrue(resA is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (resA as AuthOutcome.Failure).reason)
            assertEquals(signOutCallsBeforeFailure, authBackend.signOutCount)
            assertEquals("uid_sup_b", sessionProvider.getCurrentSession()?.uid)
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertTrue(userRepo.getUser("supa001")!!.isActive)
        }

        // Case B: A verifyActiveSession suspended, B signs in, A throws PERMISSION_DENIED
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)
        val permDeniedGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val verifyA2 = async { authRepo.verifyActiveSession() }
            profileSource.awaitFetchStarted("supa001")

            assertTrue(authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)
            val signOutCallsBeforePermDenied = authBackend.signOutCount

            permDeniedGate.completeExceptionally(
                FirebaseFirestoreException("Denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
            )
            val resA2 = verifyA2.await()

            assertTrue(resA2 is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (resA2 as AuthOutcome.Failure).reason)
            assertEquals(signOutCallsBeforePermDenied, authBackend.signOutCount)
            assertEquals("uid_sup_b", sessionProvider.getCurrentSession()?.uid)
            assertTrue(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `5 concurrent verifyActiveSession calls handle success and revocation cleanly`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)

        // Subcase 1: Both concurrent verifyActiveSession calls succeed
        val gate1 = CompletableDeferred<RemoteUserSnapshotData>()
        val gate2 = CompletableDeferred<RemoteUserSnapshotData>()
        profileSource.queuedHooks["supa001"] = ArrayDeque(
            listOf(
                { gate1.await() },
                { gate2.await() }
            )
        )

        coroutineScope {
            val v1 = async { authRepo.verifyActiveSession() }
            val v2 = async { authRepo.verifyActiveSession() }
            yield()
            gate1.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))
            gate2.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))

            val r1 = v1.await()
            val r2 = v2.await()
            assertTrue(r1 is AuthOutcome.Success && r1.isServerVerifiedInSession)
            assertTrue(r2 is AuthOutcome.Success && r2.isServerVerifiedInSession)
            assertEquals("uid_sup_a", sessionProvider.getCurrentSession()?.uid)
        }

        // Subcase 2: Call 1 sees ACCOUNT_INACTIVE and signs out; Call 2 returns valid snapshot after revocation
        val revGate1 = CompletableDeferred<RemoteUserSnapshotData>()
        val revGate2 = CompletableDeferred<RemoteUserSnapshotData>()
        profileSource.queuedHooks["supa001"] = ArrayDeque(
            listOf(
                { revGate1.await() },
                { revGate2.await() }
            )
        )

        coroutineScope {
            val v1 = async { authRepo.verifyActiveSession() }
            val v2 = async { authRepo.verifyActiveSession() }
            yield()

            // Call 1 returns deactivated -> signs out session & sets Room isActive = false
            revGate1.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = false))
            val r1 = v1.await()
            assertTrue(r1 is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.ACCOUNT_INACTIVE, (r1 as AuthOutcome.Failure).reason)

            // Now Call 2 returns stale valid snapshot -> MUST NOT resurrect Room user or return Success
            revGate2.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = true))
            val r2 = v2.await()
            assertTrue(r2 is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (r2 as AuthOutcome.Failure).reason)
            assertNull(sessionProvider.getCurrentSession())
            assertFalse(userRepo.getUser("supa001")!!.isActive)
            assertFalse(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `6 overlapping login calls serialize FirebaseAuth and prevent stale A from hijacking newer login B`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Overlap at FirebaseAuth signInWithEmailAndPassword stage:
        val authGateA = authBackend.prepareSignInGate("emp.supa001@system.internal")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            // Newer login B starts while login A's FirebaseAuth Task is still suspended
            val loginBDeferred = async {
                authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = false)
            }
            // Give loginB a chance to queue behind authCallMutex, and verify it NEVER enters FirebaseAuth concurrently with A
            delay(50L)
            assertEquals(1, authBackend.maxConcurrentSignInCount.get())
            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))

            // Now login A's delayed FirebaseAuth Task finishes (temporarily mutating SDK currentUser to A)
            authGateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))

            val loginAResult = withTimeout(2_000L) { loginADeferred.await() }
            val loginBResult = withTimeout(2_000L) { loginBDeferred.await() }

            assertEquals(1, authBackend.maxConcurrentSignInCount.get())
            assertTrue(loginAResult is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (loginAResult as AuthOutcome.Failure).reason)

            assertTrue(loginBResult is AuthOutcome.Success)
            val bProof = (loginBResult as AuthOutcome.Success).verificationState as AuthVerificationState.ServerVerified

            // CRITICAL: FirebaseAuth.currentUser and SessionProvider MUST belong to B, and B's epoch MUST remain active!
            assertEquals("uid_sup_b", authBackend.currentUser?.uid)
            val liveSession = sessionProvider.getCurrentSession()
            assertNotNull(liveSession)
            assertEquals("uid_sup_b", liveSession!!.uid)
            assertEquals(bProof.sessionEpoch, liveSession.sessionEpoch)
            assertTrue(sessionTracker.isEpochActive("uid_sup_b", bProof.sessionEpoch))

            // Login A MUST NOT overwrite B's Room record or preferences
            assertNull(userRepo.getUser("supa001"))
            assertNotNull(userRepo.getUser("supb002"))
            assertEquals("supb002", authRepo.getRememberedEmployeeId())
            assertFalse(authRepo.isKeepSignedInEnabled())

            // B's visit must pass the pre-write verification gate
            val visitB = makeVisit(visitId = "visit_b_serialized", uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")
            assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visitB))
            val preparedB = VisitFirestoreMapper.toFirestorePayload(
                visit = visitB,
                authOutcome = loginBResult,
                authSessionProvider = sessionProvider,
                assignmentStatus = "UPCOMING",
                trustedServerTimeMillis = now
            )
            assertTrue(preparedB is VisitMappingResult.Success)
            val authorizedB = VisitFirestoreMapper.authorizePayloadForWrite(
                prepared = preparedB as VisitMappingResult.Success,
                authOutcome = loginBResult,
                authSessionProvider = sessionProvider
            )
            assertTrue(authorizedB is VisitWriteAuthorizationResult.Authorized)
        }
    }

    @Test
    fun `7 ServerVerified proof cannot be reused after logout or rapid same-UID relogin`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")

        val login1 = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val proof1 = login1.verificationState as AuthVerificationState.ServerVerified
        val visitA = makeVisit(visitId = "visit_epoch_test", uid = "uid_sup_a", employeeId = "supa001")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visitA))

        // Prepare payload while epoch 1 is valid
        val prepared1 = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = login1,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(prepared1 is VisitMappingResult.Success)

        // Logout -> old proof and prepared payload MUST be rejected
        authRepo.signOut()
        val mapAfterLogout = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = login1,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(mapAfterLogout is VisitMappingResult.Rejected)
        assertTrue((mapAfterLogout as VisitMappingResult.Rejected).errors.contains(VisitValidationError.UNAUTHENTICATED))

        val gateAfterLogout = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = prepared1 as VisitMappingResult.Success,
            authOutcome = login1,
            authSessionProvider = sessionProvider
        )
        assertTrue(gateAfterLogout is VisitWriteAuthorizationResult.Rejected)
        assertTrue((gateAfterLogout as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.UNAUTHENTICATED))

        // Rapid re-login with the SAME UID -> new epoch allocated, old proof1 & prepared1 MUST remain invalid
        val login2 = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val proof2 = login2.verificationState as AuthVerificationState.ServerVerified
        assertTrue(proof2.sessionEpoch > proof1.sessionEpoch)

        val mapOldProofSameUid = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = login1,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(mapOldProofSameUid is VisitMappingResult.Rejected)
        assertTrue((mapOldProofSameUid as VisitMappingResult.Rejected).errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))

        val gateOldPreparedSameUid = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = prepared1,
            authOutcome = login2,
            authSessionProvider = sessionProvider
        )
        assertTrue(gateOldPreparedSameUid is VisitWriteAuthorizationResult.Rejected)
        assertTrue((gateOldPreparedSameUid as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))
    }

    @Test
    fun `8 proof from account A cannot be reused with account B session`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val loginA = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        authRepo.signOut()
        authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true)

        val visitB = makeVisit(visitId = "visit_b_001", uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")
        val mapWithAProof = VisitFirestoreMapper.toFirestorePayload(
            visit = visitB,
            authOutcome = loginA,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(mapWithAProof is VisitMappingResult.Rejected)
        val errors = (mapWithAProof as VisitMappingResult.Rejected).errors
        assertTrue(errors.contains(VisitValidationError.UID_MISMATCH))
        assertTrue(errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))
    }

    @Test
    fun `9 error classification handles UNAVAILABLE DEADLINE_EXCEEDED PERMISSION_DENIED ABORTED and literal email match`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")

        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) is AuthOutcome.Success)
        val initialSignOutCount = authBackend.signOutCount

        // 1. UNAVAILABLE -> transient network error, no sign-out, preserves keepSignedIn, OfflineCached allowed
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val unavailableDirect = remoteDataSource.verifyCurrentSession()
        assertEquals(AuthFailureReason.NETWORK_UNAVAILABLE, (unavailableDirect as AuthOutcome.Failure).reason)
        assertEquals(initialSignOutCount, authBackend.signOutCount)

        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val unavailableRepo = authRepo.verifyActiveSession()
        assertTrue(unavailableRepo is AuthOutcome.Success)
        assertEquals(AuthVerificationState.OfflineCached, (unavailableRepo as AuthOutcome.Success).verificationState)
        assertTrue(authRepo.isKeepSignedInEnabled())

        // 2. DEADLINE_EXCEEDED -> transient network error, no sign-out, preserves keepSignedIn, OfflineCached allowed
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Deadline", FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)
        }
        val deadlineDirect = remoteDataSource.verifyCurrentSession()
        assertEquals(AuthFailureReason.NETWORK_UNAVAILABLE, (deadlineDirect as AuthOutcome.Failure).reason)
        assertEquals(initialSignOutCount, authBackend.signOutCount)

        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Deadline", FirebaseFirestoreException.Code.DEADLINE_EXCEEDED)
        }
        val deadlineRepo = authRepo.verifyActiveSession()
        assertTrue(deadlineRepo is AuthOutcome.Success)
        assertEquals(AuthVerificationState.OfflineCached, (deadlineRepo as AuthOutcome.Success).verificationState)
        assertTrue(authRepo.isKeepSignedInEnabled())

        // 3. FirebaseNetworkException -> transient network error, no sign-out
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseNetworkException("No network")
        }
        val fbNetRepo = authRepo.verifyActiveSession()
        assertEquals(AuthVerificationState.OfflineCached, (fbNetRepo as AuthOutcome.Success).verificationState)
        assertTrue(authRepo.isKeepSignedInEnabled())

        // 4. ABORTED while session intact -> OPERATION_ABORTED, NOT OfflineCached, NOT account rejection, no sign-out, keepSignedIn preserved
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Aborted", FirebaseFirestoreException.Code.ABORTED)
        }
        val abortedRepo = authRepo.verifyActiveSession()
        assertTrue(abortedRepo is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.OPERATION_ABORTED, (abortedRepo as AuthOutcome.Failure).reason)
        assertEquals(initialSignOutCount, authBackend.signOutCount)
        assertTrue(authRepo.isKeepSignedInEnabled())

        // 5. PERMISSION_DENIED -> NEVER converted to OfflineCached, conditionally signs out & clears keepSignedIn
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Permission denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        }
        val permDeniedRepo = authRepo.verifyActiveSession()
        assertTrue(permDeniedRepo is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.PERMISSION_DENIED, (permDeniedRepo as AuthOutcome.Failure).reason)
        assertEquals(initialSignOutCount + 1, authBackend.signOutCount)
        assertNull(sessionProvider.getCurrentSession())
        assertFalse(authRepo.isKeepSignedInEnabled())

        // 6. Non-canonical currentUser.email (uppercase / padded) fails literal check -> EMAIL_MISMATCH, NEVER OfflineCached
        authBackend.setCurrentUserDirect(AuthBackendUser("uid_sup_a", "EMP.supa001@system.internal"))
        val nonCanonicalEmailRes = authRepo.verifyActiveSession()
        assertTrue(nonCanonicalEmailRes is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (nonCanonicalEmailRes as AuthOutcome.Failure).reason)
        assertNull(sessionProvider.getCurrentSession())
    }

    @Test
    fun `10 keepSignedIn false preserves active session on verifyActiveSession while restorePersistentSession signs out`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")

        val login = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(login is AuthOutcome.Success)
        assertFalse(authRepo.isKeepSignedInEnabled())

        // Offline verifyActiveSession keeps session active (OfflineCached)
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Unavailable", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val offlineVerify = authRepo.verifyActiveSession()
        assertTrue(offlineVerify is AuthOutcome.Success)
        assertEquals(AuthVerificationState.OfflineCached, (offlineVerify as AuthOutcome.Success).verificationState)
        assertNotNull(sessionProvider.getCurrentSession())

        // Online verifyActiveSession restores ServerVerified
        val onlineVerify = authRepo.verifyActiveSession()
        assertTrue(onlineVerify is AuthOutcome.Success)
        assertTrue((onlineVerify as AuthOutcome.Success).isServerVerifiedInSession)

        // Cold-start restorePersistentSession sees keepSignedIn=false and signs out
        val restored = authRepo.restorePersistentSession()
        assertNull(restored)
        assertNull(sessionProvider.getCurrentSession())
    }

    @Test
    fun `11 prepared payload gate rejects after account switch epoch change or non-ServerVerified outcome`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val loginA = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val visitA = makeVisit(visitId = "visit_payload_gate", uid = "uid_sup_a", employeeId = "supa001")

        val preparedA = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = loginA,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        ) as VisitMappingResult.Success

        // Valid while A is still active on same epoch
        val validWrite = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = preparedA,
            authOutcome = loginA,
            authSessionProvider = sessionProvider
        )
        assertTrue(validWrite is VisitWriteAuthorizationResult.Authorized)

        // OfflineCached proof MUST be rejected by gate even for same user
        val offlineOutcome = AuthOutcome.Success(user = loginA.user, verificationState = AuthVerificationState.OfflineCached)
        val offlineGate = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = preparedA,
            authOutcome = offlineOutcome,
            authSessionProvider = sessionProvider
        )
        assertTrue(offlineGate is VisitWriteAuthorizationResult.Rejected)
        assertTrue((offlineGate as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.SERVER_REVERIFICATION_REQUIRED))

        // Switch to account B -> gate MUST reject preparedA
        val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val switchedWithOldOutcome = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = preparedA,
            authOutcome = loginA,
            authSessionProvider = sessionProvider
        )
        assertTrue(switchedWithOldOutcome is VisitWriteAuthorizationResult.Rejected)
        assertTrue((switchedWithOldOutcome as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.UID_MISMATCH))

        val switchedWithNewOutcome = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = preparedA,
            authOutcome = loginB,
            authSessionProvider = sessionProvider
        )
        assertTrue(switchedWithNewOutcome is VisitWriteAuthorizationResult.Rejected)
        assertTrue((switchedWithNewOutcome as VisitWriteAuthorizationResult.Rejected).errors.contains(VisitValidationError.UID_MISMATCH))
    }

    @Test
    fun `12 deactivation and reactivation via real AuthRemoteDataSource preserves local visits createdAt and visit identity`() = runBlocking {
        val originalCreatedAt = now - 25_000L
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = true, isApproved = true)

        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true) is AuthOutcome.Success)

        // Offline save
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val offlineRes = authRepo.verifyActiveSession()
        assertEquals(AuthVerificationState.OfflineCached, (offlineRes as AuthOutcome.Success).verificationState)

        val visit = makeVisit(visitId = "visit_real_lifecycle", uid = "uid_sup_a", employeeId = "supa001", createdAt = originalCreatedAt)
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visit))

        // Admin deactivates account -> cloud re-verification blocks sync, clears keepSignedIn, preserves local visit
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = false, isApproved = true)
        val deactivatedRes = authRepo.verifyActiveSession()
        assertTrue(deactivatedRes is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.ACCOUNT_INACTIVE, (deactivatedRes as AuthOutcome.Failure).reason)
        assertFalse(authRepo.isKeepSignedInEnabled())
        assertFalse(userRepo.getUser("supa001")!!.isActive)

        val savedDuringDeactivation = supervisionRepo.getVisits().first().single()
        assertEquals("visit_real_lifecycle", savedDuringDeactivation.visitId)
        assertEquals("uid_sup_a", savedDuringDeactivation.uid)
        assertEquals(originalCreatedAt, savedDuringDeactivation.createdAt)

        val blockedMapping = VisitFirestoreMapper.toFirestorePayload(
            visit = savedDuringDeactivation,
            authOutcome = deactivatedRes,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(blockedMapping is VisitMappingResult.Rejected)
        assertTrue((blockedMapping as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ACCOUNT_INACTIVE))

        // Admin reactivates account -> new login succeeds -> visit can now be prepared and authorized for write intact
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", isActive = true, isApproved = true)
        val reactivatedLogin = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true) as AuthOutcome.Success
        assertTrue(reactivatedLogin.isServerVerifiedInSession)

        val restoredVisit = supervisionRepo.getVisits().first().single()
        val prepared = VisitFirestoreMapper.toFirestorePayload(
            visit = restoredVisit,
            authOutcome = reactivatedLogin,
            authSessionProvider = sessionProvider,
            assignmentStatus = "DUE_TODAY",
            trustedServerTimeMillis = now + 60_000L
        )
        assertTrue(prepared is VisitMappingResult.Success)
        val authorized = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = prepared as VisitMappingResult.Success,
            authOutcome = reactivatedLogin,
            authSessionProvider = sessionProvider
        )
        assertTrue(authorized is VisitWriteAuthorizationResult.Authorized)
        val payload = (authorized as VisitWriteAuthorizationResult.Authorized).payload
        assertEquals("visit_real_lifecycle", payload["visitId"])
        assertEquals("uid_sup_a", payload["uid"])
        assertEquals("supa001", payload["employeeId"])
        assertEquals(Timestamp(Date(originalCreatedAt)), payload["createdAt"])
    }

    @Test
    fun `13 AuthSessionTracker updates epoch via AuthStateListener on signOut same-UID relogin and removes listener on dispose`() {
        val listenable = FakeAuthStateListenable()
        val tracker = AuthSessionTracker(listenable)
        assertEquals(1, listenable.activeListenerCount())

        // Initial sign in as A
        listenable.emit("uid_a")
        val epoch1 = tracker.ensureActiveEpoch("uid_a")
        assertTrue(epoch1 > 0L)
        assertTrue(tracker.isEpochActive("uid_a", epoch1))

        // Sign out via AuthStateListener -> invalidates epoch1
        listenable.emit(null)
        assertFalse(tracker.isEpochActive("uid_a", epoch1))

        // Rapid re-login with the SAME UID A -> MUST allocate new epoch > epoch1
        listenable.emit("uid_a")
        val epoch2 = tracker.ensureActiveEpoch("uid_a")
        assertTrue(epoch2 > epoch1)
        assertFalse(tracker.isEpochActive("uid_a", epoch1))
        assertTrue(tracker.isEpochActive("uid_a", epoch2))

        // Account switch to B -> invalidates epoch2
        listenable.emit("uid_b")
        assertFalse(tracker.isEpochActive("uid_a", epoch2))
        val epochB = tracker.ensureActiveEpoch("uid_b")
        assertTrue(epochB > epoch2)
        assertTrue(tracker.isEpochActive("uid_b", epochB))

        // Dispose removes listener and ignores subsequent callbacks
        tracker.dispose()
        assertEquals(0, listenable.activeListenerCount())
        tracker.dispose() // idempotent
        listenable.emit(null)
        assertTrue(tracker.isEpochActive("uid_b", epochB))
    }

    @Test
    fun `14 overlapping login1 signOut login2 for same UID serializes SDK and keeps login2 token and session intact`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")

        val login1AuthGate = authBackend.prepareSignInGate("emp.supa001@system.internal")

        coroutineScope {
            // 1. Start login1(A) with keepSignedIn = false and suspend inside signInWithEmailAndPassword
            val login1Deferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            // 2. Request signOut while login1(A) Task is suspended
            val signOutDeferred = async {
                authRepo.signOut()
            }
            delay(30L)

            // 3. Start login2(A) for the SAME UID with keepSignedIn = true and updated server name
            profileSource.profiles["supa001"] = userSnapshot(
                uid = "uid_sup_a",
                employeeId = "supa001",
                administrationId = "admin_a"
            ).copy(fullName = "الموجه المحدث")
            val login2Deferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            delay(40L)

            // login2(A) MUST NOT enter FirebaseAuth concurrently while login1(A) is still running
            assertEquals(1, authBackend.maxConcurrentSignInCount.get())
            assertEquals(1, authBackend.signInCallHistory.size)

            // 4. Resume delayed login1(A) from signInWithEmailAndPassword
            login1AuthGate.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))

            val login1Result = withTimeout(2_000L) { login1Deferred.await() }
            withTimeout(2_000L) { signOutDeferred.await() }
            val login2Result = withTimeout(2_000L) { login2Deferred.await() }

            // 5. Verify login1(A) was rejected, cleaned up before login2(A), and NEVER replaced login2(A)'s token or session
            assertEquals(1, authBackend.maxConcurrentSignInCount.get())
            assertEquals(2, authBackend.signInCallHistory.size)
            assertTrue(login1Result is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (login1Result as AuthOutcome.Failure).reason)

            assertTrue(login2Result is AuthOutcome.Success)
            assertTrue((login2Result as AuthOutcome.Success).isServerVerifiedInSession)
            val login2Proof = login2Result.verificationState as AuthVerificationState.ServerVerified

            assertEquals("uid_sup_a", authBackend.currentUser?.uid)
            // Token version MUST match login2(A) (the second signIn call = tokenVersion 2), proving login1 never overwrote it
            assertEquals(2L, authBackend.currentSessionTokenVersion)

            val activeSession = sessionProvider.getCurrentSession()
            assertNotNull(activeSession)
            assertEquals("uid_sup_a", activeSession!!.uid)
            assertEquals(login2Proof.sessionEpoch, activeSession.sessionEpoch)
            assertTrue(sessionTracker.isEpochActive("uid_sup_a", login2Proof.sessionEpoch))

            val storedUser = userRepo.getUser("supa001")
            assertNotNull(storedUser)
            assertEquals("الموجه المحدث", storedUser!!.fullName)
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertEquals("supa001", authRepo.getRememberedEmployeeId())
        }
    }

    @Test
    fun `15 overlapping login1 for A then signOut then login2 for B keeps B as active FirebaseAuth user and epoch intact`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val loginAGate = authBackend.prepareSignInGate("emp.supa001@system.internal")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = false)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            val signOutDeferred = async {
                authRepo.signOut()
            }
            delay(30L)

            val loginBDeferred = async {
                authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            delay(40L)

            // B MUST NOT enter FirebaseAuth concurrently while A's Task is still suspended
            assertEquals(1, authBackend.maxConcurrentSignInCount.get())
            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))

            // Complete A's delayed FirebaseAuth Task -> coordinator must clean A before releasing lock so B executes cleanly
            loginAGate.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))

            val loginAResult = withTimeout(2_000L) { loginADeferred.await() }
            withTimeout(2_000L) { signOutDeferred.await() }
            val loginBResult = withTimeout(2_000L) { loginBDeferred.await() }

            assertEquals(1, authBackend.maxConcurrentSignInCount.get())
            assertTrue(loginAResult is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (loginAResult as AuthOutcome.Failure).reason)

            assertTrue(loginBResult is AuthOutcome.Success)
            val loginBProof = (loginBResult as AuthOutcome.Success).verificationState as AuthVerificationState.ServerVerified

            // CRITICAL SECURITY INVARIANT: B MUST remain the live FirebaseAuth user with an active valid epoch!
            assertEquals("uid_sup_b", authBackend.currentUser?.uid)
            val liveSession = sessionProvider.getCurrentSession()
            assertNotNull(liveSession)
            assertEquals("uid_sup_b", liveSession!!.uid)
            assertEquals(loginBProof.sessionEpoch, liveSession.sessionEpoch)
            assertTrue(sessionTracker.isEpochActive("uid_sup_b", loginBProof.sessionEpoch))

            assertNull(userRepo.getUser("supa001"))
            assertNotNull(userRepo.getUser("supb002"))
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertEquals("supb002", authRepo.getRememberedEmployeeId())

            // B can pass VisitFirestoreMapper write authorization gate
            val visitB = makeVisit(visitId = "visit_b_15", uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")
            assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visitB))
            val prepared = VisitFirestoreMapper.toFirestorePayload(
                visit = visitB,
                authOutcome = loginBResult,
                authSessionProvider = sessionProvider,
                assignmentStatus = "UPCOMING",
                trustedServerTimeMillis = now
            )
            assertTrue(prepared is VisitMappingResult.Success)
            val authorized = VisitFirestoreMapper.authorizePayloadForWrite(
                prepared = prepared as VisitMappingResult.Success,
                authOutcome = loginBResult,
                authSessionProvider = sessionProvider
            )
            assertTrue(authorized is VisitWriteAuthorizationResult.Authorized)
        }
    }

    @Test
    fun `16 cancelling login during signInWithEmailAndPassword exits caller immediately while coordinator holds lock and cleans background Firebase Task`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")
        val authGateA = authBackend.prepareSignInGate("emp.supa001@system.internal")

        var outcome: AuthOutcome? = null
        var caught: Throwable? = null

        val loginJob = launch {
            try {
                outcome = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            } catch (t: Throwable) {
                caught = t
                throw t
            }
        }

        authBackend.awaitSignInStarted("emp.supa001@system.internal")
        loginJob.cancel()
        withTimeout(1_000L) { loginJob.join() }

        assertTrue(loginJob.isCancelled)
        assertTrue(caught is CancellationException)
        assertNull(outcome)

        // Realistic FirebaseAuth behavior: background Task is STILL running and coordinator MUST hold the lock!
        assertEquals(1, authBackend.activeSignInCount.get())
        assertTrue(remoteDataSource.coordinatorRef.isAuthOperationInFlight())

        // Now the non-cancellable FirebaseAuth Task completes in the background (setting currentUser=A & emitting A)
        val signOutsBeforeFinish = authBackend.signOutCount
        authGateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))

        // Coordinator MUST clean up A's unwanted session before releasing the lock
        awaitCondition { !remoteDataSource.coordinatorRef.isAuthOperationInFlight() }

        assertTrue(authBackend.signOutCount > signOutsBeforeFinish)
        assertNull(authBackend.currentUser)
        assertNull(sessionTracker.currentUidOrNull())
        assertNull(sessionProvider.getCurrentSession())
        assertNull(userRepo.getUser("supa001"))
        assertFalse(authRepo.isKeepSignedInEnabled())
        assertEquals("", authRepo.getRememberedEmployeeId())
    }

    @Test
    fun `17 cancelling login after FirebaseAuth succeeded and during Source SERVER cleans up own unverified auth session cleanly`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.prepareFetchGate("supa001")

        var outcome: AuthOutcome? = null
        var caught: Throwable? = null

        val loginJob = launch {
            try {
                outcome = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            } catch (t: Throwable) {
                caught = t
                throw t
            }
        }

        profileSource.awaitFetchStarted("supa001")
        // FirebaseAuth succeeded before cancellation while waiting on Source.SERVER
        assertEquals("uid_sup_a", authBackend.currentUser?.uid)

        loginJob.cancel()
        loginJob.join()

        assertTrue(loginJob.isCancelled)
        assertTrue(caught is CancellationException)
        assertNull(outcome)
        // Unverified FirebaseAuth session from the cancelled login MUST be cleaned up
        assertNull(authBackend.currentUser)
        assertNull(sessionTracker.currentUidOrNull())
        assertNull(sessionProvider.getCurrentSession())
        assertNull(userRepo.getUser("supa001"))
        assertFalse(authRepo.isKeepSignedInEnabled())
    }

    @Test
    fun `18 cancelling old login during Source SERVER when newer login B is active does not sign out B or alter B state`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")
        profileSource.prepareFetchGate("supa001")

        var oldOutcome: AuthOutcome? = null
        var oldCaught: Throwable? = null

        val oldLoginJob = launch {
            try {
                oldOutcome = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = false)
            } catch (t: Throwable) {
                oldCaught = t
                throw t
            }
        }

        profileSource.awaitFetchStarted("supa001")

        // Account B logs in and saves a local visit while A is suspended on Source.SERVER
        val loginB = authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
        assertTrue(loginB is AuthOutcome.Success)
        val bProof = (loginB as AuthOutcome.Success).verificationState as AuthVerificationState.ServerVerified
        val visitB = makeVisit(visitId = "visit_b_cancel_safe", uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visitB))
        val signOutCountAfterB = authBackend.signOutCount

        // Cancel stale A job -> MUST NOT sign out B or alter B's prefs/Room/visits
        oldLoginJob.cancel()
        oldLoginJob.join()

        assertTrue(oldLoginJob.isCancelled)
        assertTrue(oldCaught is CancellationException)
        assertNull(oldOutcome)
        assertEquals(signOutCountAfterB, authBackend.signOutCount)

        val liveSession = sessionProvider.getCurrentSession()
        assertNotNull(liveSession)
        assertEquals("uid_sup_b", liveSession!!.uid)
        assertEquals(bProof.sessionEpoch, liveSession.sessionEpoch)
        assertTrue(authRepo.isKeepSignedInEnabled())
        assertEquals("supb002", authRepo.getRememberedEmployeeId())
        assertNull(userRepo.getUser("supa001"))
        assertNotNull(userRepo.getUser("supb002"))
        assertEquals(1, supervisionRepo.getVisits().first().size)
        assertEquals("visit_b_cancel_safe", supervisionRepo.getVisits().first().single().visitId)
    }

    @Test
    fun `19 cancelling verifyActiveSession during Source SERVER propagates CancellationException without OfflineCached ServerVerified signOut or visit loss`() = runBlocking {
        val originalCreatedAt = now - 30_000L
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")

        val initialLogin = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true) as AuthOutcome.Success
        val initialEpoch = (initialLogin.verificationState as AuthVerificationState.ServerVerified).sessionEpoch
        val localVisit = makeVisit(visitId = "visit_verify_cancel", uid = "uid_sup_a", employeeId = "supa001", createdAt = originalCreatedAt)
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(localVisit))

        profileSource.prepareFetchGate("supa001")
        val signOutCountBeforeCancel = authBackend.signOutCount
        var verifyOutcome: AuthOutcome? = null
        var verifyCaught: Throwable? = null

        val verifyJob = launch {
            try {
                verifyOutcome = authRepo.verifyActiveSession()
            } catch (t: Throwable) {
                verifyCaught = t
                throw t
            }
        }

        profileSource.awaitFetchStarted("supa001")
        verifyJob.cancel()
        verifyJob.join()

        assertTrue(verifyJob.isCancelled)
        assertTrue(verifyCaught is CancellationException)
        assertNull(verifyOutcome)

        // Existing authenticated session, keepSignedIn, Room user, and local visit remain completely intact
        assertEquals(signOutCountBeforeCancel, authBackend.signOutCount)
        val liveSession = sessionProvider.getCurrentSession()
        assertNotNull(liveSession)
        assertEquals("uid_sup_a", liveSession!!.uid)
        assertEquals(initialEpoch, liveSession.sessionEpoch)
        assertTrue(authRepo.isKeepSignedInEnabled())
        assertTrue(userRepo.getUser("supa001")!!.isActive)

        val preservedVisit = supervisionRepo.getVisits().first().single()
        assertEquals("visit_verify_cancel", preservedVisit.visitId)
        assertEquals(originalCreatedAt, preservedVisit.createdAt)
    }

    @Test
    fun `20 cancelling A mid-Task then starting B serializes B behind A and keeps B as final active session`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val gateA = authBackend.prepareSignInGate("emp.supa001@system.internal")

        coroutineScope {
            val jobA = launch {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = false)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            // Cancel A while its FirebaseAuth Task is still running in background
            jobA.cancel()
            withTimeout(1_000L) { jobA.join() }

            // Start B while A's background Task is STILL unresolved
            val loginBDeferred = async {
                authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            delay(50L)

            // B MUST NOT enter FirebaseAuth concurrently with A's background Task
            assertEquals(1, authBackend.maxConcurrentSignInCount.get())
            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))
            assertTrue(remoteDataSource.coordinatorRef.isAuthOperationInFlight())

            // Complete A's background Task -> coordinator cleans A before letting B enter FirebaseAuth
            gateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))

            val loginBResult = withTimeout(2_000L) { loginBDeferred.await() }
            assertEquals(1, authBackend.maxConcurrentSignInCount.get())
            assertTrue(loginBResult is AuthOutcome.Success)
            val bProof = (loginBResult as AuthOutcome.Success).verificationState as AuthVerificationState.ServerVerified

            assertEquals("uid_sup_b", authBackend.currentUser?.uid)
            val liveSession = sessionProvider.getCurrentSession()
            assertNotNull(liveSession)
            assertEquals("uid_sup_b", liveSession!!.uid)
            assertEquals(bProof.sessionEpoch, liveSession.sessionEpoch)
            assertTrue(sessionTracker.isEpochActive("uid_sup_b", bProof.sessionEpoch))
            assertNull(userRepo.getUser("supa001"))
            assertNotNull(userRepo.getUser("supb002"))
            assertTrue(authRepo.isKeepSignedInEnabled())
            assertEquals("supb002", authRepo.getRememberedEmployeeId())
        }
    }

    @Test
    fun `21 overlapping loginA then loginB then signOut ends cleanly signed out without stale resurrection`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val gateA = authBackend.prepareSignInGate("emp.supa001@system.internal")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            val loginBDeferred = async {
                authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            delay(30L)

            val signOutDeferred = async {
                authRepo.signOut()
            }
            delay(30L)

            gateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))

            val resA = withTimeout(2_000L) { loginADeferred.await() }
            val resB = withTimeout(2_000L) { loginBDeferred.await() }
            withTimeout(2_000L) { signOutDeferred.await() }

            assertTrue(resA is AuthOutcome.Failure)
            assertTrue(resB is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (resB as AuthOutcome.Failure).reason)
            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))
            assertNull(authBackend.currentUser)
            assertNull(sessionProvider.getCurrentSession())
            assertNull(userRepo.getUser("supa001"))
            assertNull(userRepo.getUser("supb002"))
            assertFalse(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `22 bounded UI wait returns AUTH_OPERATION_IN_PROGRESS without releasing coordinator lock before stuck Task settles`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val boundedRemote = AuthRemoteDataSource(
            authClient = authBackend,
            profileSource = profileSource,
            sessionTracker = sessionTracker,
            authCallWaitTimeoutMillis = 150L
        )
        val boundedRepo = AuthRepositoryImpl(
            remoteDataSource = boundedRemote,
            userRepository = userRepo,
            authPreferences = authPrefs
        )

        try {
            val gateA = authBackend.prepareSignInGate("emp.supa001@system.internal")
            val loginADeferred = async {
                boundedRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            // Login B hits the 150ms UI wait timeout while A's FirebaseAuth Task is still stuck
            val loginBTimedOut = withTimeout(1_000L) {
                boundedRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            assertTrue(loginBTimedOut is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.AUTH_OPERATION_IN_PROGRESS, (loginBTimedOut as AuthOutcome.Failure).reason)

            // CRITICAL: Lock MUST NOT be released just because B timed out on UI wait!
            assertTrue(boundedRemote.coordinatorRef.isAuthOperationInFlight())
            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))

            // Now A's stuck Task finally completes -> A gets cleaned up and lock releases
            gateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))
            val resA = withTimeout(2_000L) { loginADeferred.await() }
            assertTrue(resA is AuthOutcome.Failure)
            awaitCondition { !boundedRemote.coordinatorRef.isAuthOperationInFlight() }
            assertNull(authBackend.currentUser)

            // Retry B now succeeds cleanly
            val retryB = withTimeout(2_000L) {
                boundedRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            assertTrue(retryB is AuthOutcome.Success)
            assertEquals("uid_sup_b", authBackend.currentUser?.uid)
        } finally {
            boundedRemote.dispose()
        }
    }

    @Test
    fun `23 dispose during in-flight FirebaseAuth Task defers scope shutdown until Task completes and cleans up`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")
        val gateA = authBackend.prepareSignInGate("emp.supa001@system.internal")

        val loginJob = launch {
            authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
        }
        authBackend.awaitSignInStarted("emp.supa001@system.internal")

        // Cancel caller and request coordinator dispose while Task is still in-flight
        loginJob.cancel()
        withTimeout(1_000L) { loginJob.join() }
        remoteDataSource.dispose()

        // Coordinator MUST NOT mark fully disposed while Task is still unsettled
        assertFalse(remoteDataSource.coordinatorRef.isDisposed())
        assertTrue(remoteDataSource.coordinatorRef.isAuthOperationInFlight())

        // Complete Task -> cleanup still runs before deferred scope cancellation completes!
        gateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))
        awaitCondition { remoteDataSource.coordinatorRef.isDisposed() }
        assertFalse(remoteDataSource.coordinatorRef.isAuthOperationInFlight())
        assertNull(authBackend.currentUser)
    }

    @Test
    fun `24 production code has no uncoordinated FirebaseAuth signIn or signOut bypass outside FirebaseAuthBackendClient and coordinator`() {
        val candidateRoots = listOf(
            File("src/main/java/com/example"),
            File("app/src/main/java/com/example")
        )
        val mainSourceRoot = candidateRoots.firstOrNull { it.isDirectory }
        assertNotNull("Expected app/src/main/java/com/example directory to exist", mainSourceRoot)

        val scanResult = FirebaseAuthBypassScanner.scanSourceRoot(mainSourceRoot!!)
        assertTrue("Expected Kotlin or Java production files to be scanned", scanResult.scannedFilesCount > 0)
        assertTrue(
            "FirebaseAuth bypass scanner found violations:\n${scanResult.violations.joinToString("\n")}",
            scanResult.violations.isEmpty()
        )
        assertEquals(
            "Expected exactly 1 auth.signInWithEmailAndPassword call inside FirebaseAuthBackendClient",
            1,
            scanResult.firebaseAuthBackendSignInCount
        )
        assertEquals(
            "Expected exactly 1 auth.signOut call inside FirebaseAuthBackendClient",
            1,
            scanResult.firebaseAuthBackendSignOutCount
        )
        assertEquals(
            "Expected exactly 1 authClient.signInWithEmailAndPassword call inside AuthSdkOperationCoordinator",
            1,
            scanResult.coordinatorClientSignInCount
        )
        assertTrue(
            "Expected AuthSdkOperationCoordinator to invoke authClient.signOut inside serialized blocks",
            scanResult.coordinatorClientSignOutCount >= 1
        )

        // Cross-check compiled FirebaseAuth SDK public mutating/auth-flow methods via JVM reflection
        val sdkMutatingMethods = FirebaseAuth::class.java.methods
            .filter { Modifier.isPublic(it.modifiers) && !Modifier.isStatic(it.modifiers) }
            .map { it.name }
            .filter { name ->
                name.startsWith("signIn") ||
                    name.startsWith("createUser") ||
                    name.startsWith("startActivityForSignIn") ||
                    name in setOf(
                        "signOut",
                        "updateCurrentUser",
                        "applyActionCode",
                        "confirmPasswordReset",
                        "sendSignInLinkToEmail",
                        "verifyPasswordResetCode",
                        "sendPasswordResetEmail",
                        "useEmulator",
                        "setLanguageCode",
                        "useAppLanguage"
                    )
            }
            .toSet()

        val unguardedSdkMethods = sdkMutatingMethods - FirebaseAuthBypassScanner.FORBIDDEN_AUTH_SDK_METHODS
        assertTrue(
            "FirebaseAuth SDK methods missing from bypass guard list: $unguardedSdkMethods",
            unguardedSdkMethods.isEmpty()
        )
    }

    @Test
    fun `A - newer operation B cancelled before entering Firebase cleans up stale pending A and prevents ServerVerified`() = runBlocking {
        // Subcase A1: A is pending in Source.SERVER -> B starts -> B is cancelled -> A's Source.SERVER finishes
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        val serverAGate = profileSource.prepareFetchGate("supa001")
        val authGateB = authBackend.prepareSignInGate("emp.supb002@system.internal")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            profileSource.awaitFetchStarted("supa001")
            // A succeeded FirebaseAuth and is now a transitional PendingAuthSession waiting on Source.SERVER
            assertEquals("uid_sup_a", authBackend.currentUser?.uid)
            assertNotNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())

            val loginBJob = launch {
                authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supb002@system.internal")
            loginBJob.cancel()
            withTimeout(1_000L) { loginBJob.join() }

            // Let B's underlying Firebase Task settle in background (returning failure/null or stale user)
            authGateB.completeExceptionally(FirebaseAuthInvalidCredentialsException("cancelled", "cancelled"))
            awaitCondition { !remoteDataSource.coordinatorRef.isAuthOperationInFlight() }

            // Transitional PendingAuthSession(A) MUST already be cleaned up before A returns from Firestore!
            assertNull(authBackend.currentUser)
            assertNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())

            serverAGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))
            val outcomeA = loginADeferred.await()
            assertTrue(outcomeA is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (outcomeA as AuthOutcome.Failure).reason)
            assertNull(authBackend.currentUser)
            assertNull(sessionProvider.getCurrentSession())
            assertNull(userRepo.getUser("supa001"))
        }

        // Subcase A2: Exact critical audit race — A stuck inside FirebaseAuth Task, B queued behind authCallMutex,
        // B's caller coroutine cancelled BEFORE B enters FirebaseAuth, then A completes FirebaseAuth Task.
        val authGateA2 = authBackend.prepareSignInGate("emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")
        authBackend.signInCallHistory.clear()

        coroutineScope {
            val loginA2Deferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            val jobB2 = launch {
                authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true)
            }
            delay(40L) // B2 is waiting on authCallMutex with newer operationSeq

            // Cancel B2 BEFORE B2 ever enters FirebaseAuth
            jobB2.cancel()
            withTimeout(1_000L) { jobB2.join() }
            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))

            // Now A2's delayed FirebaseAuth Task succeeds
            authGateA2.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))
            val resA2 = withTimeout(2_000L) { loginA2Deferred.await() }

            awaitCondition { !remoteDataSource.coordinatorRef.isAuthOperationInFlight() }
            assertTrue(resA2 is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (resA2 as AuthOutcome.Failure).reason)
            // B2 never entered Firebase, AND A2 was cleaned up so it did NOT remain lingering as currentUser!
            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))
            assertNull(authBackend.currentUser)
            assertNull(sessionProvider.getCurrentSession())
            assertNull(userRepo.getUser("supa001"))
        }
    }

    @Test
    fun `B - newer operation B failing with INVALID_CREDENTIALS cleans up transitional A while preserving prior committed User0`() = runBlocking {
        // Part 1: Transitional PendingAuthSession(A) in Source.SERVER, newer B fails INVALID_CREDENTIALS -> A cleaned up!
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        val serverAGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            profileSource.awaitFetchStarted("supa001")
            assertEquals("uid_sup_a", authBackend.currentUser?.uid)
            assertNotNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())

            authBackend.nextSignInHook["emp.supb002@system.internal"] = {
                throw FirebaseAuthInvalidCredentialsException("ERROR_WRONG_PASSWORD", "Invalid password")
            }
            val resB = authRepo.login("supb002", "wrongpass", rememberEmployeeId = true, keepSignedIn = true)
            assertTrue(resB is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.INVALID_CREDENTIALS, (resB as AuthOutcome.Failure).reason)

            // Transitional A MUST have been cleaned up; never lingers as currentUser
            assertNull(authBackend.currentUser)
            assertNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())

            serverAGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))
            val resA = loginADeferred.await()
            assertTrue(resA is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (resA as AuthOutcome.Failure).reason)
            assertNull(authBackend.currentUser)
            assertNull(sessionProvider.getCurrentSession())
            assertNull(userRepo.getUser("supa001"))
        }

        // Part 2: A stuck inside FirebaseAuth, B queued behind authCallMutex, A finishes FirebaseAuth, then B fails INVALID_CREDENTIALS
        val authGateA2 = authBackend.prepareSignInGate("emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001")
        coroutineScope {
            val loginA2Deferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            authBackend.nextSignInHook["emp.supb002@system.internal"] = {
                throw FirebaseAuthInvalidCredentialsException("ERROR_WRONG_PASSWORD", "Invalid password")
            }
            val loginB2Deferred = async {
                authRepo.login("supb002", "wrongpass", rememberEmployeeId = false, keepSignedIn = true)
            }
            delay(40L)

            authGateA2.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))
            val resA2 = withTimeout(2_000L) { loginA2Deferred.await() }
            val resB2 = withTimeout(2_000L) { loginB2Deferred.await() }

            assertTrue(resA2 is AuthOutcome.Failure)
            assertTrue(resB2 is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.INVALID_CREDENTIALS, (resB2 as AuthOutcome.Failure).reason)
            assertNull(authBackend.currentUser)
            assertNull(sessionProvider.getCurrentSession())
        }

        // Part 3: Previously committed stable session User0 MUST NOT be torn down when a new login(B) fails INVALID_CREDENTIALS!
        authBackend.accounts["emp.sup000@system.internal"] = AuthBackendUser("uid_sup_0", "emp.sup000@system.internal")
        profileSource.profiles["sup000"] = userSnapshot(uid = "uid_sup_0", employeeId = "sup000", administrationId = "admin_0")
        val login0 = authRepo.login("sup000", "pass123", rememberEmployeeId = true, keepSignedIn = true)
        assertTrue(login0 is AuthOutcome.Success)
        assertNotNull(remoteDataSource.coordinatorRef.currentCommittedSessionForTesting())
        assertNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())

        val visit0 = makeVisit(visitId = "visit_user0_stable", uid = "uid_sup_0", employeeId = "sup000", administrationId = "admin_0")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visit0))
        val signOutCountBeforeFailedB = authBackend.signOutCount

        authBackend.nextSignInHook["emp.supb002@system.internal"] = {
            throw FirebaseAuthInvalidCredentialsException("ERROR_WRONG_PASSWORD", "Wrong password")
        }
        val failedB = authRepo.login("supb002", "wrong", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(failedB is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.INVALID_CREDENTIALS, (failedB as AuthOutcome.Failure).reason)

        // Committed User0 and its prior visit MUST remain completely intact!
        assertEquals(signOutCountBeforeFailedB, authBackend.signOutCount)
        assertEquals("uid_sup_0", authBackend.currentUser?.uid)
        assertEquals("uid_sup_0", sessionProvider.getCurrentSession()?.uid)
        assertNotNull(userRepo.getUser("sup000"))
        assertEquals(1, supervisionRepo.getVisits().first().size)
    }

    @Test
    fun `C - cancelling B before Firebase then starting C leaves C active without A or B hijacking or signing out C`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        authBackend.accounts["emp.supc003@system.internal"] = AuthBackendUser("uid_sup_c", "emp.supc003@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")
        profileSource.profiles["supc003"] = userSnapshot(uid = "uid_sup_c", employeeId = "supc003", administrationId = "admin_c")

        val authGateA = authBackend.prepareSignInGate("emp.supa001@system.internal")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = false)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            val jobB = launch {
                authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = false)
            }
            delay(30L)
            jobB.cancel()
            withTimeout(1_000L) { jobB.join() }

            val loginCDeferred = async {
                authRepo.login("supc003", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            delay(40L)

            // Let A finish FirebaseAuth -> A gets rejected & cleaned; B skips Firebase; C logs in & verifies
            authGateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))

            val resA = withTimeout(2_000L) { loginADeferred.await() }
            val resC = withTimeout(2_000L) { loginCDeferred.await() }

            assertTrue(resA is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.UID_MISMATCH, (resA as AuthOutcome.Failure).reason)
            assertTrue(resC is AuthOutcome.Success)
            val cProof = (resC as AuthOutcome.Success).verificationState as AuthVerificationState.ServerVerified

            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))
            assertEquals("uid_sup_c", authBackend.currentUser?.uid)
            val liveSession = sessionProvider.getCurrentSession()
            assertNotNull(liveSession)
            assertEquals("uid_sup_c", liveSession!!.uid)
            assertEquals(cProof.sessionEpoch, liveSession.sessionEpoch)
            assertNull(userRepo.getUser("supa001"))
            assertNull(userRepo.getUser("supb002"))
            assertNotNull(userRepo.getUser("supc003"))
            assertEquals("supc003", authRepo.getRememberedEmployeeId())
            assertTrue(authRepo.isKeepSignedInEnabled())
        }
    }

    @Test
    fun `D - transitional PendingAuthSession blocks SupervisionRepositoryImpl saveVisit even with cached Room user`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")

        // First establish a verified login so UserEntity(A) and a prior visit are legitimately cached in Room
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true) is AuthOutcome.Success)
        val priorVisit = makeVisit(visitId = "visit_prior_a_d", uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(priorVisit))
        authRepo.signOut()
        assertNotNull(userRepo.getUser("supa001")) // Room profile still exists locally

        // Start a new login(A) and suspend at Source.SERVER -> PendingAuthSession(A) is active, NOT yet verified
        val serverAGate = profileSource.prepareFetchGate("supa001")
        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            profileSource.awaitFetchStarted("supa001")

            assertEquals("uid_sup_a", authBackend.currentUser?.uid)
            assertNotNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())

            // Session provider MUST block transitional A despite non-null FirebaseAuth.currentUser and cached Room UserEntity!
            assertEquals(
                AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.PENDING_VERIFICATION),
                sessionProvider.getSessionSnapshot()
            )
            assertNull(sessionProvider.getCurrentSession())

            // saveVisit MUST reject transitional A without altering or deleting priorVisit
            val rejectedDuringPending = supervisionRepo.saveVisit(
                makeVisit(visitId = "visit_blocked_pending_d", uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
            )
            assertTrue(rejectedDuringPending is SaveVisitResult.Rejected)
            assertEquals(
                SaveVisitFailureReason.PENDING_AUTH_VERIFICATION,
                (rejectedDuringPending as SaveVisitResult.Rejected).reason
            )
            assertEquals(listOf("visit_prior_a_d"), supervisionRepo.getVisits().first().map { it.visitId })

            // Also while B starts inside FirebaseAuth, saveVisit MUST reject with AUTH_OPERATION_IN_PROGRESS
            val authGateB = authBackend.prepareSignInGate("emp.supb002@system.internal")
            val jobB = launch {
                authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = false)
            }
            authBackend.awaitSignInStarted("emp.supb002@system.internal")

            val rejectedDuringInFlight = supervisionRepo.saveVisit(
                makeVisit(visitId = "visit_blocked_inflight_d", uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
            )
            assertTrue(rejectedDuringInFlight is SaveVisitResult.Rejected)
            assertEquals(
                SaveVisitFailureReason.AUTH_OPERATION_IN_PROGRESS,
                (rejectedDuringInFlight as SaveVisitResult.Rejected).reason
            )

            // Unwind cleanly
            authGateB.completeExceptionally(FirebaseAuthInvalidCredentialsException("invalid", "invalid"))
            jobB.join()
            serverAGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))
            val resA = loginADeferred.await()
            assertTrue(resA is AuthOutcome.Failure)
            // Prior visit remains completely intact
            assertEquals(listOf("visit_prior_a_d"), supervisionRepo.getVisits().first().map { it.visitId })
        }
    }

    @Test
    fun `E - verifyActiveSession and verifyCurrentSession reject transitional PendingAuthSession without minting proof or saving Room`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        val serverAGate = profileSource.prepareFetchGate("supa001")

        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            profileSource.awaitFetchStarted("supa001")
            assertEquals("uid_sup_a", authBackend.currentUser?.uid)

            // Both verifyCurrentSession and verifyActiveSession MUST reject transitional session A
            val directVerify = remoteDataSource.verifyCurrentSession()
            assertTrue(directVerify is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.AUTH_OPERATION_IN_PROGRESS, (directVerify as AuthOutcome.Failure).reason)

            val repoVerify = authRepo.verifyActiveSession()
            assertTrue(repoVerify is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.AUTH_OPERATION_IN_PROGRESS, (repoVerify as AuthOutcome.Failure).reason)
            assertNull(userRepo.getUser("supa001"))

            // Now B waits in authCallMutex too
            val authGateB = authBackend.prepareSignInGate("emp.supb002@system.internal")
            val jobB = launch {
                authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = false)
            }
            authBackend.awaitSignInStarted("emp.supb002@system.internal")

            val repoVerifyWhileB = authRepo.verifyActiveSession()
            assertTrue(repoVerifyWhileB is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.AUTH_OPERATION_IN_PROGRESS, (repoVerifyWhileB as AuthOutcome.Failure).reason)
            assertNull(userRepo.getUser("supa001"))

            authGateB.completeExceptionally(FirebaseAuthInvalidCredentialsException("invalid", "invalid"))
            jobB.join()
            serverAGate.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001"))
            val resA = loginADeferred.await()
            assertTrue(resA is AuthOutcome.Failure)
            assertNull(userRepo.getUser("supa001"))
        }
    }

    @Test
    fun `F - Offline Trust allows local saveVisit when verified and offline without unstable auth and blocks when auth operation pending`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")

        // Verified login online
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true) is AuthOutcome.Success)

        // Network goes offline -> verifyActiveSession produces OfflineCached, and saveVisit MUST SUCCEED
        profileSource.nextFetchHook["supa001"] = {
            throw FirebaseFirestoreException("Offline", FirebaseFirestoreException.Code.UNAVAILABLE)
        }
        val offlineVerify = authRepo.verifyActiveSession()
        assertTrue(offlineVerify is AuthOutcome.Success)
        assertEquals(AuthVerificationState.OfflineCached, (offlineVerify as AuthOutcome.Success).verificationState)

        val offlineVisit1 = makeVisit(visitId = "visit_offline_trust_ok", uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(offlineVisit1))
        assertEquals(1, supervisionRepo.getVisits().first().size)

        // Now an unstable/conflicting auth operation B begins while offline -> local saveVisit MUST BE BLOCKED!
        val authGateB = authBackend.prepareSignInGate("emp.supb002@system.internal")
        coroutineScope {
            val jobB = launch {
                authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = false)
            }
            authBackend.awaitSignInStarted("emp.supb002@system.internal")

            val blockedDuringConflict = supervisionRepo.saveVisit(
                makeVisit(visitId = "visit_offline_trust_blocked", uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
            )
            assertTrue(blockedDuringConflict is SaveVisitResult.Rejected)
            assertEquals(
                SaveVisitFailureReason.AUTH_OPERATION_IN_PROGRESS,
                (blockedDuringConflict as SaveVisitResult.Rejected).reason
            )

            authGateB.completeExceptionally(FirebaseNetworkException("Offline"))
            jobB.join()
        }

        // Prior offline visit remains intact and saved count stays 1; after B settles as network failure on committed User0, User0 can still save offline!
        assertEquals(listOf("visit_offline_trust_ok"), supervisionRepo.getVisits().first().map { it.visitId })
        val offlineVisit2 = makeVisit(visitId = "visit_offline_trust_ok_2", uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a", assignmentId = "assign_a2")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(offlineVisit2))
        assertEquals(2, supervisionRepo.getVisits().first().size)
    }

    @Test
    fun `G - signOut during hung FirebaseAuth Task returns OperationInProgress without deadlocking repoMutex or breaking newer login`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val boundedRemote = AuthRemoteDataSource(
            authClient = authBackend,
            profileSource = profileSource,
            sessionTracker = sessionTracker,
            authCallWaitTimeoutMillis = 200L
        )
        val boundedRepo = AuthRepositoryImpl(
            remoteDataSource = boundedRemote,
            userRepository = userRepo,
            authPreferences = authPrefs
        )

        try {
            // Case 1: Hung FirebaseAuth signIn(A), then signOut() must return OperationInProgress cleanly without holding repoMutex
            val gateA1 = authBackend.prepareSignInGate("emp.supa001@system.internal")
            val loginA1 = async {
                boundedRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            val signOutRes = withTimeout(1_000L) {
                boundedRepo.signOut()
            }
            assertTrue(
                "Expected OperationInProgress when Firebase Task is still hung, got $signOutRes",
                signOutRes is SignOutResult.OperationInProgress
            )
            assertFalse(boundedRepo.isKeepSignedInEnabled())

            // repoMutex MUST NOT be stuck — verifyActiveSession acquires repoMutex and returns promptly!
            val verifyWhileHung = withTimeout(500L) {
                boundedRepo.verifyActiveSession()
            }
            assertTrue(verifyWhileHung is AuthOutcome.Failure)
            assertEquals(AuthFailureReason.AUTH_OPERATION_IN_PROGRESS, (verifyWhileHung as AuthOutcome.Failure).reason)

            // Let A1 settle -> reserved background signOut executes cleanup
            gateA1.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))
            val resA1 = withTimeout(2_000L) { loginA1.await() }
            assertTrue(resA1 is AuthOutcome.Failure)
            awaitCondition { !boundedRemote.coordinatorRef.isAuthOperationInFlight() }
            assertNull(authBackend.currentUser)

            // Case 2: Hung A2 -> signOut() returns OperationInProgress -> newer login B starts on SAME coordinator before A2 finishes ->
            // old reserved signOut runs before B and NEVER tears down B's newer session!
            val gateA2 = authBackend.prepareSignInGate("emp.supa001@system.internal")
            val loginA2 = async {
                boundedRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")

            val signOutRes2 = withTimeout(1_000L) { boundedRepo.signOut() }
            assertTrue(signOutRes2 is SignOutResult.OperationInProgress)

            val loginBDeferred = async {
                boundedRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            delay(30L)

            gateA2.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))
            val resA2 = withTimeout(2_000L) { loginA2.await() }
            val resB = withTimeout(2_000L) { loginBDeferred.await() }
            awaitCondition { !boundedRemote.coordinatorRef.isAuthOperationInFlight() }

            assertTrue(resA2 is AuthOutcome.Failure)
            assertTrue(resB is AuthOutcome.Success)
            assertEquals("uid_sup_b", authBackend.currentUser?.uid)
            assertEquals("uid_sup_b", sessionProvider.getCurrentSession()?.uid)
            assertNotNull(userRepo.getUser("supb002"))
        } finally {
            boundedRemote.dispose()
        }
    }

    @Test
    fun `H - bypass scanner negative tests catch arbitrary variable names wildcard imports Java calls and wrong scope inside AuthRemoteDataSource`() {
        val tempRoot = Files.createTempDirectory("firebase_auth_bypass_scanner_test").toFile()
        try {
            // 1. Safe comments & string literals MUST NOT trigger false positives, whereas code after /* ... */ MUST trigger
            val commentsAndStringsDir = File(tempRoot, "case_comments_only").apply { mkdirs() }
            File(commentsAndStringsDir, "SafeNotes.kt").writeText(
                """
                package com.example.safe
                class SafeNotes {
                    // val x = FirebaseAuth.getInstance().signInWithEmailAndPassword("a", "b")
                    /* auth.signOut() */
                    fun label(): String = "mySdk.signInWithCredential(cred)"
                }
                """.trimIndent()
            )
            assertTrue(FirebaseAuthBypassScanner.scanSourceRoot(commentsAndStringsDir).violations.isEmpty())

            // 2. Arbitrary variable name + signInWithCredential in Kotlin
            val weirdVarDir = File(tempRoot, "case_weird_var").apply { mkdirs() }
            File(weirdVarDir, "SneakyAuth.kt").writeText(
                """
                package com.example.sneaky
                import com.google.firebase.auth.FirebaseAuth
                class SneakyAuth {
                    fun bypass(cred: Any) {
                        val customVar99 = FirebaseAuth.getInstance()
                        customVar99.signInWithCredential(cred)
                    }
                }
                """.trimIndent()
            )
            val weirdViolations = FirebaseAuthBypassScanner.scanSourceRoot(weirdVarDir).violations
            assertTrue("Expected sneaky variable signInWithCredential to be caught", weirdViolations.any { it.contains("signInWithCredential") && it.contains("SneakyAuth.kt") })

            // 3. Wildcard import + arbitrary variable signOut() + commented trap followed by real call
            val wildcardDir = File(tempRoot, "case_wildcard").apply { mkdirs() }
            File(wildcardDir, "WildcardBypass.kt").writeText(
                """
                package com.example.sneaky
                import com.google.firebase.auth.*
                class WildcardBypass {
                    fun run(x: Any) {
                        /* safe comment */ x.signOut()
                    }
                }
                """.trimIndent()
            )
            val wildcardViolations = FirebaseAuthBypassScanner.scanSourceRoot(wildcardDir).violations
            assertTrue("Expected wildcard com.google.firebase.auth.* to be caught", wildcardViolations.any { it.contains("WildcardBypass.kt") })
            assertTrue("Expected x.signOut() to be caught", wildcardViolations.any { it.contains("signOut") })

            // 4. Firebase.auth + signInAnonymously + createUserWithEmailAndPassword
            val ktxDir = File(tempRoot, "case_ktx").apply { mkdirs() }
            File(ktxDir, "KtxBypass.kt").writeText(
                """
                package com.example.sneaky
                import com.google.firebase.Firebase
                class KtxBypass {
                    fun go() {
                        Firebase.auth.signInAnonymously()
                        Firebase.auth.createUserWithEmailAndPassword("a@b.c", "123456")
                    }
                }
                """.trimIndent()
            )
            val ktxViolations = FirebaseAuthBypassScanner.scanSourceRoot(ktxDir).violations
            assertTrue(ktxViolations.any { it.contains("Firebase.auth") })
            assertTrue(ktxViolations.any { it.contains("signInAnonymously") })
            assertTrue(ktxViolations.any { it.contains("createUserWithEmailAndPassword") })

            // 5. Java file calling updateCurrentUser and signInWithCustomToken
            val javaDir = File(tempRoot, "case_java").apply { mkdirs() }
            File(javaDir, "JavaAuthBypass.java").writeText(
                """
                package com.example.sneaky;
                import com.google.firebase.auth.FirebaseAuth;
                public class JavaAuthBypass {
                    public void bypass(Object u) {
                        FirebaseAuth fb = FirebaseAuth.getInstance();
                        fb.updateCurrentUser(null);
                        fb.signInWithCustomToken("tok");
                    }
                }
                """.trimIndent()
            )
            val javaViolations = FirebaseAuthBypassScanner.scanSourceRoot(javaDir).violations
            assertTrue("Expected Java file to be scanned and violations reported", javaViolations.any { it.contains("JavaAuthBypass.java") })
            assertTrue(javaViolations.any { it.contains("updateCurrentUser") })
            assertTrue(javaViolations.any { it.contains("signInWithCustomToken") })

            // 6. Filename AuthRemoteDataSource.kt MUST NOT grant whole-file exemption outside class FirebaseAuthBackendClient!
            val wrongScopeDir = File(tempRoot, "case_wrong_scope").apply { mkdirs() }
            val remoteSubDir = File(wrongScopeDir, "data/remote").apply { mkdirs() }
            File(remoteSubDir, "AuthRemoteDataSource.kt").writeText(
                """
                package com.example.data.remote
                import com.google.firebase.auth.FirebaseAuth
                internal class FirebaseAuthBackendClient(private val auth: FirebaseAuth) {
                    fun signInWithEmailAndPassword(email: String, password: String) {
                        auth.signInWithEmailAndPassword(email, password)
                    }
                    fun signOut() {
                        auth.signOut()
                    }
                }
                class AuthRemoteDataSource(private val auth: FirebaseAuth) {
                    fun sneakyDirectCall(email: String, password: String) {
                        auth.signInWithEmailAndPassword(email, password)
                        auth.signOut()
                    }
                }
                """.trimIndent()
            )
            val scopeViolations = FirebaseAuthBypassScanner.scanSourceRoot(wrongScopeDir).violations
            assertTrue(
                "Expected AuthRemoteDataSource.kt outside FirebaseAuthBackendClient to fail, got $scopeViolations",
                scopeViolations.any { it.contains("AuthRemoteDataSource.kt") }
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun `I - cancelling signIn before acquiring stateMutex does not decrement active endSdkMutation counter`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        val authGateA = authBackend.prepareSignInGate("emp.supa001@system.internal")
        val stateMutexGate = CompletableDeferred<Unit>()

        coroutineScope {
            // 1. Start A and suspend inside FirebaseAuth Task (inFlightAuthOpsCount == 1)
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supa001@system.internal")
            assertEquals(1, sessionTracker.inFlightAuthOpsCountForTesting())
            assertTrue(remoteDataSource.coordinatorRef.isAuthOperationInFlight())

            // 2. Contend stateMutex, then launch signIn B so B suspends BEFORE acquiring stateMutex
            val mutexHolderJob = launch {
                remoteDataSource.coordinatorRef.holdStateMutexForTesting(stateMutexGate)
            }
            delay(20L)

            val jobB = launch {
                authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = false)
            }
            delay(30L)

            // 3. Cancel B while B is waiting to acquire stateMutex (before beginSdkMutation())
            jobB.cancel()
            withTimeout(1_000L) { jobB.join() }

            // Release stateMutex and verify A's in-flight SDK mutation counter was NOT decremented!
            stateMutexGate.complete(Unit)
            mutexHolderJob.join()

            assertEquals(1, sessionTracker.inFlightAuthOpsCountForTesting())
            assertTrue(remoteDataSource.coordinatorRef.isAuthOperationInFlight())
            assertEquals(
                AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS),
                sessionProvider.getSessionSnapshot()
            )
            assertFalse(authBackend.signInCallHistory.contains("emp.supb002@system.internal"))

            // 4. Complete A -> counter returns cleanly to 0
            authGateA.complete(AuthBackendUser("uid_sup_a", "emp.supa001@system.internal"))
            val resA = withTimeout(2_000L) { loginADeferred.await() }
            assertTrue(resA is AuthOutcome.Success)
            assertEquals(0, sessionTracker.inFlightAuthOpsCountForTesting())
            assertFalse(remoteDataSource.coordinatorRef.isAuthOperationInFlight())
        }
    }

    @Test
    fun `J - confirmSessionVerified does not promote session before Room user save completes or when Room save fails`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")

        val saveStarted = CompletableDeferred<Unit>()
        val saveGate = CompletableDeferred<Unit>()
        var failNextSave = false

        val controlledUserRepo = object : UserRepository {
            override suspend fun getUser(employeeId: String): User? = userRepo.getUser(employeeId)

            override suspend fun saveVerifiedUser(verifiedUser: ServerVerifiedUser) {
                if (failNextSave) {
                    failNextSave = false
                    throw IllegalStateException("Simulated Room persistence failure")
                }
                if (!saveStarted.isCompleted) {
                    saveStarted.complete(Unit)
                }
                saveGate.await()
                userRepo.saveVerifiedUser(verifiedUser)
            }

            override suspend fun updateLocalVerificationFlags(
                employeeId: String,
                isActive: Boolean?,
                isApproved: Boolean?
            ) {
                userRepo.updateLocalVerificationFlags(employeeId, isActive, isApproved)
            }

            override fun getUsers(
                roleFilter: UserRole?,
                administrationFilter: String?
            ): kotlinx.coroutines.flow.Flow<List<User>> =
                userRepo.getUsers(roleFilter, administrationFilter)

            override suspend fun refreshUsers(): Result<Unit> = userRepo.refreshUsers()
        }

        val controlledAuthRepo = AuthRepositoryImpl(
            remoteDataSource = remoteDataSource,
            userRepository = controlledUserRepo,
            authPreferences = authPrefs
        )
        val controlledSupervisionRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = controlledUserRepo,
            authSessionProvider = sessionProvider
        )

        // Subcase 1: While saveVerifiedUser is suspended, session MUST stay PENDING_VERIFICATION (not committed/authenticated)
        coroutineScope {
            val loginDeferred = async {
                controlledAuthRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            saveStarted.await()

            assertNotNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())
            assertNull(remoteDataSource.coordinatorRef.currentCommittedSessionForTesting())
            assertEquals(
                AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.PENDING_VERIFICATION),
                sessionProvider.getSessionSnapshot()
            )
            assertNull(sessionProvider.getCurrentSession())
            assertNull(userRepo.getUser("supa001"))

            val blockedSave = controlledSupervisionRepo.saveVisit(
                makeVisit(visitId = "visit_before_room_user", uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
            )
            assertTrue(blockedSave is SaveVisitResult.Rejected)
            assertEquals(SaveVisitFailureReason.PENDING_AUTH_VERIFICATION, (blockedSave as SaveVisitResult.Rejected).reason)

            // Release Room save -> now confirmSessionVerified promotes session and saveVisit succeeds
            saveGate.complete(Unit)
            val loginOutcome = loginDeferred.await()
            assertTrue(loginOutcome is AuthOutcome.Success)
            assertNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())
            assertNotNull(remoteDataSource.coordinatorRef.currentCommittedSessionForTesting())
            assertNotNull(sessionProvider.getCurrentSession())
            assertNotNull(userRepo.getUser("supa001"))
            assertEquals(
                SaveVisitResult.Success,
                controlledSupervisionRepo.saveVisit(
                    makeVisit(visitId = "visit_after_room_user", uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
                )
            )
        }

        // Subcase 2: If Room saveVerifiedUser throws, session MUST NOT be confirmed/authenticated and FirebaseAuth is cleaned up
        authRepo.signOut()
        failNextSave = true
        val failedOutcome = controlledAuthRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
        assertTrue(failedOutcome is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (failedOutcome as AuthOutcome.Failure).reason)
        assertNull(remoteDataSource.coordinatorRef.currentCommittedSessionForTesting())
        assertNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())
        assertNull(authBackend.currentUser)
        assertNull(sessionProvider.getCurrentSession())
        assertFalse(controlledAuthRepo.isKeepSignedInEnabled())
    }

    @Test
    fun `K - restorePersistentSession does not call safeSignOut during AUTH_OPERATION_IN_PROGRESS or newer login`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        authBackend.accounts["emp.supb002@system.internal"] = AuthBackendUser("uid_sup_b", "emp.supb002@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        profileSource.profiles["supb002"] = userSnapshot(uid = "uid_sup_b", employeeId = "supb002", administrationId = "admin_b")

        // Subcase 1: keepSignedIn=false while a newer login B is in-flight inside FirebaseAuth (AUTH_OPERATION_IN_PROGRESS)
        val authGateB = authBackend.prepareSignInGate("emp.supb002@system.internal")
        coroutineScope {
            val loginBDeferred = async {
                authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supb002@system.internal")
            val signOutsBeforeRestore = authBackend.signOutCount

            val restoreDuringInFlight = authRepo.restorePersistentSession()
            assertTrue(restoreDuringInFlight is AuthOutcome.Failure)
            assertEquals(
                AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
                (restoreDuringInFlight as AuthOutcome.Failure).reason
            )
            // MUST NOT call safeSignOut() or bump signOutCounter to kill login B!
            assertEquals(signOutsBeforeRestore, authBackend.signOutCount)

            authGateB.complete(AuthBackendUser("uid_sup_b", "emp.supb002@system.internal"))
            val loginBRes = withTimeout(2_000L) { loginBDeferred.await() }
            assertTrue(loginBRes is AuthOutcome.Success)
            assertEquals("uid_sup_b", authBackend.currentUser?.uid)
            assertEquals("uid_sup_b", sessionProvider.getCurrentSession()?.uid)
        }

        // Subcase 2: keepSignedIn=false while a newer login A is waiting on Source.SERVER (PENDING_VERIFICATION)
        authRepo.signOut()
        assertFalse(authRepo.isKeepSignedInEnabled())
        val serverGateA = profileSource.prepareFetchGate("supa001")
        coroutineScope {
            val loginADeferred = async {
                authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            profileSource.awaitFetchStarted("supa001")
            val signOutsBeforeRestore = authBackend.signOutCount

            val restoreDuringPending = authRepo.restorePersistentSession()
            assertTrue(restoreDuringPending is AuthOutcome.Failure)
            assertEquals(
                AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
                (restoreDuringPending as AuthOutcome.Failure).reason
            )
            assertEquals(signOutsBeforeRestore, authBackend.signOutCount)
            assertEquals("uid_sup_a", authBackend.currentUser?.uid)

            serverGateA.complete(userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a"))
            val loginARes = withTimeout(2_000L) { loginADeferred.await() }
            assertTrue(loginARes is AuthOutcome.Success)
            assertEquals("uid_sup_a", sessionProvider.getCurrentSession()?.uid)
        }

        // Subcase 3: Even if restorePersistentSession observed an old Authenticated(A, epoch1) with keepSignedIn=false,
        // safeSignOutIfMatches refuses to tear down or supersede an overlapping newer login B!
        authRepo.signOut()
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false) is AuthOutcome.Success)
        val oldEpochA = sessionProvider.getCurrentSession()!!.sessionEpoch
        assertFalse(authRepo.isKeepSignedInEnabled())

        val authGateB2 = authBackend.prepareSignInGate("emp.supb002@system.internal")
        coroutineScope {
            val loginB2Deferred = async {
                authRepo.login("supb002", "pass123", rememberEmployeeId = true, keepSignedIn = true)
            }
            authBackend.awaitSignInStarted("emp.supb002@system.internal")
            val signOutsBeforeStale = authBackend.signOutCount

            val staleSignOutAttempt = remoteDataSource.safeSignOutIfMatches(
                expectedUid = "uid_sup_a",
                expectedEmail = "emp.supa001@system.internal",
                expectedSessionEpoch = oldEpochA
            )
            assertFalse(staleSignOutAttempt)
            assertEquals(signOutsBeforeStale, authBackend.signOutCount)

            authGateB2.complete(AuthBackendUser("uid_sup_b", "emp.supb002@system.internal"))
            val loginB2Res = withTimeout(2_000L) { loginB2Deferred.await() }
            assertTrue(loginB2Res is AuthOutcome.Success)
            assertEquals("uid_sup_b", authBackend.currentUser?.uid)
            assertEquals("uid_sup_b", sessionProvider.getCurrentSession()?.uid)
        }
    }

    @Test
    fun `L - bypass scanner computeClassScopesPerLine handles bodyless data class without leaking scope`() {
        val tempRoot = Files.createTempDirectory("firebase_auth_bypass_dataclass_scope_test").toFile()
        try {
            // 1. Bodyless data class named FirebaseAuthBackendClient in AuthRemoteDataSource.kt MUST NOT grant scope exemption to following top-level functions!
            val spoofDir = File(tempRoot, "case_spoof_dataclass").apply { mkdirs() }
            val spoofRemoteDir = File(spoofDir, "data/remote").apply { mkdirs() }
            File(spoofRemoteDir, "AuthRemoteDataSource.kt").writeText(
                """
                package com.example.data.remote
                import com.google.firebase.auth.FirebaseAuth
                internal data class FirebaseAuthBackendClient(
                    val uid: String,
                    val email: String?
                )
                fun sneakyTopLevel(auth: FirebaseAuth) {
                    auth.signInWithEmailAndPassword("a@b.c", "123")
                    auth.signOut()
                }
                """.trimIndent()
            )
            val spoofViolations = FirebaseAuthBypassScanner.scanSourceRoot(spoofDir).violations
            assertTrue(
                "Expected top-level sneaky function after bodyless data class to fail with <top-level>, got $spoofViolations",
                spoofViolations.any { it.contains("scope=<top-level>") && it.contains("signInWithEmailAndPassword") } &&
                    spoofViolations.any { it.contains("scope=<top-level>") && it.contains("signOut") }
            )

            // 2. Single-line bodyless data class & data class with lambda default parameter followed by top-level violation
            val topLevelDir = File(tempRoot, "case_bodyless_dataclass").apply { mkdirs() }
            File(topLevelDir, "BodylessDataClasses.kt").writeText(
                """
                package com.example.sneaky
                import com.google.firebase.auth.FirebaseAuth
                data class SimpleDto(val id: String)
                data class LambdaDefaultDto(val cb: () -> Unit = { })

                fun badAfterBodyless() {
                    FirebaseAuth.getInstance().signOut()
                }
                """.trimIndent()
            )
            val bodylessViolations = FirebaseAuthBypassScanner.scanSourceRoot(topLevelDir).violations
            assertTrue(
                "Expected <top-level> scope after bodyless data classes, got $bodylessViolations",
                bodylessViolations.any { it.contains("BodylessDataClasses.kt:7 (scope=<top-level>)") && it.contains("signOut") }
            )

            // 3. Bodyless data class inside a class MUST keep enclosing class scope for subsequent methods
            val nestedDir = File(tempRoot, "case_nested_dataclass").apply { mkdirs() }
            val nestedRemoteDir = File(nestedDir, "data/remote").apply { mkdirs() }
            File(nestedRemoteDir, "AuthRemoteDataSource.kt").writeText(
                """
                package com.example.data.remote
                import com.google.firebase.auth.FirebaseAuth
                class AuthRemoteDataSource(private val auth: FirebaseAuth) {
                    data class InnerDto(val id: String)
                    fun sneakyInOuter() {
                        auth.signOut()
                    }
                }
                """.trimIndent()
            )
            val nestedViolations = FirebaseAuthBypassScanner.scanSourceRoot(nestedDir).violations
            assertTrue(
                "Expected enclosing AuthRemoteDataSource scope (not InnerDto), got $nestedViolations",
                nestedViolations.any { it.contains("scope=AuthRemoteDataSource") && it.contains("signOut") } &&
                    nestedViolations.none { it.contains("scope=InnerDto") }
            )

            // 4. Data class WITH a body MUST assign its own scope inside { ... } and return to <top-level> after }
            val withBodyDir = File(tempRoot, "case_dataclass_with_body").apply { mkdirs() }
            File(withBodyDir, "DataClassWithBody.kt").writeText(
                """
                package com.example.sneaky
                import com.google.firebase.auth.FirebaseAuth
                data class WithBody(
                    val id: String
                ) {
                    fun insideBody(auth: FirebaseAuth) {
                        auth.signOut()
                    }
                }
                fun outsideBody(auth: FirebaseAuth) {
                    auth.signOut()
                }
                """.trimIndent()
            )
            val withBodyViolations = FirebaseAuthBypassScanner.scanSourceRoot(withBodyDir).violations
            assertTrue(
                "Expected WithBody scope inside body and <top-level> outside body, got $withBodyViolations",
                withBodyViolations.any { it.contains("scope=WithBody") && it.contains("signOut") } &&
                    withBodyViolations.any { it.contains("scope=<top-level>") && it.contains("signOut") }
            )
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    private object FirebaseAuthBypassScanner {
        val FORBIDDEN_AUTH_SDK_METHODS = setOf(
            "signInWithEmailAndPassword",
            "signInWithCredential",
            "signInAnonymously",
            "signInWithCustomToken",
            "signInWithEmailLink",
            "signInWithPhoneNumber",
            "startActivityForSignInWithProvider",
            "startActivityForSignInWithPendingResult",
            "createUserWithEmailAndPassword",
            "updateCurrentUser",
            "signOut",
            "applyActionCode",
            "confirmPasswordReset",
            "sendSignInLinkToEmail",
            "verifyPasswordResetCode",
            "sendPasswordResetEmail",
            "useEmulator",
            "setLanguageCode",
            "useAppLanguage"
        )

        private val FIREBASE_USER_MUTATING_METHODS = setOf(
            "updateEmail",
            "updatePassword",
            "updateProfile",
            "updatePhoneNumber",
            "verifyBeforeUpdateEmail",
            "reauthenticate",
            "reauthenticateAndRetrieveData",
            "linkWithCredential",
            "unlink",
            "sendEmailVerification"
        )

        private val NON_DECL_AUTH_METHODS = FORBIDDEN_AUTH_SDK_METHODS - "signOut"
        private val NON_DECL_METHOD_REGEX = Regex(
            """\.\s*(${NON_DECL_AUTH_METHODS.joinToString("|")})\s*\("""
        )
        private val SIGN_OUT_CALL_REGEX = Regex(
            """([A-Za-z0-9_.)\]]+)\s*\.\s*signOut\s*\("""
        )
        private val FIREBASE_USER_MUTATION_REGEX = Regex(
            """\.\s*(${FIREBASE_USER_MUTATING_METHODS.joinToString("|")})\s*\("""
        )
        private val FIREBASE_AUTH_REF_REGEX = Regex(
            """\b(?:com\.google\.firebase\.auth(?:\.ktx)?\.\*|com\.google\.firebase\.auth\.FirebaseAuth|com\.google\.firebase\.auth\.FirebaseUser|FirebaseAuth|FirebaseUser)\b|\bFirebase\s*\.\s*auth\b"""
        )
        private val WILDCARD_AUTH_IMPORT_REGEX = Regex(
            """com\.google\.firebase\.auth(?:\.ktx)?\.\*"""
        )
        private val FIREBASE_KTX_AUTH_REGEX = Regex(
            """\bFirebase\s*\.\s*auth\b"""
        )
        private val CLASS_HEADER_REGEX = Regex(
            """\b(?:class|interface|object)\s+([A-Za-z_][A-Za-z0-9_]*)\b"""
        )
        private val HEADER_CONTINUATION_START_REGEX = Regex(
            """^(?:\{|:|,|where\b|constructor\b|extends\b|implements\b|permits\b)"""
        )
        private val HEADER_CONTINUATION_END_REGEX = Regex(
            """(?::|,|where|constructor|extends|implements|permits)\s*$"""
        )

        data class ScanReport(
            val scannedFilesCount: Int,
            val violations: List<String>,
            val firebaseAuthBackendSignInCount: Int,
            val firebaseAuthBackendSignOutCount: Int,
            val coordinatorClientSignInCount: Int,
            val coordinatorClientSignOutCount: Int
        )

        fun scanSourceRoot(sourceRoot: File): ScanReport {
            val sourceFiles = sourceRoot.walkTopDown()
                .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
                .sortedBy { it.invariantSeparatorsPath }
                .toList()

            val violations = mutableListOf<String>()
            var backendSignInCount = 0
            var backendSignOutCount = 0
            var coordinatorSignInCount = 0
            var coordinatorSignOutCount = 0

            for (file in sourceFiles) {
                val relPath = file.relativeTo(sourceRoot).invariantSeparatorsPath
                val raw = file.readText()
                val stripped = stripCommentsAndStringsPreservingLines(raw)
                val lines = stripped.lines()
                val scopesPerLine = computeClassScopesPerLine(lines)

                val fileHasAuthImportOrRef = FIREBASE_AUTH_REF_REGEX.containsMatchIn(stripped)

                if (WILDCARD_AUTH_IMPORT_REGEX.containsMatchIn(stripped)) {
                    violations += "$relPath: wildcard com.google.firebase.auth.* import is forbidden"
                }
                if (FIREBASE_KTX_AUTH_REGEX.containsMatchIn(stripped)) {
                    violations += "$relPath: Firebase.auth accessor is forbidden outside coordinator/adapter"
                }

                lines.forEachIndexed { idx, line ->
                    val lineNo = idx + 1
                    val scope = scopesPerLine[idx]

                    // 1. Check all non-signOut FirebaseAuth SDK methods globally regardless of variable name
                    for (match in NON_DECL_METHOD_REGEX.findAll(line)) {
                        val method = match.groupValues[1]
                        val isAllowedBackend = relPath == "data/remote/AuthRemoteDataSource.kt" &&
                            scope == "FirebaseAuthBackendClient" &&
                            method == "signInWithEmailAndPassword"
                        val isAllowedCoordinator = relPath == "data/remote/AuthSdkOperationCoordinator.kt" &&
                            scope == "AuthSdkOperationCoordinator" &&
                            method == "signInWithEmailAndPassword" &&
                            line.substring(0, match.range.first).trimEnd().endsWith("authClient")

                        if (isAllowedBackend) {
                            backendSignInCount++
                        } else if (isAllowedCoordinator) {
                            coordinatorSignInCount++
                        } else {
                            violations += "$relPath:$lineNo (scope=$scope): uncoordinated SDK method '$method'"
                        }
                    }

                    // 2. Check all .signOut( calls globally regardless of variable name
                    for (match in SIGN_OUT_CALL_REGEX.findAll(line)) {
                        val receiver = match.groupValues[1].trim()
                        val isAllowedBackend = relPath == "data/remote/AuthRemoteDataSource.kt" &&
                            scope == "FirebaseAuthBackendClient" &&
                            receiver == "auth"
                        val isAllowedCoordinator = relPath == "data/remote/AuthSdkOperationCoordinator.kt" &&
                            scope == "AuthSdkOperationCoordinator" &&
                            receiver == "authClient"
                        val isAllowedUseCase = relPath == "domain/usecase/UseCases.kt" &&
                            scope == "SignOutUseCase" &&
                            receiver == "authRepository" &&
                            !fileHasAuthImportOrRef
                        val isAllowedRemoteDelegate = relPath == "data/remote/AuthRemoteDataSource.kt" &&
                            scope == "AuthRemoteDataSource" &&
                            receiver == "coordinator"

                        when {
                            isAllowedBackend -> backendSignOutCount++
                            isAllowedCoordinator -> coordinatorSignOutCount++
                            isAllowedUseCase || isAllowedRemoteDelegate -> Unit
                            else -> violations += "$relPath:$lineNo (scope=$scope): uncoordinated '$receiver.signOut()'"
                        }
                    }

                    // 3. Check FirebaseUser mutating methods globally (and require zero hits in auth files)
                    for (match in FIREBASE_USER_MUTATION_REGEX.findAll(line)) {
                        val method = match.groupValues[1]
                        violations += "$relPath:$lineNo (scope=$scope): uncoordinated FirebaseUser mutator '$method'"
                    }

                    // 4. Restrict FirebaseAuth / FirebaseUser symbol usage strictly by file + scope
                    if (FIREBASE_AUTH_REF_REGEX.containsMatchIn(line)) {
                        val allowedRef = when (relPath) {
                            "data/remote/AuthRemoteDataSource.kt" ->
                                scope == "<top-level>" ||
                                    scope == "FirebaseAuthBackendClient" ||
                                    (scope == "AuthRemoteDataSource" &&
                                        !line.contains("FirebaseAuth.getInstance") &&
                                        !line.contains(".currentUser"))
                            "data/remote/FirebaseAuthSessionProvider.kt" ->
                                (scope == "<top-level>" ||
                                    scope == "FirebaseAuthStateListenable" ||
                                    scope == "AuthSessionTracker" ||
                                    scope == "FirebaseAuthSessionProvider") &&
                                    !line.contains("FirebaseAuth.getInstance")
                            "data/remote/FirestoreErrorHandler.kt" ->
                                scope == "<top-level>" ||
                                    (scope == "FirestoreErrorHandler" && line.contains("FirebaseAuth.getInstance().currentUser"))
                            "di/AppContainer.kt" ->
                                scope == "<top-level>" ||
                                    (scope == "AppContainer" &&
                                        !line.contains(".signIn") &&
                                        !line.contains(".signOut"))
                            else -> false
                        }
                        if (!allowedRef) {
                            violations += "$relPath:$lineNo (scope=$scope): unauthorized FirebaseAuth/FirebaseUser reference"
                        }
                    }
                }
            }

            return ScanReport(
                scannedFilesCount = sourceFiles.size,
                violations = violations,
                firebaseAuthBackendSignInCount = backendSignInCount,
                firebaseAuthBackendSignOutCount = backendSignOutCount,
                coordinatorClientSignInCount = coordinatorSignInCount,
                coordinatorClientSignOutCount = coordinatorSignOutCount
            )
        }

        private fun computeClassScopesPerLine(lines: List<String>): List<String> {
            val result = ArrayList<String>(lines.size)
            var braceDepth = 0
            val scopeStack = ArrayDeque<Pair<String, Int>>() // (scopeName, depthEntered)
            var pendingClassName: String? = null
            var headerParenDepth = 0
            var headerAngleDepth = 0
            var expectingHeaderContinuation = false

            for (line in lines) {
                val trimmed = line.trim()
                if (pendingClassName != null &&
                    headerParenDepth == 0 &&
                    headerAngleDepth == 0 &&
                    trimmed.isNotEmpty() &&
                    !expectingHeaderContinuation &&
                    !HEADER_CONTINUATION_START_REGEX.containsMatchIn(trimmed)
                ) {
                    // Previous class/interface/object declaration had no `{ ... }` body (e.g. bodyless data class).
                    pendingClassName = null
                }

                val classMatch = CLASS_HEADER_REGEX.find(line)
                if (classMatch != null) {
                    pendingClassName = classMatch.groupValues[1]
                    headerParenDepth = 0
                    headerAngleDepth = 0
                    expectingHeaderContinuation = false
                }

                val currentScopeAtLineStart = scopeStack.lastOrNull()?.first
                    ?: pendingClassName
                    ?: "<top-level>"
                result += currentScopeAtLineStart

                val scanStartIndex = if (classMatch != null) classMatch.range.last + 1 else 0
                for (idx in line.indices) {
                    val ch = line[idx]
                    val inHeaderTail = pendingClassName != null && idx >= scanStartIndex

                    if (inHeaderTail) {
                        when (ch) {
                            '(' -> headerParenDepth++
                            ')' -> if (headerParenDepth > 0) headerParenDepth--
                            '<' -> if (headerParenDepth == 0) headerAngleDepth++
                            '>' -> if (headerParenDepth == 0 && headerAngleDepth > 0) headerAngleDepth--
                            ';' -> if (headerParenDepth == 0 && headerAngleDepth == 0) {
                                pendingClassName = null
                                expectingHeaderContinuation = false
                            }
                        }
                    }

                    if (ch == '{') {
                        braceDepth++
                        if (inHeaderTail && headerParenDepth == 0 && headerAngleDepth == 0) {
                            val pending = pendingClassName
                            if (pending != null) {
                                scopeStack.addLast(pending to braceDepth)
                                pendingClassName = null
                                expectingHeaderContinuation = false
                            }
                        }
                    } else if (ch == '}') {
                        while (scopeStack.isNotEmpty() && scopeStack.last().second >= braceDepth) {
                            scopeStack.removeLast()
                        }
                        braceDepth = (braceDepth - 1).coerceAtLeast(0)
                    }
                }

                if (pendingClassName != null &&
                    headerParenDepth == 0 &&
                    headerAngleDepth == 0 &&
                    trimmed.isNotEmpty()
                ) {
                    expectingHeaderContinuation = HEADER_CONTINUATION_END_REGEX.containsMatchIn(trimmed)
                }
            }
            return result
        }

        private fun stripCommentsAndStringsPreservingLines(input: String): String {
            val out = StringBuilder(input.length)
            var i = 0
            val n = input.length
            var blockCommentDepth = 0
            var inLineComment = false
            var inTripleQuote = false
            var inDoubleQuote = false
            var inCharQuote = false

            while (i < n) {
                val c = input[i]
                val next = if (i + 1 < n) input[i + 1] else '\u0000'

                when {
                    inLineComment -> {
                        if (c == '\n') {
                            inLineComment = false
                            out.append('\n')
                        } else {
                            out.append(' ')
                        }
                        i++
                    }

                    blockCommentDepth > 0 -> {
                        if (c == '/' && next == '*') {
                            blockCommentDepth++
                            out.append("  ")
                            i += 2
                        } else if (c == '*' && next == '/') {
                            blockCommentDepth--
                            out.append("  ")
                            i += 2
                        } else {
                            out.append(if (c == '\n') '\n' else ' ')
                            i++
                        }
                    }

                    inTripleQuote -> {
                        if (c == '"' && next == '"' && i + 2 < n && input[i + 2] == '"') {
                            inTripleQuote = false
                            out.append("   ")
                            i += 3
                        } else {
                            out.append(if (c == '\n') '\n' else ' ')
                            i++
                        }
                    }

                    inDoubleQuote -> {
                        if (c == '\\' && i + 1 < n) {
                            out.append("  ")
                            i += 2
                        } else if (c == '"') {
                            inDoubleQuote = false
                            out.append(' ')
                            i++
                        } else {
                            out.append(if (c == '\n') '\n' else ' ')
                            i++
                        }
                    }

                    inCharQuote -> {
                        if (c == '\\' && i + 1 < n) {
                            out.append("  ")
                            i += 2
                        } else if (c == '\'') {
                            inCharQuote = false
                            out.append(' ')
                            i++
                        } else {
                            out.append(if (c == '\n') '\n' else ' ')
                            i++
                        }
                    }

                    c == '/' && next == '/' -> {
                        inLineComment = true
                        out.append("  ")
                        i += 2
                    }

                    c == '/' && next == '*' -> {
                        blockCommentDepth = 1
                        out.append("  ")
                        i += 2
                    }

                    c == '"' && next == '"' && i + 2 < n && input[i + 2] == '"' -> {
                        inTripleQuote = true
                        out.append("   ")
                        i += 3
                    }

                    c == '"' -> {
                        inDoubleQuote = true
                        out.append(' ')
                        i++
                    }

                    c == '\'' -> {
                        inCharQuote = true
                        out.append(' ')
                        i++
                    }

                    else -> {
                        out.append(c)
                        i++
                    }
                }
            }
            return out.toString()
        }
    }

    private class FakeAuthStateListenable : AuthStateListenable {
        private val listeners = CopyOnWriteArrayList<(String?) -> Unit>()

        override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
            listeners.add(listener)
            return AutoCloseable {
                listeners.remove(listener)
            }
        }

        fun emit(uid: String?) {
            listeners.forEach { it.invoke(uid) }
        }

        fun activeListenerCount(): Int = listeners.size
    }

    private class ControllableAuthBackendClient(
        private val listenable: FakeAuthStateListenable
    ) : AuthBackendClient, AutoCloseable {
        val accounts = ConcurrentHashMap<String, AuthBackendUser>()
        val nextSignInHook = ConcurrentHashMap<String, suspend () -> AuthBackendUser?>()
        private val signInStartedSignals = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        private val backgroundTaskScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val tokenSeqGenerator = AtomicLong(0L)

        val activeSignInCount = AtomicInteger(0)
        val maxConcurrentSignInCount = AtomicInteger(0)
        val signInCallHistory = CopyOnWriteArrayList<String>()

        @Volatile
        override var currentUser: AuthBackendUser? = null
            private set

        @Volatile
        var currentSessionTokenVersion: Long? = null
            private set

        @Volatile
        var signOutCount: Int = 0
            private set

        fun setCurrentUserDirect(user: AuthBackendUser?) {
            currentUser = user
            currentSessionTokenVersion = if (user != null) tokenSeqGenerator.incrementAndGet() else null
            listenable.emit(user?.uid)
        }

        fun prepareSignInGate(email: String): CompletableDeferred<AuthBackendUser?> {
            val gate = CompletableDeferred<AuthBackendUser?>()
            signInStartedSignals[email] = CompletableDeferred()
            nextSignInHook[email] = { gate.await() }
            return gate
        }

        suspend fun awaitSignInStarted(email: String) {
            val deferred = signInStartedSignals.computeIfAbsent(email) { CompletableDeferred() }
            deferred.await()
        }

        override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser? {
            // Execute on detached backgroundTaskScope with NonCancellable semantics to faithfully model
            // real FirebaseAuth.signInWithEmailAndPassword().await() where caller coroutine cancellation
            // NEVER aborts the underlying FirebaseAuth network Task or prevents currentUser/AuthStateListener update.
            val taskResult = CompletableDeferred<Result<AuthBackendUser?>>()
            backgroundTaskScope.launch {
                val activeNow = activeSignInCount.incrementAndGet()
                maxConcurrentSignInCount.updateAndGet { prev -> maxOf(prev, activeNow) }
                signInCallHistory.add(email)
                signInStartedSignals.computeIfAbsent(email) { CompletableDeferred() }.complete(Unit)

                try {
                    val hook = nextSignInHook.remove(email)
                    val user = withContext(NonCancellable) {
                        if (hook != null) hook.invoke() else accounts[email]
                    }
                    if (user != null) {
                        val tokenVersion = tokenSeqGenerator.incrementAndGet()
                        currentUser = user
                        currentSessionTokenVersion = tokenVersion
                        listenable.emit(user.uid)
                    }
                    taskResult.complete(Result.success(user))
                } catch (t: Throwable) {
                    taskResult.complete(Result.failure(t))
                } finally {
                    activeSignInCount.decrementAndGet()
                }
            }
            return taskResult.await().getOrThrow()
        }

        override fun signOut() {
            signOutCount++
            currentUser = null
            currentSessionTokenVersion = null
            listenable.emit(null)
        }

        override fun close() {
            backgroundTaskScope.cancel()
        }
    }

    private class ControllableProfileServerSource : UserProfileServerSource {
        val profiles = ConcurrentHashMap<String, RemoteUserSnapshotData>()
        val nextFetchHook = ConcurrentHashMap<String, suspend () -> RemoteUserSnapshotData>()
        val queuedHooks = ConcurrentHashMap<String, ArrayDeque<suspend () -> RemoteUserSnapshotData>>()
        private val fetchStartedSignals = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

        val fetchCallHistory = CopyOnWriteArrayList<String>()

        fun prepareFetchGate(employeeId: String): CompletableDeferred<RemoteUserSnapshotData> {
            val gate = CompletableDeferred<RemoteUserSnapshotData>()
            fetchStartedSignals[employeeId] = CompletableDeferred()
            nextFetchHook[employeeId] = { gate.await() }
            return gate
        }

        suspend fun awaitFetchStarted(employeeId: String) {
            val deferred = fetchStartedSignals.computeIfAbsent(employeeId) { CompletableDeferred() }
            deferred.await()
        }

        override suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData {
            fetchCallHistory.add(employeeId)
            fetchStartedSignals.computeIfAbsent(employeeId) { CompletableDeferred() }.complete(Unit)
            val queued = queuedHooks[employeeId]?.let { queue ->
                synchronized(queue) {
                    if (queue.isNotEmpty()) queue.removeFirst() else null
                }
            }
            val hook = queued ?: nextFetchHook.remove(employeeId)
            return if (hook != null) {
                hook.invoke()
            } else {
                profiles[employeeId] ?: RemoteUserSnapshotData(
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
        }
    }

    @Test
    fun `FirebaseAuthException ERROR_OPERATION_NOT_ALLOWED is distinguished from invalid credentials and returns PERMISSION_DENIED`() = runBlocking {
        authBackend.nextSignInHook["emp.supa001@system.internal"] = {
            throw FirebaseAuthException("ERROR_OPERATION_NOT_ALLOWED", "Operation not allowed")
        }
        val result = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(result is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.PERMISSION_DENIED, (result as AuthOutcome.Failure).reason)
        assertFalse(result.message.contains("كلمة المرور"))
    }

    @Test
    fun `General FirebaseAuthException returns UNKNOWN_ERROR and logs errorCode`() = runBlocking {
        authBackend.nextSignInHook["emp.supa001@system.internal"] = {
            throw FirebaseAuthException("ERROR_USER_DISABLED", "User disabled")
        }
        val result = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(result is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (result as AuthOutcome.Failure).reason)
    }

    @Test
    fun `authentication failure does not create mock session and does not query Firestore`() = runBlocking {
        val initialFetches = profileSource.fetchCallHistory.size
        authBackend.nextSignInHook["emp.supa001@system.internal"] = {
            throw FirebaseAuthException("ERROR_OPERATION_NOT_ALLOWED", "Operation not allowed")
        }
        val result = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(result is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.PERMISSION_DENIED, (result as AuthOutcome.Failure).reason)

        // Verify no session or mock user is created
        assertNull("No current session should exist on auth failure", sessionProvider.getCurrentSession())
        assertNull("authBackend.currentUser must be null", authBackend.currentUser)
        assertNull(remoteDataSource.coordinatorRef.currentPendingSessionForTesting())
        assertNull(remoteDataSource.coordinatorRef.currentCommittedSessionForTesting())

        // Verify Firestore was never queried
        assertEquals("Firestore must not be queried when auth fails", initialFetches, profileSource.fetchCallHistory.size)
    }

    @Test
    fun `successful real authentication allows profile verification and establishes verified session`() = runBlocking {
        authBackend.accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        profileSource.profiles["supa001"] = userSnapshot(uid = "uid_sup_a", employeeId = "supa001", administrationId = "admin_a")
        val initialFetches = profileSource.fetchCallHistory.size

        val result = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(result is AuthOutcome.Success)
        assertEquals("uid_sup_a", (result as AuthOutcome.Success).user.uid)
        assertEquals("supa001", result.user.employeeId)
        assertNotNull(sessionProvider.getCurrentSession())
        assertEquals("uid_sup_a", sessionProvider.getCurrentSession()?.uid)
        assertTrue("Firestore should be queried for user profile on auth success", profileSource.fetchCallHistory.size > initialFetches)
    }

    @Test
    fun `auth failure preserves existing session and role permissions without alteration`() = runBlocking {
        // 1. Establish valid session for User0 as GENERAL_ADMIN
        authBackend.accounts["emp.sup000@system.internal"] = AuthBackendUser("uid_sup_0", "emp.sup000@system.internal")
        profileSource.profiles["sup000"] = userSnapshot(uid = "uid_sup_0", employeeId = "sup000", role = "GENERAL_ADMIN", administrationId = "ALL")
        val login0 = authRepo.login("sup000", "pass123", rememberEmployeeId = true, keepSignedIn = true)
        assertTrue(login0 is AuthOutcome.Success)
        assertEquals(UserRole.GENERAL_ADMIN, (login0 as AuthOutcome.Success).user.role)

        // 2. A subsequent failed login attempt with ERROR_OPERATION_NOT_ALLOWED
        authBackend.nextSignInHook["emp.supb002@system.internal"] = {
            throw FirebaseAuthException("ERROR_OPERATION_NOT_ALLOWED", "Disabled")
        }
        val failed = authRepo.login("supb002", "pass", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(failed is AuthOutcome.Failure)

        // 3. User0 remains completely intact with its GENERAL_ADMIN role unchanged
        val currentSession = sessionProvider.getCurrentSession()
        assertNotNull(currentSession)
        assertEquals("uid_sup_0", currentSession?.uid)
        val user = userRepo.getUser("sup000")
        assertNotNull(user)
        assertEquals(UserRole.GENERAL_ADMIN, user?.role)
    }
}
