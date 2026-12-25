package com.example

import com.example.data.remote.FirebasePlanFirestoreGateway
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanRemoteConflictException
import com.example.data.remote.PlanRemotePermissionException
import com.example.data.remote.PlanRemoteValidationException
import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignment
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.UserRole
import com.example.security.PlanDateUtils
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Date
import java.util.concurrent.atomic.AtomicInteger

/**
 * Phase 4 real Firestore Emulator integration tests exercising [MonthlyPlanRemoteDataSource]
 * and [PlanAssignmentRemoteDataSource] over real [FirebasePlanFirestoreGateway] transactions
 * and the repository's actual `firestore.rules` on the named database in `firebase.json`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4PlanLockEmulatorIntegrationTest {

    private lateinit var clientA: EmulatorClientHandle
    private lateinit var clientB: EmulatorClientHandle
    private lateinit var gwA: InterceptingPlanFirestoreGateway
    private lateinit var gwB: InterceptingPlanFirestoreGateway

    private lateinit var gsupUid: String
    private lateinit var gsup2Uid: String
    private lateinit var adminUid: String
    private lateinit var mgrAUid: String
    private lateinit var supAUid: String

    private val gsupEmp = "gsup001"
    private val gsupEmail = "emp.gsup001@system.internal"
    private val gsup2Emp = "gsup002"
    private val gsup2Email = "emp.gsup002@system.internal"
    private val adminEmp = "admin001"
    private val adminEmail = "emp.admin001@system.internal"
    private val mgrAEmp = "mgra001"
    private val mgrAEmail = "emp.mgra001@system.internal"
    private val supAEmp = "supa001"
    private val supAEmail = "emp.supa001@system.internal"

    private val zone = OrgConstants.MINYA_AZHARI_ZONE_ID
    private val adminA = "admin_a"
    private val adminB = "admin_b"
    private val instA1 = "inst_a1"
    private val instA2 = "inst_a2"
    private val instB1 = "inst_b1"

    private val d1Morning = PlanDateUtils.parseStrictDateToMillis("2026/09/05")!!
    private val d1Evening = d1Morning + 6 * 3_600_000L // Same UTC calendar day
    private val d2 = PlanDateUtils.parseStrictDateToMillis("2026/09/12")!!
    private val d3 = PlanDateUtils.parseStrictDateToMillis("2026/09/19")!!

    @Before
    fun setUp() {
        assumeTrue(
            "Local Auth/Firestore emulators not reachable at 127.0.0.1:${Phase4EmulatorConfig.authPort}/${Phase4EmulatorConfig.firestorePort}",
            Phase4EmulatorConfig.areEmulatorsReachable()
        )
        clientA = EmulatorClientHandle("emu-p4-client-a")
        clientB = EmulatorClientHandle("emu-p4-client-b")
        gwA = InterceptingPlanFirestoreGateway(FirebasePlanFirestoreGateway(clientA.firestore))
        gwB = InterceptingPlanFirestoreGateway(FirebasePlanFirestoreGateway(clientB.firestore))
        EmulatorRestAdmin.clearDatabase()

        runEmulatorTest {
            gsupUid = clientA.ensureAndSignIn(gsupEmail)
            gsup2Uid = clientB.ensureAndSignIn(gsup2Email)
            adminUid = clientB.ensureAndSignIn(adminEmail)
            mgrAUid = clientB.ensureAndSignIn(mgrAEmail)
            supAUid = clientB.ensureAndSignIn(supAEmail)
            clientA.ensureAndSignIn(gsupEmail)

            val tsIso = EmulatorRestAdmin.nowMinusIso()
            EmulatorRestAdmin.seedAdmin(adminA, "إدارة شمال", tsIso)
            EmulatorRestAdmin.seedAdmin(adminB, "إدارة جنوب", tsIso)
            EmulatorRestAdmin.seedSchool(instA1, adminA, OrgConstants.INSTITUTE_TYPE, tsIso)
            EmulatorRestAdmin.seedSchool(instA2, adminA, OrgConstants.INSTITUTE_TYPE, tsIso)
            EmulatorRestAdmin.seedSchool(instB1, adminB, OrgConstants.INSTITUTE_TYPE, tsIso)
            EmulatorRestAdmin.seedUser(gsupUid, gsupEmp, UserRole.GENERAL_SUPERVISOR, zone, gsupEmail, tsIso)
            EmulatorRestAdmin.seedUser(gsup2Uid, gsup2Emp, UserRole.GENERAL_SUPERVISOR, zone, gsup2Email, tsIso)
            EmulatorRestAdmin.seedUser(adminUid, adminEmp, UserRole.GENERAL_ADMIN, "ALL", adminEmail, tsIso)
            EmulatorRestAdmin.seedUser(mgrAUid, mgrAEmp, UserRole.ADMINISTRATION_MANAGER, adminA, mgrAEmail, tsIso)
            EmulatorRestAdmin.seedUser(supAUid, supAEmp, UserRole.SUPERVISOR, adminA, supAEmail, tsIso)

            // Guard against accidental open/allow-all emulator mode: non-owner read must be denied by firestore.rules.
            clientB.ensureAndSignIn(gsup2Email)
            val rulesActiveCheck = runCatching {
                clientB.firestore.collection("users").document(gsupEmp).get(Source.SERVER).await()
            }.exceptionOrNull()
            assertEquals(
                "Emulator must enforce firestore.rules (not allow-all mode)",
                FirebaseFirestoreException.Code.PERMISSION_DENIED,
                firestoreCodeOf(rulesActiveCheck)
            )
        }
    }

    private fun zonePlan(id: String, month: Int, year: Int = 2026, status: String = MonthlyPlanStatus.DRAFT, version: Int = 1) =
        MonthlyPlan(id, month, year, zone, gsupEmp, status, version, null, gsupEmp, 1_000L, 1_000L)

    private fun zoneAsg(
        id: String,
        planId: String,
        schoolId: String = instA1,
        adminId: String = adminA,
        targetDate: Long = d1Morning,
        status: String = PlanAssignmentStatus.UPCOMING,
        version: Int = 1
    ) = PlanAssignment(id, planId, adminId, gsupEmp, schoolId, targetDate, status, version, null, 1_000L)

    private fun mpLockId(adminId: String, supId: String, year: Int, month: Int) =
        PlanFirestoreSupport.getMonthlyPlanLockId(adminId, supId, year, month)

    private fun asLockId(adminId: String, supId: String, schoolId: String, targetDate: Long) =
        PlanFirestoreSupport.getAssignmentLockId(adminId, supId, schoolId, targetDate)

    private fun psLockId(planId: String, schoolId: String) =
        PlanFirestoreSupport.getPlanSchoolLockId(planId, schoolId)

    // ==================== A. MONTHLY PLAN LOCK INTERLEAVINGS ====================

    @Test(timeout = 60_000L)
    fun a1_monthlyPlan_preflightNull_sameOwnerLockCreatedBeforeCommit_deniedFailClosed() = runEmulatorTest {
        val plan = zonePlan("p_a1", month = 9)
        val oldLock = mpLockId(zone, gsupEmp, 2026, 9)
        val newLock = mpLockId(zone, gsupEmp, 2026, 10)
        EmulatorRestAdmin.seedMonthlyPlan(plan) // No historical lock seeded

        gwA.onAfterFindMonthlyPlanLock = { lockId, result ->
            assertEquals(oldLock, lockId)
            assertNull(result)
            EmulatorRestAdmin.seedMonthlyPlanLock(oldLock, plan.planId, zone, gsupEmp, 2026, 9, active = true)
        }

        val res = clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1)
        assertTrue(res.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))
        assertEquals(0, gwA.txMonthlyPlanLockGets.get())
        assertEquals(9L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_a1"), "month"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$oldLock"), "active"))
        assertNull(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$newLock"))
    }

    @Test(timeout = 60_000L)
    fun a2_monthlyPlan_preflightNull_foreignPlanOwnsOldLockBeforeCommit_vacatesSafelyWithoutTouchingForeign() = runEmulatorTest {
        val plan = zonePlan("p_a2", month = 9)
        val foreignPlan = zonePlan("p_a2_foreign", month = 9)
        val oldLock = mpLockId(zone, gsupEmp, 2026, 9)
        val newLock = mpLockId(zone, gsupEmp, 2026, 10)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlan(foreignPlan)

        gwA.onAfterFindMonthlyPlanLock = { _, result ->
            assertNull(result)
            EmulatorRestAdmin.seedMonthlyPlanLock(oldLock, foreignPlan.planId, zone, gsupEmp, 2026, 9, active = true)
        }

        val res = clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1)
        assertTrue("Expected vacate to succeed when foreign plan owns old lock, got ${res.exceptionOrNull()}", res.isSuccess)
        assertEquals(10L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_a2"), "month"))
        assertEquals("p_a2_foreign", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$oldLock"), "planId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$oldLock"), "active"))
        assertEquals("p_a2", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$newLock"), "planId"))
        EmulatorRestAdmin.assertAllLockDocIdsMatchField("monthly_plan_locks")
    }

    @Test(timeout = 60_000L)
    fun a3_monthlyPlan_preflightFoundOwned_deletedBeforeCommit_deniedFailClosed() = runEmulatorTest {
        val plan = zonePlan("p_a3", month = 9)
        val oldLock = mpLockId(zone, gsupEmp, 2026, 9)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(oldLock, plan.planId, zone, gsupEmp, 2026, 9, active = true)

        gwA.onAfterFindMonthlyPlanLock = { _, result ->
            assertNotNull(result)
            EmulatorRestAdmin.deleteDoc("monthly_plan_locks/$oldLock")
        }

        val res = clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1)
        assertTrue(res.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))
        assertNull(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$oldLock"))
        assertEquals(9L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_a3"), "month"))
    }

    @Test(timeout = 60_000L)
    fun a4_monthlyPlan_preflightFoundOwned_ownershipReassignedBeforeCommit_deniedFailClosed() = runEmulatorTest {
        val plan = zonePlan("p_a4", month = 9)
        val foreignPlan = zonePlan("p_a4_other", month = 9)
        val oldLock = mpLockId(zone, gsupEmp, 2026, 9)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlan(foreignPlan)
        EmulatorRestAdmin.seedMonthlyPlanLock(oldLock, plan.planId, zone, gsupEmp, 2026, 9, active = true)

        gwA.onAfterFindMonthlyPlanLock = { _, result ->
            assertEquals("p_a4", result?.planId)
            EmulatorRestAdmin.seedMonthlyPlanLock(oldLock, foreignPlan.planId, zone, gsupEmp, 2026, 9, active = true)
        }

        val res = clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1)
        assertTrue(res.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))
        assertEquals("p_a4_other", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$oldLock"), "planId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$oldLock"), "active"))
    }

    @Test(timeout = 60_000L)
    fun a5_monthlyPlan_twoClientsConcurrentlyMoveSameZonePlanToDifferentMonths_exactlyOneSucceeds() = runEmulatorTest {
        clientB.ensureAndSignIn(gsupEmail)
        val plan = zonePlan("p_a5", month = 9)
        val lock9 = mpLockId(zone, gsupEmp, 2026, 9)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(lock9, plan.planId, zone, gsupEmp, 2026, 9, active = true)

        val arrived = AtomicInteger(0)
        val go = CompletableDeferred<Unit>()
        suspend fun barrier() { if (arrived.incrementAndGet() == 2) go.complete(Unit) else go.await() }
        gwA.onBeforeRunTransaction = { barrier() }
        gwB.onBeforeRunTransaction = { barrier() }

        val (r1, r2) = coroutineScope {
            val j1 = async(Dispatchers.IO) {
                clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1, historyId = "h_a5_1")
            }
            val j2 = async(Dispatchers.IO) {
                clientB.planRemote(gwB, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 11), expectedVersion = 1, historyId = "h_a5_2")
            }
            j1.await() to j2.await()
        }

        val results = listOf(r1, r2)
        assertEquals("Expected 1 success: $results", 1, results.count { it.isSuccess })
        val winnerMonth = EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_a5"), "month")!!
        val loserMonth = if (winnerMonth == 10L) 11L else 10L
        assertEquals(2L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_a5"), "version"))
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock9"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/${mpLockId(zone, gsupEmp, 2026, winnerMonth.toInt())}"), "active"))
        assertNull(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/${mpLockId(zone, gsupEmp, 2026, loserMonth.toInt())}"))
        val loserErr = results.first { it.isFailure }.exceptionOrNull()
        println("DIAG a5: r1=$r1 r2=$r2 gwA.tx=${gwA.txInvocationCount.get()} gwA.err=${gwA.lastTransactionError.get()} gwB.tx=${gwB.txInvocationCount.get()} gwB.err=${gwB.lastTransactionError.get()}")
        assertTrue("Expected conflict for loser, got $loserErr (gwA.err=${gwA.lastTransactionError.get()}, gwB.err=${gwB.lastTransactionError.get()})", loserErr is PlanRemoteConflictException)
    }

    @Test(timeout = 60_000L)
    fun a6_monthlyPlan_targetLockHeldByAnotherActivePlan_deniedByServerRules() = runEmulatorTest {
        val p1 = zonePlan("p_a6_1", month = 9)
        val p2 = zonePlan("p_a6_2", month = 10)
        val lock9 = mpLockId(zone, gsupEmp, 2026, 9)
        val lock10 = mpLockId(zone, gsupEmp, 2026, 10)
        EmulatorRestAdmin.seedMonthlyPlan(p1)
        EmulatorRestAdmin.seedMonthlyPlanLock(lock9, p1.planId, zone, gsupEmp, 2026, 9, active = true)
        EmulatorRestAdmin.seedMonthlyPlan(p2)
        EmulatorRestAdmin.seedMonthlyPlanLock(lock10, p2.planId, zone, gsupEmp, 2026, 10, active = true)

        val res = clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(p1.copy(month = 10), expectedVersion = 1)
        assertTrue(res.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))
        assertEquals("p_a6_2", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock10"), "planId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock10"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock9"), "active"))
    }

    // ==================== B. ASSIGNMENT LOCK INTERLEAVINGS ====================

    @Test(timeout = 60_000L)
    fun b1_assignment_preflightNull_sameOwnerOldLockCreatedBeforeCommit_deniedFailClosed() = runEmulatorTest {
        val plan = zonePlan("p_b1", month = 9)
        val asg = zoneAsg("a_b1", plan.planId, targetDate = d1Morning)
        val oldAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        val newAl = asLockId(adminA, gsupEmp, instA1, d2)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(plan.planId, instA1), asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        gwA.onAfterFindAssignmentLock = { _, result ->
            assertNull(result)
            EmulatorRestAdmin.seedAssignmentLock(oldAl, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning, active = true)
        }

        val res = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d2), expectedVersion = 1)
        assertTrue(res.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$oldAl"), "active"))
        assertNull(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$newAl"))
    }

    @Test(timeout = 60_000L)
    fun b2_assignment_preflightNull_foreignOwnerLockCreatedAndNewLockConflict_enforcedByRules() = runEmulatorTest {
        val p1 = zonePlan("p_b2_1", month = 9)
        val p2 = zonePlan("p_b2_2", month = 10)
        val asg = zoneAsg("a_b2", p1.planId, targetDate = d1Morning)
        val foreignAsg = zoneAsg("a_b2_foreign", p2.planId, targetDate = d1Morning)
        val conflictNewAsg = zoneAsg("a_b2_new_conflict", p2.planId, targetDate = d2)
        val oldAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        val newAl = asLockId(adminA, gsupEmp, instA1, d2)

        EmulatorRestAdmin.seedMonthlyPlan(p1)
        EmulatorRestAdmin.seedMonthlyPlan(p2)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignment(foreignAsg)
        EmulatorRestAdmin.seedAssignment(conflictNewAsg)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(p1.planId, instA1), asg.assignmentId, p1.planId, adminA, gsupEmp, instA1)
        EmulatorRestAdmin.seedAssignmentLock(newAl, conflictNewAsg.assignmentId, adminA, gsupEmp, instA1, d2, active = true)

        gwA.onAfterFindAssignmentLock = { _, result ->
            assertNull(result)
            EmulatorRestAdmin.seedAssignmentLock(oldAl, foreignAsg.assignmentId, adminA, gsupEmp, instA1, d1Morning, active = true)
        }

        // First: target newAl is owned by conflictNewAsg -> denied fail-closed
        val conflictRes = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d2), expectedVersion = 1)
        assertTrue(conflictRes.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))
        assertEquals("a_b2_new_conflict", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$newAl"), "assignmentId"))

        // Second: move to uncontested d3 while oldAl is owned by foreignAsg -> allowed to vacate without touching foreignAsg's lock
        gwA.resetTracking()
        val vacateRes = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d3), expectedVersion = 1)
        assertTrue("Expected vacate to succeed when foreign assignment owns old lock, got ${vacateRes.exceptionOrNull()}", vacateRes.isSuccess)
        assertEquals(d3, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignments/a_b2"), "targetDate"))
        assertEquals("a_b2_foreign", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$oldAl"), "assignmentId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$oldAl"), "active"))
        assertEquals("a_b2", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/${asLockId(adminA, gsupEmp, instA1, d3)}"), "assignmentId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/${asLockId(adminA, gsupEmp, instA1, d3)}"), "active"))
    }

    @Test(timeout = 60_000L)
    fun b3_assignment_ownedOldLockDeletedBeforeCommit_deniedFailClosed() = runEmulatorTest {
        val plan = zonePlan("p_b3", month = 9)
        val asg = zoneAsg("a_b3", plan.planId, targetDate = d1Morning)
        val oldAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(plan.planId, instA1), asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)
        EmulatorRestAdmin.seedAssignmentLock(oldAl, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning, active = true)

        gwA.onAfterFindAssignmentLock = { _, result ->
            assertNotNull(result)
            EmulatorRestAdmin.deleteDoc("plan_assignment_locks/$oldAl")
        }

        val res = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d2), expectedVersion = 1)
        assertTrue(res.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))
        assertNull(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$oldAl"))
    }

    @Test(timeout = 60_000L)
    fun b4_assignment_ownedOldLockReassignedBeforeCommit_deniedFailClosed() = runEmulatorTest {
        val p1 = zonePlan("p_b4_1", month = 9)
        val p2 = zonePlan("p_b4_2", month = 10)
        val asg = zoneAsg("a_b4", p1.planId, targetDate = d1Morning)
        val otherAsg = zoneAsg("a_b4_other", p2.planId, targetDate = d1Morning)
        val oldAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedMonthlyPlan(p1)
        EmulatorRestAdmin.seedMonthlyPlan(p2)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignment(otherAsg)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(p1.planId, instA1), asg.assignmentId, p1.planId, adminA, gsupEmp, instA1)
        EmulatorRestAdmin.seedAssignmentLock(oldAl, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning, active = true)

        gwA.onAfterFindAssignmentLock = { _, result ->
            assertEquals("a_b4", result?.assignmentId)
            EmulatorRestAdmin.seedAssignmentLock(oldAl, otherAsg.assignmentId, adminA, gsupEmp, instA1, d1Morning, active = true)
        }

        val res = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d2), expectedVersion = 1)
        assertTrue(res.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))
        assertEquals("a_b4_other", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$oldAl"), "assignmentId"))
    }

    @Test(timeout = 60_000L)
    fun b5_assignment_concurrentSchoolChanges_exactlyOneWinsAndLocksStayConsistent() = runEmulatorTest {
        val instA3 = "inst_a3"
        EmulatorRestAdmin.seedSchool(instA3, adminA, OrgConstants.INSTITUTE_TYPE, EmulatorRestAdmin.nowMinusIso())
        clientB.ensureAndSignIn(gsupEmail)
        val plan = zonePlan("p_b5", month = 9)
        val asg = zoneAsg("a_b5", plan.planId, schoolId = instA1, targetDate = d1Morning)
        val oldAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        val oldPs = psLockId(plan.planId, instA1)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(oldAl, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(oldPs, asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        val arrived = AtomicInteger(0)
        val go = CompletableDeferred<Unit>()
        suspend fun barrier() { if (arrived.incrementAndGet() == 2) go.complete(Unit) else go.await() }
        gwA.onBeforeRunTransaction = { barrier() }
        gwB.onBeforeRunTransaction = { barrier() }

        val (r1, r2) = coroutineScope {
            val j1 = async(Dispatchers.IO) {
                clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(schoolId = instA2), expectedVersion = 1, historyId = "h_b5_1")
            }
            val j2 = async(Dispatchers.IO) {
                clientB.assignmentRemote(gwB, gsupUid, gsupEmail).updateAssignment(asg.copy(schoolId = instA3), expectedVersion = 1, historyId = "h_b5_2")
            }
            j1.await() to j2.await()
        }

        println("DIAG b5: r1=$r1 r2=$r2 gwA.tx=${gwA.txInvocationCount.get()} gwA.err=${gwA.lastTransactionError.get()} gwB.tx=${gwB.txInvocationCount.get()} gwB.err=${gwB.lastTransactionError.get()}")
        assertFalse("1000-expression limit hit in b5 gwA: ${gwA.lastTransactionError.get()}", gwA.lastTransactionError.get()?.message?.contains("maximum of 1000") == true)
        assertFalse("1000-expression limit hit in b5 gwB: ${gwB.lastTransactionError.get()}", gwB.lastTransactionError.get()?.message?.contains("maximum of 1000") == true)
        assertEquals(1, listOf(r1, r2).count { it.isSuccess })
        assertEquals("Expected 1 PlanRemoteConflictException, got r1=${r1.exceptionOrNull()} (raw=${gwA.lastTransactionError.get()}) r2=${r2.exceptionOrNull()} (raw=${gwB.lastTransactionError.get()})", 1, listOf(r1, r2).count { it.exceptionOrNull() is PlanRemoteConflictException })
        val winningSchool = EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignments/a_b5"), "schoolId")!!
        val losingSchool = if (winningSchool == instA2) instA3 else instA2
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_school_locks/$oldPs"), "active"))
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$oldAl"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_school_locks/${psLockId(plan.planId, winningSchool)}"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/${asLockId(adminA, gsupEmp, winningSchool, d1Morning)}"), "active"))
        assertNull(EmulatorRestAdmin.getDocFieldsOrNull("plan_school_locks/${psLockId(plan.planId, losingSchool)}"))
    }

    @Test(timeout = 60_000L)
    fun b6_assignment_concurrentTargetDateChangesAcrossDifferentUtcDays_exactlyOneWins() = runEmulatorTest {
        clientB.ensureAndSignIn(gsupEmail)
        val plan = zonePlan("p_b6", month = 9)
        val asg = zoneAsg("a_b6", plan.planId, targetDate = d1Morning)
        val oldAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(oldAl, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(plan.planId, instA1), asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        val arrived = AtomicInteger(0)
        val go = CompletableDeferred<Unit>()
        suspend fun barrier() { if (arrived.incrementAndGet() == 2) go.complete(Unit) else go.await() }
        gwA.onBeforeRunTransaction = { barrier() }
        gwB.onBeforeRunTransaction = { barrier() }

        val (r1, r2) = coroutineScope {
            val j1 = async(Dispatchers.IO) {
                clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d2), expectedVersion = 1, historyId = "h_b6_1")
            }
            val j2 = async(Dispatchers.IO) {
                clientB.assignmentRemote(gwB, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d3), expectedVersion = 1, historyId = "h_b6_2")
            }
            j1.await() to j2.await()
        }

        println("DIAG b6: r1=$r1 r2=$r2 gwA.tx=${gwA.txInvocationCount.get()} gwA.err=${gwA.lastTransactionError.get()} gwB.tx=${gwB.txInvocationCount.get()} gwB.err=${gwB.lastTransactionError.get()}")
        assertFalse("1000-expression limit hit in b6 gwA: ${gwA.lastTransactionError.get()}", gwA.lastTransactionError.get()?.message?.contains("maximum of 1000") == true)
        assertFalse("1000-expression limit hit in b6 gwB: ${gwB.lastTransactionError.get()}", gwB.lastTransactionError.get()?.message?.contains("maximum of 1000") == true)
        assertEquals(1, listOf(r1, r2).count { it.isSuccess })
        assertEquals("Expected 1 PlanRemoteConflictException, got r1=${r1.exceptionOrNull()} (raw=${gwA.lastTransactionError.get()}) r2=${r2.exceptionOrNull()} (raw=${gwB.lastTransactionError.get()})", 1, listOf(r1, r2).count { it.exceptionOrNull() is PlanRemoteConflictException })
        val winningDate = EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignments/a_b6"), "targetDate")!!
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$oldAl"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/${asLockId(adminA, gsupEmp, instA1, winningDate)}"), "active"))
    }

    @Test(timeout = 60_000L)
    fun b7_assignment_concurrentTargetDateChangesWithinSameUtcDay_exactlyOneWinsAndSingleLockRemainsActive() = runEmulatorTest {
        clientB.ensureAndSignIn(gsupEmail)
        val plan = zonePlan("p_b7", month = 9)
        val asg = zoneAsg("a_b7", plan.planId, targetDate = d1Morning)
        val sameDayLock = asLockId(adminA, gsupEmp, instA1, d1Morning)
        assertEquals(sameDayLock, asLockId(adminA, gsupEmp, instA1, d1Evening))
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(sameDayLock, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(plan.planId, instA1), asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        val d1Later = d1Morning + 9 * 3_600_000L
        val arrived = AtomicInteger(0)
        val go = CompletableDeferred<Unit>()
        suspend fun barrier() { if (arrived.incrementAndGet() == 2) go.complete(Unit) else go.await() }
        gwA.onBeforeRunTransaction = { barrier() }
        gwB.onBeforeRunTransaction = { barrier() }

        val (r1, r2) = coroutineScope {
            val j1 = async(Dispatchers.IO) {
                clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d1Evening), expectedVersion = 1, historyId = "h_b7_1")
            }
            val j2 = async(Dispatchers.IO) {
                clientB.assignmentRemote(gwB, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d1Later), expectedVersion = 1, historyId = "h_b7_2")
            }
            j1.await() to j2.await()
        }

        println("DIAG b7: r1=$r1 r2=$r2 gwA.tx=${gwA.txInvocationCount.get()} gwA.err=${gwA.lastTransactionError.get()} gwB.tx=${gwB.txInvocationCount.get()} gwB.err=${gwB.lastTransactionError.get()}")
        assertFalse("1000-expression limit hit in b7 gwA: ${gwA.lastTransactionError.get()}", gwA.lastTransactionError.get()?.message?.contains("maximum of 1000") == true)
        assertFalse("1000-expression limit hit in b7 gwB: ${gwB.lastTransactionError.get()}", gwB.lastTransactionError.get()?.message?.contains("maximum of 1000") == true)
        assertEquals(1, listOf(r1, r2).count { it.isSuccess })
        assertEquals("Expected 1 PlanRemoteConflictException, got r1=${r1.exceptionOrNull()} (raw=${gwA.lastTransactionError.get()}) r2=${r2.exceptionOrNull()} (raw=${gwB.lastTransactionError.get()})", 1, listOf(r1, r2).count { it.exceptionOrNull() is PlanRemoteConflictException })
        val committedDate = EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignments/a_b7"), "targetDate")!!
        val lockFields = EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$sameDayLock")
        assertEquals(true, EmulatorRestAdmin.fieldBool(lockFields, "active"))
        assertEquals(committedDate, EmulatorRestAdmin.fieldLong(lockFields, "targetDate"))
        assertEquals(2L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignments/a_b7"), "version"))
    }

    @Test(timeout = 60_000L)
    fun b8_assignment_simultaneousPlanSchoolAndAssignmentLockReleaseAndClaim_atomic() = runEmulatorTest {
        val plan = zonePlan("p_b8", month = 9)
        val asg = zoneAsg("a_b8", plan.planId, schoolId = instA1, targetDate = d1Morning)
        val oldAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        val oldPs = psLockId(plan.planId, instA1)
        val newAl = asLockId(adminA, gsupEmp, instA2, d2)
        val newPs = psLockId(plan.planId, instA2)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(oldAl, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(oldPs, asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        val res = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(schoolId = instA2, targetDate = d2), expectedVersion = 1)
        assertTrue("Expected atomic release+claim to succeed, got ${res.exceptionOrNull()}", res.isSuccess)
        assertEquals(0, gwA.txAssignmentLockGets.get())
        assertEquals(0, gwA.txPlanSchoolLockGets.get())
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$oldAl"), "active"))
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_school_locks/$oldPs"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$newAl"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_school_locks/$newPs"), "active"))
    }

    @Test(timeout = 60_000L)
    fun b9_assignment_exemptedToUpcomingAndUpcomingToExempted_transitionsEnforceLocks() = runEmulatorTest {
        val plan = zonePlan("p_b9", month = 9)
        val asg = zoneAsg("a_b9", plan.planId, schoolId = instA1, targetDate = d1Morning, status = PlanAssignmentStatus.EXEMPTED)
        val al1 = asLockId(adminA, gsupEmp, instA1, d1Morning)
        val ps1 = psLockId(plan.planId, instA1)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedPlanSchoolLock(ps1, asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        val remote = clientA.assignmentRemote(gwA, gsupUid, gsupEmail)
        val toUpcoming = remote.updateAssignment(asg.copy(status = PlanAssignmentStatus.UPCOMING), expectedVersion = 1)
        assertTrue("EXEMPTED->UPCOMING failed: ${toUpcoming.exceptionOrNull()}", toUpcoming.isSuccess)
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$al1"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_school_locks/$ps1"), "active"))

        val toExempted = remote.updateAssignment(asg.copy(status = PlanAssignmentStatus.EXEMPTED), expectedVersion = 2)
        assertTrue("UPCOMING->EXEMPTED failed: ${toExempted.exceptionOrNull()}", toExempted.isSuccess)
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$al1"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_school_locks/$ps1"), "active"))
    }

    @Test(timeout = 60_000L)
    fun b10_assignment_legacyExemptedWithStaleActiveLock_staysUntilOverwrittenByNewActiveAssignment() = runEmulatorTest {
        val p1 = zonePlan("p_b10_1", month = 9)
        val p2 = zonePlan("p_b10_2", month = 10)
        val legacyExempted = zoneAsg("a_b10_legacy", p1.planId, schoolId = instA1, targetDate = d1Morning, status = PlanAssignmentStatus.EXEMPTED)
        val replacement = zoneAsg("a_b10_new", p2.planId, schoolId = instA1, targetDate = d1Morning, status = PlanAssignmentStatus.UPCOMING)
        val staleAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        val ps1 = psLockId(p1.planId, instA1)
        val ps2 = psLockId(p2.planId, instA1)
        EmulatorRestAdmin.seedMonthlyPlan(p1)
        EmulatorRestAdmin.seedMonthlyPlan(p2)
        EmulatorRestAdmin.seedAssignment(legacyExempted)
        EmulatorRestAdmin.seedPlanSchoolLock(ps1, legacyExempted.assignmentId, p1.planId, adminA, gsupEmp, instA1)
        EmulatorRestAdmin.seedAssignmentLock(staleAl, legacyExempted.assignmentId, adminA, gsupEmp, instA1, d1Morning, active = true)

        // Updating legacy EXEMPTED to a different institute skips stale assignment lock (leaves it active)
        val moved = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(legacyExempted.copy(schoolId = instA2), expectedVersion = 1)
        assertTrue(moved.isSuccess)
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$staleAl"), "active"))
        assertEquals("a_b10_legacy", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$staleAl"), "assignmentId"))

        // A new UPCOMING assignment for instA1 on d1Morning can still overwrite the stale lock per firestore.rules
        val created = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).createAssignment(replacement)
        assertTrue("Expected replacement assignment to overwrite stale EXEMPTED lock, got ${created.exceptionOrNull()}", created.isSuccess)
        assertEquals("a_b10_new", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$staleAl"), "assignmentId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignment_locks/$staleAl"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("plan_school_locks/$ps2"), "active"))
    }

    // ==================== C. QUERY & DATA INTEGRITY ====================

    @Test(timeout = 60_000L)
    fun c1_queries_ownerScopedListsAuthorizedAndCrossOwnerListDenied() = runEmulatorTest {
        val plan = zonePlan("p_c1", month = 9)
        val asg = zoneAsg("a_c1", plan.planId, targetDate = d1Morning)
        val mpId = mpLockId(zone, gsupEmp, 2026, 9)
        val alId = asLockId(adminA, gsupEmp, instA1, d1Morning)
        val psId = psLockId(plan.planId, instA1)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(mpId, plan.planId, zone, gsupEmp, 2026, 9)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(alId, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(psId, asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        assertNotNull(gwA.findMonthlyPlanLockForOwner(mpId, zone, gsupEmp))
        assertNotNull(gwA.findAssignmentLockForOwner(alId, adminA, gsupEmp))
        assertNotNull(gwA.findPlanSchoolLockForOwner(psId, adminA, gsupEmp))

        // Second GENERAL_SUPERVISOR cannot list gsup001's locks
        clientB.ensureAndSignIn(gsup2Email)
        val crossErr = runCatching { gwB.findMonthlyPlanLockForOwner(mpId, zone, gsupEmp) }.exceptionOrNull()
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(crossErr))
        val crossAlErr = runCatching { gwB.findAssignmentLockForOwner(alId, adminA, gsupEmp) }.exceptionOrNull()
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(crossAlErr))
        val crossPsErr = runCatching { gwB.findPlanSchoolLockForOwner(psId, adminA, gsupEmp) }.exceptionOrNull()
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(crossPsErr))
    }

    @Test(timeout = 60_000L)
    fun c2_queries_missingLocksReturnNullViaListWhileDirectGetDenied() = runEmulatorTest {
        val missingMp = mpLockId(zone, gsupEmp, 2027, 1)
        val missingAl = asLockId(adminA, gsupEmp, instA1, d3)
        val missingPs = psLockId("missing_plan", instA1)

        assertNull(gwA.findMonthlyPlanLockForOwner(missingMp, zone, gsupEmp))
        assertNull(gwA.findAssignmentLockForOwner(missingAl, adminA, gsupEmp))
        assertNull(gwA.findPlanSchoolLockForOwner(missingPs, adminA, gsupEmp))

        val directMpGet = runCatching { clientA.firestore.collection("monthly_plan_locks").document(missingMp).get(Source.SERVER).await() }.exceptionOrNull()
        val directAlGet = runCatching { clientA.firestore.collection("plan_assignment_locks").document(missingAl).get(Source.SERVER).await() }.exceptionOrNull()
        val directPsGet = runCatching { clientA.firestore.collection("plan_school_locks").document(missingPs).get(Source.SERVER).await() }.exceptionOrNull()
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(directMpGet))
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(directAlGet))
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(directPsGet))
    }

    @Test(timeout = 60_000L)
    fun c3_integrity_foreignOwnerLockVacatedSafelyAndNeverOverwritten() = runEmulatorTest {
        val plan = zonePlan("p_c3", month = 9)
        val otherPlan = zonePlan("p_c3_other", month = 9)
        val oldMp = mpLockId(zone, gsupEmp, 2026, 9)
        val newMp = mpLockId(zone, gsupEmp, 2026, 10)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlan(otherPlan)
        EmulatorRestAdmin.seedMonthlyPlanLock(oldMp, otherPlan.planId, zone, gsupEmp, 2026, 9, active = true)

        val res = clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1)
        assertTrue("Expected consistent vacate with foreign old lock untouched, got ${res.exceptionOrNull()}", res.isSuccess)
        assertEquals(10L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_c3"), "month"))
        assertEquals("p_c3_other", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$oldMp"), "planId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$oldMp"), "active"))
        assertEquals("p_c3", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$newMp"), "planId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$newMp"), "active"))
        EmulatorRestAdmin.assertAllLockDocIdsMatchField("monthly_plan_locks")
    }

    @Test(timeout = 60_000L)
    fun c4_integrity_documentIdMatchesLockIdAcrossCommittedDocsAndCorruptMismatchObserved() = runEmulatorTest {
        val plan = zonePlan("p_c4", month = 9)
        val asg = zoneAsg("a_c4", plan.planId, schoolId = instA1, targetDate = d1Morning)
        val realMp = mpLockId(zone, gsupEmp, 2026, 9)
        val realAl = asLockId(adminA, gsupEmp, instA1, d1Morning)
        val realPs = psLockId(plan.planId, instA1)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(realMp, plan.planId, zone, gsupEmp, 2026, 9)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(realAl, asg.assignmentId, adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(realPs, asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        assertTrue(clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1).isSuccess)
        assertTrue(clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(schoolId = instA2, targetDate = d2), expectedVersion = 1).isSuccess)
        EmulatorRestAdmin.assertAllLockDocIdsMatchField("monthly_plan_locks")
        EmulatorRestAdmin.assertAllLockDocIdsMatchField("plan_assignment_locks")
        EmulatorRestAdmin.assertAllLockDocIdsMatchField("plan_school_locks")

        // Out-of-band corrupt doc where documentId != lockId field (impossible via firestore.rules)
        val corruptDocId = "corrupt_doc_id"
        EmulatorRestAdmin.seedMonthlyPlanLock(corruptDocId, "ghost_plan", zone, gsupEmp, 2026, 11, active = true)
        EmulatorRestAdmin.patchDoc(
            "monthly_plan_locks/$corruptDocId",
            """{"lockId":${EmulatorRestAdmin.str(mpLockId(zone, gsupEmp, 2026, 11))},"planId":${EmulatorRestAdmin.str("ghost_plan")},"administrationId":${EmulatorRestAdmin.str(zone)},"supervisorId":${EmulatorRestAdmin.str(gsupEmp)},"month":${EmulatorRestAdmin.int(11)},"year":${EmulatorRestAdmin.int(2026)},"active":${EmulatorRestAdmin.bool(true)},"updatedAt":${EmulatorRestAdmin.ts(EmulatorRestAdmin.nowMinusIso())}}"""
        )
        val foundByField = gwA.findMonthlyPlanLockForOwner(mpLockId(zone, gsupEmp, 2026, 11), zone, gsupEmp)
        assertEquals(corruptDocId, foundByField?.documentId)
    }

    @Test(timeout = 60_000L)
    fun c5_integrity_preservesZonePlanAndOriginalInstituteAdministrationIds() = runEmulatorTest {
        val plan = zonePlan("p_c5", month = 9)
        val asg = zoneAsg("a_c5", plan.planId, schoolId = instB1, adminId = adminB, targetDate = d1Morning)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(mpLockId(zone, gsupEmp, 2026, 9), plan.planId, zone, gsupEmp, 2026, 9)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(asLockId(adminB, gsupEmp, instB1, d1Morning), asg.assignmentId, adminB, gsupEmp, instB1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(plan.planId, instB1), asg.assignmentId, plan.planId, adminB, gsupEmp, instB1)

        assertTrue(clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1).isSuccess)
        assertEquals(zone, EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_c5"), "administrationId"))

        val crossAdminAttempt = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(administrationId = adminA), expectedVersion = 1)
        println("DIAG c5: crossAdminAttempt=${crossAdminAttempt.exceptionOrNull()} gwA.err=${gwA.lastTransactionError.get()}")
        assertTrue("Expected PlanRemotePermissionException, got ${crossAdminAttempt.exceptionOrNull()}", crossAdminAttempt.exceptionOrNull() is PlanRemotePermissionException)
        assertFalse("Error message must not leak foreign administrationId", crossAdminAttempt.exceptionOrNull()?.message?.contains(adminB) == true)
        assertEquals(adminB, EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignments/a_c5"), "administrationId"))

        val planAdminMutate = runCatching {
            clientA.firestore.collection("monthly_plans").document("p_c5")
                .update(mapOf("administrationId" to adminA, "version" to 3, "updatedAt" to FieldValue.serverTimestamp())).await()
        }.exceptionOrNull()
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(planAdminMutate))
    }

    // ==================== D. ROLE REGRESSION ====================

    @Test(timeout = 60_000L)
    fun d1_roleRegression_generalAdminUpdateAndForeignOldLockComparison() = runEmulatorTest {
        clientB.ensureAndSignIn(adminEmail)
        val plan = MonthlyPlan("p_d1", 5, 2026, adminA, supAEmp, MonthlyPlanStatus.DRAFT, 1, null, adminEmp, 1_000L, 1_000L)
        val asg = PlanAssignment("a_d1", plan.planId, adminA, supAEmp, instA1, d1Morning, PlanAssignmentStatus.UPCOMING, 1, null, 1_000L)
        val lock5 = mpLockId(adminA, supAEmp, 2026, 5)
        val lock6 = mpLockId(adminA, supAEmp, 2026, 6)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(lock5, plan.planId, adminA, supAEmp, 2026, 5)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(asLockId(adminA, supAEmp, instA1, d1Morning), asg.assignmentId, adminA, supAEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(plan.planId, instA1), asg.assignmentId, plan.planId, adminA, supAEmp, instA1)

        val movePlan = clientB.planRemote(gwB, adminUid, adminEmail).updateMonthlyPlan(plan.copy(month = 6), expectedVersion = 1)
        assertTrue("GENERAL_ADMIN plan move failed: ${movePlan.exceptionOrNull()}", movePlan.isSuccess)
        assertTrue(gwB.txMonthlyPlanLockGets.get() > 0)
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock5"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock6"), "active"))

        val moveAsg = clientB.assignmentRemote(gwB, adminUid, adminEmail).updateAssignment(asg.copy(schoolId = instA2, targetDate = d2), expectedVersion = 1)
        assertTrue("GENERAL_ADMIN assignment move failed: ${moveAsg.exceptionOrNull()}", moveAsg.isSuccess)
        assertTrue(gwB.txAssignmentLockGets.get() > 0)
        assertTrue(gwB.txPlanSchoolLockGets.get() > 0)

        // Foreign old lock: restored pre-Phase-3 behavior permits GENERAL_ADMIN vacating without touching foreign lock
        val foreignPlan = plan.copy(planId = "p_d1_foreign", month = 6)
        val lock7 = mpLockId(adminA, supAEmp, 2026, 7)
        EmulatorRestAdmin.seedMonthlyPlan(foreignPlan)
        EmulatorRestAdmin.seedMonthlyPlanLock(lock6, foreignPlan.planId, adminA, supAEmp, 2026, 6, active = true)
        val clientVacate = clientB.planRemote(gwB, adminUid, adminEmail).updateMonthlyPlan(plan.copy(month = 7), expectedVersion = 2)
        assertTrue(
            "Expected GENERAL_ADMIN client to vacate foreign-owned old lock cleanly, got ${clientVacate.exceptionOrNull()}",
            clientVacate.isSuccess
        )
        assertEquals(7L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_d1"), "month"))
        assertEquals("p_d1_foreign", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock6"), "planId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock6"), "active"))
        assertEquals("p_d1", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock7"), "planId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock7"), "active"))
    }

    @Test(timeout = 60_000L)
    fun d2_roleRegression_administrationManagerUpdateAndForeignOldLockVacatedSafely() = runEmulatorTest {
        clientB.ensureAndSignIn(mgrAEmail)
        val plan = MonthlyPlan("p_d2", 4, 2026, adminA, supAEmp, MonthlyPlanStatus.DRAFT, 1, null, mgrAEmp, 1_000L, 1_000L)
        val lock4 = mpLockId(adminA, supAEmp, 2026, 4)
        val lock3 = mpLockId(adminA, supAEmp, 2026, 3)
        val lock2 = mpLockId(adminA, supAEmp, 2026, 2)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(lock4, plan.planId, adminA, supAEmp, 2026, 4)

        val movePlan = clientB.planRemote(gwB, mgrAUid, mgrAEmail).updateMonthlyPlan(plan.copy(month = 3), expectedVersion = 1)
        assertTrue("ADMINISTRATION_MANAGER plan move failed: ${movePlan.exceptionOrNull()}", movePlan.isSuccess)
        assertTrue(gwB.txMonthlyPlanLockGets.get() > 0)
        assertEquals(false, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock4"), "active"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock3"), "active"))

        val foreignPlan = plan.copy(planId = "p_d2_foreign", month = 3)
        EmulatorRestAdmin.seedMonthlyPlan(foreignPlan)
        EmulatorRestAdmin.seedMonthlyPlanLock(lock3, foreignPlan.planId, adminA, supAEmp, 2026, 3, active = true)
        val vacateRes = clientB.planRemote(gwB, mgrAUid, mgrAEmail).updateMonthlyPlan(plan.copy(month = 2), expectedVersion = 2)
        assertTrue("Expected ADMINISTRATION_MANAGER to vacate foreign old lock cleanly, got ${vacateRes.exceptionOrNull()}", vacateRes.isSuccess)
        assertEquals(2L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_d2"), "month"))
        assertEquals("p_d2_foreign", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock3"), "planId"))
        assertEquals(true, EmulatorRestAdmin.fieldBool(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock3"), "active"))
        assertEquals("p_d2", EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plan_locks/$lock2"), "planId"))
    }

    // ==================== E. PHASE 4.1 NEGATIVE AUTH, PREFLIGHT-MISS, AND ADMIN RACE ====================

    @Test(timeout = 60_000L)
    fun e1_negativeAuth_deactivatedNonOwnerAndSupervisor_returnPermissionExceptionNotConflict() = runEmulatorTest {
        val plan = zonePlan("p_e1", month = 9)
        val asg = zoneAsg("a_e1", plan.planId, schoolId = instA1, adminId = adminA, targetDate = d1Morning)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(mpLockId(zone, gsupEmp, 2026, 9), plan.planId, zone, gsupEmp, 2026, 9)
        EmulatorRestAdmin.seedAssignment(asg)
        EmulatorRestAdmin.seedAssignmentLock(asLockId(adminA, gsupEmp, instA1, d1Morning), asg.assignmentId, adminA, gsupEmp, instA1, d1Morning)
        EmulatorRestAdmin.seedPlanSchoolLock(psLockId(plan.planId, instA1), asg.assignmentId, plan.planId, adminA, gsupEmp, instA1)

        // 1. Ordinary SUPERVISOR
        clientB.ensureAndSignIn(supAEmail)
        val supPlanRes = clientB.planRemote(gwB, supAUid, supAEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1)
        val supAsgRes = clientB.assignmentRemote(gwB, supAUid, supAEmail).updateAssignment(asg.copy(targetDate = d2), expectedVersion = 1)
        assertTrue(supPlanRes.exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(supAsgRes.exceptionOrNull() is PlanRemotePermissionException)

        // 2. Non-owner GENERAL_SUPERVISOR
        clientB.ensureAndSignIn(gsup2Email)
        val otherGsupPlan = clientB.planRemote(gwB, gsup2Uid, gsup2Email).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1)
        val otherGsupAsg = clientB.assignmentRemote(gwB, gsup2Uid, gsup2Email).updateAssignment(asg.copy(targetDate = d2), expectedVersion = 1)
        assertTrue(otherGsupPlan.exceptionOrNull() is PlanRemotePermissionException)
        assertTrue(otherGsupAsg.exceptionOrNull() is PlanRemotePermissionException)

        // 3. Mid-flight deactivation of owner GENERAL_SUPERVISOR after verifyCallerFromServer & preflight
        gwA.resetTracking()
        gwA.onBeforeRunTransaction = {
            EmulatorRestAdmin.seedUser(gsupUid, gsupEmp, UserRole.GENERAL_SUPERVISOR, zone, gsupEmail, EmulatorRestAdmin.nowMinusIso(), isActive = false)
        }
        val midDeactivated = clientA.assignmentRemote(gwA, gsupUid, gsupEmail).updateAssignment(asg.copy(targetDate = d2), expectedVersion = 1)
        assertTrue("Expected PlanRemotePermissionException on mid-flight deactivation, got ${midDeactivated.exceptionOrNull()}", midDeactivated.exceptionOrNull() is PlanRemotePermissionException)
        assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, firestoreCodeOf(gwA.lastTransactionError.get()))

        // 4. Already deactivated caller
        gwA.onBeforeRunTransaction = null
        val inactiveRes = clientA.planRemote(gwA, gsupUid, gsupEmail).updateMonthlyPlan(plan.copy(month = 10), expectedVersion = 1)
        assertTrue(inactiveRes.exceptionOrNull() is PlanRemotePermissionException)
    }

    @Test(timeout = 60_000L)
    fun e2_preflightMiss_missingAndOtherSupervisorAssignment_returnNeutralNonDisclosingConflict() = runEmulatorTest {
        val otherPlan = MonthlyPlan("p_e2_other", 9, 2026, zone, gsup2Emp, MonthlyPlanStatus.DRAFT, 1, null, gsup2Emp, 1_000L, 1_000L)
        val otherAsg = PlanAssignment("a_e2_other", otherPlan.planId, adminB, gsup2Emp, instB1, d1Morning, PlanAssignmentStatus.UPCOMING, 1, null, 1_000L)
        EmulatorRestAdmin.seedMonthlyPlan(otherPlan)
        EmulatorRestAdmin.seedAssignment(otherAsg)

        val remote = clientA.assignmentRemote(gwA, gsupUid, gsupEmail)

        val missingRes = remote.updateAssignment(
            zoneAsg("a_e2_missing", "p_e2_missing", schoolId = instA1, adminId = adminA, targetDate = d1Morning),
            expectedVersion = 1
        )
        assertTrue("Expected neutral conflict for missing assignment, got ${missingRes.exceptionOrNull()}", missingRes.exceptionOrNull() is PlanRemoteConflictException)

        val otherSupRes = remote.updateAssignment(
            zoneAsg(otherAsg.assignmentId, otherPlan.planId, schoolId = instA1, adminId = adminA, targetDate = d1Morning),
            expectedVersion = 1
        )
        val otherSupErr = otherSupRes.exceptionOrNull()
        assertTrue("Expected neutral conflict for other supervisor's assignment, got $otherSupErr", otherSupErr is PlanRemoteConflictException)
        assertEquals(missingRes.exceptionOrNull()?.message, otherSupErr?.message)
        assertFalse(otherSupErr?.message?.contains(adminB) == true)
        assertFalse(otherSupErr?.message?.contains(gsup2Emp) == true)
    }

    @Test(timeout = 60_000L)
    fun e3_preflightMiss_tamperedPlanId_returnsValidationException() = runEmulatorTest {
        val plan = zonePlan("p_e3_real", month = 9)
        val asg = zoneAsg("a_e3", plan.planId, schoolId = instA1, adminId = adminA, targetDate = d1Morning)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedAssignment(asg)

        val tampered = clientA.assignmentRemote(gwA, gsupUid, gsupEmail)
            .updateAssignment(asg.copy(planId = "p_e3_fake"), expectedVersion = 1)
        assertTrue("Expected PlanRemoteValidationException for tampered planId, got ${tampered.exceptionOrNull()}", tampered.exceptionOrNull() is PlanRemoteValidationException)
        assertEquals(plan.planId, EmulatorRestAdmin.fieldString(EmulatorRestAdmin.getDocFieldsOrNull("plan_assignments/a_e3"), "planId"))
    }

    @Test(timeout = 60_000L)
    fun e4_adminManagerConcurrentPlanUpdate_loserReceivesConflictAndCrossAdminDeniedForOtherManager() = runEmulatorTest {
        clientA.ensureAndSignIn(mgrAEmail)
        clientB.ensureAndSignIn(mgrAEmail)
        val plan = MonthlyPlan("p_e4", 4, 2026, adminA, supAEmp, MonthlyPlanStatus.DRAFT, 1, null, mgrAEmp, 1_000L, 1_000L)
        EmulatorRestAdmin.seedMonthlyPlan(plan)
        EmulatorRestAdmin.seedMonthlyPlanLock(mpLockId(adminA, supAEmp, 2026, 4), plan.planId, adminA, supAEmp, 2026, 4)

        val arrived = AtomicInteger(0)
        val go = CompletableDeferred<Unit>()
        suspend fun barrier() { if (arrived.incrementAndGet() == 2) go.complete(Unit) else go.await() }
        gwA.onBeforeRunTransaction = { barrier() }
        gwB.onBeforeRunTransaction = { barrier() }

        val (r1, r2) = coroutineScope {
            val j1 = async(Dispatchers.IO) {
                clientA.planRemote(gwA, mgrAUid, mgrAEmail).updateMonthlyPlan(plan.copy(month = 5), expectedVersion = 1, historyId = "h_e4_1")
            }
            val j2 = async(Dispatchers.IO) {
                clientB.planRemote(gwB, mgrAUid, mgrAEmail).updateMonthlyPlan(plan.copy(month = 6), expectedVersion = 1, historyId = "h_e4_2")
            }
            j1.await() to j2.await()
        }

        assertEquals(1, listOf(r1, r2).count { it.isSuccess })
        assertEquals(1, listOf(r1, r2).count { it.exceptionOrNull() is PlanRemoteConflictException })
        assertEquals(2L, EmulatorRestAdmin.fieldLong(EmulatorRestAdmin.getDocFieldsOrNull("monthly_plans/p_e4"), "version"))

        // Cross-admin plan update by ADMINISTRATION_MANAGER remains PlanRemotePermissionException
        val foreignAdminPlan = MonthlyPlan("p_e4_b", 4, 2026, adminB, supAEmp, MonthlyPlanStatus.DRAFT, 1, null, adminEmp, 1_000L, 1_000L)
        EmulatorRestAdmin.seedMonthlyPlan(foreignAdminPlan)
        gwB.onBeforeRunTransaction = null
        val crossAdminRes = clientB.planRemote(gwB, mgrAUid, mgrAEmail).updateMonthlyPlan(foreignAdminPlan.copy(month = 5), expectedVersion = 1)
        assertTrue(crossAdminRes.exceptionOrNull() is PlanRemotePermissionException)
    }
}
