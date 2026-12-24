package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.domain.model.OrgConstants
import com.example.domain.model.UserRole
import com.example.security.AccountCreationResult
import com.example.security.AuthAccountCreator
import com.example.security.DefaultSecondarySupervisorAuthProvisioner
import com.example.security.ProvisionSupervisorParams
import com.example.security.ProvisionSupervisorResult
import com.example.security.RemoteUserSnapshotData
import com.example.security.RestAuthAccountCreator
import com.example.security.SupervisorProfileRemoteGateway
import com.example.security.TargetProfileReadOutcome
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.example.security.buildSupervisorUserDocument
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.IOException
import java.util.Date
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SecondarySupervisorAuthProvisionerDiagnosticTest {

    private fun fakeOkHttpClient(interceptor: Interceptor): OkHttpClient =
        OkHttpClient.Builder().addInterceptor(interceptor).build()

    private fun jsonResponse(request: okhttp3.Request, code: Int, body: String): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(if (code in 200..299) "OK" else "ERR")
            .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
            .build()

    @Test
    fun provisionSupervisor_validationFailsForInvalidEmployeeId() = runTest {
        var creatorCalled = false
        val fakeCreator = object : AuthAccountCreator {
            override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> {
                creatorCalled = true
                return Result.success(AccountCreationResult("uid_unused_12345", "tok"))
            }

            override suspend fun deleteAccount(idToken: String): Result<Unit> = Result.success(Unit)
        }
        val provisioner = DefaultSecondarySupervisorAuthProvisioner(
            apiKey = "test-key",
            firestore = null,
            userDao = null,
            accountCreator = fakeCreator
        )
        val result = provisioner.provisionSupervisor(
            ProvisionSupervisorParams(
                employeeId = "INVALID ID!",
                fullName = "Test Supervisor",
                administrationId = "admin_east",
                initialPassword = "password123",
                role = UserRole.SUPERVISOR
            )
        )
        assertTrue(result is ProvisionSupervisorResult.Failure)
        assertEquals("INVALID_EMPLOYEE_ID", (result as ProvisionSupervisorResult.Failure).errorReason)
        assertFalse(creatorCalled)
    }

    @Test
    fun provisionSupervisor_generalSupervisorEnforcesZoneBindingAndCompletesNormally() = runTest {
        var createdEmail: String? = null
        val fakeCreator = object : AuthAccountCreator {
            override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> {
                createdEmail = email
                return Result.success(AccountCreationResult("uid_gsup_test_0123", "tok_test"))
            }

            override suspend fun deleteAccount(idToken: String): Result<Unit> = Result.success(Unit)
        }
        val provisioner = DefaultSecondarySupervisorAuthProvisioner(
            apiKey = "test-key",
            firestore = null,
            userDao = null,
            accountCreator = fakeCreator
        )

        val badBinding = provisioner.provisionSupervisor(
            ProvisionSupervisorParams(
                employeeId = "gsup_bad_bind",
                fullName = "موجه عام تجربة",
                administrationId = "admin_a",
                initialPassword = "Password123!",
                role = UserRole.GENERAL_SUPERVISOR
            )
        )
        assertTrue(badBinding is ProvisionSupervisorResult.Failure)
        assertEquals("INVALID_ADMINISTRATION", (badBinding as ProvisionSupervisorResult.Failure).errorReason)

        val ok = provisioner.provisionSupervisor(
            ProvisionSupervisorParams(
                employeeId = "gsup_ok_01",
                fullName = "موجه عام تجربة",
                administrationId = "",
                initialPassword = "Password123!",
                specialization = "اللغة العربية",
                phone = "01001234567",
                role = UserRole.GENERAL_SUPERVISOR
            )
        )
        assertTrue("Expected Success, got $ok", ok is ProvisionSupervisorResult.Success)
        val user = (ok as ProvisionSupervisorResult.Success).user
        assertEquals("gsup_ok_01", user.employeeId)
        assertEquals("emp.gsup_ok_01@system.internal", createdEmail)
        assertEquals(UserRole.GENERAL_SUPERVISOR, user.role)
        assertEquals(OrgConstants.MINYA_AZHARI_ZONE_ID, user.administrationId)
        assertTrue(user.isActive)
        assertFalse(user.isApproved)
    }

    @Test
    fun buildSupervisorUserDocument_usesServerTimestampsAndExactSchemaWithoutOptionalFields() {
        val doc = buildSupervisorUserDocument(
            employeeId = "123456",
            uid = "uid_sup_123456",
            fullName = "أحمد محمد الموجه",
            role = UserRole.SUPERVISOR,
            administrationId = "admin_east",
            internalEmail = "emp.123456@system.internal"
        )

        val expectedKeys = setOf(
            "employeeId",
            "uid",
            "fullName",
            "role",
            "administrationId",
            "internalEmail",
            "isActive",
            "isApproved",
            "createdAt",
            "updatedAt"
        )
        assertEquals(expectedKeys, doc.keys)
        assertEquals(FieldValue.serverTimestamp(), doc["createdAt"])
        assertEquals(FieldValue.serverTimestamp(), doc["updatedAt"])
        assertFalse(doc["createdAt"] is Timestamp)
        assertFalse(doc["updatedAt"] is Timestamp)
        assertEquals("123456", doc["employeeId"])
        assertEquals("uid_sup_123456", doc["uid"])
        assertEquals("أحمد محمد الموجه", doc["fullName"])
        assertEquals(UserRole.SUPERVISOR.name, doc["role"])
        assertEquals("admin_east", doc["administrationId"])
        assertEquals("emp.123456@system.internal", doc["internalEmail"])
        assertEquals(true, doc["isActive"])
        assertEquals(false, doc["isApproved"])
    }

    @Test
    fun buildSupervisorUserDocument_preservesOptionalFieldsRoleAndZoneBindingWithServerTimestamps() {
        val doc = buildSupervisorUserDocument(
            employeeId = "369369",
            uid = "uid_gsup_369369",
            fullName = "الشيخ حسن الموجه العام",
            role = UserRole.GENERAL_SUPERVISOR,
            administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
            internalEmail = "emp.369369@system.internal",
            specialization = "اللغة العربية",
            phone = "01001234567"
        )

        val expectedKeys = setOf(
            "employeeId",
            "uid",
            "fullName",
            "role",
            "administrationId",
            "internalEmail",
            "isActive",
            "isApproved",
            "createdAt",
            "updatedAt",
            "specialization",
            "phone"
        )
        assertEquals(expectedKeys, doc.keys)
        assertEquals(FieldValue.serverTimestamp(), doc["createdAt"])
        assertEquals(FieldValue.serverTimestamp(), doc["updatedAt"])
        assertEquals(UserRole.GENERAL_SUPERVISOR.name, doc["role"])
        assertEquals(OrgConstants.MINYA_AZHARI_ZONE_ID, doc["administrationId"])
        assertEquals("اللغة العربية", doc["specialization"])
        assertEquals("01001234567", doc["phone"])
        assertEquals(true, doc["isActive"])
        assertEquals(false, doc["isApproved"])
    }

    @Test
    fun provisionSupervisor_roomPersistenceStillReceivesMillisecondTimestampsForBothRoles() = runTest {
        val context: Context = ApplicationProvider.getApplicationContext()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        try {
            val fakeCreator = object : AuthAccountCreator {
                override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> {
                    val uid = "uid_${email.substringAfter("emp.").substringBefore("@")}"
                    return Result.success(AccountCreationResult(uid = uid, idToken = "tok_test"))
                }

                override suspend fun deleteAccount(idToken: String): Result<Unit> = Result.success(Unit)
            }
            val provisioner = DefaultSecondarySupervisorAuthProvisioner(
                apiKey = "test-key",
                firestore = null,
                userDao = db.userDao(),
                accountCreator = fakeCreator
            )

            val beforeSup = System.currentTimeMillis()
            val supResult = provisioner.provisionSupervisor(
                ProvisionSupervisorParams(
                    employeeId = "123456",
                    fullName = "أحمد محمد الموجه",
                    administrationId = "admin_east",
                    initialPassword = "Password123!",
                    specialization = "رياضيات",
                    phone = "01000000001",
                    role = UserRole.SUPERVISOR
                )
            )
            val afterSup = System.currentTimeMillis()

            assertTrue("Expected Success, got $supResult", supResult is ProvisionSupervisorResult.Success)
            val supUser = (supResult as ProvisionSupervisorResult.Success).user
            val supEntity = db.userDao().getUser("123456")
            assertNotNull(supEntity)
            assertTrue(supEntity!!.createdAt in beforeSup..afterSup)
            assertEquals(supUser.createdAt, supEntity.createdAt)
            assertEquals(UserRole.SUPERVISOR.name, supEntity.role)
            assertEquals("admin_east", supEntity.administrationId)
            assertEquals("emp.123456@system.internal", supEntity.internalEmail)
            assertTrue(supEntity.isActive)
            assertFalse(supEntity.isApproved)
            assertEquals("رياضيات", supEntity.specialization)
            assertEquals("01000000001", supEntity.phone)

            val beforeGsup = System.currentTimeMillis()
            val gsupResult = provisioner.provisionSupervisor(
                ProvisionSupervisorParams(
                    employeeId = "369369",
                    fullName = "الشيخ حسن الموجه العام",
                    administrationId = "",
                    initialPassword = "Password123!",
                    role = UserRole.GENERAL_SUPERVISOR
                )
            )
            val afterGsup = System.currentTimeMillis()

            assertTrue("Expected Success, got $gsupResult", gsupResult is ProvisionSupervisorResult.Success)
            val gsupUser = (gsupResult as ProvisionSupervisorResult.Success).user
            val gsupEntity = db.userDao().getUser("369369")
            assertNotNull(gsupEntity)
            assertTrue(gsupEntity!!.createdAt in beforeGsup..afterGsup)
            assertEquals(gsupUser.createdAt, gsupEntity.createdAt)
            assertEquals(UserRole.GENERAL_SUPERVISOR.name, gsupEntity.role)
            assertEquals(OrgConstants.MINYA_AZHARI_ZONE_ID, gsupEntity.administrationId)
            assertEquals("emp.369369@system.internal", gsupEntity.internalEmail)
            assertTrue(gsupEntity.isActive)
            assertFalse(gsupEntity.isApproved)

            // Rejects SUPERVISOR bound to MINYA_AZHARI_ZONE or ALL
            val badSup = provisioner.provisionSupervisor(
                ProvisionSupervisorParams(
                    employeeId = "sup_bad_zone",
                    fullName = "موجه غير صالح",
                    administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
                    initialPassword = "Password123!",
                    role = UserRole.SUPERVISOR
                )
            )
            assertTrue(badSup is ProvisionSupervisorResult.Failure)
            assertEquals("INVALID_ADMINISTRATION", (badSup as ProvisionSupervisorResult.Failure).errorReason)
        } finally {
            db.close()
        }
    }

    @Test
    fun userProfileValidator_acceptsResolvedServerTimestamps() {
        val resolvedMillis = 1_790_000_000_000L
        val resolvedTs = Timestamp(Date(resolvedMillis))
        val snapshot = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_sup_123456",
            employeeId = "123456",
            fullName = "أحمد محمد الموجه",
            roleRaw = UserRole.SUPERVISOR.name,
            administrationId = "admin_east",
            specialization = "رياضيات",
            phone = "01000000001",
            internalEmail = "emp.123456@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = resolvedTs,
            rawUpdatedAt = resolvedTs
        )

        val result = UserProfileValidator.validate(
            data = snapshot,
            expectedAuthUid = "uid_sup_123456",
            expectedEmployeeId = "123456",
            expectedInternalEmail = "emp.123456@system.internal"
        )
        assertTrue("Expected Valid, got $result", result is UserProfileValidationResult.Valid)
        assertEquals(resolvedMillis, (result as UserProfileValidationResult.Valid).user.createdAt)
    }

    // --- 9 Targeted Auth Rollback & Cancellation Security Tests ---

    @Test
    fun restAuthAccountCreator_rejectsSignUpWhenLocalIdIsBlank() = runBlocking {
        val client = fakeOkHttpClient { chain ->
            jsonResponse(chain.request(), 200, """{"localId":"","idToken":"tok_valid_123"}""")
        }
        val creator = RestAuthAccountCreator(apiKey = "test-api-key", client = client)
        val result = creator.createAccount("emp.123456@system.internal", "Pass123!")
        assertTrue(result.isFailure)
    }

    @Test
    fun restAuthAccountCreator_rejectsSignUpWhenIdTokenIsBlank() = runBlocking {
        val client = fakeOkHttpClient { chain ->
            jsonResponse(chain.request(), 200, """{"localId":"uid_123456","idToken":"   "}""")
        }
        val creator = RestAuthAccountCreator(apiKey = "test-api-key", client = client)
        val result = creator.createAccount("emp.123456@system.internal", "Pass123!")
        assertTrue(result.isFailure)
    }

    @Test
    fun restAuthAccountCreator_deleteAccountFailsWhenApiKeyIsBlank() = runBlocking {
        var httpCalled = false
        val client = fakeOkHttpClient { chain ->
            httpCalled = true
            jsonResponse(chain.request(), 200, "{}")
        }
        val creator = RestAuthAccountCreator(apiKey = " ", client = client)
        val result = creator.deleteAccount("valid_token")
        assertTrue(result.isFailure)
        assertFalse(httpCalled)
    }

    @Test
    fun restAuthAccountCreator_deleteAccountFailsWhenIdTokenIsBlank() = runBlocking {
        var httpCalled = false
        val client = fakeOkHttpClient { chain ->
            httpCalled = true
            jsonResponse(chain.request(), 200, "{}")
        }
        val creator = RestAuthAccountCreator(apiKey = "test-api-key", client = client)
        val result = creator.deleteAccount("")
        assertTrue(result.isFailure)
        assertFalse(httpCalled)
    }

    @Test
    fun provisionSupervisor_firestoreWriteFailureRollsBackAuthAccountOnceInsideNonCancellable() = runBlocking {
        ShadowLog.clear()
        val deletedTokens = mutableListOf<String>()
        var rollbackHadActiveJob = false

        val fakeCreator = object : AuthAccountCreator {
            override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> =
                Result.success(AccountCreationResult("uid_rb_001", "tok_rb_001"))

            override suspend fun deleteAccount(idToken: String): Result<Unit> {
                rollbackHadActiveJob = kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.isActive == true
                deletedTokens += idToken
                return Result.success(Unit)
            }
        }
        val failingGateway = object : SupervisorProfileRemoteGateway {
            override suspend fun readTargetProfile(employeeId: String): TargetProfileReadOutcome =
                TargetProfileReadOutcome(exists = false)

            override suspend fun writeTargetProfile(employeeId: String, payload: Map<String, Any>) {
                throw FirebaseFirestoreException(
                    "Simulated PERMISSION_DENIED",
                    FirebaseFirestoreException.Code.PERMISSION_DENIED
                )
            }
        }

        val provisioner = DefaultSecondarySupervisorAuthProvisioner(
            apiKey = "test-key",
            firestore = null,
            userDao = null,
            accountCreator = fakeCreator,
            profileRemoteGateway = failingGateway
        )

        val result = provisioner.provisionSupervisor(
            ProvisionSupervisorParams(
                employeeId = "123456",
                fullName = "أحمد محمد الموجه",
                administrationId = "admin_east",
                initialPassword = "Password123!",
                role = UserRole.SUPERVISOR
            )
        )

        assertTrue(result is ProvisionSupervisorResult.Failure)
        assertEquals("FIRESTORE_WRITE_FAILED", (result as ProvisionSupervisorResult.Failure).errorReason)
        assertEquals(listOf("tok_rb_001"), deletedTokens)
        assertTrue(rollbackHadActiveJob)

        val logs = ShadowLog.getLogsForTag("SupervisionDiag").map { it.msg }
        assertTrue(logs.any { it.contains("EVENT=FIRESTORE_PROFILE_WRITE_FAILED") && it.contains("CODE=PERMISSION_DENIED") })
        assertTrue(logs.any { it.contains("EVENT=AUTH_ROLLBACK_STARTED") })
        assertTrue(logs.any { it.contains("EVENT=AUTH_ROLLBACK_SUCCEEDED") })
    }

    @Test
    fun provisionSupervisor_cancellationDuringFirestoreWriteTriggersNonCancellableRollbackOnceAndRethrows() = runBlocking {
        ShadowLog.clear()
        val writeEntered = CompletableDeferred<Unit>()
        val deletedCount = AtomicInteger(0)
        var rollbackRanActiveInNonCancellable = false

        val fakeCreator = object : AuthAccountCreator {
            override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> =
                Result.success(AccountCreationResult("uid_cancel_fw", "tok_cancel_fw"))

            override suspend fun deleteAccount(idToken: String): Result<Unit> {
                rollbackRanActiveInNonCancellable =
                    kotlin.coroutines.coroutineContext[kotlinx.coroutines.Job]?.isActive == true
                deletedCount.incrementAndGet()
                delay(20)
                return Result.success(Unit)
            }
        }
        val slowGateway = object : SupervisorProfileRemoteGateway {
            override suspend fun readTargetProfile(employeeId: String): TargetProfileReadOutcome =
                TargetProfileReadOutcome(exists = false)

            override suspend fun writeTargetProfile(employeeId: String, payload: Map<String, Any>) {
                writeEntered.complete(Unit)
                delay(5_000)
            }
        }

        val provisioner = DefaultSecondarySupervisorAuthProvisioner(
            apiKey = "test-key",
            firestore = null,
            userDao = null,
            accountCreator = fakeCreator,
            profileRemoteGateway = slowGateway
        )

        var caughtCancellation: CancellationException? = null
        val job = launch(Dispatchers.Default) {
            try {
                provisioner.provisionSupervisor(
                    ProvisionSupervisorParams(
                        employeeId = "777888",
                        fullName = "موجه ملغى أثناء الحفظ",
                        administrationId = "admin_east",
                        initialPassword = "Password123!",
                        role = UserRole.SUPERVISOR
                    )
                )
            } catch (ce: CancellationException) {
                caughtCancellation = ce
                throw ce
            }
        }

        writeEntered.await()
        job.cancelAndJoin()

        assertNotNull(caughtCancellation)
        assertEquals(1, deletedCount.get())
        assertTrue(rollbackRanActiveInNonCancellable)
        val logs = ShadowLog.getLogsForTag("SupervisionDiag").map { it.msg }
        assertTrue(logs.any { it.contains("EVENT=AUTH_ROLLBACK_STARTED") && it.contains("firestore_write_cancelled") })
        assertTrue(logs.any { it.contains("EVENT=AUTH_ROLLBACK_SUCCEEDED") })
    }

    @Test
    fun provisionSupervisor_rollbackFailureLogsExplicitDiagnosticAndPreservesOriginalFailure() = runBlocking {
        ShadowLog.clear()
        val fakeCreator = object : AuthAccountCreator {
            override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> =
                Result.success(AccountCreationResult("uid_rbfail_1", "tok_rbfail_1"))

            override suspend fun deleteAccount(idToken: String): Result<Unit> =
                Result.failure(IOException("Network reset during rollback"))
        }
        val failingGateway = object : SupervisorProfileRemoteGateway {
            override suspend fun readTargetProfile(employeeId: String): TargetProfileReadOutcome =
                TargetProfileReadOutcome(exists = false)

            override suspend fun writeTargetProfile(employeeId: String, payload: Map<String, Any>) {
                throw FirebaseFirestoreException(
                    "Original firestore write denial",
                    FirebaseFirestoreException.Code.PERMISSION_DENIED
                )
            }
        }

        val provisioner = DefaultSecondarySupervisorAuthProvisioner(
            apiKey = "test-key",
            firestore = null,
            userDao = null,
            accountCreator = fakeCreator,
            profileRemoteGateway = failingGateway
        )

        val result = provisioner.provisionSupervisor(
            ProvisionSupervisorParams(
                employeeId = "555666",
                fullName = "موجه اختبار فشل التراجع",
                administrationId = "admin_east",
                initialPassword = "Password123!",
                role = UserRole.SUPERVISOR
            )
        )

        assertTrue(result is ProvisionSupervisorResult.Failure)
        val failure = result as ProvisionSupervisorResult.Failure
        assertEquals("FIRESTORE_WRITE_FAILED", failure.errorReason)
        assertTrue(failure.message.contains("تم رفض إنشاء الملف الوظيفي للموجه"))

        val logs = ShadowLog.getLogsForTag("SupervisionDiag").map { it.msg }
        assertTrue(logs.any { it.contains("EVENT=AUTH_ROLLBACK_FAILED") && it.contains("CODE=NETWORK_IO_ERROR") })
    }

    @Test
    fun restAuthAccountCreator_cancellationInFlightDeletesOrphanedAccountWhenResponseArrivesAfterCancel() = runBlocking {
        ShadowLog.clear()
        val signUpStarted = CountDownLatch(1)
        val allowSignUpResponse = CountDownLatch(1)
        val deleteCalled = CountDownLatch(1)
        val deleteCount = AtomicInteger(0)

        val client = fakeOkHttpClient { chain ->
            val req = chain.request()
            if (req.url.encodedPath.contains("accounts:signUp")) {
                signUpStarted.countDown()
                allowSignUpResponse.await(5, TimeUnit.SECONDS)
                jsonResponse(req, 200, """{"localId":"uid_race_cancel","idToken":"tok_race_cancel"}""")
            } else if (req.url.encodedPath.contains("accounts:delete")) {
                deleteCount.incrementAndGet()
                deleteCalled.countDown()
                jsonResponse(req, 200, "{}")
            } else {
                jsonResponse(req, 404, "{}")
            }
        }

        val creator = RestAuthAccountCreator(apiKey = "test-api-key", client = client)
        var thrownCancel: CancellationException? = null
        val job = launch(Dispatchers.Default) {
            try {
                creator.createAccount("emp.998877@system.internal", "Pass123!")
            } catch (ce: CancellationException) {
                thrownCancel = ce
                throw ce
            }
        }

        assertTrue(signUpStarted.await(5, TimeUnit.SECONDS))
        val cancelTask = async { job.cancelAndJoin() }
        // Let cancel trigger while HTTP server still completes signUp response
        Thread.sleep(30)
        allowSignUpResponse.countDown()
        cancelTask.await()

        assertNotNull(thrownCancel)
        assertTrue("Expected accounts:delete cleanup call after late signUp response", deleteCalled.await(5, TimeUnit.SECONDS))
        assertEquals(1, deleteCount.get())
    }

    @Test
    fun restAuthAccountCreator_createAndDeleteDoNotDoubleCompleteOrDoubleDeleteOnNormalFailureFlow() = runBlocking {
        val signUpCalls = AtomicInteger(0)
        val deleteCalls = AtomicInteger(0)
        val client = fakeOkHttpClient { chain ->
            val req = chain.request()
            if (req.url.encodedPath.contains("accounts:signUp")) {
                signUpCalls.incrementAndGet()
                jsonResponse(req, 200, """{"localId":"uid_single_1","idToken":"tok_single_1"}""")
            } else {
                deleteCalls.incrementAndGet()
                jsonResponse(req, 200, "{}")
            }
        }
        val creator = RestAuthAccountCreator(apiKey = "test-api-key", client = client)
        val failingGateway = object : SupervisorProfileRemoteGateway {
            override suspend fun readTargetProfile(employeeId: String): TargetProfileReadOutcome =
                TargetProfileReadOutcome(exists = false)

            override suspend fun writeTargetProfile(employeeId: String, payload: Map<String, Any>) {
                throw IllegalStateException("Write aborted")
            }
        }
        val provisioner = DefaultSecondarySupervisorAuthProvisioner(
            apiKey = "test-api-key",
            firestore = null,
            userDao = null,
            accountCreator = creator,
            profileRemoteGateway = failingGateway
        )

        val result = provisioner.provisionSupervisor(
            ProvisionSupervisorParams(
                employeeId = "445566",
                fullName = "موجه عدم تكرار الحذف",
                administrationId = "admin_east",
                initialPassword = "Password123!",
                role = UserRole.SUPERVISOR
            )
        )

        assertTrue(result is ProvisionSupervisorResult.Failure)
        assertEquals(1, signUpCalls.get())
        assertEquals(1, deleteCalls.get())
    }
}
