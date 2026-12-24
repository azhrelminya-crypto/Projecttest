package com.example.data.remote

import com.example.domain.model.AuthFailureReason
import com.example.domain.model.SignOutResult
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.EmployeeIdAuthMapper
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal sealed interface CoordinatorSignInResult {
    data class Success(
        val user: AuthBackendUser,
        val sessionEpoch: Long,
        val operationSeq: Long,
        val loginTicket: Long
    ) : CoordinatorSignInResult

    data object Superseded : CoordinatorSignInResult
    data object OperationInProgress : CoordinatorSignInResult
    data object EmailMismatch : CoordinatorSignInResult
    data object MissingUser : CoordinatorSignInResult
    data class InvalidCredentials(val isInvalidUser: Boolean) : CoordinatorSignInResult
    data object OperationNotAllowed : CoordinatorSignInResult
    data object NetworkUnavailable : CoordinatorSignInResult
    data object UnknownError : CoordinatorSignInResult
}

internal sealed interface SessionVerificationPrepResult {
    data object NoSession : SessionVerificationPrepResult
    data class AuthOperationInProgress(
        val blockReason: AuthSessionReadBlockReason
    ) : SessionVerificationPrepResult

    data class InvalidSessionNeedsSignOut(
        val uid: String,
        val email: String?,
        val sessionEpoch: Long?,
        val reason: AuthFailureReason,
        val message: String
    ) : SessionVerificationPrepResult

    data class Ready(
        val authUid: String,
        val normalizedEmployeeId: String,
        val derivedEmail: String,
        val expectedSessionEpoch: Long
    ) : SessionVerificationPrepResult
}

/**
 * Coordinates all state-mutating operations against [AuthBackendClient] (FirebaseAuth).
 *
 * Lock hierarchy (strictly enforced to prevent deadlocks — never acquire in reverse):
 *   AuthRepositoryImpl.repoMutex (never held across authCallMutex or network)
 *   -> authCallMutex (serializes FirebaseAuth SDK mutations only)
 *   -> stateMutex (short-lived coordinator state & PendingAuthSession ownership)
 *   -> AuthSessionTracker (@Synchronized)
 *
 * Design guarantees:
 * 1. [authCallMutex] serializes every `signInWithEmailAndPassword` and `signOut` call so two
 *    FirebaseAuth mutations never execute concurrently against the singleton SDK.
 * 2. [authCallMutex] is NEVER held across Firestore `Source.SERVER` reads (`fetchUserProfileFromServer`).
 * 3. Successful FirebaseAuth sign-in creates a [PendingAuthSession] only — NEVER an authorized
 *    application session — until Firestore `Source.SERVER` validation passes and
 *    [confirmPendingSessionVerified] promotes it.
 * 4. Superseded or failed newer login attempts clean up any lingering superseded [PendingAuthSession]
 *    with strict ownership checks without touching any newer session or any previously committed session.
 * 5. [reserveSignOut] reserves logical ordering under [stateMutex] without blocking on [authCallMutex],
 *    while [awaitReservedSignOut] executes SDK signOut with bounded wait returning [SignOutResult].
 */
