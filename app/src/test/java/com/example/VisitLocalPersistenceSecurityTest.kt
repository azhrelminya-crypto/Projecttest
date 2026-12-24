package com.example

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.LocalVisitAtomicSaveResult
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.VisitApprovalEntity
import com.example.data.remote.VisitFirestoreMapper
import com.example.data.remote.VisitMappingResult
import com.example.data.remote.VisitWriteAuthorizationResult
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.SaveVisitFailureReason
import com.example.domain.repository.SaveVisitResult
import com.example.security.VisitValidationError
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisitLocalPersistenceSecurityTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var userRepo: UserRepositoryImpl
    private var currentSession: AuthenticatedAuthSession? = null
    private val now = 1_780_000_000_000L

    private lateinit var repo: SupervisionRepositoryImpl

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userRepo = UserRepositoryImpl(db.userDao())
        repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = object : AuthSessionProvider {
                override fun getCurrentSession(): AuthenticatedAuthSession? = currentSession
            }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun makeUser(
        uid: String = "uid_sup_a_001",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        role: UserRole = UserRole.SUPERVISOR,
        isActive: Boolean = true,
        isApproved: Boolean = true,
        internalEmail: String = "emp.$employeeId@system.internal"
    ) = User(
        uid = uid,
        employeeId = employeeId,
        fullName = "موجه أ",
        role = role,
        administrationId = administrationId,
        specialization = "علوم",
        phone = "01000000001",
        internalEmail = internalEmail,
        isActive = isActive,
        isApproved = isApproved,
        createdAt = now - 86_400_000L
    )

    private suspend fun saveVerified(user: User) {
        val proof = AuthVerificationState.ServerVerified(
            uid = user.uid,
            employeeId = user.employeeId,
            internalEmail = user.internalEmail,
            sessionEpoch = 1L
        )
        userRepo.saveVerifiedUser(ServerVerifiedUser.fromServerVerification(user, proof))
    }

    private fun makeVisit(
        visitId: String = "visit_local_001",
        uid: String = "uid_sup_a_001",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        schoolId: String = "school_a1",
        planId: String = "plan_a1",
        assignmentId: String = "assign_a1",
        visitDate: Long = now - 2000L,
        createdAt: Long = now - 1000L,
        notes: String = "زيارة ميدانية معتمدة محليًا",
        syncStatus: String = VisitSyncStatus.PENDING
    ) = Visit.createNew(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = "موجه أ",
        administrationId = administrationId,
        schoolId = schoolId,
        schoolName = "مدرسة النيل الابتدائية",
        planId = planId,
        assignmentId = assignmentId,
        visitDate = visitDate,
        latitude = 30.0444,
        longitude = 31.2357,
        gpsAccuracyMeters = 8.0f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
        notes = notes,
        isExempted = false,
        createdAt = createdAt,
        syncStatus = syncStatus
    )

    @Test
    fun saveVisit_rejectsUnauthenticatedSessionAndPreservesDatabase() = runBlocking {
        currentSession = null
        val result = repo.saveVisit(makeVisit())
        assertTrue(result is SaveVisitResult.Rejected)
        assertEquals(SaveVisitFailureReason.UNAUTHENTICATED, (result as SaveVisitResult.Rejected).reason)
        assertEquals(0, repo.getVisits().first().size)
    }

    @Test
    fun saveVisit_rejectsNullOrInvalidAuthSessionEmailAndMissingOrMismatchedLocalProfile() = runBlocking {
        val supA = makeUser()
        saveVerified(supA)

        // 1. Session email is null
        currentSession = AuthenticatedAuthSession(uid = supA.uid, email = null, sessionEpoch = 1L)
        val nullEmailRes = repo.saveVisit(makeVisit())
        assertEquals(SaveVisitFailureReason.INVALID_AUTH_SESSION, (nullEmailRes as SaveVisitResult.Rejected).reason)

        // 2. Session email is outside @system.internal or malformed or non-canonical uppercase
        listOf("", "   ", "supa001@gmail.com", "EMP.supa001@system.internal", " emp.supa001@system.internal ").forEach { badEmail ->
            currentSession = AuthenticatedAuthSession(uid = supA.uid, email = badEmail, sessionEpoch = 1L)
            val badEmailRes = repo.saveVisit(makeVisit())
            assertEquals(
                "Expected INVALID_AUTH_SESSION for '$badEmail'",
                SaveVisitFailureReason.INVALID_AUTH_SESSION,
                (badEmailRes as SaveVisitResult.Rejected).reason
            )
        }

        // 3. Valid auth session, but NO verified User profile cached in Room
        currentSession = AuthenticatedAuthSession(uid = "uid_missing_user", email = "emp.missing99@system.internal", sessionEpoch = 1L)
        val missingProfileRes = repo.saveVisit(
            makeVisit(uid = "uid_missing_user", employeeId = "missing99")
        )
        assertEquals(SaveVisitFailureReason.VERIFIED_USER_NOT_FOUND, (missingProfileRes as SaveVisitResult.Rejected).reason)

        // 4. Local User profile differs from FirebaseAuth session UID / internalEmail
        currentSession = AuthenticatedAuthSession(uid = "uid_different_session", email = supA.internalEmail, sessionEpoch = 1L)
        val uidMismatchRes = repo.saveVisit(makeVisit(uid = "uid_different_session"))
        assertEquals(SaveVisitFailureReason.USER_IDENTITY_MISMATCH, (uidMismatchRes as SaveVisitResult.Rejected).reason)

        val mismatchedEmailUser = makeUser(
            uid = "uid_bad_email",
            employeeId = "supbademail",
            internalEmail = "emp.other@system.internal"
        )
        saveVerified(mismatchedEmailUser)
        currentSession = AuthenticatedAuthSession(uid = mismatchedEmailUser.uid, email = "emp.supbademail@system.internal", sessionEpoch = 1L)
        val localEmailMismatchRes = repo.saveVisit(
            makeVisit(uid = mismatchedEmailUser.uid, employeeId = mismatchedEmailUser.employeeId)
        )
        assertEquals(SaveVisitFailureReason.USER_IDENTITY_MISMATCH, (localEmailMismatchRes as SaveVisitResult.Rejected).reason)

        assertEquals(0, repo.getVisits().first().size)
    }

    @Test
    fun saveVisit_rejectsVisitWithUidDifferentFromAuthenticatedFirebaseUser() = runBlocking {
        val supA = makeUser()
        saveVerified(supA)
        currentSession = AuthenticatedAuthSession(uid = supA.uid, email = supA.internalEmail, sessionEpoch = 1L)

        val spoofedUidVisit = makeVisit(uid = "uid_other_supervisor")
        val result = repo.saveVisit(spoofedUidVisit)

        assertTrue(result is SaveVisitResult.Rejected)
        val rejected = result as SaveVisitResult.Rejected
        assertEquals(SaveVisitFailureReason.VALIDATION_FAILED, rejected.reason)
        assertTrue(rejected.validationErrors.contains(VisitValidationError.UID_MISMATCH))
        assertEquals(0, repo.getVisits().first().size)
    }

    @Test
    fun saveVisit_rejectsNullStatusOrNullAssignmentIdAndSpoofedEmployeeOrAdmin() = runBlocking {
        val supA = makeUser()
        saveVerified(supA)
        currentSession = AuthenticatedAuthSession(uid = supA.uid, email = supA.internalEmail, sessionEpoch = 1L)

        val nullStatusRes = repo.saveVisit(makeVisit().copy(status = null))
        assertEquals(SaveVisitFailureReason.VALIDATION_FAILED, (nullStatusRes as SaveVisitResult.Rejected).reason)
        assertTrue(nullStatusRes.validationErrors.contains(VisitValidationError.INCOMPLETE_LEGACY_RECORD))
        assertTrue(nullStatusRes.validationErrors.contains(VisitValidationError.INVALID_STATUS))

        val nullAssignRes = repo.saveVisit(makeVisit().copy(assignmentId = null))
        assertEquals(SaveVisitFailureReason.VALIDATION_FAILED, (nullAssignRes as SaveVisitResult.Rejected).reason)
        assertTrue(nullAssignRes.validationErrors.contains(VisitValidationError.INCOMPLETE_LEGACY_RECORD))
        assertTrue(nullAssignRes.validationErrors.contains(VisitValidationError.INVALID_ASSIGNMENT_ID))

        val spoofedEmpResult = repo.saveVisit(makeVisit(employeeId = "supb999"))
        assertTrue((spoofedEmpResult as SaveVisitResult.Rejected).validationErrors.contains(VisitValidationError.EMPLOYEE_ID_MISMATCH))

        val spoofedAdminResult = repo.saveVisit(makeVisit(administrationId = "admin_b"))
        assertTrue((spoofedAdminResult as SaveVisitResult.Rejected).validationErrors.contains(VisitValidationError.ADMINISTRATION_MISMATCH))

        assertEquals(0, repo.getVisits().first().size)
    }

    @Test
    fun saveVisit_rejectsInactiveUnapprovedOrNonSupervisorUsers() = runBlocking {
        val inactiveSup = makeUser(uid = "uid_inactive", employeeId = "supinact", isActive = false)
        saveVerified(inactiveSup)
        currentSession = AuthenticatedAuthSession(uid = inactiveSup.uid, email = inactiveSup.internalEmail, sessionEpoch = 1L)
        val inactiveRes = repo.saveVisit(makeVisit(uid = inactiveSup.uid, employeeId = inactiveSup.employeeId))
        assertEquals(SaveVisitFailureReason.UNAUTHORIZED_USER, (inactiveRes as SaveVisitResult.Rejected).reason)

        val unapprovedSup = makeUser(uid = "uid_unapproved", employeeId = "supunapp", isApproved = false)
        saveVerified(unapprovedSup)
        currentSession = AuthenticatedAuthSession(uid = unapprovedSup.uid, email = unapprovedSup.internalEmail, sessionEpoch = 1L)
        val unapprovedRes = repo.saveVisit(makeVisit(uid = unapprovedSup.uid, employeeId = unapprovedSup.employeeId))
        assertEquals(SaveVisitFailureReason.UNAUTHORIZED_USER, (unapprovedRes as SaveVisitResult.Rejected).reason)

        val manager = makeUser(uid = "uid_mgr", employeeId = "mgradm1", role = UserRole.ADMINISTRATION_MANAGER)
        saveVerified(manager)
        currentSession = AuthenticatedAuthSession(uid = manager.uid, email = manager.internalEmail, sessionEpoch = 1L)
        val managerRes = repo.saveVisit(makeVisit(uid = manager.uid, employeeId = manager.employeeId))
        assertEquals(SaveVisitFailureReason.UNAUTHORIZED_USER, (managerRes as SaveVisitResult.Rejected).reason)

        val generalAdmin = makeUser(
            uid = "uid_gadmin",
            employeeId = "gadmin1",
            administrationId = "ALL",
            role = UserRole.GENERAL_ADMIN
        )
        saveVerified(generalAdmin)
        currentSession = AuthenticatedAuthSession(uid = generalAdmin.uid, email = generalAdmin.internalEmail, sessionEpoch = 1L)
        val gadminRes = repo.saveVisit(makeVisit(uid = generalAdmin.uid, employeeId = generalAdmin.employeeId, administrationId = "admin_a"))
        assertEquals(SaveVisitFailureReason.UNAUTHORIZED_USER, (gadminRes as SaveVisitResult.Rejected).reason)

        assertEquals(0, repo.getVisits().first().size)
    }

    @Test
    fun saveVisit_rejectsReplacingExistingVisitWithSameVisitIdAndDifferentUidWithoutDeletingOriginal() = runBlocking {
        val supA = makeUser(uid = "uid_sup_a_001", employeeId = "supa001", administrationId = "admin_a")
        val supB = makeUser(uid = "uid_sup_b_002", employeeId = "supb002", administrationId = "admin_a")
        saveVerified(supA)
        saveVerified(supB)

        currentSession = AuthenticatedAuthSession(uid = supA.uid, email = supA.internalEmail, sessionEpoch = 1L)
        val originalVisit = makeVisit(
            visitId = "visit_shared_id",
            uid = supA.uid,
            employeeId = supA.employeeId,
            notes = "الزيارة الأصلية للموجه الأول"
        )
        assertEquals(SaveVisitResult.Success, repo.saveVisit(originalVisit))

        currentSession = AuthenticatedAuthSession(uid = supB.uid, email = supB.internalEmail, sessionEpoch = 2L)
        val attackerVisit = makeVisit(
            visitId = "visit_shared_id",
            uid = supB.uid,
            employeeId = supB.employeeId,
            notes = "محاولة استبدال من موجه آخر"
        )
        val conflictResult = repo.saveVisit(attackerVisit)
        assertTrue(conflictResult is SaveVisitResult.Rejected)
        assertEquals(
            SaveVisitFailureReason.EXISTING_VISIT_IDENTITY_CONFLICT,
            (conflictResult as SaveVisitResult.Rejected).reason
        )

        val stored = db.supervisionDao().getVisitById("visit_shared_id")!!
        assertEquals(supA.uid, stored.uid)
        assertEquals(supA.employeeId, stored.employeeId)
        assertEquals("الزيارة الأصلية للموجه الأول", stored.notes)
    }

    @Test
    fun saveVisit_andDao_rejectExactDuplicatesDescriptiveFieldMutationsAndCoreIdentityChanges() = runBlocking {
        val supA = makeUser(uid = "uid_sup_a_001", employeeId = "supa001", administrationId = "admin_a")
        saveVerified(supA)
        currentSession = AuthenticatedAuthSession(uid = supA.uid, email = supA.internalEmail, sessionEpoch = 1L)

        val originalCreatedAt = now - 50_000L
        val originalVisit = makeVisit(
            visitId = "visit_immutable_001",
            uid = supA.uid,
            employeeId = supA.employeeId,
            schoolId = "school_a1",
            assignmentId = "assign_a1",
            createdAt = originalCreatedAt,
            notes = "ملاحظات أصلية",
            syncStatus = VisitSyncStatus.PENDING
        )
        assertEquals(SaveVisitResult.Success, repo.saveVisit(originalVisit))

        // 1. Exact duplicate save MUST be rejected with DUPLICATE_VISIT_ID
        val duplicateRes = repo.saveVisit(originalVisit)
        assertEquals(SaveVisitFailureReason.DUPLICATE_VISIT_ID, (duplicateRes as SaveVisitResult.Rejected).reason)

        // 2. Descriptive / local field mutations (notes, syncStatus) MUST be rejected and NOT overwrite
        val mutatedNotesRes = repo.saveVisit(originalVisit.copy(notes = "ملاحظات معدلة"))
        assertEquals(
            SaveVisitFailureReason.EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
            (mutatedNotesRes as SaveVisitResult.Rejected).reason
        )
        val mutatedSyncStatusRes = repo.saveVisit(originalVisit.copy(syncStatus = VisitSyncStatus.SYNCED))
        assertEquals(
            SaveVisitFailureReason.EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
            (mutatedSyncStatusRes as SaveVisitResult.Rejected).reason
        )

        // 3. Core identity mutations (schoolId, createdAt) MUST be rejected
        val mutatedSchoolRes = repo.saveVisit(originalVisit.copy(schoolId = "school_a2"))
        assertEquals(
            SaveVisitFailureReason.EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
            (mutatedSchoolRes as SaveVisitResult.Rejected).reason
        )
        val mutatedCreatedAtRes = repo.saveVisit(originalVisit.copy(createdAt = now - 100L))
        assertEquals(
            SaveVisitFailureReason.EXISTING_VISIT_IMMUTABLE_FIELD_CONFLICT,
            (mutatedCreatedAtRes as SaveVisitResult.Rejected).reason
        )

        // 4. Non-SUBMITTED status MUST be rejected
        val approvedAttempt = makeVisit(visitId = "visit_bad_status").copy(status = VisitStatus.APPROVED)
        val badStatusRes = repo.saveVisit(approvedAttempt)
        assertEquals(SaveVisitFailureReason.VALIDATION_FAILED, (badStatusRes as SaveVisitResult.Rejected).reason)
        assertTrue(badStatusRes.validationErrors.contains(VisitValidationError.INVALID_STATUS))

        // 5. Direct DAO insert must abort (no OnConflictStrategy.REPLACE)
        val existingEntity = db.supervisionDao().getVisitById("visit_immutable_001")!!
        val daoAborted = try {
            db.supervisionDao().insertVisit(existingEntity.copy(schoolId = "school_tampered"))
            false
        } catch (_: SQLiteConstraintException) {
            true
        }
        assertTrue(daoAborted)

        // 6. Verify original fields and createdAt are intact
        val visits = repo.getVisits().first()
        assertEquals(1, visits.size)
        val persisted = visits.first()
        assertEquals("school_a1", persisted.schoolId)
        assertEquals("assign_a1", persisted.assignmentId)
        assertEquals("ملاحظات أصلية", persisted.notes)
        assertEquals(VisitSyncStatus.PENDING, persisted.syncStatus)
        assertEquals(originalCreatedAt, persisted.createdAt)

        val supAProof = AuthVerificationState.ServerVerified(
            uid = supA.uid,
            employeeId = supA.employeeId,
            internalEmail = supA.internalEmail,
            sessionEpoch = 1L
        )
        val liveSessionProvider = AuthSessionProvider { currentSession }
        val authOutcome = AuthOutcome.Success(user = supA, verificationState = supAProof)
        val payloadResult = VisitFirestoreMapper.toFirestorePayload(
            visit = persisted,
            authOutcome = authOutcome,
            authSessionProvider = liveSessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now + 600_000L
        )
        assertTrue(payloadResult is VisitMappingResult.Success)
        val authorizedWrite = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = payloadResult as VisitMappingResult.Success,
            authOutcome = authOutcome,
            authSessionProvider = liveSessionProvider
        )
        assertTrue(authorizedWrite is VisitWriteAuthorizationResult.Authorized)
        val payload = (authorizedWrite as VisitWriteAuthorizationResult.Authorized).payload
        assertEquals(Timestamp(Date(originalCreatedAt)), payload["createdAt"])
    }

    @Test
    fun saveVisit_acceptsValidLocalVisitEvenWhenDeviceClockIsPre2024WhileBlockingSyncWithoutTrustedServerTime() = runBlocking {
        val supA = makeUser()
        saveVerified(supA)
        currentSession = AuthenticatedAuthSession(uid = supA.uid, email = supA.internalEmail, sessionEpoch = 1L)

        val misconfiguredDeviceTime = 1_577_836_800_000L // 2020-01-01
        val offlineVisit = makeVisit(
            visitId = "visit_misconfigured_clock",
            visitDate = misconfiguredDeviceTime,
            createdAt = misconfiguredDeviceTime
        )

        // Local save MUST succeed without rejecting due to 2024 cutoff
        assertEquals(SaveVisitResult.Success, repo.saveVisit(offlineVisit))

        val saved = repo.getVisits().first().single()
        assertEquals(misconfiguredDeviceTime, saved.createdAt)

        // Sync MUST remain blocked without a valid trustedServerTimeMillis
        val supAProof = AuthVerificationState.ServerVerified(
            uid = supA.uid,
            employeeId = supA.employeeId,
            internalEmail = supA.internalEmail,
            sessionEpoch = 1L
        )
        val blockedMap = VisitFirestoreMapper.toFirestorePayload(
            visit = saved,
            authOutcome = AuthOutcome.Success(user = supA, verificationState = supAProof),
            authSessionProvider = AuthSessionProvider { currentSession },
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = null
        )
        assertTrue(blockedMap is VisitMappingResult.Rejected)
        assertTrue((blockedMap as VisitMappingResult.Rejected).errors.contains(VisitValidationError.UNVERIFIED_SERVER_TIME))
    }

    @Test
    fun saveVisit_blocksSecondVisitAcrossPendingSubmittedSyncedAndFailedStatuses_andAllowsOnlyAfterOfficialRejection() = runBlocking {
        val supA = makeUser()
        saveVerified(supA)
        currentSession = AuthenticatedAuthSession(uid = supA.uid, email = supA.internalEmail, sessionEpoch = 1L)

        // 1. First visit is PENDING (SUBMITTED) -> blocks second visit for same assignment
        val visit1 = makeVisit(visitId = "vis_1", assignmentId = "assign_dup_1", syncStatus = VisitSyncStatus.PENDING)
        assertEquals(SaveVisitResult.Success, repo.saveVisit(visit1))

        val blockedWhilePending = repo.saveVisit(makeVisit(visitId = "vis_2_pending", assignmentId = "assign_dup_1"))
        assertTrue(blockedWhilePending is SaveVisitResult.Rejected)
        assertEquals(SaveVisitFailureReason.ACTIVE_VISIT_ALREADY_EXISTS, (blockedWhilePending as SaveVisitResult.Rejected).reason)

        // 2. Technical FAILED sync does NOT permit another visit
        db.supervisionDao().updateVisitSyncStatus("vis_1", VisitSyncStatus.FAILED)
        val blockedWhileFailed = repo.saveVisit(makeVisit(visitId = "vis_2_failed", assignmentId = "assign_dup_1"))
        assertTrue(blockedWhileFailed is SaveVisitResult.Rejected)
        assertEquals(SaveVisitFailureReason.ACTIVE_VISIT_ALREADY_EXISTS, (blockedWhileFailed as SaveVisitResult.Rejected).reason)

        // 3. SYNCED + SUBMITTED still blocks another visit
        db.supervisionDao().updateVisitSyncStatus("vis_1", VisitSyncStatus.SYNCED)
        val blockedWhileSynced = repo.saveVisit(makeVisit(visitId = "vis_2_synced", assignmentId = "assign_dup_1"))
        assertTrue(blockedWhileSynced is SaveVisitResult.Rejected)
        assertEquals(SaveVisitFailureReason.ACTIVE_VISIT_ALREADY_EXISTS, (blockedWhileSynced as SaveVisitResult.Rejected).reason)

        // 4. Unauthorized/fabricated rejection (e.g. SUPERVISOR role or blank approverUid) CANNOT unlock assignment
        db.supervisionDao().upsertVisitApprovals(
            listOf(
                VisitApprovalEntity(
                    visitId = "vis_1",
                    assignmentId = "assign_dup_1",
                    planId = "plan_a1",
                    schoolId = "school_a1",
                    supervisorId = supA.employeeId,
                    administrationId = supA.administrationId,
                    decision = VisitApprovalDecision.REJECTED,
                    notes = "تزوير",
                    approvedBy = supA.employeeId,
                    approvedByUid = supA.uid,
                    approvedByRole = "SUPERVISOR",
                    createdAt = now
                )
            )
        )
        val blockedByForgedRejection = repo.saveVisit(makeVisit(visitId = "vis_2_forged", assignmentId = "assign_dup_1"))
        assertEquals(
            SaveVisitFailureReason.ACTIVE_VISIT_ALREADY_EXISTS,
            (blockedByForgedRejection as SaveVisitResult.Rejected).reason
        )

        // 5. Authorized official REJECTED decision by ADMINISTRATION_MANAGER / GENERAL_ADMIN permits ONE replacement visit
        db.supervisionDao().upsertVisitApprovals(
            listOf(
                VisitApprovalEntity(
                    visitId = "vis_1",
                    assignmentId = "assign_dup_1",
                    planId = "plan_a1",
                    schoolId = "school_a1",
                    supervisorId = supA.employeeId,
                    administrationId = supA.administrationId,
                    decision = VisitApprovalDecision.REJECTED,
                    notes = "مرفوضة لعدم وضوح الملاحظات",
                    approvedBy = "mgradm1",
                    approvedByUid = "uid_mgr_1",
                    approvedByRole = "ADMINISTRATION_MANAGER",
                    createdAt = now + 1000L
                )
            )
        )
        val visit2 = makeVisit(visitId = "vis_2_replacement", assignmentId = "assign_dup_1", createdAt = now + 2000L)
        assertEquals(SaveVisitResult.Success, repo.saveVisit(visit2))

        // 6. Replacement visit now blocks a 3rd visit until officially rejected
        val blockedThird = repo.saveVisit(makeVisit(visitId = "vis_3", assignmentId = "assign_dup_1", createdAt = now + 3000L))
        assertEquals(
            SaveVisitFailureReason.ACTIVE_VISIT_ALREADY_EXISTS,
            (blockedThird as SaveVisitResult.Rejected).reason
        )

        // 7. APPROVED decision permanently closes the assignment even if local assignment status cache isn't updated yet
        db.supervisionDao().upsertVisitApprovals(
            listOf(
                VisitApprovalEntity(
                    visitId = "vis_2_replacement",
                    assignmentId = "assign_dup_1",
                    planId = "plan_a1",
                    schoolId = "school_a1",
                    supervisorId = supA.employeeId,
                    administrationId = supA.administrationId,
                    decision = VisitApprovalDecision.APPROVED,
                    notes = "معتمدة",
                    approvedBy = "mgradm1",
                    approvedByUid = "uid_mgr_1",
                    approvedByRole = "GENERAL_ADMIN",
                    createdAt = now + 4000L
                )
            )
        )
        val blockedAfterApproval = repo.saveVisit(makeVisit(visitId = "vis_after_approved", assignmentId = "assign_dup_1", createdAt = now + 5000L))
        assertEquals(
            SaveVisitFailureReason.ASSIGNMENT_ALREADY_APPROVED,
            (blockedAfterApproval as SaveVisitResult.Rejected).reason
        )

        // 8. COMPLETED assignment in plan_assignments also rejects locally
        db.planAssignmentDao().insertAssignment(
            PlanAssignmentEntity(
                assignmentId = "assign_completed_2",
                planId = "plan_a1",
                administrationId = "admin_a",
                supervisorId = supA.employeeId,
                schoolId = "school_a1",
                targetDate = now,
                status = "COMPLETED",
                version = 2,
                completedVisitId = "vis_done",
                updatedAt = now
            )
        )
        val blockedByCompletedAsg = repo.saveVisit(
            makeVisit(visitId = "vis_for_completed_asg", assignmentId = "assign_completed_2")
        )
        assertEquals(
            SaveVisitFailureReason.ASSIGNMENT_ALREADY_APPROVED,
            (blockedByCompletedAsg as SaveVisitResult.Rejected).reason
        )
    }

    @Test
    fun saveVisit_twoConcurrentLocalSavesForSameAssignmentCreateOnlyOneActiveVisit() = runBlocking {
        val supA = makeUser()
        saveVerified(supA)
        currentSession = AuthenticatedAuthSession(uid = supA.uid, email = supA.internalEmail, sessionEpoch = 1L)

        // 1. Concurrent coroutine calls through SupervisionRepositoryImpl
        val results = (1..4).map { idx ->
            async(Dispatchers.Default) {
                repo.saveVisit(
                    makeVisit(
                        visitId = "vis_race_$idx",
                        assignmentId = "assign_race_1",
                        createdAt = now + idx
                    )
                )
            }
        }.awaitAll()

        val successes = results.count { it == SaveVisitResult.Success }
        val rejectedConflicts = results.filterIsInstance<SaveVisitResult.Rejected>()
            .count { it.reason == SaveVisitFailureReason.ACTIVE_VISIT_ALREADY_EXISTS }
        assertEquals(1, successes)
        assertEquals(3, rejectedConflicts)
        assertEquals(1, repo.getVisits().first().count { it.assignmentId == "assign_race_1" })

        // 2. Concurrent calls directly at DAO @Transaction level
        val daoResults = (1..3).map { idx ->
            async(Dispatchers.Default) {
                val v = makeVisit(visitId = "vis_dao_race_$idx", assignmentId = "assign_dao_race", createdAt = now + idx)
                db.supervisionDao().saveVisitAtomicallyIfEligible(
                    com.example.data.local.VisitEntity(
                        visitId = v.visitId,
                        uid = v.uid,
                        employeeId = v.employeeId,
                        supervisorName = v.supervisorName,
                        administrationId = v.administrationId,
                        schoolId = v.schoolId,
                        schoolName = v.schoolName,
                        planId = v.planId,
                        assignmentId = v.assignmentId,
                        visitDate = v.visitDate,
                        latitude = v.latitude,
                        longitude = v.longitude,
                        gpsAccuracyMeters = v.gpsAccuracyMeters,
                        googleMapsUrl = v.googleMapsUrl,
                        notes = v.notes,
                        status = v.status,
                        isExempted = v.isExempted,
                        createdAt = v.createdAt,
                        syncStatus = v.syncStatus
                    )
                )
            }
        }.awaitAll()

        assertEquals(1, daoResults.count { it is LocalVisitAtomicSaveResult.Saved })
        assertEquals(2, daoResults.count { it is LocalVisitAtomicSaveResult.ActiveVisitConflict })
        assertEquals(1, repo.getVisits().first().count { it.assignmentId == "assign_dao_race" })
    }
}
