package com.securelogin.network;

import com.securelogin.internal.AccountLibraries;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/** Immutable identity of one interactive login. The changing Forge poll index is separate. */
public record DeviceChallenge(String serverFingerprint, UUID accountId, UUID connectionId, byte[] nonce,
                              Mode mode, long expiresAtMillis) {
    static final int VERSION = 8;
    static final int WIRE_BYTES = 1 + 32 + 16 + 16 + 32 + 1 + 8;
    static final int PUBLIC_KEY_BYTES = 44;
    static final int SIGNATURE_BYTES = 64;
    private static final HexFormat HEX = HexFormat.of();
    private static final byte[] DOMAIN = "SecureLogin/device-proof\0".getBytes(StandardCharsets.US_ASCII);
    // RFC 8410: Ed25519 algorithm identifier, absent parameters, 32-byte BIT STRING.
    private static final byte[] SPKI_PREFIX = HEX.parseHex("302a300506032b6570032100");
    private static final SecureRandom RANDOM = new SecureRandom();

    public enum Mode {
        LOGIN(1), REGISTER(2), INVITE(3), MIGRATE(4);

        private final int wire;
        Mode(int wire) { this.wire = wire; }

        static Mode decode(int wire) {
            for (Mode value : values()) if (value.wire == wire) return value;
            throw new IllegalArgumentException("Unknown device proof purpose");
        }
    }

    public DeviceChallenge {
        if (serverFingerprint == null || serverFingerprint.length() != 64
                || !serverFingerprint.equals(HEX.formatHex(HEX.parseHex(serverFingerprint))))
            throw new IllegalArgumentException("Invalid server SPKI fingerprint");
        Objects.requireNonNull(accountId);
        Objects.requireNonNull(connectionId);
        Objects.requireNonNull(mode);
        if (nonce == null || nonce.length != 32 || expiresAtMillis <= 0)
            throw new IllegalArgumentException("Invalid device challenge");
        nonce = nonce.clone();
    }

    public String pairing(boolean replacement) {
        int offset = replacement ? 4 : 0;
        long number = Integer.toUnsignedLong(ByteBuffer.wrap(nonce, offset, 4).getInt());
        return String.format(java.util.Locale.ROOT, "%06d", number % 1_000_000);
    }

    public static DeviceChallenge create(String serverFingerprint, UUID accountId, Mode mode, long expiresAtMillis) {
        byte[] nonce = new byte[32];
        RANDOM.nextBytes(nonce);
        return new DeviceChallenge(serverFingerprint, accountId, UUID.randomUUID(), nonce, mode, expiresAtMillis);
    }

    @Override public byte[] nonce() { return nonce.clone(); }

    @Override public boolean equals(Object other) {
        return other instanceof DeviceChallenge value && accountId.equals(value.accountId)
                && connectionId.equals(value.connectionId) && serverFingerprint.equals(value.serverFingerprint)
                && mode == value.mode && expiresAtMillis == value.expiresAtMillis && Arrays.equals(nonce, value.nonce);
    }

    @Override public int hashCode() {
        return 31 * Objects.hash(serverFingerprint, accountId, connectionId, mode, expiresAtMillis) + Arrays.hashCode(nonce);
    }

    byte[] encode() {
        ByteBuffer out = ByteBuffer.allocate(WIRE_BYTES);
        out.put((byte) VERSION).put(HEX.parseHex(serverFingerprint));
        putUuid(out, accountId);
        putUuid(out, connectionId);
        out.put(nonce).put((byte) mode.wire).putLong(expiresAtMillis);
        return out.array();
    }

    static DeviceChallenge decode(byte[] encoded) {
        if (encoded.length != WIRE_BYTES || encoded[0] != VERSION)
            throw new IllegalArgumentException("Unsupported device challenge");
        ByteBuffer in = ByteBuffer.wrap(encoded, 1, encoded.length - 1);
        byte[] fingerprint = new byte[32];
        in.get(fingerprint);
        UUID accountId = new UUID(in.getLong(), in.getLong());
        UUID connectionId = new UUID(in.getLong(), in.getLong());
        byte[] nonce = new byte[32];
        in.get(nonce);
        return new DeviceChallenge(HEX.formatHex(fingerprint), accountId, connectionId, nonce,
                Mode.decode(Byte.toUnsignedInt(in.get())), in.getLong());
    }

    private static void putUuid(ByteBuffer out, UUID id) {
        out.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
    }

    static boolean hasSpkiEncoding(byte[] key) {
        return key != null && key.length == PUBLIC_KEY_BYTES
                && Arrays.equals(key, 0, SPKI_PREFIX.length, SPKI_PREFIX, 0, SPKI_PREFIX.length);
    }

    /** All fields have fixed widths. UUIDs, the protocol number and the deadline use network byte order. */
    public byte[] signingBytes(byte[] publicKey) {
        if (!hasSpkiEncoding(publicKey)) throw new IllegalArgumentException("Invalid Ed25519 SPKI");
        return ByteBuffer.allocate(DOMAIN.length + WIRE_BYTES + PUBLIC_KEY_BYTES)
                .put(DOMAIN).put(encode()).put(publicKey).array();
    }

    public boolean verify(byte[] publicKey, byte[] signature) {
        if (!hasSpkiEncoding(publicKey) || signature == null || signature.length != SIGNATURE_BYTES) return false;
        return AccountLibraries.BACKEND.verifySignature(publicKey, SPKI_PREFIX.length, signature, signingBytes(publicKey));
    }
}
