package com.example.security

import com.example.domain.model.AuthFailureReason
import com.example.domain.model.AuthOutcome
import com.example.domain.model.User
import com.example.domain.model.UserRole

data class RemoteUserSnapshotData(
    val exists: Boolean,
    val uid: String?,
    val employeeId: String?,
    val fullName: Any?,
    val roleRaw: String?,
    val administrationId: String?,
    val specialization: Any?,
    val phone: Any?,
    val internalEmail: String?,
    val isActive: Boolean?,
    val isApproved: Boolean?,
    val rawCreatedAt: Any?,
    val rawUpdatedAt: Any? = null
)

sealed interface UserProfileValidationResult {
    data class Valid(val user: User) : UserProfileValidationResult
    data class Invalid(val reason: AuthFailureReason, val message: String) : UserProfileValidationResult
}

object UserProfileValidator {

    fun validate(
        data: RemoteUserSnapshotData,
        expectedAuthUid: String,
        expectedEmployeeId: String,
        expectedInternalEmail: String
    ): UserProfileValidationResult {
        if (!data.exists) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.PROFILE_NOT_FOUND,
                message = "لا يوجد ملف وظيفي مسجل لهذا السجل في قاعدة البيانات."
            )
        }

        if (data.uid.isNullOrBlank() || data.uid != expectedAuthUid) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.UID_MISMATCH,
                message = "فشل التحقق الأمني: معرف الحساب غير متطابق مع السجل الوظيفي."
            )
        }

        if (data.employeeId.isNullOrBlank() || data.employeeId != expectedEmployeeId) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.EMPLOYEE_ID_MISMATCH,
                message = "فشل التحقق الأمني: رقم السجل الوظيفي في الملف غير متطابق."
            )
        }

        if (data.internalEmail.isNullOrBlank() ||
            data.internalEmail != expectedInternalEmail
        ) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.EMAIL_MISMATCH,
                message = "فشل التحقق الأمني: البريد الداخلي للحساب غير متطابق."
            )
        }

        if (data.isActive != true) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.ACCOUNT_INACTIVE,
                message = "هذا الحساب معطل إداريًا. يرجى مراجعة المسؤول."
            )
        }

        if (data.isApproved != true) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.ACCOUNT_NOT_APPROVED,
                message = "الحساب قيد انتظار الاعتماد الإداري ولم يُفعّل بعد."
            )
        }

        val role = UserRole.entries.firstOrNull { it.name == data.roleRaw }
            ?: return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.UNKNOWN_ROLE,
                message = "تعذر تحديد الصلاحية: الدور الوظيفي غير معروف."
            )

        val adminId = data.administrationId.orEmpty()
        if (!EmployeeIdAuthMapper.isValidAdministrationBinding(role, adminId)) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.INVALID_ADMINISTRATION,
                message = "بيانات الإدارة التعليمية غير صالحة أو غير متوافقة مع الدور."
            )
        }

        val fullNameStr = when (val fn = data.fullName) {
            is String -> {
                val trimmed = fn.trim()
                if (trimmed.length < 2 || trimmed.length > 100) {
                    return UserProfileValidationResult.Invalid(
                        reason = AuthFailureReason.UNKNOWN_ERROR,
                        message = "طول الاسم الوظيفي يجب أن يكون بين حرفين و100 حرف."
                    )
                }
                trimmed
            }
            else -> {
                return UserProfileValidationResult.Invalid(
                    reason = AuthFailureReason.UNKNOWN_ERROR,
                    message = "بيانات الاسم الوظيفي غير صالحة أو مفقودة."
                )
            }
        }

        val specializationStr = when (val spec = data.specialization) {
            null -> null
            is String -> {
                val trimmed = spec.trim()
                if (trimmed.length > 100) {
                    return UserProfileValidationResult.Invalid(
                        reason = AuthFailureReason.UNKNOWN_ERROR,
                        message = "طول التخصص يتجاوز 100 حرف."
                    )
                }
                if (trimmed.isEmpty()) null else trimmed
            }
            else -> {
                return UserProfileValidationResult.Invalid(
                    reason = AuthFailureReason.UNKNOWN_ERROR,
                    message = "نوع بيانات التخصص غير صحيح."
                )
            }
        }

        val phoneStr = when (val ph = data.phone) {
            null -> null
            is String -> {
                val trimmed = ph.trim()
                if (trimmed.length > 30) {
                    return UserProfileValidationResult.Invalid(
                        reason = AuthFailureReason.UNKNOWN_ERROR,
                        message = "طول رقم الهاتف يتجاوز 30 حرفاً."
                    )
                }
                if (trimmed.isEmpty()) null else trimmed
            }
            else -> {
                return UserProfileValidationResult.Invalid(
                    reason = AuthFailureReason.UNKNOWN_ERROR,
                    message = "نوع بيانات رقم الهاتف غير صحيح."
                )
            }
        }

        val createdAtTs = data.rawCreatedAt as? com.google.firebase.Timestamp
        if (data.rawCreatedAt == null || createdAtTs == null) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.UNKNOWN_ERROR,
                message = "بيانات تاريخ إنشاء الحساب مفقودة أو غير صالحة."
            )
        }

        val createdAtMillis = try {
            createdAtTs.toDate().time
        } catch (_: Exception) {
            -1L
        }

        if (createdAtMillis <= 0L) {
            return UserProfileValidationResult.Invalid(
                reason = AuthFailureReason.UNKNOWN_ERROR,
                message = "تاريخ إنشاء الحساب غير صالح."
            )
        }

        if (data.rawUpdatedAt != null) {
            val updatedAtTs = data.rawUpdatedAt as? com.google.firebase.Timestamp
            if (updatedAtTs == null) {
                return UserProfileValidationResult.Invalid(
                    reason = AuthFailureReason.UNKNOWN_ERROR,
                    message = "نوع بيانات تاريخ التحديث غير صحيح."
                )
            }
        }

        return UserProfileValidationResult.Valid(
            User(
                uid = expectedAuthUid,
                employeeId = expectedEmployeeId,
                fullName = fullNameStr,
                role = role,
                administrationId = adminId,
                specialization = specializationStr,
                phone = phoneStr,
                internalEmail = expectedInternalEmail,
                isActive = true,
                isApproved = true,
                createdAt = createdAtMillis
            )
        )
    }
}
