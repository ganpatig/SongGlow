package dev.earshot.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.Network
import android.os.PersistableBundle
import android.util.Log
import dev.earshot.songGlow
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Brings song packs to the phone. One job looks for newer packs about once a day, while the phone is charging on Wi-Fi.
 * Each region someone asks for gets a job of its own that starts right away. When Android cuts a job off, or the
 * connection stays broken, it goes on from there later.
 */
class LibraryUpdate : JobService() {
    /** @property network the one this job may use. Whoever only wanted Wi-Fi does not pay for mobile data after leaving the house */
    private class Work(@Volatile var network: Network?) { @Volatile var stopped = false }
    private val works = ConcurrentHashMap<Int, Work>()

    override fun onStartJob(params: JobParameters): Boolean {
        val work = Work(params.network)
        works[params.jobId] = work
        WORKER.execute {
            val again = try { !work.stopped && !run(params.extras.getString(REGION), work) } catch (e: IOException) {
                Log.i(TAG, "library update: ${e.message}"); true
            } catch (e: RuntimeException) { Log.w(TAG, "library update failed", e); true }
            if (works.remove(params.jobId, work)) jobFinished(params, again)
        }
        return true
    }

    override fun onNetworkChanged(params: JobParameters) {
        works[params.jobId]?.network = params.network
    }

    override fun onStopJob(params: JobParameters): Boolean {
        works.remove(params.jobId)?.stopped = true
        return true
    }

    /** Returns whether everything is done. */
    private fun run(region: String?, work: Work): Boolean {
        val library = songGlow.library
        val prefs = songGlow.prefs
        library.open()
        fun bring(region: String) = library.packs.bring(region, { work.network }) { work.stopped || region !in prefs.packs }.also { library.recount() }
        if (region != null) return region !in prefs.packs || bring(region)

        library.save()
        if (prefs.library) {
            library.packs.refresh()
            library.settleIn(songGlow.country())
            prefs.libraryUpdatedAt = System.currentTimeMillis()
        }
        // Without updates only what is still missing is fetched.
        return prefs.packs.filter { prefs.library || it !in library.packs.here.value }.map(::bring).all { it }
    }

    companion object {
        private const val TAG = "SongGlow"
        private const val DAILY = 1
        private const val SOON = 2
        private const val ONE_REGION = 1000
        private const val REGION = "region"
        private val WORKER = Executors.newSingleThreadExecutor { Thread(it, "library").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

        /** Makes sure the daily job exists, and that songs still missing are fetched as soon as there is Wi-Fi. A restart of the phone drops all jobs. */
        fun arrange(context: Context) {
            val app = context.songGlow
            // Version 1.2 had a lasting one, which needs a permission that is gone.
            if (context.jobs.getPendingJob(DAILY)?.isPersisted != false) context.jobs.schedule(
                job(context, DAILY).setPeriodic(24 * 3600_000L, 6 * 3600_000L).setRequiresCharging(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build()
            )
            val missing = app.prefs.packs.filter { it !in app.library.packs.here.value }
            if (missing.isEmpty() && (app.prefs.homePack.isNotEmpty() || !app.prefs.library)) return
            missing.forEach(app.library.packs::expect)
            context.jobs.schedule(job(context, SOON).setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED).build())
        }

        /** Fetches the songs of [region], on [anyNetwork] or once there is Wi-Fi. */
        fun get(context: Context, region: String, anyNetwork: Boolean) {
            val app = context.songGlow
            app.prefs.packs = (app.prefs.packs + region).distinct()
            app.library.packs.expect(region)
            context.jobs.schedule(
                job(context, idOf(region)).setExtras(PersistableBundle().apply { putString(REGION, region) }).setExpedited(true)
                    .setRequiredNetworkType(if (anyNetwork) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED).build()
            )
        }

        /** Removes the songs of [region], or stops fetching them. */
        fun drop(context: Context, region: String) {
            val app = context.songGlow
            app.prefs.packs -= region
            context.jobs.cancel(idOf(region))
            // Behind whatever is still running, which notices that the region is no longer wanted.
            WORKER.execute { app.library.packs.remove(region); app.library.recount() }
        }

        private fun idOf(region: String) = ONE_REGION + (region[0] - 'A') * 26 + (region[1] - 'A')
        private fun job(context: Context, id: Int) = JobInfo.Builder(id, ComponentName(context, LibraryUpdate::class.java))
        private val Context.jobs get() = getSystemService(JobScheduler::class.java)
    }
}
