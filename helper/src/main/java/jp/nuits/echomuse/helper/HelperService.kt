package jp.nuits.echomuse.helper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import jp.nuits.echomuse.wakeword.YebaoKwsDetector
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/** Resident helper: listens for 「夜寶」 (sherpa-onnx KWS, 16 kHz),
 *  answers 「我在」, recognizes one zh-TW sentence with the system
 *  recognizer, sends it to Muse via the gadget automation
 *  broadcast, and speaks the reply with system TTS. Bystander
 *  mute silences all speech. Mic ownership: while Kiosk owns the
 *  mic this service records nothing. */
class HelperService : Service() {

    companion object {
        const val ACTION_START = "jp.nuits.echomuse.helper.START"
        const val ACTION_STOP = "jp.nuits.echomuse.helper.STOP"
        const val ACTION_TEST_SEND = "jp.nuits.echomuse.helper.TEST_SEND"
        private const val CHANNEL_ID = "yebao_helper"
        private const val NOTIFICATION_ID = 3001

        @Volatile
        var instance: HelperService? = null
            private set

        fun start(ctx: Context) {
            ctx.startForegroundService(
                Intent(ctx, HelperService::class.java).setAction(ACTION_START)
            )
        }
    }

    private enum class Phase { LISTENING, RECOGNIZING, WAITING_REPLY, SPEAKING, PAUSED }

