package com.securelogin.server.account;

import com.securelogin.internal.AccountLibraries;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

final class Passwords {
    // Parameters are expressed in KiB, iterations and lanes, respectively.
    static final String CURRENT = "$argon2id$v=19$m=65536,t=3,p=1$";
    private static final String PREVIOUS = "$argon2id$v=19$m=32768,t=2,p=1$";
    private static final SecureRandom RANDOM = new SecureRandom();

    static boolean valid(char[] password) {
        if (password == null || password.length > 256) return false;
        int length = 0;
        for (int i = 0; i < password.length; i++) {
            char c = password[i];
            if (Character.isHighSurrogate(c)) {
                if (++i == password.length || !Character.isLowSurrogate(password[i])) return false;
            } else if (Character.isLowSurrogate(c)) return false;
            length++;
        }
        return length >= 12 && length <= 128;
    }

    static String hash(char[] password) {
        byte[] salt = new byte[16];
        RANDOM.nextBytes(salt);
        byte[] result = derive(password, salt, 65536, 3);
        try {
            var b64 = Base64.getEncoder().withoutPadding();
            return CURRENT + b64.encodeToString(salt) + "$" + b64.encodeToString(result);
        } finally { Arrays.fill(result, (byte) 0); }
    }

    static boolean matches(char[] password, String encoded) {
        if (encoded == null || encoded.length() > 180) return false;
        boolean current = encoded.startsWith(CURRENT);
        if (!current && !encoded.startsWith(PREVIOUS)) return false;
        String[] parts = encoded.substring((current ? CURRENT : PREVIOUS).length()).split("\\$", -1);
        if (parts.length != 2) return false;
        try {
            byte[] salt = Base64.getDecoder().decode(parts[0]);
            byte[] expected = Base64.getDecoder().decode(parts[1]);
            if (salt.length != 16 || expected.length != 32) return false;
            byte[] result = derive(password, salt, current ? 65536 : 32768, current ? 3 : 2);
            try { return MessageDigest.isEqual(expected, result); }
            finally { Arrays.fill(result, (byte) 0); }
        } catch (IllegalArgumentException invalidRecord) {
            return false;
        }
    }

    private static byte[] derive(char[] password, byte[] salt, int memory, int iterations) {
        return AccountLibraries.BACKEND.derivePassword(password, salt, memory, iterations);
    }
    private Passwords() {}
}
