package com.example.data.remote

import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.google.firebase.auth.FirebaseAuth
import java.util.concurrent.atomic.AtomicBoolean

internal enum class PendingAuthVerificationState {
    PENDING_SERVER_VERIFICATION
}

internal data class PendingAuthSession(
    val uid: String,
    val email: String?,
    val operationSeq: Long,
    val loginTicket: Long,
    val sessionEpoch: Long,
    val verificationState: PendingAuthVerificationState = PendingAuthVerificationState.PENDING_SERVER_VERIFICATION,
    val ownerOperationSeq: Long = operationSeq,
    val ownerLoginTicket: Long = loginTicket
)

internal data class CommittedAuthSession(
    val uid: String,
    val email: String?,
    val sessionEpoch: Long,
    val operationSeq: Long?,
    val loginTicket: Long?
)

internal interface AuthStateListenable {
    fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable
}

internal class FirebaseAuthStateListenable(
    private val auth: FirebaseAuth
) : AuthStateListenable {
    override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
        val removed = AtomicBoolean(false)
        val firebaseListener = FirebaseAuth.AuthStateListener { firebaseAuth ->
            listener(firebaseAuth.currentUser?.uid)
        }
        auth.addAuthStateListener(firebaseListener)
        return AutoCloseable {
            if (removed.compareAndSet(false, true)) {
                auth.removeAuthStateListener(firebaseListener)
            }
        }
    }
}

