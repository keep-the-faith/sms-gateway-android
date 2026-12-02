package pro.ktf.smsgateway.webhook

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import pro.ktf.smsgateway.GatewayApp
import java.util.concurrent.TimeUnit

/** Delivers the webhook outbox; schedules itself again for the next retry. */
class WebhookWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as GatewayApp).container
        val nextAt = container.webhookDelivery.deliverDue(container.settings.current().webhookUrl, container.webhookConfig.secret())
        if (nextAt != null) WebhookScheduler(applicationContext).scheduleAt(nextAt)
        return Result.success()
    }
}

/** Daily: removes `opted_in` rows older than 30 days (they only serve `GET /v1/optout?since=`). */
class OptOutCleanupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as GatewayApp).container
        container.database.optOutDao().deleteOptedInBefore(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30))
        return Result.success()
    }
}

class WebhookScheduler(context: Context) {
    private val workManager = WorkManager.getInstance(context)
    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** New event: deliver now (after any run in progress). */
    fun deliverNow() {
        workManager.enqueueUniqueWork(
            NOW,
            ExistingWorkPolicy.APPEND_OR_REPLACE,
            OneTimeWorkRequestBuilder<WebhookWorker>().setConstraints(network).build(),
        )
    }

    /** Next retry. A separate name so that it never delays [deliverNow]. */
    fun scheduleAt(epochMillis: Long) {
        val delay = (epochMillis - System.currentTimeMillis()).coerceAtLeast(0)
        workManager.enqueueUniqueWork(
            RETRY,
            ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<WebhookWorker>()
                .setConstraints(network)
                .setInitialDelay(delay, TimeUnit.MILLISECONDS)
                .build(),
        )
    }

    fun scheduleCleanup() {
        workManager.enqueueUniquePeriodicWork(
            CLEANUP,
            ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<OptOutCleanupWorker>(1, TimeUnit.DAYS).build(),
        )
    }

    private companion object {
        const val NOW = "webhook-now"
        const val RETRY = "webhook-retry"
        const val CLEANUP = "optout-cleanup"
    }
}
