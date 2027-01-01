package jp.nuits.echomuse.helper

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent

/** Sends text to Muse through the muse-gadget-everywhere
 *  automation broadcast (protocol verified against upstream
 *  hypery11/muse-gadget-everywhere docs/EXTEND.md and
 *  SendToMuseReceiver.kt):
 *  action ai.muse.gadgeteverywhere.action.SEND_TO_MUSE,
 *  component ai.muse.gadgeteverywhere/.SendToMuseReceiver,
 *  extras key / text / wait_s / reply (broadcast PendingIntent,
 *  FLAG_MUTABLE + explicit on Android 14+). The reply fill-in
 *  carries ok + reply, or ok=false + error. */
object HelperSender {
    const val GADGET_PACKAGE = "ai.muse.gadgeteverywhere"
    const val ACTION_SEND = "ai.muse.gadgeteverywhere.action.SEND_TO_MUSE"
    const val KIOSK_PACKAGE = "jp.nuits.echomuse"
    const val ACTION_HELPER_WAKE = "jp.nuits.echomuse.ACTION_HELPER_WAKE"
    const val ACTION_SET_MIC_OWNER = "jp.nuits.echomuse.ACTION_SET_MIC_OWNER"

    /** Returns null on success, or an error message to show/speak. */
    fun sendToMuse(ctx: Context, text: String, waitSec: Int = 90): String? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return "沒有聽到內容"
        val key = HelperPrefs.automationKey(ctx)
        if (key.isNullOrBlank()) return "還沒設定自動化金鑰"
        val replyIntent = Intent(ctx, ReplyReceiver::class.java)
            .setPackage(ctx.packageName)
        val replyPi = PendingIntent.getBroadcast(
            ctx,
            (System.currentTimeMillis() and 0xFFFF).toInt(),
            replyIntent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val intent = Intent(ACTION_SEND).apply {
            component = ComponentName(GADGET_PACKAGE, "$GADGET_PACKAGE.SendToMuseReceiver")
            putExtra("key", key)
            putExtra("text", trimmed)
            putExtra("wait_s", waitSec)
            putExtra("reply", replyPi)
        }
        return try {
            ctx.sendBroadcast(intent)
            HelperState.log("已送出：$trimmed")
            null
        } catch (e: Exception) {
            "送出失敗：${e.message}"
        }
    }

    /** Ask Kiosk to light the screen and pin a caption card. */
    fun wakeKiosk(ctx: Context, text: String) {
        try {
            ctx.sendBroadcast(
                Intent(ACTION_HELPER_WAKE).apply {
                    setPackage(KIOSK_PACKAGE)
                    putExtra("text", text)
                }
            )
        } catch (_: Exception) {
        }
    }

    /** Keep Kiosk's mic-ownership setting in sync with ours. */
    fun syncMicOwnerToKiosk(ctx: Context, helperOwns: Boolean) {
        try {
            ctx.sendBroadcast(
                Intent(ACTION_SET_MIC_OWNER).apply {
                    setPackage(KIOSK_PACKAGE)
                    putExtra("owner", if (helperOwns) "helper" else "kiosk")
                }
            )
        } catch (_: Exception) {
        }
    }
}
