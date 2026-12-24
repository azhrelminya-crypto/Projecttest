package com.example.presentation.admin

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.example.domain.model.Administration
import com.example.domain.model.OrgConstants
import com.example.domain.model.UserRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AddSupervisorDialogTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val administrations = listOf(
        Administration("Dewan", "ديوان عام المنطقة", "مدير أ", "01000000001", true),
        Administration("admin_mallawi", "إدارة ملوي", "مدير ب", "01000000002", true)
    )

    private data class Submission(
        val employeeId: String,
        val fullName: String,
        val administrationId: String,
        val password: String,
        val specialization: String?,
        val phone: String?,
        val role: UserRole
    )

    @Test
    fun `blocks_submission_without_explicit_role_selection_and_without_admin_selection`() {
        var submission: Submission? = null

        composeRule.setContent {
            MaterialTheme {
                AddSupervisorDialog(
                    administrations = administrations,
                    isCreating = false,
                    serverError = null,
                    onDismiss = {},
                    onCreate = { id, name, adminId, pass, spec, phone, role ->
                        submission = Submission(id, name, adminId, pass, spec, phone, role)
                    }
                )
            }
        }

        // Fill valid credentials without picking a role
        composeRule.onNodeWithTag("supervisor_employee_id_input").performScrollTo().performTextInput("sup301")
        composeRule.onNodeWithTag("supervisor_full_name_input").performScrollTo().performTextInput("أحمد علي")
        composeRule.onNodeWithTag("supervisor_password_input").performScrollTo().performTextInput("Secret123")
        composeRule.onNodeWithTag("save_supervisor_button").performClick()

        composeRule.onNodeWithTag("supervisor_role_error").performScrollTo().assertIsDisplayed()
        assertNull(submission)

        // Now pick regular SUPERVISOR without picking an administration
        composeRule.onNodeWithTag("supervisor_role_regular_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("save_supervisor_button").performClick()

        composeRule.onNodeWithTag("supervisor_admin_error").performScrollTo().assertIsDisplayed()
        assertNull(submission)
    }

    @Test
    fun `general_supervisor_role_survives_config_change_and_submits_zone_binding_matching_summary`() {
        val restorationTester = StateRestorationTester(composeRule)
        var submission: Submission? = null

        restorationTester.setContent {
            MaterialTheme {
                AddSupervisorDialog(
                    administrations = administrations,
                    isCreating = false,
                    serverError = null,
                    onDismiss = {},
                    onCreate = { id, name, adminId, pass, spec, phone, role ->
                        submission = Submission(id, name, adminId, pass, spec, phone, role)
                    }
                )
            }
        }

        // Select GENERAL_SUPERVISOR
        composeRule.onNodeWithTag("supervisor_role_general_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("general_supervisor_zone_field").performScrollTo().assertIsDisplayed()

        // Simulate configuration change / state save & restore
        restorationTester.emulateSavedInstanceStateRestore()

        // Role and zone binding must remain GENERAL_SUPERVISOR / MINYA_AZHARI_ZONE
        composeRule.onNodeWithTag("general_supervisor_zone_field").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("supervisor_summary_role").performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(UserRole.GENERAL_SUPERVISOR.name, substring = true)
        composeRule.onNodeWithTag("supervisor_summary_admin").performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(OrgConstants.MINYA_AZHARI_ZONE_NAME, substring = true)
            .assertTextContains(OrgConstants.MINYA_AZHARI_ZONE_ID, substring = true)

        composeRule.onNodeWithTag("supervisor_employee_id_input").performScrollTo().performTextInput("gsup901")
        composeRule.onNodeWithTag("supervisor_full_name_input").performScrollTo().performTextInput("محمد الموجه العام")
        composeRule.onNodeWithTag("supervisor_password_input").performScrollTo().performTextInput("Secret123")
        composeRule.onNodeWithTag("save_supervisor_button").performClick()

        val saved = submission
        assertEquals("gsup901", saved?.employeeId)
        assertEquals(UserRole.GENERAL_SUPERVISOR, saved?.role)
        assertEquals(OrgConstants.MINYA_AZHARI_ZONE_ID, saved?.administrationId)
    }

    @Test
    fun `regular_supervisor_retains_selected_admin_across_config_change_and_matches_summary`() {
        val restorationTester = StateRestorationTester(composeRule)
        var submission: Submission? = null

        restorationTester.setContent {
            MaterialTheme {
                AddSupervisorDialog(
                    administrations = administrations,
                    isCreating = false,
                    serverError = null,
                    onDismiss = {},
                    onCreate = { id, name, adminId, pass, spec, phone, role ->
                        submission = Submission(id, name, adminId, pass, spec, phone, role)
                    }
                )
            }
        }

        // Explicitly select SUPERVISOR and the SECOND administration (admin_mallawi), not Dewan
        composeRule.onNodeWithTag("supervisor_role_regular_chip").performScrollTo().performClick()
        composeRule.onNodeWithTag("supervisor_admin_dropdown").performScrollTo().performClick()
        composeRule.onNodeWithTag("supervisor_admin_option_admin_mallawi").performClick()

        // Simulate configuration change / state save & restore
        restorationTester.emulateSavedInstanceStateRestore()

        // Must preserve SUPERVISOR and admin_mallawi without reverting to Dewan
        composeRule.onNodeWithTag("supervisor_summary_role").performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(UserRole.SUPERVISOR.name, substring = true)
        composeRule.onNodeWithTag("supervisor_summary_admin").performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("إدارة ملوي", substring = true)
            .assertTextContains("admin_mallawi", substring = true)

        composeRule.onNodeWithTag("supervisor_employee_id_input").performScrollTo().performTextInput("sup902")
        composeRule.onNodeWithTag("supervisor_full_name_input").performScrollTo().performTextInput("خالد الموجه")
        composeRule.onNodeWithTag("supervisor_password_input").performScrollTo().performTextInput("Secret123")
        composeRule.onNodeWithTag("save_supervisor_button").performClick()

        val saved = submission
        assertEquals("sup902", saved?.employeeId)
        assertEquals(UserRole.SUPERVISOR, saved?.role)
        assertEquals("admin_mallawi", saved?.administrationId)
    }
}
