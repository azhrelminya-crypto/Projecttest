package com.example.security

import com.example.domain.model.OrgConstants

enum class SchoolValidationError {
    INVALID_ID,
    INVALID_NAME,
    INVALID_TYPE,
    INVALID_ADMINISTRATION_ID,
    INVALID_ADDRESS,
    INVALID_LATITUDE,
    INVALID_LONGITUDE,
    TYPE_IMMUTABLE
}

sealed interface SchoolValidationResult {
    data object Valid : SchoolValidationResult
    data class Invalid(val errors: List<SchoolValidationError>, val message: String) : SchoolValidationResult
}

object SchoolValidator {
    private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_-]{2,64}$")

    fun validate(
        schoolId: String,
        name: String,
        type: String,
        administrationId: String,
        address: String,
        latitude: Double,
        longitude: Double
    ): SchoolValidationResult {
        val errors = mutableListOf<SchoolValidationError>()

        val trimmedId = schoolId.trim()
        if (!VALID_ID_REGEX.matches(trimmedId)) {
            errors += SchoolValidationError.INVALID_ID
        }

        val trimmedName = name.trim()
        if (trimmedName.length !in 2..150) {
            errors += SchoolValidationError.INVALID_NAME
        }

        if (type != "SCHOOL" && type != "INSTITUTE") {
            errors += SchoolValidationError.INVALID_TYPE
        }

        val trimmedAdminId = administrationId.trim()
        if (!VALID_ID_REGEX.matches(trimmedAdminId) ||
            trimmedAdminId == "ALL" ||
            trimmedAdminId == OrgConstants.MINYA_AZHARI_ZONE_ID
        ) {
            errors += SchoolValidationError.INVALID_ADMINISTRATION_ID
        }

        val trimmedAddress = address.trim()
        if (trimmedAddress.length > 250) {
            errors += SchoolValidationError.INVALID_ADDRESS
        }

        if (latitude < -90.0 || latitude > 90.0) {
            errors += SchoolValidationError.INVALID_LATITUDE
        }

        if (longitude < -180.0 || longitude > 180.0) {
            errors += SchoolValidationError.INVALID_LONGITUDE
        }

        if (errors.isNotEmpty()) {
            val msg = when (errors.first()) {
                SchoolValidationError.INVALID_ID -> "معرّف المدرسة يجب أن يكون بين 2 و64 حرفًا (أحرف إنجليزية، أرقام، شرطة، أو شرطة سفلى)."
                SchoolValidationError.INVALID_NAME -> "اسم المدرسة يجب أن يكون بين 2 و150 حرفًا."
                SchoolValidationError.INVALID_TYPE -> "نوع المؤسسة يجب أن يكون مدرسة (SCHOOL) أو معهد (INSTITUTE)."
                SchoolValidationError.INVALID_ADMINISTRATION_ID -> "معرّف الإدارة التعليمية المرتبطة غير صالح."
                SchoolValidationError.INVALID_ADDRESS -> "العنوان يجب ألا يتجاوز 250 حرفًا."
                SchoolValidationError.INVALID_LATITUDE -> "خط العرض يجب أن يكون بين -90 و90."
                SchoolValidationError.INVALID_LONGITUDE -> "خط الطول يجب أن يكون بين -180 و180."
                SchoolValidationError.TYPE_IMMUTABLE -> "لا يمكن تغيير نوع المؤسسة (مدرسة/معهد) بعد إنشائها لحماية سلامة البيانات التاريخية."
            }
            return SchoolValidationResult.Invalid(errors, msg)
        }

        return SchoolValidationResult.Valid
    }

    fun validateTypeImmutable(existingType: String, incomingType: String): SchoolValidationResult {
        val ex = existingType.trim()
        val inc = incomingType.trim()
        return if (ex.isNotEmpty() && ex != inc) {
            SchoolValidationResult.Invalid(
                errors = listOf(SchoolValidationError.TYPE_IMMUTABLE),
                message = "لا يمكن تغيير نوع المؤسسة (مدرسة/معهد) بعد إنشائها لحماية سلامة البيانات التاريخية."
            )
        } else {
            SchoolValidationResult.Valid
        }
    }
}
