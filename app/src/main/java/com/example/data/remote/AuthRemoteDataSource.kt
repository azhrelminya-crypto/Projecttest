package com.example.data.remote

import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.SignOutResult
import com.example.domain.repository.AuthRemoteGateway
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.VerifiedSessionCommitHandle
import com.example.security.EmployeeIdAuthMapper
import com.example.security.RemoteUserSnapshotData
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

internal data class AuthBackendUser(
    val uid: String,
    val email: String?
)

internal interface AuthBackendClient {
    val currentUser: AuthBackendUser?
    suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser?
    fun signOut()
}

internal interface UserProfileServerSource {
    suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData
}

internal class FirebaseAuthBackendClient(
    private val auth: FirebaseAuth
) : AuthBackendClient {

    override val currentUser: AuthBackendUser?
        get() = auth.currentUser?.takeIf { it.uid.isNotBlank() }?.let { user ->
            AuthBackendUser(uid = user.uid, email = user.email)
        }

    override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser? {
        val app = auth.app
        val rawKey = app.options.apiKey
        val keyFingerprint = if (rawKey.length > 8) "${rawKey.take(4)}...${rawKey.takeLast(4)}" else "***"
        android.util.Log.d(
            "AuthDiagnostic",
            "Sign-in start: appName=${app.name}, projectId=${app.options.projectId}, apiKeyFingerprint=$keyFingerprint, currentUserBefore=${auth.currentUser?.uid != null}"
        )

        val result = try {
            auth.signInWithEmailAndPassword(email, password).await()
        } catch (e: FirebaseAuthException) {
            android.util.Log.e(
                "AuthDiagnostic",
                "FirebaseAuthException: errorCode=${e.errorCode}, type=${e::class.java.simpleName}, message=${e.message}, cause=${e.cause?.javaClass?.simpleName}"
            )
            throw e
        } catch (t: Throwable) {
            android.util.Log.e(
                "AuthDiagnostic",
                "Sign-in exception: type=${t::class.java.simpleName}, message=${t.message}"
            )
            throw t
        }

        val firebaseUser = result.user
        if (firebaseUser == null || firebaseUser.uid.isBlank()) {
            android.util.Log.e("AuthDiagnostic", "Sign-in returned null or blank user")
            return null
        }

        val tokenResult = try {
            firebaseUser.getIdToken(false).await()
        } catch (e: Exception) {
            android.util.Log.e("AuthDiagnostic", "Failed to retrieve ID token: ${e.message}")
            throw e
        }

        if (tokenResult.token.isNullOrBlank()) {
            android.util.Log.e("AuthDiagnostic", "ID token is null or blank")
            return null
        }

        android.util.Log.d(
            "AuthDiagnostic",
            "Sign-in success: currentUserAfter=true, hasValidToken=true"
        )
        return AuthBackendUser(uid = firebaseUser.uid, email = firebaseUser.email)
    }

    override fun signOut() {
        val app = auth.app
        android.util.Log.d("AuthDiagnostic", "Sign-out: appName=${app.name}, currentUserBefore=${auth.currentUser?.uid != null}")
        auth.signOut()
        android.util.Log.d("AuthDiagnostic", "Sign-out complete: currentUserAfter=${auth.currentUser?.uid != null}")
    }
}

private class FirestoreServerProfileSource(
    private val db: FirebaseFirestore
) : UserProfileServerSource {
    override suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData {
        val snapshot = db.collection("users")
            .document(employeeId)
            .get(Source.SERVER)
            .await()

        return RemoteUserSnapshotData(
            exists = snapshot.exists(),
            uid = snapshot.getString("uid"),
            employeeId = snapshot.getString("employeeId"),
            fullName = snapshot.get("fullName"),
            roleRaw = snapshot.getString("role"),
            administrationId = snapshot.getString("administrationId"),
            specialization = snapshot.get("specialization"),
            phone = snapshot.get("phone"),
            internalEmail = snapshot.getString("internalEmail"),
            isActive = snapshot.getBoolean("isActive"),
            isApproved = snapshot.getBoolean("isApproved"),
            rawCreatedAt = snapshot.get("createdAt"),
            rawUpdatedAt = snapshot.get("updatedAt")
        )
    }
}

