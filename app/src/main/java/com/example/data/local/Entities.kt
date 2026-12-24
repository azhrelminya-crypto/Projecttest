package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "users")
data class UserEntity(
    @PrimaryKey val employeeId: String,
    val uid: String,
    val fullName: String,
    val role: String,
    val administrationId: String,
    val specialization: String?,
    val phone: String?,
    val internalEmail: String,
    val isActive: Boolean,
    val isApproved: Boolean,
    val createdAt: Long
)

@Entity(tableName = "administrations")
data class AdministrationEntity(
    @PrimaryKey val administrationId: String,
    val name: String,
    val managerName: String,
    val contactInfo: String,
    val isActive: Boolean
)

@Entity(tableName = "schools")
data class SchoolEntity(
    @PrimaryKey val schoolId: String,
    val name: String,
    val type: String,
    val administrationId: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val isActive: Boolean
)

@Entity(tableName = "monthly_plans")
data class MonthlyPlanEntity(
    @PrimaryKey val planId: String,
    val month: Int,
    val year: Int,
    val administrationId: String,
    val supervisorId: String,
    val status: String,
    val version: Int,
    val adminNotes: String?,
    val createdBy: String? = null,
    val createdAt: Long? = null,
    val updatedAt: Long? = null
)

@Entity(tableName = "plan_assignments")
data class PlanAssignmentEntity(
    @PrimaryKey val assignmentId: String,
    val planId: String,
    val administrationId: String? = null,
    val supervisorId: String? = null,
    val schoolId: String,
    val targetDate: Long,
    val status: String,
    val version: Int? = null,
    val completedVisitId: String? = null,
    val updatedAt: Long? = null
)

@Entity(tableName = "plan_history")
data class PlanHistoryEntity(
    @PrimaryKey val historyId: String,
    val planId: String,
    val administrationId: String,
    val action: String,
    val performedBy: String,
    val details: String,
    val createdAt: Long
)

@Entity(tableName = "visits")
data class VisitEntity(
    @PrimaryKey val visitId: String,
    val uid: String?,
    val employeeId: String,
    val supervisorName: String,
    val administrationId: String,
    val schoolId: String,
    val schoolName: String,
    val planId: String,
    val assignmentId: String?,
    val visitDate: Long,
    val latitude: Double,
    val longitude: Double,
    val gpsAccuracyMeters: Float,
    val googleMapsUrl: String,
    val notes: String,
    val status: String?,
    val isExempted: Boolean?,
    val createdAt: Long?,
    val syncStatus: String
)

@Entity(tableName = "visit_approvals")
data class VisitApprovalEntity(
    @PrimaryKey val visitId: String,
    val assignmentId: String,
    val planId: String,
    val schoolId: String,
    val supervisorId: String,
    val administrationId: String,
    val decision: String,
    val notes: String?,
    val approvedBy: String,
    val approvedByUid: String,
    val approvedByRole: String,
    val createdAt: Long
)

@Entity(tableName = "sync_queue")
data class SyncQueueEntity(
    @PrimaryKey val queueId: String,
    val operationType: String,
    val entityType: String,
    val payloadJson: String,
    val retryCount: Int,
    val createdAt: Long
)
