package com.example

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.remote.FirebasePlanFirestoreGateway
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreGateway
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawAssignmentLockDocument
import com.example.data.remote.RawExceptionRequestStatusRecord
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawMonthlyPlanLockDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawPlanSchoolLockDocument
import com.example.data.remote.RawSchoolReference
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.PlanDateUtils
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.robolectric.Shadows.shadowOf
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared harness for real Firebase Auth + Firestore Emulator integration tests targeting the
 * exact named database configured in `firebase.json`.
 */
internal object Phase4EmulatorConfig {
    val projectId: String = System.getProperty("emu.project.id")
        ?: System.getenv("EMU_PROJECT_ID")
        ?: "demo-phase4-plan-lock"
    val databaseId: String = System.getProperty("emu.database.id")
        ?: System.getenv("EMU_DATABASE_ID")
        ?: "ai-studio-android-98ded44c-5b78-4dfa-be56-0487547e1671"
    const val AUTH_HOST = "127.0.0.1"
    val authPort: Int = (System.getProperty("emu.auth.port") ?: System.getenv("EMU_AUTH_PORT") ?: "9099").toInt()
    const val FIRESTORE_HOST = "127.0.0.1"
    val firestorePort: Int = (System.getProperty("emu.firestore.port") ?: System.getenv("EMU_FIRESTORE_PORT") ?: "8085").toInt()
    const val TEST_PASSWORD = "Pass123456!"

    fun areEmulatorsReachable(): Boolean = isPortOpen(AUTH_HOST, authPort) && isPortOpen(FIRESTORE_HOST, firestorePort)

    private fun isPortOpen(host: String, port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress(host, port), 500); true }
    } catch (_: Exception) {
        false
    }
}

internal class EmulatorClientHandle(
    appName: String
) {
    val app: FirebaseApp
    val auth: FirebaseAuth
    val firestore: FirebaseFirestore

    init {
        val context: Context = ApplicationProvider.getApplicationContext()
        app = FirebaseApp.getApps(context).firstOrNull { it.name == appName }
            ?: FirebaseApp.initializeApp(
                context,
                FirebaseOptions.Builder()
                    .setProjectId(Phase4EmulatorConfig.projectId)
                    .setApplicationId("1:1234567890:android:phase4")
                    .setApiKey("demo-api-key")
                    .build(),
                appName
            )
        auth = FirebaseAuth.getInstance(app).also {
            runCatching { it.useEmulator(Phase4EmulatorConfig.AUTH_HOST, Phase4EmulatorConfig.authPort) }
        }
        firestore = FirebaseFirestore.getInstance(app, Phase4EmulatorConfig.databaseId).also {
            runCatching { it.useEmulator(Phase4EmulatorConfig.FIRESTORE_HOST, Phase4EmulatorConfig.firestorePort) }
            runCatching {
                it.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                    .build()
            }
        }
    }

    suspend fun ensureAndSignIn(email: String, password: String = Phase4EmulatorConfig.TEST_PASSWORD): String {
        return try {
            auth.signInWithEmailAndPassword(email, password).await().user!!.uid
        } catch (_: Exception) {
            auth.createUserWithEmailAndPassword(email, password).await().user!!.uid
        }
    }

    fun sessionProviderFor(uid: String, email: String): AuthSessionProvider = AuthSessionProvider {
        AuthenticatedAuthSession(uid, email, 1L)
    }

    fun planRemote(gateway: PlanFirestoreGateway, uid: String, email: String): MonthlyPlanRemoteDataSource =
        MonthlyPlanRemoteDataSource(gateway, sessionProviderFor(uid, email))

    fun assignmentRemote(gateway: PlanFirestoreGateway, uid: String, email: String): PlanAssignmentRemoteDataSource =
        PlanAssignmentRemoteDataSource(gateway, sessionProviderFor(uid, email))
}

/**
 * Thin delegating wrapper over the real [FirebasePlanFirestoreGateway] that records raw
 * emulator exceptions and provides deterministic interleaving hooks without replacing any
 * Firestore reads, queries, or transactions with mocks.
 */
