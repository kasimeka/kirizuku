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
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.ensureWorkManager
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.RequestHandling
import moe.shizuku.manager.log.StartRequest
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.StartRetryRule
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.notificationManager

/** [AdbStartRun] as unique work: the queue, the Wi-Fi constraint, the backoff and the foreground promotion. */
class AdbStartWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params), AdbStartRun.Host {

    private var requestedMethod = ShizukuSettings.StartMethod.WIRELESS

    override suspend fun doWork(): Result {
        requestedMethod = inputData.getInt(KEY_START_METHOD, ShizukuSettings.StartMethod.WIRELESS)
        val trigger =
            inputData.getString(KEY_TRIGGER).let { name -> StartTrigger.entries.firstOrNull { it.name == name } }
        val request = (inputData.keyValueMap[KEY_REQUEST] as? Long)?.let(::RecordId)
        val attempt = runAttemptCount + 1
        val run =
            AdbStartRun(
                applicationContext,
                this,
                requestedMethod,
                trigger ?: StartTrigger.UNSPECIFIED,
                request,
                attempt = attempt,
                lastAttempt = !StartRetryRule.shouldRetry(forced(), attempt),
            )
        return when (run.execute()) {
            AdbStartRun.Outcome.SUCCESS -> Result.success()
            AdbStartRun.Outcome.FAILURE -> Result.failure()
            AdbStartRun.Outcome.RETRY -> retryOrGiveUp()
        }
    }

    private fun forced(): Boolean = requestedMethod == ShizukuSettings.StartMethod.LOOPBACK

    /**
     * A forced start (no network constraint) is expensive, so its unattended retries are capped per request (#302). One
     * with a network constraint retries freely: it waits for Wi-Fi instead. The start's record says which this was.
     */
    private fun retryOrGiveUp(): Result {
        if (StartRetryRule.shouldRetry(forced(), runAttemptCount + 1)) return Result.retry()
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
        private const val KEY_TRIGGER = "trigger"
        private const val KEY_REQUEST = "request"

        const val UNIQUE_WORK_NAME = "adb_start_worker"

        /** The handling of [request] if it could not be queued, or null when it was. */
        fun enqueue(
            context: Context,
            startMethod: Int,
            immediate: Boolean,
            request: StartRequest,
            requestId: RecordId,
        ): RequestHandling? {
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

            val inputData =
                workDataOf(
                    KEY_START_METHOD to startMethod,
                    KEY_TRIGGER to request.trigger.name,
                    KEY_REQUEST to requestId.value,
                )

            val requestBuilder =
                OneTimeWorkRequestBuilder<AdbStartWorker>()
                    .setConstraints(constraints)
                    .setInputData(inputData)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)

            // Background work can otherwise sit until the app is next opened.
            if (immediate) {
                requestBuilder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            }

            val workRequest = requestBuilder.build()

            if (!context.ensureWorkManager()) return RequestHandling.QUEUE_FAILED
            return runCatching {
                    WorkManager.getInstance(context)
                        .enqueueUniqueWork(
                            UNIQUE_WORK_NAME,
                            ExistingWorkPolicy.REPLACE,
                            workRequest,
                        )
                    null
                }
                .getOrElse {
                    request.error = ErrorClass.of(it)
                    RequestHandling.QUEUE_FAILED
                }
        }

        const val NOTIFICATION_ID = AdbStartRun.NOTIFICATION_ID
    }
}
