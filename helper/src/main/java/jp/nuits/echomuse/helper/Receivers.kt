package jp.nuits.echomuse.helper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/** Automation reply fill-in: ok (Boolean) + reply / error. */
class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val ok = intent?.getBooleanExtra("ok", false) ?: false
        val reply = intent?.getStringExtra("reply") ?: ""
        val error = intent?.getStringExtra("error") ?: ""
        val service = HelperService.instance
        if (service != null) {
            service.onReply(ok, reply, error)
            return
        }
        // Service not running (e.g. test send then app killed):
        // still speak the reply unless bystander mute is on.
        HelperState.log(if (ok) "回覆：$reply" else "送出被拒：$error")
        if (HelperPrefs.muteBystander(context) || reply.isBlank()) return
        val pending = goAsync()
        var tts: TextToSpeech? = null
        tts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.TAIWAN
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) {
                        tts?.shutdown()
                        pending.finish()
                    }
                    @Deprecated("deprecated")
                    override fun onError(id: String?) {
                        tts?.shutdown()
                        pending.finish()
                    }
                })
                tts?.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "reply")
            } else {
                pending.finish()
            }
        }
    }
}

/** Android 14+: cannot start a microphone FGS from boot, so post
 *  a tap-to-start notification instead. */
class HelperBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!HelperPrefs.loadListening(context)) return
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE)
                as NotificationManager
            val channelId = "yebao_helper_boot"
            nm.createNotificationChannel(
                NotificationChannel(
                    channelId, "夜寶小幫手啟動", NotificationManager.IMPORTANCE_HIGH,
                )
            )
            val pi = PendingIntent.getActivity(
                context,
                3002,
                Intent(context, HelperActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            nm.notify(
                3002,
                Notification.Builder(context, channelId)
                    .setContentTitle("點按啟動夜寶小幫手")
                    .setContentText("開機後點一下，喊「夜寶」才會開始待命")
                    .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build(),
            )
        } catch (_: Exception) {
        }
    }
}
