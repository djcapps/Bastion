package com.bastion.app.rdp

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.bastion.app.data.KeystoreSealer
import com.bastion.app.data.SavedHost
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

// The return value of commit() is needed to report a failed encrypted write.
@Suppress("UseKtx")
internal class DesktopVault(context: Context) {
    private val prefs = context.getSharedPreferences("desktop_v1", Context.MODE_PRIVATE)
    private fun identity(host: SavedHost) = host.id + "/" + host.certSha256.lowercase()
    private fun alias(host: SavedHost) = "bastion_rdp_" + host.id

    @Synchronized fun read(host: SavedHost): DesktopProfile {
        val sealed = prefs.getString(host.id, null) ?: return DesktopProfile.default(host)
        return DesktopProfile.decode(identity(host), KeystoreSealer.open(sealed))
    }
    @Synchronized fun write(host: SavedHost, profile: DesktopProfile) {
        val encrypted = KeystoreSealer.seal(profile.encode(identity(host)))
        check(prefs.edit().putString(host.id, encrypted).commit())
    }
    @Synchronized fun remove(host: SavedHost) {
        check(prefs.edit().remove(host.id).commit())
        deletePasswordKey(host)
    }

    fun deletePasswordKey(host: SavedHost) = keys().deleteEntry(alias(host))

    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    @Suppress("DEPRECATION")
    private fun key(host: SavedHost, create: Boolean): SecretKey {
        val alias = alias(host)
        (keys().getKey(alias,null) as? SecretKey)?.let { return it }
        check(create)
        val builder = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setUserAuthenticationRequired(true)
        if (Build.VERSION.SDK_INT >= 30) builder.setUserAuthenticationParameters(30,
            KeyProperties.AUTH_DEVICE_CREDENTIAL or KeyProperties.AUTH_BIOMETRIC_STRONG)
        else builder.setUserAuthenticationValidityDurationSeconds(30)
        return KeyGenerator.getInstance("AES","AndroidKeyStore").run {
            init(builder.build())
            generateKey()
        }
    }

    fun encrypt(host: SavedHost, profile: DesktopProfile, password: ByteArray): String {
        require(profile.pin.isNotEmpty() && password.isNotEmpty())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(host,true))
        cipher.updateAAD(profile.associatedData(identity(host)))
        return Base64.encodeToString(cipher.iv + cipher.doFinal(password),Base64.NO_WRAP)
    }

    fun decrypt(host: SavedHost, profile: DesktopProfile): ByteArray {
        val data = Base64.decode(profile.sealedPassword,Base64.NO_WRAP)
        require(profile.pin.isNotEmpty() && data.size > 28)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(host,false),GCMParameterSpec(128,data,0,12))
        cipher.updateAAD(profile.associatedData(identity(host)))
        return cipher.doFinal(data,12,data.size-12)
    }
}
