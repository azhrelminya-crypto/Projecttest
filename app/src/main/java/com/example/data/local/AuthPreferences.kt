package com.example.data.local

import android.content.Context

class AuthPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getRememberedEmployeeId(): String {
        return if (isRememberEmployeeIdEnabled()) {
            prefs.getString(KEY_REMEMBERED_EMPLOYEE_ID, "") ?: ""
        } else {
            ""
        }
    }

    fun isRememberEmployeeIdEnabled(): Boolean {
        return prefs.getBoolean(KEY_REMEMBER_ENABLED, false)
    }

    fun isKeepSignedInEnabled(): Boolean {
        return prefs.getBoolean(KEY_KEEP_SIGNED_IN, false)
    }

    fun saveLoginPreferences(
        employeeId: String,
        rememberEmployeeId: Boolean,
        keepSignedIn: Boolean
    ) {
        prefs.edit().apply {
            putBoolean(KEY_REMEMBER_ENABLED, rememberEmployeeId)
            if (rememberEmployeeId) {
                putString(KEY_REMEMBERED_EMPLOYEE_ID, employeeId)
            } else {
                remove(KEY_REMEMBERED_EMPLOYEE_ID)
            }
            putBoolean(KEY_KEEP_SIGNED_IN, keepSignedIn)
        }.apply()
    }

    fun clearKeepSignedIn() {
        prefs.edit().putBoolean(KEY_KEEP_SIGNED_IN, false).apply()
    }

    private companion object {
        const val PREFS_NAME = "supervisor_auth_prefs"
        const val KEY_REMEMBERED_EMPLOYEE_ID = "remembered_employee_id"
        const val KEY_REMEMBER_ENABLED = "remember_employee_id_enabled"
        const val KEY_KEEP_SIGNED_IN = "keep_signed_in"
    }
}
