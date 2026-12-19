package app.solco.music.service

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import app.solco.music.data.repository.SolcoRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Periodic Android JobService (every 15 minutes, network-aware, persists across reboots)
 * that automatically pulls new ListenBrainz scrobbles (e.g. from Melo), resolves tracks + featuring artists,
 * and saves them locally + to Firebase even while Solco is closed.
 */
class SolcoSyncJobService : JobService() {

    private var scope: CoroutineScope? = null
    private var runningJob: Job? = null
    private val stopped = AtomicBoolean(false)

    override fun onStartJob(params: JobParameters?): Boolean {
        stopped.set(false)
        scope?.cancel()
        val jobScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = jobScope
        runningJob = jobScope.launch {
            try {
                val repo = SolcoRepository.getInstance(applicationContext)
                repo.syncListenBrainzBackground()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Silent background retry on next scheduled window
            } finally {
                if (!stopped.get()) {
                    jobFinished(params, false)
                }
                jobScope.cancel()
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        stopped.set(true)
        runningJob?.cancel()
        scope?.cancel()
        scope = null
        return true // Reschedule if OS interrupted mid-sync
    }

    companion object {
        private const val JOB_ID = 26101
        private const val PERIOD_MS = 15L * 60L * 1000L // 15 minutes (Android minimum periodic interval)

        fun schedule(context: Context) {
            runCatching {
                val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
                val existing = scheduler.allPendingJobs.firstOrNull { it.id == JOB_ID }
                if (existing != null) return
                val comp = ComponentName(context, SolcoSyncJobService::class.java)
                val info = JobInfo.Builder(JOB_ID, comp)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(PERIOD_MS)
                    .setPersisted(true)
                    .build()
                scheduler.schedule(info)
            }
        }
    }
}
