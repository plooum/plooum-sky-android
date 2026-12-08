// Background refresh of the launches with WorkManager: an hourly periodic job, plus a one-off job when the app
// opens with old data. Both go through LaunchRepository.refresh(), which never fetches more than needed.
package fr.plooum.sky.launches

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
import java.io.File
import java.util.concurrent.TimeUnit

class LaunchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        Launches.repository(applicationContext).refresh()
        // A failure is not retried here: the next periodic run (or the next app start) tries again.
        return Result.success()
    }
}

object Launches {
    @Volatile
    private var repo: LaunchRepository? = null

    fun repository(context: Context): LaunchRepository =
        repo ?: synchronized(this) {
            repo ?: LaunchRepository(File(context.applicationContext.filesDir, "launches.json")).also { repo = it }
        }

    private val network = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** The hourly job; kept if it already exists. */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<LaunchWorker>(1, TimeUnit.HOURS).setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("launches", ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** A refresh as soon as the network allows, when the data is due (the repository checks again). */
    suspend fun refreshSoon(context: Context) {
        val repo = repository(context)
        if (!repo.due(repo.load())) return
        val request = OneTimeWorkRequestBuilder<LaunchWorker>().setConstraints(network).build()
        WorkManager.getInstance(context).enqueueUniqueWork("launches-now", ExistingWorkPolicy.KEEP, request)
    }
}
