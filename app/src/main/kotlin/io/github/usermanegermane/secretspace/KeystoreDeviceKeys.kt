package io.github.usermanegermane.secretspace

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import secretspace.core.DeviceKeyFiles
import secretspace.core.DeviceKeyLost
import secretspace.core.DeviceKeys
import secretspace.core.KeyWrapper
import java.io.File
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The Android Keystore as the wrapper of the device keys (secretspace.core's
 * DeviceKeyFiles has the rules, DeviceSecretStore what they are for): an
 * AES-256-GCM key per account that cannot be read out of the phone. It asks
 * for no fingerprint or PIN, so a changed screen lock or fingerprint leaves it
 * alone; the master password is what proves the user. Nothing here is shared
 * with [Biometric], which has keys and files of its own.
 */
class KeystoreWrapper : KeyWrapper {
    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV_LEN = 12
        const val TAG_BITS = 128
    }

    private fun keyStore() = KeyStore.getInstance(KEYSTORE).apply { load(null) }

    override fun makeKey(alias: String) {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).apply { init(spec) }.generateKey()
    }

    private fun key(alias: String): SecretKey =
        keyStore().getKey(alias, null) as? SecretKey ?: throw DeviceKeyLost("The phone's key store has no key for it.")

    override fun wrap(alias: String, plain: ByteArray, aad: ByteArray): ByteArray = Cipher.getInstance(TRANSFORM).run {
        init(Cipher.ENCRYPT_MODE, key(alias))           // the Keystore picks the IV
        updateAAD(aad)
        val sealed = doFinal(plain)
        check(iv.size == IV_LEN) { "The key store used another IV length." }
        iv + sealed
    }

    override fun unwrap(alias: String, wrapped: ByteArray, aad: ByteArray): ByteArray {
        if (wrapped.size <= IV_LEN) throw DeviceKeyLost("The device key's file is damaged.")
        try {
            return Cipher.getInstance(TRANSFORM).run {
                init(Cipher.DECRYPT_MODE, key(alias), GCMParameterSpec(TAG_BITS, wrapped, 0, IV_LEN))
                updateAAD(aad)
                doFinal(wrapped, IV_LEN, wrapped.size - IV_LEN)
            }
        } catch (e: Exception) {
            throw if (gone(e)) DeviceKeyLost("The phone's key store no longer opens the device key.") else e
        }
    }

    override fun deleteKey(alias: String) = keyStore().deleteEntry(alias)

    /** Does the key store itself say the key is gone or not the right one? Every other failure may pass. */
    private fun gone(e: Exception): Boolean = generateSequence<Throwable>(e) { it.cause }.take(8).any {
        it is DeviceKeyLost || it is AEADBadTagException || it is KeyPermanentlyInvalidatedException ||
            (Build.VERSION.SDK_INT >= 33 && it is android.security.KeyStoreException &&
                it.numericErrorCode in listOf(android.security.KeyStoreException.ERROR_KEY_DOES_NOT_EXIST,
                    android.security.KeyStoreException.ERROR_KEY_CORRUPTED))
    }
}

/** This phone's device keys, wrapped by the Keystore, in files Android never backs up or copies to another phone. */
fun keystoreDeviceKeys(context: Context): DeviceKeys =
    DeviceKeyFiles(File(context.noBackupFilesDir, "device-keys"), KeystoreWrapper())
