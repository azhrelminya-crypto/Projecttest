package com.example

import com.example.domain.model.MonthlyPlan
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitStatus
import com.example.presentation.admin.ReportsUiState
import org.junit.Assert.assertEquals
import org.junit.Test

class ReportsUnitTest {

    @Test
    fun testStatisticsCalculationAndFilteringLogic() {
        val admin = User(
            uid = "admin_uid",
            employeeId = "admin01",
            fullName = "مدير عام",
            role = UserRole.GENERAL_ADMIN,
            administrationId = "ALL",
            specialization = null,
            phone = null,
            internalEmail = "emp.admin01@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = 1000L
        )

        val plans = listOf(
            MonthlyPlan("p1", 5, 2026, "admin_a", "sup1", MonthlyPlanStatus.APPROVED, 1, null, "admin01", 1000L, 1000L),
            MonthlyPlan("p2", 6, 2026, "admin_b", "sup2", MonthlyPlanStatus.PENDING_APPROVAL, 1, null, "admin01", 1000L, 1000L),
            MonthlyPlan("p3", 7, 2026, "admin_a", "sup1", MonthlyPlanStatus.DRAFT, 1, null, "admin01", 1000L, 1000L)
        )

        val visits = listOf(
            Visit("v1", "uid1", "sup1", "موجه 1", "admin_a", "sch1", "مدرسة الفلاح", "p1", "asg1", 1000L, 24.0, 45.0, 5f, "https://maps.google.com/?q=24,45", "ممتاز", VisitStatus.APPROVED, false, 1000L, "SYNCED"),
            Visit("v2", "uid2", "sup2", "موجه 2", "admin_b", "sch2", "مدرسة النور", "p2", "asg2", 1000L, 24.1, 45.1, 5f, "https://maps.google.com/?q=24,45", "جيد", VisitStatus.SUBMITTED, false, 1000L, "PENDING")
        )

        val state = ReportsUiState(
            currentUser = admin,
            plans = plans,
            visits = visits
        )

        val approvedPlansCount = state.plans.count { it.status == MonthlyPlanStatus.APPROVED }
        val pendingPlansCount = state.plans.count { it.status == MonthlyPlanStatus.PENDING_APPROVAL || it.status == MonthlyPlanStatus.DRAFT }
        val approvedVisitsCount = state.visits.count { it.status == VisitStatus.APPROVED }
        val pendingVisitsCount = state.visits.count { it.status == VisitStatus.SUBMITTED }

        assertEquals(3, state.plans.size)
        assertEquals(2, state.visits.size)
        assertEquals(1, approvedPlansCount)
        assertEquals(2, pendingPlansCount)
        assertEquals(1, approvedVisitsCount)
        assertEquals(1, pendingVisitsCount)
    }
}
