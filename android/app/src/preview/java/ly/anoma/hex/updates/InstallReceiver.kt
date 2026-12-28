package ly.anoma.hex.updates

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/** Receives PackageInstaller's status for an in-app update session. Declared non-exported in the manifest and
 * reached only through the session's explicit mutable PendingIntent. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val session = intent.getIntExtra(EXTRA_INSTALL_SESSION, -1)
        val confirmation = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
        } else null
        val said = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Updates.installStatus(context, status, session, confirmation, listOfNotNull("status $status", said).joinToString(": "))
    }
}
