package com.example.security

import com.example.domain.model.OrgConstants

enum class AdministrationValidationError {
    INVALID_ID,
    INVALID_NAME,
    INVALID_MANAGER_NAME,
    INVALID_CONTACT_INFO
}

sealed interface AdministrationValidationResult {
    data object Valid : AdministrationValidationResult
    data class Invalid(val errors: List<AdministrationValidationError>, val message: String) : AdministrationValidationResult
}

object AdministrationValidator {
    private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_-]{2,64}$")

    fun validate(
        administrationId: String,
        name: String,
        managerName: String,
        contactInfo: String?
    ): AdministrationValidationResult {
        val errors = mutableListOf<AdministrationValidationError>()

        val trimmedId = administrationId.trim()
        if (!VALID_ID_REGEX.matches(trimmedId) ||
            trimmedId == "ALL" ||
            trimmedId == OrgConstants.MINYA_AZHARI_ZONE_ID
        ) {
            errors += AdministrationValidationError.INVALID_ID
        }

        val trimmedName = name.trim()
        if (trimmedName.length !in 2..120) {
            errors += AdministrationValidationError.INVALID_NAME
        }

        val trimmedManager = managerName.trim()
        if (trimmedManager.length !in 2..100) {
            errors += AdministrationValidationError.INVALID_MANAGER_NAME
        }

        if (contactInfo != null && contactInfo.length > 200) {
            errors += AdministrationValidationError.INVALID_CONTACT_INFO
        }

        if (errors.isNotEmpty()) {
            val msg = when (errors.first()) {
                AdministrationValidationError.INVALID_ID -> "معرّف الإدارة يجب أن يكون بين 2 و64 حرفًا (أحرف إنجليزية، أرقام، شرطة، أو شرطة سفلى)."
                AdministrationValidationError.INVALID_NAME -> "اسم الإدارة يجب أن يكون بين 2 و120 حرفًا."
                AdministrationValidationError.INVALID_MANAGER_NAME -> "اسم مدير الإدارة يجب أن يكون بين 2 و100 حرف."
                AdministrationValidationError.INVALID_CONTACT_INFO -> "معلومات الاتصال يجب ألا تتجاوز 200 حرف."
            }
            return AdministrationValidationResult.Invalid(errors, msg)
        }

        return AdministrationValidationResult.Valid
    }
}
