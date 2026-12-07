package moe.shizuku.manager.worker

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit
import moe.shizuku.manager.AppConstants
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.ensureWorkManager
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.StartRetryRule
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.utils.Diag
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.notificationManager

/** [AdbStartRun] as unique work: the queue, the Wi-Fi constraint, the backoff and the foreground promotion. */
class AdbStartWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params), AdbStartRun.Host {

    private var requestedMethod = ShizukuSettings.StartMethod.WIRELESS

    override suspend fun doWork(): Result {
        requestedMethod = inputData.getInt(KEY_START_METHOD, ShizukuSettings.StartMethod.WIRELESS)
        return when (AdbStartRun(applicationContext, this).execute(requestedMethod)) {
            AdbStartRun.Outcome.SUCCESS -> Result.success()
            AdbStartRun.Outcome.FAILURE -> Result.failure()
            AdbStartRun.Outcome.RETRY -> retryOrGiveUp()
        }
    }

    /**
     * A forced start (no network constraint) is expensive, so its unattended retries are capped per request (#302). One
     * with a network constraint retries freely: it waits for Wi-Fi instead.
     */
    private fun retryOrGiveUp(): Result {
        val forced = requestedMethod == ShizukuSettings.StartMethod.LOOPBACK
        val attemptsMade = runAttemptCount + 1
        if (StartRetryRule.shouldRetry(forced, attemptsMade)) {
            if (forced) {
                Diag.info(
                    AppConstants.TAG,
                    "Loopback start failed (attempt $attemptsMade of " +
                        "${StartRetryRule.LOOPBACK_ATTEMPTS}); retrying",
                )
            }
            return Result.retry()
        }

        Diag.warn(
            AppConstants.TAG,
            "Forced wireless start gave up: ${StartRetryRule.LOOPBACK_ATTEMPTS} attempts could " +
                "not turn wireless debugging on without a network",
        )
        applicationContext.notificationManager.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
        return Result.failure()
    }

    override fun notify(state: WorkerState) =
        ShizukuReceiverStarter.updateNotification(applicationContext, state, requestedMethod)

    override suspend fun promoteToForeground() = setForeground(buildForegroundInfo())

    override fun promoteToForegroundAsync() {
        setForegroundAsync(buildForegroundInfo())
    }

    /** Required for expedited work on Android 11 and lower, or setExpedited crashes. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        requestedMethod = inputData.getInt(KEY_START_METHOD, requestedMethod)
        return buildForegroundInfo()
    }

    override fun stoppedState(): WorkerState =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            WorkerState.AWAITING_RETRY
        } else {
            when (stopReason) {
                WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> WorkerState.AWAITING_WIFI
                WorkInfo.STOP_REASON_CANCELLED_BY_APP -> WorkerState.STOPPED
                else -> WorkerState.AWAITING_RETRY
            }
        }

    /** With the type: without it Android 14 refuses the foreground service and kills the process. */
    private fun buildForegroundInfo(): ForegroundInfo {
        val notification: Notification =
            ShizukuReceiverStarter.buildNotification(
                applicationContext,
                null,
                requestedMethod,
            )
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ForegroundInfo(
                ShizukuReceiverStarter.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            ForegroundInfo(ShizukuReceiverStarter.NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val KEY_START_METHOD = "start_method"

        const val UNIQUE_WORK_NAME = "adb_start_worker"

        /** False without a WorkManager (a process started before the first unlock). */
        fun enqueue(context: Context, startMethod: Int, immediate: Boolean): Boolean {
            val cb = Constraints.Builder()
            // A kept TCP port needs no network; a user's start never waits.
            val needsNetwork =
                StartTransport.wifiRequired(
                    EnvironmentUtils.getAdbTcpPort(),
                    ShizukuSettings.getTcpMode(),
                    startMethod == ShizukuSettings.StartMethod.LOOPBACK,
                )
            if (needsNetwork && !immediate) cb.setRequiredNetworkType(NetworkType.UNMETERED)
            val constraints = cb.build()

            val inputData = workDataOf(KEY_START_METHOD to startMethod)

            val requestBuilder =
                OneTimeWorkRequestBuilder<AdbStartWorker>()
                    .setConstraints(constraints)
                    .setInputData(inputData)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)

            // Background work can otherwise sit until the app is next opened.
            if (immediate) {
                requestBuilder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }

            val request = requestBuilder.build()

            if (!context.ensureWorkManager()) {
                Diag.warn("AdbStartWorker", "No WorkManager to queue a start with")
                return false
            }
            return runCatching {
                    WorkManager.getInstance(context)
                        .enqueueUniqueWork(
                            UNIQUE_WORK_NAME,
                            ExistingWorkPolicy.REPLACE,
                            request,
                        )
                    true
                }
                .getOrElse {
                    Diag.error("AdbStartWorker", "Could not queue the start", it)
                    false
                }
        }

        const val NOTIFICATION_ID = AdbStartRun.NOTIFICATION_ID
    }
}
