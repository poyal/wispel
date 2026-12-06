package app.wispel.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AfterUpdate : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) resumeReceiving(context)
    }
}

internal fun resumeReceiving(context: Context) {
    val relay = Relay(context)
    if (relay.role == "receive" && relay.prefs.getBoolean("enabled", false)) {
        context.startForegroundService(Intent(context, Reception::class.java))
    }
}
