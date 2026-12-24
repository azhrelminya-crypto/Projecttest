package com.example

import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanRemoteValidationException
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawAssignmentLockDocument
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawMonthlyPlanLockDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawSchoolReference
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.UserRole
import com.example.security.PlanValidationError
import com.example.security.RemoteUserSnapshotData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PlanDiagnosticInstrumentationTest {

    private class FakeTransactionScope(
        var users: MutableMap<String, RemoteUserSnapshotData> = mutableMapOf(),
        var plans: MutableMap<String, RawMonthlyPlanDocument> = mutableMapOf(),
        var administrations: MutableMap<String, RawAdministrationReference> = mutableMapOf(),
        var schools: MutableMap<String, RawSchoolReference> = mutableMapOf()
    ) : PlanTransactionScope {
        override fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument? = plans[planId]
        override fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument? = null
        override fun getPlanHistory(historyId: String): RawPlanHistoryDocument? = null
        override fun getAssignmentLock(lockId: String): RawAssignmentLockDocument? = null
        override fun setAssignmentLock(lockId: String, data: Map<String, Any>) {}
        override fun getMonthlyPlanLock(lockId: String): RawMonthlyPlanLockDocument? = null
        override fun setMonthlyPlanLock(lockId: String, data: Map<String, Any>) {}
        override fun getAdministration(administrationId: String): RawAdministrationReference =
            administrations[administrationId] ?: RawAdministrationReference(false, null, null)
        override fun getUser(employeeId: String): RemoteUserSnapshotData =
            users[employeeId] ?: RemoteUserSnapshotData(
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
        override fun getSchool(schoolId: String): RawSchoolReference =
            schools[schoolId] ?: RawSchoolReference(false, null, null, null)
        override fun setMonthlyPlan(planId: String, data: Map<String, Any>) {}
        override fun updateMonthlyPlan(planId: String, data: Map<String, Any>) {}
        override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {}
        override fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>) {}
        override fun setPlanHistory(historyId: String, data: Map<String, Any>) {}
    }

    private fun createValidSupervisorSnapshot(
        empId: String = "sup001",
        adminId: String = "admin_east",
        role: String = UserRole.SUPERVISOR.name,
        isActive: Boolean = true,
        isApproved: Boolean = true
    ): RemoteUserSnapshotData {
        return RemoteUserSnapshotData(
            exists = true,
            uid = "uid_$empId",
            employeeId = empId,
            fullName = "Supervisor Test",
            roleRaw = role,
            administrationId = adminId,
            specialization = "General",
            phone = "01000000000",
            internalEmail = "emp.$empId@system.internal",
            isActive = isActive,
            isApproved = isApproved,
            rawCreatedAt = com.google.firebase.Timestamp.now()
        )
    }

    @Test
    fun validateSupervisorInTransaction_documentMissing_reportsDiagnosticReason() {
        val scope = FakeTransactionScope()
        try {
            PlanFirestoreSupport.validateSupervisorInTransaction(scope, "missing_sup", "admin_east")
            fail("Expected PlanRemoteValidationException")
        } catch (e: PlanRemoteValidationException) {
            assertEquals("SUPERVISOR_DOCUMENT_MISSING", e.diagnosticReason)
            assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), e.validationErrors)
            assertEquals("حساب الموجه المحدد غير موجود على الخادم.", e.message)
        }
    }

    @Test
    fun validateSupervisorInTransaction_profileInvalid_reportsDiagnosticReason() {
        val scope = FakeTransactionScope(
            users = mutableMapOf(
                "sup_incomplete" to RemoteUserSnapshotData(
                    exists = true,
                    uid = "",
                    employeeId = "sup_incomplete",
                    fullName = "Incomplete",
                    roleRaw = "SUPERVISOR",
                    administrationId = "admin_east",
                    specialization = null,
                    phone = null,
                    internalEmail = null,
                    isActive = true,
                    isApproved = true,
                    rawCreatedAt = null
                )
            )
        )
        try {
            PlanFirestoreSupport.validateSupervisorInTransaction(scope, "sup_incomplete", "admin_east")
            fail("Expected PlanRemoteValidationException")
        } catch (e: PlanRemoteValidationException) {
            assertEquals("SUPERVISOR_PROFILE_INVALID", e.diagnosticReason)
            assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), e.validationErrors)
        }
    }

    @Test
    fun validateSupervisorInTransaction_roleMismatch_reportsDiagnosticReason() {
        val scope = FakeTransactionScope(
            users = mutableMapOf(
                "mgr001" to createValidSupervisorSnapshot(
                    empId = "mgr001",
                    adminId = "admin_east",
                    role = UserRole.ADMINISTRATION_MANAGER.name
                )
            )
        )
        try {
            PlanFirestoreSupport.validateSupervisorInTransaction(scope, "mgr001", "admin_east")
            fail("Expected PlanRemoteValidationException")
        } catch (e: PlanRemoteValidationException) {
            assertEquals("SUPERVISOR_ROLE_MISMATCH", e.diagnosticReason)
            assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), e.validationErrors)
            assertEquals("الموجه المحدد لا يتبع الإدارة نفسها أو لا يحمل دور موجه نشط ومعتمد.", e.message)
        }
    }

    @Test
    fun validateSupervisorInTransaction_administrationMismatch_reportsDiagnosticReason() {
        val scope = FakeTransactionScope(
            users = mutableMapOf(
                "sup001" to createValidSupervisorSnapshot(
                    empId = "sup001",
                    adminId = "admin_west" // Mismatch with expected "admin_east"
                )
            )
        )
        try {
            PlanFirestoreSupport.validateSupervisorInTransaction(scope, "sup001", "admin_east")
            fail("Expected PlanRemoteValidationException")
        } catch (e: PlanRemoteValidationException) {
            assertEquals("SUPERVISOR_ADMINISTRATION_MISMATCH", e.diagnosticReason)
            assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), e.validationErrors)
            assertEquals("الموجه المحدد لا يتبع الإدارة نفسها أو لا يحمل دور موجه نشط ومعتمد.", e.message)
        }
    }

    @Test
    fun validateSupervisorInTransaction_inactive_reportsDiagnosticReason() {
        val scope = FakeTransactionScope(
            users = mutableMapOf(
                "sup001" to createValidSupervisorSnapshot(
                    empId = "sup001",
                    adminId = "admin_east",
                    isActive = false
                )
            )
        )
        try {
            PlanFirestoreSupport.validateSupervisorInTransaction(scope, "sup001", "admin_east")
            fail("Expected PlanRemoteValidationException")
        } catch (e: PlanRemoteValidationException) {
            assertEquals("SUPERVISOR_INACTIVE", e.diagnosticReason)
            assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), e.validationErrors)
            assertEquals("حساب الموجه غير نشط أو غير معتمد أو بياناته غير صالحة.", e.message)
        }
    }

    @Test
    fun validateSupervisorInTransaction_notApproved_reportsDiagnosticReason() {
        val scope = FakeTransactionScope(
            users = mutableMapOf(
                "sup001" to createValidSupervisorSnapshot(
                    empId = "sup001",
                    adminId = "admin_east",
                    isApproved = false
                )
            )
        )
        try {
            PlanFirestoreSupport.validateSupervisorInTransaction(scope, "sup001", "admin_east")
            fail("Expected PlanRemoteValidationException")
        } catch (e: PlanRemoteValidationException) {
            assertEquals("SUPERVISOR_NOT_APPROVED", e.diagnosticReason)
            assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), e.validationErrors)
            assertEquals("حساب الموجه غير نشط أو غير معتمد أو بياناته غير صالحة.", e.message)
        }
    }

    @Test
    fun validateSupervisorInTransaction_valid_succeedsWithoutException() {
        val scope = FakeTransactionScope(
            users = mutableMapOf(
                "sup001" to createValidSupervisorSnapshot(
                    empId = "sup001",
                    adminId = "admin_east",
                    isActive = true,
                    isApproved = true
                )
            )
        )
        // Should succeed without throwing
        PlanFirestoreSupport.validateSupervisorInTransaction(scope, "sup001", "admin_east")
    }

    @Test
    fun mapSanitizedException_preservesDiagnosticReasonAndValidationErrors() {
        val original = PlanRemoteValidationException(
            message = "الموجه المحدد لا يتبع الإدارة نفسها أو لا يحمل دور موجه نشط ومعتمد.",
            validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID),
            diagnosticReason = "SUPERVISOR_ADMINISTRATION_MISMATCH"
        )
        val wrapped = RuntimeException("Outer transaction crash", original)

        val result = PlanFirestoreSupport.mapSanitizedException(wrapped, "التكليف")
        assertTrue(result is PlanRemoteValidationException)
        val mapped = result as PlanRemoteValidationException
        assertEquals("SUPERVISOR_ADMINISTRATION_MISMATCH", mapped.diagnosticReason)
        assertEquals(listOf(PlanValidationError.INVALID_SUPERVISOR_ID), mapped.validationErrors)
        assertEquals(original.message, mapped.message)
    }
}
