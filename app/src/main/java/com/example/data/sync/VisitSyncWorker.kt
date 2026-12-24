package com.example.data.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.SupervisorApplication
import com.example.data.remote.DeferredUnverifiedServerTimeProvider
import com.example.data.remote.TrustedServerTimeProvider
import com.example.domain.repository.VisitSyncWorkEnqueuer

class VisitSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SupervisorApplication
            ?: return Result.success()
        val syncEngine = app.appContainer.visitSyncEngine

        // Safeguard: avoid WorkManager retry loops if trusted server time is unsupported.
        if (!syncEngine.isTrustedServerTimeSupported()) {
            return Result.success()
        }

        val syncResult = syncEngine.syncPendingVisits()
        val summary = syncResult.getOrNull() ?: return if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
            Result.retry()
        } else {
            Result.failure()
        }

        return when {
            !summary.isTrustedServerTimeAvailable -> Result.success()
            summary.authBlocked -> Result.success()
            summary.failedTransient > 0 && runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
            else -> Result.success()
        }
    }

    companion object {
        const val UNIQUE_WORK_NAME = "pending_visit_sync_work"
        const val MAX_RETRY_ATTEMPTS = 3
    }
}

class VisitSyncScheduler(
    private val context: Context,
    private val trustedServerTimeProvider: TrustedServerTimeProvider = DeferredUnverifiedServerTimeProvider
) : VisitSyncWorkEnqueuer {

    private val appContext = context.applicationContext

    override fun enqueuePendingVisitSyncIfNeeded() {
        // Keep visits safely PENDING without WorkManager loops when trusted server time is unsupported.
        if (!trustedServerTimeProvider.isSupported()) {
            return
        }

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        val request = OneTimeWorkRequestBuilder<VisitSyncWorker>()
            .setConstraints(constraints)
            .build()

        WorkManager.getInstance(appContext).enqueueUniqueWork(
            VisitSyncWorker.UNIQUE_WORK_NAME,
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    fun cancelScheduledSync() {
        WorkManager.getInstance(appContext).cancelUniqueWork(VisitSyncWorker.UNIQUE_WORK_NAME)
    }
}
