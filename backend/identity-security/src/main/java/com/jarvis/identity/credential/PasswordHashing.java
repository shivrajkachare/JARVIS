package com.jarvis.identity.credential;

import java.nio.CharBuffer;
import java.util.Arrays;
import java.util.Base64;
import java.util.regex.Pattern;

import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/** Internal credential primitive. Call it within the approved work budget. */
final class PasswordHashing {
    private static final int MIN_MEMORY_KIB = 19 * 1024;
    private static final int MAX_MEMORY_KIB = 64 * 1024;
    private static final int MAX_ITERATIONS = 5;
    private static final Pattern PHC = Pattern.compile(
            "\\$argon2id\\$v=19\\$m=([1-9][0-9]{0,4}),t=([2-5]),p=1\\$([A-Za-z0-9+/]{22})\\$([A-Za-z0-9+/]{43})");

    record Settings(int memoryKiB, int iterations, int parallelism) {
        static final Settings BASELINE = new Settings(MIN_MEMORY_KIB, 2, 1);

        Settings {
            if (memoryKiB < MIN_MEMORY_KIB || memoryKiB > MAX_MEMORY_KIB
                    || iterations < 2 || iterations > MAX_ITERATIONS || parallelism != 1) {
                throw new IllegalArgumentException("Unsupported Argon2id work factors");
            }
        }
    }

    private final Settings settings;
    private final Argon2PasswordEncoder encoder;

    PasswordHashing(Settings settings) {
        this.settings = settings;
        encoder = new Argon2PasswordEncoder(16, 32, settings.parallelism(), settings.memoryKiB(), settings.iterations());
    }

    /** Takes ownership of the supplied buffer. The returned verifier is sensitive stored material. */
    String enroll(char[] password) {
        try {
            if (!validInput(password) || Character.codePointCount(password, 0, password.length) < 15) {
                throw new IllegalArgumentException("Password does not meet enrollment requirements");
            }
            return encode(password);
        } finally {
            clear(password);
        }
    }

    String encode(char[] password) {
        return encoder.encode(CharBuffer.wrap(password));
    }

    boolean matches(char[] password, String encoded) {
        return validInput(password) && parameters(encoded) != null
                && encoder.matches(CharBuffer.wrap(password), encoded);
    }

    boolean supports(String verifier) {
        return parameters(verifier) != null;
    }

    boolean shouldRehash(String verifier) {
        Settings old = parameters(verifier);
        return old != null && old.memoryKiB() <= settings.memoryKiB() && old.iterations() <= settings.iterations()
                && !old.equals(settings);
    }

    static boolean isUpgrade(String previous, String replacement) {
        Settings old = parameters(previous);
        Settings next = parameters(replacement);
        return old != null && next != null && next.memoryKiB() >= old.memoryKiB()
                && next.iterations() >= old.iterations() && !next.equals(old);
    }

    private static Settings parameters(String verifier) {
        if (verifier == null || verifier.length() > 110) {
            return null;
        }
        var match = PHC.matcher(verifier);
        if (!match.matches()) {
            return null;
        }
        int memory = Integer.parseInt(match.group(1));
        if (memory < MIN_MEMORY_KIB || memory > MAX_MEMORY_KIB
                || !canonical(match.group(3), 16) || !canonical(match.group(4), 32)) {
            return null;
        }
        return new Settings(memory, Integer.parseInt(match.group(2)), 1);
    }

    private static boolean canonical(String value, int bytes) {
        byte[] decoded = Base64.getDecoder().decode(value);
        try {
            return decoded.length == bytes && Base64.getEncoder().withoutPadding().encodeToString(decoded).equals(value);
        } finally {
            Arrays.fill(decoded, (byte) 0);
        }
    }

    static boolean validInput(char[] password) {
        if (password == null || password.length == 0 || password.length > 256) {
            return false;
        }
        for (int i = 0; i < password.length; i++) {
            if (Character.isHighSurrogate(password[i])) {
                if (++i == password.length || !Character.isLowSurrogate(password[i])) {
                    return false;
                }
            } else if (Character.isLowSurrogate(password[i])) {
                return false;
            }
        }
        return true;
    }

    static void clear(char[] password) {
        if (password != null) {
            Arrays.fill(password, '\0');
        }
    }
}
