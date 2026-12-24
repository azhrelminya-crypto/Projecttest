package com.example

import com.example.data.remote.OperationType
import com.example.data.remote.extractTargetCollection
import com.example.data.remote.handleFirestoreError
import com.example.data.remote.sanitizeErrorCode
import com.example.data.remote.PlanRemoteValidationException
import com.example.security.PlanValidationError
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirestoreErrorHandlerTest {

    @Test
    fun extractTargetCollection_stripsAllDocumentIdsAndSubpaths() {
        assertEquals("users", extractTargetCollection("users/supa001"))
        assertEquals("visits", extractTargetCollection("/visits/visit_12345/evidence"))
        assertEquals("schools", extractTargetCollection("schools/school_east_01"))
        assertEquals("visit_approvals", extractTargetCollection("/visit_approvals/visit_999"))
        assertEquals("unknown", extractTargetCollection(null))
        assertEquals("unknown", extractTargetCollection(""))
    }

    @Test
    fun sanitizeErrorCode_returnsStandardErrorName() {
        val customEx = IllegalStateException("Something failed with phone 01012345678 and id 99999")
        assertEquals("IllegalStateException", sanitizeErrorCode(customEx))
    }

    @Test
    fun handleFirestoreError_neverLogsOrOutputsPiiOrSensitiveData() {
        val sensitivePath = "users/emp_secret_99887766/sensitive_subdoc"
        val exceptionWithSensitiveData = RuntimeException(
            "Critical crash for UID uid_abcdef123456, email emp.hacker@system.internal, phone 01099887766"
        )

        val resultJsonString = handleFirestoreError(
            exception = exceptionWithSensitiveData,
            operationType = OperationType.GET,
            path = sensitivePath
        )

        val json = JSONObject(resultJsonString)

        // Must only contain safe fields
        assertTrue(json.has("code"))
        assertTrue(json.has("operationType"))
        assertTrue(json.has("collection"))
        assertTrue(json.has("authStatus"))

        // Assert strictly NO sensitive keys or values
        assertEquals("users", json.getString("collection"))
        assertEquals("RuntimeException", json.getString("code"))
        assertEquals("get", json.getString("operationType"))

        // Confirm absence of sensitive strings anywhere in the JSON output
        assertFalse(resultJsonString.contains("emp_secret_99887766"))
        assertFalse(resultJsonString.contains("sensitive_subdoc"))
        assertFalse(resultJsonString.contains("uid_abcdef123456"))
        assertFalse(resultJsonString.contains("emp.hacker@system.internal"))
        assertFalse(resultJsonString.contains("01099887766"))
    }

    @Test
    fun handleFirestoreError_includesDiagnosticReasonAndValidationErrorsForPlanValidationException() {
        val validationException = PlanRemoteValidationException(
            message = "الموجه المحدد لا يتبع الإدارة نفسها أو لا يحمل دور موجه نشط ومعتمد.",
            validationErrors = listOf(PlanValidationError.INVALID_SUPERVISOR_ID),
            diagnosticReason = "SUPERVISOR_ADMINISTRATION_MISMATCH"
        )

        val resultJsonString = handleFirestoreError(
            exception = validationException,
            operationType = OperationType.CREATE,
            path = "plan_assignments/asg_12345"
        )

        val json = JSONObject(resultJsonString)
        assertEquals("PlanRemoteValidationException", json.getString("code"))
        assertEquals("create", json.getString("operationType"))
        assertEquals("plan_assignments", json.getString("collection"))
        assertEquals("SUPERVISOR_ADMINISTRATION_MISMATCH", json.getString("diagnosticReason"))
        assertTrue(json.has("validationErrors"))
        assertEquals(1, json.getJSONArray("validationErrors").length())
        assertEquals("INVALID_SUPERVISOR_ID", json.getJSONArray("validationErrors").getString(0))
    }

    @Test
    fun handleFirestoreError_unwrapsCauseAndPreservesDiagnosticReason() {
        val rootValidationEx = PlanRemoteValidationException(
            message = "لا يمكن إضافة أو تعديل تكليفات على خطة منتهية أو ملغاة.",
            validationErrors = listOf(PlanValidationError.INVALID_PLAN_STATUS),
            diagnosticReason = "PLAN_STATUS_NOT_ASSIGNABLE"
        )
        val outerWrapper = RuntimeException("Transaction failed", rootValidationEx)

        val resultJsonString = handleFirestoreError(
            exception = outerWrapper,
            operationType = OperationType.CREATE,
            path = "plan_assignments/asg_999"
        )

        val json = JSONObject(resultJsonString)
        assertEquals("PLAN_STATUS_NOT_ASSIGNABLE", json.getString("diagnosticReason"))
        assertEquals("INVALID_PLAN_STATUS", json.getJSONArray("validationErrors").getString(0))
    }
}
