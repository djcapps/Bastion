package com.bastion.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.system.Os
import android.system.OsConstants
import androidx.core.content.edit
import com.bastion.app.nativebridge.BastionNative
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal object KeystoreSealer : StateCipher {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "bastion_master_aes_v1"
    private const val PREFIX = "enc:v1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun getKey(create: Boolean): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        check(create && !ks.containsAlias(ALIAS)) { "Key unavailable" }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        gen.init(spec)
        return gen.generateKey()
    }

    override fun seal(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getKey(create = true))
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    override fun open(sealed: String): String {
        require(sealed.startsWith(PREFIX)) { "Unsupported encrypted format" }
        val bytes = Base64.decode(sealed.removePrefix(PREFIX), Base64.NO_WRAP)
        require(bytes.size >= 28) { "Incomplete ciphertext" }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getKey(create = false), GCMParameterSpec(128, bytes, 0, 12))
        return cipher.doFinal(bytes, 12, bytes.size - 12).toString(Charsets.UTF_8)
    }
}

class BastionStore(context: Context) {
    private val setupPendingKey = "first_workstation_setup_pending"
    private val prefs = context.getSharedPreferences("bastion_prefs", Context.MODE_PRIVATE)
    private val paired = PairedStateFile(
        File(context.noBackupFilesDir, "pairing.v2"), KeystoreSealer,
        object : PairingPreferences {
            private val digestKey = "pairing_record_digest"
            override val legacyCommitMarker: String? get() = prefs.getString(digestKey, null)
            override fun read(key: String) = prefs.getString(key, null)
            @Suppress("UseKtx") // Migration must check the synchronous commit result.
            override fun finishMigration() {
                val keys = listOf("ed25519_secret", "ed25519_pubkey", "hosts_json")
                if (legacyCommitMarker != FILE_MARKER_INSTALLED || keys.any(prefs::contains)) {
                    val edit = prefs.edit().putString(digestKey, FILE_MARKER_INSTALLED)
                    keys.forEach { edit.remove(it) }
                    check(edit.commit()) { "Could not finish pairing state migration" }
                }
            }
        },
        syncDirectory = { dir ->
            // Preserve the order of the primary, commit and mirror renames across power loss.
            val fd = Os.open(dir.path, OsConstants.O_RDONLY, 0)
            try { Os.fsync(fd) } finally { Os.close(fd) }
        }
    ) {
        val pair = JSONObject(BastionNative.generateKeypair())
        // Only a fresh identity needs onboarding. Existing and migrated devices keep their deck.
        prefs.edit { putBoolean(setupPendingKey, true) }
        pair.getString("secret_hex") to pair.getString("pubkey_hex")
    }

    val setupPending: Boolean get() = prefs.getBoolean(setupPendingKey, false)
    fun finishSetupGuide() = prefs.edit { remove(setupPendingKey) }

    internal fun loadPairedState() = paired.load()
    internal fun update(change: (PairedState) -> PairedState) = paired.update(change)

    // Old macros keep their original workstation key. The sandbox supports only local diagnostics.
    private fun macroKey(local: Boolean) = if (local) "console_macros_json" else "macros_json"

    fun loadMacros(local: Boolean): List<ScriptMacro> {
        val raw = prefs.getString(macroKey(local), null)
        if (raw == null) {
            if (local) return listOf("help", "hosts", "env", "clear").map { ScriptMacro(it, it) }
            return listOf(
                ScriptMacro("gpus", "nvidia-smi --query-gpu=name,utilization.gpu,temperature.gpu,power.draw --format=csv"),
                ScriptMacro("ports", "netstat -ano | findstr LISTEN"),
                ScriptMacro("ps-top", "Get-Process | Sort-Object CPU -Descending | Select-Object -First 10"),
                ScriptMacro("docker", "docker ps --format \"table {{.Names}}\\t{{.Status}}\""),
                ScriptMacro("git-st", "git status -sb")
            )
        }
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).mapNotNull {
            val o = arr.optJSONObject(it) ?: return@mapNotNull null
            ScriptMacro(o.optString("name"), o.optString("command"))
        }
    }

    fun saveMacros(macros: List<ScriptMacro>, local: Boolean) {
        val arr = JSONArray()
        macros.forEach {
            arr.put(JSONObject().apply {
                put("name", it.name)
                put("command", it.command)
            })
        }
        prefs.edit { putString(macroKey(local), arr.toString()) }
    }

    fun loadHistory(): List<String> {
        val raw = prefs.getString("history_json", "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotBlank() }
    }

    fun pushHistory(cmd: String): List<String> {
        val clean = cmd.trim()
        val list = loadHistory().toMutableList()
        if (clean.isEmpty()) return list
        list.remove(clean)
        list.add(0, clean)
        val trimmed = list.take(80)
        prefs.edit { putString("history_json", JSONArray(trimmed).toString()) }
        return trimmed
    }

    fun getPreferredStyle(): RenderStyle {
        val v = prefs.getString("render_style", RenderStyle.BRAILLE.name)
        return runCatching { RenderStyle.valueOf(v ?: RenderStyle.BRAILLE.name) }.getOrDefault(RenderStyle.BRAILLE)
    }

    fun setPreferredStyle(style: RenderStyle) {
        prefs.edit { putString("render_style", style.name) }
    }

    fun getMagicPulse(): Boolean = prefs.getBoolean("magic_pulse", true)

    fun setMagicPulse(enabled: Boolean) {
        prefs.edit { putBoolean("magic_pulse", enabled) }
    }

    fun getTermFontSp(): Float = prefs.getFloat("term_font_sp", 11.5f)

    fun setTermFontSp(sp: Float) {
        prefs.edit { putFloat("term_font_sp", sp.coerceIn(7.5f, 22f)) }
    }
}
