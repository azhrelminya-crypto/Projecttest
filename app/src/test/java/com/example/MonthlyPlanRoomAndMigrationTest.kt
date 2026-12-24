package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AppDatabase
import com.example.data.local.MonthlyPlanEntity
import com.example.data.local.PlanAssignmentEntity
import com.example.data.local.PlanHistoryEntity
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.PlanHistory
import com.example.domain.repository.AuthSessionProvider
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
class MonthlyPlanRoomAndMigrationTest {

    private lateinit var context: Context
    private val migrationDbName = "test_monthly_plan_migration_v2_v3.db"
    private var fileDb: AppDatabase? = null
    private var memoryDb: AppDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteDatabase(migrationDbName)
        memoryDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
    }

    @After
    fun tearDown() {
        fileDb?.close()
        memoryDb?.close()
        context.deleteDatabase(migrationDbName)
    }

    private fun createV2DatabaseWithExistingData() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(migrationDbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(2) {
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
                            `uid` TEXT,
                            `employeeId` TEXT NOT NULL,
                            `supervisorName` TEXT NOT NULL,
                            `administrationId` TEXT NOT NULL,
                            `schoolId` TEXT NOT NULL,
                            `schoolName` TEXT NOT NULL,
                            `planId` TEXT NOT NULL,
                            `assignmentId` TEXT,
                            `visitDate` INTEGER NOT NULL,
                            `latitude` REAL NOT NULL,
                            `longitude` REAL NOT NULL,
                            `gpsAccuracyMeters` REAL NOT NULL,
                            `googleMapsUrl` TEXT NOT NULL,
                            `notes` TEXT NOT NULL,
                            `status` TEXT,
                            `isExempted` INTEGER,
                            `createdAt` INTEGER,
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
                        INSERT INTO `users` (
                            employeeId, uid, fullName, role, administrationId, specialization, phone,
                            internalEmail, isActive, isApproved, createdAt
                        ) VALUES (
                            'sup101', 'uid_sup101', 'أحمد الموجه', 'SUPERVISOR', 'admin_east', 'رياضيات', '0100000101',
                            'emp.sup101@system.internal', 1, 1, 1770000000000
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `administrations` (
                            administrationId, name, managerName, contactInfo, isActive
                        ) VALUES (
                            'admin_east', 'إدارة شرق التعليمية', 'أ. محمود مدير', '02-1111222', 1
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `schools` (
                            schoolId, name, type, administrationId, address, latitude, longitude, isActive
                        ) VALUES (
                            'school_east_1', 'مدرسة الفاروق', 'SCHOOL', 'admin_east', 'شارع النصر', 30.05, 31.24, 1
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `monthly_plans` (
                            planId, month, year, administrationId, supervisorId, status, version, adminNotes
                        ) VALUES (
                            'plan_v2_legacy', 5, 2026, 'admin_east', 'sup101', 'APPROVED', 2, 'ملاحظة قديمة'
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `plan_assignments` (
                            assignmentId, planId, schoolId, targetDate, status
                        ) VALUES (
                            'assign_v2_legacy', 'plan_v2_legacy', 'school_east_1', 1778000000000, 'UPCOMING'
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `visits` (
                            visitId, uid, employeeId, supervisorName, administrationId, schoolId, schoolName,
                            planId, assignmentId, visitDate, latitude, longitude, gpsAccuracyMeters, googleMapsUrl,
                            notes, status, isExempted, createdAt, syncStatus
                        ) VALUES (
                            'visit_v2_complete', 'uid_sup101', 'sup101', 'أحمد الموجه', 'admin_east', 'school_east_1', 'مدرسة الفاروق',
                            'plan_v2_legacy', 'assign_v2_legacy', 1778000100000, 30.05, 31.24, 6.0,
                            'https://maps.google.com/?q=30.05,31.24', 'زيارة مكتملة قبل الترقية', 'SUBMITTED', 0, 1778000105000, 'SYNCED'
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `visits` (
                            visitId, uid, employeeId, supervisorName, administrationId, schoolId, schoolName,
                            planId, assignmentId, visitDate, latitude, longitude, gpsAccuracyMeters, googleMapsUrl,
                            notes, status, isExempted, createdAt, syncStatus
                        ) VALUES (
                            'visit_v2_legacy_nulls', NULL, 'sup101', 'أحمد الموجه', 'admin_east', 'school_east_1', 'مدرسة الفاروق',
                            'plan_v2_legacy', NULL, 1770000000000, 30.05, 31.24, 11.0,
                            'https://maps.google.com/?q=30.05,31.24', 'زيارة موروثة من v1', NULL, NULL, NULL, 'PENDING'
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO `sync_queue` (
                            queueId, operationType, entityType, payloadJson, retryCount, createdAt
                        ) VALUES (
                            'queue_v2_1', 'UPSERT', 'VISIT', '{"visitId":"visit_v2_complete"}', 0, 1778000200000
                        )
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()

        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            helper.writableDatabase.use { db ->
                assertEquals(2, db.version)
            }
        }
    }

    @Test
    fun migration2To3_succeedsAndPreservesAllExistingDataWithoutFabricatingNullColumns() = runBlocking {
        createV2DatabaseWithExistingData()

        val db = Room.databaseBuilder(context, AppDatabase::class.java, migrationDbName)
            .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        fileDb = db

        val sqliteDb = db.openHelper.readableDatabase
        assertEquals(4, sqliteDb.version)

        sqliteDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='plan_history'").use { cursor ->
            assertTrue("plan_history table must exist after MIGRATION_2_3", cursor.moveToFirst())
        }

        // Existing user, administration, school, sync_queue preserved
        val user = db.userDao().getUser("sup101")
        assertNotNull(user)
        assertEquals("أحمد الموجه", user!!.fullName)
        assertEquals("admin_east", user.administrationId)

        val admin = db.supervisionDao().getAdministrationById("admin_east")
        assertNotNull(admin)
        assertEquals("إدارة شرق التعليمية", admin!!.name)

        val school = db.supervisionDao().getSchoolById("school_east_1")
        assertNotNull(school)
        assertEquals("مدرسة الفاروق", school!!.name)

        val syncQueue = db.supervisionDao().getSyncQueue()
        assertEquals(1, syncQueue.size)
        assertEquals("queue_v2_1", syncQueue.first().queueId)

        // Existing v2 visits (both complete and v1-legacy-with-nulls) preserved intact
        val visits = db.supervisionDao().getAllVisits().first()
        assertEquals(2, visits.size)
        val completeVisit = db.supervisionDao().getVisitById("visit_v2_complete")
        assertNotNull(completeVisit)
        assertEquals("uid_sup101", completeVisit!!.uid)
        assertEquals("assign_v2_legacy", completeVisit.assignmentId)
        assertEquals("SUBMITTED", completeVisit.status)
        assertEquals(false, completeVisit.isExempted)
        assertEquals(1778000105000L, completeVisit.createdAt)

        val legacyVisit = db.supervisionDao().getVisitById("visit_v2_legacy_nulls")
        assertNotNull(legacyVisit)
        assertNull(legacyVisit!!.uid)
        assertNull(legacyVisit.assignmentId)
        assertNull(legacyVisit.status)
        assertNull(legacyVisit.isExempted)
        assertNull(legacyVisit.createdAt)

        // Existing monthly_plans preserved with NULL new columns (no dummy values)
        val legacyPlan = db.monthlyPlanDao().getMonthlyPlanById("plan_v2_legacy")
        assertNotNull(legacyPlan)
        assertEquals(5, legacyPlan!!.month)
        assertEquals(2026, legacyPlan.year)
        assertEquals("admin_east", legacyPlan.administrationId)
        assertEquals("sup101", legacyPlan.supervisorId)
        assertEquals("APPROVED", legacyPlan.status)
        assertEquals(2, legacyPlan.version)
        assertEquals("ملاحظة قديمة", legacyPlan.adminNotes)
        assertNull(legacyPlan.createdBy)
        assertNull(legacyPlan.createdAt)
        assertNull(legacyPlan.updatedAt)

        val repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = UserRepositoryImpl(db.userDao()),
            authSessionProvider = object : AuthSessionProvider {
                override fun getCurrentSession() = null
            }
        )
        val mappedPlans = repo.getMonthlyPlans("admin_east").first()
        assertEquals(1, mappedPlans.size)
        assertFalse(mappedPlans.first().hasCompleteFirestoreFields)

        // Existing plan_assignments preserved with NULL new columns (no dummy values)
        val legacyAssignment = db.planAssignmentDao().getAssignmentById("assign_v2_legacy")
        assertNotNull(legacyAssignment)
        assertEquals("plan_v2_legacy", legacyAssignment!!.planId)
        assertEquals("school_east_1", legacyAssignment.schoolId)
        assertEquals(1778000000000L, legacyAssignment.targetDate)
        assertEquals("UPCOMING", legacyAssignment.status)
        assertNull(legacyAssignment.administrationId)
        assertNull(legacyAssignment.supervisorId)
        assertNull(legacyAssignment.version)
        assertNull(legacyAssignment.completedVisitId)
        assertNull(legacyAssignment.updatedAt)

        // PlanHistory table works immediately after migration
        val newHistory = PlanHistoryEntity(
            historyId = "hist_after_migration",
            planId = "plan_v2_legacy",
            administrationId = "admin_east",
            action = "APPROVED",
            performedBy = "mgr_east",
            details = "اعتماد الخطة بعد الترقية",
            createdAt = 1778000300000L
        )
        db.planHistoryDao().insertPlanHistory(newHistory)
        val historyList = db.planHistoryDao().getHistoryByPlan("plan_v2_legacy").first()
        assertEquals(1, historyList.size)
        assertEquals(newHistory, historyList.first())
    }

    @Test
    fun insertAndRead_monthlyPlan_planAssignment_and_planHistory_preservesAllFieldsAndStatuses() = runBlocking {
        val db = memoryDb!!

        val plan = MonthlyPlanEntity(
            planId = "plan_2026_06_sup1",
            month = 6,
            year = 2026,
            administrationId = "admin_a",
            supervisorId = "sup_a1",
            status = MonthlyPlanStatus.PENDING_APPROVAL,
            version = 1,
            adminNotes = "بانتظار مراجعة المدير",
            createdBy = "mgr_a",
            createdAt = 1780000000000L,
            updatedAt = 1780000005000L
        )
        db.monthlyPlanDao().insertMonthlyPlan(plan)

        val assignment = PlanAssignmentEntity(
            assignmentId = "assign_1",
            planId = plan.planId,
            administrationId = "admin_a",
            supervisorId = "sup_a1",
            schoolId = "school_1",
            targetDate = 1780500000000L,
            status = PlanAssignmentStatus.COMPLETED,
            version = 2,
            completedVisitId = "visit_99",
            updatedAt = 1780501000000L
        )
        db.planAssignmentDao().insertAssignment(assignment)

        val history = PlanHistoryEntity(
            historyId = "hist_1",
            planId = plan.planId,
            administrationId = "admin_a",
            action = "SUBMITTED_FOR_APPROVAL",
            performedBy = "mgr_a",
            details = "إرسال الخطة للاعتماد",
            createdAt = 1780000005000L
        )
        db.planHistoryDao().insertPlanHistory(history)

        val loadedPlan = db.monthlyPlanDao().getMonthlyPlanById(plan.planId)
        assertEquals(plan, loadedPlan)
        assertEquals(plan, db.monthlyPlanDao().observeMonthlyPlanById(plan.planId).first())

        val loadedAssignment = db.planAssignmentDao().getAssignmentById(assignment.assignmentId)
        assertEquals(assignment, loadedAssignment)

        val loadedHistory = db.planHistoryDao().getHistoryByPlan(plan.planId).first()
        assertEquals(listOf(history), loadedHistory)

        // Domain models & status constants alignment check
        assertEquals(
            setOf("DRAFT", "PENDING_APPROVAL", "APPROVED", "IN_PROGRESS", "COMPLETED", "OVERDUE", "CANCELLED"),
            MonthlyPlanStatus.ALL
        )
        assertEquals(
            setOf("UPCOMING", "DUE_TODAY", "OVERDUE", "COMPLETED", "EXEMPTED"),
            PlanAssignmentStatus.ALL
        )

        val domainPlan = MonthlyPlan(
            planId = loadedPlan!!.planId,
            month = loadedPlan.month,
            year = loadedPlan.year,
            administrationId = loadedPlan.administrationId,
            supervisorId = loadedPlan.supervisorId,
            status = loadedPlan.status,
            version = loadedPlan.version,
            adminNotes = loadedPlan.adminNotes,
            createdBy = loadedPlan.createdBy,
            createdAt = loadedPlan.createdAt,
            updatedAt = loadedPlan.updatedAt
        )
        assertTrue(domainPlan.hasCompleteFirestoreFields)

        val domainAssignment = PlanAssignment(
            assignmentId = loadedAssignment!!.assignmentId,
            planId = loadedAssignment.planId,
            administrationId = loadedAssignment.administrationId,
            supervisorId = loadedAssignment.supervisorId,
            schoolId = loadedAssignment.schoolId,
            targetDate = loadedAssignment.targetDate,
            status = loadedAssignment.status,
            version = loadedAssignment.version,
            completedVisitId = loadedAssignment.completedVisitId,
            updatedAt = loadedAssignment.updatedAt
        )
        assertTrue(domainAssignment.hasCompleteFirestoreFields)

        val domainHistory = PlanHistory(
            historyId = history.historyId,
            planId = history.planId,
            administrationId = history.administrationId,
            action = history.action,
            performedBy = history.performedBy,
            details = history.details,
            createdAt = history.createdAt
        )
        assertEquals("hist_1", domainHistory.historyId)

        // Verify SupervisionRepositoryImpl.getMonthlyPlans maps new fields properly
        val repo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = UserRepositoryImpl(db.userDao()),
            authSessionProvider = object : AuthSessionProvider {
                override fun getCurrentSession() = null
            }
        )
        val repoPlans = repo.getMonthlyPlans("admin_a").first()
        assertEquals(listOf(domainPlan), repoPlans)
    }

    @Test
    fun scopedQueries_filterCorrectlyByAdministrationSupervisorAndPlan() = runBlocking {
        val db = memoryDb!!

        val planA1 = MonthlyPlanEntity(
            planId = "plan_a_1",
            month = 4,
            year = 2026,
            administrationId = "admin_a",
            supervisorId = "sup_a1",
            status = MonthlyPlanStatus.APPROVED,
            version = 1,
            adminNotes = null,
            createdBy = "mgr_a",
            createdAt = 100L,
            updatedAt = 200L
        )
        val planA2 = MonthlyPlanEntity(
            planId = "plan_a_2",
            month = 5,
            year = 2026,
            administrationId = "admin_a",
            supervisorId = "sup_a2",
            status = MonthlyPlanStatus.DRAFT,
            version = 1,
            adminNotes = null,
            createdBy = "mgr_a",
            createdAt = 150L,
            updatedAt = 250L
        )
        val planB1 = MonthlyPlanEntity(
            planId = "plan_b_1",
            month = 5,
            year = 2026,
            administrationId = "admin_b",
            supervisorId = "sup_b1",
            status = MonthlyPlanStatus.IN_PROGRESS,
            version = 3,
            adminNotes = "ملاحظة",
            createdBy = "mgr_b",
            createdAt = 300L,
            updatedAt = 400L
        )
        db.monthlyPlanDao().insertMonthlyPlans(listOf(planA1, planA2, planB1))

        val assignA1 = PlanAssignmentEntity("as_a1", "plan_a_1", "admin_a", "sup_a1", "sch_1", 1000L, PlanAssignmentStatus.UPCOMING, 1, null, 100L)
        val assignA2 = PlanAssignmentEntity("as_a2", "plan_a_2", "admin_a", "sup_a2", "sch_2", 2000L, PlanAssignmentStatus.DUE_TODAY, 1, null, 200L)
        val assignB1 = PlanAssignmentEntity("as_b1", "plan_b_1", "admin_b", "sup_b1", "sch_3", 3000L, PlanAssignmentStatus.OVERDUE, 2, null, 300L)
        db.planAssignmentDao().insertAssignments(listOf(assignA1, assignA2, assignB1))

        val histA1 = PlanHistoryEntity("h_a1", "plan_a_1", "admin_a", "CREATED", "mgr_a", "إنشاء", 100L)
        val histA2 = PlanHistoryEntity("h_a2", "plan_a_2", "admin_a", "CREATED", "mgr_a", "إنشاء 2", 200L)
        val histB1 = PlanHistoryEntity("h_b1", "plan_b_1", "admin_b", "APPROVED", "gen_1", "اعتماد", 300L)
        db.planHistoryDao().insertPlanHistories(listOf(histA1, histA2, histB1))

        assertEquals(3, db.monthlyPlanDao().getAllMonthlyPlans().first().size)
        assertEquals(
            listOf("plan_a_2", "plan_a_1"),
            db.monthlyPlanDao().getMonthlyPlansByAdministration("admin_a").first().map { it.planId }
        )
        assertEquals(
            listOf("plan_a_1"),
            db.monthlyPlanDao().getMonthlyPlansBySupervisor("admin_a", "sup_a1").first().map { it.planId }
        )
        assertEquals(
            listOf("plan_b_1"),
            db.monthlyPlanDao().getMonthlyPlansByAdministration("admin_b").first().map { it.planId }
        )

        assertEquals(3, db.planAssignmentDao().getAllAssignments().first().size)
        assertEquals(
            listOf("as_a1"),
            db.planAssignmentDao().getAssignmentsByPlan("plan_a_1").first().map { it.assignmentId }
        )
        assertEquals(
            listOf("as_a1", "as_a2"),
            db.planAssignmentDao().getAssignmentsByAdministration("admin_a").first().map { it.assignmentId }
        )
        assertEquals(
            listOf("as_a2"),
            db.planAssignmentDao().getAssignmentsBySupervisor("admin_a", "sup_a2").first().map { it.assignmentId }
        )

        assertEquals(
            listOf("h_a2", "h_a1"),
            db.planHistoryDao().getHistoryByAdministration("admin_a").first().map { it.historyId }
        )
        assertEquals(
            listOf("h_b1"),
            db.planHistoryDao().getHistoryByPlan("plan_b_1").first().map { it.historyId }
        )
    }

    @Test
    fun atomicReplacements_replaceTargetScopeWithoutTouchingOtherAdministrationsOrSupervisors() = runBlocking {
        val db = memoryDb!!

        val planA1 = MonthlyPlanEntity("plan_a1", 5, 2026, "admin_a", "sup_a1", MonthlyPlanStatus.DRAFT, 1, null, "mgr_a", 10L, 10L)
        val planA2 = MonthlyPlanEntity("plan_a2", 5, 2026, "admin_a", "sup_a2", MonthlyPlanStatus.APPROVED, 1, null, "mgr_a", 20L, 20L)
        val planB1 = MonthlyPlanEntity("plan_b1", 5, 2026, "admin_b", "sup_b1", MonthlyPlanStatus.APPROVED, 1, null, "mgr_b", 30L, 30L)
        db.monthlyPlanDao().replaceAllMonthlyPlans(listOf(planA1, planA2, planB1))

        // Replace supervisor scope for sup_a1 -> sup_a2 & admin_b untouched
        val planA1New = planA1.copy(planId = "plan_a1_v2", version = 2, status = MonthlyPlanStatus.PENDING_APPROVAL)
        db.monthlyPlanDao().replaceMonthlyPlansForSupervisor("admin_a", "sup_a1", listOf(planA1New))
        assertEquals(
            setOf("plan_a1_v2", "plan_a2", "plan_b1"),
            db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId }.toSet()
        )

        // Replace administration scope for admin_a -> admin_b untouched
        val planAOnly = MonthlyPlanEntity("plan_a_fresh", 6, 2026, "admin_a", "sup_a1", MonthlyPlanStatus.IN_PROGRESS, 1, null, "mgr_a", 40L, 40L)
        db.monthlyPlanDao().replaceMonthlyPlansForAdministration("admin_a", listOf(planAOnly))
        assertEquals(
            setOf("plan_a_fresh", "plan_b1"),
            db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId }.toSet()
        )

        // Replace all monthly plans -> clears stale entries cleanly
        db.monthlyPlanDao().replaceAllMonthlyPlans(listOf(planB1))
        assertEquals(listOf("plan_b1"), db.monthlyPlanDao().getAllMonthlyPlans().first().map { it.planId })

        // Assignments scoped atomic replacements
        val asA1 = PlanAssignmentEntity("as_a1", "plan_a1", "admin_a", "sup_a1", "sch_1", 100L, PlanAssignmentStatus.UPCOMING, 1, null, 10L)
        val asA2 = PlanAssignmentEntity("as_a2", "plan_a2", "admin_a", "sup_a2", "sch_2", 200L, PlanAssignmentStatus.UPCOMING, 1, null, 20L)
        val asB1 = PlanAssignmentEntity("as_b1", "plan_b1", "admin_b", "sup_b1", "sch_3", 300L, PlanAssignmentStatus.UPCOMING, 1, null, 30L)
        db.planAssignmentDao().replaceAllAssignments(listOf(asA1, asA2, asB1))

        db.planAssignmentDao().replaceAssignmentsForPlan(
            "plan_a1",
            listOf(asA1.copy(assignmentId = "as_a1_updated", status = PlanAssignmentStatus.COMPLETED, completedVisitId = "v1"))
        )
        assertEquals(
            setOf("as_a1_updated", "as_a2", "as_b1"),
            db.planAssignmentDao().getAllAssignments().first().map { it.assignmentId }.toSet()
        )

        db.planAssignmentDao().replaceAssignmentsForSupervisor(
            "admin_a",
            "sup_a2",
            listOf(asA2.copy(assignmentId = "as_a2_updated"))
        )
        assertEquals(
            setOf("as_a1_updated", "as_a2_updated", "as_b1"),
            db.planAssignmentDao().getAllAssignments().first().map { it.assignmentId }.toSet()
        )

        db.planAssignmentDao().replaceAssignmentsForAdministration("admin_a", emptyList())
        assertEquals(listOf("as_b1"), db.planAssignmentDao().getAllAssignments().first().map { it.assignmentId })

        // Plan history scoped atomic replacements
        val hA1 = PlanHistoryEntity("h_a1", "plan_a1", "admin_a", "CREATED", "mgr_a", "1", 100L)
        val hA2 = PlanHistoryEntity("h_a2", "plan_a2", "admin_a", "CREATED", "mgr_a", "2", 200L)
        val hB1 = PlanHistoryEntity("h_b1", "plan_b1", "admin_b", "CREATED", "mgr_b", "3", 300L)
        db.planHistoryDao().insertPlanHistories(listOf(hA1, hA2, hB1))

        db.planHistoryDao().replaceHistoryForPlan(
            "plan_a1",
            listOf(hA1.copy(historyId = "h_a1_new", action = "APPROVED"))
        )
        assertEquals(
            setOf("h_a1_new", "h_a2"),
            db.planHistoryDao().getHistoryByAdministration("admin_a").first().map { it.historyId }.toSet()
        )
        assertEquals(listOf("h_b1"), db.planHistoryDao().getHistoryByPlan("plan_b1").first().map { it.historyId })

        db.planHistoryDao().replaceHistoryForAdministration("admin_a", emptyList())
        assertTrue(db.planHistoryDao().getHistoryByAdministration("admin_a").first().isEmpty())
        assertEquals(listOf("h_b1"), db.planHistoryDao().getHistoryByAdministration("admin_b").first().map { it.historyId })
    }

    @Test
    fun migration1To2To3_preservesAllLegacyDataAndCompletesSchemaSafely() = runBlocking {
        val dbV1Name = "test_full_migration_v1_v2_v3.db"
        context.deleteDatabase(dbV1Name)
        var migrated: AppDatabase? = null
        try {
            val config = SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(dbV1Name)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `users` (`employeeId` TEXT NOT NULL, `uid` TEXT NOT NULL, `fullName` TEXT NOT NULL, `role` TEXT NOT NULL, `administrationId` TEXT NOT NULL, `specialization` TEXT, `phone` TEXT, `internalEmail` TEXT NOT NULL, `isActive` INTEGER NOT NULL, `isApproved` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`employeeId`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `administrations` (`administrationId` TEXT NOT NULL, `name` TEXT NOT NULL, `managerName` TEXT NOT NULL, `contactInfo` TEXT NOT NULL, `isActive` INTEGER NOT NULL, PRIMARY KEY(`administrationId`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `schools` (`schoolId` TEXT NOT NULL, `name` TEXT NOT NULL, `type` TEXT NOT NULL, `administrationId` TEXT NOT NULL, `address` TEXT NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `isActive` INTEGER NOT NULL, PRIMARY KEY(`schoolId`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `monthly_plans` (`planId` TEXT NOT NULL, `month` INTEGER NOT NULL, `year` INTEGER NOT NULL, `administrationId` TEXT NOT NULL, `supervisorId` TEXT NOT NULL, `status` TEXT NOT NULL, `version` INTEGER NOT NULL, `adminNotes` TEXT, PRIMARY KEY(`planId`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `plan_assignments` (`assignmentId` TEXT NOT NULL, `planId` TEXT NOT NULL, `schoolId` TEXT NOT NULL, `targetDate` INTEGER NOT NULL, `status` TEXT NOT NULL, PRIMARY KEY(`assignmentId`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `visits` (`visitId` TEXT NOT NULL, `employeeId` TEXT NOT NULL, `supervisorName` TEXT NOT NULL, `administrationId` TEXT NOT NULL, `schoolId` TEXT NOT NULL, `schoolName` TEXT NOT NULL, `planId` TEXT NOT NULL, `visitDate` INTEGER NOT NULL, `latitude` REAL NOT NULL, `longitude` REAL NOT NULL, `gpsAccuracyMeters` REAL NOT NULL, `googleMapsUrl` TEXT NOT NULL, `notes` TEXT NOT NULL, `syncStatus` TEXT NOT NULL, PRIMARY KEY(`visitId`))"
                        )
                        db.execSQL(
                            "CREATE TABLE IF NOT EXISTS `sync_queue` (`queueId` TEXT NOT NULL, `operationType` TEXT NOT NULL, `entityType` TEXT NOT NULL, `payloadJson` TEXT NOT NULL, `retryCount` INTEGER NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`queueId`))"
                        )

                        db.execSQL("INSERT INTO `administrations` VALUES ('admin_v1', 'إدارة قديمة', 'مدير أ', '0100', 1)")
                        db.execSQL("INSERT INTO `schools` VALUES ('sch_v1', 'مدرسة أ', 'SCHOOL', 'admin_v1', 'العنوان', 30.0, 31.0, 1)")
                        db.execSQL("INSERT INTO `users` VALUES ('sup_v1', 'uid_v1', 'موجه أ', 'SUPERVISOR', 'admin_v1', NULL, NULL, 'emp.sup_v1@system.internal', 1, 1, 1770000000000)")
                        db.execSQL("INSERT INTO `monthly_plans` VALUES ('plan_v1', 5, 2026, 'admin_v1', 'sup_v1', 'APPROVED', 1, 'ملاحظة قديمة')")
                        db.execSQL("INSERT INTO `plan_assignments` VALUES ('asg_v1', 'plan_v1', 'sch_v1', 1778000000000, 'UPCOMING')")
                        db.execSQL("INSERT INTO `visits` VALUES ('vis_v1', 'sup_v1', 'موجه أ', 'admin_v1', 'sch_v1', 'مدرسة أ', 'plan_v1', 1778000100000, 30.0, 31.0, 5.0, 'https://maps.google.com/?q=30.0,31.0', 'ملاحظة زيارة', 'PENDING')")
                        db.execSQL("INSERT INTO `sync_queue` VALUES ('q_v1', 'UPSERT', 'VISIT', '{}', 0, 1778000100000)")
                    }
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build()

            FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
                helper.writableDatabase.use { assertEquals(1, it.version) }
            }

            migrated = Room.databaseBuilder(context, AppDatabase::class.java, dbV1Name)
                .addMigrations(AppDatabase.MIGRATION_1_2, AppDatabase.MIGRATION_2_3, AppDatabase.MIGRATION_3_4)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()

            val sqliteDb = migrated.openHelper.readableDatabase
            assertEquals(4, sqliteDb.version)
            sqliteDb.query("SELECT name FROM sqlite_master WHERE type='table' AND name='plan_history'").use {
                assertTrue(it.moveToFirst())
            }

            val visit = migrated.supervisionDao().getVisitById("vis_v1")
            assertNotNull(visit)
            assertNull(visit!!.uid)
            assertNull(visit.assignmentId)
            assertNull(visit.status)
            assertEquals("PENDING", visit.syncStatus)

            val plan = migrated.monthlyPlanDao().getMonthlyPlanById("plan_v1")
            assertNotNull(plan)
            assertNull(plan!!.createdBy)
            assertNull(plan.createdAt)
            assertNull(plan.updatedAt)

            val assignment = migrated.planAssignmentDao().getAssignmentById("asg_v1")
            assertNotNull(assignment)
            assertNull(assignment!!.administrationId)
            assertNull(assignment.supervisorId)
            assertNull(assignment.version)
            assertNull(assignment.completedVisitId)

            // Safe backfill restores ownership from plan_v1 without touching valid v1 fields
            assertEquals(1, migrated.planAssignmentDao().backfillLegacyPlanAssignmentsOwnership())
            val afterBackfill = migrated.planAssignmentDao().getAssignmentById("asg_v1")!!
            assertEquals("admin_v1", afterBackfill.administrationId)
            assertEquals("sup_v1", afterBackfill.supervisorId)
            assertEquals(0, migrated.planAssignmentDao().countUnresolvableLegacyAssignments())
        } finally {
            migrated?.close()
            context.deleteDatabase(dbV1Name)
        }
    }

    @Test
    fun legacyNullOwnershipAssignments_failConflictCheckClosedAndBackfillDeterministically() = runBlocking {
        val db = memoryDb!!
        db.monthlyPlanDao().insertMonthlyPlan(
            MonthlyPlanEntity("plan_parent", 10, 2026, "admin_a", "sup_a1", MonthlyPlanStatus.APPROVED, 1, null, null, null, null)
        )
        val sameDay = 1_792_000_000_000L
        db.planAssignmentDao().insertAssignments(
            listOf(
                PlanAssignmentEntity("leg_linked", "plan_parent", null, null, "sch_1", sameDay, PlanAssignmentStatus.UPCOMING, null, null, null),
                PlanAssignmentEntity("leg_orphan", "plan_unknown", null, null, "sch_2", sameDay, PlanAssignmentStatus.UPCOMING, null, null, null)
            )
        )

        // Linked legacy row matches (admin_a, sup_a1, sch_1) via LEFT JOIN and blocks duplicate active insert
        assertFalse(
            db.planAssignmentDao().upsertAssignmentIfNoCalendarDayConflict(
                PlanAssignmentEntity("dup_sch1", "plan_parent", "admin_a", "sup_a1", "sch_1", sameDay, PlanAssignmentStatus.UPCOMING, 1, null, 1L)
            )
        )
        // Orphan NULL row fails conflict check closed for sch_2 on the same day
        assertFalse(
            db.planAssignmentDao().upsertAssignmentIfNoCalendarDayConflict(
                PlanAssignmentEntity("dup_sch2", "plan_parent", "admin_a", "sup_a1", "sch_2", sameDay, PlanAssignmentStatus.UPCOMING, 1, null, 1L)
            )
        )

        assertEquals(1, db.planAssignmentDao().backfillLegacyPlanAssignmentsOwnership())
        assertEquals(1, db.planAssignmentDao().countUnresolvableLegacyAssignments())
        assertEquals("admin_a", db.planAssignmentDao().getAssignmentById("leg_linked")?.administrationId)
        assertNull(db.planAssignmentDao().getAssignmentById("leg_orphan")?.administrationId)
    }
}
