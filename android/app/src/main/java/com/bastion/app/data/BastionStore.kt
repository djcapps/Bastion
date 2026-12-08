package com.bastion.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.bastion.app.nativebridge.BastionNative
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore AES-256-GCM sealer for Ed25519 keys and saved SSH credentials.
 * Transparently reads legacy plaintext entries and re-seals them on next write so existing paired
 * workstations stay connected across upgrades.
 */
private object KeystoreSealer {
    private const val PROVIDER = "AndroidKeyStore"
    private const val ALIAS = "bastion_master_aes_v1"
    private const val PREFIX = "enc:v1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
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

    fun seal(plain: String): String {
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv // 12-byte GCM nonce
            val ct = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + ct.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(ct, 0, combined, iv.size, ct.size)
            PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        }.getOrDefault(plain)
    }

    fun unseal(raw: String): String {
        if (!raw.startsWith(PREFIX)) return raw
        return runCatching {
            val combined = Base64.decode(raw.removePrefix(PREFIX), Base64.NO_WRAP)
            if (combined.size < 13) return ""
            val iv = combined.copyOfRange(0, 12)
            val ct = combined.copyOfRange(12, combined.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun isSealed(raw: String?): Boolean = raw != null && raw.startsWith(PREFIX)
}

class BastionStore(context: Context) {
    private val prefs = context.getSharedPreferences("bastion_prefs", Context.MODE_PRIVATE)

    fun getOrCreateKeypair(): Pair<String, String> {
        val rawSec = prefs.getString("ed25519_secret", null)
        val pub = prefs.getString("ed25519_pubkey", null)
        if (!rawSec.isNullOrBlank() && !pub.isNullOrBlank()) {
            val sec = KeystoreSealer.unseal(rawSec)
            if (sec.isNotBlank()) {
                // Transparently upgrade legacy plaintext secret into hardware-backed Keystore seal
                if (!KeystoreSealer.isSealed(rawSec)) {
                    prefs.edit().putString("ed25519_secret", KeystoreSealer.seal(sec)).apply()
                }
                return sec to pub
            }
        }
        val raw = JSONObject(BastionNative.generateKeypair())
        val newSec = raw.getString("secret_hex")
        val newPub = raw.getString("pubkey_hex")
        prefs.edit()
            .putString("ed25519_secret", KeystoreSealer.seal(newSec))
            .putString("ed25519_pubkey", newPub)
            .apply()
        return newSec to newPub
    }

    fun loadHosts(): List<SavedHost> {
        val rawStored = prefs.getString("hosts_json", "[]") ?: "[]"
        val raw = KeystoreSealer.unseal(rawStored)
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        val hosts = (0 until arr.length()).mapNotNull {
            runCatching { SavedHost.fromJson(arr.getJSONObject(it)) }.getOrNull()
        }
        if (hosts.isNotEmpty() && !KeystoreSealer.isSealed(rawStored)) {
            saveHosts(hosts)
        }
        return hosts
    }

    fun saveHosts(hosts: List<SavedHost>) {
        val arr = JSONArray()
        hosts.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("hosts_json", KeystoreSealer.seal(arr.toString())).apply()
    }

    fun loadMacros(): List<ScriptMacro> {
        val raw = prefs.getString("macros_json", null)
        if (raw == null) {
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

    fun saveMacros(macros: List<ScriptMacro>) {
        val arr = JSONArray()
        macros.forEach {
            arr.put(JSONObject().apply {
                put("name", it.name)
                put("command", it.command)
            })
        }
        prefs.edit().putString("macros_json", arr.toString()).apply()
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
        prefs.edit().putString("history_json", JSONArray(trimmed).toString()).apply()
        return trimmed
    }

    fun getPreferredStyle(): RenderStyle {
        val v = prefs.getString("render_style", RenderStyle.BRAILLE.name)
        return runCatching { RenderStyle.valueOf(v ?: RenderStyle.BRAILLE.name) }.getOrDefault(RenderStyle.BRAILLE)
    }

    fun setPreferredStyle(style: RenderStyle) {
        prefs.edit().putString("render_style", style.name).apply()
    }

    fun getMagicPulse(): Boolean = prefs.getBoolean("magic_pulse", true)

    fun setMagicPulse(enabled: Boolean) {
        prefs.edit().putBoolean("magic_pulse", enabled).apply()
    }

    fun getTermFontSp(): Float = prefs.getFloat("term_font_sp", 11.5f)

    fun setTermFontSp(sp: Float) {
        prefs.edit().putFloat("term_font_sp", sp.coerceIn(7.5f, 22f)).apply()
    }
}
