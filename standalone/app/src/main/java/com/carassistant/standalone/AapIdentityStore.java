package com.carassistant.standalone;

import android.content.Context;
import android.os.Build;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import net.prototux.aare.aap.PhoneIdentity;
import net.prototux.aare.aap.cert.SelfSignedCertificate;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class AapIdentityStore {
    private final File certFile;
    private final File encryptedKeyFile;
    private final String keyAlias = "com.carassistant.standalone.aap.identity.wrap.v1";

    AapIdentityStore(Context context) {
        File directory = new File(context.getApplicationContext().getFilesDir(), "aap-identity");
        directory.mkdirs();
        certFile = new File(directory, "phone-cert.der");
        encryptedKeyFile = new File(directory, "phone-key.aesgcm");
    }

    synchronized PhoneIdentity loadOrCreate() throws Exception {
        SecretKey wrappingKey = getOrCreateWrappingKey();
        if (certFile.isFile() && encryptedKeyFile.isFile()) {
            try { return loadExisting(wrappingKey); }
            catch (Exception ignored) { certFile.delete(); encryptedKeyFile.delete(); }
        }
        SelfSignedCertificate.Generated generated =
                SelfSignedCertificate.INSTANCE.generate("CarAsistant " + Build.MODEL, 30, new SecureRandom());
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey);
        byte[] encrypted = cipher.doFinal(generated.getKeyPair().getPrivate().getEncoded());
        byte[] iv = cipher.getIV();
        byte[] blob = new byte[1 + iv.length + encrypted.length];
        blob[0] = (byte) iv.length;
        System.arraycopy(iv, 0, blob, 1, iv.length);
        System.arraycopy(encrypted, 0, blob, 1 + iv.length, encrypted.length);
        writeBytes(encryptedKeyFile, blob);
        writeBytes(certFile, generated.getCertificate().getEncoded());
        return new PhoneIdentity(generated.getCertificate(), generated.getKeyPair().getPrivate(),
                java.util.Collections.<X509Certificate>emptyList());
    }

    private PhoneIdentity loadExisting(SecretKey wrappingKey) throws Exception {
        byte[] blob = readBytes(encryptedKeyFile);
        if (blob.length < 1) throw new IOException("Encrypted identity is empty");
        int ivSize = blob[0] & 0xff;
        if (ivSize < 12 || ivSize > 16 || blob.length <= 1 + ivSize) throw new IOException("Invalid identity blob");
        byte[] iv = new byte[ivSize];
        byte[] encrypted = new byte[blob.length - 1 - ivSize];
        System.arraycopy(blob, 1, iv, 0, ivSize);
        System.arraycopy(blob, 1 + ivSize, encrypted, 0, encrypted.length);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey, new GCMParameterSpec(128, iv));
        byte[] pkcs8 = cipher.doFinal(encrypted);
        java.security.PrivateKey privateKey = KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(pkcs8));
        X509Certificate certificate;
        try (FileInputStream input = new FileInputStream(certFile)) {
            certificate = (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(input);
        }
        return new PhoneIdentity(certificate, privateKey, java.util.Collections.<X509Certificate>emptyList());
    }

    private SecretKey getOrCreateWrappingKey() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key existing = store.getKey(keyAlias, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(keyAlias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build());
        return generator.generateKey();
    }

    private static byte[] readBytes(File file) throws IOException {
        try (FileInputStream input = new FileInputStream(file);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toByteArray();
        }
    }

    private static void writeBytes(File file, byte[] bytes) throws IOException {
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(file)) {
            output.write(bytes); output.flush(); output.getFD().sync();
        }
    }
}