internal class InterceptingPlanFirestoreGateway(
    private val delegate: FirebasePlanFirestoreGateway
) : PlanFirestoreGateway {
    var onAfterFindMonthlyPlanLock: (suspend (lockId: String, result: RawMonthlyPlanLockDocument?) -> Unit)? = null
    var onAfterFindAssignmentLock: (suspend (lockId: String, result: RawAssignmentLockDocument?) -> Unit)? = null
    var onAfterFindPlanSchoolLock: (suspend (lockId: String, result: RawPlanSchoolLockDocument?) -> Unit)? = null
    var onBeforeRunTransaction: (suspend () -> Unit)? = null

    val findMonthlyPlanLockCalls = AtomicInteger(0)
    val findAssignmentLockCalls = AtomicInteger(0)
    val findPlanSchoolLockCalls = AtomicInteger(0)
    val txMonthlyPlanLockGets = AtomicInteger(0)
    val txAssignmentLockGets = AtomicInteger(0)
    val txPlanSchoolLockGets = AtomicInteger(0)
    val txInvocationCount = AtomicInteger(0)

    val lastPreflightError = AtomicReference<Throwable?>(null)
    val lastTransactionError = AtomicReference<Throwable?>(null)

    fun resetTracking() {
        findMonthlyPlanLockCalls.set(0)
        findAssignmentLockCalls.set(0)
        findPlanSchoolLockCalls.set(0)
        txMonthlyPlanLockGets.set(0)
        txAssignmentLockGets.set(0)
        txPlanSchoolLockGets.set(0)
        txInvocationCount.set(0)
        lastPreflightError.set(null)
        lastTransactionError.set(null)
        onAfterFindMonthlyPlanLock = null
        onAfterFindAssignmentLock = null
        onAfterFindPlanSchoolLock = null
        onBeforeRunTransaction = null
    }

    override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData =
        delegate.getCallerProfileDocument(employeeId)

    override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? =
        delegate.getMonthlyPlanDocument(planId)

    override suspend fun listMonthlyPlanDocuments(administrationId: String?, supervisorId: String?): List<RawMonthlyPlanDocument> =
        delegate.listMonthlyPlanDocuments(administrationId, supervisorId)

    override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? =
        delegate.getPlanAssignmentDocument(assignmentId)

    override suspend fun listPlanAssignmentDocuments(
        planId: String?,
        administrationId: String?,
        supervisorId: String?
    ): List<RawPlanAssignmentDocument> = delegate.listPlanAssignmentDocuments(planId, administrationId, supervisorId)

    override suspend fun listPlanHistoryDocuments(planId: String?, administrationId: String?): List<RawPlanHistoryDocument> =
        delegate.listPlanHistoryDocuments(planId, administrationId)

    override suspend fun listExceptionRequestStatusesForAssignment(
        administrationId: String,
        assignmentId: String,
        supervisorId: String
    ): List<RawExceptionRequestStatusRecord> =
        delegate.listExceptionRequestStatusesForAssignment(administrationId, assignmentId, supervisorId)

    override suspend fun getAdministrationReference(administrationId: String): RawAdministrationReference =
        delegate.getAdministrationReference(administrationId)

    override suspend fun getSchoolReference(schoolId: String): RawSchoolReference =
        delegate.getSchoolReference(schoolId)

    override suspend fun getUserReference(employeeId: String): RemoteUserSnapshotData =
        delegate.getUserReference(employeeId)

    override suspend fun findMonthlyPlanLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawMonthlyPlanLockDocument? {
        findMonthlyPlanLockCalls.incrementAndGet()
        val result = try {
            delegate.findMonthlyPlanLockForOwner(lockId, administrationId, supervisorId)
        } catch (t: Throwable) {
            lastPreflightError.set(t)
            throw t
        }
        onAfterFindMonthlyPlanLock?.invoke(lockId, result)
        return result
    }

    override suspend fun findAssignmentLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawAssignmentLockDocument? {
        findAssignmentLockCalls.incrementAndGet()
        val result = try {
            delegate.findAssignmentLockForOwner(lockId, administrationId, supervisorId)
        } catch (t: Throwable) {
            lastPreflightError.set(t)
            throw t
        }
        onAfterFindAssignmentLock?.invoke(lockId, result)
        return result
    }

    override suspend fun findPlanSchoolLockForOwner(
        lockId: String,
        administrationId: String,
        supervisorId: String
    ): RawPlanSchoolLockDocument? {
        findPlanSchoolLockCalls.incrementAndGet()
        val result = try {
            delegate.findPlanSchoolLockForOwner(lockId, administrationId, supervisorId)
        } catch (t: Throwable) {
            lastPreflightError.set(t)
            throw t
        }
        onAfterFindPlanSchoolLock?.invoke(lockId, result)
        return result
    }

    override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
        onBeforeRunTransaction?.invoke()
        return try {
            delegate.runTransaction { rawScope ->
                txInvocationCount.incrementAndGet()
                val countingScope = object : PlanTransactionScope by rawScope {
                    override fun getMonthlyPlanLock(lockId: String): RawMonthlyPlanLockDocument? {
                        txMonthlyPlanLockGets.incrementAndGet()
                        return rawScope.getMonthlyPlanLock(lockId)
                    }

                    override fun getAssignmentLock(lockId: String): RawAssignmentLockDocument? {
                        txAssignmentLockGets.incrementAndGet()
                        return rawScope.getAssignmentLock(lockId)
                    }

                    override fun getPlanSchoolLock(lockId: String): RawPlanSchoolLockDocument? {
                        txPlanSchoolLockGets.incrementAndGet()
                        return rawScope.getPlanSchoolLock(lockId)
                    }
                }
                block(countingScope)
            }
        } catch (t: Throwable) {
            lastTransactionError.set(t)
            throw t
        }
    }
}

