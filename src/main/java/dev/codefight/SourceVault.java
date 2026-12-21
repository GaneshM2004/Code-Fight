package dev.codefight;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.UUID;

@Component
class SourceVault {
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    SourceVault(@Value("${arena.source-key}") String secret) {
        if (secret.length() < 32) throw new IllegalArgumentException("Configure a strong source key");
        key = new SecretKeySpec(Tokens.digest(secret), "AES");
    }

    byte[] seal(UUID job, byte[] source) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        byte[] encrypted = transform(Cipher.ENCRYPT_MODE, job, nonce, source);
        return ByteBuffer.allocate(12 + encrypted.length).put(nonce).put(encrypted).array();
    }

    byte[] open(UUID job, byte[] envelope) {
        var input = ByteBuffer.wrap(envelope);
        byte[] nonce = new byte[12];
        byte[] data = new byte[envelope.length - nonce.length];
        input.get(nonce).get(data);
        return transform(Cipher.DECRYPT_MODE, job, nonce, data);
    }

    private byte[] transform(int mode, UUID job, byte[] nonce, byte[] bytes) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(128, nonce));
            cipher.updateAAD(job.toString().getBytes(StandardCharsets.US_ASCII));
            return cipher.doFinal(bytes);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Source envelope error", e);
        }
    }
}
