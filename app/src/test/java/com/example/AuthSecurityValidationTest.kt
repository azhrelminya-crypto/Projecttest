package com.example

import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.AuthVerificationState
import com.example.domain.model.SignOutResult
import com.example.domain.model.User
import com.example.domain.model.UserRole
import com.example.domain.repository.AuthRepository
import com.example.domain.usecase.LoginUseCase
import com.example.domain.usecase.SignOutUseCase
import com.example.domain.usecase.VerifySessionUseCase
import com.example.presentation.auth.LoginViewModel
import com.example.security.EmployeeIdAuthMapper
import com.example.security.RemoteUserSnapshotData
import com.example.security.UserProfileValidationResult
import com.example.security.UserProfileValidator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthSecurityValidationTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun normalizeAndDeriveEmail_isDeterministicAndValidatesFormat() {
        val normalized = EmployeeIdAuthMapper.normalize("  EMP-2026_01  ")
        assertEquals("emp-2026_01", normalized)
        assertTrue(EmployeeIdAuthMapper.isValidNormalizedId(normalized))
        assertEquals("emp.emp-2026_01@system.internal", EmployeeIdAuthMapper.deriveInternalEmail(normalized))
        assertEquals(
            "emp-2026_01",
            EmployeeIdAuthMapper.extractEmployeeIdFromEmail("emp.emp-2026_01@system.internal")
        )
        assertNull(
            EmployeeIdAuthMapper.extractEmployeeIdFromEmail("emp-2026_01@system.internal")
        )
        assertEquals(
            "employee123",
            EmployeeIdAuthMapper.extractEmployeeIdFromEmail("emp.employee123@system.internal")
        )
        assertNull(
            EmployeeIdAuthMapper.extractEmployeeIdFromEmail("employee123@system.internal")
        )
        assertFalse(EmployeeIdAuthMapper.isValidNormalizedId("ab"))
        assertFalse(EmployeeIdAuthMapper.isValidNormalizedId("emp@evil.com"))
    }

    private fun validSnapshot(
        exists: Boolean = true,
        uid: String? = "uid_123456",
        employeeId: String? = "sup001",
        fullName: String? = "أحمد محمد",
        roleRaw: String? = "SUPERVISOR",
        administrationId: String? = "admin_east",
        internalEmail: String? = "emp.sup001@system.internal",
        isActive: Boolean? = true,
        isApproved: Boolean? = true,
        specialization: Any? = "رياضيات",
        phone: Any? = null,
        rawCreatedAt: Any? = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
        rawUpdatedAt: Any? = null
    ) = RemoteUserSnapshotData(
        exists = exists,
        uid = uid,
        employeeId = employeeId,
        fullName = fullName,
        roleRaw = roleRaw,
        administrationId = administrationId,
        specialization = specialization,
        phone = phone,
        internalEmail = internalEmail,
        isActive = isActive,
        isApproved = isApproved,
        rawCreatedAt = rawCreatedAt,
        rawUpdatedAt = rawUpdatedAt
    )

    @Test
    fun validator_acceptsValidApprovedActiveUser() {
        val result = UserProfileValidator.validate(
            data = validSnapshot(),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(result is UserProfileValidationResult.Valid)
        val user = (result as UserProfileValidationResult.Valid).user
        assertEquals(UserRole.SUPERVISOR, user.role)
        assertEquals("admin_east", user.administrationId)
    }

    @Test
    fun validator_rejectsMissingDocument() {
        val result = UserProfileValidator.validate(
            data = validSnapshot(exists = false),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertEquals(AuthFailureReason.PROFILE_NOT_FOUND, (result as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun validator_rejectsMismatchedUid() {
        val result = UserProfileValidator.validate(
            data = validSnapshot(uid = "uid_other_person"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertEquals(AuthFailureReason.UID_MISMATCH, (result as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun validator_rejectsMismatchedEmployeeIdAndEmail() {
        val empMismatch = UserProfileValidator.validate(
            data = validSnapshot(employeeId = "sup999"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertEquals(AuthFailureReason.EMPLOYEE_ID_MISMATCH, (empMismatch as UserProfileValidationResult.Invalid).reason)

        val emailMismatch = UserProfileValidator.validate(
            data = validSnapshot(internalEmail = "emp.sup999@system.internal"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (emailMismatch as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun validator_enforcesExactCaseSensitiveInternalEmailPolicy() {
        // 1. Exact literal match -> Success
        val exactMatch = UserProfileValidator.validate(
            data = validSnapshot(internalEmail = "emp.sup001@system.internal"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(exactMatch is UserProfileValidationResult.Valid)
        assertEquals("emp.sup001@system.internal", (exactMatch as UserProfileValidationResult.Valid).user.internalEmail)

        // 2. Uppercase prefix -> Failure (EMAIL_MISMATCH)
        val upperPrefix = UserProfileValidator.validate(
            data = validSnapshot(internalEmail = "EMP.sup001@system.internal"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(upperPrefix is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (upperPrefix as UserProfileValidationResult.Invalid).reason)

        // 3. Uppercase employeeId -> Failure (EMAIL_MISMATCH)
        val upperEmpId = UserProfileValidator.validate(
            data = validSnapshot(internalEmail = "emp.SUP001@system.internal"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(upperEmpId is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (upperEmpId as UserProfileValidationResult.Invalid).reason)

        // 4. Uppercase domain -> Failure (EMAIL_MISMATCH)
        val upperDomain = UserProfileValidator.validate(
            data = validSnapshot(internalEmail = "emp.sup001@SYSTEM.INTERNAL"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(upperDomain is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (upperDomain as UserProfileValidationResult.Invalid).reason)

        // 5. Surrounding whitespace -> Failure (EMAIL_MISMATCH)
        val paddedEmail = UserProfileValidator.validate(
            data = validSnapshot(internalEmail = " emp.sup001@system.internal "),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(paddedEmail is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (paddedEmail as UserProfileValidationResult.Invalid).reason)

        // 6. Null value -> Failure (EMAIL_MISMATCH)
        val nullEmail = UserProfileValidator.validate(
            data = validSnapshot(internalEmail = null),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(nullEmail is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (nullEmail as UserProfileValidationResult.Invalid).reason)

        // 7. Empty string -> Failure (EMAIL_MISMATCH)
        val emptyEmail = UserProfileValidator.validate(
            data = validSnapshot(internalEmail = ""),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(emptyEmail is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.EMAIL_MISMATCH, (emptyEmail as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun validator_rejectsInactiveAndUnapprovedAccounts() {
        val inactive = UserProfileValidator.validate(
            data = validSnapshot(isActive = false),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertEquals(AuthFailureReason.ACCOUNT_INACTIVE, (inactive as UserProfileValidationResult.Invalid).reason)

        val unapproved = UserProfileValidator.validate(
            data = validSnapshot(isApproved = false),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertEquals(AuthFailureReason.ACCOUNT_NOT_APPROVED, (unapproved as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun validator_rejectsUnknownRoleAndInvalidAdministration() {
        val unknownRole = UserProfileValidator.validate(
            data = validSnapshot(roleRaw = "ROOT_USER"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertEquals(AuthFailureReason.UNKNOWN_ROLE, (unknownRole as UserProfileValidationResult.Invalid).reason)

        val invalidAdmin = UserProfileValidator.validate(
            data = validSnapshot(roleRaw = "ADMINISTRATION_MANAGER", administrationId = "ALL"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertEquals(AuthFailureReason.INVALID_ADMINISTRATION, (invalidAdmin as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun validator_validatesAdministrationIdPolicy() {
        // 1. Accepted: "ALL" with GENERAL_ADMIN
        val generalAll = UserProfileValidator.validate(
            data = validSnapshot(roleRaw = "GENERAL_ADMIN", administrationId = "ALL"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(generalAll is UserProfileValidationResult.Valid)
        assertEquals("ALL", (generalAll as UserProfileValidationResult.Valid).user.administrationId)

        // 2. Accepted: valid administrationId with SUPERVISOR & ADMINISTRATION_MANAGER
        val supValid = UserProfileValidator.validate(
            data = validSnapshot(roleRaw = "SUPERVISOR", administrationId = "admin_east"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(supValid is UserProfileValidationResult.Valid)

        val mgrValid = UserProfileValidator.validate(
            data = validSnapshot(roleRaw = "ADMINISTRATION_MANAGER", administrationId = "admin-west_01"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(mgrValid is UserProfileValidationResult.Valid)

        // 3. Rejected: leading/trailing spaces, tab, newline
        val whitespaceCases = listOf(
            " admin_east",
            "admin_east ",
            " admin_east ",
            "\tadmin_east",
            "admin_east\t",
            "\nadmin_east",
            "admin_east\n",
            " ALL "
        )
        whitespaceCases.forEach { badAdmin ->
            val role = if (badAdmin.contains("ALL")) "GENERAL_ADMIN" else "SUPERVISOR"
            val res = UserProfileValidator.validate(
                data = validSnapshot(roleRaw = role, administrationId = badAdmin),
                expectedAuthUid = "uid_123456",
                expectedEmployeeId = "sup001",
                expectedInternalEmail = "emp.sup001@system.internal"
            )
            assertTrue("Expected failure for '$badAdmin'", res is UserProfileValidationResult.Invalid)
            assertEquals(AuthFailureReason.INVALID_ADMINISTRATION, (res as UserProfileValidationResult.Invalid).reason)
        }

        // 4. Rejected: null, empty, too short (<2), disallowed chars
        val invalidFormatCases = listOf(null, "", "a", "admin@east", "admin east", "إدارة")
        invalidFormatCases.forEach { badAdmin ->
            val res = UserProfileValidator.validate(
                data = validSnapshot(roleRaw = "SUPERVISOR", administrationId = badAdmin),
                expectedAuthUid = "uid_123456",
                expectedEmployeeId = "sup001",
                expectedInternalEmail = "emp.sup001@system.internal"
            )
            assertTrue("Expected failure for '$badAdmin'", res is UserProfileValidationResult.Invalid)
            assertEquals(AuthFailureReason.INVALID_ADMINISTRATION, (res as UserProfileValidationResult.Invalid).reason)
        }

        // 5. Rejected: "ALL" for non-GENERAL_ADMIN roles
        listOf("SUPERVISOR", "ADMINISTRATION_MANAGER", "GENERAL_SUPERVISOR").forEach { nonGeneralRole ->
            val res = UserProfileValidator.validate(
                data = validSnapshot(roleRaw = nonGeneralRole, administrationId = "ALL"),
                expectedAuthUid = "uid_123456",
                expectedEmployeeId = "sup001",
                expectedInternalEmail = "emp.sup001@system.internal"
            )
            assertTrue("Expected failure for role $nonGeneralRole with ALL", res is UserProfileValidationResult.Invalid)
            assertEquals(AuthFailureReason.INVALID_ADMINISTRATION, (res as UserProfileValidationResult.Invalid).reason)
        }

        // 6. Rejected: GENERAL_ADMIN with anything other than strictly "ALL"
        listOf("admin_a", "admin_east", "MINYA_AZHARI_ZONE", "all", "All").forEach { badGeneralAdminId ->
            val res = UserProfileValidator.validate(
                data = validSnapshot(roleRaw = "GENERAL_ADMIN", administrationId = badGeneralAdminId),
                expectedAuthUid = "uid_123456",
                expectedEmployeeId = "sup001",
                expectedInternalEmail = "emp.sup001@system.internal"
            )
            assertTrue("Expected failure for GENERAL_ADMIN with '$badGeneralAdminId'", res is UserProfileValidationResult.Invalid)
            assertEquals(AuthFailureReason.INVALID_ADMINISTRATION, (res as UserProfileValidationResult.Invalid).reason)
        }

        // 7. GENERAL_SUPERVISOR requires strictly MINYA_AZHARI_ZONE
        val gsupValid = UserProfileValidator.validate(
            data = validSnapshot(roleRaw = "GENERAL_SUPERVISOR", administrationId = "MINYA_AZHARI_ZONE"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(gsupValid is UserProfileValidationResult.Valid)
        val gsupBad = UserProfileValidator.validate(
            data = validSnapshot(roleRaw = "GENERAL_SUPERVISOR", administrationId = "admin_east"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(gsupBad is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.INVALID_ADMINISTRATION, (gsupBad as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun validator_validatesUnicodeDiacriticsCombiningAndEmojiLengths() {
        // Arabic text
        val arabicValid = UserProfileValidator.validate(
            data = validSnapshot(fullName = "أحمد محمد"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(arabicValid is UserProfileValidationResult.Valid)

        // Arabic with diacritics (tashkeel): "مُحَمَّد" has UTF-16 length 7
        val tashkeelValid = UserProfileValidator.validate(
            data = validSnapshot(fullName = "مُحَمَّد"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(tashkeelValid is UserProfileValidationResult.Valid)

        val tashkeel100 = UserProfileValidator.validate(
            data = validSnapshot(fullName = "مَ".repeat(50)),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(tashkeel100 is UserProfileValidationResult.Valid)

        val tashkeel102 = UserProfileValidator.validate(
            data = validSnapshot(fullName = "مَ".repeat(51)),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(tashkeel102 is UserProfileValidationResult.Invalid)

        // Combining character: "a\u0301" has UTF-16 length 2 (accepted)
        val combining2 = UserProfileValidator.validate(
            data = validSnapshot(fullName = "a\u0301"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(combining2 is UserProfileValidationResult.Valid)

        val combining102 = UserProfileValidator.validate(
            data = validSnapshot(fullName = "a\u0301".repeat(51)),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(combining102 is UserProfileValidationResult.Invalid)

        // Emoji surrogate pair: in Kotlin JVM String.length, "😀".length == 2 (UTF-16 code units).
        // Confirmed in Firestore Emulator Audit 44: rules size() also counts UTF-16 code units (2..100).
        val singleEmoji = UserProfileValidator.validate(
            data = validSnapshot(fullName = "😀"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(singleEmoji is UserProfileValidationResult.Valid)

        val emoji50 = UserProfileValidator.validate(
            data = validSnapshot(fullName = "😀".repeat(50)),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(emoji50 is UserProfileValidationResult.Valid)

        val emoji51 = UserProfileValidator.validate(
            data = validSnapshot(fullName = "😀".repeat(51)),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(emoji51 is UserProfileValidationResult.Invalid)
    }

    @Test
    fun validator_validatesFullNameBoundaries() {
        // Empty name
        val emptyName = UserProfileValidator.validate(
            data = validSnapshot(fullName = ""),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(emptyName is UserProfileValidationResult.Invalid)

        // Whitespace-only name
        val whitespaceName = UserProfileValidator.validate(
            data = validSnapshot(fullName = "   "),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(whitespaceName is UserProfileValidationResult.Invalid)

        // Tab and Newline whitespace-only name
        val tabNewlineName = UserProfileValidator.validate(
            data = validSnapshot(fullName = "\t\n   "),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(tabNewlineName is UserProfileValidationResult.Invalid)

        // 1-char name (too short, min is 2)
        val shortName = UserProfileValidator.validate(
            data = validSnapshot(fullName = "أ"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(shortName is UserProfileValidationResult.Invalid)

        // 2-char name with surrounding Tab and Newline (valid after trim)
        val validPadded = UserProfileValidator.validate(
            data = validSnapshot(fullName = "\t أح \n"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(validPadded is UserProfileValidationResult.Valid)
        assertEquals("أح", (validPadded as UserProfileValidationResult.Valid).user.fullName)

        // 2-char name (valid)
        val validShort = UserProfileValidator.validate(
            data = validSnapshot(fullName = "أح"),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(validShort is UserProfileValidationResult.Valid)

        // 100-char name (valid)
        val exact100 = "أ".repeat(100)
        val valid100 = UserProfileValidator.validate(
            data = validSnapshot(fullName = exact100),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(valid100 is UserProfileValidationResult.Valid)

        // >100-char name (too long)
        val over100 = "أ".repeat(101)
        val invalid101 = UserProfileValidator.validate(
            data = validSnapshot(fullName = over100),
            expectedAuthUid = "uid_123456",
            expectedEmployeeId = "sup001",
            expectedInternalEmail = "emp.sup001@system.internal"
        )
        assertTrue(invalid101 is UserProfileValidationResult.Invalid)
    }

    @Test
    fun validator_validatesSpecializationBoundariesAndTypes() {
        // Absence of optional field (null)
        val absentSpec = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "أحمد",
            roleRaw = "SUPERVISOR",
            administrationId = "admin_east",
            specialization = null,
            phone = null,
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
            rawUpdatedAt = null
        )
        assertTrue(UserProfileValidator.validate(absentSpec, "uid_123456", "sup001", "emp.sup001@system.internal") is UserProfileValidationResult.Valid)

        // Specialization length 100
        val spec100 = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "أحمد",
            roleRaw = "SUPERVISOR",
            administrationId = "admin_east",
            specialization = "ت".repeat(100),
            phone = null,
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
            rawUpdatedAt = null
        )
        assertTrue(UserProfileValidator.validate(spec100, "uid_123456", "sup001", "emp.sup001@system.internal") is UserProfileValidationResult.Valid)

        // Specialization length >100
        val spec101 = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "أحمد",
            roleRaw = "SUPERVISOR",
            administrationId = "admin_east",
            specialization = "ت".repeat(101),
            phone = null,
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
            rawUpdatedAt = null
        )
        assertTrue(UserProfileValidator.validate(spec101, "uid_123456", "sup001", "emp.sup001@system.internal") is UserProfileValidationResult.Invalid)

        // Non-String specialization type (e.g. Int)
        val specNonString = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "أحمد",
            roleRaw = "SUPERVISOR",
            administrationId = "admin_east",
            specialization = 12345,
            phone = null,
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
            rawUpdatedAt = null
        )
        assertTrue(UserProfileValidator.validate(specNonString, "uid_123456", "sup001", "emp.sup001@system.internal") is UserProfileValidationResult.Invalid)
    }

    @Test
    fun validator_validatesPhoneBoundariesAndTypes() {
        // Phone length 30
        val phone30 = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "أحمد",
            roleRaw = "SUPERVISOR",
            administrationId = "admin_east",
            specialization = null,
            phone = "1".repeat(30),
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
            rawUpdatedAt = null
        )
        assertTrue(UserProfileValidator.validate(phone30, "uid_123456", "sup001", "emp.sup001@system.internal") is UserProfileValidationResult.Valid)

        // Phone length >30
        val phone31 = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "أحمد",
            roleRaw = "SUPERVISOR",
            administrationId = "admin_east",
            specialization = null,
            phone = "1".repeat(31),
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
            rawUpdatedAt = null
        )
        assertTrue(UserProfileValidator.validate(phone31, "uid_123456", "sup001", "emp.sup001@system.internal") is UserProfileValidationResult.Invalid)

        // Non-String phone type (e.g. Boolean)
        val phoneNonString = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "أحمد",
            roleRaw = "SUPERVISOR",
            administrationId = "admin_east",
            specialization = null,
            phone = true,
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
            rawUpdatedAt = null
        )
        assertTrue(UserProfileValidator.validate(phoneNonString, "uid_123456", "sup001", "emp.sup001@system.internal") is UserProfileValidationResult.Invalid)
    }

    @Test
    fun validator_specializationAndPhoneWhitespaceAndTrimming() {
        // Helper to build snapshot with specific specialization and phone
        fun snapshotWith(spec: Any?, ph: Any?) = RemoteUserSnapshotData(
            exists = true,
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "أحمد محمد",
            roleRaw = "SUPERVISOR",
            administrationId = "admin_east",
            specialization = spec,
            phone = ph,
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(1700000000000L)),
            rawUpdatedAt = null
        )

        // Specialization: empty string, whitespace-only, Tab, Newline convert to null
        val res1 = UserProfileValidator.validate(snapshotWith(spec = "", ph = null), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res1 is UserProfileValidationResult.Valid)
        assertNull((res1 as UserProfileValidationResult.Valid).user.specialization)

        val res2 = UserProfileValidator.validate(snapshotWith(spec = "   ", ph = null), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res2 is UserProfileValidationResult.Valid)
        assertNull((res2 as UserProfileValidationResult.Valid).user.specialization)

        val res3 = UserProfileValidator.validate(snapshotWith(spec = "\t", ph = null), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res3 is UserProfileValidationResult.Valid)
        assertNull((res3 as UserProfileValidationResult.Valid).user.specialization)

        val res4 = UserProfileValidator.validate(snapshotWith(spec = "\n", ph = null), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res4 is UserProfileValidationResult.Valid)
        assertNull((res4 as UserProfileValidationResult.Valid).user.specialization)

        // Specialization: padded string saved after trim
        val res5 = UserProfileValidator.validate(snapshotWith(spec = "  رياضيات  ", ph = null), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res5 is UserProfileValidationResult.Valid)
        assertEquals("رياضيات", (res5 as UserProfileValidationResult.Valid).user.specialization)

        // Phone: empty string, whitespace-only, Tab, Newline convert to null
        val res6 = UserProfileValidator.validate(snapshotWith(spec = null, ph = ""), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res6 is UserProfileValidationResult.Valid)
        assertNull((res6 as UserProfileValidationResult.Valid).user.phone)

        val res7 = UserProfileValidator.validate(snapshotWith(spec = null, ph = "   "), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res7 is UserProfileValidationResult.Valid)
        assertNull((res7 as UserProfileValidationResult.Valid).user.phone)

        val res8 = UserProfileValidator.validate(snapshotWith(spec = null, ph = "\t"), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res8 is UserProfileValidationResult.Valid)
        assertNull((res8 as UserProfileValidationResult.Valid).user.phone)

        val res9 = UserProfileValidator.validate(snapshotWith(spec = null, ph = "\n"), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res9 is UserProfileValidationResult.Valid)
        assertNull((res9 as UserProfileValidationResult.Valid).user.phone)

        // Phone: padded string saved after trim
        val res10 = UserProfileValidator.validate(snapshotWith(spec = null, ph = "  012345  "), "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res10 is UserProfileValidationResult.Valid)
        assertEquals("012345", (res10 as UserProfileValidationResult.Valid).user.phone)
    }

    @Test
    fun validator_validatesCreatedAtPolicy() {
        val validTs = com.google.firebase.Timestamp(java.util.Date(1700000000000L))

        // 1. Valid Timestamp -> Success
        val validDoc = validSnapshot(rawCreatedAt = validTs)
        val res1 = UserProfileValidator.validate(validDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res1 is UserProfileValidationResult.Valid)
        assertEquals(1700000000000L, (res1 as UserProfileValidationResult.Valid).user.createdAt)

        // 2. Missing field (null) -> Failure
        val missingDoc = validSnapshot(rawCreatedAt = null)
        val res2 = UserProfileValidator.validate(missingDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res2 is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (res2 as UserProfileValidationResult.Invalid).reason)

        // 3. String instead of Timestamp -> Failure
        val stringDoc = validSnapshot(rawCreatedAt = "2026-01-01T00:00:00Z")
        val res3 = UserProfileValidator.validate(stringDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res3 is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (res3 as UserProfileValidationResult.Invalid).reason)

        // 4. Long instead of Timestamp -> Failure
        val longDoc = validSnapshot(rawCreatedAt = 1700000000000L)
        val res4 = UserProfileValidator.validate(longDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res4 is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (res4 as UserProfileValidationResult.Invalid).reason)

        // 5. Invalid non-positive Timestamp (0L or negative) -> Failure
        val zeroDoc = validSnapshot(rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(0L)))
        val res5 = UserProfileValidator.validate(zeroDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res5 is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (res5 as UserProfileValidationResult.Invalid).reason)

        val negativeDoc = validSnapshot(rawCreatedAt = com.google.firebase.Timestamp(java.util.Date(-5000L)))
        val res6 = UserProfileValidator.validate(negativeDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res6 is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (res6 as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun validator_validatesUpdatedAtPolicy() {
        val validTs = com.google.firebase.Timestamp(java.util.Date(1700000000000L))

        // 1. Missing field (rawUpdatedAt = null) -> accepted
        val missingDoc = validSnapshot(rawUpdatedAt = null)
        val res1 = UserProfileValidator.validate(missingDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res1 is UserProfileValidationResult.Valid)

        // 2. Explicit null (rawUpdatedAt = null) -> accepted
        val nullDoc = validSnapshot(rawUpdatedAt = null)
        val res2 = UserProfileValidator.validate(nullDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res2 is UserProfileValidationResult.Valid)

        // 3. Valid Timestamp -> accepted
        val validDoc = validSnapshot(rawUpdatedAt = validTs)
        val res3 = UserProfileValidator.validate(validDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res3 is UserProfileValidationResult.Valid)

        // 4. String instead of Timestamp -> rejected
        val stringDoc = validSnapshot(rawUpdatedAt = "2026-01-01")
        val res4 = UserProfileValidator.validate(stringDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res4 is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (res4 as UserProfileValidationResult.Invalid).reason)

        // 5. Long instead of Timestamp -> rejected
        val longDoc = validSnapshot(rawUpdatedAt = 1700000000000L)
        val res5 = UserProfileValidator.validate(longDoc, "uid_123456", "sup001", "emp.sup001@system.internal")
        assertTrue(res5 is UserProfileValidationResult.Invalid)
        assertEquals(AuthFailureReason.UNKNOWN_ERROR, (res5 as UserProfileValidationResult.Invalid).reason)
    }

    @Test
    fun loginViewModel_handlesSuccessAndFailureWithoutBypass() = runTest {
        val fakeRepo = FakeAuthRepository()
        val viewModel = LoginViewModel(
            loginUseCase = LoginUseCase(fakeRepo),
            verifySessionUseCase = VerifySessionUseCase(fakeRepo),
            signOutUseCase = SignOutUseCase(fakeRepo),
            authRepository = fakeRepo
        )
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isCheckingSession)
        assertNull(viewModel.uiState.value.authenticatedUser)

        // Wrong credentials
        fakeRepo.nextOutcome = AuthOutcome.Failure(AuthFailureReason.INVALID_CREDENTIALS, "كلمة المرور غير صحيحة")
        viewModel.onEmployeeIdChange("sup001")
        viewModel.onPasswordChange("wrong")
        viewModel.login()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.authenticatedUser)
        assertEquals("كلمة المرور غير صحيحة", viewModel.uiState.value.errorMessage)

        // Valid verified login
        val verifiedUser = User(
            uid = "uid_123456",
            employeeId = "sup001",
            fullName = "موجه أول",
            role = UserRole.SUPERVISOR,
            administrationId = "admin_east",
            specialization = null,
            phone = null,
            internalEmail = "emp.sup001@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = 1700000000000L
        )
        fakeRepo.nextOutcome = AuthOutcome.Success(
            user = verifiedUser,
            verificationState = AuthVerificationState.ServerVerified(
                uid = verifiedUser.uid,
                employeeId = verifiedUser.employeeId,
                internalEmail = verifiedUser.internalEmail,
                sessionEpoch = 1L
            )
        )
        viewModel.onPasswordChange("correct123")
        viewModel.login()
        advanceUntilIdle()
        assertEquals(verifiedUser, viewModel.uiState.value.authenticatedUser)
        assertFalse(viewModel.uiState.value.isOfflineUnverifiedSession)
        assertNull(viewModel.uiState.value.errorMessage)

        // Logout clears authenticated user and offline flag
        viewModel.logout()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.authenticatedUser)
        assertFalse(viewModel.uiState.value.isOfflineUnverifiedSession)
    }

    @Test
    fun loginViewModel_resetsIsOfflineUnverifiedSessionOnFreshCloudLoginLogoutAndAccountSwitch() = runTest {
        val userA = User(
            uid = "uid_a",
            employeeId = "supa01",
            fullName = "موجه أ",
            role = UserRole.SUPERVISOR,
            administrationId = "admin_a",
            specialization = null,
            phone = null,
            internalEmail = "emp.supa01@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = 1700000000000L
        )
        val userB = User(
            uid = "uid_b",
            employeeId = "supb02",
            fullName = "موجه ب",
            role = UserRole.SUPERVISOR,
            administrationId = "admin_b",
            specialization = null,
            phone = null,
            internalEmail = "emp.supb02@system.internal",
            isActive = true,
            isApproved = true,
            createdAt = 1700000000000L
        )

        val fakeRepo = FakeAuthRepository().apply {
            sessionOutcome = AuthOutcome.Success(
                user = userA,
                verificationState = AuthVerificationState.OfflineCached
            )
        }
        val viewModel = LoginViewModel(
            loginUseCase = LoginUseCase(fakeRepo),
            verifySessionUseCase = VerifySessionUseCase(fakeRepo),
            signOutUseCase = SignOutUseCase(fakeRepo),
            authRepository = fakeRepo
        )
        advanceUntilIdle()
        assertEquals(userA, viewModel.uiState.value.authenticatedUser)
        assertTrue(viewModel.uiState.value.isOfflineUnverifiedSession)

        // Logout clears isOfflineUnverifiedSession
        viewModel.logout()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.authenticatedUser)
        assertFalse(viewModel.uiState.value.isOfflineUnverifiedSession)

        // Even if state previously had offline flag, switching to User B via fresh server-verified login resets it
        fakeRepo.nextOutcome = AuthOutcome.Success(
            user = userB,
            verificationState = AuthVerificationState.ServerVerified(
                uid = userB.uid,
                employeeId = userB.employeeId,
                internalEmail = userB.internalEmail,
                sessionEpoch = 2L
            )
        )
        viewModel.onEmployeeIdChange("supb02")
        viewModel.onPasswordChange("secret123")
        viewModel.login()
        advanceUntilIdle()
        assertEquals(userB, viewModel.uiState.value.authenticatedUser)
        // Switch back and verify SignOutResult.OperationInProgress clears user while displaying non-empty status message
        fakeRepo.nextSignOutResult = SignOutResult.OperationInProgress()
        viewModel.logout()
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.authenticatedUser)
        assertFalse(viewModel.uiState.value.isOfflineUnverifiedSession)
        assertFalse(viewModel.uiState.value.keepSignedIn)
        assertTrue(!viewModel.uiState.value.errorMessage.isNullOrBlank())
    }

    private class FakeAuthRepository : AuthRepository {
        var nextOutcome: AuthOutcome = AuthOutcome.Failure(AuthFailureReason.INVALID_CREDENTIALS, "خطأ")
        var sessionOutcome: AuthOutcome? = null
        var nextSignOutResult: SignOutResult = SignOutResult.Completed

        override suspend fun login(
            employeeId: String,
            password: String,
            rememberEmployeeId: Boolean,
            keepSignedIn: Boolean
        ): AuthOutcome = nextOutcome

        override suspend fun restorePersistentSession(): AuthOutcome? = sessionOutcome
        override suspend fun verifyActiveSession(): AuthOutcome? = sessionOutcome
        override suspend fun signOut(): SignOutResult = nextSignOutResult
        override fun getRememberedEmployeeId(): String = ""
        override fun isRememberEmployeeIdEnabled(): Boolean = false
        override fun isKeepSignedInEnabled(): Boolean = false
    }
}