/** Owner-token REST helpers for deterministic setup/interleaving/verification on the emulator. */
internal object EmulatorRestAdmin {
    private val http = OkHttpClient()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val projectId get() = Phase4EmulatorConfig.projectId
    private val databaseId get() = Phase4EmulatorConfig.databaseId
    private val host get() = Phase4EmulatorConfig.FIRESTORE_HOST
    private val port get() = Phase4EmulatorConfig.firestorePort

    fun clearDatabase() {
        assertTrue("Refusing to clear non-demo project: $projectId", projectId.startsWith("demo-"))
        val url = URL("http://$host:$port/emulator/v1/projects/$projectId/databases/$databaseId/documents")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "DELETE"
            connectTimeout = 15000
            readTimeout = 15000
        }
        val code = conn.responseCode
        conn.disconnect()
        assertTrue("Expected 2xx clearing emulator DB '$databaseId', got $code", code in 200..299)
    }

    fun patchDoc(path: String, fieldsJson: String) {
        assertTrue("Refusing non-demo project write: $projectId", projectId.startsWith("demo-"))
        val url = "http://$host:$port/v1/projects/$projectId/databases/$databaseId/documents/$path"
        val body = """{"fields": $fieldsJson}""".toRequestBody(jsonMedia)
        val req = Request.Builder().url(url).addHeader("Authorization", "Bearer owner").patch(body).build()
        http.newCall(req).execute().use { res ->
            val err = if (!res.isSuccessful) res.body?.string().orEmpty() else ""
            assertTrue("Failed patching $path (${res.code}): $err", res.isSuccessful)
        }
    }

    fun deleteDoc(path: String) {
        assertTrue("Refusing non-demo project delete: $projectId", projectId.startsWith("demo-"))
        val url = "http://$host:$port/v1/projects/$projectId/databases/$databaseId/documents/$path"
        val req = Request.Builder().url(url).addHeader("Authorization", "Bearer owner").delete().build()
        http.newCall(req).execute().use { res ->
            assertTrue("Failed deleting $path (${res.code})", res.isSuccessful || res.code == 404)
        }
    }

    fun getDocFieldsOrNull(path: String): JSONObject? {
        val url = "http://$host:$port/v1/projects/$projectId/databases/$databaseId/documents/$path"
        val req = Request.Builder().url(url).addHeader("Authorization", "Bearer owner").get().build()
        http.newCall(req).execute().use { res ->
            if (res.code == 404) return null
            val body = res.body?.string().orEmpty()
            assertTrue("Failed reading $path (${res.code}): $body", res.isSuccessful)
            return JSONObject(body).optJSONObject("fields")
        }
    }

    fun listDocIds(collection: String): List<String> {
        val url = "http://$host:$port/v1/projects/$projectId/databases/$databaseId/documents/$collection?pageSize=200"
        val req = Request.Builder().url(url).addHeader("Authorization", "Bearer owner").get().build()
        http.newCall(req).execute().use { res ->
            if (res.code == 404) return emptyList()
            val body = res.body?.string().orEmpty()
            assertTrue("Failed listing $collection (${res.code}): $body", res.isSuccessful)
            val docs = JSONObject(body).optJSONArray("documents") ?: return emptyList()
            return (0 until docs.length()).map { idx ->
                docs.getJSONObject(idx).getString("name").substringAfterLast('/')
            }
        }
    }

    fun str(v: String) = """{"stringValue":"$v"}"""
    fun bool(v: Boolean) = """{"booleanValue":$v}"""
    fun int(v: Long) = """{"integerValue":"$v"}"""
    fun ts(iso: String) = """{"timestampValue":"$iso"}"""
    fun nowMinusIso(ms: Long = 60_000L): String = Instant.ofEpochMilli(System.currentTimeMillis() - ms).toString()

    fun fieldString(fields: JSONObject?, key: String): String? = fields?.optJSONObject(key)?.optString("stringValue", null)
    fun fieldBool(fields: JSONObject?, key: String): Boolean? =
        fields?.optJSONObject(key)?.let { if (it.has("booleanValue")) it.getBoolean("booleanValue") else null }
    fun fieldLong(fields: JSONObject?, key: String): Long? =
        fields?.optJSONObject(key)?.optString("integerValue", null)?.toLongOrNull()

    fun seedAdmin(id: String, name: String, tsIso: String) {
        patchDoc(
            "administrations/$id",
            """{"administrationId":${str(id)},"name":${str(name)},"managerName":${str("مدير $id")},"isActive":${bool(true)},"createdAt":${ts(tsIso)},"updatedAt":${ts(tsIso)}}"""
        )
    }

    fun seedSchool(id: String, adminId: String, type: String = OrgConstants.INSTITUTE_TYPE, tsIso: String) {
        patchDoc(
            "schools/$id",
            """{"schoolId":${str(id)},"name":${str("معهد $id")},"type":${str(type)},"administrationId":${str(adminId)},"address":${str("المنيا")},"isActive":${bool(true)},"createdAt":${ts(tsIso)},"updatedAt":${ts(tsIso)}}"""
        )
    }

    fun seedUser(
        uid: String,
        empId: String,
        role: UserRole,
        adminId: String,
        email: String,
        tsIso: String,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ) {
        patchDoc(
            "users/$empId",
            """{"uid":${str(uid)},"employeeId":${str(empId)},"fullName":${str("اسم $empId")},"role":${str(role.name)},"administrationId":${str(adminId)},"internalEmail":${str(email)},"isActive":${bool(isActive)},"isApproved":${bool(isApproved)},"createdAt":${ts(tsIso)}}"""
        )
    }

    fun seedMonthlyPlan(plan: MonthlyPlan, tsIso: String = nowMinusIso()) {
        patchDoc(
            "monthly_plans/${plan.planId}",
            """{"planId":${str(plan.planId)},"month":${int(plan.month.toLong())},"year":${int(plan.year.toLong())},"administrationId":${str(plan.administrationId)},"supervisorId":${str(plan.supervisorId)},"status":${str(plan.status)},"version":${int(plan.version.toLong())},"createdBy":${str(plan.createdBy ?: "")},"createdAt":${ts(tsIso)},"updatedAt":${ts(tsIso)}}"""
        )
    }

    fun seedMonthlyPlanLock(
        lockId: String,
        planId: String,
        adminId: String,
        supervisorId: String,
        year: Int,
        month: Int,
        active: Boolean = true,
        tsIso: String = nowMinusIso()
    ) {
        patchDoc(
            "monthly_plan_locks/$lockId",
            """{"lockId":${str(lockId)},"planId":${str(planId)},"administrationId":${str(adminId)},"supervisorId":${str(supervisorId)},"month":${int(month.toLong())},"year":${int(year.toLong())},"active":${bool(active)},"updatedAt":${ts(tsIso)}}"""
        )
    }

    fun seedAssignment(asg: PlanAssignment, tsIso: String = nowMinusIso()) {
        patchDoc(
            "plan_assignments/${asg.assignmentId}",
            """{"assignmentId":${str(asg.assignmentId)},"planId":${str(asg.planId)},"administrationId":${str(asg.administrationId!!)},"supervisorId":${str(asg.supervisorId!!)},"schoolId":${str(asg.schoolId)},"targetDate":${int(asg.targetDate)},"status":${str(asg.status)},"version":${int((asg.version ?: 1).toLong())},"updatedAt":${ts(tsIso)}}"""
        )
    }

    fun seedAssignmentLock(
        lockId: String,
        assignmentId: String,
        adminId: String,
        supervisorId: String,
        schoolId: String,
        targetDate: Long,
        active: Boolean = true,
        tsIso: String = nowMinusIso()
    ) {
        val dayKey = PlanDateUtils.toCanonicalUtcDayKeyString(targetDate)
        patchDoc(
            "plan_assignment_locks/$lockId",
            """{"lockId":${str(lockId)},"assignmentId":${str(assignmentId)},"administrationId":${str(adminId)},"supervisorId":${str(supervisorId)},"schoolId":${str(schoolId)},"dayKey":${str(dayKey)},"targetDate":${int(targetDate)},"active":${bool(active)},"updatedAt":${ts(tsIso)}}"""
        )
    }

    fun seedPlanSchoolLock(
        lockId: String,
        assignmentId: String,
        planId: String,
        adminId: String,
        supervisorId: String,
        schoolId: String,
        active: Boolean = true,
        tsIso: String = nowMinusIso()
    ) {
        patchDoc(
            "plan_school_locks/$lockId",
            """{"lockId":${str(lockId)},"assignmentId":${str(assignmentId)},"planId":${str(planId)},"administrationId":${str(adminId)},"supervisorId":${str(supervisorId)},"schoolId":${str(schoolId)},"active":${bool(active)},"updatedAt":${ts(tsIso)}}"""
        )
    }

    fun assertAllLockDocIdsMatchField(collection: String) {
        listDocIds(collection).forEach { docId ->
            val fields = getDocFieldsOrNull("$collection/$docId")
            assertTrue("Expected lockId field == docId for $collection/$docId", fieldString(fields, "lockId") == docId)
        }
    }
}

internal fun runEmulatorTest(timeoutMillis: Long = 45_000L, block: suspend () -> Unit) {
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
            throw AssertionError("Timed out waiting for Phase 4 emulator test after ${timeoutMillis}ms")
        }
        failure.get()?.let { throw it }
    } finally {
        scope.cancel()
    }
}

internal fun userFixture(uid: String, empId: String, role: UserRole, adminId: String, email: String): User = User(
    uid = uid,
    employeeId = empId,
    fullName = "اسم $empId",
    role = role,
    administrationId = adminId,
    specialization = null,
    phone = null,
    internalEmail = email,
    isActive = true,
    isApproved = true,
    createdAt = System.currentTimeMillis() - 60_000L
)

internal fun firestoreCodeOf(t: Throwable?): FirebaseFirestoreException.Code? =
    if (t == null) null else generateSequence(t) { it.cause }
        .filterIsInstance<FirebaseFirestoreException>()
        .firstOrNull()?.code
