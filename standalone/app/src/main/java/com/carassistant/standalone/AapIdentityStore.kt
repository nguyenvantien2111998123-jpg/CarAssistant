package com.carassistant.standalone

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import net.prototux.aare.aap.PhoneIdentity
import net.prototux.aare.aap.cert.SelfSignedCertificate
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Creates a phone-side AAP identity locally. The private key is encrypted with an Android Keystore
 * AES key and never exported from the app's private storage in plaintext.
 *
 * It deliberately does not import or extract any Google/Android Auto/OEM credential.
 */
internal class AapIdentityStore(context: Context) {
    private val directory = File(context.applicationContext.filesDir, "aap-identity").apply { mkdirs() }
    private val certFile = File(directory, "phone-cert.der")
    private val encryptedKeyFile = File(directory, "phone-key.aesgcm")
    private val keyAlias = "com.carassistant.standalone.aap.identity.wrap.v1"

    @Synchronized
    fun loadOrCreate(): PhoneIdentity {
        val wrappingKey = getOrCreateWrappingKey()
        if (certFile.isFile && encryptedKeyFile.isFile) {
            runCatching { return loadExisting(wrappingKey) }
        }
        certFile.delete()
        encryptedKeyFile.delete()
        val generated = SelfSignedCertificate.generate("CarAsistant ${Build.MODEL}")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
        val encrypted = cipher.doFinal(generated.keyPair.private.encoded)
        val iv = cipher.iv
        encryptedKeyFile.writeBytes(byteArrayOf(iv.size.toByte()) + iv + encrypted)
        certFile.writeBytes(generated.certificate.encoded)
        return PhoneIdentity(generated.certificate, generated.keyPair.private)
    }

    private fun loadExisting(wrappingKey: SecretKey): PhoneIdentity {
        val bytes = encryptedKeyFile.readBytes()
        require(bytes.isNotEmpty())
        val ivSize = bytes[0].toInt() and 0xff
        require(ivSize in 12..16 && bytes.size > 1 + ivSize)
        val iv = bytes.copyOfRange(1, 1 + ivSize)
        val encrypted = bytes.copyOfRange(1 + ivSize, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(128, iv))
        val pkcs8 = cipher.doFinal(encrypted)
        val privateKey = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(pkcs8))
        val certificate = CertificateFactory.getInstance("X.509")
            .generateCertificate(certFile.inputStream()) as X509Certificate
        return PhoneIdentity(certificate, privateKey)
    }

    private fun getOrCreateWrappingKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                keyAlias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }
}
