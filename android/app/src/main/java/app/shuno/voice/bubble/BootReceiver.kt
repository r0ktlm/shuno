package app.shuno.voice.bubble

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.shuno.voice.ShunoApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * After phone restart, never start a microphone foreground service silently.
 * Show a quiet notification so one tap turns the Shuno button back on (Section 9.2).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? ShunoApp
                val enabled = app?.settingsStore?.current()?.bubbleEnabled == true
                if (enabled) {
                    BubbleService.showTapToRestartNotification(context)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