class AuthRemoteDataSource internal constructor(
    private val profileSource: UserProfileServerSource,
    private val sessionTracker: AuthSessionTracker,
    private val coordinator: AuthSdkOperationCoordinator
) : AuthRemoteGateway {

    internal constructor(
        authClient: AuthBackendClient,
        profileSource: UserProfileServerSource,
        sessionTracker: AuthSessionTracker,
        authCallWaitTimeoutMillis: Long? = 20_000L
    ) : this(
        profileSource = profileSource,
        sessionTracker = sessionTracker,
        coordinator = AuthSdkOperationCoordinator(
            authClient = authClient,
            sessionTracker = sessionTracker,
            authCallWaitTimeoutMillis = authCallWaitTimeoutMillis
        )
    )

    internal constructor(
        auth: FirebaseAuth,
        db: FirebaseFirestore,
        sessionTracker: AuthSessionTracker,
        coordinator: AuthSdkOperationCoordinator = AuthSdkOperationCoordinator(
            authClient = FirebaseAuthBackendClient(auth),
            sessionTracker = sessionTracker
        )
    ) : this(
        profileSource = FirestoreServerProfileSource(db),
        sessionTracker = sessionTracker,
        coordinator = coordinator
    )

    internal val sessionTrackerRef: AuthSessionTracker
        get() = sessionTracker

    internal val coordinatorRef: AuthSdkOperationCoordinator
        get() = coordinator

    fun dispose() {
        coordinator.dispose()
    }

    override fun getCurrentSessionSnapshot(): AuthSessionSnapshot {
        val currentUser = coordinator.currentUser
        return sessionTracker.evaluateSessionAccess(
            observedUid = currentUser?.uid,
            observedEmail = currentUser?.email
        )
    }

    override fun getCurrentSession(): AuthenticatedAuthSession? {
        return (getCurrentSessionSnapshot() as? AuthSessionSnapshot.Authenticated)?.session
    }

    override suspend fun signInAndVerify(rawEmployeeId: String, password: String): AuthOutcome {
        return signInAndVerify(
            rawEmployeeId = rawEmployeeId,
            password = password,
            onServerVerifiedBeforeCommit = null
        )
    }

    override suspend fun signInAndVerify(
        rawEmployeeId: String,
        password: String,
        onServerVerifiedBeforeCommit: (suspend (VerifiedSessionCommitHandle) -> AuthOutcome)?
    ): AuthOutcome {
        val normalizedId = EmployeeIdAuthMapper.normalize(rawEmployeeId)
        if (!EmployeeIdAuthMapper.isValidNormalizedId(normalizedId)) {
            return AuthOutcome.Failure(
                reason = AuthFailureReason.INVALID_INPUT,
                message = "صيغة رقم السجل الوظيفي غير صالحة. استخدم حروفًا إنجليزية وأرقامًا فقط (3 إلى 40 حرفًا)."
            )
        }
        if (password.isBlank()) {
            return AuthOutcome.Failure(
                reason = AuthFailureReason.INVALID_INPUT,
                message = "يرجى إدخال كلمة المرور."
            )
        }

        val derivedEmail = EmployeeIdAuthMapper.deriveInternalEmail(normalizedId)
        val signInResult = coordinator.signIn(derivedEmail, password)

        if (signInResult !is CoordinatorSignInResult.Success) {
            return mapSignInFailure(signInResult)
        }

        try {
            currentCoroutineContext().ensureActive()
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                coordinator.cleanupCancelledSignIn(
                    operationSeq = signInResult.operationSeq,
                    loginTicket = signInResult.loginTicket,
                    expectedUid = signInResult.user.uid,
                    expectedEmail = derivedEmail,
                    expectedSessionEpoch = signInResult.sessionEpoch
                )
                coordinator.cleanupSupersededPendingSession(
                    ownerOperationSeq = signInResult.operationSeq,
                    ownerLoginTicket = signInResult.loginTicket,
                    expectedUid = signInResult.user.uid,
                    expectedEmail = derivedEmail,
                    expectedSessionEpoch = signInResult.sessionEpoch
                )
            }
            throw e
        }

        // FirebaseAuth call lock is ALREADY released before querying Firestore Source.SERVER.
        return verifyUserProfileDocument(
            authUid = signInResult.user.uid,
            normalizedEmployeeId = normalizedId,
            derivedEmail = derivedEmail,
            expectedSessionEpoch = signInResult.sessionEpoch,
            signOutOnTransientError = true,
            expectedLoginTicket = signInResult.loginTicket,
            expectedOperationSeq = signInResult.operationSeq,
            onServerVerifiedBeforeCommit = onServerVerifiedBeforeCommit
        )
    }

    private fun mapSignInFailure(result: CoordinatorSignInResult): AuthOutcome.Failure =
        when (result) {
            is CoordinatorSignInResult.InvalidCredentials -> AuthOutcome.Failure(
                reason = AuthFailureReason.INVALID_CREDENTIALS,
                message = if (result.isInvalidUser) {
                    "رقم السجل الوظيفي غير مسجل أو تم تعطيله."
                } else {
                    "رقم السجل الوظيفي أو كلمة المرور غير صحيحة."
                }
            )
            CoordinatorSignInResult.OperationNotAllowed -> AuthOutcome.Failure(
                reason = AuthFailureReason.PERMISSION_DENIED,
                message = "عملية المصادقة غير مسموح بها حالياً. يرجى مراجعة إعدادات الحساب."
            )
            CoordinatorSignInResult.NetworkUnavailable -> AuthOutcome.Failure(
                reason = AuthFailureReason.NETWORK_UNAVAILABLE,
                message = "يتعذر تسجيل الدخول دون اتصال بالإنترنت. يرجى التحقق من الشبكة."
            )
            CoordinatorSignInResult.OperationInProgress -> AuthOutcome.Failure(
                reason = AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
                message = "توجد عملية مصادقة قيد التنفيذ حاليًا؛ يرجى المحاولة مرة أخرى بعد لحظات."
            )
            CoordinatorSignInResult.Superseded -> AuthOutcome.Failure(
                reason = AuthFailureReason.UID_MISMATCH,
                message = "بدأت عملية تسجيل دخول أحدث أو تم تسجيل الخروج؛ تم إلغاء المحاولة السابقة."
            )
            CoordinatorSignInResult.EmailMismatch -> AuthOutcome.Failure(
                reason = AuthFailureReason.EMAIL_MISMATCH,
                message = "البريد المؤسسي المرتبط بالحساب غير مطابق للصيغة المعيارية."
            )
            CoordinatorSignInResult.MissingUser -> AuthOutcome.Failure(
                reason = AuthFailureReason.UNKNOWN_ERROR,
                message = "تعذر الحصول على بيانات الجلسة بعد المصادقة."
            )
            CoordinatorSignInResult.UnknownError -> AuthOutcome.Failure(
                reason = AuthFailureReason.UNKNOWN_ERROR,
                message = "حدث خطأ غير متوقع أثناء إتمام المصادقة. يرجى المحاولة لاحقًا."
            )
            is CoordinatorSignInResult.Success -> error("Success cannot be mapped to Failure")
        }

    override suspend fun verifyCurrentSession(): AuthOutcome? {
        return verifyCurrentSession(onServerVerifiedBeforeCommit = null)
    }

    override suspend fun verifyCurrentSession(
        onServerVerifiedBeforeCommit: (suspend (VerifiedSessionCommitHandle) -> AuthOutcome)?
    ): AuthOutcome? {
        return when (val prep = coordinator.prepareSessionVerification()) {
            SessionVerificationPrepResult.NoSession -> null
            is SessionVerificationPrepResult.AuthOperationInProgress -> AuthOutcome.Failure(
                reason = AuthFailureReason.AUTH_OPERATION_IN_PROGRESS,
                message = "توجد عملية مصادقة قيد التنفيذ أو بانتظار التحقق؛ تعذر اعتماد الجلسة الانتقالية."
            )
            is SessionVerificationPrepResult.InvalidSessionNeedsSignOut -> {
                if (prep.sessionEpoch == null) {
                    coordinator.signOutInvalidBlankUidIfPresent()
                } else {
                    coordinator.signOutIfMatches(
                        expectedUid = prep.uid,
                        expectedEmail = prep.email,
                        expectedSessionEpoch = prep.sessionEpoch
                    )
                }
                AuthOutcome.Failure(reason = prep.reason, message = prep.message)
            }
            is SessionVerificationPrepResult.Ready -> {
                verifyUserProfileDocument(
                    authUid = prep.authUid,
                    normalizedEmployeeId = prep.normalizedEmployeeId,
                    derivedEmail = prep.derivedEmail,
                    expectedSessionEpoch = prep.expectedSessionEpoch,
                    signOutOnTransientError = false,
                    expectedLoginTicket = null,
                    expectedOperationSeq = null,
                    onServerVerifiedBeforeCommit = onServerVerifiedBeforeCommit
                )
            }
        }
    }

    private suspend fun verifyUserProfileDocument(
        authUid: String,
        normalizedEmployeeId: String,
        derivedEmail: String,
        expectedSessionEpoch: Long,
        signOutOnTransientError: Boolean,
        expectedLoginTicket: Long?,
        expectedOperationSeq: Long?,
        onServerVerifiedBeforeCommit: (suspend (VerifiedSessionCommitHandle) -> AuthOutcome)? = null
    ): AuthOutcome {
        val docPath = "users/$normalizedEmployeeId"
        return try {
            val data = profileSource.fetchUserProfileFromServer(normalizedEmployeeId)
            currentCoroutineContext().ensureActive()

            val validation = UserProfileValidator.validate(
                data = data,
                expectedAuthUid = authUid,
                expectedEmployeeId = normalizedEmployeeId,
                expectedInternalEmail = derivedEmail
            )

            val stillOwned = withContext(NonCancellable) {
                coordinator.isSessionStillOwned(
                    expectedUid = authUid,
                    expectedEmail = derivedEmail,
                    expectedSessionEpoch = expectedSessionEpoch,
                    expectedLoginTicket = expectedLoginTicket,
                    expectedOperationSeq = expectedOperationSeq
                ).also { owned ->
                    if (!owned) {
                        cleanupSupersededPendingIfNeeded(
                            expectedOperationSeq = expectedOperationSeq,
                            expectedLoginTicket = expectedLoginTicket,
                            authUid = authUid,
                            derivedEmail = derivedEmail,
                            expectedSessionEpoch = expectedSessionEpoch
                        )
                    }
                }
            }
            if (!stillOwned) {
                return sessionChangedFailure("تغيرت جلسة المصادقة أثناء التحقق السحابي؛ يرجى إعادة التحقق.")
            }

            when (validation) {
                is UserProfileValidationResult.Invalid -> withContext(NonCancellable) {
                    val signedOut = coordinator.signOutIfMatches(
                        expectedUid = authUid,
                        expectedEmail = derivedEmail,
                        expectedSessionEpoch = expectedSessionEpoch,
                        expectedLoginTicket = expectedLoginTicket,
                        expectedOperationSeq = expectedOperationSeq
                    )
                    if (!signedOut &&
                        !coordinator.isSessionStillOwned(
                            expectedUid = authUid,
                            expectedEmail = derivedEmail,
                            expectedSessionEpoch = expectedSessionEpoch,
                            expectedLoginTicket = expectedLoginTicket,
                            expectedOperationSeq = expectedOperationSeq
                        )
                    ) {
                        cleanupSupersededPendingIfNeeded(
                            expectedOperationSeq = expectedOperationSeq,
                            expectedLoginTicket = expectedLoginTicket,
                            authUid = authUid,
                            derivedEmail = derivedEmail,
                            expectedSessionEpoch = expectedSessionEpoch
                        )
                        sessionChangedFailure("تغيرت جلسة المصادقة أثناء التحقق السحابي؛ تم تجاهل النتيجة السابقة.")
                    } else {
                        AuthOutcome.Failure(
                            reason = validation.reason,
                            message = validation.message
                        )
                    }
                }

                is UserProfileValidationResult.Valid -> {
                    val verifiedUser = validation.user
                    val proof = AuthVerificationState.ServerVerified(
                        uid = verifiedUser.uid,
                        employeeId = verifiedUser.employeeId,
                        internalEmail = verifiedUser.internalEmail,
                        sessionEpoch = expectedSessionEpoch
                    )
                    val isStillOwnedLambda: suspend () -> Boolean = {
                        withContext(NonCancellable) {
                            coordinator.isSessionStillOwned(
                                expectedUid = verifiedUser.uid,
                                expectedEmail = verifiedUser.internalEmail,
                                expectedSessionEpoch = expectedSessionEpoch,
                                expectedLoginTicket = expectedLoginTicket,
                                expectedOperationSeq = expectedOperationSeq
                            ).also { owned ->
                                if (!owned) {
                                    cleanupSupersededPendingIfNeeded(
                                        expectedOperationSeq = expectedOperationSeq,
                                        expectedLoginTicket = expectedLoginTicket,
                                        authUid = authUid,
                                        derivedEmail = derivedEmail,
                                        expectedSessionEpoch = expectedSessionEpoch
                                    )
                                }
                            }
                        }
                    }
                    val confirmCommitLambda: suspend () -> Boolean = {
                        withContext(NonCancellable) {
                            coordinator.confirmSessionVerified(
                                expectedUid = verifiedUser.uid,
                                expectedEmail = verifiedUser.internalEmail,
                                expectedSessionEpoch = expectedSessionEpoch,
                                expectedLoginTicket = expectedLoginTicket,
                                expectedOperationSeq = expectedOperationSeq
                            ).also { confirmed ->
                                if (!confirmed) {
                                    cleanupSupersededPendingIfNeeded(
                                        expectedOperationSeq = expectedOperationSeq,
                                        expectedLoginTicket = expectedLoginTicket,
                                        authUid = authUid,
                                        derivedEmail = derivedEmail,
                                        expectedSessionEpoch = expectedSessionEpoch
                                    )
                                }
                            }
                        }
                    }

                    if (onServerVerifiedBeforeCommit != null) {
                        onServerVerifiedBeforeCommit(
                            VerifiedSessionCommitHandle(
                                user = verifiedUser,
                                proof = proof,
                                isStillOwned = isStillOwnedLambda,
                                confirmCommit = confirmCommitLambda
                            )
                        )
                    } else {
                        if (!confirmCommitLambda()) {
                            sessionChangedFailure("تغيرت جلسة المصادقة قبل اعتماد التحقق السحابي؛ يرجى إعادة التحقق.")
                        } else {
                            AuthOutcome.Success(
                                user = verifiedUser,
                                verificationState = proof
                            )
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            if (signOutOnTransientError && expectedLoginTicket != null) {
                withContext(NonCancellable) {
                    val signedOut = coordinator.signOutIfMatches(
                        expectedUid = authUid,
                        expectedEmail = derivedEmail,
                        expectedSessionEpoch = expectedSessionEpoch,
                        expectedLoginTicket = expectedLoginTicket,
                        expectedOperationSeq = expectedOperationSeq
                    )
                    if (!signedOut) {
                        cleanupSupersededPendingIfNeeded(
                            expectedOperationSeq = expectedOperationSeq,
                            expectedLoginTicket = expectedLoginTicket,
                            authUid = authUid,
                            derivedEmail = derivedEmail,
                            expectedSessionEpoch = expectedSessionEpoch
                        )
                    }
                }
            }
            throw e
        } catch (e: FirebaseFirestoreException) {
            currentCoroutineContext().ensureActive()
            handleFirestoreError(e, OperationType.GET, docPath)
            handleVerificationError(
                authUid = authUid,
                derivedEmail = derivedEmail,
                expectedSessionEpoch = expectedSessionEpoch,
                expectedLoginTicket = expectedLoginTicket,
                expectedOperationSeq = expectedOperationSeq,
                signOutOnTransientError = signOutOnTransientError,
                failureForOwnedSession = when (e.code) {
                    FirebaseFirestoreException.Code.UNAVAILABLE -> AuthOutcome.Failure(
                        reason = AuthFailureReason.NETWORK_UNAVAILABLE,
                        message = "تعذر التحقق من الملف الوظيفي لعدم توفر الاتصال بالخادم."
                    )
                    FirebaseFirestoreException.Code.DEADLINE_EXCEEDED -> AuthOutcome.Failure(
                        reason = AuthFailureReason.NETWORK_UNAVAILABLE,
                        message = "انتهت مهلة الاتصال بالخادم أثناء التحقق من الملف الوظيفي."
                    )
                    FirebaseFirestoreException.Code.PERMISSION_DENIED -> AuthOutcome.Failure(
                        reason = AuthFailureReason.PERMISSION_DENIED,
                        message = "تم رفض الوصول: بيانات الحساب غير متطابقة أو غير مصرح لها."
                    )
                    FirebaseFirestoreException.Code.UNAUTHENTICATED -> AuthOutcome.Failure(
                        reason = AuthFailureReason.UID_MISMATCH,
                        message = "انتهت صلاحية الجلسة على الخادم؛ يرجى إعادة تسجيل الدخول."
                    )
                    FirebaseFirestoreException.Code.ABORTED,
                    FirebaseFirestoreException.Code.CANCELLED -> AuthOutcome.Failure(
                        reason = AuthFailureReason.OPERATION_ABORTED,
                        message = "تم إيقاف عملية التحقق مؤقتًا قبل اكتمالها؛ يرجى المحاولة مرة أخرى."
                    )
                    else -> AuthOutcome.Failure(
                        reason = AuthFailureReason.UNKNOWN_ERROR,
                        message = "تعذر التحقق من الملف الوظيفي في الوقت الحالي. يرجى المحاولة لاحقًا."
                    )
                },
                forceSignOut = e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED ||
                    e.code == FirebaseFirestoreException.Code.UNAUTHENTICATED
            )
        } catch (e: FirebaseNetworkException) {
            currentCoroutineContext().ensureActive()
            handleFirestoreError(e, OperationType.GET, docPath)
            handleVerificationError(
                authUid = authUid,
                derivedEmail = derivedEmail,
                expectedSessionEpoch = expectedSessionEpoch,
                expectedLoginTicket = expectedLoginTicket,
                expectedOperationSeq = expectedOperationSeq,
                signOutOnTransientError = signOutOnTransientError,
                failureForOwnedSession = AuthOutcome.Failure(
                    reason = AuthFailureReason.NETWORK_UNAVAILABLE,
                    message = "تعذر التحقق من الملف الوظيفي لعدم توفر الاتصال بالخادم."
                ),
                forceSignOut = false
            )
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            handleFirestoreError(e, OperationType.GET, docPath)
            handleVerificationError(
                authUid = authUid,
                derivedEmail = derivedEmail,
                expectedSessionEpoch = expectedSessionEpoch,
                expectedLoginTicket = expectedLoginTicket,
                expectedOperationSeq = expectedOperationSeq,
                signOutOnTransientError = signOutOnTransientError,
                failureForOwnedSession = AuthOutcome.Failure(
                    reason = AuthFailureReason.UNKNOWN_ERROR,
                    message = "حدث خطأ أثناء التحقق من الملف الوظيفي."
                ),
                forceSignOut = false
            )
        }
    }

    private suspend fun cleanupSupersededPendingIfNeeded(
        expectedOperationSeq: Long?,
        expectedLoginTicket: Long?,
        authUid: String,
        derivedEmail: String,
        expectedSessionEpoch: Long
    ) {
        if (expectedOperationSeq != null && expectedLoginTicket != null) {
            coordinator.cleanupSupersededPendingSession(
                ownerOperationSeq = expectedOperationSeq,
                ownerLoginTicket = expectedLoginTicket,
                expectedUid = authUid,
                expectedEmail = derivedEmail,
                expectedSessionEpoch = expectedSessionEpoch
            )
        }
    }

    private suspend fun handleVerificationError(
        authUid: String,
        derivedEmail: String,
        expectedSessionEpoch: Long,
        expectedLoginTicket: Long?,
        expectedOperationSeq: Long?,
        signOutOnTransientError: Boolean,
        failureForOwnedSession: AuthOutcome.Failure,
        forceSignOut: Boolean
    ): AuthOutcome.Failure = withContext(NonCancellable) {
        if (!coordinator.isSessionStillOwned(
                expectedUid = authUid,
                expectedEmail = derivedEmail,
                expectedSessionEpoch = expectedSessionEpoch,
                expectedLoginTicket = expectedLoginTicket,
                expectedOperationSeq = expectedOperationSeq
            )
        ) {
            cleanupSupersededPendingIfNeeded(
                expectedOperationSeq = expectedOperationSeq,
                expectedLoginTicket = expectedLoginTicket,
                authUid = authUid,
                derivedEmail = derivedEmail,
                expectedSessionEpoch = expectedSessionEpoch
            )
            return@withContext sessionChangedFailure("تغيرت جلسة المصادقة أثناء التحقق السحابي؛ تم تجاهل النتيجة السابقة.")
        }

        if (forceSignOut || signOutOnTransientError) {
            val signedOut = coordinator.signOutIfMatches(
                expectedUid = authUid,
                expectedEmail = derivedEmail,
                expectedSessionEpoch = expectedSessionEpoch,
                expectedLoginTicket = expectedLoginTicket,
                expectedOperationSeq = expectedOperationSeq
            )
            if (!signedOut &&
                !coordinator.isSessionStillOwned(
                    expectedUid = authUid,
                    expectedEmail = derivedEmail,
                    expectedSessionEpoch = expectedSessionEpoch,
                    expectedLoginTicket = expectedLoginTicket,
                    expectedOperationSeq = expectedOperationSeq
                )
            ) {
                cleanupSupersededPendingIfNeeded(
                    expectedOperationSeq = expectedOperationSeq,
                    expectedLoginTicket = expectedLoginTicket,
                    authUid = authUid,
                    derivedEmail = derivedEmail,
                    expectedSessionEpoch = expectedSessionEpoch
                )
                return@withContext sessionChangedFailure("تغيرت جلسة المصادقة أثناء التحقق السحابي؛ تم تجاهل النتيجة السابقة.")
            }
        }

        failureForOwnedSession
    }

    private fun sessionChangedFailure(message: String): AuthOutcome.Failure =
        AuthOutcome.Failure(
            reason = AuthFailureReason.UID_MISMATCH,
            message = message
        )

    override suspend fun reserveSignOut(): Long {
        return coordinator.reserveSignOut()
    }

    override suspend fun completeReservedSignOut(signOutOperationSeq: Long): SignOutResult {
        return coordinator.awaitReservedSignOut(signOutOperationSeq)
    }

    override suspend fun safeSignOut(): SignOutResult {
        return coordinator.signOut()
    }

    override suspend fun safeSignOutIfMatches(
        expectedUid: String,
        expectedEmail: String?,
        expectedSessionEpoch: Long
    ): Boolean {
        return coordinator.signOutIfMatches(
            expectedUid = expectedUid,
            expectedEmail = expectedEmail,
            expectedSessionEpoch = expectedSessionEpoch
        )
    }

    override fun isSessionOwnedOrEndedWithoutReplacement(
        expectedUid: String,
        expectedSessionEpoch: Long
    ): Boolean {
        return coordinator.isSessionOwnedOrEndedWithoutReplacement(
            expectedUid = expectedUid,
            expectedSessionEpoch = expectedSessionEpoch
        )
    }
}
