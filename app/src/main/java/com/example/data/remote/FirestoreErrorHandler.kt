package com.example.data.remote

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import org.json.JSONArray
import org.json.JSONObject

enum class OperationType(val value: String) {
    CREATE("create"),
    UPDATE("update"),
    DELETE("delete"),
    LIST("list"),
    GET("get"),
    WRITE("write"),
}

fun extractTargetCollection(rawPath: String?): String {
    if (rawPath.isNullOrBlank()) return "unknown"
    return rawPath.trim('/').split('/').firstOrNull()?.take(40) ?: "unknown"
}

fun sanitizeErrorCode(rootError: Throwable): String {
    return if (rootError is FirebaseFirestoreException) {
        rootError.code.name
    } else {
        rootError.javaClass.simpleName
    }
}

fun handleFirestoreError(
    exception: Throwable,
    operationType: OperationType,
    path: String?
): String {
    val causes = generateSequence(exception) { it.cause }
    val rootError = causes.firstOrNull { it is FirebaseFirestoreException }
        ?: causes.firstOrNull { it !is CancellationException }
        ?: exception

    val currentUser = try {
        FirebaseAuth.getInstance().currentUser
    } catch (_: Exception) {
        null
    }

    val providersList = currentUser?.providerData?.map { provider ->
        provider.providerId
    } ?: emptyList()

    // تشخيصات خالية تمامًا من أي بيانات شخصية أو بريد أو UID أو أرقام سجلات
    val authMetadataJson = JSONObject().apply {
        put("isAuthenticated", currentUser != null)
        put("isEmailVerified", currentUser?.isEmailVerified ?: false)
        put("providers", JSONArray(providersList))
    }

    val targetCollection = extractTargetCollection(path)
    val errorCode = sanitizeErrorCode(rootError)

    val validationEx = causes.filterIsInstance<PlanRemoteValidationException>().firstOrNull()

    val errorInfoJson = JSONObject().apply {
        put("code", errorCode)
        put("operationType", operationType.value)
        put("collection", targetCollection)
        put("authStatus", authMetadataJson)
        if (validationEx != null) {
            validationEx.diagnosticReason?.let { put("diagnosticReason", it) }
            if (validationEx.validationErrors.isNotEmpty()) {
                put("validationErrors", JSONArray(validationEx.validationErrors.map { it.name }))
            }
        }
    }

    val jsonString = errorInfoJson.toString()
    if (rootError is PlanRemoteValidationException ||
        rootError is PlanRemoteConflictException ||
        rootError is PlanRemotePermissionException ||
        rootError is DuplicateAssignmentVisitConflictException ||
        validationEx != null
    ) {
        Log.w("FirestoreError", "Firestore Diagnostic Log (Validation/Conflict): $jsonString")
    } else {
        Log.e("FirestoreError", "Firestore Diagnostic Log: $jsonString")
    }
    return jsonString
}
