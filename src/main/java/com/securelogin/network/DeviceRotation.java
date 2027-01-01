package com.securelogin.network;

import com.securelogin.internal.AccountLibraries;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

/** Proof of possession for a replacement key, distinct from a LOGIN proof. */
public final class DeviceRotation {
    private static final byte[] DOMAIN = "SecureLogin/rotate-key/v1\0".getBytes(StandardCharsets.US_ASCII);
    private static final int KEY = DeviceChallenge.PUBLIC_KEY_BYTES;
    private static final int SIZE = KEY + DeviceChallenge.SIGNATURE_BYTES;

    private static byte[] message(UUID nonce, UUID account, UUID device, byte[] key) {
        var buffer = ByteBuffer.allocate(DOMAIN.length + 3 * 16 + KEY).put(DOMAIN);
        for (UUID id : new UUID[]{nonce, account, device})
            buffer.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        return buffer.put(key).array();
    }

    public static String sign(UUID nonce, UUID account, UUID device, KeyPair replacement)
            throws GeneralSecurityException {
        byte[] key = replacement.getPublic().getEncoded();
        if (!DeviceChallenge.hasSpkiEncoding(key)) throw new GeneralSecurityException("Invalid replacement key");
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(replacement.getPrivate());
        signer.update(message(nonce, account, device, key));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteBuffer.allocate(SIZE).put(key).put(signer.sign()).array());
    }

    public static byte[] verify(UUID nonce, UUID account, UUID device, String value) {
        if (value == null || value.length() != SIZE * 4 / 3) throw new SecurityException();
        byte[] proof;
        try {
            proof = Base64.getUrlDecoder().decode(value);
        } catch (IllegalArgumentException malformed) {
            throw new SecurityException();
        }
        if (proof.length != SIZE) throw new SecurityException();
        byte[] key = Arrays.copyOf(proof, KEY);
        if (!DeviceChallenge.hasSpkiEncoding(key) || !AccountLibraries.BACKEND.verifySignature(
                key, KEY - 32, Arrays.copyOfRange(proof, KEY, SIZE), message(nonce, account, device, key)))
            throw new SecurityException();
        return key;
    }

    private DeviceRotation() {}
}
