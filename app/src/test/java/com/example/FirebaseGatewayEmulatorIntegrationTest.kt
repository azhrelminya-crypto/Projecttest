package com.example

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.remote.DuplicateAssignmentVisitConflictException
import com.example.data.remote.FirebaseVisitApprovalFirestoreGateway
import com.example.data.remote.FirebaseVisitFirestoreGateway
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.VisitApprovalRemoteDataSource
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.time.Instant
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Real end-to-end integration tests for [FirebaseVisitFirestoreGateway] and
 * [FirebaseVisitApprovalFirestoreGateway] running real Firestore transactions
 * against the local Firebase Auth (127.0.0.1:9099) and Firestore (127.0.0.1:8085)
 * emulators with the repository's actual `firestore.rules`.
 *
 * Skipped automatically via [assumeTrue] when emulators are not running.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirebaseGatewayEmulatorIntegrationTest {

    private val projectId = System.getProperty("emu.project.id", "demo-gateway-test")
    private val databaseId = "(default)"
    private val authHost = "127.0.0.1"
    private val authPort = System.getProperty("emu.auth.port", "9099").toInt()
    private val firestoreHost = "127.0.0.1"
    private val firestorePort = System.getProperty("emu.firestore.port", "8085").toInt()

    private lateinit var app: FirebaseApp
    private lateinit var auth: FirebaseAuth
    private lateinit var firestore: FirebaseFirestore

    private fun isPortOpen(host: String, port: Int): Boolean {
        return try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), 500)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    @Before
    fun setUp() {
        assumeTrue(
            "Local Auth/Firestore emulators are not running; run via firebase emulators:exec",
            isPortOpen(authHost, authPort) && isPortOpen(firestoreHost, firestorePort)
        )

        val context: Context = ApplicationProvider.getApplicationContext()
        val appName = "emu-gateway-test"
        app = FirebaseApp.getApps(context).firstOrNull { it.name == appName }
            ?: FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setProjectId(projectId)
                    .setApplicationId("1:1234567890:android:abcdef")
                    .setApiKey("demo-api-key")
                    .build(),
                appName
            )

        auth = FirebaseAuth.getInstance(app).also {
            runCatching { it.useEmulator(authHost, authPort) }
        }
        firestore = FirebaseFirestore.getInstance(app, databaseId).also {
            runCatching { it.useEmulator(firestoreHost, firestorePort) }
            runCatching {
                it.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                    .build()
            }
        }

        clearEmulatorFirestore()
    }

    private fun clearEmulatorFirestore() {
        assertTrue("Refusing to clear non-demo project: $projectId", projectId.startsWith("demo-"))
        val url = URL("http://$firestoreHost:$firestorePort/emulator/v1/projects/$projectId/databases/$databaseId/documents")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 5000
            readTimeout = 5000
        }
        val code = conn.responseCode
        conn.disconnect()
        assertTrue("Expected 200 clearing emulator firestore, got $code", code in 200..299)
    }

    private fun seedDocument(path: String, fieldsJson: String) {
        val url = "http://$firestoreHost:$firestorePort/v1/projects/$projectId/databases/$databaseId/documents/$path"
        val mediaType = okhttp3.MediaType.Companion.run { "application/json; charset=utf-8".toMediaType() }
        val body = okhttp3.RequestBody.Companion.run { """{"fields": $fieldsJson}""".toRequestBody(mediaType) }
        val request = okhttp3.Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer owner")
            .patch(body)
            .build()
        val client = okhttp3.OkHttpClient()
        client.newCall(request).execute().use { response ->
            val err = if (!response.isSuccessful) response.body?.string().orEmpty() else ""
            assertTrue("Failed seeding $path (${response.code}): $err", response.isSuccessful)
        }
    }

    private suspend fun ensureAuthUser(email: String, password: String): String {
        return try {
            auth.signInWithEmailAndPassword(email, password).await().user!!.uid
        } catch (_: Exception) {
            auth.createUserWithEmailAndPassword(email, password).await().user!!.uid
        }
    }

    private fun strField(value: String) = """{"stringValue":"$value"}"""
    private fun boolField(value: Boolean) = """{"booleanValue":$value}"""
    private fun intField(value: Long) = """{"integerValue":"$value"}"""
    private fun tsField(iso: String) = """{"timestampValue":"$iso"}"""

    private fun userFields(
        uid: String,
        employeeId: String,
        fullName: String,
        role: String,
        administrationId: String,
        email: String,
        createdIso: String
    ): String = """
        {
          "uid": ${strField(uid)},
          "employeeId": ${strField(employeeId)},
          "fullName": ${strField(fullName)},
          "role": ${strField(role)},
          "administrationId": ${strField(administrationId)},
          "internalEmail": ${strField(email)},
          "isActive": ${boolField(true)},
          "isApproved": ${boolField(true)},
          "createdAt": ${tsField(createdIso)}
        }
    """.trimIndent()

    private fun runPumpingMainLooper(
        timeoutMillis: Long = 45_000L,
        block: suspend () -> Unit
    ) {
        val done = AtomicBoolean(false)
        val failure = AtomicReference<Throwable?>(null)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            try {
                block()
            } catch (t: Throwable) {
                failure.set(t)
            } finally {
                done.set(true)
            }
        }
        val deadline = System.currentTimeMillis() + timeoutMillis
        try {
            while (!done.get() && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(10)
            }
            shadowOf(Looper.getMainLooper()).idle()
            if (!done.get()) {
                throw AssertionError("Timed out waiting for Firebase emulator integration test after ${timeoutMillis}ms")
            }
            failure.get()?.let { throw it }
        } finally {
            scope.cancel()
        }
    }

    @Test(timeout = 60_000L)
    fun `real_Firebase_gateways_enforce_atomic_create_duplicate_block_rejection_replacement_and_permanent_approval`() = runPumpingMainLooper {
        val createdIso = Instant.ofEpochMilli(System.currentTimeMillis() - 60_000L).toString()
        val targetDateMillis = System.currentTimeMillis() + 86_400_000L
        val visitCreatedAt = Date(System.currentTimeMillis() - 10_000L)

        val supEmail = "emp.supa001@system.internal"
        val mgrAEmail = "emp.mgra001@system.internal"
        val mgrBEmail = "emp.mgrb001@system.internal"
        val adminEmail = "emp.admin001@system.internal"
        val pw = "Pass123456!"

        val supUid = ensureAuthUser(supEmail, pw)
        val mgrAUid = ensureAuthUser(mgrAEmail, pw)
        val mgrBUid = ensureAuthUser(mgrBEmail, pw)
        val adminUid = ensureAuthUser(adminEmail, pw)

        // Seed base documents bypassing rules via owner token
        seedDocument("administrations/admin_a", """{"administrationId":${strField("admin_a")},"name":${strField("إدارة شرق")},"managerName":${strField("مدير شرق")},"isActive":${boolField(true)},"createdAt":${tsField(createdIso)},"updatedAt":${tsField(createdIso)}}""")
        seedDocument("administrations/admin_b", """{"administrationId":${strField("admin_b")},"name":${strField("إدارة غرب")},"managerName":${strField("مدير غرب")},"isActive":${boolField(true)},"createdAt":${tsField(createdIso)},"updatedAt":${tsField(createdIso)}}""")
        seedDocument("schools/school_a1", """{"schoolId":${strField("school_a1")},"name":${strField("مدرسة النصر")},"type":${strField("SCHOOL")},"administrationId":${strField("admin_a")},"address":${strField("شارع النصر")},"isActive":${boolField(true)},"createdAt":${tsField(createdIso)},"updatedAt":${tsField(createdIso)}}""")
        seedDocument("users/supa001", userFields(supUid, "supa001", "موجه أول", "SUPERVISOR", "admin_a", supEmail, createdIso))
        seedDocument("users/mgra001", userFields(mgrAUid, "mgra001", "مدير أ", "ADMINISTRATION_MANAGER", "admin_a", mgrAEmail, createdIso))
        seedDocument("users/mgrb001", userFields(mgrBUid, "mgrb001", "مدير ب", "ADMINISTRATION_MANAGER", "admin_b", mgrBEmail, createdIso))
        seedDocument("users/admin001", userFields(adminUid, "admin001", "مدير عام", "GENERAL_ADMIN", "ALL", adminEmail, createdIso))
        seedDocument("monthly_plans/plan_a1", """{"planId":${strField("plan_a1")},"month":${intField(6)},"year":${intField(2026)},"administrationId":${strField("admin_a")},"supervisorId":${strField("supa001")},"status":${strField("APPROVED")},"version":${intField(1)},"createdBy":${strField("admin001")},"createdAt":${tsField(createdIso)},"updatedAt":${tsField(createdIso)}}""")
        seedDocument("plan_assignments/assign_a1", """{"assignmentId":${strField("assign_a1")},"planId":${strField("plan_a1")},"administrationId":${strField("admin_a")},"supervisorId":${strField("supa001")},"schoolId":${strField("school_a1")},"targetDate":${intField(targetDateMillis)},"status":${strField("UPCOMING")},"version":${intField(3)},"updatedAt":${tsField(createdIso)}}""")

        val visitGateway = FirebaseVisitFirestoreGateway(firestore)
        val approvalGateway = FirebaseVisitApprovalFirestoreGateway(firestore)

        fun buildApprovalDs(uid: String, emp: String, email: String, role: UserRole, adminId: String): VisitApprovalRemoteDataSource {
            return VisitApprovalRemoteDataSource(
                gateway = approvalGateway,
                authSessionProvider = AuthSessionProvider { AuthenticatedAuthSession(uid, email, 1L) },
                userRemoteDataSource = object : UserDirectoryRemoteSource {
                    override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
                        Result.success(
                            RemoteUserSnapshotData(
                                exists = true,
                                uid = uid,
                                employeeId = emp,
                                fullName = "اسم $emp",
                                roleRaw = role.name,
                                administrationId = adminId,
                                specialization = null,
                                phone = null,
                                internalEmail = email,
                                isActive = true,
                                isApproved = true,
                                rawCreatedAt = Timestamp(Date(System.currentTimeMillis() - 60_000L))
                            )
                        )
                    override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
                        Result.success(emptyList())
                }
            )
        }

        fun visitPayload(visitId: String, notes: String): Map<String, Any> = linkedMapOf(
            "visitId" to visitId,
            "uid" to supUid,
            "employeeId" to "supa001",
            "supervisorName" to "موجه أول",
            "administrationId" to "admin_a",
            "schoolId" to "school_a1",
            "schoolName" to "مدرسة النصر",
            "planId" to "plan_a1",
            "assignmentId" to "assign_a1",
            "visitDate" to visitCreatedAt.time,
            "latitude" to 30.0444,
            "longitude" to 31.2357,
            "gpsAccuracyMeters" to 7.5f,
            "googleMapsUrl" to "https://maps.google.com/?q=30.0444,31.2357",
            "notes" to notes,
            "status" to VisitStatus.SUBMITTED,
            "isExempted" to false,
            "createdAt" to Timestamp(visitCreatedAt)
        )

        // 1. Supervisor creates vis_emu_1 atomically via real FirebaseVisitFirestoreGateway
        auth.signInWithEmailAndPassword(supEmail, pw).await()
        visitGateway.createVisit("vis_emu_1", visitPayload("vis_emu_1", "زيارة أولى"))
        val lock1 = visitGateway.getAssignmentVisitLock("assign_a1")
        assertNotNull(lock1)
        assertEquals("vis_emu_1", lock1!!.visitId)
        assertEquals(true, lock1.active)

        // 2. Duplicate vis_emu_dup while lock is active is blocked by transaction
        val dupError = runCatching {
            visitGateway.createVisit("vis_emu_dup", visitPayload("vis_emu_dup", "زيارة مكررة"))
        }.exceptionOrNull()
        assertTrue("Expected DuplicateAssignmentVisitConflictException, got $dupError", dupError is DuplicateAssignmentVisitConflictException)

        // 3. Cross-administration manager (admin_b) cannot reject or approve admin_a visit
        auth.signInWithEmailAndPassword(mgrBEmail, pw).await()
        val mgrBDs = buildApprovalDs(mgrBUid, "mgrb001", mgrBEmail, UserRole.ADMINISTRATION_MANAGER, "admin_b")
        assertTrue(mgrBDs.submitVisitDecisionAtomic("vis_emu_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.REJECTED, "تجاوز").isFailure)

        // 4. Authorized Administration Manager (admin_a) rejects vis_emu_1 atomically -> releases lock
        auth.signInWithEmailAndPassword(mgrAEmail, pw).await()
        val mgrADs = buildApprovalDs(mgrAUid, "mgra001", mgrAEmail, UserRole.ADMINISTRATION_MANAGER, "admin_a")
        val rejectRes = mgrADs.submitVisitDecisionAtomic("vis_emu_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.REJECTED, "ملاحظة رفض رسمية")
        assertTrue("Expected manager rejection to succeed, got ${rejectRes.exceptionOrNull()}", rejectRes.isSuccess)
        val releasedLock = visitGateway.getAssignmentVisitLock("assign_a1")
        assertEquals(false, releasedLock?.active)

        // 5. Repeated decision on vis_emu_1 is denied
        assertTrue(mgrADs.submitVisitDecisionAtomic("vis_emu_1", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, "تكرار").isFailure)

        // 6. Supervisor creates replacement visit vis_emu_2 via real FirebaseVisitFirestoreGateway
        auth.signInWithEmailAndPassword(supEmail, pw).await()
        visitGateway.createVisit("vis_emu_2", visitPayload("vis_emu_2", "زيارة بديلة بعد الرفض"))
        val lock2 = visitGateway.getAssignmentVisitLock("assign_a1")
        assertEquals("vis_emu_2", lock2?.visitId)
        assertEquals(true, lock2?.active)

        // 7. General Admin approves vis_emu_2 atomically -> uses actual version 3 -> 4 & closes assignment COMPLETED
        auth.signInWithEmailAndPassword(adminEmail, pw).await()
        val adminDs = buildApprovalDs(adminUid, "admin001", adminEmail, UserRole.GENERAL_ADMIN, "ALL")
        val approveRes = adminDs.submitVisitDecisionAtomic("vis_emu_2", "assign_a1", "plan_a1", "school_a1", "supa001", "admin_a", VisitApprovalDecision.APPROVED, "معتمدة")
        assertTrue("Expected admin approval to succeed, got ${approveRes.exceptionOrNull()}", approveRes.isSuccess)

        val rels = visitGateway.getAssignmentRelations("assign_a1")
        assertEquals(PlanAssignmentStatus.COMPLETED, rels.status)
        assertEquals("vis_emu_2", rels.completedVisitId)
        val visitDoc = visitGateway.getVisit("vis_emu_2")
        assertEquals(VisitStatus.SUBMITTED, visitDoc?.status)
        val approvalDoc = visitGateway.getVisitApproval("vis_emu_2")
        assertEquals(VisitApprovalDecision.APPROVED, approvalDoc?.decision)
        val assignmentRaw = firestore.collection("plan_assignments").document("assign_a1").get().await()
        assertEquals(4L, assignmentRaw.getLong("version"))

        // 8. Third visit after APPROVED is permanently blocked
        auth.signInWithEmailAndPassword(supEmail, pw).await()
        val afterApproveErr = runCatching {
            visitGateway.createVisit("vis_emu_3", visitPayload("vis_emu_3", "زيارة بعد الإغلاق"))
        }.exceptionOrNull()
        assertTrue("Expected DuplicateAssignmentVisitConflictException, got $afterApproveErr", afterApproveErr is DuplicateAssignmentVisitConflictException)
        val missingVisitErr = runCatching {
            visitGateway.getVisit("vis_emu_3")
        }.exceptionOrNull()
        assertTrue(
            "Expected PERMISSION_DENIED on missing visit read, got $missingVisitErr",
            missingVisitErr is FirebaseFirestoreException &&
                missingVisitErr.code == FirebaseFirestoreException.Code.PERMISSION_DENIED
        )
    }
}