internal class AuthSdkOperationCoordinator(
    private val authClient: AuthBackendClient,
    private val sessionTracker: AuthSessionTracker,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val authCallWaitTimeoutMillis: Long? = DEFAULT_AUTH_CALL_WAIT_TIMEOUT_MILLIS
) : AutoCloseable {

    // Lock #1 in coordinator: serializes FirebaseAuth SDK mutations only (signIn / signOut / cleanup).
    private val authCallMutex = Mutex()

    // Lock #2 in coordinator: short-lived lock for ticket/sequence/ownership/PendingAuthSession state only.
    // Must NEVER be held while acquiring authCallMutex or awaiting network calls.
    private val stateMutex = Mutex()

    private val lifecycleLock = Any()
    private val supervisorJob = SupervisorJob()
    private val coordinatorScope = CoroutineScope(supervisorJob + ioDispatcher)
    private var activeTaskCount: Int = 0
    private var disposeRequested: Boolean = false

    private var latestOperationSeq: Long = 0L
    private var latestLoginTicket: Long = 0L
    private var signOutCounter: Long = 0L
    private var activeSessionTicket: Long? = null
    private var activeSessionOperationSeq: Long? = null
    private var pendingSession: PendingAuthSession? = null
    private var committedSession: CommittedAuthSession? = null
    private var inFlightSdkOperations: Int = 0
    private var pendingSignOutCount: Int = 0
    private val pendingSignOutSeqs = mutableSetOf<Long>()

    private val reservedSignOutDeferreds = ConcurrentHashMap<Long, CompletableDeferred<SignOutResult>>()

    val currentUser: AuthBackendUser?
        get() = authClient.currentUser

    fun isAuthOperationInFlight(): Boolean = authCallMutex.isLocked || sessionTracker.hasPendingOrInFlightAuth()

    fun isDisposed(): Boolean = synchronized(lifecycleLock) {
        disposeRequested && activeTaskCount == 0
    }

    internal fun currentPendingSessionForTesting(): PendingAuthSession? =
        sessionTracker.currentPendingSession()

    internal fun currentCommittedSessionForTesting(): CommittedAuthSession? =
        sessionTracker.currentCommittedSession()

    internal suspend fun holdStateMutexForTesting(gate: CompletableDeferred<Unit>) {
        stateMutex.withLock {
            gate.await()
        }
    }

    suspend fun getAuthorizedSessionSnapshot(): AuthSessionSnapshot = stateMutex.withLock {
        if (inFlightSdkOperations > 0 || pendingSignOutCount > 0 || authCallMutex.isLocked) {
            return@withLock AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS)
        }
        val current = authClient.currentUser
        if (current == null || current.uid.isBlank()) {
            sessionTracker.onSignedOutIfNeeded()
            return@withLock AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
        }
        if (pendingSession != null || sessionTracker.currentPendingSession() != null) {
            return@withLock AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.PENDING_VERIFICATION)
        }
        sessionTracker.evaluateSessionAccess(observedUid = current.uid, observedEmail = current.email)
    }

    suspend fun signIn(derivedEmail: String, password: String): CoordinatorSignInResult {
        if (!tryEnterTaskLifecycle()) {
            return CoordinatorSignInResult.Superseded
        }

        val callerCancelled = AtomicBoolean(false)
        val sdkMutationEnded = AtomicBoolean(false)
        val resultDeferred = CompletableDeferred<CoordinatorSignInResult>()

        fun endSdkMutationOnceLocked() {
            if (sdkMutationEnded.compareAndSet(false, true)) {
                inFlightSdkOperations = (inFlightSdkOperations - 1).coerceAtLeast(0)
                sessionTracker.endSdkMutation()
            }
        }

        var sdkMutationBegan = false
        val (myOpSeq, myLoginTicket, startSignOutCount) = try {
            stateMutex.withLock {
                val opSeq = ++latestOperationSeq
                val ticket = ++latestLoginTicket
                inFlightSdkOperations++
                sessionTracker.beginSdkMutation()
                sdkMutationBegan = true
                Triple(opSeq, ticket, signOutCounter)
            }
        } catch (t: Throwable) {
            if (sdkMutationBegan && sdkMutationEnded.compareAndSet(false, true)) {
                withContext(NonCancellable) {
                    stateMutex.withLock {
                        inFlightSdkOperations = (inFlightSdkOperations - 1).coerceAtLeast(0)
                        sessionTracker.endSdkMutation()
                    }
                }
            }
            exitTaskLifecycle()
            throw t
        }

        try {
            coordinatorScope.launch {
                try {
                    authCallMutex.withLock {
                        val canStart = stateMutex.withLock {
                            val validToStart = !callerCancelled.get() &&
                                latestOperationSeq == myOpSeq &&
                                latestLoginTicket == myLoginTicket &&
                                signOutCounter == startSignOutCount
                            if (!validToStart) {
                                cleanupSupersededPendingSessionLocked()
                            }
                            validToStart
                        }
                        if (!canStart) {
                            stateMutex.withLock {
                                endSdkMutationOnceLocked()
                            }
                            resultDeferred.complete(CoordinatorSignInResult.Superseded)
                            return@withLock
                        }

                        val outcome = executeSignInOnBackend(derivedEmail, password)

                        val finalized = withContext(NonCancellable) {
                            finalizeSignInOutcomeLocked(
                                outcome = outcome,
                                derivedEmail = derivedEmail,
                                myOpSeq = myOpSeq,
                                myLoginTicket = myLoginTicket,
                                startSignOutCount = startSignOutCount,
                                callerCancelled = callerCancelled,
                                onDone = ::endSdkMutationOnceLocked
                            )
                        }
                        resultDeferred.complete(finalized)
                    }
                } catch (t: Throwable) {
                    withContext(NonCancellable) {
                        stateMutex.withLock {
                            endSdkMutationOnceLocked()
                        }
                    }
                    if (!resultDeferred.isCompleted) {
                        resultDeferred.complete(CoordinatorSignInResult.UnknownError)
                    }
                    if (t is CancellationException) {
                        throw t
                    }
                } finally {
                    if (!sdkMutationEnded.get()) {
                        withContext(NonCancellable) {
                            stateMutex.withLock {
                                endSdkMutationOnceLocked()
                            }
                        }
                    }
                    exitTaskLifecycle()
                }
            }
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                stateMutex.withLock {
                    endSdkMutationOnceLocked()
                }
            }
            exitTaskLifecycle()
            throw t
        }

        return try {
            val waitTimeout = authCallWaitTimeoutMillis
            if (waitTimeout != null && waitTimeout > 0L) {
                val awaited = withTimeoutOrNull(waitTimeout) {
                    resultDeferred.await()
                }
                if (awaited == null) {
                    callerCancelled.set(true)
                    CoordinatorSignInResult.OperationInProgress
                } else {
                    awaited
                }
            } else {
                resultDeferred.await()
            }
        } catch (e: CancellationException) {
            callerCancelled.set(true)
            throw e
        }
    }

    private suspend fun executeSignInOnBackend(
        derivedEmail: String,
        password: String
    ): BackendSignInResult {
        return try {
            val user = authClient.signInWithEmailAndPassword(derivedEmail, password)
            BackendSignInResult.Success(user)
        } catch (e: CancellationException) {
            throw e
        } catch (_: FirebaseAuthInvalidUserException) {
            BackendSignInResult.Failure(CoordinatorSignInResult.InvalidCredentials(isInvalidUser = true))
        } catch (_: FirebaseAuthInvalidCredentialsException) {
            BackendSignInResult.Failure(CoordinatorSignInResult.InvalidCredentials(isInvalidUser = false))
        } catch (e: FirebaseAuthException) {
            android.util.Log.e("AuthError", "FirebaseAuthException: errorCode=${e.errorCode}, type=${e::class.java.simpleName}")
            val result = if (e.errorCode == "ERROR_OPERATION_NOT_ALLOWED") {
                CoordinatorSignInResult.OperationNotAllowed
            } else {
                CoordinatorSignInResult.UnknownError
            }
            BackendSignInResult.Failure(result)
        } catch (_: FirebaseNetworkException) {
            BackendSignInResult.Failure(CoordinatorSignInResult.NetworkUnavailable)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            BackendSignInResult.Failure(CoordinatorSignInResult.UnknownError)
        }
    }

    private suspend fun finalizeSignInOutcomeLocked(
        outcome: BackendSignInResult,
        derivedEmail: String,
        myOpSeq: Long,
        myLoginTicket: Long,
        startSignOutCount: Long,
        callerCancelled: AtomicBoolean,
        onDone: () -> Unit
    ): CoordinatorSignInResult = stateMutex.withLock {
        try {
            val isLatestValidAttempt = !callerCancelled.get() &&
                latestOperationSeq == myOpSeq &&
                latestLoginTicket == myLoginTicket &&
                signOutCounter == startSignOutCount

            when (outcome) {
                is BackendSignInResult.Failure -> {
                    // Clean up ONLY an unverified, superseded PendingAuthSession (never a prior committed session).
                    cleanupSupersededPendingSessionLocked()
                    if (isLatestValidAttempt) {
                        outcome.result
                    } else {
                        CoordinatorSignInResult.Superseded
                    }
                }

                is BackendSignInResult.Success -> {
                    val authUser = outcome.user
                    if (authUser != null) {
                        // FirebaseAuth SDK replaced any previously active SDK session on success.
                        committedSession = null
                        sessionTracker.clearCommittedSession()
                    }

                    if (!isLatestValidAttempt) {
                        cleanupStaleSdkSuccessLocked(
                            authUser = authUser,
                            derivedEmail = derivedEmail,
                            myOpSeq = myOpSeq
                        )
                        cleanupSupersededPendingSessionLocked()
                        return@withLock CoordinatorSignInResult.Superseded
                    }

                    if (authUser == null || authUser.uid.isBlank()) {
                        cleanupSupersededPendingSessionLocked()
                        return@withLock CoordinatorSignInResult.MissingUser
                    }

                    val liveUser = authClient.currentUser
                    if (liveUser == null || liveUser.uid != authUser.uid) {
                        cleanupSupersededPendingSessionLocked()
                        return@withLock CoordinatorSignInResult.Superseded
                    }

                    // Strict literal email verification before allowing a PendingAuthSession to proceed.
                    if (liveUser.email != derivedEmail || authUser.email != derivedEmail) {
                        signOutCounter++
                        activeSessionTicket = null
                        activeSessionOperationSeq = null
                        pendingSession = null
                        committedSession = null
                        authClient.signOut()
                        sessionTracker.onSignedOutIfNeeded()
                        return@withLock CoordinatorSignInResult.EmailMismatch
                    }

                    val createdPending = sessionTracker.onNewPendingSignIn(
                        uid = authUser.uid,
                        email = liveUser.email,
                        operationSeq = myOpSeq,
                        loginTicket = myLoginTicket
                    )
                    pendingSession = createdPending
                    activeSessionTicket = myLoginTicket
                    activeSessionOperationSeq = myOpSeq
                    CoordinatorSignInResult.Success(
                        user = authUser,
                        sessionEpoch = createdPending.sessionEpoch,
                        operationSeq = myOpSeq,
                        loginTicket = myLoginTicket
                    )
                }
            }
        } finally {
            onDone()
        }
    }

    private fun cleanupStaleSdkSuccessLocked(
        authUser: AuthBackendUser?,
        derivedEmail: String,
        myOpSeq: Long
    ) {
        val liveUser = authClient.currentUser
        val normalizedDerived = EmployeeIdAuthMapper.normalizeEmailOrNull(derivedEmail)
        val normalizedLive = EmployeeIdAuthMapper.normalizeEmailOrNull(liveUser?.email)
        val normalizedAuthUser = EmployeeIdAuthMapper.normalizeEmailOrNull(authUser?.email)

        val matchesCreatedSession = authUser != null &&
            liveUser != null &&
            liveUser.uid == authUser.uid &&
            (normalizedLive == normalizedDerived ||
                normalizedLive == normalizedAuthUser ||
                liveUser.email == null)

        if (matchesCreatedSession) {
            authClient.signOut()
            sessionTracker.onSignedOutIfNeeded()
            pendingSession = null
            if (latestOperationSeq == myOpSeq) {
                // Caller cancelled with no newer operation queued yet.
                signOutCounter++
                activeSessionTicket = null
                activeSessionOperationSeq = null
                committedSession = null
            }
        }
    }

    /**
     * Cleans up an unverified [PendingAuthSession] that has already been superseded by a newer
     * operation ([PendingAuthSession.ownerOperationSeq] < [latestOperationSeq]), provided the
     * live FirebaseAuth user still matches that candidate session.
     *
     * Must ONLY be called while holding [authCallMutex] and [stateMutex].
     * NEVER touches a newer session and NEVER touches a [CommittedAuthSession].
     */
    private fun cleanupSupersededPendingSessionLocked() {
        val candidate = pendingSession ?: sessionTracker.currentPendingSession() ?: return
        if (candidate.ownerOperationSeq >= latestOperationSeq) {
            return
        }
        val liveUser = authClient.currentUser
        val normalizedCandidateEmail = EmployeeIdAuthMapper.normalizeEmailOrNull(candidate.email)
        val normalizedLiveEmail = EmployeeIdAuthMapper.normalizeEmailOrNull(liveUser?.email)
        val matchesCandidate = liveUser != null &&
            liveUser.uid == candidate.uid &&
            (normalizedCandidateEmail == null ||
                normalizedLiveEmail == normalizedCandidateEmail ||
                liveUser.email == null)

        if (matchesCandidate) {
            authClient.signOut()
            sessionTracker.onSignedOutIfMatches(candidate.uid, candidate.sessionEpoch)
        }
        pendingSession = null
        sessionTracker.clearPendingSessionIfMatches(
            ownerOperationSeq = candidate.ownerOperationSeq,
            ownerLoginTicket = candidate.ownerLoginTicket,
            expectedUid = candidate.uid,
            expectedEpoch = candidate.sessionEpoch
        )
        if (activeSessionOperationSeq == candidate.ownerOperationSeq) {
            activeSessionOperationSeq = null
            activeSessionTicket = null
        }
    }

    suspend fun confirmSessionVerified(
        expectedUid: String,
        expectedEmail: String,
        expectedSessionEpoch: Long,
        expectedLoginTicket: Long?,
        expectedOperationSeq: Long?
    ): Boolean = stateMutex.withLock {
        if (inFlightSdkOperations > 0 || hasBlockingSignOutLocked(expectedOperationSeq) || authCallMutex.isLocked) {
            return@withLock false
        }
        val liveUser = authClient.currentUser ?: return@withLock false
        if (liveUser.uid != expectedUid || liveUser.email != expectedEmail) {
            return@withLock false
        }
        if (!sessionTracker.isEpochActive(expectedUid, expectedSessionEpoch)) {
            return@withLock false
        }
        if (expectedLoginTicket != null &&
            (latestLoginTicket != expectedLoginTicket || activeSessionTicket != expectedLoginTicket)
        ) {
            return@withLock false
        }
        if (expectedOperationSeq != null &&
            (latestOperationSeq != expectedOperationSeq || activeSessionOperationSeq != expectedOperationSeq)
        ) {
            return@withLock false
        }

        val currentPending = pendingSession ?: sessionTracker.currentPendingSession()
        if (expectedOperationSeq != null) {
            // A login flow MUST still own an active matching PendingAuthSession to promote it.
            if (currentPending == null ||
                currentPending.uid != expectedUid ||
                currentPending.ownerOperationSeq != expectedOperationSeq ||
                currentPending.ownerLoginTicket != expectedLoginTicket ||
                currentPending.sessionEpoch != expectedSessionEpoch ||
                EmployeeIdAuthMapper.normalizeEmailOrNull(currentPending.email) !=
                EmployeeIdAuthMapper.normalizeEmailOrNull(expectedEmail)
            ) {
                return@withLock false
            }
        } else if (currentPending != null) {
            // Do not promote/commit a verifyCurrentSession call if a separate PendingAuthSession exists.
            return@withLock false
        }

        val committedInTracker = sessionTracker.commitPendingSession(
            uid = expectedUid,
            email = expectedEmail,
            expectedEpoch = expectedSessionEpoch,
            operationSeq = expectedOperationSeq,
            loginTicket = expectedLoginTicket
        )
        if (!committedInTracker) {
            return@withLock false
        }
        pendingSession = null
        committedSession = CommittedAuthSession(
            uid = expectedUid,
            email = expectedEmail,
            sessionEpoch = expectedSessionEpoch,
            operationSeq = expectedOperationSeq,
            loginTicket = expectedLoginTicket
        )
        true
    }

    suspend fun cleanupSupersededPendingSession(
        ownerOperationSeq: Long,
        ownerLoginTicket: Long,
        expectedUid: String,
        expectedEmail: String,
        expectedSessionEpoch: Long
    ): Boolean {
        return withContext(NonCancellable) {
            authCallMutex.withLock {
                stateMutex.withLock {
                    val candidate = pendingSession ?: sessionTracker.currentPendingSession()
                        ?: return@withLock false
                    if (candidate.ownerOperationSeq != ownerOperationSeq ||
                        candidate.ownerLoginTicket != ownerLoginTicket ||
                        candidate.uid != expectedUid ||
                        candidate.sessionEpoch != expectedSessionEpoch ||
                        latestOperationSeq <= ownerOperationSeq
                    ) {
                        return@withLock false
                    }

                    val liveUser = authClient.currentUser
                    val normalizedExpected = EmployeeIdAuthMapper.normalizeEmailOrNull(expectedEmail)
                    val normalizedLive = EmployeeIdAuthMapper.normalizeEmailOrNull(liveUser?.email)
                    val matchesLive = liveUser != null &&
                        liveUser.uid == expectedUid &&
                        (normalizedExpected == null || normalizedLive == normalizedExpected || liveUser.email == null)

                    if (matchesLive) {
                        authClient.signOut()
                        sessionTracker.onSignedOutIfMatches(expectedUid, expectedSessionEpoch)
                    }
                    pendingSession = null
                    sessionTracker.clearPendingSessionIfMatches(
                        ownerOperationSeq = ownerOperationSeq,
                        ownerLoginTicket = ownerLoginTicket,
                        expectedUid = expectedUid,
                        expectedEpoch = expectedSessionEpoch
                    )
                    if (activeSessionOperationSeq == ownerOperationSeq) {
                        activeSessionOperationSeq = null
                        activeSessionTicket = null
                    }
                    true
                }
            }
        }
    }

    suspend fun cleanupCancelledSignIn(
        operationSeq: Long,
        loginTicket: Long,
        expectedUid: String,
        expectedEmail: String,
        expectedSessionEpoch: Long
    ) {
        withContext(NonCancellable) {
            authCallMutex.withLock {
                stateMutex.withLock {
                    val normalizedExpected = EmployeeIdAuthMapper.normalizeEmailOrNull(expectedEmail)
                    val normalizedLive = EmployeeIdAuthMapper.normalizeEmailOrNull(authClient.currentUser?.email)
                    if (latestOperationSeq == operationSeq &&
                        latestLoginTicket == loginTicket &&
                        activeSessionTicket == loginTicket &&
                        activeSessionOperationSeq == operationSeq &&
                        authClient.currentUser?.uid == expectedUid &&
                        (normalizedExpected == null || normalizedLive == normalizedExpected || authClient.currentUser?.email == null) &&
                        sessionTracker.isEpochActive(expectedUid, expectedSessionEpoch)
                    ) {
                        signOutCounter++
                        activeSessionTicket = null
                        activeSessionOperationSeq = null
                        pendingSession = null
                        committedSession = null
                        authClient.signOut()
                        sessionTracker.onSignedOutIfMatches(expectedUid, expectedSessionEpoch)
                    }
                }
            }
        }
    }

    /**
     * Reserves a logical sign-out slot immediately under [stateMutex] (never waiting on [authCallMutex])
     * and launches the background SDK sign-out task on [coordinatorScope].
     */
    suspend fun reserveSignOut(): Long {
        return withContext(NonCancellable) {
            val resultDeferred = CompletableDeferred<SignOutResult>()
            val signOutOpSeq = stateMutex.withLock {
                val opSeq = ++latestOperationSeq
                signOutCounter++
                activeSessionTicket = null
                activeSessionOperationSeq = null
                pendingSession = null
                committedSession = null
                pendingSignOutCount++
                pendingSignOutSeqs += opSeq
                sessionTracker.incrementPendingSignOut()
                sessionTracker.clearPendingSession()
                sessionTracker.clearCommittedSession()
                opSeq
            }

            reservedSignOutDeferreds[signOutOpSeq] = resultDeferred

            if (!tryEnterTaskLifecycle()) {
                // Coordinator is already disposing/disposed; still perform bounded fallback cleanup.
                coordinatorScope.launch {
                    executeReservedSignOutJob(signOutOpSeq, resultDeferred, enteredLifecycle = false)
                }
            } else {
                coordinatorScope.launch {
                    executeReservedSignOutJob(signOutOpSeq, resultDeferred, enteredLifecycle = true)
                }
            }
            signOutOpSeq
        }
    }

    private suspend fun executeReservedSignOutJob(
        reservedOpSeq: Long,
        resultDeferred: CompletableDeferred<SignOutResult>,
        enteredLifecycle: Boolean
    ) {
        try {
            authCallMutex.withLock {
                withContext(NonCancellable) {
                    stateMutex.withLock {
                        try {
                            // Never allow an older signOut to tear down a session created by a newer login.
                            val activeSeq = activeSessionOperationSeq
                            val pendingSeq = pendingSession?.ownerOperationSeq
                            val shouldSignOutSdk = (activeSeq == null || activeSeq < reservedOpSeq) &&
                                (pendingSeq == null || pendingSeq < reservedOpSeq)
                            if (shouldSignOutSdk) {
                                activeSessionTicket = null
                                activeSessionOperationSeq = null
                                pendingSession = null
                                committedSession = null
                                authClient.signOut()
                                sessionTracker.onSignedOut()
                            }
                        } finally {
                            pendingSignOutSeqs.remove(reservedOpSeq)
                            pendingSignOutCount = (pendingSignOutCount - 1).coerceAtLeast(0)
                            sessionTracker.decrementPendingSignOut()
                        }
                    }
                }
            }
            resultDeferred.complete(SignOutResult.Completed)
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                stateMutex.withLock {
                    pendingSignOutSeqs.remove(reservedOpSeq)
                    pendingSignOutCount = (pendingSignOutCount - 1).coerceAtLeast(0)
                    sessionTracker.decrementPendingSignOut()
                }
            }
            if (!resultDeferred.isCompleted) {
                resultDeferred.complete(SignOutResult.OperationInProgress())
            }
            if (t is CancellationException) {
                throw t
            }
        } finally {
            reservedSignOutDeferreds.remove(reservedOpSeq, resultDeferred)
            if (enteredLifecycle) {
                exitTaskLifecycle()
            }
        }
    }

    suspend fun awaitReservedSignOut(reservedOpSeq: Long): SignOutResult {
        val deferred = reservedSignOutDeferreds[reservedOpSeq] ?: return SignOutResult.Completed
        val waitTimeout = authCallWaitTimeoutMillis
        return if (waitTimeout != null && waitTimeout > 0L) {
            withTimeoutOrNull(waitTimeout) {
                deferred.await()
            } ?: SignOutResult.OperationInProgress()
        } else {
            deferred.await()
        }
    }

    suspend fun signOut(): SignOutResult {
        val opSeq = reserveSignOut()
        return awaitReservedSignOut(opSeq)
    }

    suspend fun signOutIfMatches(
        expectedUid: String,
        expectedEmail: String?,
        expectedSessionEpoch: Long,
        expectedLoginTicket: Long? = null,
        expectedOperationSeq: Long? = null
    ): Boolean {
        return withContext(NonCancellable) {
            val blockedBeforeAuthLock = stateMutex.withLock {
                isSignOutMismatchOrBlockedLocked(
                    expectedUid = expectedUid,
                    expectedEmail = expectedEmail,
                    expectedSessionEpoch = expectedSessionEpoch,
                    expectedLoginTicket = expectedLoginTicket,
                    expectedOperationSeq = expectedOperationSeq,
                    checkAuthCallMutexLocked = true
                )
            }
            if (blockedBeforeAuthLock) {
                return@withContext false
            }

            authCallMutex.withLock {
                stateMutex.withLock {
                    if (isSignOutMismatchOrBlockedLocked(
                            expectedUid = expectedUid,
                            expectedEmail = expectedEmail,
                            expectedSessionEpoch = expectedSessionEpoch,
                            expectedLoginTicket = expectedLoginTicket,
                            expectedOperationSeq = expectedOperationSeq,
                            checkAuthCallMutexLocked = false
                        )
                    ) {
                        return@withLock false
                    }
                    latestOperationSeq++
                    signOutCounter++
                    activeSessionTicket = null
                    activeSessionOperationSeq = null
                    pendingSession = null
                    committedSession = null
                    authClient.signOut()
                    sessionTracker.onSignedOutIfMatches(expectedUid, expectedSessionEpoch)
                    true
                }
            }
        }
    }

    private fun isSignOutMismatchOrBlockedLocked(
        expectedUid: String,
        expectedEmail: String?,
        expectedSessionEpoch: Long,
        expectedLoginTicket: Long?,
        expectedOperationSeq: Long?,
        checkAuthCallMutexLocked: Boolean
    ): Boolean {
        if (inFlightSdkOperations > 0 ||
            hasBlockingSignOutLocked(expectedOperationSeq) ||
            (checkAuthCallMutexLocked && authCallMutex.isLocked)
        ) {
            return true
        }
        if (expectedOperationSeq == null &&
            (pendingSession != null || sessionTracker.hasPendingOrInFlightAuth())
        ) {
            return true
        }
        val liveUser = authClient.currentUser ?: return true
        val normalizedExpected = EmployeeIdAuthMapper.normalizeEmailOrNull(expectedEmail)
        val normalizedLive = EmployeeIdAuthMapper.normalizeEmailOrNull(liveUser.email)
        val emailMatches = if (expectedOperationSeq == null) {
            liveUser.email == expectedEmail || normalizedLive == normalizedExpected
        } else {
            normalizedLive == normalizedExpected || liveUser.email == expectedEmail
        }
        if (liveUser.uid != expectedUid ||
            !emailMatches ||
            !sessionTracker.isEpochActive(expectedUid, expectedSessionEpoch)
        ) {
            return true
        }
        if (expectedLoginTicket != null &&
            (latestLoginTicket != expectedLoginTicket || activeSessionTicket != expectedLoginTicket)
        ) {
            return true
        }
        if (expectedOperationSeq != null &&
            (latestOperationSeq != expectedOperationSeq || activeSessionOperationSeq != expectedOperationSeq)
        ) {
            return true
        }
        return false
    }

    suspend fun signOutInvalidBlankUidIfPresent(): Boolean {
        return withContext(NonCancellable) {
            authCallMutex.withLock {
                stateMutex.withLock {
                    val liveUser = authClient.currentUser ?: return@withLock false
                    if (liveUser.uid.isNotBlank()) return@withLock false
                    latestOperationSeq++
                    signOutCounter++
                    activeSessionTicket = null
                    activeSessionOperationSeq = null
                    pendingSession = null
                    committedSession = null
                    authClient.signOut()
                    sessionTracker.onSignedOutIfNeeded()
                    true
                }
            }
        }
    }

    suspend fun prepareSessionVerification(): SessionVerificationPrepResult = stateMutex.withLock {
        if (inFlightSdkOperations > 0 || pendingSignOutCount > 0 || authCallMutex.isLocked) {
            return@withLock SessionVerificationPrepResult.AuthOperationInProgress(
                AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS
            )
        }

        val currentUser = authClient.currentUser
        if (currentUser == null) {
            activeSessionTicket = null
            activeSessionOperationSeq = null
            pendingSession = null
            committedSession = null
            sessionTracker.onSignedOutIfNeeded()
            return@withLock SessionVerificationPrepResult.NoSession
        }

        if (pendingSession != null || sessionTracker.currentPendingSession() != null) {
            return@withLock SessionVerificationPrepResult.AuthOperationInProgress(
                AuthSessionReadBlockReason.PENDING_VERIFICATION
            )
        }

        if (currentUser.uid.isBlank()) {
            return@withLock SessionVerificationPrepResult.InvalidSessionNeedsSignOut(
                uid = currentUser.uid,
                email = currentUser.email,
                sessionEpoch = null,
                reason = AuthFailureReason.UID_MISMATCH,
                message = "جلسة غير صالحة: معرف المستخدم مفقود."
            )
        }

        val epoch = sessionTracker.ensureActiveEpoch(currentUser.uid)
        val extractedId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(currentUser.email)
        if (extractedId == null) {
            return@withLock SessionVerificationPrepResult.InvalidSessionNeedsSignOut(
                uid = currentUser.uid,
                email = currentUser.email,
                sessionEpoch = epoch,
                reason = AuthFailureReason.EMAIL_MISMATCH,
                message = "جلسة غير صالحة: البريد المرتبط بالحساب لا يتبع النطاق المؤسسي."
            )
        }

        val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(extractedId)
        if (currentUser.email != expectedEmail) {
            return@withLock SessionVerificationPrepResult.InvalidSessionNeedsSignOut(
                uid = currentUser.uid,
                email = currentUser.email,
                sessionEpoch = epoch,
                reason = AuthFailureReason.EMAIL_MISMATCH,
                message = "جلسة غير صالحة: البريد المؤسسي للحساب لا يطابق الصيغة المعيارية حرفيًا."
            )
        }

        SessionVerificationPrepResult.Ready(
            authUid = currentUser.uid,
            normalizedEmployeeId = extractedId,
            derivedEmail = expectedEmail,
            expectedSessionEpoch = epoch
        )
    }

    suspend fun isSessionStillOwned(
        expectedUid: String,
        expectedEmail: String,
        expectedSessionEpoch: Long,
        expectedLoginTicket: Long?,
        expectedOperationSeq: Long?
    ): Boolean = stateMutex.withLock {
        if (inFlightSdkOperations > 0 || hasBlockingSignOutLocked(expectedOperationSeq)) {
            return@withLock false
        }
        val liveUser = authClient.currentUser ?: return@withLock false
        if (liveUser.uid != expectedUid || liveUser.email != expectedEmail) {
            return@withLock false
        }
        if (!sessionTracker.isEpochActive(expectedUid, expectedSessionEpoch)) {
            return@withLock false
        }
        if (expectedLoginTicket != null &&
            (latestLoginTicket != expectedLoginTicket || activeSessionTicket != expectedLoginTicket)
        ) {
            return@withLock false
        }
        if (expectedOperationSeq != null &&
            (latestOperationSeq != expectedOperationSeq || activeSessionOperationSeq != expectedOperationSeq)
        ) {
            return@withLock false
        }
        if (expectedOperationSeq == null && pendingSession != null) {
            return@withLock false
        }
        true
    }

    fun isSessionOwnedOrEndedWithoutReplacement(
        expectedUid: String,
        expectedSessionEpoch: Long
    ): Boolean {
        if (sessionTracker.hasPendingOrInFlightAuth()) {
            return false
        }
        val liveUser = authClient.currentUser
        if (liveUser != null) {
            return liveUser.uid == expectedUid &&
                sessionTracker.isAuthorizedEpochActive(expectedUid, expectedSessionEpoch)
        }
        return !sessionTracker.hasSessionBeenReplacedSince(expectedSessionEpoch)
    }

    fun dispose() {
        val shouldCancelImmediately = synchronized(lifecycleLock) {
            if (disposeRequested) {
                false
            } else {
                disposeRequested = true
                activeTaskCount == 0
            }
        }
        if (shouldCancelImmediately) {
            supervisorJob.cancel()
        }
    }

    override fun close() {
        dispose()
    }

    private fun hasBlockingSignOutLocked(forOperationSeq: Long?): Boolean {
        if (pendingSignOutCount <= 0 && pendingSignOutSeqs.isEmpty()) return false
        return if (forOperationSeq == null) {
            pendingSignOutCount > 0 || pendingSignOutSeqs.isNotEmpty()
        } else {
            pendingSignOutSeqs.any { it > forOperationSeq }
        }
    }

    private fun tryEnterTaskLifecycle(): Boolean = synchronized(lifecycleLock) {
        if (disposeRequested) return@synchronized false
        activeTaskCount++
        true
    }

    private fun exitTaskLifecycle() {
        val shouldCancelNow = synchronized(lifecycleLock) {
            activeTaskCount = (activeTaskCount - 1).coerceAtLeast(0)
            disposeRequested && activeTaskCount == 0
        }
        if (shouldCancelNow) {
            supervisorJob.cancel()
        }
    }

    private sealed interface BackendSignInResult {
        data class Success(val user: AuthBackendUser?) : BackendSignInResult
        data class Failure(val result: CoordinatorSignInResult) : BackendSignInResult
    }

    private companion object {
        const val DEFAULT_AUTH_CALL_WAIT_TIMEOUT_MILLIS = 20_000L
    }
}