    @Volatile private var phase = Phase.PAUSED
    private val running = AtomicBoolean(false)
    private var listenThread: Thread? = null
    private var kws: YebaoKwsDetector? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    private var recognizer: SpeechRecognizer? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var replyTimeout: Runnable? = null
    // Follow-up window: after a reply, listen 10 s more without
    // needing the wake word again (like Google Home).
    @Volatile private var followUp = false

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        // Pass the microphone type explicitly: without it Android
        // silences AudioRecord when the screen goes off.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification("夜寶小幫手待命中"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification("夜寶小幫手待命中"))
        }
        tts = TextToSpeech(this) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                tts?.language = Locale.TAIWAN
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) {
                        if (id == "reply") startFollowUp()
                        else if (id == "error") resumeListening()
                    }
                    @Deprecated("deprecated")
                    override fun onError(id: String?) {
                        if (id == "reply" || id == "error") resumeListening()
                    }
                })
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopListening()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TEST_SEND -> {
                val text = intent.getStringExtra("text") ?: ""
                phase = Phase.WAITING_REPLY
                HelperState.status = "等待回覆"
                val err = HelperSender.sendToMuse(this, text)
                if (err != null) {
                    HelperState.log(err)
                    speak(err, "error")
                } else {
                    armReplyTimeout()
                }
            }
            else -> startListening()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopListening()
        tts?.shutdown()
        tts = null
        if (instance == this) instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startListening() {
        HelperPrefs.setListening(this, true)
        if (running.get()) {
            resumeListening()
            return
        }
        if (kws == null) {
            kws = YebaoKwsDetector.create(this)
            if (kws == null) {
                HelperState.status = "夜寶模型載入失敗"
                HelperState.log("KWS 模型或函式庫缺失，無法聽喚醒詞")
                return
            }
        }
        acquireWakeLock()
        running.set(true)
        phase = Phase.LISTENING
        HelperState.status = "聽「夜寶」中"
        HelperState.log("開始聽喚醒詞")
        updateNotification("聽「夜寶」中")
        listenThread = Thread({ listenLoop() }, "yebao-kws").apply {
            isDaemon = true
            start()
        }
    }

    private fun stopListening() {
        HelperPrefs.setListening(this, false)
        running.set(false)
        phase = Phase.PAUSED
        HelperState.status = "已停止"
        cancelReplyTimeout()
        mainHandler.post {
            try { recognizer?.cancel() } catch (_: Exception) {}
        }
        releaseWakeLock()
    }

    private fun startFollowUp() {
        if (!running.get() || HelperPrefs.muteBystander(this)) {
            resumeListening()
            return
        }
        followUp = true
        phase = Phase.RECOGNIZING
        HelperState.status = "連續對話中（10 秒內直接講）"
        HelperState.log("連續對話窗口開啟")
        mainHandler.postDelayed({ startRecognition() }, 300)
    }

    private fun resumeListening() {
        cancelReplyTimeout()
        followUp = false
        if (!running.get()) return
        kws?.reset()
        phase = Phase.LISTENING
        HelperState.status = "聽「夜寶」中"
        updateNotification("聽「夜寶」中")
    }

    private fun listenLoop() {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        var record: AudioRecord? = null
        val frame = ShortArray(1600) // 100 ms @ 16 kHz
        try {
            while (running.get()) {
                val shouldRecord = phase == Phase.LISTENING &&
                    HelperPrefs.micOwnerHelper(this)
                if (!shouldRecord) {
                    if (record != null) {
                        try { record.stop() } catch (_: Exception) {}
                        try { record.release() } catch (_: Exception) {}
                        record = null
                        if (!HelperPrefs.micOwnerHelper(this)) {
                            HelperState.status = "麥克風由 Kiosk 聽"
                        }
                    }
                    Thread.sleep(300)
                    continue
                }
                if (record == null) {
                    @Suppress("MissingPermission")
                    record = AudioRecord(
                        MediaRecorder.AudioSource.VOICE_RECOGNITION,
                        sampleRate,
                        AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        maxOf(minBuf, frame.size * 4),
                    )
                    if (record.state != AudioRecord.STATE_INITIALIZED) {
                        HelperState.log("麥克風初始化失敗")
                        record.release()
                        record = null
                        Thread.sleep(2000)
                        continue
                    }
                    record.startRecording()
                    HelperState.status = "聽「夜寶」中"
                }
                val n = record.read(frame, 0, frame.size)
                if (n <= 0) {
                    Thread.sleep(20)
                    continue
                }
                val woke = try {
                    kws?.feed16kShorts(frame, n) ?: false
                } catch (e: Exception) {
                    HelperState.log("KWS 錯誤：${e.message}")
                    false
                }
                if (woke && phase == Phase.LISTENING) {
                    onWakeWord()
                }
            }
        } catch (_: InterruptedException) {
        } finally {
            try { record?.stop() } catch (_: Exception) {}
            try { record?.release() } catch (_: Exception) {}
        }
    }

    private fun onWakeWord() {
        phase = Phase.RECOGNIZING
        HelperState.status = "聽到了，說吧"
        HelperState.log("喚醒：夜寶")
        HelperSender.wakeKiosk(this, "夜寶，我在")
        if (HelperPrefs.muteBystander(this)) {
            mainHandler.postDelayed({ startRecognition() }, 300)
        } else {
            speak("我在", "wake")
            // Give the short reply time to play before opening
            // the recognizer so it does not hear itself.
            mainHandler.postDelayed({ startRecognition() }, 900)
        }
    }

    private fun startRecognition() {
        if (phase != Phase.RECOGNIZING) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            HelperState.log("系統語音辨識不可用")
            speak("語音辨識不可用", "error")
            return
        }
        mainHandler.post {
            try {
                if (recognizer == null) {
                    recognizer = SpeechRecognizer.createSpeechRecognizer(this)
                    recognizer?.setRecognitionListener(recognitionListener)
                }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-TW")
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L)
                    if (followUp) {
                        // Keep the mic open up to ~10 s for a follow-up.
                        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 10000L)
                    }
                }
                recognizer?.startListening(intent)
                HelperState.status = "聽你說話中"
            } catch (e: Exception) {
                HelperState.log("辨識啟動失敗：${e.message}")
                resumeListening()
            }
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onResults(results: Bundle?) {
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (text.isEmpty()) {
                if (followUp) {
                    HelperState.log("連續對話結束")
                    resumeListening()
                } else {
                    HelperState.log("沒聽清楚")
                    speak("沒聽清楚，再喊一次夜寶", "error")
                }
                return
            }
            followUp = false
            HelperState.log("聽到：$text")
            HelperSender.wakeKiosk(this@HelperService, text)
            phase = Phase.WAITING_REPLY
            HelperState.status = "等待回覆"
            updateNotification("等待回覆")
            val err = HelperSender.sendToMuse(this@HelperService, text)
            if (err != null) {
                HelperState.log(err)
                speak(err, "error")
            } else {
                armReplyTimeout()
            }
        }

        override fun onError(error: Int) {
            if (followUp) HelperState.log("連續對話結束（$error）")
            else HelperState.log("辨識錯誤碼 $error")
            if (phase == Phase.RECOGNIZING) resumeListening()
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onPartialResults(partialResults: Bundle?) {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    /** Called by ReplyReceiver with the automation result. */
    fun onReply(ok: Boolean, reply: String, error: String) {
        cancelReplyTimeout()
        if (ok && reply.isNotBlank()) {
            HelperState.log("回覆：$reply")
            HelperSender.wakeKiosk(this, reply)
            phase = Phase.SPEAKING
            HelperState.status = "唸回覆中"
            speak(reply, "reply")
            if (HelperPrefs.muteBystander(this)) resumeListening()
        } else if (ok) {
            HelperState.log("已送出，時間內沒有回覆文字")
            resumeListening()
        } else {
            HelperState.log("送出被拒：$error")
            speak("送出失敗，$error", "error")
        }
    }

    private fun speak(text: String, id: String) {
        if (HelperPrefs.muteBystander(this)) {
            if (id == "reply" || id == "error") resumeListening()
            return
        }
        val engine = tts
        if (engine == null || !ttsReady) {
            if (id == "reply" || id == "error") resumeListening()
            return
        }
        engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    private fun armReplyTimeout() {
        cancelReplyTimeout()
        val r = Runnable {
            if (phase == Phase.WAITING_REPLY) {
                HelperState.log("等回覆逾時，回到待命")
                resumeListening()
            }
        }
        replyTimeout = r
        mainHandler.postDelayed(r, 100_000L)
    }

    private fun cancelReplyTimeout() {
        replyTimeout?.let { mainHandler.removeCallbacks(it) }
        replyTimeout = null
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK, "yebao-helper:listening",
        ).apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        } catch (_: Exception) {
        }
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "夜寶小幫手", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, HelperActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("夜寶小幫手")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }
}
