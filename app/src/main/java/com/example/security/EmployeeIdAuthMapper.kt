package com.example.security

import com.example.domain.model.OrgConstants
import com.example.domain.model.UserRole
import java.util.Locale

object EmployeeIdAuthMapper {
    private const val DOMAIN = "system.internal"
    private const val PREFIX = "emp."
    private val NORMALIZED_ID_REGEX = Regex("^[a-z0-9_-]{3,40}$")
    private val VALID_ADMIN_ID_REGEX = Regex("^[a-zA-Z0-9_-]{2,64}$")
    private val INTERNAL_EMAIL_REGEX = Regex("^emp\\.([a-z0-9_-]{3,40})@system\\.internal$")

    fun normalize(rawEmployeeId: String): String {
        return rawEmployeeId.trim().lowercase(Locale.ROOT)
    }

    fun isValidNormalizedId(normalizedId: String): Boolean {
        return NORMALIZED_ID_REGEX.matches(normalizedId)
    }

    fun deriveInternalEmail(normalizedId: String): String {
        return "$PREFIX$normalizedId@$DOMAIN"
    }

    fun extractEmployeeIdFromEmail(email: String?): String? {
        if (email.isNullOrBlank()) return null
        val match = INTERNAL_EMAIL_REGEX.matchEntire(email.trim().lowercase(Locale.ROOT))
        return match?.groupValues?.getOrNull(1)
    }

    fun normalizeEmailOrNull(email: String?): String? {
        if (email.isNullOrBlank()) return null
        return email.trim().lowercase(Locale.ROOT)
    }

    fun isValidAdministrationBinding(role: UserRole, administrationId: String): Boolean {
        if (administrationId.isBlank()) return false
        return when (role) {
            UserRole.GENERAL_ADMIN -> administrationId == "ALL"
            UserRole.ADMINISTRATION_MANAGER,
            UserRole.SUPERVISOR -> {
                administrationId != "ALL" &&
                    administrationId != OrgConstants.MINYA_AZHARI_ZONE_ID &&
                    VALID_ADMIN_ID_REGEX.matches(administrationId)
            }
            UserRole.GENERAL_SUPERVISOR -> {
                administrationId == OrgConstants.MINYA_AZHARI_ZONE_ID
            }
        }
    }
}
