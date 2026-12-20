package com.group.oa;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import static java.nio.charset.StandardCharsets.UTF_8;
import org.springframework.stereotype.Service;

/** Local approval permits only. No signing key, signature or seal image exists in this pilot. */
@Service
public final class SealPermit {
    private static final byte[] CONTEXT = "oa.seal.pilot.permit.v1".getBytes(UTF_8);
    private final SecureRandom random = new SecureRandom();
    private final SecretKey key;

    public SealPermit() {
        try {
            var generator = KeyGenerator.getInstance("AES");
            generator.init(256);
            key = generator.generateKey(); // Deliberate fail-closed restart boundary.
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Permit encryption unavailable", e);
        }
    }

    public String digest(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    private Cipher cipher(int mode, byte[] envelope) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, envelope, 0, 12));
        cipher.updateAAD(CONTEXT);
        return cipher;
    }

    public String issue(String binding) {
        byte[] iv = new byte[12];
        random.nextBytes(iv);
        try {
            byte[] encrypted = cipher(Cipher.ENCRYPT_MODE, iv).doFinal(binding.getBytes(UTF_8));
            byte[] envelope = java.util.Arrays.copyOf(iv, iv.length + encrypted.length);
            System.arraycopy(encrypted, 0, envelope, iv.length, encrypted.length);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(envelope);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Permit unavailable", e);
        }
    }

    public boolean valid(String cipherText, String binding) {
        if (cipherText == null || cipherText.length() > 1024 || binding == null) return false;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(cipherText);
            if (bytes.length < 28 || !Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(cipherText))
                return false;
            byte[] decoded = cipher(Cipher.DECRYPT_MODE, bytes).doFinal(bytes, 12, bytes.length - 12);
            return MessageDigest.isEqual(decoded, binding.getBytes(UTF_8));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }
}
