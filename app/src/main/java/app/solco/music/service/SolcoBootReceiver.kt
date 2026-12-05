package app.solco.music.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Automatically reconnects SolcoMediaListenerService after phone reboot or app update,
 * so background scrobbling resumes with zero manual intervention.
 */
class SolcoBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            SolcoMediaListenerService.requestRebindIfNeeded(context, forceToggle = false)
            SolcoSyncJobService.schedule(context)
        }
    }
}