internal class AuthSessionTracker(
    authStateListenable: AuthStateListenable? = null
) : AutoCloseable {
    constructor(firebaseAuth: FirebaseAuth) : this(FirebaseAuthStateListenable(firebaseAuth))

    private var currentUid: String? = null
    private var currentEpoch: Long = 0L
    private var nextEpoch: Long = 1L
    private var latestAllocatedEpoch: Long = 0L
    private var pendingSession: PendingAuthSession? = null
    private var committedSession: CommittedAuthSession? = null
    private var inFlightAuthOpsCount: Int = 0
    private var pendingSignOutCount: Int = 0
    private var disposed: Boolean = false
    private val listenerRegistration: AutoCloseable?

    init {
        listenerRegistration = authStateListenable?.addAuthStateListener { observedUid ->
            onAuthStateChanged(observedUid)
        }
    }

    @Synchronized
    fun beginSdkMutation() {
        inFlightAuthOpsCount++
    }

    @Synchronized
    fun endSdkMutation() {
        inFlightAuthOpsCount = (inFlightAuthOpsCount - 1).coerceAtLeast(0)
    }

    @Synchronized
    internal fun inFlightAuthOpsCountForTesting(): Int = inFlightAuthOpsCount

    @Synchronized
    fun incrementPendingSignOut() {
        pendingSignOutCount++
    }

    @Synchronized
    fun decrementPendingSignOut() {
        pendingSignOutCount = (pendingSignOutCount - 1).coerceAtLeast(0)
    }

    @Synchronized
    fun onNewPendingSignIn(
        uid: String,
        email: String?,
        operationSeq: Long,
        loginTicket: Long
    ): PendingAuthSession {
        require(uid.isNotBlank()) { "AuthSessionTracker requires a non-blank uid." }
        val allocated = nextEpoch++
        currentUid = uid
        currentEpoch = allocated
        latestAllocatedEpoch = allocated
        committedSession = null
        val created = PendingAuthSession(
            uid = uid,
            email = email,
            operationSeq = operationSeq,
            loginTicket = loginTicket,
            sessionEpoch = allocated,
            verificationState = PendingAuthVerificationState.PENDING_SERVER_VERIFICATION,
            ownerOperationSeq = operationSeq,
            ownerLoginTicket = loginTicket
        )
        pendingSession = created
        return created
    }

    @Synchronized
    fun onNewSignIn(uid: String): Long {
        require(uid.isNotBlank()) { "AuthSessionTracker requires a non-blank uid." }
        val allocated = nextEpoch++
        currentUid = uid
        currentEpoch = allocated
        latestAllocatedEpoch = allocated
        pendingSession = null
        committedSession = CommittedAuthSession(
            uid = uid,
            email = null,
            sessionEpoch = allocated,
            operationSeq = null,
            loginTicket = null
        )
        return allocated
    }

    @Synchronized
    fun commitPendingSession(
        uid: String,
        email: String?,
        expectedEpoch: Long,
        operationSeq: Long?,
        loginTicket: Long?
    ): Boolean {
        if (expectedEpoch <= 0L || currentUid != uid || currentEpoch != expectedEpoch) {
            return false
        }
        val pending = pendingSession
        if (pending != null) {
            if (pending.uid != uid || pending.sessionEpoch != expectedEpoch) {
                return false
            }
            if (operationSeq != null && pending.ownerOperationSeq != operationSeq) {
                return false
            }
            if (loginTicket != null && pending.ownerLoginTicket != loginTicket) {
                return false
            }
        }
        pendingSession = null
        committedSession = CommittedAuthSession(
            uid = uid,
            email = email,
            sessionEpoch = expectedEpoch,
            operationSeq = operationSeq,
            loginTicket = loginTicket
        )
        return true
    }

    @Synchronized
    fun clearPendingSessionIfMatches(
        ownerOperationSeq: Long,
        ownerLoginTicket: Long,
        expectedUid: String,
        expectedEpoch: Long
    ): Boolean {
        val pending = pendingSession ?: return false
        if (pending.ownerOperationSeq != ownerOperationSeq ||
            pending.ownerLoginTicket != ownerLoginTicket ||
            pending.uid != expectedUid ||
            pending.sessionEpoch != expectedEpoch
        ) {
            return false
        }
        pendingSession = null
        return true
    }

    @Synchronized
    fun clearPendingSession() {
        pendingSession = null
    }

    @Synchronized
    fun clearCommittedSession() {
        committedSession = null
    }

    @Synchronized
    fun currentPendingSession(): PendingAuthSession? = pendingSession

    @Synchronized
    fun currentCommittedSession(): CommittedAuthSession? = committedSession

    @Synchronized
    fun ensureActiveEpoch(uid: String): Long {
        require(uid.isNotBlank()) { "AuthSessionTracker requires a non-blank uid." }
        if (currentUid != uid || currentEpoch <= 0L) {
            val allocated = nextEpoch++
            currentUid = uid
            currentEpoch = allocated
            latestAllocatedEpoch = allocated
        }
        return currentEpoch
    }

    @Synchronized
    fun onSignedOut() {
        currentUid = null
        currentEpoch = 0L
        nextEpoch++
        pendingSession = null
        committedSession = null
    }

    @Synchronized
    fun onSignedOutIfMatches(expectedUid: String, expectedEpoch: Long): Boolean {
        if (expectedEpoch <= 0L || currentUid != expectedUid || currentEpoch != expectedEpoch) {
            return false
        }
        onSignedOut()
        return true
    }

    @Synchronized
    fun onSignedOutIfNeeded() {
        if (currentUid != null || currentEpoch != 0L || pendingSession != null || committedSession != null) {
            onSignedOut()
        }
    }

    @Synchronized
    fun onAuthStateChanged(observedUid: String?) {
        if (disposed) return
        if (observedUid.isNullOrBlank()) {
            onSignedOutIfNeeded()
        } else {
            if (committedSession != null && committedSession?.uid != observedUid) {
                committedSession = null
            }
            if (pendingSession != null && pendingSession?.uid != observedUid) {
                pendingSession = null
            }
            ensureActiveEpoch(observedUid)
        }
    }

    @Synchronized
    fun isEpochActive(uid: String, epoch: Long): Boolean {
        return epoch > 0L && currentUid == uid && currentEpoch == epoch
    }

    @Synchronized
    fun isAuthorizedEpochActive(uid: String, epoch: Long): Boolean {
        if (inFlightAuthOpsCount > 0 || pendingSignOutCount > 0 || pendingSession != null) {
            return false
        }
        return isEpochActive(uid, epoch)
    }

    @Synchronized
    fun hasPendingOrInFlightAuth(): Boolean {
        return inFlightAuthOpsCount > 0 || pendingSignOutCount > 0 || pendingSession != null
    }

    @Synchronized
    fun evaluateSessionAccess(observedUid: String?, observedEmail: String?): AuthSessionSnapshot {
        if (inFlightAuthOpsCount > 0 || pendingSignOutCount > 0) {
            return AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS)
        }
        if (observedUid.isNullOrBlank()) {
            onSignedOutIfNeeded()
            return AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
        }
        if (pendingSession != null) {
            return AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.PENDING_VERIFICATION)
        }
        val epoch = ensureActiveEpoch(observedUid)
        return AuthSessionSnapshot.Authenticated(
            AuthenticatedAuthSession(
                uid = observedUid,
                email = observedEmail,
                sessionEpoch = epoch
            )
        )
    }

    @Synchronized
    fun hasSessionBeenReplacedSince(expectedEpoch: Long): Boolean {
        return latestAllocatedEpoch > expectedEpoch
    }

    @Synchronized
    fun currentUidOrNull(): String? = currentUid

    @Synchronized
    fun currentAuthorizedUidOrNull(): String? {
        if (inFlightAuthOpsCount > 0 || pendingSignOutCount > 0 || pendingSession != null) {
            return null
        }
        return currentUid
    }

    @Synchronized
    fun isDisposed(): Boolean = disposed

    @Synchronized
    fun dispose() {
        if (disposed) return
        disposed = true
        listenerRegistration?.close()
    }

    override fun close() {
        dispose()
    }
}

class FirebaseAuthSessionProvider internal constructor(
    private val sessionReader: () -> Pair<String, String?>?,
    private val sessionTracker: AuthSessionTracker
) : AuthSessionProvider {
    internal constructor(
        auth: FirebaseAuth,
        sessionTracker: AuthSessionTracker
    ) : this(
        sessionReader = {
            auth.currentUser?.let { user -> user.uid to user.email }
        },
        sessionTracker = sessionTracker
    )

    override fun getSessionSnapshot(): AuthSessionSnapshot {
        val current = sessionReader()
        return sessionTracker.evaluateSessionAccess(
            observedUid = current?.first,
            observedEmail = current?.second
        )
    }

    override fun getCurrentSession(): AuthenticatedAuthSession? {
        return (getSessionSnapshot() as? AuthSessionSnapshot.Authenticated)?.session
    }
}
