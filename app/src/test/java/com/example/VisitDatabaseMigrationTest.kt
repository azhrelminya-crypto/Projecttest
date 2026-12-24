package com.example

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.remote.VisitFirestoreMapper
import com.example.data.remote.VisitMappingResult
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.SaveVisitFailureReason
import com.example.domain.repository.SaveVisitResult
import com.example.security.VisitValidationError
import com.example.security.VisitValidationResult
import com.example.security.VisitValidator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisitDatabaseMigrationTest {

    private lateinit var context: Context
    private val dbName = "test_supervision_migration.db"
    private var migratedDb: AppDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(dbName)
    }

    @After
    fun tearDown() {
        migratedDb?.close()
        context.deleteDatabase(dbName)
    }

    private fun createV1DatabaseWithLegacyVisits() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `users` (
                            `employeeId` TEXT NOT NULL,
                            `uid` TEXT NOT NULL,
                            `fullName` TEXT NOT NULL,
                            `role` TEXT NOT NULL,
                            `administrationId` TEXT NOT NULL,
                            `specialization` TEXT,
                            `phone` TEXT,
                            `internalEmail` TEXT NOT NULL,
                            `isActive` INTEGER NOT NULL,
                            `isApproved` INTEGER NOT NULL,
                            `createdAt` INTEGER NOT NULL,
                            PRIMARY KEY(`employeeId`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `administrations` (
                            `administrationId` TEXT NOT NULL,
                            `name` TEXT NOT NULL,
                            `managerName` TEXT NOT NULL,
                            `contactInfo` TEXT NOT NULL,
                            `isActive` INTEGER NOT NULL,
                            PRIMARY KEY(`administrationId`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `schools` (
                            `schoolId` TEXT NOT NULL,
                            `name` TEXT NOT NULL,
                            `type` TEXT NOT NULL,
                            `administrationId` TEXT NOT NULL,
                            `address` TEXT NOT NULL,
                            `latitude` REAL NOT NULL,
                            `longitude` REAL NOT NULL,
                            `isActive` INTEGER NOT NULL,
                            PRIMARY KEY(`schoolId`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `monthly_plans` (
                            `planId` TEXT NOT NULL,
                            `month` INTEGER NOT NULL,
                            `year` INTEGER NOT NULL,
                            `administrationId` TEXT NOT NULL,
                            `supervisorId` TEXT NOT NULL,
                            `status` TEXT NOT NULL,
                            `version` INTEGER NOT NULL,
                            `adminNotes` TEXT,
                            PRIMARY KEY(`planId`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `plan_assignments` (
                            `assignmentId` TEXT NOT NULL,
                            `planId` TEXT NOT NULL,
                            `schoolId` TEXT NOT NULL,
                            `targetDate` INTEGER NOT NULL,
                            `status` TEXT NOT NULL,
                            PRIMARY KEY(`assignmentId`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `visits` (
                            `visitId` TEXT NOT NULL,
                            `employeeId` TEXT NOT NULL,
                            `supervisorName` TEXT NOT NULL,
                            `administrationId` TEXT NOT NULL,
                            `schoolId` TEXT NOT NULL,
                            `schoolName` TEXT NOT NULL,
                            `planId` TEXT NOT NULL,
                            `visitDate` INTEGER NOT NULL,
                            `latitude` REAL NOT NULL,
                            `longitude` REAL NOT NULL,
                            `gpsAccuracyMeters` REAL NOT NULL,
                            `googleMapsUrl` TEXT NOT NULL,
                            `notes` TEXT NOT NULL,
                            `syncStatus` TEXT NOT NULL,
                            PRIMARY KEY(`visitId`)
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS `sync_queue` (
                            `queueId` TEXT NOT NULL,
                            `operationType` TEXT NOT NULL,
                            `entityType` TEXT NOT NULL,
                            `payloadJson` TEXT NOT NULL,
                            `retryCount` INTEGER NOT NULL,
                            `createdAt` INTEGER NOT NULL,
                            PRIMARY KEY(`queueId`)
                        )
                        """.trimIndent()
                    )

                    db.execSQL(
                        """
                        INSERT INTO `visits` (
                            visitId, employeeId, supervisorName, administrationId, schoolId, schoolName,
                            planId, visitDate, latitude, longitude, gpsAccuracyMeters, googleMapsUrl, notes, syncStatus
                        ) VALUES (
                            'legacy_v1_pending', 'supa001', 'موجه قديم', 'admin_a', 'school_a1', 'مدرسة النيل الابتدائية',
                            'plan_a1', 1770000000000, 30.0444, 31.2357, 12.5, 'https://maps.google.com/?q=30.0444,31.2357',
                            'زيارة قديمة محفوظة قبل الترقية', 'PENDING'
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `visits` (
                            visitId, employeeId, supervisorName, administrationId, schoolId, schoolName,
                            planId, visitDate, latitude, longitude, gpsAccuracyMeters, googleMapsUrl, notes, syncStatus
                        ) VALUES (
                            'legacy_v1_local', 'supa002', 'موجه محلي سابق', 'admin_b', 'school_b2', 'معهد السلام',
                            'plan_b1', 1769000000000, 28.1099, 30.7503, 9.0, 'https://maps.google.com/?q=28.1099,30.7503',
                            'زيارة محلية سابقة', 'LOCAL_ONLY'
                        )
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            helper.writableDatabase.use { db ->
                assertEquals(1, db.version)
            }
        }
    }

    @Test
    fun migration1To2_preservesAllOriginalColumnsOfLegacyVisitsWithoutDummyValuesAndBlocksOverwriteOrSync() = runBlocking {
        createV1DatabaseWithLegacyVisits()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()
        migratedDb = db

        val now = 1_780_000_000_000L
        val currentUser = User(
            uid = "uid_sup_a_001",
            employeeId = "supa001",
            fullName = "موجه أول",
            role = UserRole.SUPERVISOR,
            administrationId = "admin_a",
            specialization = null,
            phone = null,
            internalEmail = "emp.supa001@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = now - 86_400_000L
        )
        val serverProof = AuthVerificationState.ServerVerified(
            uid = currentUser.uid,
            employeeId = currentUser.employeeId,
            internalEmail = currentUser.internalEmail,
            sessionEpoch = 1L
        )
        val userRepository = UserRepositoryImpl(db.userDao())
        userRepository.saveVerifiedUser(ServerVerifiedUser.fromServerVerification(currentUser, serverProof))

        val sessionProvider = object : AuthSessionProvider {
            override fun getCurrentSession() = AuthenticatedAuthSession(
                uid = currentUser.uid,
                email = currentUser.internalEmail,
                sessionEpoch = 1L
            )
        }
        val repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepository,
            authSessionProvider = sessionProvider
        )
        val migratedVisits = repo.getVisits().first()

        // 1. All legacy records are preserved without deletion or alteration
        assertEquals(2, migratedVisits.size)
        val legacyPending = migratedVisits.first { it.visitId == "legacy_v1_pending" }
        val legacyLocal = migratedVisits.first { it.visitId == "legacy_v1_local" }

        // Verify ALL 14 original columns of first legacy record
        assertEquals("legacy_v1_pending", legacyPending.visitId)
        assertEquals("supa001", legacyPending.employeeId)
        assertEquals("موجه قديم", legacyPending.supervisorName)
        assertEquals("admin_a", legacyPending.administrationId)
        assertEquals("school_a1", legacyPending.schoolId)
        assertEquals("مدرسة النيل الابتدائية", legacyPending.schoolName)
        assertEquals("plan_a1", legacyPending.planId)
        assertEquals(1_770_000_000_000L, legacyPending.visitDate)
        assertEquals(30.0444, legacyPending.latitude, 0.00001)
        assertEquals(31.2357, legacyPending.longitude, 0.00001)
        assertEquals(12.5f, legacyPending.gpsAccuracyMeters, 0.0001f)
        assertEquals("https://maps.google.com/?q=30.0444,31.2357", legacyPending.googleMapsUrl)
        assertEquals("زيارة قديمة محفوظة قبل الترقية", legacyPending.notes)
        assertEquals(VisitSyncStatus.PENDING, legacyPending.syncStatus)

        // Verify ALL 14 original columns of second legacy record
        assertEquals("legacy_v1_local", legacyLocal.visitId)
        assertEquals("supa002", legacyLocal.employeeId)
        assertEquals("موجه محلي سابق", legacyLocal.supervisorName)
        assertEquals("admin_b", legacyLocal.administrationId)
        assertEquals("school_b2", legacyLocal.schoolId)
        assertEquals("معهد السلام", legacyLocal.schoolName)
        assertEquals("plan_b1", legacyLocal.planId)
        assertEquals(1_769_000_000_000L, legacyLocal.visitDate)
        assertEquals(28.1099, legacyLocal.latitude, 0.00001)
        assertEquals(30.7503, legacyLocal.longitude, 0.00001)
        assertEquals(9.0f, legacyLocal.gpsAccuracyMeters, 0.0001f)
        assertEquals("https://maps.google.com/?q=28.1099,30.7503", legacyLocal.googleMapsUrl)
        assertEquals("زيارة محلية سابقة", legacyLocal.notes)
        assertEquals(VisitSyncStatus.LOCAL_ONLY, legacyLocal.syncStatus)

        // 2. All 5 new columns remain NULL on both legacy rows (no fake/dummy values invented)
        listOf(legacyPending, legacyLocal).forEach { legacy ->
            assertNull(legacy.uid)
            assertNull(legacy.assignmentId)
            assertNull(legacy.status)
            assertNull(legacy.isExempted)
            assertNull(legacy.createdAt)
            assertFalse(legacy.hasCompleteFirestoreFields)
        }

        // 3. Legacy records cannot be synced even with server-verified AuthOutcome and valid assignmentStatus
        val serverAuth = AuthOutcome.Success(user = currentUser, verificationState = serverProof)
        val syncValidation = VisitValidator.validateForSync(
            visit = legacyPending,
            authOutcome = serverAuth,
            currentAuthSession = sessionProvider.getCurrentSession(),
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(syncValidation is VisitValidationResult.Invalid)
        assertEquals(
            listOf(VisitValidationError.INCOMPLETE_LEGACY_RECORD),
            (syncValidation as VisitValidationResult.Invalid).errors
        )

        val mapperResult = VisitFirestoreMapper.toFirestorePayload(
            visit = legacyPending,
            authOutcome = serverAuth,
            authSessionProvider = sessionProvider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(mapperResult is VisitMappingResult.Rejected)
        assertEquals(
            listOf(VisitValidationError.INCOMPLETE_LEGACY_RECORD),
            (mapperResult as VisitMappingResult.Rejected).errors
        )

        // 4. Attempting to overwrite a legacy record via saveVisit is REJECTED and legacy row stays intact
        val attemptedOverwrite = Visit.createNew(
            visitId = "legacy_v1_pending",
            uid = "uid_sup_a_001",
            employeeId = "supa001",
            supervisorName = "موجه أول",
            administrationId = "admin_a",
            schoolId = "school_a1",
            schoolName = "مدرسة النيل الابتدائية",
            planId = "plan_a1",
            assignmentId = "assign_a1",
            visitDate = now - 1000L,
            latitude = 30.0444,
            longitude = 31.2357,
            gpsAccuracyMeters = 7.0f,
            googleMapsUrl = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
            notes = "محاولة استبدال سجل قديم",
            isExempted = false,
            createdAt = now - 500L,
            syncStatus = VisitSyncStatus.PENDING
        )
        val overwriteResult = repo.saveVisit(attemptedOverwrite)
        assertTrue(overwriteResult is SaveVisitResult.Rejected)
        assertEquals(
            SaveVisitFailureReason.EXISTING_VISIT_IDENTITY_CONFLICT,
            (overwriteResult as SaveVisitResult.Rejected).reason
        )

        val daoThrewConstraint = try {
            db.supervisionDao().insertVisit(db.supervisionDao().getVisitById("legacy_v1_pending")!!.copy(notes = "tampered"))
            false
        } catch (_: SQLiteConstraintException) {
            true
        }
        assertTrue(daoThrewConstraint)

        val preservedLegacy = db.supervisionDao().getVisitById("legacy_v1_pending")!!
        assertNull(preservedLegacy.uid)
        assertEquals("زيارة قديمة محفوظة قبل الترقية", preservedLegacy.notes)

        // 5. New complete v2 visit saves and loads cleanly alongside preserved legacy visits
        val newVisit = attemptedOverwrite.copy(
            visitId = "new_v2_visit",
            notes = "زيارة جديدة مكتملة الحقول"
        )
        val saveResult = repo.saveVisit(newVisit)
        assertTrue(saveResult is SaveVisitResult.Success)

        val allAfterSave = repo.getVisits().first()
        assertEquals(3, allAfterSave.size)
        val loadedNew = db.supervisionDao().getVisitById("new_v2_visit")
        assertNotNull(loadedNew)
        assertEquals("uid_sup_a_001", loadedNew!!.uid)
        assertEquals("assign_a1", loadedNew.assignmentId)
        assertEquals(VisitStatus.SUBMITTED, loadedNew.status)
        assertEquals(false, loadedNew.isExempted)
        assertEquals(now - 500L, loadedNew.createdAt)
    }

    @Test
    fun migration3To4_createsVisitApprovalsTableAndPreservesAllExistingVisitsAndAssignments() = runBlocking {
        createV1DatabaseWithLegacyVisits()

        // First open at v3 via v1->v2->v3, insert complete v3 visit + assignment
        val v3Db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build()
        v3Db.close()

        // Actually create a clean v3 DB directly with existing complete visit & assignment
        context.deleteDatabase(dbName)
        val configV3 = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE IF NOT EXISTS `users` (`employeeId` TEXT NOT NULL, `uid` TEXT NOT NULL, `fullName` TEXT NOT NULL, `role` TEXT NOT NULL, `administrationId` TEXT NOT NULL, `specialization` TEXT, `phone` TEXT, `internalEmail` TEXT NOT NULL, `isActive` INTEGER NOT NULL, `isApproved` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`employeeId`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `administrations` (`administrationId` TEXT NOT NULL, `name` TEXT NOT NULL, `managerName` TEXT NOT NULL, `contactInfo` TEXT NOT NULL, `isActive` INTEGER NOT NULL, PRIMARY KEY(`administrationId`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `schools` (`schoolId` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `administrationId` TEXT NOT NULL, `address` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `isActive` INTEGER NOT NULL, PRIMARY KEY(`schoolId`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `monthly_plans` (`planId` TEXT NOT NULL, `month` INTEGER NOT NULL, `year` INTEGER NOT NULL, `administrationId` TEXT NOT NULL, `supervisorId` TEXT NOT NULL, `status` TEXT NOT NULL, `version` INTEGER NOT NULL, `adminNotes` TEXT, `createdBy` TEXT, `createdAt` INTEGER, `updatedAt` INTEGER, PRIMARY KEY(`planId`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `plan_assignments` (`assignmentId` TEXT NOT NULL, `planId` TEXT NOT NULL, `administrationId` TEXT, `supervisorId` TEXT, `schoolId` TEXT NOT NULL, `targetDate` INTEGER NOT NULL, `status` TEXT NOT NULL, `version` INTEGER, `completedVisitId` TEXT, `updatedAt` INTEGER, PRIMARY KEY(`assignmentId`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `plan_history` (`historyId` TEXT NOT NULL, `planId` TEXT NOT NULL, `administrationId` TEXT NOT NULL, `action` TEXT NOT NULL, `performedBy` TEXT NOT NULL, `details` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`historyId`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `visits` (`visitId` TEXT NOT NULL, `uid` TEXT, `employeeId` TEXT NOT NULL, `supervisorName` TEXT NOT NULL, `administrationId` TEXT NOT NULL, `schoolId` TEXT NOT NULL, `schoolName` TEXT NOT NULL, `planId` TEXT NOT NULL, `assignmentId` TEXT, `visitDate` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `gpsAccuracyMeters` REAL NOT NULL, `googleMapsUrl` TEXT NOT NULL, `notes` TEXT NOT NULL, `status` TEXT, `isExempted` INTEGER, `createdAt` INTEGER, `syncStatus` TEXT NOT NULL, PRIMARY KEY(`visitId`))")
                    db.execSQL("CREATE TABLE IF NOT EXISTS `sync_queue` (`queueId` TEXT NOT NULL, `operationType` TEXT NOT NULL, `entityType` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `retryCount` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`queueId`))")

                    db.execSQL("INSERT INTO `plan_assignments` VALUES ('assign_v3_keep', 'plan_a1', 'admin_a', 'supa001', 'school_a1', 1778000000000, 'UPCOMING', 1, NULL, 1778000000000)")
                    db.execSQL(
                        """
                        INSERT INTO `visits` VALUES (
                            'visit_v3_existing', 'uid_sup_a', 'supa001', 'موجه حالي', 'admin_a',
                            'school_a1', 'مدرسة النيل', 'plan_a1', 'assign_v3_keep',
                            1778000100000, 30.0444, 31.2357, 8.0, 'https://maps.google.com/?q=30.0444,31.2357',
                            'زيارة مسجلة قبل الترقية إلى 4', 'SUBMITTED', 0, 1778000100000, 'PENDING'
                        )
                        """.trimIndent()
                    )
                }
                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        FrameworkSQLiteOpenHelperFactory().create(configV3).use { helper ->
            helper.writableDatabase.use { assertEquals(3, it.version) }
        }

        val v4Db = Room.databaseBuilder(context, AppDatabase::class.java, dbName)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
            .allowMainThreadQueries()
            .build()
        migratedDb = v4Db

        assertEquals(4, v4Db.openHelper.readableDatabase.version)
        v4Db.openHelper.readableDatabase.query("SELECT name FROM sqlite_master WHERE type='table' AND name='visit_approvals'").use { cursor ->
            assertTrue("visit_approvals table must exist after MIGRATION_3_4", cursor.moveToFirst())
        }

        // Existing visit and assignment IDs and fields are completely preserved
        val existingVisit = v4Db.supervisionDao().getVisitById("visit_v3_existing")
        assertNotNull(existingVisit)
        assertEquals("assign_v3_keep", existingVisit!!.assignmentId)
        assertEquals("زيارة مسجلة قبل الترقية إلى 4", existingVisit.notes)
        assertEquals(VisitSyncStatus.PENDING, existingVisit.syncStatus)

        val existingAssignment = v4Db.planAssignmentDao().getAssignmentById("assign_v3_keep")
        assertNotNull(existingAssignment)
        assertEquals("UPCOMING", existingAssignment!!.status)

        // Post-migration active visit detection must immediately recognize visit_v3_existing and block duplicates
        val activeForAssignment = v4Db.supervisionDao().getActiveVisitForAssignment("assign_v3_keep")
        assertNotNull(activeForAssignment)
        assertEquals("visit_v3_existing", activeForAssignment!!.visitId)
    }
}
