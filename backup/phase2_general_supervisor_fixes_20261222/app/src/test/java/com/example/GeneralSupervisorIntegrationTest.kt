package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AdministrationEntity
import com.example.data.local.AppDatabase
import com.example.data.local.SchoolEntity
import com.example.data.local.UserEntity
import com.example.data.location.DeviceLocationProvider
import com.example.data.location.LocationAcquisitionResult
import com.example.data.remote.AdministrationFirestoreGateway
import com.example.data.remote.AdministrationRemoteDataSource
import com.example.data.remote.MonthlyPlanRemoteDataSource
import com.example.data.remote.PlanAssignmentRemoteDataSource
import com.example.data.remote.PlanFirestoreGateway
import com.example.data.remote.PlanFirestoreSupport
import com.example.data.remote.PlanHistoryRemoteDataSource
import com.example.data.remote.PlanTransactionScope
import com.example.data.remote.RawAdministrationDocument
import com.example.data.remote.RawAdministrationReference
import com.example.data.remote.RawAssignmentLockDocument
import com.example.data.remote.RawAssignmentRelations
import com.example.data.remote.RawAssignmentVisitLockDocument
import com.example.data.remote.RawMonthlyPlanDocument
import com.example.data.remote.RawMonthlyPlanLockDocument
import com.example.data.remote.RawPlanAssignmentDocument
import com.example.data.remote.RawPlanHistoryDocument
import com.example.data.remote.RawSchoolDocument
import com.example.data.remote.RawSchoolReference
import com.example.data.remote.RawVisitApprovalDocument
import com.example.data.remote.RawVisitDocument
import com.example.data.remote.SchoolFirestoreGateway
import com.example.data.remote.SchoolRemoteDataSource
import com.example.data.remote.TrustedServerTimeProvider
import com.example.data.remote.TrustedServerTimeResult
import com.example.data.remote.UserDirectoryRemoteSource
import com.example.data.remote.VisitApprovalFirestoreGateway
import com.example.data.remote.VisitApprovalRemoteDataSource
import com.example.data.remote.VisitApprovalTransactionScope
import com.example.data.remote.VisitFirestoreGateway
import com.example.data.remote.VisitRemoteDataSource
import com.example.data.remote.VisitSyncEngine
import com.example.data.repository.MonthlyPlanRepositoryImpl
import com.example.data.repository.PlanAssignmentRepositoryImpl
import com.example.data.repository.PlanHistoryRepositoryImpl
import com.example.data.repository.SupervisionRepositoryImpl
import com.example.data.repository.UserRepositoryImpl
import com.example.domain.model.Administration
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.MonthlyPlanStatus
import com.example.domain.model.OrgConstants
import com.example.domain.model.PlanAssignmentStatus
import com.example.domain.model.School
import com.example.domain.model.ServerVerifiedUser
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.VisitApprovalDecision
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthRepository
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthSessionReadBlockReason
import com.example.domain.repository.AuthSessionSnapshot
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.domain.repository.SaveVisitResult
import com.example.domain.usecase.ChangeMonthlyPlanStatusUseCase
import com.example.domain.usecase.CreateMonthlyPlanUseCase
import com.example.domain.usecase.CreatePlanAssignmentUseCase
import com.example.domain.usecase.CreateSupervisorUseCase
import com.example.domain.usecase.FetchPlanAssignmentsForPlanUseCase
import com.example.domain.usecase.GetAdministrationsUseCase
import com.example.domain.usecase.GetSchoolsUseCase
import com.example.domain.usecase.GetUsersUseCase
import com.example.domain.usecase.ObserveMonthlyPlanByIdUseCase
import com.example.domain.usecase.ObserveMonthlyPlansUseCase
import com.example.domain.usecase.ObservePlanAssignmentsUseCase
import com.example.domain.usecase.ObservePlanHistoryUseCase
import com.example.domain.usecase.RefreshAdministrationsUseCase
import com.example.domain.usecase.RefreshMonthlyPlansUseCase
import com.example.domain.usecase.RefreshPlanAssignmentsUseCase
import com.example.domain.usecase.RefreshPlanHistoryUseCase
import com.example.domain.usecase.RefreshSchoolsUseCase
import com.example.domain.usecase.RefreshUsersUseCase
import com.example.domain.usecase.RefreshVisitsUseCase
import com.example.domain.usecase.SaveVisitUseCase
import com.example.domain.usecase.SubmitVisitDecisionUseCase
import com.example.domain.usecase.SyncPendingVisitsUseCase
import com.example.domain.usecase.UpdateMonthlyPlanUseCase
import com.example.domain.usecase.UpdatePlanAssignmentUseCase
import com.example.presentation.admin.ReportsViewModel
import com.example.presentation.admin.UsersViewModel
import com.example.presentation.plans.MonthlyPlansViewModel
import com.example.presentation.plans.PlanAssignmentsViewModel
import com.example.presentation.plans.PlanHistoryViewModel
import com.example.presentation.supervisor.SupervisorVisitsViewModel
import com.example.security.AccountCreationResult
import com.example.security.AdministrationValidationResult
import com.example.security.AdministrationValidator
import com.example.security.AuthAccountCreator
import com.example.security.DefaultSecondarySupervisorAuthProvisioner
import com.example.security.EmployeeIdAuthMapper
import com.example.security.PlanDateUtils
import com.example.security.PlanValidator
import com.example.security.ProvisionSupervisorParams
import com.example.security.ProvisionSupervisorResult
import com.example.security.RemoteUserSnapshotData
import com.example.security.SchoolValidationResult
import com.example.security.SchoolValidator
import com.example.security.SecondarySupervisorAuthProvisioner
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FieldValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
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
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeneralSupervisorIntegrationTest {

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private val now = System.currentTimeMillis()

    private val generalAdmin = User(
        uid = "uid_ga_001",
        employeeId = "ga001",
        fullName = "المدير العام",
        role = UserRole.GENERAL_ADMIN,
        administrationId = "ALL",
        specialization = null,
        phone = null,
        internalEmail = "emp.ga001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 100_000L
    )

    private val mgrAdminA = User(
        uid = "uid_mgra_001",
        employeeId = "mgra001",
        fullName = "مدير إدارة شمال المنيا",
        role = UserRole.ADMINISTRATION_MANAGER,
        administrationId = "admin_a",
        specialization = null,
        phone = null,
        internalEmail = "emp.mgra001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 100_000L
    )

    private val mgrAdminB = User(
        uid = "uid_mgrb_001",
        employeeId = "mgrb001",
        fullName = "مدير إدارة جنوب المنيا",
        role = UserRole.ADMINISTRATION_MANAGER,
        administrationId = "admin_b",
        specialization = null,
        phone = null,
        internalEmail = "emp.mgrb001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 100_000L
    )

    private val generalSupervisor = User(
        uid = "uid_gsup_001",
        employeeId = "gsup001",
        fullName = "الشيخ مصطفى الموجه العام",
        role = UserRole.GENERAL_SUPERVISOR,
        administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
        specialization = "علوم شرعية",
        phone = "01055551111",
        internalEmail = "emp.gsup001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 100_000L
    )

    private val regularSupervisorA = User(
        uid = "uid_supa_001",
        employeeId = "supa001",
        fullName = "موجه إدارة شمال",
        role = UserRole.SUPERVISOR,
        administrationId = "admin_a",
        specialization = "لغة عربية",
        phone = null,
        internalEmail = "emp.supa001@system.internal",
        isActive = true,
        isApproved = true,
        createdAt = now - 100_000L
    )

    private var activeSessionUser: User = generalSupervisor

    private val sessionProvider = object : AuthSessionProvider {
        override fun getCurrentSession(): AuthenticatedAuthSession =
            AuthenticatedAuthSession(activeSessionUser.uid, activeSessionUser.internalEmail, 1L)

        override fun getSessionSnapshot(): AuthSessionSnapshot =
            AuthSessionSnapshot.Authenticated(getCurrentSession())
    }

    private class FakePlanGateway : PlanFirestoreGateway {
        val users = mutableMapOf<String, RemoteUserSnapshotData>()
        val administrations = mutableMapOf<String, RawAdministrationReference>()
        val schools = mutableMapOf<String, RawSchoolReference>()
        val plans = linkedMapOf<String, RawMonthlyPlanDocument>()
        val assignments = linkedMapOf<String, RawPlanAssignmentDocument>()
        val histories = linkedMapOf<String, RawPlanHistoryDocument>()
        val assignmentLocks = linkedMapOf<String, RawAssignmentLockDocument>()
        val monthlyPlanLocks = linkedMapOf<String, RawMonthlyPlanLockDocument>()
        var clock = 1_785_100_000_000L

        override suspend fun getCallerProfileDocument(employeeId: String): RemoteUserSnapshotData {
            return users[employeeId] ?: error("Missing profile for $employeeId")
        }

        override suspend fun getMonthlyPlanDocument(planId: String): RawMonthlyPlanDocument? = plans[planId]

        override suspend fun listMonthlyPlanDocuments(
            administrationId: String?,
            supervisorId: String?
        ): List<RawMonthlyPlanDocument> = plans.values.filter {
            (administrationId == null || it.administrationId == administrationId) &&
                (supervisorId == null || it.supervisorId == supervisorId)
        }

        override suspend fun getPlanAssignmentDocument(assignmentId: String): RawPlanAssignmentDocument? =
            assignments[assignmentId]

        override suspend fun listPlanAssignmentDocuments(
            planId: String?,
            administrationId: String?,
            supervisorId: String?
        ): List<RawPlanAssignmentDocument> = assignments.values.filter {
            (planId == null || it.planId == planId) &&
                (administrationId == null || it.administrationId == administrationId) &&
                (supervisorId == null || it.supervisorId == supervisorId)
        }

        override suspend fun listPlanHistoryDocuments(
            planId: String?,
            administrationId: String?
        ): List<RawPlanHistoryDocument> = histories.values.filter {
            (planId == null || it.planId == planId) &&
                (administrationId == null || it.administrationId == administrationId)
        }

        override suspend fun <T> runTransaction(block: (PlanTransactionScope) -> T): T {
            fun resolveTs(raw: Any?): Any? =
                if (raw == FieldValue.serverTimestamp()) Timestamp(Date(++clock)) else raw

            val scope = object : PlanTransactionScope {
                override fun getMonthlyPlan(planId: String): RawMonthlyPlanDocument? = plans[planId]
                override fun getPlanAssignment(assignmentId: String): RawPlanAssignmentDocument? = assignments[assignmentId]
                override fun getPlanHistory(historyId: String): RawPlanHistoryDocument? = histories[historyId]
                override fun getAssignmentLock(lockId: String): RawAssignmentLockDocument? = assignmentLocks[lockId]
                override fun getMonthlyPlanLock(lockId: String): RawMonthlyPlanLockDocument? = monthlyPlanLocks[lockId]
                override fun getAdministration(administrationId: String): RawAdministrationReference =
                    administrations[administrationId] ?: RawAdministrationReference(false, null, null)

                override fun getUser(employeeId: String): RemoteUserSnapshotData =
                    users[employeeId] ?: RemoteUserSnapshotData(
                        exists = false, uid = null, employeeId = null, fullName = null,
                        roleRaw = null, administrationId = null, specialization = null,
                        phone = null, internalEmail = null, isActive = null, isApproved = null, rawCreatedAt = null
                    )

                override fun getSchool(schoolId: String): RawSchoolReference =
                    schools[schoolId] ?: RawSchoolReference(false, null, null, null)

                override fun setMonthlyPlan(planId: String, data: Map<String, Any>) {
                    plans[planId] = RawMonthlyPlanDocument(
                        documentId = planId,
                        planId = data["planId"] as? String,
                        monthRaw = data["month"],
                        yearRaw = data["year"],
                        administrationId = data["administrationId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        status = data["status"] as? String,
                        versionRaw = data["version"],
                        hasAdminNotesField = data.containsKey("adminNotes"),
                        adminNotesRaw = data["adminNotes"],
                        createdBy = data["createdBy"] as? String,
                        rawCreatedAt = resolveTs(data["createdAt"]),
                        rawUpdatedAt = resolveTs(data["updatedAt"])
                    )
                }

                override fun updateMonthlyPlan(planId: String, data: Map<String, Any>) {
                    val prev = plans[planId] ?: error("Missing $planId")
                    plans[planId] = prev.copy(
                        monthRaw = data["month"] ?: prev.monthRaw,
                        yearRaw = data["year"] ?: prev.yearRaw,
                        supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                        status = (data["status"] as? String) ?: prev.status,
                        versionRaw = data["version"] ?: prev.versionRaw,
                        adminNotesRaw = if (data.containsKey("adminNotes")) data["adminNotes"] else prev.adminNotesRaw,
                        hasAdminNotesField = prev.hasAdminNotesField || data.containsKey("adminNotes"),
                        rawUpdatedAt = resolveTs(data["updatedAt"])
                    )
                }

                override fun setPlanAssignment(assignmentId: String, data: Map<String, Any>) {
                    assignments[assignmentId] = RawPlanAssignmentDocument(
                        documentId = assignmentId,
                        assignmentId = data["assignmentId"] as? String,
                        planId = data["planId"] as? String,
                        administrationId = data["administrationId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        schoolId = data["schoolId"] as? String,
                        targetDateRaw = data["targetDate"],
                        status = data["status"] as? String,
                        versionRaw = data["version"],
                        hasCompletedVisitIdField = data.containsKey("completedVisitId"),
                        completedVisitIdRaw = data["completedVisitId"],
                        rawUpdatedAt = resolveTs(data["updatedAt"])
                    )
                }

                override fun updatePlanAssignment(assignmentId: String, data: Map<String, Any>) {
                    val prev = assignments[assignmentId] ?: error("Missing $assignmentId")
                    assignments[assignmentId] = prev.copy(
                        schoolId = (data["schoolId"] as? String) ?: prev.schoolId,
                        supervisorId = (data["supervisorId"] as? String) ?: prev.supervisorId,
                        targetDateRaw = data["targetDate"] ?: prev.targetDateRaw,
                        status = (data["status"] as? String) ?: prev.status,
                        versionRaw = data["version"] ?: prev.versionRaw,
                        hasCompletedVisitIdField = prev.hasCompletedVisitIdField || data.containsKey("completedVisitId"),
                        completedVisitIdRaw = if (data.containsKey("completedVisitId")) data["completedVisitId"] else prev.completedVisitIdRaw,
                        rawUpdatedAt = resolveTs(data["updatedAt"])
                    )
                }

                override fun setPlanHistory(historyId: String, data: Map<String, Any>) {
                    histories[historyId] = RawPlanHistoryDocument(
                        documentId = historyId,
                        historyId = data["historyId"] as? String,
                        planId = data["planId"] as? String,
                        administrationId = data["administrationId"] as? String,
                        action = data["action"] as? String,
                        performedBy = data["performedBy"] as? String,
                        details = data["details"] as? String,
                        rawCreatedAt = resolveTs(data["createdAt"])
                    )
                }

                override fun setAssignmentLock(lockId: String, data: Map<String, Any>) {
                    assignmentLocks[lockId] = RawAssignmentLockDocument(
                        documentId = lockId,
                        assignmentId = data["assignmentId"] as? String,
                        administrationId = data["administrationId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        schoolId = data["schoolId"] as? String,
                        dayKey = data["dayKey"] as? String,
                        targetDate = PlanFirestoreSupport.coerceStrictLong(data["targetDate"]),
                        active = data["active"] as? Boolean,
                        rawUpdatedAt = resolveTs(data["updatedAt"])
                    )
                }

                override fun setMonthlyPlanLock(lockId: String, data: Map<String, Any>) {
                    monthlyPlanLocks[lockId] = RawMonthlyPlanLockDocument(
                        documentId = lockId,
                        planId = data["planId"] as? String,
                        administrationId = data["administrationId"] as? String,
                        supervisorId = data["supervisorId"] as? String,
                        month = PlanFirestoreSupport.coerceStrictInt(data["month"]),
                        year = PlanFirestoreSupport.coerceStrictInt(data["year"]),
                        active = data["active"] as? Boolean,
                        rawUpdatedAt = resolveTs(data["updatedAt"])
                    )
                }
            }
            return block(scope)
        }
    }

    private class FakeUserRemoteSource(
        private val gateway: FakePlanGateway
    ) : UserDirectoryRemoteSource {
        override suspend fun fetchCallerProfile(employeeId: String): Result<RemoteUserSnapshotData> =
            Result.success(gateway.getCallerProfileDocument(employeeId))

        override suspend fun fetchUsers(
            requesterRole: UserRole,
            requesterAdministrationId: String
        ): Result<List<User>> {
            val all = gateway.users.values.mapNotNull { snap ->
                val uid = snap.uid ?: return@mapNotNull null
                val emp = snap.employeeId ?: return@mapNotNull null
                val role = UserRole.entries.firstOrNull { it.name == snap.roleRaw } ?: return@mapNotNull null
                val adminId = snap.administrationId ?: return@mapNotNull null
                if (!EmployeeIdAuthMapper.isValidAdministrationBinding(role, adminId)) return@mapNotNull null
                User(
                    uid = uid,
                    employeeId = emp,
                    fullName = snap.fullName as? String ?: return@mapNotNull null,
                    role = role,
                    administrationId = adminId,
                    specialization = snap.specialization as? String,
                    phone = snap.phone as? String,
                    internalEmail = snap.internalEmail ?: EmployeeIdAuthMapper.deriveInternalEmail(emp),
                    isActive = snap.isActive ?: true,
                    isApproved = snap.isApproved ?: false,
                    createdAt = 1_700_000_000_000L
                )
            }
            return Result.success(
                when (requesterRole) {
                    UserRole.GENERAL_ADMIN -> all
                    UserRole.ADMINISTRATION_MANAGER -> all.filter {
                        it.role == UserRole.SUPERVISOR && it.administrationId == requesterAdministrationId
                    }
                    UserRole.SUPERVISOR, UserRole.GENERAL_SUPERVISOR -> emptyList()
                }
            )
        }
    }

    private class FakeVisitGateway(
        private val planGateway: FakePlanGateway,
        private val nowMillis: Long
    ) : VisitFirestoreGateway {
        val visits = linkedMapOf<String, RawVisitDocument>()
        val approvals = linkedMapOf<String, RawVisitApprovalDocument>()
        val locks = linkedMapOf<String, RawAssignmentVisitLockDocument>()

        override suspend fun queryVisits(
            administrationId: String?,
            supervisorEmployeeId: String?
        ): List<RawVisitDocument> = visits.values.filter {
            (administrationId == null || it.administrationId == administrationId) &&
                (supervisorEmployeeId == null || it.employeeId == supervisorEmployeeId)
        }

        override suspend fun queryVisitApprovals(
            administrationId: String?,
            supervisorEmployeeId: String?
        ): List<RawVisitApprovalDocument> = approvals.values.filter {
            (administrationId == null || it.administrationId == administrationId) &&
                (supervisorEmployeeId == null || it.supervisorId == supervisorEmployeeId)
        }

        override suspend fun getVisit(visitId: String): RawVisitDocument? = visits[visitId]

        override suspend fun getVisitApproval(visitId: String): RawVisitApprovalDocument? = approvals[visitId]

        override suspend fun getAssignmentStatus(assignmentId: String): String? =
            planGateway.assignments[assignmentId]?.status

        override suspend fun getAssignmentRelations(assignmentId: String): RawAssignmentRelations? {
            val a = planGateway.assignments[assignmentId] ?: return null
            return RawAssignmentRelations(
                exists = true,
                assignmentId = assignmentId,
                administrationId = a.administrationId,
                supervisorId = a.supervisorId,
                schoolId = a.schoolId,
                planId = a.planId,
                status = a.status,
                completedVisitId = a.completedVisitIdRaw as? String
            )
        }

        override suspend fun getAssignmentVisitLock(assignmentId: String): RawAssignmentVisitLockDocument? =
            locks[assignmentId]

        override suspend fun createVisit(visitId: String, data: Map<String, Any>) {
            val asgId = data["assignmentId"] as String
            val existingLock = locks[asgId]
            if (existingLock?.active == true) {
                throw IllegalStateException("Duplicate active visit lock for $asgId")
            }
            val createdMs = nowMillis + 20_000L
            locks[asgId] = RawAssignmentVisitLockDocument(
                assignmentId = asgId,
                visitId = visitId,
                administrationId = data["administrationId"] as? String,
                supervisorId = data["employeeId"] as? String,
                schoolId = data["schoolId"] as? String,
                active = true
            )
            visits[visitId] = RawVisitDocument(
                documentId = visitId,
                visitId = visitId,
                uid = data["uid"] as? String,
                employeeId = data["employeeId"] as? String,
                supervisorName = data["supervisorName"] as? String,
                administrationId = data["administrationId"] as? String,
                schoolId = data["schoolId"] as? String,
                schoolName = data["schoolName"] as? String,
                planId = data["planId"] as? String,
                assignmentId = asgId,
                visitDate = PlanFirestoreSupport.coerceStrictLong(data["visitDate"]),
                latitude = (data["latitude"] as? Number)?.toDouble(),
                longitude = (data["longitude"] as? Number)?.toDouble(),
                gpsAccuracyMeters = (data["gpsAccuracyMeters"] as? Number)?.toFloat(),
                googleMapsUrl = data["googleMapsUrl"] as? String,
                notes = data["notes"] as? String,
                status = data["status"] as? String,
                isExempted = data["isExempted"] as? Boolean,
                createdAtMillis = createdMs
            )
        }
    }

    private fun toRemoteSnap(user: User) = RemoteUserSnapshotData(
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
        rawCreatedAt = Timestamp(Date(user.createdAt))
    )

    private fun User.toEntity() = UserEntity(
        uid = uid,
        employeeId = employeeId,
        fullName = fullName,
        role = role.name,
        administrationId = administrationId,
        specialization = specialization,
        phone = phone,
        internalEmail = internalEmail,
        isActive = isActive,
        isApproved = isApproved,
        createdAt = createdAt
    )

    private class FakeAdministrationGateway(
        private val initialAdmins: List<RawAdministrationDocument>
    ) : AdministrationFirestoreGateway {
        val docs = initialAdmins.associateBy { it.administrationId!! }.toMutableMap()
        override suspend fun listAdministrations(): List<RawAdministrationDocument> = docs.values.toList()
        override suspend fun getAdministration(administrationId: String): RawAdministrationDocument? = docs[administrationId]
        override suspend fun createAdministration(administrationId: String, data: Map<String, Any>) {}
        override suspend fun updateAdministration(administrationId: String, data: Map<String, Any>) {}
    }

    private class FakeSchoolGateway(
        private val initialSchools: List<RawSchoolDocument>,
        private val adminGateway: FakeAdministrationGateway
    ) : SchoolFirestoreGateway {
        val docs = initialSchools.associateBy { it.schoolId!! }.toMutableMap()
        override suspend fun listSchools(administrationIdFilter: String?): List<RawSchoolDocument> =
            docs.values.filter { administrationIdFilter == null || it.administrationId == administrationIdFilter }
        override suspend fun getSchool(schoolId: String): RawSchoolDocument? = docs[schoolId]
        override suspend fun administrationExists(administrationId: String): Boolean =
            adminGateway.docs.containsKey(administrationId)
        override suspend fun createSchool(schoolId: String, data: Map<String, Any>) {}
        override suspend fun updateSchool(schoolId: String, data: Map<String, Any>) {}
    }

    private lateinit var planGateway: FakePlanGateway
    private lateinit var visitGateway: FakeVisitGateway
    private lateinit var userRemote: FakeUserRemoteSource
    private lateinit var adminRemote: AdministrationRemoteDataSource
    private lateinit var schoolRemote: SchoolRemoteDataSource

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        planGateway = FakePlanGateway()
        visitGateway = FakeVisitGateway(planGateway, now)
        userRemote = FakeUserRemoteSource(planGateway)
        val fakeAdminGateway = FakeAdministrationGateway(
            listOf(
                RawAdministrationDocument("admin_a", "admin_a", "إدارة شمال المنيا", "مدير أ", "", true),
                RawAdministrationDocument("admin_b", "admin_b", "إدارة جنوب المنيا", "مدير ب", "", true),
                RawAdministrationDocument("admin_inactive", "admin_inactive", "إدارة موقوفة", "مدير ج", "", false)
            )
        )
        val fakeSchoolGateway = FakeSchoolGateway(
            listOf(
                RawSchoolDocument("inst_a1", "inst_a1", "معهد النور الأزهري أ", "INSTITUTE", "admin_a", "المنيا شمال", 28.10, 30.75, true),
                RawSchoolDocument("school_a1", "school_a1", "مدرسة النيل أ", "SCHOOL", "admin_a", "المنيا شمال", 28.11, 30.76, true),
                RawSchoolDocument("inst_a_inactive", "inst_a_inactive", "معهد موقوف أ", "INSTITUTE", "admin_a", "المنيا شمال", 28.12, 30.77, false),
                RawSchoolDocument("inst_b1", "inst_b1", "معهد الفتح الأزهري ب", "INSTITUTE", "admin_b", "المنيا جنوب", 28.05, 30.74, true),
                RawSchoolDocument("school_b1", "school_b1", "مدرسة النهضة ب", "SCHOOL", "admin_b", "المنيا جنوب", 28.06, 30.73, true)
            ),
            fakeAdminGateway
        )
        adminRemote = AdministrationRemoteDataSource(fakeAdminGateway, sessionProvider, userRemote)
        schoolRemote = SchoolRemoteDataSource(fakeSchoolGateway, sessionProvider, userRemote)

        listOf(generalAdmin, mgrAdminA, mgrAdminB, generalSupervisor, regularSupervisorA).forEach { u ->
            planGateway.users[u.employeeId] = toRemoteSnap(u)
        }
        planGateway.administrations["admin_a"] = RawAdministrationReference(true, "admin_a", true)
        planGateway.administrations["admin_b"] = RawAdministrationReference(true, "admin_b", true)
        planGateway.administrations["admin_inactive"] = RawAdministrationReference(true, "admin_inactive", false)

        // Institutes (INSTITUTE) and Schools (SCHOOL) across administrations
        planGateway.schools["inst_a1"] = RawSchoolReference(true, "inst_a1", "admin_a", true, "INSTITUTE")
        planGateway.schools["school_a1"] = RawSchoolReference(true, "school_a1", "admin_a", true, "SCHOOL")
        planGateway.schools["inst_a_inactive"] = RawSchoolReference(true, "inst_a_inactive", "admin_a", false, "INSTITUTE")
        planGateway.schools["inst_b1"] = RawSchoolReference(true, "inst_b1", "admin_b", true, "INSTITUTE")
        planGateway.schools["school_b1"] = RawSchoolReference(true, "school_b1", "admin_b", true, "SCHOOL")

        runBlocking {
            listOf(generalAdmin, mgrAdminA, mgrAdminB, generalSupervisor, regularSupervisorA).forEach {
                db.userDao().insertUser(it.toEntity())
            }
            db.supervisionDao().insertAdministration(
                AdministrationEntity("admin_a", "إدارة شمال المنيا", "مدير أ", "", true)
            )
            db.supervisionDao().insertAdministration(
                AdministrationEntity("admin_b", "إدارة جنوب المنيا", "مدير ب", "", true)
            )
            db.supervisionDao().insertAdministration(
                AdministrationEntity("admin_inactive", "إدارة موقوفة", "مدير ج", "", false)
            )
            db.supervisionDao().insertSchools(
                listOf(
                    SchoolEntity("inst_a1", "معهد النور الأزهري أ", "INSTITUTE", "admin_a", "المنيا شمال", 28.10, 30.75, true),
                    SchoolEntity("school_a1", "مدرسة النيل أ", "SCHOOL", "admin_a", "المنيا شمال", 28.11, 30.76, true),
                    SchoolEntity("inst_a_inactive", "معهد موقوف أ", "INSTITUTE", "admin_a", "المنيا شمال", 28.12, 30.77, false),
                    SchoolEntity("inst_b1", "معهد الفتح الأزهري ب", "INSTITUTE", "admin_b", "المنيا جنوب", 28.05, 30.74, true),
                    SchoolEntity("school_b1", "مدرسة النهضة ب", "SCHOOL", "admin_b", "المنيا جنوب", 28.06, 30.73, true)
                )
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `1_auth_and_validators_enforce_Minya_Zone_separation_and_reject_mismatched_bindings`() {
        // GENERAL_SUPERVISOR must bind strictly to MINYA_AZHARI_ZONE
        assertTrue(EmployeeIdAuthMapper.isValidAdministrationBinding(UserRole.GENERAL_SUPERVISOR, OrgConstants.MINYA_AZHARI_ZONE_ID))
        assertFalse(EmployeeIdAuthMapper.isValidAdministrationBinding(UserRole.GENERAL_SUPERVISOR, "admin_a"))
        assertFalse(EmployeeIdAuthMapper.isValidAdministrationBinding(UserRole.GENERAL_SUPERVISOR, "ALL"))

        // SUPERVISOR and ADMINISTRATION_MANAGER must NOT bind to MINYA_AZHARI_ZONE
        assertFalse(EmployeeIdAuthMapper.isValidAdministrationBinding(UserRole.SUPERVISOR, OrgConstants.MINYA_AZHARI_ZONE_ID))
        assertFalse(EmployeeIdAuthMapper.isValidAdministrationBinding(UserRole.ADMINISTRATION_MANAGER, OrgConstants.MINYA_AZHARI_ZONE_ID))

        // Valid GENERAL_SUPERVISOR profile parses cleanly via UserProfileValidator (from Firestore role field, not employeeId prefix)
        val validSnap = toRemoteSnap(generalSupervisor)
        val validRes = UserProfileValidator.validate(validSnap, generalSupervisor.uid, generalSupervisor.employeeId, generalSupervisor.internalEmail)
        assertTrue(validRes is UserProfileValidationResult.Valid)
        assertEquals(UserRole.GENERAL_SUPERVISOR, (validRes as UserProfileValidationResult.Valid).user.role)

        // Rejected if bound to a normal administrationId
        val wrongBinding = validSnap.copy(administrationId = "admin_a")
        assertTrue(
            UserProfileValidator.validate(wrongBinding, generalSupervisor.uid, generalSupervisor.employeeId, generalSupervisor.internalEmail)
                is UserProfileValidationResult.Invalid
        )

        // Administrations and Schools/Institutes can never use MINYA_AZHARI_ZONE as their administrationId
        assertTrue(
            AdministrationValidator.validate(OrgConstants.MINYA_AZHARI_ZONE_ID, "منطقة", "مدير", null)
                is AdministrationValidationResult.Invalid
        )
        assertTrue(
            SchoolValidator.validate("inst_z1", "معهد تجربة", "INSTITUTE", OrgConstants.MINYA_AZHARI_ZONE_ID, "المنيا", 28.1, 30.7)
                is SchoolValidationResult.Invalid
        )
        // Regular institute under real educational administration remains valid
        assertTrue(
            SchoolValidator.validate("inst_a2", "معهد الصفا الأزهري", "INSTITUTE", "admin_a", "المنيا", 28.1, 30.7)
                is SchoolValidationResult.Valid
        )
    }

    @Test
    fun `2_GeneralAdmin_creates_GeneralSupervisor_with_Zone_binding_while_Manager_cannot_access_UsersViewModel`() = runTest {
        activeSessionUser = generalAdmin
        val userRepo = UserRepositoryImpl(db.userDao(), sessionProvider, userRemote)
        val superRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider,
            administrationRemoteDataSource = adminRemote,
            schoolRemoteDataSource = schoolRemote
        )

        val accountCreator = object : AuthAccountCreator {
            override suspend fun createAccount(email: String, password: String): Result<AccountCreationResult> =
                Result.success(AccountCreationResult("uid_created_gs", "tok"))

            override suspend fun deleteAccount(idToken: String): Result<Unit> = Result.success(Unit)
        }
        val provisioner = DefaultSecondarySupervisorAuthProvisioner(
            apiKey = "test-key",
            firestore = null,
            userDao = db.userDao(),
            accountCreator = accountCreator
        )
        // Direct provisioner rejects GENERAL_SUPERVISOR bound to an ordinary administrationId
        val mismatchedProvision = provisioner.provisionSupervisor(
            ProvisionSupervisorParams(
                employeeId = "gsup002",
                fullName = "الشيخ حسن الموجه العام",
                administrationId = "admin_a",
                initialPassword = "Password123!",
                role = UserRole.GENERAL_SUPERVISOR
            )
        )
        assertTrue(mismatchedProvision is ProvisionSupervisorResult.Failure)

        val gatewaySyncedProvisioner = object : SecondarySupervisorAuthProvisioner {
            override suspend fun provisionSupervisor(params: ProvisionSupervisorParams): ProvisionSupervisorResult {
                val res = provisioner.provisionSupervisor(params)
                if (res is ProvisionSupervisorResult.Success) {
                    planGateway.users[res.user.employeeId] = toRemoteSnap(res.user)
                }
                return res
            }
        }

        val gaUsersVm = UsersViewModel(
            getUsersUseCase = GetUsersUseCase(userRepo),
            refreshUsersUseCase = RefreshUsersUseCase(userRepo),
            getAdministrationsUseCase = GetAdministrationsUseCase(superRepo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(superRepo),
            currentUser = generalAdmin,
            createSupervisorUseCase = CreateSupervisorUseCase(gatewaySyncedProvisioner)
        )
        advanceUntilIdle()
        assertFalse(gaUsersVm.uiState.value.isAccessDenied)

        gaUsersVm.openAddSupervisorDialog()
        assertTrue(gaUsersVm.uiState.value.isAddSupervisorDialogOpen)
        gaUsersVm.createSupervisor(
            employeeId = "gsup002",
            fullName = "الشيخ حسن الموجه العام",
            administrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
            password = "Password123!",
            role = UserRole.GENERAL_SUPERVISOR
        )
        advanceUntilIdle()
        assertNull(gaUsersVm.uiState.value.createSupervisorError)
        val stored = db.userDao().getUser("gsup002")
        assertNotNull(stored)
        assertEquals(UserRole.GENERAL_SUPERVISOR.name, stored?.role)
        assertEquals(OrgConstants.MINYA_AZHARI_ZONE_ID, stored?.administrationId)
        assertEquals(false, stored?.isApproved)

        // General Supervisor cannot access UsersViewModel
        val gsUsersVm = UsersViewModel(
            getUsersUseCase = GetUsersUseCase(userRepo),
            refreshUsersUseCase = RefreshUsersUseCase(userRepo),
            getAdministrationsUseCase = GetAdministrationsUseCase(superRepo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(superRepo),
            currentUser = generalSupervisor
        )
        advanceUntilIdle()
        assertTrue(gsUsersVm.uiState.value.isAccessDenied)
    }

    @Test
    fun `3_Zone_MultiAdmin_Plan_Builder_filters_active_institutes_by_selected_admin_and_saves_real_adminId_per_assignment`() = runTest {
        activeSessionUser = generalSupervisor
        val userRepo = UserRepositoryImpl(db.userDao(), sessionProvider, userRemote)
        val superRepo = SupervisionRepositoryImpl(db.supervisionDao(), userRepo, sessionProvider)
        val planRemote = MonthlyPlanRemoteDataSource(planGateway, sessionProvider)
        val asgRemote = PlanAssignmentRemoteDataSource(planGateway, sessionProvider)
        val historyRemote = PlanHistoryRemoteDataSource(planGateway, sessionProvider)
        val planRepo = MonthlyPlanRepositoryImpl(db.monthlyPlanDao(), db.userDao(), sessionProvider, planRemote, userRemote)
        val asgRepo = PlanAssignmentRepositoryImpl(db.planAssignmentDao(), db.userDao(), sessionProvider, asgRemote, userRemote)
        val historyRepo = PlanHistoryRepositoryImpl(db.planHistoryDao(), db.userDao(), sessionProvider, historyRemote, userRemote)

        val plansVm = MonthlyPlansViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo),
            observeMonthlyPlanByIdUseCase = ObserveMonthlyPlanByIdUseCase(planRepo),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(planRepo),
            createMonthlyPlanUseCase = CreateMonthlyPlanUseCase(planRepo),
            updateMonthlyPlanUseCase = UpdateMonthlyPlanUseCase(planRepo),
            changeMonthlyPlanStatusUseCase = ChangeMonthlyPlanStatusUseCase(planRepo),
            getAdministrationsUseCase = GetAdministrationsUseCase(superRepo),
            getUsersUseCase = GetUsersUseCase(userRepo),
            currentUser = generalSupervisor,
            getSchoolsUseCase = GetSchoolsUseCase(superRepo),
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(asgRepo),
            createPlanAssignmentUseCase = CreatePlanAssignmentUseCase(asgRepo)
        )
        advanceUntilIdle()
        assertFalse(plansVm.uiState.value.isAccessDenied)

        plansVm.openCreateDialog()
        val opened = plansVm.uiState.value
        assertTrue(opened.isZoneBuilderDialogVisible)
        assertFalse(opened.isCreateDialogVisible)

        plansVm.onBuilderMonthInputChange("8")
        plansVm.onBuilderYearInputChange("2026")
        plansVm.onBuilderStatusChange(MonthlyPlanStatus.PENDING_APPROVAL)

        // Active administrations only; inactive admin_inactive excluded from selectable builder admins
        val selectableAdmins = plansVm.uiState.value.administrations.filter {
            it.isActive && PlanValidator.isValidEducationalAdministrationId(it.administrationId)
        }
        assertEquals(listOf("admin_a", "admin_b"), selectableAdmins.map { it.administrationId }.sorted())

        // Choose admin_a -> only active INSTITUTEs of admin_a are valid
        plansVm.onBuilderAdminSelected("admin_a")
        val adminAInstitutes = plansVm.uiState.value.schools.filter {
            it.administrationId == "admin_a" && it.type == OrgConstants.INSTITUTE_TYPE && it.isActive
        }
        assertEquals(listOf("inst_a1"), adminAInstitutes.map { it.schoolId })

        // Attempt to add a SCHOOL (school_a1) -> rejected
        plansVm.onBuilderSchoolSelected("school_a1")
        plansVm.onBuilderTargetDateInputChange("2026/08/10")
        plansVm.addDraftInstituteAssignment()
        assertNotNull(plansVm.uiState.value.builderFormError)

        // Out-of-month date -> rejected
        plansVm.onBuilderSchoolSelected("inst_a1")
        plansVm.onBuilderTargetDateInputChange("2026/09/10")
        plansVm.addDraftInstituteAssignment()
        assertNotNull(plansVm.uiState.value.builderFormError)

        // Valid institute inst_a1 on 2026/08/10 -> added
        plansVm.onBuilderTargetDateInputChange("2026/08/10")
        plansVm.addDraftInstituteAssignment()
        assertNull(plansVm.uiState.value.builderFormError)
        assertEquals(1, plansVm.uiState.value.builderDraftItems.size)

        // Duplicate same institute same day -> rejected
        plansVm.addDraftInstituteAssignment()
        assertNotNull(plansVm.uiState.value.builderFormError)

        // Switch to admin_b -> inst_b1 only
        plansVm.onBuilderAdminSelected("admin_b")
        val adminBInstitutes = plansVm.uiState.value.schools.filter {
            it.administrationId == "admin_b" && it.type == OrgConstants.INSTITUTE_TYPE && it.isActive
        }
        assertEquals(listOf("inst_b1"), adminBInstitutes.map { it.schoolId })
        plansVm.onBuilderSchoolSelected("inst_b1")
        plansVm.onBuilderTargetDateInputChange("2026/08/12")
        plansVm.addDraftInstituteAssignment()
        assertEquals(2, plansVm.uiState.value.builderDraftItems.size)

        // Submit Zone plan with 2 cross-admin institute assignments
        plansVm.submitZoneBuilderPlan()
        advanceUntilIdle()
        assertFalse(plansVm.uiState.value.isZoneBuilderDialogVisible)
        assertEquals(1, planGateway.plans.size)
        val savedPlan = planGateway.plans.values.first()
        assertEquals(OrgConstants.MINYA_AZHARI_ZONE_ID, savedPlan.administrationId)
        assertEquals("gsup001", savedPlan.supervisorId)
        assertEquals(MonthlyPlanStatus.PENDING_APPROVAL, savedPlan.status)

        // Verify relational separation: each assignment kept its institute's ORIGINAL administrationId
        val savedAssignments = planGateway.assignments.values.sortedBy { it.schoolId }
        assertEquals(2, savedAssignments.size)
        assertEquals("inst_a1", savedAssignments[0].schoolId)
        assertEquals("admin_a", savedAssignments[0].administrationId)
        assertEquals("inst_b1", savedAssignments[1].schoolId)
        assertEquals("admin_b", savedAssignments[1].administrationId)

        // Verify GENERAL_SUPERVISOR cannot self-approve
        val createdPlanId = savedPlan.planId!!
        val selfApproveResult = planRepo.changeMonthlyPlanStatus(
            planId = createdPlanId,
            expectedAdministrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1
        )
        assertTrue(selfApproveResult.isFailure)

        // Verify GENERAL_SUPERVISOR cannot read plan history
        val historyVm = PlanHistoryViewModel(
            observePlanHistoryUseCase = ObservePlanHistoryUseCase(historyRepo),
            refreshPlanHistoryUseCase = RefreshPlanHistoryUseCase(historyRepo),
            currentUser = generalSupervisor,
            planId = createdPlanId,
            planAdministrationId = OrgConstants.MINYA_AZHARI_ZONE_ID
        )
        advanceUntilIdle()
        assertTrue(historyVm.uiState.value.isAccessDenied)

        // Verify PlanAssignmentsViewModel locks edits after GENERAL_ADMIN approves plan
        val asgVmBeforeApprove = PlanAssignmentsViewModel(
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(asgRepo),
            fetchPlanAssignmentsForPlanUseCase = FetchPlanAssignmentsForPlanUseCase(asgRepo),
            createPlanAssignmentUseCase = CreatePlanAssignmentUseCase(asgRepo),
            updatePlanAssignmentUseCase = UpdatePlanAssignmentUseCase(asgRepo),
            getSchoolsUseCase = GetSchoolsUseCase(superRepo),
            currentUser = generalSupervisor,
            planId = createdPlanId,
            planAdministrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
            planSupervisorId = generalSupervisor.employeeId,
            planMonth = 8,
            planYear = 2026,
            planStatus = MonthlyPlanStatus.PENDING_APPROVAL,
            observeMonthlyPlanByIdUseCase = ObserveMonthlyPlanByIdUseCase(planRepo),
            getAdministrationsUseCase = GetAdministrationsUseCase(superRepo)
        )
        advanceUntilIdle()
        // For Zone plan, availableSchools only includes active INSTITUTEs
        assertTrue(asgVmBeforeApprove.uiState.value.availableSchools.all { it.type == "INSTITUTE" && it.isActive })

        activeSessionUser = generalAdmin
        val approved = planRepo.changeMonthlyPlanStatus(
            planId = createdPlanId,
            expectedAdministrationId = OrgConstants.MINYA_AZHARI_ZONE_ID,
            targetStatus = MonthlyPlanStatus.APPROVED,
            expectedVersion = 1
        )
        assertTrue(approved.isSuccess)
        advanceUntilIdle()

        // After approval, General Supervisor can no longer open create assignment dialog
        activeSessionUser = generalSupervisor
        asgVmBeforeApprove.openCreateDialog()
        assertFalse(asgVmBeforeApprove.uiState.value.isCreateDialogVisible)
        assertNotNull(asgVmBeforeApprove.uiState.value.errorMessage)
    }

    @Test
    fun `4_GeneralSupervisor_executes_GPS_visits_across_admins_and_managers_decide_only_their_admin_while_Reports_blocks_GeneralSupervisor`() = runTest {
        activeSessionUser = generalSupervisor
        val userRepo = UserRepositoryImpl(db.userDao(), sessionProvider, userRemote)
        val planRemote = MonthlyPlanRemoteDataSource(planGateway, sessionProvider)
        val asgRemote = PlanAssignmentRemoteDataSource(planGateway, sessionProvider)
        val visitRemote = VisitRemoteDataSource(visitGateway, sessionProvider, userRemote)
        val approvalGateway = object : VisitApprovalFirestoreGateway {
            override suspend fun <T> runTransaction(block: (VisitApprovalTransactionScope) -> T): T {
                val scope = object : VisitApprovalTransactionScope {
                    override fun getApproval(visitId: String) = visitGateway.approvals[visitId]
                    override fun getVisit(visitId: String) = visitGateway.visits[visitId]
                    override fun getAssignment(assignmentId: String) = planGateway.assignments[assignmentId]
                    override fun getAssignmentLock(assignmentId: String) = visitGateway.locks[assignmentId]
                    override fun setApproval(visitId: String, data: Map<String, Any>) {
                        visitGateway.approvals[visitId] = RawVisitApprovalDocument(
                            documentId = visitId,
                            visitId = data["visitId"] as? String,
                            assignmentId = data["assignmentId"] as? String,
                            planId = data["planId"] as? String,
                            schoolId = data["schoolId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            administrationId = data["administrationId"] as? String,
                            decision = data["decision"] as? String,
                            notes = data["notes"] as? String,
                            approvedBy = data["approvedBy"] as? String,
                            approvedByUid = data["approvedByUid"] as? String,
                            approvedByRole = data["approvedByRole"] as? String,
                            createdAtMillis = now + 30_000L
                        )
                    }

                    override fun updateAssignment(assignmentId: String, data: Map<String, Any>) {
                        val prev = planGateway.assignments[assignmentId]!!
                        planGateway.assignments[assignmentId] = prev.copy(
                            status = (data["status"] as? String) ?: prev.status,
                            completedVisitIdRaw = data["completedVisitId"],
                            hasCompletedVisitIdField = data.containsKey("completedVisitId"),
                            versionRaw = data["version"] ?: prev.versionRaw
                        )
                    }

                    override fun setAssignmentLock(assignmentId: String, data: Map<String, Any>) {
                        visitGateway.locks[assignmentId] = RawAssignmentVisitLockDocument(
                            assignmentId = assignmentId,
                            visitId = data["visitId"] as? String,
                            administrationId = data["administrationId"] as? String,
                            supervisorId = data["supervisorId"] as? String,
                            schoolId = data["schoolId"] as? String,
                            active = data["active"] as? Boolean
                        )
                    }
                }
                return block(scope)
            }
        }
        val approvalRemote = VisitApprovalRemoteDataSource(approvalGateway, sessionProvider, userRemote)
        val trustedTime = object : TrustedServerTimeProvider {
            override fun isSupported(): Boolean = true
            override suspend fun getTrustedServerTimeMillis(): Long = now + 15_000L
            override suspend fun acquireTrustedServerTime(): TrustedServerTimeResult =
                TrustedServerTimeResult.Verified(now + 15_000L)
        }
        val authRepo = object : AuthRepository {
            override suspend fun login(employeeId: String, password: String, rememberEmployeeId: Boolean, keepSignedIn: Boolean) =
                error("Unused")
            override suspend fun verifyActiveSession(): AuthOutcome {
                val u = activeSessionUser
                return AuthOutcome.Success(
                    user = u,
                    verificationState = AuthVerificationState.ServerVerified(u.uid, u.employeeId, u.internalEmail, 1L)
                )
            }
            override suspend fun restorePersistentSession(): AuthOutcome? = verifyActiveSession()
            override suspend fun signOut(): SignOutResult = SignOutResult.Completed
            override fun getRememberedEmployeeId(): String = ""
            override fun isRememberEmployeeIdEnabled(): Boolean = false
            override fun isKeepSignedInEnabled(): Boolean = false
        }
        val syncEngine = VisitSyncEngine(db.supervisionDao(), authRepo, sessionProvider, visitRemote, trustedTime)
        val superRepo = SupervisionRepositoryImpl(
            supervisionDao = db.supervisionDao(),
            userRepository = userRepo,
            authSessionProvider = sessionProvider,
            administrationRemoteDataSource = adminRemote,
            schoolRemoteDataSource = schoolRemote,
            visitRemoteDataSource = visitRemote,
            visitSyncEngine = syncEngine,
            visitApprovalRemoteDataSource = approvalRemote,
            planAssignmentDao = db.planAssignmentDao()
        )
        val planRepo = MonthlyPlanRepositoryImpl(db.monthlyPlanDao(), db.userDao(), sessionProvider, planRemote, userRemote)
        val asgRepo = PlanAssignmentRepositoryImpl(db.planAssignmentDao(), db.userDao(), sessionProvider, asgRemote, userRemote)

        // Seed approved Zone plan + two cross-admin institute assignments directly into gateway & Room
        val zonePlanId = "plan_zone_2026_8"
        val targetMillis = PlanDateUtils.calculateDefaultTargetDateMillis(2026, 8)
        planGateway.plans[zonePlanId] = RawMonthlyPlanDocument(
            zonePlanId, zonePlanId, 8, 2026, OrgConstants.MINYA_AZHARI_ZONE_ID, "gsup001",
            MonthlyPlanStatus.APPROVED, 1, false, null, "gsup001",
            Timestamp(Date(now - 10_000L)), Timestamp(Date(now - 10_000L))
        )
        planGateway.assignments["asg_zone_a"] = RawPlanAssignmentDocument(
            "asg_zone_a", "asg_zone_a", zonePlanId, "admin_a", "gsup001", "inst_a1",
            targetMillis, PlanAssignmentStatus.DUE_TODAY, 1, false, null, Timestamp(Date(now - 10_000L))
        )
        planGateway.assignments["asg_zone_b"] = RawPlanAssignmentDocument(
            "asg_zone_b", "asg_zone_b", zonePlanId, "admin_b", "gsup001", "inst_b1",
            targetMillis, PlanAssignmentStatus.UPCOMING, 1, false, null, Timestamp(Date(now - 10_000L))
        )
        planRepo.refreshMonthlyPlans(OrgConstants.MINYA_AZHARI_ZONE_ID, "gsup001")
        asgRepo.refreshAssignments(planId = zonePlanId)

        val locationProvider = object : DeviceLocationProvider {
            override fun hasLocationPermission(): Boolean = true
            override fun isLocationEnabled(): Boolean = true
            override suspend fun acquireCurrentLocation(): LocationAcquisitionResult =
                LocationAcquisitionResult.Success(28.109, 30.750, 8.0f)
        }

        val visitsVm = SupervisorVisitsViewModel(
            supervisionRepository = superRepo,
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo),
            observePlanAssignmentsUseCase = ObservePlanAssignmentsUseCase(asgRepo),
            getSchoolsUseCase = GetSchoolsUseCase(superRepo),
            saveVisitUseCase = SaveVisitUseCase(superRepo),
            syncPendingVisitsUseCase = SyncPendingVisitsUseCase(superRepo),
            deviceLocationProvider = locationProvider,
            authSessionProvider = sessionProvider,
            currentUser = generalSupervisor
        )
        advanceUntilIdle()
        assertFalse(visitsVm.uiState.value.isAccessDenied)
        assertEquals(2, visitsVm.uiState.value.eligibleAssignments.size)

        // Record GPS visit for inst_a1 (admin_a) and inst_b1 (admin_b)
        listOf("asg_zone_a", "asg_zone_b").forEach { asgId ->
            val asg = visitsVm.uiState.value.eligibleAssignments.first { it.assignmentId == asgId }
            visitsVm.openRecordDialog(asg)
            visitsVm.captureLocation()
            advanceUntilIdle()
            visitsVm.onNotesChange("متابعة معهد $asgId")
            visitsVm.submitVisit()
            advanceUntilIdle()
        }

        val localVisits = db.supervisionDao().getAllVisits().first()
        assertEquals(2, localVisits.size)
        assertEquals("admin_a", localVisits.first { it.assignmentId == "asg_zone_a" }.administrationId)
        assertEquals("admin_b", localVisits.first { it.assignmentId == "asg_zone_b" }.administrationId)

        // Offline sync via VisitSyncEngine pushes both cross-admin visits with real adminIds
        val syncResult = syncEngine.syncPendingVisits()
        assertTrue(syncResult.isSuccess)
        assertEquals(2, syncResult.getOrNull()?.uploadedCount)
        assertEquals(2, visitGateway.visits.size)

        // ReportsViewModel blocks GENERAL_SUPERVISOR
        val gsReportsVm = ReportsViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(planRepo),
            supervisionRepository = superRepo,
            getAdministrationsUseCase = GetAdministrationsUseCase(superRepo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(superRepo),
            getUsersUseCase = GetUsersUseCase(userRepo),
            refreshUsersUseCase = RefreshUsersUseCase(userRepo),
            getSchoolsUseCase = GetSchoolsUseCase(superRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(superRepo),
            currentUser = generalSupervisor,
            refreshVisitsUseCase = RefreshVisitsUseCase(superRepo),
            submitVisitDecisionUseCase = SubmitVisitDecisionUseCase(superRepo)
        )
        advanceUntilIdle()
        assertTrue(gsReportsVm.uiState.value.isAccessDenied)

        // Administration Manager of admin_a approves admin_a's Zone visit, and is blocked from admin_b's Zone visit
        activeSessionUser = mgrAdminA
        val mgrAReportsVm = ReportsViewModel(
            observeMonthlyPlansUseCase = ObserveMonthlyPlansUseCase(planRepo),
            refreshMonthlyPlansUseCase = RefreshMonthlyPlansUseCase(planRepo),
            supervisionRepository = superRepo,
            getAdministrationsUseCase = GetAdministrationsUseCase(superRepo),
            refreshAdministrationsUseCase = RefreshAdministrationsUseCase(superRepo),
            getUsersUseCase = GetUsersUseCase(userRepo),
            refreshUsersUseCase = RefreshUsersUseCase(userRepo),
            getSchoolsUseCase = GetSchoolsUseCase(superRepo),
            refreshSchoolsUseCase = RefreshSchoolsUseCase(superRepo),
            currentUser = mgrAdminA,
            refreshVisitsUseCase = RefreshVisitsUseCase(superRepo),
            submitVisitDecisionUseCase = SubmitVisitDecisionUseCase(superRepo)
        )
        advanceUntilIdle()
        val adminAVisit = mgrAReportsVm.uiState.value.visits.single { it.administrationId == "admin_a" }
        assertTrue(mgrAReportsVm.uiState.value.visits.none { it.administrationId == "admin_b" })

        mgrAReportsVm.submitVisitDecision(adminAVisit, VisitApprovalDecision.APPROVED)
        advanceUntilIdle()
        assertNull(mgrAReportsVm.uiState.value.visitDecisionError)
        assertEquals(PlanAssignmentStatus.COMPLETED, planGateway.assignments["asg_zone_a"]?.status)

        // Cross-admin decision by mgrAdminA on admin_b's visit is rejected
        val adminBVisitEntity = db.supervisionDao().getAllVisits().first().first { it.administrationId == "admin_b" }
        val crossAdminResult = superRepo.submitVisitDecision(
            visit = adminBVisitEntity.let {
                com.example.domain.model.Visit(
                    it.visitId, it.uid, it.employeeId, it.supervisorName, it.administrationId,
                    it.schoolId, it.schoolName, it.planId, it.assignmentId, it.visitDate,
                    it.latitude, it.longitude, it.gpsAccuracyMeters, it.googleMapsUrl,
                    it.notes, it.status, it.isExempted, it.createdAt, it.syncStatus
                )
            },
            decision = VisitApprovalDecision.APPROVED,
            notes = "محاولة غير مصرح بها"
        )
        assertTrue(crossAdminResult.isFailure)

        // General Admin approves admin_b's Zone visit across administrations
        activeSessionUser = generalAdmin
        val gaDecisionResult = superRepo.submitVisitDecision(
            visit = adminBVisitEntity.let {
                com.example.domain.model.Visit(
                    it.visitId, it.uid, it.employeeId, it.supervisorName, it.administrationId,
                    it.schoolId, it.schoolName, it.planId, it.assignmentId, it.visitDate,
                    it.latitude, it.longitude, it.gpsAccuracyMeters, it.googleMapsUrl,
                    it.notes, it.status, it.isExempted, it.createdAt, it.syncStatus
                )
            },
            decision = VisitApprovalDecision.APPROVED,
            notes = "اعتماد المدير العام لزيارة الموجه العام"
        )
        assertTrue(gaDecisionResult.isSuccess)
        assertEquals(PlanAssignmentStatus.COMPLETED, planGateway.assignments["asg_zone_b"]?.status)

        // Rejecting MINYA_AZHARI_ZONE directly as visit administrationId
        val tamperedVisit = adminBVisitEntity.let {
            com.example.domain.model.Visit(
                "vis_tamper_zone", it.uid, it.employeeId, it.supervisorName, OrgConstants.MINYA_AZHARI_ZONE_ID,
                it.schoolId, it.schoolName, it.planId, it.assignmentId, it.visitDate,
                it.latitude, it.longitude, it.gpsAccuracyMeters, it.googleMapsUrl,
                it.notes, it.status, it.isExempted, it.createdAt, VisitSyncStatus.PENDING
            )
        }
        assertTrue(
            VisitValidator.validateForAuthenticatedSave(
                tamperedVisit,
                generalSupervisor,
                generalSupervisor.uid,
                PlanAssignmentStatus.DUE_TODAY
            ) is com.example.security.VisitValidationResult.Invalid
        )
        val saveTampered = superRepo.saveVisit(tamperedVisit)
        assertTrue(saveTampered is SaveVisitResult.Rejected)
    }
}
