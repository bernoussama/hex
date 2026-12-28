package ly.anoma.hex.updates

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.annotation.RequiresApi
import ly.anoma.hex.MainActivity
import ly.anoma.hex.R

/** Android 14+: the update download as a user-initiated data transfer, scheduled from the person's tap, so it keeps
 * going with the phone locked or Hex left. Android lists it among running apps; its notification shows only if Hex may
 * post notifications, which it never asks for. Downloading, checking and installing stay in [Updates]. */
class UpdateJob : JobService() {
    @RequiresApi(34)
    override fun onStartJob(params: JobParameters): Boolean {
        val c = applicationContext
        setNotification(params, ID, notification(c, 0), JOB_END_NOTIFICATION_POLICY_REMOVE)
        return Updates.runScheduled(c, progress = { percent ->
            setNotification(params, ID, notification(c, percent), JOB_END_NOTIFICATION_POLICY_REMOVE)
        }, done = { jobFinished(params, false) })
    }

    override fun onStopJob(params: JobParameters): Boolean {
        Updates.jobStopped()
        return false
    }

    private fun notification(c: Context, percent: Int): Notification {
        c.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("updates", c.getString(R.string.updates_channel), NotificationManager.IMPORTANCE_LOW))
        val open = Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return Notification.Builder(c, "updates").setSmallIcon(R.drawable.hex_mark)
            .setContentTitle(c.getString(R.string.updates_downloading, percent)).setProgress(100, percent, false)
            .setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(c, 0, open, PendingIntent.FLAG_IMMUTABLE)).build()
    }

    companion object {
        private const val ID = 4701

        /** False when Android won't take it, so the caller downloads in its own process instead. */
        @RequiresApi(34)
        internal fun schedule(c: Context, r: Release): Boolean = runCatching {
            val job = JobInfo.Builder(ID, ComponentName(c, UpdateJob::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setEstimatedNetworkBytes(r.size, 0)
                .build()
            c.getSystemService(JobScheduler::class.java).schedule(job) == JobScheduler.RESULT_SUCCESS
        }.getOrDefault(false)

        internal fun cancel(c: Context) = c.getSystemService(JobScheduler::class.java).cancel(ID)
    }
}
