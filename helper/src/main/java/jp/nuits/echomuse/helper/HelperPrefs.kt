package jp.nuits.echomuse.helper

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Helper settings. The automation key is encrypted with an
 *  AndroidKeyStore AES-GCM key and only ever stored on-device;
 *  it is never logged and never leaves the device except as the
 *  `key` extra of the automation broadcast to the gadget app. */
object HelperPrefs {
    private const val PREFS = "yebao_helper_prefs"
    private const val KEY_LISTENING = "listening_enabled"
    private const val KEY_MUTE_BYSTANDER = "mute_bystander"
    private const val KEY_MIC_OWNER_HELPER = "mic_owner_helper"
    private const val KEY_AUTO_KEY_ENC = "automation_key_enc"
    private const val KEY_AUTO_KEY_IV = "automation_key_iv"
    private const val KEYSTORE_ALIAS = "yebao_helper_automation_key"

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var listeningEnabled: Boolean
        get() = _listening
        set(v) { _listening = v }
    @Volatile private var _listening = false

    fun loadListening(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_LISTENING, false).also { _listening = it }

    fun setListening(ctx: Context, v: Boolean) {
        _listening = v
        prefs(ctx).edit().putBoolean(KEY_LISTENING, v).apply()
    }

    fun muteBystander(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_MUTE_BYSTANDER, false)

    fun setMuteBystander(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_MUTE_BYSTANDER, v).apply()

    /** True = helper owns the mic (default), false = Kiosk does. */
    fun micOwnerHelper(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_MIC_OWNER_HELPER, true)

    fun setMicOwnerHelper(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean(KEY_MIC_OWNER_HELPER, v).apply()

    fun hasAutomationKey(ctx: Context): Boolean =
        !prefs(ctx).getString(KEY_AUTO_KEY_ENC, null).isNullOrEmpty()

    fun saveAutomationKey(ctx: Context, key: String) {
        if (key.isBlank()) {
            prefs(ctx).edit().remove(KEY_AUTO_KEY_ENC).remove(KEY_AUTO_KEY_IV).apply()
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keystoreKey())
        val enc = cipher.doFinal(key.toByteArray(Charsets.UTF_8))
        prefs(ctx).edit()
            .putString(KEY_AUTO_KEY_ENC, Base64.encodeToString(enc, Base64.NO_WRAP))
            .putString(KEY_AUTO_KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun automationKey(ctx: Context): String? {
        val encB64 = prefs(ctx).getString(KEY_AUTO_KEY_ENC, null) ?: return null
        val ivB64 = prefs(ctx).getString(KEY_AUTO_KEY_IV, null) ?: return null
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                keystoreKey(),
                GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP)),
            )
            String(cipher.doFinal(Base64.decode(encB64, Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun keystoreKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }
}

/** In-memory status + log shared between service and activity. */
object HelperState {
    @Volatile var status: String = "未啟動"
    private val lines = ArrayDeque<String>()

    @Synchronized
    fun log(msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.TAIWAN)
            .format(java.util.Date())
        lines.addLast("$t $msg")
        while (lines.size > 60) lines.removeFirst()
    }

    @Synchronized
    fun logText(): String = lines.joinToString("\n")
}
