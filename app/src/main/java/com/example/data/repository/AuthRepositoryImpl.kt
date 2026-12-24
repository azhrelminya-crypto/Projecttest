package com.example.data.repository

import com.example.data.local.AuthPreferences
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.SignOutResult
import com.example.domain.repository.AuthRemoteGateway
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.UserRepository
import com.example.security.EmployeeIdAuthMapper
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AuthRepositoryImpl(
    private val remoteDataSource: AuthRemoteGateway,
    private val userRepository: UserRepository,
    private val authPreferences: AuthPreferences
) : AuthRepository {

    internal val remoteDataSourceRef: AuthRemoteGateway
        get() = remoteDataSource

    // Short-lived mutex protecting local Room/SharedPreferences mutations and sign-out ordering.
    // Never held across remote network operations.
    private val repoMutex = Mutex()
    private var signOutGeneration: Long = 0L

    override suspend fun login(
        employeeId: String,
        password: String,
        rememberEmployeeId: Boolean,
        keepSignedIn: Boolean
    ): AuthOutcome {
        val normalizedId = EmployeeIdAuthMapper.normalize(employeeId)
        val startSignOutGen = repoMutex.withLock { signOutGeneration }

        return remoteDataSource.signInAndVerify(normalizedId, password) { handle ->
            repoMutex.withLock {
                val stillOwned = handle.isStillOwned()
                if (signOutGeneration != startSignOutGen || !stillOwned) {
                    return@withLock AuthOutcome.Failure(
                        reason = AuthFailureReason.UID_MISMATCH,
                        message = if (signOutGeneration != startSignOutGen) {
                            "تم تسجيل الخروج أثناء عملية تسجيل الدخول."
                        } else {
                            "تغيرت جلسة المصادقة أثناء إتمام تسجيل الدخول؛ يرجى المحاولة مجددًا."
                        }
                    )
                }

                userRepository.saveVerifiedUser(
                    ServerVerifiedUser.fromServerVerification(handle.user, handle.proof)
                )

                withContext(NonCancellable) {
                    if (!handle.confirmCommit()) {
                        return@withContext AuthOutcome.Failure(
                            reason = AuthFailureReason.UID_MISMATCH,
                            message = "تغيرت جلسة المصادقة قبل اعتماد التحقق السحابي؛ يرجى إعادة التحقق."
                        )
                    }
                    authPreferences.saveLoginPreferences(
                        employeeId = normalizedId,
                        rememberEmployeeId = rememberEmployeeId,
                        keepSignedIn = keepSignedIn
                    )
                    AuthOutcome.Success(
                        user = handle.user,
                        verificationState = handle.proof
                    )
                }
            }
        }
    }

    override suspend fun restorePersistentSession(): AuthOutcome? {
        val (keepSignedIn, preSnapshot, startSignOutGen) = repoMutex.withLock {
            Triple(
                authPreferences.isKeepSignedInEnabled(),
                remoteDataSource.getCurrentSessionSnapshot(),
                signOutGeneration
            )
        }
        if (!keepSignedIn) {
            return when (preSnapshot) {
                is AuthSessionSnapshot.Authenticated -> {
                    val session = preSnapshot.session
                    val canAttemptSignOut = repoMutex.withLock {
                        signOutGeneration == startSignOutGen && !authPreferences.isKeepSignedInEnabled()
                    }
                    if (!canAttemptSignOut) {
                        return null
                    }
                    val signedOut = remoteDataSource.safeSignOutIfMatches(
                        expectedUid = session.uid,
                        expectedEmail = session.email,
                        expectedSessionEpoch = session.sessionEpoch
                    )
                    if (!signedOut) {
                        val latestSnapshot = remoteDataSource.getCurrentSessionSnapshot()
                        if (latestSnapshot is AuthSessionSnapshot.Blocked &&
                            latestSnapshot.reason != AuthSessionReadBlockReason.UNAUTHENTICATED
                        ) {
                            return AuthOutcome.Failure(
                                reason = AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
                                message = "توجد عملية مصادقة قيد التنفيذ أو بانتظار التحقق؛ تعذر إنهاء الجلسة السابقة حاليًا."
                            )
                        }
                    }
                    null
                }
                is AuthSessionSnapshot.Blocked -> {
                    when (preSnapshot.reason) {
                        AuthSessionReadBlockReason.UNAUTHENTICATED -> null
                        AuthSessionReadBlockReason.PENDING_VERIFICATION,
                        AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS -> AuthOutcome.Failure(
                            reason = AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
                            message = "توجد عملية مصادقة قيد التنفيذ أو بانتظار التحقق؛ تعذر إنهاء الجلسة السابقة حاليًا."
                        )
                    }
                }
            }
        }
        return verifyActiveSession()
    }

    override suspend fun verifyActiveSession(): AuthOutcome? {
        val (preSnapshot, startSignOutGen) = repoMutex.withLock {
            remoteDataSource.getCurrentSessionSnapshot() to signOutGeneration
        }
        val preSession = when (preSnapshot) {
            is AuthSessionSnapshot.Authenticated -> preSnapshot.session
            is AuthSessionSnapshot.Blocked -> {
                return when (preSnapshot.reason) {
                    AuthSessionReadBlockReason.UNAUTHENTICATED -> null
                    AuthSessionReadBlockReason.PENDING_VERIFICATION,
                    AuthSessionReadBlockReason.AUTH_OPERATION_IN_PROGRESS -> AuthOutcome.Failure(
                        reason = AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
                        message = "توجد عملية مصادقة قيد التنفيذ أو بانتظار التحقق؛ تعذر اعتماد الجلسة الانتقالية."
                    )
                }
            }
        }

        val preEmployeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(preSession.email)
        val outcome = remoteDataSource.verifyCurrentSession { handle ->
            repoMutex.withLock {
                val liveSnapshot = remoteDataSource.getCurrentSessionSnapshot()
                val liveSession = (liveSnapshot as? AuthSessionSnapshot.Authenticated)?.session
                val stillOwned = handle.isStillOwned()
                val sessionStillMatchesPre = signOutGeneration == startSignOutGen &&
                    stillOwned &&
                    liveSession != null &&
                    liveSession.uid == preSession.uid &&
                    liveSession.email == preSession.email &&
                    liveSession.sessionEpoch == preSession.sessionEpoch &&
                    handle.proof.uid == preSession.uid &&
                    handle.proof.internalEmail == preSession.email &&
                    handle.proof.sessionEpoch == preSession.sessionEpoch

                if (!sessionStillMatchesPre) {
                    return@withLock AuthOutcome.Failure(
                        reason = AuthFailureReason.UID_MISMATCH,
                        message = "تعارض هوية الجلسة أثناء إعادة التحقق السحابي؛ يرجى إعادة التحقق."
                    )
                }

                userRepository.saveVerifiedUser(
                    ServerVerifiedUser.fromServerVerification(handle.user, handle.proof)
                )

                withContext(NonCancellable) {
                    if (!handle.confirmCommit()) {
                        AuthOutcome.Failure(
                            reason = AuthFailureReason.UID_MISMATCH,
                            message = "تغيرت جلسة المصادقة قبل اعتماد التحقق السحابي؛ يرجى إعادة التحقق."
                        )
                    } else {
                        AuthOutcome.Success(
                            user = handle.user,
                            verificationState = handle.proof
                        )
                    }
                }
            }
        } ?: return null

        if (outcome is AuthOutcome.Success) {
            return outcome
        }

        return repoMutex.withLock {
            val liveSnapshot = remoteDataSource.getCurrentSessionSnapshot()
            val liveSession = (liveSnapshot as? AuthSessionSnapshot.Authenticated)?.session
            val sessionStillMatchesPre = signOutGeneration == startSignOutGen &&
                liveSession != null &&
                liveSession.uid == preSession.uid &&
                liveSession.email == preSession.email &&
                liveSession.sessionEpoch == preSession.sessionEpoch

            when (outcome) {
                is AuthOutcome.Success -> outcome

                is AuthOutcome.Failure -> {
                    when (outcome.reason) {
                        AuthFailureReason.NETWORK_UNAVAILABLE -> {
                            // Never grant OfflineCached using a stale preSession if the live session changed or ended.
                            if (!sessionStillMatchesPre) {
                                return@withLock AuthOutcome.Failure(
                                    reason = AuthFailureReason.UID_MISMATCH,
                                    message = "تغيرت جلسة المصادقة أثناء محاولة التحقق؛ تعذر الاعتماد على الجلسة المحلية."
                                )
                            }

                            val liveEmployeeId = EmployeeIdAuthMapper.extractEmployeeIdFromEmail(liveSession.email)
                            if (liveEmployeeId != null) {
                                val expectedEmail = EmployeeIdAuthMapper.deriveInternalEmail(liveEmployeeId)
                                val cachedUser = userRepository.getUser(liveEmployeeId)
                                if (cachedUser != null &&
                                    cachedUser.uid == liveSession.uid &&
                                    cachedUser.employeeId == liveEmployeeId &&
                                    cachedUser.internalEmail == expectedEmail &&
                                    liveSession.email == expectedEmail &&
                                    cachedUser.isActive &&
                                    cachedUser.isApproved &&
                                    EmployeeIdAuthMapper.isValidAdministrationBinding(
                                        cachedUser.role,
                                        cachedUser.administrationId
                                    )
                                ) {
                                    return@withLock AuthOutcome.Success(
                                        user = cachedUser,
                                        verificationState = AuthVerificationState.OfflineCached
                                    )
                                }
                            }
                            outcome
                        }

                        AuthFailureReason.OPERATION_ABORTED,
                        AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
                        AuthFailureReason.UNKNOWN_ERROR,
                        AuthFailureReason.INVALID_INPUT -> {
                            // Do NOT treat aborted/unknown transient operations as offline success or account rejection,
                            // and do NOT clear keepSignedIn.
                            if (!sessionStillMatchesPre && liveSession != null) {
                                AuthOutcome.Failure(
                                    reason = AuthFailureReason.UID_MISMATCH,
                                    message = "تغيرت جلسة المصادقة أثناء التحقق السحابي."
                                )
                            } else {
                                outcome
                            }
                        }

                        else -> {
                            // Explicit account, identity, or permission rejection:
                            // Only clear keepSignedIn / update local flags if this session still owns the outcome
                            // (never mutate preferences or flags of a newer session).
                            val stillOwned = signOutGeneration == startSignOutGen &&
                                remoteDataSource.isSessionOwnedOrEndedWithoutReplacement(
                                    expectedUid = preSession.uid,
                                    expectedSessionEpoch = preSession.sessionEpoch
                                )
                            if (!stillOwned) {
                                return@withLock AuthOutcome.Failure(
                                    reason = AuthFailureReason.UID_MISMATCH,
                                    message = "تغيرت جلسة المصادقة؛ تم تجاهل نتيجة التحقق القديمة."
                                )
                            }

                            authPreferences.clearKeepSignedIn()
                            if (preEmployeeId != null) {
                                when (outcome.reason) {
                                    AuthFailureReason.ACCOUNT_INACTIVE -> {
                                        userRepository.updateLocalVerificationFlags(
                                            employeeId = preEmployeeId,
                                            isActive = false
                                        )
                                    }
                                    AuthFailureReason.ACCOUNT_NOT_APPROVED -> {
                                        userRepository.updateLocalVerificationFlags(
                                            employeeId = preEmployeeId,
                                            isApproved = false
                                        )
                                    }
                                    else -> Unit
                                }
                            }
                            outcome
                        }
                    }
                }
            }
        }
    }

    override suspend fun signOut(): SignOutResult {
        return withContext(NonCancellable) {
            val reservedSignOutOpSeq = repoMutex.withLock {
                signOutGeneration++
                authPreferences.clearKeepSignedIn()
                remoteDataSource.reserveSignOut()
            }
            remoteDataSource.completeReservedSignOut(reservedSignOutOpSeq)
        }
    }

    override fun getRememberedEmployeeId(): String = authPreferences.getRememberedEmployeeId()
    override fun isRememberEmployeeIdEnabled(): Boolean = authPreferences.isRememberEmployeeIdEnabled()
    override fun isKeepSignedInEnabled(): Boolean = authPreferences.isKeepSignedInEnabled()
}
