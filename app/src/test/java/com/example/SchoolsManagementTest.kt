package com.example

import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.local.SchoolEntity
import com.example.data.local.UserEntity
import com.example.data.remote.RawSchoolDocument
import com.example.data.remote.SchoolFirestoreGateway
import com.example.data.remote.SchoolRemoteDataSource
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.School
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionSnapshot
import com.example.security.RemoteUserSnapshotData
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import com.google.firebase.Timestamp
import java.util.Date
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import androidx.room.Room
import com.example.presentation.admin.SchoolsViewModel
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.SaveSchoolUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase

@RunWith(RobolectricTestRunner::class)
class SchoolsManagementTest {

    private lateinit var db: AppDatabase
    private lateinit var userRepository: UserRepositoryImpl
    private lateinit var repository: SupervisionRepositoryImpl
    private var currentSession: AuthenticatedAuthSession? = null

    private val testAuthSessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession? = currentSession
        override fun getSessionSnapshot(): AuthSessionSnapshot {
            val session = currentSession
            return if (session != null) {
                AuthSessionSnapshot.Authenticated(session)
            } else {
                AuthSessionSnapshot.Blocked(com.example.domain.repository.AuthSessionReadBlockReason.UNAUTHENTICATED)
            }
        }
    }

    private val remoteUsers = mutableMapOf<String, RemoteUserSnapshotData>()
    private val remoteAdmins = mutableSetOf<String>()
    private val remoteSchools = linkedMapOf<String, RawSchoolDocument>()

    private val fakeSchoolGateway = object : SchoolFirestoreGateway {
        override suspend fun listSchools(administrationIdFilter: String?): List<RawSchoolDocument> {
            return remoteSchools.values.filter { administrationIdFilter == null || it.administrationId == administrationIdFilter }
        }
        override suspend fun getSchool(schoolId: String): RawSchoolDocument? = remoteSchools[schoolId]
        override suspend fun administrationExists(administrationId: String): Boolean = administrationId in remoteAdmins
        override suspend fun createSchool(schoolId: String, data: Map<String, Any>) {
            remoteSchools[schoolId] = RawSchoolDocument(
                documentId = schoolId,
                schoolId = data["schoolId"] as? String,
                name = data["name"] as? String,
                type = data["type"] as? String,
                administrationId = data["administrationId"] as? String,
                address = data["address"] as? String,
                latitude = (data["latitude"] as? Number)?.toDouble(),
                longitude = (data["longitude"] as? Number)?.toDouble(),
                isActive = data["isActive"] as? Boolean
            )
        }
        override suspend fun updateSchool(schoolId: String, data: Map<String, Any>) {
            val prev = remoteSchools[schoolId]
            remoteSchools[schoolId] = RawSchoolDocument(
                documentId = schoolId,
                schoolId = (data["schoolId"] as? String) ?: prev?.schoolId,
                name = (data["name"] as? String) ?: prev?.name,
                type = (data["type"] as? String) ?: prev?.type,
                administrationId = (data["administrationId"] as? String) ?: prev?.administrationId,
                address = (data["address"] as? String) ?: prev?.address,
                latitude = (data["latitude"] as? Number)?.toDouble() ?: prev?.latitude,
                longitude = (data["longitude"] as? Number)?.toDouble() ?: prev?.longitude,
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

        override suspend fun fetchUsers(requesterRole: UserRole, requesterAdministrationId: String): Result<List<User>> =
            Result.success(emptyList())
    }

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        userRepository = UserRepositoryImpl(db.userDao())
        val schoolRemote = SchoolRemoteDataSource(
            gateway = fakeSchoolGateway,
            authSessionProvider = testAuthSessionProvider,
            userRemoteDataSource = fakeUserRemote
        )
        repository = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = testAuthSessionProvider,
            schoolRemoteDataSource = schoolRemote
        )
    }

    private suspend fun seedVerifiedUser(user: User) {
        userRepository.saveVerifiedUser(
            com.example.domain.model.ServerVerifiedUser.fromServerVerification(
                user,
                com.example.domain.model.AuthVerificationState.ServerVerified(
                    user.uid, user.employeeId, user.internalEmail, 100L
                )
            )
        )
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
            rawCreatedAt = Timestamp(Date(1_780_000_000_000L))
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun testSchoolValidatorValidAndInvalid() {
        val validResult = SchoolValidator.validate(
            schoolId = "sch_101",
            name = "مدرسة النيل الثانوية",
            type = "SCHOOL",
            administrationId = "admin_cairo",
            address = "شارع التحرير، القاهرة",
            latitude = 30.0444,
            longitude = 31.2357
        )
        assertTrue(validResult is SchoolValidationResult.Valid)

        val invalidIdResult = SchoolValidator.validate(
            schoolId = "sch 101!",
            name = "مدرسة",
            type = "INVALID",
            administrationId = "admin_cairo",
            address = "",
            latitude = 100.0,
            longitude = 200.0
        )
        assertTrue(invalidIdResult is SchoolValidationResult.Invalid)
    }

    @Test
    fun testGeneralAdminCanSaveAndGetSchool() = runBlocking {
        // Insert admin entity in db
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_cairo", "إدارة القاهرة التعليمية", "أحمد مدير", "0123456789", true)
        )
        remoteAdmins.add("admin_cairo")

        // Setup General Admin session & user
        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        seedVerifiedUser(
            User(
                uid = "uid_admin",
                employeeId = "admin01",
                fullName = "مدير عام النظام",
                role = UserRole.GENERAL_ADMIN,
                administrationId = "ALL",
                specialization = null,
                phone = null,
                internalEmail = "emp.admin01@system.internal",
                isActive = true,
                isApproved = true,
                createdAt = System.currentTimeMillis()
            )
        )

        val school = School(
            schoolId = "sch_201",
            name = "مدرسة الأهرام الابتدائية",
            type = "SCHOOL",
            administrationId = "admin_cairo",
            address = "الجيزة",
            latitude = 30.0,
            longitude = 31.0,
            isActive = true
        )

        val saveResult = repository.saveSchool(school, isNew = true)
        assertTrue(saveResult.isSuccess)

        val schools = repository.getSchools("admin_cairo").first()
        assertEquals(1, schools.size)
        assertEquals("مدرسة الأهرام الابتدائية", schools[0].name)
    }

    @Test
    fun testAdministrationManagerCanOnlySaveSchoolInOwnAdmin() = runBlocking {
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_cairo", "إدارة القاهرة", "مدير", "", true)
        )
        db.supervisionDao().insertAdministration(
            AdministrationEntity("admin_giza", "إدارة الجيزة", "مدير", "", true)
        )
        remoteAdmins.addAll(listOf("admin_cairo", "admin_giza"))

        // Setup Manager of Cairo
        currentSession = AuthenticatedAuthSession("uid_mgr", "emp.mgr01@system.internal", 100L)
        seedVerifiedUser(
            User(
                uid = "uid_mgr",
                employeeId = "mgr01",
                fullName = "مدير إدارة القاهرة",
                role = UserRole.ADMINISTRATION_MANAGER,
                administrationId = "admin_cairo",
                specialization = null,
                phone = null,
                internalEmail = "emp.mgr01@system.internal",
                isActive = true,
                isApproved = true,
                createdAt = System.currentTimeMillis()
            )
        )

        // Can save school in admin_cairo
        val schoolCairo = School("sch_cairo_1", "مدرسة القاهرة", "SCHOOL", "admin_cairo", "Cairo", 30.0, 31.0, true)
        assertTrue(repository.saveSchool(schoolCairo, isNew = true).isSuccess)

        // Cannot save school in admin_giza
        val schoolGiza = School("sch_giza_1", "مدرسة الجيزة", "SCHOOL", "admin_giza", "Giza", 30.0, 31.0, true)
        val failResult = repository.saveSchool(schoolGiza, isNew = true)
        assertTrue(failResult.isFailure)
    }

    @Test
    fun phase4_batch2_saveAndRefreshSchools_failClosedAndRejectCrossAdminTransfer() = runBlocking {
        db.supervisionDao().insertAdministration(AdministrationEntity("admin_cairo", "القاهرة", "مدير", "", true))
        db.supervisionDao().insertAdministration(AdministrationEntity("admin_giza", "الجيزة", "مدير", "", true))
        remoteAdmins.addAll(listOf("admin_cairo", "admin_giza"))

        currentSession = AuthenticatedAuthSession("uid_mgr_fc", "emp.mgr02@system.internal", 100L)
        seedVerifiedUser(
            User(
                uid = "uid_mgr_fc",
                employeeId = "mgr02",
                fullName = "مدير مخزن محليًا",
                role = UserRole.ADMINISTRATION_MANAGER,
                administrationId = "admin_cairo",
                specialization = null,
                phone = null,
                internalEmail = "emp.mgr02@system.internal",
                isActive = true,
                isApproved = true,
                createdAt = System.currentTimeMillis()
            )
        )

        val school = School("sch_fc_1", "مدرسة 1", "SCHOOL", "admin_cairo", "Cairo", 30.0, 31.0, true)

        // 1. Missing SchoolRemoteDataSource fails closed
        val noRemoteRepo = SupervisionRepositoryImpl(db.supervisionDao(), userRepository, testAuthSessionProvider)
        assertTrue(noRemoteRepo.saveSchool(school, isNew = true).exceptionOrNull() is SecurityException)
        assertTrue(noRemoteRepo.refreshSchools("admin_cairo").exceptionOrNull() is SecurityException)

        // 2. Local Room caches manager, but server profile was demoted to SUPERVISOR -> fails closed
        remoteUsers["mgr02"] = remoteUsers["mgr02"]!!.copy(roleRaw = UserRole.SUPERVISOR.name)
        val demotedSave = repository.saveSchool(school, isNew = true)
        assertTrue(demotedSave.isFailure)
        assertTrue(demotedSave.exceptionOrNull() is SecurityException)
        assertFalse(remoteSchools.containsKey("sch_fc_1"))

        // 3. GENERAL_ADMIN can move existing school to another administration on update
        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        seedVerifiedUser(
            User("uid_admin", "admin01", "المدير العام", UserRole.GENERAL_ADMIN, "ALL", null, null, "emp.admin01@system.internal", true, true, 100L)
        )
        assertTrue(repository.saveSchool(school, isNew = true).isSuccess)
        val adminMove = repository.saveSchool(school.copy(administrationId = "admin_giza"), isNew = false)
        assertTrue(adminMove.isSuccess)
        assertEquals("admin_giza", fakeSchoolGateway.getSchool("sch_fc_1")?.administrationId)
        assertEquals("admin_giza", db.supervisionDao().getSchoolById("sch_fc_1")?.administrationId)

        // 4. ADMINISTRATION_MANAGER cannot transfer a school to another administration
        currentSession = AuthenticatedAuthSession("uid_mgr01", "emp.mgr01@system.internal", 100L)
        seedVerifiedUser(
            User("uid_mgr01", "mgr01", "مدير القاهرة", UserRole.ADMINISTRATION_MANAGER, "admin_cairo", null, null, "emp.mgr01@system.internal", true, true, 100L)
        )
        val schoolInCairo = School("sch_cairo_mgr", "مدرسة القاهرة", "SCHOOL", "admin_cairo", "Cairo", 30.0, 31.0, true)
        assertTrue(repository.saveSchool(schoolInCairo, isNew = true).isSuccess)
        val mgrTransferAttempt = repository.saveSchool(schoolInCairo.copy(administrationId = "admin_giza"), isNew = false)
        assertTrue(mgrTransferAttempt.isFailure)
        assertTrue(mgrTransferAttempt.exceptionOrNull() is SecurityException)

        // 5. SUPERVISOR cannot edit school
        currentSession = AuthenticatedAuthSession("uid_sup01", "emp.sup01@system.internal", 100L)
        seedVerifiedUser(
            User("uid_sup01", "sup01", "موجه 1", UserRole.SUPERVISOR, "admin_cairo", null, null, "emp.sup01@system.internal", true, true, 100L)
        )
        val supEditAttempt = repository.saveSchool(schoolInCairo.copy(name = "تعديل الموجه"), isNew = false)
        assertTrue(supEditAttempt.isFailure)
        assertTrue(supEditAttempt.exceptionOrNull() is SecurityException)
    }

    @Test
    fun testSchoolEditingWithoutTransferOrNullAdmin() = runBlocking {
        db.supervisionDao().insertAdministration(AdministrationEntity("admin_cairo", "القاهرة", "مدير", "", true))
        db.supervisionDao().insertAdministration(AdministrationEntity("admin_giza", "الجيزة", "مدير", "", true))
        remoteAdmins.addAll(listOf("admin_cairo", "admin_giza"))

        currentSession = AuthenticatedAuthSession("uid_admin", "emp.admin01@system.internal", 100L)
        seedVerifiedUser(
            User("uid_admin", "admin01", "المدير العام", UserRole.GENERAL_ADMIN, "ALL", null, null, "emp.admin01@system.internal", true, true, 100L)
        )

        // 1. Save initial school
        val school = School("sch_edit_1", "مدرسة الابتدائية", "SCHOOL", "admin_cairo", "شارع النيل", 30.04, 31.23, true)
        assertTrue(repository.saveSchool(school, isNew = true).isSuccess)

        // 2. Edit name, address, coordinates, active status without changing administration
        val updatedSchool = school.copy(name = "مدرسة النيل المطورة", address = "شارع التحرير", latitude = 30.05, longitude = 31.24, isActive = false)
        assertTrue(repository.saveSchool(updatedSchool, isNew = false).isSuccess)

        // Verify changes saved and administrationId unchanged
        val fetched = fakeSchoolGateway.getSchool("sch_edit_1")
        assertNotNull(fetched)
        assertEquals("مدرسة النيل المطورة", fetched?.name)
        assertEquals("شارع التحرير", fetched?.address)
        assertEquals(30.05, fetched?.latitude)
        assertEquals(31.24, fetched?.longitude)
        assertEquals(false, fetched?.isActive)
        assertEquals("admin_cairo", fetched?.administrationId)

        // 3. Edit institute record
        val institute = School("inst_1", "معهد الأزهر", "INSTITUTE", "admin_cairo", "الأزهر", 30.0, 31.0, true)
        assertTrue(repository.saveSchool(institute, isNew = true).isSuccess)
        val updatedInstitute = institute.copy(name = "معهد الأزهر النموذجي")
        assertTrue(repository.saveSchool(updatedInstitute, isNew = false).isSuccess)
        assertEquals("معهد الأزهر النموذجي", fakeSchoolGateway.getSchool("inst_1")?.name)

        // 3b. Edit with different casing in administrationId preserves original administration
        val updatedCasing = school.copy(name = "مدرسة باختلاف حالة الأحرف", administrationId = "ADMIN_CAIRO")
        assertTrue(repository.saveSchool(updatedCasing, isNew = false).isSuccess)
        assertEquals("admin_cairo", fakeSchoolGateway.getSchool("sch_edit_1")?.administrationId)
        assertEquals("مدرسة باختلاف حالة الأحرف", fakeSchoolGateway.getSchool("sch_edit_1")?.name)

        // 4. GENERAL_ADMIN can transfer school to another administration
        val transferResult = repository.saveSchool(school.copy(name = "مدرسة النيل المنقولة", administrationId = "admin_giza"), isNew = false)
        assertTrue(transferResult.isSuccess)
        assertEquals("admin_giza", fakeSchoolGateway.getSchool("sch_edit_1")?.administrationId)
        assertEquals("مدرسة النيل المنقولة", fakeSchoolGateway.getSchool("sch_edit_1")?.name)
        assertEquals("admin_giza", db.supervisionDao().getSchoolById("sch_edit_1")?.administrationId)

        // 5. Legacy school with empty administrationId is rejected with IllegalArgumentException
        fakeSchoolGateway.createSchool("sch_legacy_empty", mapOf(
            "schoolId" to "sch_legacy_empty",
            "name" to "مدرسة قديمة",
            "type" to "SCHOOL",
            "administrationId" to "",
            "address" to "عنوان",
            "latitude" to 30.0,
            "longitude" to 31.0,
            "isActive" to true
        ))
        val legacyEditAttempt = repository.saveSchool(
            School("sch_legacy_empty", "مدرسة قديمة معدلة", "SCHOOL", "admin_cairo", "عنوان", 30.0, 31.0, true),
            isNew = false
        )
        assertTrue(legacyEditAttempt.isFailure)
        assertTrue(legacyEditAttempt.exceptionOrNull() is IllegalArgumentException)
        assertTrue(legacyEditAttempt.exceptionOrNull()?.message?.contains("مفقودة أو فارغة") == true)

        // 6. UI ViewModel role-based administration change permission
        val vmGeneralAdmin = SchoolsViewModel(
            getSchoolsUseCase = GetSchoolsUseCase(repository),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(repository),
            saveSchoolUseCase = SaveSchoolUseCase(repository),
            getAdministrationsUseCase = GetAdministrationsUseCase(repository),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(repository),
            initialAdministrationFilter = null
        )
        assertTrue(vmGeneralAdmin.uiState.value.canChangeAdministration)

        val vmManager = SchoolsViewModel(
            getSchoolsUseCase = GetSchoolsUseCase(repository),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(repository),
            saveSchoolUseCase = SaveSchoolUseCase(repository),
            getAdministrationsUseCase = GetAdministrationsUseCase(repository),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(repository),
            initialAdministrationFilter = "admin_cairo"
        )
        assertFalse(vmManager.uiState.value.canChangeAdministration)
    }
}
