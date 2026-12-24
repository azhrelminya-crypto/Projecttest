package com.example

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.remote.AuthBackendClient
import com.example.data.remote.AuthBackendUser
import com.example.data.remote.AuthRemoteDataSource
import com.example.data.remote.AuthStateListenable
import com.example.data.remote.UserProfileServerSource
import com.example.data.repository.AuthRepositoryImpl
import com.example.di.AppContainer
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.presentation.auth.LoginViewModel
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.Timestamp
import kotlinx.coroutines.runBlocking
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
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ActivityLifecycleAndSessionTrackerTest {

    private lateinit var app: SupervisorApplication
    private val now = 1_780_000_000_000L

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        if (FirebaseApp.getApps(app).isEmpty()) {
            FirebaseApp.initializeApp(app) ?: FirebaseApp.initializeApp(
                app,
                FirebaseOptions.Builder()
                    .setApplicationId("1:123456789012:android:test000000000000")
                    .setApiKey("AIzaSyTestKeyForRobolectricUnitTestsOnly")
                    .setProjectId("test-robolectric-project")
                    .build()
            )
        }
        app.getSharedPreferences("supervisor_auth_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        app.disposeAppContainer()
    }

    @After
    fun tearDown() {
        app.disposeAppContainer()
    }

    @Test
    fun `MainActivity recreate with production SupervisorApplication shares same AppContainer Tracker and ViewModel dependencies`() {
        lateinit var container1: AppContainer
        lateinit var tracker1: Any
        lateinit var remote1: Any
        lateinit var coordinator1: Any
        lateinit var provider1: Any
        lateinit var viewModelBefore: LoginViewModel

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity1 ->
                val c1 = activity1.appContainer
                container1 = c1
                tracker1 = c1.sessionTracker
                remote1 = c1.authRemoteDataSource
                coordinator1 = c1.authSdkCoordinator
                provider1 = c1.authSessionProvider
                val vm1 = ViewModelProvider(activity1)[LoginViewModel::class.java]
                viewModelBefore = vm1

                assertSame(app.appContainer, c1)
                assertSame(c1.authRepository, vm1.authRepositoryRef)
                assertFalse(c1.sessionTracker.isDisposed())
                assertFalse(c1.authSdkCoordinator.isDisposed())
            }

            scenario.recreate()

            scenario.onActivity { activity2 ->
                val container2 = activity2.appContainer
                val viewModelAfter = ViewModelProvider(activity2)[LoginViewModel::class.java]

                assertSame(container1, container2)
                assertSame(app.appContainer, container2)
                assertSame(tracker1, container2.sessionTracker)
                assertSame(remote1, container2.authRemoteDataSource)
                assertSame(coordinator1, container2.authSdkCoordinator)
                assertSame(provider1, container2.authSessionProvider)
                assertFalse(container2.sessionTracker.isDisposed())
                assertFalse(container2.authSdkCoordinator.isDisposed())

                // LoginViewModel retained across configuration change still holds exact shared instances
                assertSame(viewModelBefore, viewModelAfter)
                assertSame(container1.authRepository, viewModelAfter.authRepositoryRef)
                val repoImpl = viewModelAfter.authRepositoryRef as AuthRepositoryImpl
                val remoteImpl = repoImpl.remoteDataSourceRef as AuthRemoteDataSource
                assertSame(remote1, remoteImpl)
                assertSame(tracker1, remoteImpl.sessionTrackerRef)
                assertSame(coordinator1, remoteImpl.coordinatorRef)
            }
        }

        // Finishing ActivityScenario destroys the Activity, NOT the Application-owned AppContainer
        assertFalse(container1.sessionTracker.isDisposed())
        assertFalse(container1.authSdkCoordinator.isDisposed())

        // Disposing Application container disposes tracker and coordinator cleanly and idempotently
        app.disposeAppContainer()
        assertTrue(container1.sessionTracker.isDisposed())
        assertTrue(container1.authSdkCoordinator.isDisposed())
        app.disposeAppContainer()
        container1.dispose()
        assertTrue(container1.sessionTracker.isDisposed())
        assertTrue(container1.authSdkCoordinator.isDisposed())
    }

    @Test
    fun `MainActivity recreate keeps single AuthStateListener active and LoginViewModel connected to same AuthSessionTracker`() {
        val db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val listenable = CountingAuthStateListenable()
        val backend = SimpleFakeAuthBackendClient(listenable).apply {
            accounts["emp.supa001@system.internal"] = AuthBackendUser("uid_sup_a", "emp.supa001@system.internal")
        }
        val profileSource = SimpleFakeProfileSource().apply {
            profiles["supa001"] = RemoteUserSnapshotData(
                exists = true,
                uid = "uid_sup_a",
                employeeId = "supa001",
                fullName = "موجه أ",
                roleRaw = "SUPERVISOR",
                administrationId = "admin_a",
                specialization = "رياضيات",
                phone = "01000000001",
                internalEmail = "emp.supa001@system.internal",
                isActive = true,
                isApproved = true,
                rawCreatedAt = Timestamp(Date(now - 86_400_000L)),
                rawUpdatedAt = null
            )
        }

        val testContainer = AppContainer(
            context = app,
            customDatabase = db,
            customAuthStateListenable = listenable,
            customAuthBackendClient = backend,
            customProfileServerSource = profileSource
        )
        app.setAppContainerForTesting(testContainer)

        try {
            lateinit var preProof: AuthVerificationState.ServerVerified

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity1 ->
                    assertSame(testContainer, activity1.appContainer)
                    // First access initialized tracker with exactly one listener
                    assertEquals(1, listenable.addCount.get())
                    assertEquals(1, listenable.activeListenerCount())
                    assertEquals(0, listenable.removeCount.get())

                    val vm1 = ViewModelProvider(activity1)[LoginViewModel::class.java]
                    val outcome = runBlocking {
                        vm1.authRepositoryRef.login("supa001", "pass123", rememberEmployeeId = true, keepSignedIn = true)
                    }
                    assertTrue(outcome is AuthOutcome.Success)
                    preProof = (outcome as AuthOutcome.Success).verificationState as AuthVerificationState.ServerVerified
                    assertEquals(1, listenable.activeListenerCount())
                }

                // Trigger configuration change (destroys Activity #1 and creates Activity #2)
                scenario.recreate()

                scenario.onActivity { activity2 ->
                    val vm2 = ViewModelProvider(activity2)[LoginViewModel::class.java]
                    assertSame(testContainer, activity2.appContainer)
                    assertSame(testContainer.sessionTracker, activity2.appContainer.sessionTracker)
                    assertFalse(testContainer.sessionTracker.isDisposed())

                    // Listener was NEVER removed on onDestroy() and NO duplicate listener was registered
                    assertEquals(1, listenable.addCount.get())
                    assertEquals(0, listenable.removeCount.get())
                    assertEquals(1, listenable.activeListenerCount())

                    val remoteFromVm = (vm2.authRepositoryRef as AuthRepositoryImpl).remoteDataSourceRef as AuthRemoteDataSource
                    assertSame(testContainer.authRemoteDataSource, remoteFromVm)
                    assertSame(testContainer.sessionTracker, remoteFromVm.sessionTrackerRef)

                    // External AuthStateListener updates AFTER Activity recreate still reach the shared tracker
                    assertTrue(testContainer.sessionTracker.isEpochActive(preProof.uid, preProof.sessionEpoch))
                    listenable.emit(null)
                    assertFalse(testContainer.sessionTracker.isEpochActive(preProof.uid, preProof.sessionEpoch))
                    listenable.emit("uid_sup_a")
                    val postRecreateSession = testContainer.authSessionProvider.getCurrentSession()
                    assertNotNull(postRecreateSession)
                    assertTrue(postRecreateSession!!.sessionEpoch > preProof.sessionEpoch)
                }
            }

            // Still alive after ActivityScenario closed; only explicit container disposal removes listener once
            assertEquals(1, listenable.activeListenerCount())
            assertEquals(0, listenable.removeCount.get())

            app.disposeAppContainer()
            assertTrue(testContainer.sessionTracker.isDisposed())
            assertTrue(testContainer.authSdkCoordinator.isDisposed())
            assertEquals(0, listenable.activeListenerCount())
            assertEquals(1, listenable.removeCount.get())

            // Double disposal must be a safe no-op with zero extra remove callbacks or exceptions
            app.disposeAppContainer()
            testContainer.dispose()
            assertEquals(0, listenable.activeListenerCount())
            assertEquals(1, listenable.removeCount.get())
        } finally {
            app.disposeAppContainer()
            db.close()
        }
    }

    private class CountingAuthStateListenable : AuthStateListenable {
        val addCount = AtomicInteger(0)
        val removeCount = AtomicInteger(0)
        private val listeners = CopyOnWriteArrayList<(String?) -> Unit>()

        override fun addAuthStateListener(listener: (String?) -> Unit): AutoCloseable {
            addCount.incrementAndGet()
            listeners.add(listener)
            return AutoCloseable {
                removeCount.incrementAndGet()
                listeners.remove(listener)
            }
        }

        fun emit(uid: String?) {
            listeners.forEach { it.invoke(uid) }
        }

        fun activeListenerCount(): Int = listeners.size
    }

    private class SimpleFakeAuthBackendClient(
        private val listenable: CountingAuthStateListenable
    ) : AuthBackendClient {
        val accounts = mutableMapOf<String, AuthBackendUser>()

        @Volatile
        override var currentUser: AuthBackendUser? = null
            private set

        override suspend fun signInWithEmailAndPassword(email: String, password: String): AuthBackendUser? {
            val user = accounts[email]
            if (user != null) {
                currentUser = user
                listenable.emit(user.uid)
            }
            return user
        }

        override fun signOut() {
            currentUser = null
            listenable.emit(null)
        }
    }

    private class SimpleFakeProfileSource : UserProfileServerSource {
        val profiles = mutableMapOf<String, RemoteUserSnapshotData>()

        override suspend fun fetchUserProfileFromServer(employeeId: String): RemoteUserSnapshotData {
            return profiles[employeeId] ?: RemoteUserSnapshotData(
                exists = false,
                uid = null,
                employeeId = null,
                fullName = null,
                roleRaw = null,
                administrationId = null,
                specialization = null,
                phone = null,
                internalEmail = null,
                isActive = null,
                isApproved = null,
                rawCreatedAt = null
            )
        }
    }
}
