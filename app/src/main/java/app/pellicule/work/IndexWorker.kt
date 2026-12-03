package app.pellicule.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.pellicule.PelliculeApp
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Analyse des photos quand le téléphone charge (et que la batterie n'est pas faible) : pas de
 * consommation pendant la journée. Android l'interrompt au bout de 10 min ; elle reprend la fois suivante.
 */
class IndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as PelliculeApp
        if (!app.store.ai.value) return Result.success()
        val all = app.repo.query(trashed = false)
        withTimeoutOrNull(9 * 60_000L) { app.indexer.run(all) }
        return Result.success()
    }

    companion object {
        fun schedule(context: Context) {
            val req = PeriodicWorkRequestBuilder<IndexWorker>(3, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).setRequiresBatteryNotLow(true).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork("pellicule-index", ExistingPeriodicWorkPolicy.KEEP, req)
        }
    }
}
