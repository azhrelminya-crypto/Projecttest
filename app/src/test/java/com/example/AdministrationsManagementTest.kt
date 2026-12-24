package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.remote.AdministrationFirestoreGateway
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.RawAdministrationDocument
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.Administration
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.AdministrationValidationResult
import com.example.security.AdministrationValidator
import com.example.security.RemoteUserSnapshotData
import com.google.firebase.Timestamp
import java.util.Date
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AdministrationsManagementTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var userRepo: UserRepositoryImpl
    private lateinit var repo: SupervisionRepositoryImpl
    private lateinit var authSessionProvider: AuthSessionProvider
    private var currentSession: AuthenticatedAuthSession? = null
    private val now = 1_780_000_000_000L

    private val remoteUsers = mutableMapOf<String, RemoteUserSnapshotData>()
    private val remoteAdmins = linkedMapOf<String, RawAdministrationDocument>()

    private val fakeAdminGateway = object : AdministrationFirestoreGateway {
        override suspend fun listAdministrations(): List<RawAdministrationDocument> = remoteAdmins.values.toList()
        override suspend fun getAdministration(administrationId: String): RawAdministrationDocument? = remoteAdmins[administrationId]
        override suspend fun createAdministration(administrationId: String, data: Map<String, Any>) {
            remoteAdmins[administrationId] = RawAdministrationDocument(
                documentId = administrationId,
                administrationId = data["administrationId"] as? String,
                name = data["name"] as? String,
                managerName = data["managerName"] as? String,
                contactInfo = data["contactInfo"] as? String,
                isActive = data["isActive"] as? Boolean
            )
        }
        override suspend fun updateAdministration(administrationId: String, data: Map<String, Any>) {
            val prev = remoteAdmins[administrationId]
            remoteAdmins[administrationId] = RawAdministrationDocument(
                documentId = administrationId,
                administrationId = (data["administrationId"] as? String) ?: prev?.administrationId,
                name = (data["name"] as? String) ?: prev?.name,
                managerName = (data["managerName"] as? String) ?: prev?.managerName,
                contactInfo = (data["contactInfo"] as? String) ?: prev?.contactInfo,
                isActive = (data["isActive"] as? Boolean) ?: prev?.isActive
            )
        }
    }

    private val fakeUserRemote = object : UserDirectoryRemoteSource {
        override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> {
            return Result.success(
                remoteUsers[employeeId] ?: RemoteUserSnapshotData(
                    exists = false, uid = null, employeeId = null, fullName = null,
                    roleRaw = null, administrationId = null, specialization = null,
                    phone = null, internalEmail = null, isActive = null, isApproved = null,
                    rawCreatedAt = null
                )
            )
        }

        override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> {
            return Result.success(emptyList())
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userRepo = UserRepositoryImpl(db.userDao())
        authSessionProvider = object : AuthSessionProvider {
            override fun getCurrentSession(): AuthenticatedAuthSession? = currentSession
            override fun getSessionSnapshot(): AuthSessionSnapshot {
                val session = currentSession
                return if (session != null) {
                    AuthSessionSnapshot.Authenticated(session)
                } else {
                    AuthSessionSnapshot.Blocked(AuthSessionReadBlockReason.UNAUTHENTICATED)
                }
            }
        }
        val adminRemote = AdministrationRemoteDataSource(
            gateway = fakeAdminGateway,
            authSessionProvider = authSessionProvider,
            userRemoteDataSource = fakeUserRemote
        )
        repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = authSessionProvider,
            administrationRemoteDataSource = adminRemote
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun saveUser(user: User) {
        val proof = AuthVerificationState.ServerVerified(
            uid = user.uid,
            employeeId = user.employeeId,
            internalEmail = user.internalEmail,
            sessionEpoch = 1L
        )
        userRepo.saveVerifiedUser(ServerVerifiedUser.fromServerVerification(user, proof))
        remoteUsers[user.employeeId] = RemoteUserSnapshotData(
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
            rawCreatedAt = Timestamp(Date(now - 86_400_000L))
        )
    }

    private fun makeGeneralAdmin(
        uid: String = "uid_admin_001",
        employeeId: String = "admin001"
    ) = User(
        uid = uid,
        employeeId = employeeId,
        fullName = "المدير العام",
        role = UserRole.GENERAL_ADMIN,
        administrationId = "ALL",
        specialization = null,
        phone = null,
        internalEmail = "emp.$employeeId@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 86_400_000L
    )

    private fun makeSupervisor(
        uid: String = "uid_sup_001",
        employeeId: String = "sup001"
    ) = User(
        uid = uid,
        employeeId = employeeId,
        fullName = "موجه",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_a",
        specialization = null,
        phone = null,
        internalEmail = "emp.$employeeId@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 86_400_000L
    )

    @Test
    fun validator_acceptsValidAndRejectsInvalidAdministrations() {
        val valid = AdministrationValidator.validate(
            administrationId = "admin_east",
            name = "إدارة شرق التعليمية",
            managerName = "أحمد محمد",
            contactInfo = "01000000000"
        )
        assertTrue(valid is AdministrationValidationResult.Valid)

        val invalidId = AdministrationValidator.validate("a", "إدارة شرق", "مدير", null)
        assertTrue(invalidId is AdministrationValidationResult.Invalid)

        val invalidName = AdministrationValidator.validate("admin_1", "م", "مدير", null)
        assertTrue(invalidName is AdministrationValidationResult.Invalid)

        val invalidManager = AdministrationValidator.validate("admin_1", "إدارة شرق", "م", null)
        assertTrue(invalidManager is AdministrationValidationResult.Invalid)

        val invalidContact = AdministrationValidator.validate("admin_1", "إدارة شرق", "مدير", "ت".repeat(201))
        assertTrue(invalidContact is AdministrationValidationResult.Invalid)
    }

    @Test
    fun saveAdministration_succeedsForGeneralAdminAndPersistsLocally() = runBlocking {
        val adminUser = makeGeneralAdmin()
        saveUser(adminUser)
        currentSession = AuthenticatedAuthSession(uid = adminUser.uid, email = adminUser.internalEmail, sessionEpoch = 1L)

        val newAdmin = Administration(
            administrationId = "admin_east",
            name = "إدارة شرق التعليمية",
            managerName = "محمود حسن",
            contactInfo = "01111111111",
            isActive = true
        )

        val result = repo.saveAdministration(newAdmin, isNew = true)
        assertTrue(result.isSuccess)

        val list = repo.getAdministrations().first()
        assertEquals(1, list.size)
        assertEquals("إدارة شرق التعليمية", list[0].name)
        assertEquals("محمود حسن", list[0].managerName)
    }

    @Test
    fun saveAdministration_preventsDuplicatesWhenAddingNew() = runBlocking {
        val adminUser = makeGeneralAdmin()
        saveUser(adminUser)
        currentSession = AuthenticatedAuthSession(uid = adminUser.uid, email = adminUser.internalEmail, sessionEpoch = 1L)

        val admin = Administration(
            administrationId = "admin_central",
            name = "الإدارة المركزية",
            managerName = "علي إبراهيم",
            contactInfo = "",
            isActive = true
        )

        assertTrue(repo.saveAdministration(admin, isNew = true).isSuccess)

        // Attempt duplicate add
        val duplicateResult = repo.saveAdministration(admin, isNew = true)
        assertTrue(duplicateResult.isFailure)
        assertTrue(duplicateResult.exceptionOrNull()?.message?.contains("موجودة مسبقًا") == true)

        val list = repo.getAdministrations().first()
        assertEquals(1, list.size)
    }

    @Test
    fun saveAdministration_rejectsUnauthorizedUsersLikeSupervisors() = runBlocking {
        val supUser = makeSupervisor()
        saveUser(supUser)
        currentSession = AuthenticatedAuthSession(uid = supUser.uid, email = supUser.internalEmail, sessionEpoch = 1L)

        val admin = Administration(
            administrationId = "admin_unauthorized",
            name = "إدارة محظورة",
            managerName = "شخص ما",
            contactInfo = "",
            isActive = true
        )

        val result = repo.saveAdministration(admin, isNew = true)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SecurityException)
        assertEquals(0, repo.getAdministrations().first().size)
    }

    @Test
    fun saveAdministration_allowsEditingExistingAdministration() = runBlocking {
        val adminUser = makeGeneralAdmin()
        saveUser(adminUser)
        currentSession = AuthenticatedAuthSession(uid = adminUser.uid, email = adminUser.internalEmail, sessionEpoch = 1L)

        val admin = Administration(
            administrationId = "admin_west",
            name = "إدارة غرب",
            managerName = "مدير قديم",
            contactInfo = "",
            isActive = true
        )
        assertTrue(repo.saveAdministration(admin, isNew = true).isSuccess)

        val updated = admin.copy(managerName = "مدير جديد", isActive = false)
        assertTrue(repo.saveAdministration(updated, isNew = false).isSuccess)

        val stored = repo.getAdministrations().first().single()
        assertEquals("مدير جديد", stored.managerName)
        assertFalse(stored.isActive)
    }

    @Test
    fun getAdministrations_displaysRoomCacheWhenOffline() = runBlocking {
        // Pre-insert into Room directly via DAO
        db.supervisionDao().insertAdministration(
            AdministrationEntity(
                administrationId = "admin_offline",
                name = "إدارة غير متصلة",
                managerName = "مدير أوفلاين",
                contactInfo = "123",
                isActive = true
            )
        )

        val list = repo.getAdministrations().first()
        assertEquals(1, list.size)
        assertEquals("إدارة غير متصلة", list[0].name)
    }

    @Test
    fun phase4_batch2_saveAndRefreshAdministrations_failClosedWithoutRemoteOrWhenServerRoleDemoted() = runBlocking {
        val adminUser = makeGeneralAdmin(uid = "uid_demoted", employeeId = "demoted01")
        saveUser(adminUser)
        currentSession = AuthenticatedAuthSession(uid = adminUser.uid, email = adminUser.internalEmail, sessionEpoch = 1L)

        // 1. Repository with missing AdministrationRemoteDataSource fails closed instead of writing locally
        val noRemoteRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = authSessionProvider
        )
        val newAdmin = Administration("admin_fail_closed", "إدارة مغلقة", "مدير", "", true)
        val missingRemoteSave = noRemoteRepo.saveAdministration(newAdmin, isNew = true)
        assertTrue(missingRemoteSave.isFailure)
        assertTrue(missingRemoteSave.exceptionOrNull() is SecurityException)
        assertTrue(noRemoteRepo.refreshAdministrations().exceptionOrNull() is SecurityException)
        assertTrue(db.supervisionDao().getAdministrations().first().isEmpty())

        // 2. Local Room says GENERAL_ADMIN, but server snapshot says SUPERVISOR -> fails closed
        remoteUsers["demoted01"] = remoteUsers["demoted01"]!!.copy(
            roleRaw = UserRole.SUPERVISOR.name,
            administrationId = "admin_east"
        )
        val serverDemotedSave = repo.saveAdministration(newAdmin, isNew = true)
        assertTrue(serverDemotedSave.isFailure)
        assertTrue(serverDemotedSave.exceptionOrNull() is SecurityException)
        assertFalse(remoteAdmins.containsKey("admin_fail_closed"))
        assertTrue(db.supervisionDao().getAdministrations().first().isEmpty())

        // 3. Unauthenticated session fails closed
        currentSession = null
        assertTrue(repo.refreshAdministrations().exceptionOrNull() is SecurityException)
    }
}
