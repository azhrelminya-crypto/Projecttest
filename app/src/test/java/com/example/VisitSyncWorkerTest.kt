package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkManager
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.data.local.AppDatabase
import com.example.data.local.VisitEntity
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthBackendUser
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.DeferredUnverifiedServerTimeProvider
import com.example.data.remote.RawVisitDocument
import com.example.data.remote.TrustedServerTimeProvider
import com.example.data.remote.TrustedServerTimeResult
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.UserProfileServerSource
import com.example.data.remote.VisitFirestoreGateway
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.sync.VisitSyncScheduler
import com.example.data.sync.VisitSyncWorker
import com.example.di.AppContainer
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.security.RemoteUserSnapshotData
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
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
class VisitSyncWorkerTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val config = Configuration.Builder()
            .setMinimumLoggingLevel(android.util.Log.DEBUG)
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(context, config)
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        (context.applicationContext as? SupervisorApplication)?.setAppContainerForTesting(null)
        db.close()
    }

    private fun buildTestContainer(
        trustedServerTimeProvider: TrustedServerTimeProvider,
        isActive: Boolean = true,
        isApproved: Boolean = true,
        roleRaw: String = "SUPERVISOR"
    ): AppContainer {
        val uid = "uid_sup_worker"
        val empId = "supw001"
        val email = "emp.$empId@system.internal"

        return AppContainer(
            context = context,
            customDatabase = db,
            customAuthStateListenable = object : AuthStateListenable {
                override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
                    listener(uid)
                    return AutoCloseable {}
                }
            },
            customAuthBackendClient = object : AuthBackendClient {
                override val currentUser = AuthBackendUser(uid = uid, email = email)
                override suspend fun signInWithEmailAndPassword(email: String, password: String) = currentUser
                override fun signOut() {}
            },
            customProfileServerSource = object : UserProfileServerSource {
                override suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData {
                    return RemoteUserSnapshotData(
                        exists = true,
                        uid = uid,
                        employeeId = empId,
                        fullName = "موجه عامل",
                        roleRaw = roleRaw,
                        administrationId = "admin_a",
                        specialization = null,
                        phone = null,
                        internalEmail = email,
                        isActive = isActive,
                        isApproved = isApproved,
                        rawCreatedAt = Timestamp(Date(now - 86_400_000L))
                    )
                }
            },
            customVisitRemoteDataSource = VisitRemoteDataSource(
                gateway = object : VisitFirestoreGateway {
                    override suspend fun queryVisits(administrationId: String?, supervisorEmployeeId: String?) = emptyList<RawVisitDocument>()
                    override suspend fun getVisit(visitId: String): RawVisitDocument? = null
                    override suspend fun getAssignmentStatus(assignmentId: String) = PlanAssignmentStatus.UPCOMING
                    override suspend fun createVisit(visitId: String, data: Map<String, Any>) {}
                }
            ),
            customTrustedServerTimeProvider = trustedServerTimeProvider
        )
    }

    private fun samplePendingVisit(visitId: String = "vis_worker_1") = VisitEntity(
        visitId = visitId,
        uid = "uid_sup_worker",
        employeeId = "supw001",
        supervisorName = "موجه عامل",
        administrationId = "admin_a",
        schoolId = "school_a1",
        schoolName = "مدرسة النصر",
        planId = "plan_a1",
        assignmentId = "assign_a1",
        visitDate = now - 5_000L,
        latitude = 30.0444,
        longitude = 31.2357,
        gpsAccuracyMeters = 8.0f,
        googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
        notes = "زيارة عمل",
        status = VisitStatus.SUBMITTED,
        isExempted = false,
        createdAt = now - 5_000L,
        syncStatus = VisitSyncStatus.PENDING
    )

    @Test
    fun `VisitSyncScheduler does not enqueue WorkManager job when server time is unsupported`() {
        val scheduler = VisitSyncScheduler(
            context = context,
            trustedServerTimeProvider = DeferredUnverifiedServerTimeProvider
        )
        scheduler.enqueuePendingVisitSyncIfNeeded()

        val infos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(VisitSyncWorker.UNIQUE_WORK_NAME)
            .get()
        assertTrue(infos.isEmpty())
    }

    @Test
    fun `VisitSyncScheduler enqueues single connectivity-constrained unique job without duplicates`() {
        val supportedProvider = object : TrustedServerTimeProvider {
            override fun isSupported(): Boolean = true
            override suspend fun getTrustedServerTimeMillis(): Long = now
        }
        val scheduler = VisitSyncScheduler(
            context = context,
            trustedServerTimeProvider = supportedProvider
        )
        scheduler.enqueuePendingVisitSyncIfNeeded()
        scheduler.enqueuePendingVisitSyncIfNeeded()

        val infos = WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(VisitSyncWorker.UNIQUE_WORK_NAME)
            .get()
        assertEquals(1, infos.size)
        assertEquals(NetworkType.CONNECTED, infos.single().constraints.requiredNetworkType)
        scheduler.cancelScheduledSync()
    }

    @Test
    fun `VisitSyncWorker finishes with success without retry loop when unsupported or empty`() = runBlocking {
        val app = context.applicationContext as SupervisorApplication
        app.setAppContainerForTesting(buildTestContainer(DeferredUnverifiedServerTimeProvider))
        val unsupportedWorker = TestListenableWorkerBuilder<VisitSyncWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), unsupportedWorker.doWork())

        app.setAppContainerForTesting(
            buildTestContainer(object : TrustedServerTimeProvider {
                override fun isSupported(): Boolean = true
                override suspend fun getTrustedServerTimeMillis(): Long = now
            })
        )
        val emptyQueueWorker = TestListenableWorkerBuilder<VisitSyncWorker>(context).build()
        assertEquals(ListenableWorker.Result.success(), emptyQueueWorker.doWork())
    }

    @Test
    fun `VisitSyncWorker retries transient probe failures up to MAX_RETRY_ATTEMPTS then stops, and never retries authBlocked`() = runBlocking {
        val app = context.applicationContext as SupervisorApplication
        db.supervisionDao().insertVisit(samplePendingVisit("vis_w_retry"))

        // 1. Transient failure retries while runAttemptCount < MAX_RETRY_ATTEMPTS
        val transientProvider = object : TrustedServerTimeProvider {
            override fun isSupported(): Boolean = true
            override suspend fun getTrustedServerTimeMillis(): Long? = null
            override suspend fun acquireTrustedServerTime(): TrustedServerTimeResult =
                TrustedServerTimeResult.TransientFailure("Offline")
        }
        app.setAppContainerForTesting(buildTestContainer(transientProvider))

        val firstAttempt = TestListenableWorkerBuilder<VisitSyncWorker>(context)
            .setRunAttemptCount(0)
            .build()
        assertEquals(ListenableWorker.Result.retry(), firstAttempt.doWork())

        val exhaustedAttempt = TestListenableWorkerBuilder<VisitSyncWorker>(context)
            .setRunAttemptCount(VisitSyncWorker.MAX_RETRY_ATTEMPTS)
            .build()
        assertEquals(ListenableWorker.Result.success(), exhaustedAttempt.doWork())
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getVisitById("vis_w_retry")!!.syncStatus)

        // 2. Auth blocked / disabled account stops immediately without retry
        app.setAppContainerForTesting(
            buildTestContainer(
                trustedServerTimeProvider = object : TrustedServerTimeProvider {
                    override fun isSupported(): Boolean = true
                    override suspend fun getTrustedServerTimeMillis(): Long = now
                },
                isActive = false
            )
        )
        val blockedWorker = TestListenableWorkerBuilder<VisitSyncWorker>(context)
            .setRunAttemptCount(0)
            .build()
        assertEquals(ListenableWorker.Result.success(), blockedWorker.doWork())
        assertEquals(VisitSyncStatus.PENDING, db.supervisionDao().getVisitById("vis_w_retry")!!.syncStatus)
    }
}
