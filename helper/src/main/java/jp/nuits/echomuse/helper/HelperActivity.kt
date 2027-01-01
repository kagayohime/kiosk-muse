package jp.nuits.echomuse.helper

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class HelperActivity : Activity() {

    private lateinit var statusView: TextView
    private lateinit var logView: TextView
    private lateinit var keyStatusView: TextView
    private val handler = Handler(Looper.getMainLooper())
    private val refresher = object : Runnable {
        override fun run() {
            statusView.text = "狀態：${HelperState.status}"
            logView.text = HelperState.logText()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestPermissionsIfNeeded()

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        root.addView(TextView(this).apply {
            text = "夜寶小幫手"
            textSize = 24f
        })
        root.addView(TextView(this).apply {
            text = "喊「夜寶」，她回「我在」後說一句話，就會送進 Muse 並唸回覆。關螢幕也能喊（先按開始聽）。"
            textSize = 15f
        })
        statusView = TextView(this).apply { textSize = 16f }
        root.addView(statusView)

        val startBtn = Button(this).apply {
            text = "開始聽「夜寶」"
            setOnClickListener {
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissionsIfNeeded()
                    toast("先允許麥克風權限")
                } else {
                    HelperService.start(this@HelperActivity)
                    toast("開始聽了，喊夜寶試試")
                }
            }
        }
        root.addView(startBtn)
        root.addView(Button(this).apply {
            text = "停止"
            setOnClickListener {
                startService(
                    Intent(this@HelperActivity, HelperService::class.java)
                        .setAction(HelperService.ACTION_STOP)
                )
            }
        })

        root.addView(Switch(this).apply {
            text = "麥克風由小幫手聽（關＝Kiosk 聽）"
            isChecked = HelperPrefs.micOwnerHelper(this@HelperActivity)
            setOnCheckedChangeListener { _, checked ->
                HelperPrefs.setMicOwnerHelper(this@HelperActivity, checked)
                HelperSender.syncMicOwnerToKiosk(this@HelperActivity, checked)
                HelperState.log(if (checked) "麥克風改小幫手聽" else "麥克風改 Kiosk 聽")
            }
        })
        root.addView(Switch(this).apply {
            text = "旁人靜音（旁邊有人時不開口）"
            isChecked = HelperPrefs.muteBystander(this@HelperActivity)
            setOnCheckedChangeListener { _, checked ->
                HelperPrefs.setMuteBystander(this@HelperActivity, checked)
            }
        })

        root.addView(TextView(this).apply {
            text = "自動化金鑰（Automation key）"
            textSize = 17f
        })
        root.addView(TextView(this).apply {
            text = "在 muse-gadget-everywhere 的 Settings → Automation 開啟「Allow other apps to message Muse」，把 Automation key 貼在這裡。只存在這支手機，不會上傳。"
            textSize = 14f
        })
        keyStatusView = TextView(this)
        root.addView(keyStatusView)
        val keyField = EditText(this).apply {
            hint = "貼上 Automation key"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        root.addView(keyField)
        root.addView(Button(this).apply {
            text = "存金鑰"
            setOnClickListener {
                val v = keyField.text.toString().trim()
                if (v.isEmpty()) {
                    toast("先貼上金鑰")
                } else {
                    HelperPrefs.saveAutomationKey(this@HelperActivity, v)
                    keyField.setText("")
                    refreshKeyStatus()
                    toast("金鑰已存好")
                }
            }
        })

        root.addView(TextView(this).apply {
            text = "測試送一句（不用喊）"
            textSize = 17f
        })
        val testField = EditText(this).apply { hint = "例如：夜寶，測試一下" }
        root.addView(testField)
        root.addView(Button(this).apply {
            text = "送出測試"
            setOnClickListener {
                val text = testField.text.toString().trim()
                if (text.isEmpty()) {
                    toast("先打一句話")
                } else if (HelperService.instance != null) {
                    startService(
                        Intent(this@HelperActivity, HelperService::class.java)
                            .setAction(HelperService.ACTION_TEST_SEND)
                            .putExtra("text", text)
                    )
                } else {
                    val err = HelperSender.sendToMuse(this@HelperActivity, text)
                    toast(err ?: "已送出，等回覆")
                }
            }
        })

        root.addView(TextView(this).apply {
            text = "紀錄"
            textSize = 17f
        })
        logView = TextView(this).apply { textSize = 13f }
        root.addView(logView)

        setContentView(ScrollView(this).apply {
            addView(
                root,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        })
        refreshKeyStatus()
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresher)
    }

    override fun onPause() {
        handler.removeCallbacks(refresher)
        super.onPause()
    }

    private fun refreshKeyStatus() {
        keyStatusView.text = if (HelperPrefs.hasAutomationKey(this)) {
            "金鑰狀態：已設定"
        } else {
            "金鑰狀態：尚未設定"
        }
    }

    private fun requestPermissionsIfNeeded() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) requestPermissions(needed.toTypedArray(), 4001)
    }

    private fun toast(msg: String) =
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
