package com.jarvis.conversation.domain;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

final class PageTokens {
    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    PageTokens(SecretKey key) {
        this.key = java.util.Objects.requireNonNull(key);
    }

    String encode(String scope, String value) {
        byte[] nonce = new byte[12];
        random.nextBytes(nonce);
        try {
            var encrypted = cipher(Cipher.ENCRYPT_MODE, scope, nonce).doFinal(value.getBytes(StandardCharsets.UTF_8));
            var token = Arrays.copyOf(nonce, nonce.length + encrypted.length);
            System.arraycopy(encrypted, 0, token, nonce.length, encrypted.length);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
        } catch (GeneralSecurityException failure) {
            throw new Conversations.Failure(Conversations.Error.UNAVAILABLE);
        }
    }

    String decode(String scope, String value) {
        if (!value.matches("[A-Za-z0-9_-]{39,120}")) {
            throw new Conversations.Failure(Conversations.Error.INVALID);
        }
        try {
            var bytes = Base64.getUrlDecoder().decode(value);
            var decoded = cipher(Cipher.DECRYPT_MODE, scope, Arrays.copyOf(bytes, 12))
                    .doFinal(bytes, 12, bytes.length - 12);
            return new String(decoded, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException | javax.crypto.AEADBadTagException failure) {
            throw new Conversations.Failure(Conversations.Error.INVALID);
        } catch (GeneralSecurityException failure) {
            throw new Conversations.Failure(Conversations.Error.UNAVAILABLE);
        }
    }

    private Cipher cipher(int mode, String scope, byte[] nonce) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(scope.getBytes(StandardCharsets.UTF_8));
        return cipher;
    }
}
