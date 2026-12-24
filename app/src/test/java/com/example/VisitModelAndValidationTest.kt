package com.example

import com.example.data.remote.VisitFirestoreMapper
import com.example.data.remote.VisitMappingResult
import com.example.data.remote.VisitWriteAuthorizationResult
import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.model.Visit
import com.example.domain.model.VisitStatus
import com.example.domain.model.VisitSyncStatus
import com.example.domain.repository.AuthSessionProvider
import com.example.domain.repository.AuthenticatedAuthSession
import com.example.security.VisitValidationError
import com.example.security.VisitValidationResult
import com.example.security.VisitValidator
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class VisitModelAndValidationTest {

    private val now = 1_780_000_000_000L

    private fun supervisorUser(
        uid: String = "uid_sup_a_001",
        employeeId: String = "supa001",
        administrationId: String = "admin_a",
        role: UserRole = UserRole.SUPERVISOR,
        isActive: Boolean = true,
        isApproved: Boolean = true,
        internalEmail: String = "emp.$employeeId@system.internal"
    ) = User(
        uid = uid,
        employeeId = employeeId,
        fullName = "موجه أول",
        role = role,
        administrationId = administrationId,
        specialization = "رياضيات",
        phone = "01012345678",
        internalEmail = internalEmail,
        isActive = isActive,
        isApproved = isApproved,
        createdAt = now - 86_400_000L
    )

    private fun serverAuth(
        user: User = supervisorUser(),
        serverVerified: Boolean = true,
        sessionEpoch: Long = 1L
    ): AuthOutcome.Success {
        val state = if (serverVerified) {
            AuthVerificationState.ServerVerified(
                uid = user.uid,
                employeeId = user.employeeId,
                internalEmail = user.internalEmail,
                sessionEpoch = sessionEpoch
            )
        } else {
            AuthVerificationState.OfflineCached
        }
        return AuthOutcome.Success(user = user, verificationState = state)
    }

    private fun liveSessionFor(
        user: User = supervisorUser(),
        sessionEpoch: Long = 1L
    ) = AuthenticatedAuthSession(
        uid = user.uid,
        email = user.internalEmail,
        sessionEpoch = sessionEpoch
    )

    private fun sessionProviderFor(
        user: User = supervisorUser(),
        sessionEpoch: Long = 1L
    ) = AuthSessionProvider { liveSessionFor(user, sessionEpoch) }

    private fun validNewVisit(
        visitId: String = "visit_001",
        uid: String = "uid_sup_a_001",
        employeeId: String = "supa001",
        supervisorName: String = "موجه أول",
        administrationId: String = "admin_a",
        schoolId: String = "school_a1",
        schoolName: String = "مدرسة النيل الابتدائية",
        planId: String = "plan_a1",
        assignmentId: String = "assign_a1",
        visitDate: Long = now - 1000L,
        latitude: Double = 30.0444,
        longitude: Double = 31.2357,
        gpsAccuracyMeters: Float = 8.5f,
        googleMapsUrl: String = VisitValidator.buildGoogleMapsUrl(30.0444, 31.2357),
        notes: String = "تمت متابعة سير العمل والانضباط",
        isExempted: Boolean = false,
        createdAt: Long = now - 500L,
        syncStatus: String = VisitSyncStatus.PENDING
    ) = Visit.createNew(
        visitId = visitId,
        uid = uid,
        employeeId = employeeId,
        supervisorName = supervisorName,
        administrationId = administrationId,
        schoolId = schoolId,
        schoolName = schoolName,
        planId = planId,
        assignmentId = assignmentId,
        visitDate = visitDate,
        latitude = latitude,
        longitude = longitude,
        gpsAccuracyMeters = gpsAccuracyMeters,
        googleMapsUrl = googleMapsUrl,
        notes = notes,
        isExempted = isExempted,
        createdAt = createdAt,
        syncStatus = syncStatus
    )

    @Test
    fun createNewVisit_succeedsValidationAndBuildsCompleteFirestorePayloadWithoutSyncStatus() {
        val originalCreatedAt = now - 500L
        val visit = validNewVisit(createdAt = originalCreatedAt)
        val auth = serverAuth()
        val provider = sessionProviderFor()

        assertTrue(visit.hasCompleteFirestoreFields)
        assertEquals(VisitStatus.SUBMITTED, visit.status)
        assertEquals(VisitSyncStatus.PENDING, visit.syncStatus)

        val creationResult = VisitValidator.validateForCreation(
            visit = visit,
            assignmentStatus = "UPCOMING"
        )
        assertTrue(creationResult is VisitValidationResult.Valid)

        val mappingResult = VisitFirestoreMapper.toFirestorePayload(
            visit = visit,
            authOutcome = auth,
            authSessionProvider = provider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now + 120_000L
        )
        assertTrue(mappingResult is VisitMappingResult.Success)
        val authorized = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = mappingResult as VisitMappingResult.Success,
            authOutcome = auth,
            authSessionProvider = provider
        )
        assertTrue(authorized is VisitWriteAuthorizationResult.Authorized)
        val payload = (authorized as VisitWriteAuthorizationResult.Authorized).payload

        val expectedKeys = setOf(
            "visitId", "uid", "employeeId", "supervisorName", "administrationId",
            "schoolId", "schoolName", "planId", "assignmentId", "visitDate",
            "latitude", "longitude", "gpsAccuracyMeters", "googleMapsUrl",
            "notes", "status", "isExempted", "createdAt"
        )
        assertEquals(expectedKeys, payload.keys)
        assertFalse(payload.containsKey("syncStatus"))
        assertEquals("SUBMITTED", payload["status"])
        assertEquals(false, payload["isExempted"])
        assertEquals("uid_sup_a_001", payload["uid"])
        assertEquals("assign_a1", payload["assignmentId"])
        assertEquals(Timestamp(Date(originalCreatedAt)), payload["createdAt"])
    }

    @Test
    fun validator_rejectsInvalidSupervisorNameAndSchoolNameAndNotesBoundaries() {
        listOf("", "   ", "\t\n ", "م", "  م  ", "م".repeat(101)).forEach { badName ->
            val res = VisitValidator.validateForCreation(validNewVisit(supervisorName = badName))
            assertTrue("Expected failure for supervisorName='$badName'", res is VisitValidationResult.Invalid)
            assertTrue((res as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_SUPERVISOR_NAME))
        }
        assertTrue(VisitValidator.validateForCreation(validNewVisit(supervisorName = "  أح  ")) is VisitValidationResult.Valid)
        assertTrue(VisitValidator.validateForCreation(validNewVisit(supervisorName = "م".repeat(100))) is VisitValidationResult.Valid)

        listOf("", "   ", "\n\t", "م", "  م  ", "م".repeat(151)).forEach { badSchool ->
            val res = VisitValidator.validateForCreation(validNewVisit(schoolName = badSchool))
            assertTrue("Expected failure for schoolName='$badSchool'", res is VisitValidationResult.Invalid)
            assertTrue((res as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_SCHOOL_NAME))
        }
        assertTrue(VisitValidator.validateForCreation(validNewVisit(schoolName = "  م2  ")) is VisitValidationResult.Valid)
        assertTrue(VisitValidator.validateForCreation(validNewVisit(schoolName = "م".repeat(150))) is VisitValidationResult.Valid)

        assertTrue(VisitValidator.validateForCreation(validNewVisit(notes = "")) is VisitValidationResult.Valid)
        assertTrue(VisitValidator.validateForCreation(validNewVisit(notes = "ن".repeat(2000))) is VisitValidationResult.Valid)
        val overNotes = VisitValidator.validateForCreation(validNewVisit(notes = "ن".repeat(2001)))
        assertTrue(overNotes is VisitValidationResult.Invalid)
        assertTrue((overNotes as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_NOTES))
    }

    @Test
    fun validator_rejectsInvalidCoordinatesGpsAccuracyAndGoogleMapsUrls() {
        listOf(-90.0001, 90.0001, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { badLat ->
            val res = VisitValidator.validateForCreation(validNewVisit(latitude = badLat))
            assertTrue(res is VisitValidationResult.Invalid)
            assertTrue((res as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_LATITUDE))
        }
        assertTrue(VisitValidator.validateForCreation(validNewVisit(latitude = -90.0)) is VisitValidationResult.Valid)
        assertTrue(VisitValidator.validateForCreation(validNewVisit(latitude = 90.0)) is VisitValidationResult.Valid)

        listOf(-180.0001, 180.0001, Double.NaN, Double.POSITIVE_INFINITY).forEach { badLng ->
            val res = VisitValidator.validateForCreation(validNewVisit(longitude = badLng))
            assertTrue(res is VisitValidationResult.Invalid)
            assertTrue((res as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_LONGITUDE))
        }
        assertTrue(VisitValidator.validateForCreation(validNewVisit(longitude = -180.0)) is VisitValidationResult.Valid)
        assertTrue(VisitValidator.validateForCreation(validNewVisit(longitude = 180.0)) is VisitValidationResult.Valid)

        listOf(-0.1f, Float.NaN, Float.POSITIVE_INFINITY).forEach { badAcc ->
            val res = VisitValidator.validateForCreation(validNewVisit(gpsAccuracyMeters = badAcc))
            assertTrue(res is VisitValidationResult.Invalid)
            assertTrue((res as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_GPS_ACCURACY))
        }
        assertTrue(VisitValidator.validateForCreation(validNewVisit(gpsAccuracyMeters = 0f)) is VisitValidationResult.Valid)

        listOf(
            "",
            "random text",
            "http://maps.google.com/?q=30.0,31.0",
            "https://evil.example.com/?q=30.0,31.0",
            "https://maps.google.com",
            "https://www.google.com/maps",
            "https://maps.google.com/ hello world",
            "https://maps.google.com/?q=" + "1".repeat(280)
        ).forEach { badUrl ->
            val res = VisitValidator.validateForCreation(validNewVisit(googleMapsUrl = badUrl))
            assertTrue("Expected rejection for URL '$badUrl'", res is VisitValidationResult.Invalid)
            assertTrue((res as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_GOOGLE_MAPS_URL))
        }

        listOf(
            "https://maps.google.com/?q=30.0444,31.2357",
            "https://www.google.com/maps/search/?api=1&query=30.0444,31.2357",
            "https://google.com/maps/place/Cairo",
            "https://maps.app.goo.gl/xyz123"
        ).forEach { goodUrl ->
            val res = VisitValidator.validateForCreation(validNewVisit(googleMapsUrl = goodUrl))
            assertTrue("Expected acceptance for URL '$goodUrl'", res is VisitValidationResult.Valid)
        }
    }

    @Test
    fun validator_andMapper_rejectAnyNonSubmittedStatusAndClosedOrMissingAssignmentStatus() {
        val baseVisit = validNewVisit()
        val auth = serverAuth()
        val session = liveSessionFor()
        val provider = sessionProviderFor()

        listOf(VisitStatus.APPROVED, "DRAFT", "PENDING", "REJECTED", "").forEach { badStatus ->
            val badVisit = baseVisit.copy(status = badStatus)
            val creationRes = VisitValidator.validateForCreation(badVisit)
            assertTrue("Expected creation rejection for status='$badStatus'", creationRes is VisitValidationResult.Invalid)
            assertTrue((creationRes as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_STATUS))

            val syncRes = VisitValidator.validateForSync(
                visit = badVisit,
                authOutcome = auth,
                currentAuthSession = session,
                assignmentStatus = "UPCOMING",
                trustedServerTimeMillis = now
            )
            assertTrue("Expected sync rejection for status='$badStatus'", syncRes is VisitValidationResult.Invalid)
            assertTrue((syncRes as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_STATUS))

            val mapRes = VisitFirestoreMapper.toFirestorePayload(
                visit = badVisit,
                authOutcome = auth,
                authSessionProvider = provider,
                assignmentStatus = "UPCOMING",
                trustedServerTimeMillis = now
            )
            assertTrue("Expected mapper rejection for status='$badStatus'", mapRes is VisitMappingResult.Rejected)
            assertTrue((mapRes as VisitMappingResult.Rejected).errors.contains(VisitValidationError.INVALID_STATUS))
        }

        listOf(null, "", "   ").forEach { missingStatus ->
            val syncRes = VisitValidator.validateForSync(
                visit = baseVisit,
                authOutcome = auth,
                currentAuthSession = session,
                assignmentStatus = missingStatus,
                trustedServerTimeMillis = now
            )
            assertTrue(syncRes is VisitValidationResult.Invalid)
            assertTrue((syncRes as VisitValidationResult.Invalid).errors.contains(VisitValidationError.MISSING_ASSIGNMENT_STATUS))

            val mapRes = VisitFirestoreMapper.toFirestorePayload(
                visit = baseVisit,
                authOutcome = auth,
                authSessionProvider = provider,
                assignmentStatus = missingStatus,
                trustedServerTimeMillis = now
            )
            assertTrue(mapRes is VisitMappingResult.Rejected)
            assertTrue((mapRes as VisitMappingResult.Rejected).errors.contains(VisitValidationError.MISSING_ASSIGNMENT_STATUS))
        }

        val unknownStatusRes = VisitValidator.validateForSync(
            visit = baseVisit,
            authOutcome = auth,
            currentAuthSession = session,
            assignmentStatus = "CANCELLED",
            trustedServerTimeMillis = now
        )
        assertTrue(unknownStatusRes is VisitValidationResult.Invalid)
        assertTrue((unknownStatusRes as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_ASSIGNMENT_STATUS))

        listOf("UPCOMING", "DUE_TODAY", "OVERDUE").forEach { openStatus ->
            assertTrue(VisitValidator.isAssignmentEligibleForVisit(openStatus))
            val res = VisitValidator.validateForSync(
                visit = baseVisit,
                authOutcome = auth,
                currentAuthSession = session,
                assignmentStatus = openStatus,
                trustedServerTimeMillis = now
            )
            assertTrue("Expected valid sync for assignmentStatus='$openStatus'", res is VisitValidationResult.Valid)
        }

        val exemptedVisit = validNewVisit(isExempted = true)
        listOf("COMPLETED", "EXEMPTED").forEach { closedStatus ->
            assertFalse(VisitValidator.isAssignmentEligibleForVisit(closedStatus))
            val res = VisitValidator.validateForCreation(exemptedVisit, assignmentStatus = closedStatus)
            assertTrue(res is VisitValidationResult.Invalid)
            assertTrue((res as VisitValidationResult.Invalid).errors.contains(VisitValidationError.ASSIGNMENT_CLOSED_OR_EXEMPTED))

            val mapRes = VisitFirestoreMapper.toFirestorePayload(
                visit = exemptedVisit,
                authOutcome = auth,
                authSessionProvider = provider,
                assignmentStatus = closedStatus,
                trustedServerTimeMillis = now
            )
            assertTrue(mapRes is VisitMappingResult.Rejected)
            assertTrue((mapRes as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ASSIGNMENT_CLOSED_OR_EXEMPTED))
        }

        val missingAssignWithExempt = exemptedVisit.copy(assignmentId = null)
        val missingRes = VisitValidator.validateForCreation(missingAssignWithExempt)
        assertTrue(missingRes is VisitValidationResult.Invalid)
        assertTrue((missingRes as VisitValidationResult.Invalid).errors.contains(VisitValidationError.INVALID_ASSIGNMENT_ID))
    }

    @Test
    fun syncValidationAndMapper_requireCloudReverificationAndLiveSessionMatch() {
        val supUser = supervisorUser(uid = "uid_original_supervisor")
        val visit = validNewVisit(
            uid = "uid_original_supervisor",
            employeeId = "supa001",
            administrationId = "admin_a"
        )
        val liveSession = liveSessionFor(supUser)
        val provider = sessionProviderFor(supUser)

        // 1. Offline cached session -> MUST block sync
        val offlineAuth = serverAuth(user = supUser, serverVerified = false)
        assertFalse(offlineAuth.isServerVerifiedInSession)
        val offlineRes = VisitValidator.validateForSync(
            visit = visit,
            authOutcome = offlineAuth,
            currentAuthSession = liveSession,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = now
        )
        assertTrue(offlineRes is VisitValidationResult.Invalid)
        assertTrue((offlineRes as VisitValidationResult.Invalid).errors.contains(VisitValidationError.SERVER_REVERIFICATION_REQUIRED))

        // 2. Null or failed network AuthOutcome -> MUST block sync
        val nullAuthRes = VisitFirestoreMapper.toFirestorePayload(visit, null, provider, "UPCOMING", now)
        assertTrue(nullAuthRes is VisitMappingResult.Rejected)
        assertTrue((nullAuthRes as VisitMappingResult.Rejected).errors.contains(VisitValidationError.SERVER_REVERIFICATION_REQUIRED))

        val networkFailAuth = AuthOutcome.Failure(AuthFailureReason.NETWORK_UNAVAILABLE, "offline")
        val netFailRes = VisitFirestoreMapper.toFirestorePayload(visit, networkFailAuth, provider, "UPCOMING", now)
        assertTrue(netFailRes is VisitMappingResult.Rejected)
        assertTrue((netFailRes as VisitMappingResult.Rejected).errors.contains(VisitValidationError.SERVER_REVERIFICATION_REQUIRED))

        // 3. Stale AuthOutcome after logout (currentSession == null) -> MUST block sync
        val validProofAuth = serverAuth(user = supUser, serverVerified = true, sessionEpoch = 1L)
        val loggedOutProvider = AuthSessionProvider { null }
        val afterLogoutMap = VisitFirestoreMapper.toFirestorePayload(visit, validProofAuth, loggedOutProvider, "UPCOMING", now)
        assertTrue(afterLogoutMap is VisitMappingResult.Rejected)
        assertTrue((afterLogoutMap as VisitMappingResult.Rejected).errors.contains(VisitValidationError.UNAUTHENTICATED))

        // 4. Stale AuthOutcome from old epoch even if same UID signed back in -> MUST block sync
        val newEpochProvider = sessionProviderFor(supUser, sessionEpoch = 2L)
        val staleEpochMap = VisitFirestoreMapper.toFirestorePayload(visit, validProofAuth, newEpochProvider, "UPCOMING", now)
        assertTrue(staleEpochMap is VisitMappingResult.Rejected)
        assertTrue((staleEpochMap as VisitMappingResult.Rejected).errors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))

        // 5. User A's AuthOutcome + User A's visit while live session is User B -> MUST block sync
        val userB = supervisorUser(uid = "uid_user_b", employeeId = "supb002", administrationId = "admin_b")
        val userBProvider = sessionProviderFor(userB, sessionEpoch = 5L)
        val crossSessionMap = VisitFirestoreMapper.toFirestorePayload(visit, validProofAuth, userBProvider, "UPCOMING", now)
        assertTrue(crossSessionMap is VisitMappingResult.Rejected)
        val crossErrors = (crossSessionMap as VisitMappingResult.Rejected).errors
        assertTrue(crossErrors.contains(VisitValidationError.UID_MISMATCH))
        assertTrue(crossErrors.contains(VisitValidationError.STALE_AUTH_VERIFICATION))

        // 6. Account deactivated / unapproved on cloud -> distinct clear block errors
        val inactiveFailure = AuthOutcome.Failure(AuthFailureReason.ACCOUNT_INACTIVE, "معطل")
        val inactiveFailMap = VisitFirestoreMapper.toFirestorePayload(visit, inactiveFailure, provider, "UPCOMING", now)
        assertTrue((inactiveFailMap as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ACCOUNT_INACTIVE))

        val unapprovedFailure = AuthOutcome.Failure(AuthFailureReason.ACCOUNT_NOT_APPROVED, "غير معتمد")
        val unapprovedFailMap = VisitFirestoreMapper.toFirestorePayload(visit, unapprovedFailure, provider, "UPCOMING", now)
        assertTrue((unapprovedFailMap as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ACCOUNT_NOT_APPROVED))

        val inactiveUser = supervisorUser(uid = "uid_original_supervisor", isActive = false)
        val inactiveMap = VisitFirestoreMapper.toFirestorePayload(visit, serverAuth(inactiveUser), provider, "UPCOMING", now)
        assertTrue((inactiveMap as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ACCOUNT_INACTIVE))

        val unapprovedUser = supervisorUser(uid = "uid_original_supervisor", isApproved = false)
        val unapprovedMap = VisitFirestoreMapper.toFirestorePayload(visit, serverAuth(unapprovedUser), provider, "UPCOMING", now)
        assertTrue((unapprovedMap as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ACCOUNT_NOT_APPROVED))

        // 7. UID, employeeId, internalEmail, administrationId, role mismatches
        val differentUidUser = supervisorUser(uid = "uid_other_supervisor")
        assertTrue((VisitFirestoreMapper.toFirestorePayload(visit, serverAuth(differentUidUser), sessionProviderFor(differentUidUser), "UPCOMING", now) as VisitMappingResult.Rejected).errors.contains(VisitValidationError.UID_MISMATCH))

        val differentEmpUser = supervisorUser(uid = "uid_original_supervisor", employeeId = "supb002")
        assertTrue((VisitFirestoreMapper.toFirestorePayload(visit, serverAuth(differentEmpUser), sessionProviderFor(differentEmpUser), "UPCOMING", now) as VisitMappingResult.Rejected).errors.contains(VisitValidationError.EMPLOYEE_ID_MISMATCH))

        val badEmailUser = supervisorUser(uid = "uid_original_supervisor", internalEmail = "other@system.internal")
        assertTrue((VisitFirestoreMapper.toFirestorePayload(visit, serverAuth(badEmailUser), sessionProviderFor(badEmailUser), "UPCOMING", now) as VisitMappingResult.Rejected).errors.contains(VisitValidationError.INVALID_USER_EMAIL))

        val differentAdminUser = supervisorUser(uid = "uid_original_supervisor", administrationId = "admin_b")
        assertTrue((VisitFirestoreMapper.toFirestorePayload(visit, serverAuth(differentAdminUser), sessionProviderFor(differentAdminUser), "UPCOMING", now) as VisitMappingResult.Rejected).errors.contains(VisitValidationError.ADMINISTRATION_MISMATCH))

        val managerUser = supervisorUser(uid = "uid_original_supervisor", role = UserRole.ADMINISTRATION_MANAGER)
        assertTrue((VisitFirestoreMapper.toFirestorePayload(visit, serverAuth(managerUser), sessionProviderFor(managerUser), "UPCOMING", now) as VisitMappingResult.Rejected).errors.contains(VisitValidationError.UNAUTHORIZED_ROLE))
    }

    @Test
    fun syncValidationAndMapper_blockIncompleteLegacyRecordsEvenIfSyncStatusIsPending() {
        val complete = validNewVisit(syncStatus = VisitSyncStatus.PENDING)
        val auth = serverAuth()
        val session = liveSessionFor()
        val provider = sessionProviderFor()

        val legacyCases = listOf(
            complete.copy(uid = null),
            complete.copy(assignmentId = null),
            complete.copy(status = null),
            complete.copy(isExempted = null),
            complete.copy(createdAt = null),
            complete.copy(uid = null, assignmentId = null, status = null, isExempted = null, createdAt = null)
        )

        legacyCases.forEach { legacyVisit ->
            assertFalse(legacyVisit.hasCompleteFirestoreFields)

            val syncRes = VisitValidator.validateForSync(legacyVisit, auth, session, "UPCOMING", now)
            assertTrue(syncRes is VisitValidationResult.Invalid)
            assertEquals(listOf(VisitValidationError.INCOMPLETE_LEGACY_RECORD), (syncRes as VisitValidationResult.Invalid).errors)

            val mapRes = VisitFirestoreMapper.toFirestorePayload(legacyVisit, auth, provider, "UPCOMING", now)
            assertTrue(mapRes is VisitMappingResult.Rejected)
            assertEquals(listOf(VisitValidationError.INCOMPLETE_LEGACY_RECORD), (mapRes as VisitMappingResult.Rejected).errors)
        }
    }

    @Test
    fun createdAtPolicy_allowsMisconfiguredDeviceClockLocallyButRequiresValidTrustedServerTimeForSync() {
        val auth = serverAuth()
        val session = liveSessionFor()
        val provider = sessionProviderFor()

        // 1. Misconfigured device clock (pre-2024, e.g. 2020-01-01) MUST NOT block valid local creation
        val pre2024CreatedAt = 1_577_836_800_000L
        val misconfiguredClockVisit = validNewVisit(createdAt = pre2024CreatedAt)
        val localCreationRes = VisitValidator.validateForCreation(misconfiguredClockVisit)
        assertTrue(localCreationRes is VisitValidationResult.Valid)

        // 2. Sync MUST fail when trustedServerTimeMillis is null (device clock is NOT trusted as server time)
        val noServerTimeRes = VisitValidator.validateForSync(
            visit = validNewVisit(),
            authOutcome = auth,
            currentAuthSession = session,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = null
        )
        assertTrue(noServerTimeRes is VisitValidationResult.Invalid)
        assertTrue((noServerTimeRes as VisitValidationResult.Invalid).errors.contains(VisitValidationError.UNVERIFIED_SERVER_TIME))

        // 3. Sync MUST fail when trustedServerTimeMillis is invalid (<= 0 or pre-2024)
        listOf(0L, -1000L, 1_577_836_800_000L).forEach { invalidServerTime ->
            val invalidTimeRes = VisitFirestoreMapper.toFirestorePayload(
                visit = validNewVisit(),
                authOutcome = auth,
                authSessionProvider = provider,
                assignmentStatus = "UPCOMING",
                trustedServerTimeMillis = invalidServerTime
            )
            assertTrue(invalidTimeRes is VisitMappingResult.Rejected)
            assertTrue((invalidTimeRes as VisitMappingResult.Rejected).errors.contains(VisitValidationError.INVALID_TRUSTED_SERVER_TIME))
        }

        // 4. Device clock ahead of server time (createdAt > trustedServerTimeMillis) -> blocked for sync
        val aheadVisit = validNewVisit(createdAt = now - 500L)
        val serverBehindTime = now - 60_000L
        val serverSkewRes = VisitFirestoreMapper.toFirestorePayload(
            visit = aheadVisit,
            authOutcome = auth,
            authSessionProvider = provider,
            assignmentStatus = "UPCOMING",
            trustedServerTimeMillis = serverBehindTime
        )
        assertTrue(serverSkewRes is VisitMappingResult.Rejected)
        assertTrue((serverSkewRes as VisitMappingResult.Rejected).errors.contains(VisitValidationError.CLOCK_SKEW_CREATED_AT))

        // 5. Device clock behind server time -> valid & preserves original createdAt verbatim
        val originalCreatedAt = now - 3_600_000L
        val validOfflineVisit = validNewVisit(createdAt = originalCreatedAt)
        val uploadServerTime = now + 7_200_000L
        val mapRes = VisitFirestoreMapper.toFirestorePayload(
            visit = validOfflineVisit,
            authOutcome = auth,
            authSessionProvider = provider,
            assignmentStatus = "DUE_TODAY",
            trustedServerTimeMillis = uploadServerTime
        )
        assertTrue(mapRes is VisitMappingResult.Success)
        val authorized = VisitFirestoreMapper.authorizePayloadForWrite(
            prepared = mapRes as VisitMappingResult.Success,
            authOutcome = auth,
            authSessionProvider = provider
        )
        assertTrue(authorized is VisitWriteAuthorizationResult.Authorized)
        val payload = (authorized as VisitWriteAuthorizationResult.Authorized).payload
        assertEquals(Timestamp(Date(originalCreatedAt)), payload["createdAt"])
    }
}
