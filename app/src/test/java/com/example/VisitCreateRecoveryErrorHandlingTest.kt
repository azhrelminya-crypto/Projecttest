package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.VisitApprovalEntity
import com.example.data.local.VisitEntity
import com.example.data.remote.DuplicateAssignmentVisitConflictException
import com.example.data.remote.OperationType
import com.example.data.remote.RawAssignmentRelations
import com.example.data.remote.RawAssignmentVisitLockDocument
import com.example.data.remote.RawVisitApprovalDocument
import com.example.data.remote.RawVisitDocument
import com.example.data.remote.TrustedServerTimeProvider
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.VisitCreateRecoveryPermissionException
import com.example.data.remote.VisitCreateRemoteStatus
import com.example.data.remote.VisitCreateWithRecoveryFailureException
import com.example.data.remote.VisitFirestoreGateway
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.remote.VisitSyncEngine
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.RemoteUserSnapshotData
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.IOException
import java.util.Date

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisitCreateRecoveryErrorHandlingTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        ShadowLog.clear()
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        db.close()
        ShadowLog.clear()
    }

    private fun makeSupervisor(): User = User(
        uid = "uid_sup_a",
        employeeId = "supa001",
        fullName = "موجه الاختبار",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_a",
        specialization = null,
        phone = null,
        internalEmail = "emp.supa001@system.internal",
        isActive = true,
        isApproved = true,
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

    private fun makePayload(
        visitId: String = "vis_test_1",
        assignmentId: String = "assign_a1",
        createdAtMillis: Long = now - 10_000L
    ): Map<String, Any> = mapOf(
        "visitId" to visitId,
        "uid" to "uid_sup_a",
        "employeeId" to "supa001",
        "supervisorName" to "موجه الاختبار",
        "administrationId" to "admin_a",
        "schoolId" to "school_a1",
        "schoolName" to "مدرسة النصر",
        "planId" to "plan_a1",
        "assignmentId" to assignmentId,
        "visitDate" to createdAtMillis,
        "latitude" to 30.1234,
        "longitude" to 31.4321,
        "gpsAccuracyMeters" to 10f,
        "googleMapsUrl" to VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
        "notes" to "زيارة ميدانية",
        "status" to VisitStatus.SUBMITTED,
        "isExempted" to false,
        "createdAt" to Timestamp(Date(createdAtMillis))
    )

    private fun makeRawVisit(
        visitId: String = "vis_test_1",
        assignmentId: String = "assign_a1",
        createdAtMillis: Long = now - 10_000L
    ) = RawVisitDocument(
        documentId = visitId,
        visitId = visitId,
        uid = "uid_sup_a",
        employeeId = "supa001",
        supervisorName = "موجه الاختبار",
        administrationId = "admin_a",
        schoolId = "school_a1",
        schoolName = "مدرسة النصر",
        planId = "plan_a1",
        assignmentId = assignmentId,
        visitDate = createdAtMillis,
        latitude = 30.1234,
        longitude = 31.4321,
        gpsAccuracyMeters = 10f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
        notes = "زيارة ميدانية",
        status = VisitStatus.SUBMITTED,
        isExempted = false,
        createdAtMillis = createdAtMillis
    )

    private fun makeVisitEntity(
        visitId: String = "vis_test_1",
        assignmentId: String = "assign_a1",
        createdAt: Long = now - 10_000L,
        syncStatus: String = VisitSyncStatus.PENDING
    ) = VisitEntity(
        visitId = visitId,
        uid = "uid_sup_a",
        employeeId = "supa001",
        supervisorName = "موجه الاختبار",
        administrationId = "admin_a",
        schoolId = "school_a1",
        schoolName = "مدرسة النصر",
        planId = "plan_a1",
        assignmentId = assignmentId,
        visitDate = createdAt,
        latitude = 30.1234,
        longitude = 31.4321,
        gpsAccuracyMeters = 10f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.1234, 31.4321),
        notes = "زيارة ميدانية",
        status = VisitStatus.SUBMITTED,
        isExempted = false,
        createdAt = createdAt,
        syncStatus = syncStatus
    )

    private fun fakeAuthRepo(user: User): AuthRepository = object : AuthRepository {
        override suspend fun login(
            employeeId: String,
            password: String,
            rememberEmployeeId: Boolean,
            keepSignedIn: Boolean
        ): AuthOutcome = throw UnsupportedOperationException()

        override suspend fun restorePersistentSession(): AuthOutcome? = null

        override suspend fun verifyActiveSession(): AuthOutcome {
            val proof = AuthVerificationState.ServerVerified(user.uid, user.employeeId, user.internalEmail, 10L)
            return AuthOutcome.Success(user, proof)
        }

        override suspend fun signOut(): SignOutResult = SignOutResult.Completed
        override fun getRememberedEmployeeId(): String = ""
        override fun isRememberEmployeeIdEnabled(): Boolean = false
        override fun isKeepSignedInEnabled(): Boolean = false
    }

    private fun firestoreLogs(): List<JSONObject> {
        return ShadowLog.getLogsForTag("FirestoreError").mapNotNull { entry ->
            val marker = "Firestore Diagnostic Log"
            val idx = entry.msg.indexOf(marker)
            if (idx < 0) return@mapNotNull null
            val jsonPart = entry.msg.substringAfter(": ", "")
            if (jsonPart.isBlank()) null else JSONObject(jsonPart)
        }
    }

    @Test
    fun `createVisit PERMISSION_DENIED with getVisit success matching doc logs CREATE once and completes idempotently`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val createdAt = now - 10_000L
        val activeLock = RawAssignmentVisitLockDocument("assign_a1", "vis_test_1", "admin_a", "supa001", "school_a1", true)
        var createCalls = 0

        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument = makeRawVisit(visitId, createdAtMillis = createdAt)
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument = activeLock
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createCalls++
                    throw FirebaseFirestoreException("Overwrite denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )

        val result = remote.createVisit("vis_test_1", makePayload("vis_test_1", createdAtMillis = createdAt))
        assertTrue(result.isSuccess)
        assertEquals(VisitCreateRemoteStatus.ALREADY_EXISTS_MATCHING, result.getOrNull())
        assertEquals(1, createCalls)

        val logs = firestoreLogs()
        assertEquals(1, logs.size)
        assertEquals("create", logs.single().getString("operationType"))
        assertEquals("visits", logs.single().getString("collection"))
        assertEquals("PERMISSION_DENIED", logs.single().getString("code"))
        assertEquals(true, activeLock.active)
        assertEquals("vis_test_1", activeLock.visitId)
    }

    @Test
    fun `createVisit PERMISSION_DENIED with getVisit success null and no conflict preserves original CREATE error`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val originalCreateEx = FirebaseFirestoreException("Rule rejected create", FirebaseFirestoreException.Code.PERMISSION_DENIED)

        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? = null
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw originalCreateEx
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )

        val result = remote.createVisit("vis_test_1", makePayload("vis_test_1"))
        assertTrue(result.isFailure)
        assertSame(originalCreateEx, result.exceptionOrNull())

        val logs = firestoreLogs()
        assertEquals(1, logs.size)
        assertEquals("create", logs.single().getString("operationType"))
        assertEquals("visits", logs.single().getString("collection"))
        assertEquals("PERMISSION_DENIED", logs.single().getString("code"))
    }

    @Test
    fun `createVisit PERMISSION_DENIED and getVisit PERMISSION_DENIED logs CREATE and GET separately and never mutates local visit or creates duplicate`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val createdAt = now - 10_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_perm_both", createdAt = createdAt, syncStatus = VisitSyncStatus.PENDING))

        val originalCreateEx = FirebaseFirestoreException("Create denied by rules", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val recoveryGetEx = FirebaseFirestoreException("Get visit denied by rules", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val createdVisitIds = mutableListOf<String>()

        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? {
                    throw recoveryGetEx
                }
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? = null
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    createdVisitIds += visitId
                    throw originalCreateEx
                }
            },
            authSessionProvider = AuthSessionProvider { session },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(supUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        // Direct VisitRemoteDataSource check
        val directResult = remote.createVisit("vis_perm_both", makePayload("vis_perm_both", createdAtMillis = createdAt))
        assertTrue(directResult.isFailure)
        val recoveryPermEx = directResult.exceptionOrNull() as? VisitCreateRecoveryPermissionException
        assertNotNull("Expected VisitCreateRecoveryPermissionException preserving both errors", recoveryPermEx)
        assertSame(originalCreateEx, recoveryPermEx!!.originalCreateException)
        assertSame(recoveryGetEx, recoveryPermEx.recoveryException)
        assertEquals(OperationType.CREATE, recoveryPermEx.originalOperation)
        assertEquals(OperationType.GET, recoveryPermEx.recoveryOperation)
        assertEquals("visits/vis_perm_both", recoveryPermEx.originalPath)
        assertEquals("visits/vis_perm_both", recoveryPermEx.recoveryPath)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, recoveryPermEx.originalFirestoreCode)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, recoveryPermEx.recoveryFirestoreCode)

        val logs = firestoreLogs()
        assertEquals(2, logs.size)
        assertEquals("create", logs[0].getString("operationType"))
        assertEquals("visits", logs[0].getString("collection"))
        assertEquals("PERMISSION_DENIED", logs[0].getString("code"))
        assertEquals("get", logs[1].getString("operationType"))
        assertEquals("visits", logs[1].getString("collection"))
        assertEquals("PERMISSION_DENIED", logs[1].getString("code"))

        // End-to-end VisitSyncEngine check: no replacement visit, no local state change, no missing-lock bypass
        ShadowLog.clear()
        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(supUser),
            authSessionProvider = AuthSessionProvider { session },
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        val summary = engine.syncPendingVisits().getOrThrow()
        assertTrue(summary.authBlocked)
        assertEquals(0, summary.uploadedCount)
        assertEquals(0, summary.failedPermanent)
        assertEquals(listOf("vis_perm_both", "vis_perm_both"), createdVisitIds)

        val allLocalVisits = db.supervisionDao().getAllVisits().first()
        assertEquals(1, allLocalVisits.size)
        val localVisit = allLocalVisits.single()
        assertEquals("vis_perm_both", localVisit.visitId)
        assertEquals(VisitSyncStatus.PENDING, localVisit.syncStatus)
        assertEquals(VisitStatus.SUBMITTED, localVisit.status)
        assertEquals(createdAt, localVisit.createdAt)
    }

    @Test
    fun `createVisit PERMISSION_DENIED with getVisit IOException never replaces original PERMISSION_DENIED and logs GET accurately`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val createdAt = now - 10_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_perm_io", createdAt = createdAt, syncStatus = VisitSyncStatus.PENDING))

        val originalCreateEx = FirebaseFirestoreException("Create denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val getIoEx = IOException("Socket reset during getVisit")

        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? {
                    throw getIoEx
                }
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? = null
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw originalCreateEx
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )

        val result = remote.createVisit("vis_perm_io", makePayload("vis_perm_io", createdAtMillis = createdAt))
        assertTrue(result.isFailure)
        val combined = result.exceptionOrNull() as? VisitCreateWithRecoveryFailureException
        assertNotNull(combined)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, combined!!.code)
        assertSame(originalCreateEx, combined.originalCreateException)
        assertSame(getIoEx, combined.recoveryException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, combined.originalFirestoreCode)

        val logs = firestoreLogs()
        assertEquals(2, logs.size)
        assertEquals("create", logs[0].getString("operationType"))
        assertEquals("PERMISSION_DENIED", logs[0].getString("code"))
        assertEquals("get", logs[1].getString("operationType"))
        assertEquals("IOException", logs[1].getString("code"))

        // Sync engine keeps local visit PENDING and authBlocked=true (does not replace PERMISSION_DENIED with IOException)
        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(supUser),
            authSessionProvider = AuthSessionProvider { session },
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )
        val summary = engine.syncPendingVisits().getOrThrow()
        assertTrue(summary.authBlocked)
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getVisitById("vis_perm_io")!!.syncStatus)
    }

    @Test
    fun `when getVisit fails with PERMISSION_DENIED, active lock owned by another visit is detected safely without releasing lock`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val lockStore = mutableMapOf(
            "assign_a1" to RawAssignmentVisitLockDocument("assign_a1", "vis_other_owner", "admin_a", "supa001", "school_a1", true)
        )
        val originalCreateEx = FirebaseFirestoreException("Lock held", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val getVisitEx = FirebaseFirestoreException("Visit read denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)

        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? {
                    throw getVisitEx
                }
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? = lockStore[assignmentId]
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    throw originalCreateEx
                }
            },
            authSessionProvider = AuthSessionProvider { session }
        )

        val result = remote.createVisit("vis_dup_attempt", makePayload("vis_dup_attempt"))
        assertTrue(result.isFailure)
        val conflict = result.exceptionOrNull() as? DuplicateAssignmentVisitConflictException
        assertNotNull(conflict)
        assertEquals("vis_other_owner", conflict!!.owningVisitId)
        assertSame(originalCreateEx, conflict.cause)
        assertTrue(conflict.suppressed.any { it === getVisitEx })

        // Active lock remains untouched
        assertEquals(true, lockStore["assign_a1"]?.active)
        assertEquals("vis_other_owner", lockStore["assign_a1"]?.visitId)

        val logs = firestoreLogs()
        assertEquals(2, logs.size)
        assertEquals("create", logs[0].getString("operationType"))
        assertEquals("get", logs[1].getString("operationType"))
    }

    @Test
    fun `when getVisit fails with PERMISSION_DENIED and lock belongs to same visitId or lock read also fails, never bypasses permission or alters approved visit`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val createdAt = now - 50_000L

        // Seed an approved visit, its official approval, completed assignment, and active lock
        val approvedVisitEntity = makeVisitEntity("vis_approved_1", createdAt = createdAt, syncStatus = VisitSyncStatus.SYNCED)
        db.supervisionDao().insertVisit(approvedVisitEntity)
        db.supervisionDao().upsertVisitApprovals(
            listOf(
                VisitApprovalEntity(
                    visitId = "vis_approved_1",
                    assignmentId = "assign_a1",
                    planId = "plan_a1",
                    schoolId = "school_a1",
                    supervisorId = "supa001",
                    administrationId = "admin_a",
                    decision = VisitApprovalDecision.APPROVED,
                    notes = "معتمد رسميًا",
                    approvedBy = "mgra001",
                    approvedByUid = "uid_mgr",
                    approvedByRole = "ADMINISTRATION_MANAGER",
                    createdAt = now - 20_000L
                )
            )
        )
        db.planAssignmentDao().insertAssignment(
            PlanAssignmentEntity(
                assignmentId = "assign_a1",
                planId = "plan_a1",
                administrationId = "admin_a",
                supervisorId = "supa001",
                schoolId = "school_a1",
                targetDate = now,
                status = PlanAssignmentStatus.COMPLETED,
                version = 2,
                completedVisitId = "vis_approved_1",
                updatedAt = now - 20_000L
            )
        )

        val remoteLock = RawAssignmentVisitLockDocument("assign_a1", "vis_approved_1", "admin_a", "supa001", "school_a1", true)
        val createEx = FirebaseFirestoreException("Create denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val getVisitEx = FirebaseFirestoreException("Get visit denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)

        // Subcase A: assignment is COMPLETED and lock is owned by vis_approved_1 itself, while getVisit fails with PERMISSION_DENIED
        val remoteSelfLock = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = throw getVisitEx
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.COMPLETED
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument = remoteLock
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) = throw createEx
            },
            authSessionProvider = AuthSessionProvider { session }
        )

        val resSelfLock = remoteSelfLock.createVisit("vis_approved_1", makePayload("vis_approved_1", createdAtMillis = createdAt))
        assertTrue(resSelfLock.isFailure)
        val permSelfLock = resSelfLock.exceptionOrNull() as? VisitCreateRecoveryPermissionException
        assertNotNull(permSelfLock)
        assertSame(createEx, permSelfLock!!.originalCreateException)
        assertSame(getVisitEx, permSelfLock.recoveryException)

        // Subcase B: both getVisit and getAssignmentVisitLock fail with PERMISSION_DENIED
        ShadowLog.clear()
        val getLockEx = FirebaseFirestoreException("Get lock denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val remoteLockDenied = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = throw getVisitEx
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? = throw getLockEx
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) = throw createEx
            },
            authSessionProvider = AuthSessionProvider { session }
        )
        val resLockDenied = remoteLockDenied.createVisit("vis_approved_1", makePayload("vis_approved_1", createdAtMillis = createdAt))
        val permLockDenied = resLockDenied.exceptionOrNull() as? VisitCreateRecoveryPermissionException
        assertNotNull(permLockDenied)
        assertSame(createEx, permLockDenied!!.originalCreateException)
        assertSame(getVisitEx, permLockDenied.recoveryException)
        assertEquals(1, permLockDenied.additionalRecoveryErrors.size)
        assertEquals(OperationType.GET, permLockDenied.additionalRecoveryErrors.single().operationType)
        assertEquals("assignment_visit_locks/assign_a1", permLockDenied.additionalRecoveryErrors.single().path)
        assertSame(getLockEx, permLockDenied.additionalRecoveryErrors.single().exception)

        val logs = firestoreLogs()
        assertEquals(3, logs.size)
        assertEquals("create", logs[0].getString("operationType"))
        assertEquals("visits", logs[0].getString("collection"))
        assertEquals("get", logs[1].getString("operationType"))
        assertEquals("visits", logs[1].getString("collection"))
        assertEquals("get", logs[2].getString("operationType"))
        assertEquals("assignment_visit_locks", logs[2].getString("collection"))

        // Approved visit, its approval, completed assignment, and active lock remain completely unchanged
        assertEquals(approvedVisitEntity, db.supervisionDao().getVisitById("vis_approved_1"))
        assertEquals(VisitApprovalDecision.APPROVED, db.supervisionDao().getVisitApprovalByVisitId("vis_approved_1")?.decision)
        assertEquals(PlanAssignmentStatus.COMPLETED, db.planAssignmentDao().getAssignmentById("assign_a1")?.status)
        assertEquals(true, remoteLock.active)
        assertEquals("vis_approved_1", remoteLock.visitId)
    }

    @Test
    fun `when getVisit fails with PERMISSION_DENIED and remote lock is inactive after official rejection, recovery still fails without creating replacement visit`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val createEx = FirebaseFirestoreException("Create denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val getVisitEx = FirebaseFirestoreException("Get visit denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        val releasedLock = RawAssignmentVisitLockDocument("assign_a1", "vis_rejected_old", "admin_a", "supa001", "school_a1", active = false)

        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = throw getVisitEx
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument = releasedLock
                override suspend fun getVisitApproval(visitId: String): RawVisitApprovalDocument? =
                    if (visitId == "vis_rejected_old") {
                        RawVisitApprovalDocument(
                            documentId = "vis_rejected_old",
                            visitId = "vis_rejected_old",
                            assignmentId = "assign_a1",
                            planId = "plan_a1",
                            schoolId = "school_a1",
                            supervisorId = "supa001",
                            administrationId = "admin_a",
                            decision = VisitApprovalDecision.REJECTED,
                            notes = "مرفوضة",
                            approvedBy = "mgra001",
                            approvedByUid = "uid_mgr",
                            approvedByRole = "ADMINISTRATION_MANAGER",
                            createdAtMillis = now - 5_000L
                        )
                    } else null
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) = throw createEx
            },
            authSessionProvider = AuthSessionProvider { session }
        )

        val result = remote.createVisit("vis_new_after_reject", makePayload("vis_new_after_reject"))
        assertTrue(result.isFailure)
        val permEx = result.exceptionOrNull() as? VisitCreateRecoveryPermissionException
        assertNotNull(permEx)
        assertSame(createEx, permEx!!.originalCreateException)
        assertSame(getVisitEx, permEx.recoveryException)
        assertFalse(releasedLock.active ?: true)
    }

    @Test
    fun `createVisit ABORTED with missing visit getVisit PERMISSION_DENIED preserves ABORTED transient semantics and does not block remaining visits`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val t1 = now - 20_000L
        val t2 = now - 10_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_abort_missing", assignmentId = "assign_a1", createdAt = t1))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_after_abort", assignmentId = "assign_a2", createdAt = t2))

        val originalAbortedEx = FirebaseFirestoreException("Transaction aborted", FirebaseFirestoreException.Code.ABORTED)
        val getVisitPermEx = FirebaseFirestoreException("Missing visit get denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
        var failAbortOnce = true

        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = throw getVisitPermEx
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? = null
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    if (visitId == "vis_abort_missing" && failAbortOnce) {
                        throw originalAbortedEx
                    }
                }
            },
            authSessionProvider = AuthSessionProvider { session },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(supUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        // Direct remote check: ABORTED + missing-visit PERMISSION_DENIED preserves ABORTED and is NOT VisitCreateRecoveryPermissionException
        val directResult = remote.createVisit("vis_abort_missing", makePayload("vis_abort_missing", assignmentId = "assign_a1", createdAtMillis = t1))
        assertTrue(directResult.isFailure)
        val err = directResult.exceptionOrNull()
        assertFalse(err is VisitCreateRecoveryPermissionException)
        val combined = err as? VisitCreateWithRecoveryFailureException
        assertNotNull(combined)
        assertEquals(FirebaseFirestoreException.Code.ABORTED, combined!!.code)
        assertEquals(FirebaseFirestoreException.Code.ABORTED, combined.originalFirestoreCode)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, combined.recoveryFirestoreCode)
        assertSame(originalAbortedEx, combined.originalCreateException)
        assertSame(getVisitPermEx, combined.recoveryException)

        // Sync engine check: visit 1 stays PENDING as transient failure, visit 2 uploads cleanly, authBlocked stays false
        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(supUser),
            authSessionProvider = AuthSessionProvider { session },
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        val pass1 = engine.syncPendingVisits().getOrThrow()
        assertFalse(pass1.authBlocked)
        assertEquals(1, pass1.failedTransient)
        assertEquals(0, pass1.failedPermanent)
        assertEquals(1, pass1.uploadedCount)
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getVisitById("vis_abort_missing")!!.syncStatus)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_after_abort")!!.syncStatus)

        // Next sync retry succeeds cleanly once contention clears
        failAbortOnce = false
        val pass2 = engine.syncPendingVisits().getOrThrow()
        assertFalse(pass2.authBlocked)
        assertEquals(0, pass2.failedTransient)
        assertEquals(1, pass2.uploadedCount)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_abort_missing")!!.syncStatus)
    }

    @Test
    fun `createVisit ALREADY_EXISTS covers existing matching visit and missing visit recovery without blocking remaining visits`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val t1 = now - 30_000L
        val t2 = now - 20_000L
        val t3 = now - 10_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_exists_match", assignmentId = "assign_a1", createdAt = t1))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_exists_missing", assignmentId = "assign_a2", createdAt = t2))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_healthy_next", assignmentId = "assign_a3", createdAt = t3))

        val alreadyExistsEx = FirebaseFirestoreException("Already exists", FirebaseFirestoreException.Code.ALREADY_EXISTS)
        val getMissingPermEx = FirebaseFirestoreException("Missing visit get denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)

        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = when (visitId) {
                    "vis_exists_match" -> makeRawVisit("vis_exists_match", assignmentId = "assign_a1", createdAtMillis = t1)
                        .copy(supervisorName = "موجه الاختبار", notes = "زيارة ميدانية")
                    else -> throw getMissingPermEx
                }
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations =
                    RawAssignmentRelations(true, assignmentId, "admin_a", "supa001", "school_a1", "plan_a1", PlanAssignmentStatus.UPCOMING, null)
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? =
                    if (assignmentId == "assign_a1") {
                        RawAssignmentVisitLockDocument("assign_a1", "vis_exists_match", "admin_a", "supa001", "school_a1", true)
                    } else {
                        null
                    }
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    when (visitId) {
                        "vis_exists_match", "vis_exists_missing" -> throw alreadyExistsEx
                    }
                }
            },
            authSessionProvider = AuthSessionProvider { session },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(supUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        // Direct check 1: ALREADY_EXISTS when visit exists & matches -> ALREADY_EXISTS_MATCHING
        val matchRes = remote.createVisit("vis_exists_match", makePayload("vis_exists_match", assignmentId = "assign_a1", createdAtMillis = t1))
        assertEquals(VisitCreateRemoteStatus.ALREADY_EXISTS_MATCHING, matchRes.getOrThrow())

        // Direct check 2: ALREADY_EXISTS when visit does not exist (getVisit PERMISSION_DENIED) -> preserves ALREADY_EXISTS, not VisitCreateRecoveryPermissionException
        val missingRes = remote.createVisit("vis_exists_missing", makePayload("vis_exists_missing", assignmentId = "assign_a2", createdAtMillis = t2))
        assertTrue(missingRes.isFailure)
        val missingErr = missingRes.exceptionOrNull()
        assertFalse(missingErr is VisitCreateRecoveryPermissionException)
        val combined = missingErr as? VisitCreateWithRecoveryFailureException
        assertNotNull(combined)
        assertEquals(FirebaseFirestoreException.Code.ALREADY_EXISTS, combined!!.code)
        assertSame(alreadyExistsEx, combined.originalCreateException)
        assertSame(getMissingPermEx, combined.recoveryException)

        // Sync engine check: existing match syncs, missing visit does not block healthy next visit, missing visit is not marked SYNCED or deleted
        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(supUser),
            authSessionProvider = AuthSessionProvider { session },
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )
        val summary = engine.syncPendingVisits().getOrThrow()
        assertFalse(summary.authBlocked)
        assertEquals(2, summary.uploadedCount)
        assertEquals(1, summary.failedPermanent)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_exists_match")!!.syncStatus)
        assertEquals(VisitSyncStatus.PERMANENT_FAILURE, db.supervisionDao().getVisitById("vis_exists_missing")!!.syncStatus)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_healthy_next")!!.syncStatus)
    }

    @Test
    fun `ABORTED with missing visit getVisit PERMISSION_DENIED still detects competing assignment lock and allows remaining visits to sync`() = runBlocking {
        val supUser = makeSupervisor()
        val session = AuthenticatedAuthSession(supUser.uid, supUser.internalEmail, 10L)
        val t1 = now - 20_000L
        val t2 = now - 10_000L
        db.supervisionDao().insertVisit(makeVisitEntity("vis_dup_aborted", assignmentId = "assign_a1", createdAt = t1))
        db.supervisionDao().insertVisit(makeVisitEntity("vis_other_ok", assignmentId = "assign_a2", createdAt = t2))

        val ownerVisit = makeRawVisit("vis_remote_owner", assignmentId = "assign_a1", createdAtMillis = t1 - 5_000L)
        val remote = VisitRemoteDataSource(
            gateway = object : VisitFirestoreGateway {
                override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?): List<RawVisitDocument> = emptyList()
                override suspend fun getVisit(visitId: String): RawVisitDocument? = when (visitId) {
                    "vis_remote_owner" -> ownerVisit
                    else -> throw FirebaseFirestoreException("Missing visit denied", FirebaseFirestoreException.Code.PERMISSION_DENIED)
                }
                override suspend fun getAssignmentStatus(assignmentId: String): String = PlanAssignmentStatus.UPCOMING
                override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? =
                    if (assignmentId == "assign_a1") {
                        RawAssignmentVisitLockDocument("assign_a1", "vis_remote_owner", "admin_a", "supa001", "school_a1", true)
                    } else {
                        null
                    }
                override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
                    if (visitId == "vis_dup_aborted") {
                        throw FirebaseFirestoreException("Contention", FirebaseFirestoreException.Code.ABORTED)
                    }
                }
            },
            authSessionProvider = AuthSessionProvider { session },
            userRemoteDataSource = object : UserDirectoryRemoteSource {
                override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                    Result.success(toRemoteSnapshot(supUser))
                override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                    Result.success(emptyList())
            }
        )

        val engine = VisitSyncEngine(
            supervisionDao = db.supervisionDao(),
            authRepository = fakeAuthRepo(supUser),
            authSessionProvider = AuthSessionProvider { session },
            visitRemoteDataSource = remote,
            trustedServerTimeProvider = object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            }
        )

        val summary = engine.syncPendingVisits().getOrThrow()
        assertFalse(summary.authBlocked)
        assertEquals(1, summary.failedPermanent)
        assertEquals(1, summary.uploadedCount)
        assertEquals(VisitSyncStatus.DUPLICATE_CONFLICT, db.supervisionDao().getVisitById("vis_dup_aborted")!!.syncStatus)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_remote_owner")!!.syncStatus)
        assertEquals(VisitSyncStatus.SYNCED, db.supervisionDao().getVisitById("vis_other_ok")!!.syncStatus)
    }
}
