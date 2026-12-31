package com.github.kr328.clash.enhanced

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.github.kr328.clash.MainActivity
import com.github.kr328.clash.common.compat.pendingIntentFlags
import com.github.kr328.clash.common.constants.Intents
import com.github.kr328.clash.service.model.AccessControlMode
import com.github.kr328.clash.service.store.ServiceStore
import com.github.kr328.clash.design.R

internal val Context.session get() = getSharedPreferences("enhanced_session", Context.MODE_PRIVATE)

class SessionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = with(context) {
        val prefs = session
        when (intent.action) {
            Intents.ACTION_CLASH_STARTED -> {
                val store = ServiceStore(this)
                // TUN 只在建立时读取这些开关，运行中修改要等下次重连。
                prefs.edit().clear()
                    .putBoolean("started", true)
                    .putBoolean("hijack", store.dnsHijacking)
                    .putBoolean("bypass", store.allowBypass || store.accessControlMode != AccessControlMode.AcceptAll)
                    .apply()
                NotificationManagerCompat.from(this).cancel(ALERT)
            }
            Intents.ACTION_CLASH_REQUEST_STOP ->
                prefs.edit().putLong("manual", SystemClock.elapsedRealtime()).apply()
            Intents.ACTION_CLASH_STOPPED, Intents.ACTION_SERVICE_RECREATED -> {
                val manual = SystemClock.elapsedRealtime() - prefs.getLong("manual", -60000L) in 0..30000L
                val failed = intent.getStringExtra(Intents.EXTRA_STOP_REASON) != null ||
                    (prefs.getBoolean("started", false) && !manual)
                if (prefs.getBoolean("started", false) || failed) {
                    prefs.edit().clear().putBoolean("failed", failed).apply()
                    if (failed) alert(this)
                }
            }
        }
        Unit
    }

    private fun alert(context: Context) = with(context) {
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannelCompat.Builder(
            CHANNEL, NotificationManager.IMPORTANCE_HIGH
        ).setName(getString(R.string.en_alert)).build())
        val open = PendingIntent.getActivity(this, ALERT, Intent(this, MainActivity::class.java),
            pendingIntentFlags(PendingIntent.FLAG_UPDATE_CURRENT))
        val notification = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(com.github.kr328.clash.R.drawable.ic_toggle_off)
            .setContentTitle(getString(R.string.en_alert))
            .setContentText(getString(R.string.en_alert_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open).setAutoCancel(true).build()
        try { manager.notify(ALERT, notification) } catch (_: SecurityException) {
            // 用户撤销了通知权限，首页仍保留异常状态。
        }
    }

    companion object {
        private const val CHANNEL = "enhanced_disconnect"
        private const val ALERT = 7105
    }
}
