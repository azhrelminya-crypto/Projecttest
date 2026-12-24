package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.AuthPreferences
import com.example.data.remote.AuthSessionTracker
import com.example.data.remote.VisitFirestoreMapper
import com.example.data.remote.VisitMappingResult
import com.example.data.remote.VisitWriteAuthorizationResult
import com.example.data.repository.AuthRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthRemoteGateway
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.SaveVisitResult
import com.example.security.VisitValidationError
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineTrustAndReverificationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var authPrefs: AuthPreferences
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var fakeGateway: FakeAuthRemoteGateway
    private lateinit var sessionProvider: AuthSessionProvider
    private lateinit var authRepo: AuthRepositoryImpl
    private lateinit var supervisionRepo: SupervisionRepositoryImpl

    private val now = 1_780_000_000_000L

    private fun supervisorUser(
        uid: String = "uid_sup_a_001",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        isActive: Boolean = true,
        isApproved: Boolean = true
    ) = User(
        uid = uid,
        employeeId = employeeId,
        fullName = "موجه ميداني",
        role = UserRole.SUPERVISOR,
        administrationId = administrationId,
        specialization = "لغة عربية",
        phone = "01000000000",
        internalEmail = "emp.$employeeId@system.internal",
        isActive = isActive,
        isApproved = isApproved,
        createdAt = now - 86_400_000L
    )

    private fun newVisit(
        visitId: String = "visit_offline_001",
        uid: String = "uid_sup_a_001",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        createdAt: Long = now - 500L
    ) = Visit.createNew(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = "موجه ميداني",
        administrationId = administrationId,
        schoolId = "school_a1",
        schoolName = "مدرسة النيل الابتدائية",
        planId = "plan_a1",
        assignmentId = "assign_a1",
        visitDate = createdAt - 500L,
        latitude = 30.0444,
        longitude = 31.2357,
        gpsAccuracyMeters = 6.0f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
        notes = "تمت الزيارة أثناء انقطاع الشبكة",
        isExempted = false,
        createdAt = createdAt,
        syncStatus = VisitSyncStatus.PENDING
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("supervisor_auth_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        authPrefs = AuthPreferences(context)
        userRepo = UserRepositoryImpl(db.userDao())
        fakeGateway = FakeAuthRemoteGateway()
        sessionProvider = object : AuthSessionProvider {
            override fun getCurrentSession(): AuthenticatedAuthSession? = fakeGateway.getCurrentSession()
            override fun getSessionSnapshot(): AuthSessionSnapshot = fakeGateway.getCurrentSessionSnapshot()
        }
        authRepo = AuthRepositoryImpl(
            remoteDataSource = fakeGateway,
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
        db.close()
    }

    @Test
    fun offlineSession_usesOfflineCachedStateAndBlocksSyncWhileAllowingLocalSave() = runBlocking {
        val verifiedSup = supervisorUser()
        fakeGateway.serverUsers[verifiedSup.employeeId] = verifiedSup

        // 1. Online login succeeds with Source.SERVER proof and stores User in Room
        val loginRes = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
        assertTrue(loginRes is AuthOutcome.Success)
        assertTrue((loginRes as AuthOutcome.Success).isServerVerifiedInSession)
        assertTrue(loginRes.verificationState is AuthVerificationState.ServerVerified)
        assertNotNull(userRepo.getUser("supa001"))

        // 2. Network disconnects -> verifyActiveSession hits NETWORK_UNAVAILABLE
        fakeGateway.networkAvailable = false
        val offlineRes = authRepo.verifyActiveSession()
        assertTrue(offlineRes is AuthOutcome.Success)
        val offlineSuccess = offlineRes as AuthOutcome.Success
        assertEquals(AuthVerificationState.OfflineCached, offlineSuccess.verificationState)
        assertFalse(offlineSuccess.isServerVerifiedInSession)
        assertTrue(authRepo.isKeepSignedInEnabled())
        assertFalse(fakeGateway.signedOutCalled)
        assertNotNull(userRepo.getUser("supa001"))

        // 3. Supervisor CAN save visit locally offline using the last server-verified profile
        val offlineVisit = newVisit("visit_offline_allowed")
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(offlineVisit))
        assertEquals(1, supervisionRepo.getVisits().first().size)

        // 4. Sync MUST remain blocked while offline (OfflineCached cannot pass)
        val blockedSync = VisitFirestoreMapper.toFirestorePayload(
            visit = offlineVisit,
            authOutcome = offlineSuccess,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(blockedSync is VisitMappingResult.Rejected)
        assertTrue((blockedSync as VisitMappingResult.Rejected).errors.contains(VisitValidationError.SERVER_REVERIFICATION_REQUIRED))
    }

    @Test
    fun activeSessionWithKeepSignedInFalse_reVerifiesOnlineAndOfflineWithoutSigningOutWhileStartupClearsIt() = runBlocking {
        val sup = supervisorUser()
        fakeGateway.serverUsers[sup.employeeId] = sup

        // Login with keepSignedIn = false
        val loginRes = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = false)
        assertTrue(loginRes is AuthOutcome.Success)
        assertFalse(authRepo.isKeepSignedInEnabled())
        assertNotNull(fakeGateway.getCurrentSession())

        // Offline re-verification of active session MUST NOT sign out when keepSignedIn == false
        fakeGateway.networkAvailable = false
        val offlineVerify = authRepo.verifyActiveSession()
        assertTrue(offlineVerify is AuthOutcome.Success)
        assertFalse((offlineVerify as AuthOutcome.Success).isServerVerifiedInSession)
        assertNotNull(fakeGateway.getCurrentSession())
        assertFalse(fakeGateway.signedOutCalled)

        // Online re-verification of active session succeeds without signing out
        fakeGateway.networkAvailable = true
        val onlineVerify = authRepo.verifyActiveSession()
        assertTrue(onlineVerify is AuthOutcome.Success)
        assertTrue((onlineVerify as AuthOutcome.Success).isServerVerifiedInSession)
        assertNotNull(fakeGateway.getCurrentSession())
        assertFalse(fakeGateway.signedOutCalled)

        // In contrast, cold-start restorePersistentSession respects keepSignedIn = false and signs out
        val restored = authRepo.restorePersistentSession()
        assertNull(restored)
        assertNull(fakeGateway.getCurrentSession())
        assertTrue(fakeGateway.signedOutCalled)
    }

    @Test
    fun staleAuthOutcome_cannotBeReusedAfterSignOutReloginOrAccountSwitch() = runBlocking {
        val supA = supervisorUser(uid = "uid_sup_a_001", employeeId = "supa001", administrationId = "admin_a")
        val supB = supervisorUser(uid = "uid_sup_b_002", employeeId = "supb002", administrationId = "admin_b")
        fakeGateway.serverUsers[supA.employeeId] = supA
        fakeGateway.serverUsers[supB.employeeId] = supB

        val loginA = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val visitA = newVisit("visit_stale_test", uid = supA.uid, employeeId = supA.employeeId, administrationId = supA.administrationId)
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(visitA))

        // 1. After signOut, reusing old loginA outcome MUST fail with UNAUTHENTICATED
        authRepo.signOut()
        val afterSignOutRes = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = loginA,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(afterSignOutRes is VisitMappingResult.Rejected)
        assertTrue((afterSignOutRes as VisitMappingResult.Rejected).errors.contains(VisitValidationError.UNAUTHENTICATED))
        assertEquals(1, supervisionRepo.getVisits().first().size)

        // 2. Even if User A signs back in again, old loginA (epoch 1) MUST be rejected against new session (epoch 2+)
        val reloginA = authRepo.login("supa001", "pass123", rememberEmployeeId = false, keepSignedIn = true) as AuthOutcome.Success
        val oldEpochReuse = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = loginA,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(oldEpochReuse is VisitMappingResult.Rejected)
        assertTrue((oldEpochReuse as VisitMappingResult.Rejected).errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))

        // Fresh reloginA outcome works for User A's visit
        val freshA = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = reloginA,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(freshA is VisitMappingResult.Success)

        // 3. Switching to User B makes old loginA invalid against User B's live session
        authRepo.signOut()
        authRepo.login("supb002", "pass123", rememberEmployeeId = false, keepSignedIn = true)
        val userASessionUnderUserB = VisitFirestoreMapper.toFirestorePayload(
            visit = visitA,
            authOutcome = reloginA,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(userASessionUnderUserB is VisitMappingResult.Rejected)
        val crossErrors = (userASessionUnderUserB as VisitMappingResult.Rejected).errors
        assertTrue(crossErrors.contains(VisitValidationError.UID_MISMATCH))
        assertTrue(crossErrors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))
        assertEquals(1, supervisionRepo.getVisits().first().size)
    }

    @Test
    fun fullOfflineRevocationAndReactivationLifecycle_preservesLocalVisitsAndRestoresSyncEligibility() = runBlocking {
        val originalCreatedAt = now - 10_000L
        val verifiedSup = supervisorUser()
        fakeGateway.serverUsers[verifiedSup.employeeId] = verifiedSup

        // Step 1 & 2: Successful online login with Source.SERVER -> User saved in Room
        val initialLogin = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
        assertTrue(initialLogin is AuthOutcome.Success)
        assertNotNull(userRepo.getUser("supa001"))

        // Step 3 & 4: Network disconnects -> save visit offline
        fakeGateway.networkAvailable = false
        val offlineVerify = authRepo.verifyActiveSession()
        assertTrue(offlineVerify is AuthOutcome.Success)
        assertFalse((offlineVerify as AuthOutcome.Success).isServerVerifiedInSession)

        val offlineVisit = newVisit(
            visitId = "visit_full_lifecycle",
            createdAt = originalCreatedAt
        )
        assertEquals(SaveVisitResult.Success, supervisionRepo.saveVisit(offlineVisit))

        // Step 5, 6, 7, 8, 9 (Part A): Account gets unapproved (ACCOUNT_NOT_APPROVED) on server -> network returns
        fakeGateway.serverUsers["supa001"] = verifiedSup.copy(isApproved = false)
        fakeGateway.networkAvailable = true
        val unapprovedVerify = authRepo.verifyActiveSession()
        assertTrue(unapprovedVerify is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.ACCOUNT_NOT_APPROVED, (unapprovedVerify as AuthOutcome.Failure).reason)

        val localAfterUnapprove = userRepo.getUser("supa001")!!
        assertFalse(localAfterUnapprove.isApproved)
        assertFalse(authRepo.isKeepSignedInEnabled())

        val unapprovedSync = VisitFirestoreMapper.toFirestorePayload(
            visit = supervisionRepo.getVisits().first().single(),
            authOutcome = unapprovedVerify,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(unapprovedSync is VisitMappingResult.Rejected)
        assertTrue((unapprovedSync as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ACCOUNT_NOT_APPROVED))
        assertEquals(1, supervisionRepo.getVisits().first().size)

        // Re-approve, re-login, then test deactivation (ACCOUNT_INACTIVE) via verifyActiveSession
        fakeGateway.serverUsers["supa001"] = verifiedSup.copy(isApproved = true, isActive = true)
        assertTrue(authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true) is AuthOutcome.Success)

        fakeGateway.serverUsers["supa001"] = verifiedSup.copy(isActive = false, isApproved = true)
        val inactiveVerify = authRepo.verifyActiveSession()
        assertTrue(inactiveVerify is AuthOutcome.Failure)
        assertEquals(AuthFailureReason.ACCOUNT_INACTIVE, (inactiveVerify as AuthOutcome.Failure).reason)

        val localAfterDeactivate = userRepo.getUser("supa001")!!
        assertFalse(localAfterDeactivate.isActive)
        assertFalse(authRepo.isKeepSignedInEnabled())

        val storedBeforeReactivate = supervisionRepo.getVisits().first().single()
        assertEquals("visit_full_lifecycle", storedBeforeReactivate.visitId)
        assertEquals(verifiedSup.uid, storedBeforeReactivate.uid)
        assertEquals(originalCreatedAt, storedBeforeReactivate.createdAt)

        val blockedInactiveSync = VisitFirestoreMapper.toFirestorePayload(
            visit = storedBeforeReactivate,
            authOutcome = inactiveVerify,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(blockedInactiveSync is VisitMappingResult.Rejected)
        assertTrue((blockedInactiveSync as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ACCOUNT_INACTIVE))
        assertEquals(1, supervisionRepo.getVisits().first().size)

        // Step 10: Admin reactivates account -> supervisor re-authenticates with Source.SERVER -> old local visit can now sync intact
        fakeGateway.serverUsers["supa001"] = verifiedSup.copy(isActive = true, isApproved = true)
        val reactivatedLogin = authRepo.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
        assertTrue(reactivatedLogin is AuthOutcome.Success)
        val reactivatedSuccess = reactivatedLogin as AuthOutcome.Success
        assertTrue(reactivatedSuccess.isServerVerifiedInSession)

        val localAfterReactivate = userRepo.getUser("supa001")!!
        assertTrue(localAfterReactivate.isActive)
        assertTrue(localAfterReactivate.isApproved)

        val preservedVisit = supervisionRepo.getVisits().first().single()
        val restoredSync = VisitFirestoreMapper.toFirestorePayload(
            visit = preservedVisit,
            authOutcome = reactivatedSuccess,
            authSessionProvider = sessionProvider,
            assignmentStatus = "DUE_TODAY",
            trustedServerTimeMillis = now + 120_000L
        )
        assertTrue(restoredSync is VisitMappingResult.Success)
        val authorizedWrite = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = restoredSync as VisitMappingResult.Success,
            authOutcome = reactivatedSuccess,
            authSessionProvider = sessionProvider
        )
        assertTrue(authorizedWrite is VisitWriteAuthorizationResult.Authorized)
        val payload = (authorizedWrite as VisitWriteAuthorizationResult.Authorized).payload
        assertEquals("visit_full_lifecycle", payload["visitId"])
        assertEquals(verifiedSup.uid, payload["uid"])
        assertEquals(verifiedSup.employeeId, payload["employeeId"])
        assertEquals("assign_a1", payload["assignmentId"])
        assertEquals(Timestamp(Date(originalCreatedAt)), payload["createdAt"])
    }

    private class FakeAuthRemoteGateway : AuthRemoteGateway {
        private val tracker = AuthSessionTracker()
        val serverUsers = mutableMapOf<String, User>()
        var networkAvailable: Boolean = true
        var signedOutCalled: Boolean = false
        private var currentAuthUid: String? = null
        private var currentAuthEmail: String? = null

        override suspend fun signInAndVerify(rawEmployeeId: String, password: String): AuthOutcome {
            val user = serverUsers[rawEmployeeId]
                ?: return AuthOutcome.Failure(AuthFailureReason.INVALID_CREDENTIALS, "غير موجود")
            if (!networkAvailable) {
                return AuthOutcome.Failure(AuthFailureReason.NETWORK_UNAVAILABLE, "لا يوجد اتصال")
            }
            if (!user.isActive) {
                return AuthOutcome.Failure(AuthFailureReason.ACCOUNT_INACTIVE, "الحساب معطل")
            }
            if (!user.isApproved) {
                return AuthOutcome.Failure(AuthFailureReason.ACCOUNT_NOT_APPROVED, "الحساب غير معتمد")
            }
            currentAuthUid = user.uid
            currentAuthEmail = user.internalEmail
            val epoch = tracker.onNewSignIn(user.uid)
            val proof = AuthVerificationState.ServerVerified(
                uid = user.uid,
                employeeId = user.employeeId,
                internalEmail = user.internalEmail,
                sessionEpoch = epoch
            )
            return AuthOutcome.Success(user = user, verificationState = proof)
        }

        override suspend fun verifyCurrentSession(): AuthOutcome? {
            val uid = currentAuthUid ?: run {
                tracker.onSignedOutIfNeeded()
                return null
            }
            val email = currentAuthEmail
            val empId = email?.removePrefix("emp.")?.removeSuffix("@system.internal")
            if (!networkAvailable) {
                return AuthOutcome.Failure(AuthFailureReason.NETWORK_UNAVAILABLE, "لا يوجد اتصال")
            }
            val user = serverUsers[empId]
            if (user == null || user.uid != uid) {
                safeSignOut()
                return AuthOutcome.Failure(AuthFailureReason.UID_MISMATCH, "تعارض الهوية")
            }
            if (!user.isActive) {
                safeSignOut()
                return AuthOutcome.Failure(AuthFailureReason.ACCOUNT_INACTIVE, "هذا الحساب معطل إداريًا.")
            }
            if (!user.isApproved) {
                safeSignOut()
                return AuthOutcome.Failure(AuthFailureReason.ACCOUNT_NOT_APPROVED, "الحساب قيد انتظار الاعتماد.")
            }
            val epoch = tracker.ensureActiveEpoch(uid)
            val proof = AuthVerificationState.ServerVerified(
                uid = user.uid,
                employeeId = user.employeeId,
                internalEmail = user.internalEmail,
                sessionEpoch = epoch
            )
            return AuthOutcome.Success(user = user, verificationState = proof)
        }

        override fun getCurrentSessionSnapshot(): AuthSessionSnapshot {
            val uid = currentAuthUid ?: run {
                tracker.onSignedOutIfNeeded()
                return AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
            }
            val epoch = tracker.ensureActiveEpoch(uid)
            return AuthSessionSnapshot.Authenticated(
                AuthenticatedAuthSession(uid = uid, email = currentAuthEmail, sessionEpoch = epoch)
            )
        }

        override fun getCurrentSession(): AuthenticatedAuthSession? {
            return (getCurrentSessionSnapshot() as? AuthSessionSnapshot.Authenticated)?.session
        }

        override suspend fun reserveSignOut(): Long {
            currentAuthUid = null
            currentAuthEmail = null
            tracker.onSignedOut()
            signedOutCalled = true
            return 1L
        }

        override suspend fun completeReservedSignOut(signOutOperationSeq: Long): SignOutResult {
            return SignOutResult.Completed
        }

        override suspend fun safeSignOut(): SignOutResult {
            reserveSignOut()
            return SignOutResult.Completed
        }

        override suspend fun safeSignOutIfMatches(
            expectedUid: String,
            expectedEmail: String?,
            expectedSessionEpoch: Long
        ): Boolean {
            if (currentAuthUid != expectedUid ||
                currentAuthEmail != expectedEmail ||
                !tracker.isEpochActive(expectedUid, expectedSessionEpoch)
            ) {
                return false
            }
            currentAuthUid = null
            currentAuthEmail = null
            tracker.onSignedOutIfMatches(expectedUid, expectedSessionEpoch)
            signedOutCalled = true
            return true
        }

        override fun isSessionOwnedOrEndedWithoutReplacement(
            expectedUid: String,
            expectedSessionEpoch: Long
        ): Boolean {
            val uid = currentAuthUid
            return if (uid != null) {
                uid == expectedUid && tracker.isEpochActive(expectedUid, expectedSessionEpoch)
            } else {
                !tracker.hasSessionBeenReplacedSince(expectedSessionEpoch)
            }
        }
    }
}
