package moe.shizuku.manager.worker

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.Operation
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.ktx.ensureWorkManager
import moe.shizuku.manager.log.ErrorClass
import moe.shizuku.manager.log.RecordId
import moe.shizuku.manager.log.RequestHandling
import moe.shizuku.manager.log.StartRequest
import moe.shizuku.manager.log.StartTrigger
import moe.shizuku.manager.receiver.ShizukuReceiverStarter
import moe.shizuku.manager.receiver.ShizukuReceiverStarter.WorkerState
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.start.AdbStartRun
import moe.shizuku.manager.start.StartRetryRule
import moe.shizuku.manager.start.StartTransport
import moe.shizuku.manager.utils.EnvironmentUtils
import moe.shizuku.manager.utils.notificationManager

/** [AdbStartRun] as unique work: the queue, the Wi-Fi constraint, the backoff and the foreground promotion. */
class AdbStartWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params), AdbStartRun.Host {

    private var requestedMethod: ShizukuSettings.StartMethod = WIRELESS

    private fun inputMethod(default: ShizukuSettings.StartMethod): ShizukuSettings.StartMethod =
        ShizukuSettings.StartMethod.fromStored(inputData.getInt(KEY_START_METHOD, default.stored)) ?: default

    override suspend fun doWork(): Result {
        working.set(id)
        WatchdogService.queuedStartBegan()
        requestedMethod = inputMethod(WIRELESS)
        val trigger =
            inputData.getString(KEY_TRIGGER).let { name -> StartTrigger.entries.firstOrNull { it.name == name } }
        val request = (inputData.keyValueMap[KEY_REQUEST] as? Long)?.let(::RecordId)
        val attempt = runAttemptCount + 1
        val run =
            AdbStartRun(
                applicationContext,
                this,
                requestedMethod,
                trigger ?: UNSPECIFIED,
                request,
                attempt = attempt,
                lastAttempt = !StartRetryRule.shouldRetry(waitsForWifi(), attempt),
                byUser = inputData.getBoolean(KEY_BY_USER, false),
            )
        return when (run.execute()) {
            SUCCESS -> Result.success()
            FAILURE -> Result.failure()
            RETRY -> retryOrGiveUp()
        }
    }

    /** Work that an older version queued does not say; what outlives an update is mostly waiting for Wi-Fi. */
    private fun waitsForWifi(): Boolean = inputData.getBoolean(KEY_WAITS_FOR_WIFI, true)

    /**
     * A start with no network constraint is expensive, so its retries are capped per request (#302). One with a network
     * constraint retries freely: it waits for Wi-Fi instead. The start's record says which this was.
     */
    private fun retryOrGiveUp(): Result {
        if (StartRetryRule.shouldRetry(waitsForWifi(), runAttemptCount + 1)) return Result.retry()
        applicationContext.notificationManager.cancel(ShizukuReceiverStarter.NOTIFICATION_ID)
        return Result.failure()
    }

    /** The foreground notification is the same one, and is posted a moment after it is asked for. */
    @Volatile private var shown = WorkerState.RUNNING

    override fun notify(state: WorkerState) {
        shown = state
        ShizukuReceiverStarter.updateNotification(applicationContext, state, requestedMethod)
    }

    override suspend fun promoteToForeground() = setForeground(buildForegroundInfo())

    override fun promoteToForegroundAsync() {
        setForegroundAsync(buildForegroundInfo())
    }

    /** Required for expedited work on Android 11 and lower, or setExpedited crashes. */
    override suspend fun getForegroundInfo(): ForegroundInfo {
        requestedMethod = inputMethod(requestedMethod)
        return buildForegroundInfo()
    }

    override fun stoppedState(): WorkerState =
        if (ShizukuSettings.getStopMark() != NONE || calledOff.get() == id) {
            STOPPED
        } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            AWAITING_RETRY
        } else {
            when (stopReason) {
                WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> AWAITING_WIFI
                WorkInfo.STOP_REASON_CANCELLED_BY_APP -> STOPPED
                else -> AWAITING_RETRY
            }
        }

    /** With the type: without it Android 14 refuses the foreground service and kills the process. */
    private fun buildForegroundInfo(): ForegroundInfo {
        val notification: Notification =
            ShizukuReceiverStarter.progressNotification(applicationContext, shown, requestedMethod)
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
        /** The start that runs, and the last one that gave way or was cancelled: Android tells it only since 12. */
        private val working = AtomicReference<UUID?>(null)
        private val calledOff = AtomicReference<UUID?>(null)

        fun cancel(context: Context): kotlin.Result<Operation> {
            calledOff.set(working.get())
            return runCatching { WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME) }
        }

        /** Any Wi-Fi, metered or offline: wireless debugging needs the interface, not unmetered internet. */
        private fun anyWifi(): NetworkRequest =
            NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()

        private const val KEY_START_METHOD = "start_method"
        private const val KEY_TRIGGER = "trigger"
        private const val KEY_REQUEST = "request"
        private const val KEY_BY_USER = "by_user"
        private const val KEY_WAITS_FOR_WIFI = "waits_for_wifi"

        private const val UNIQUE_WORK_NAME = "adb_start_worker"

        /** The handling of [request] if it could not be queued, or null when it was. */
        fun enqueue(
            context: Context,
            startMethod: ShizukuSettings.StartMethod,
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
                    startMethod == LOOPBACK,
                )
            val waitsForWifi = needsNetwork && !immediate
            if (waitsForWifi) cb.setRequiredNetworkRequest(anyWifi(), NetworkType.CONNECTED)
            val constraints = cb.build()

            val inputData =
                workDataOf(
                    KEY_START_METHOD to startMethod.stored,
                    KEY_TRIGGER to request.trigger.name,
                    KEY_REQUEST to requestId.value,
                    KEY_BY_USER to request.userInitiated,
                    KEY_WAITS_FOR_WIFI to waitsForWifi,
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

            if (!context.ensureWorkManager()) return QUEUE_FAILED
            calledOff.set(working.get())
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

        val NOTIFICATION_ID = AdbStartRun.NOTIFICATION_ID
    }
}
