package com.securelogin.network;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeviceChallengeTest {
    private static final String PIN = "0123456789abcdef".repeat(4);
    private static final UUID ACCOUNT = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

    @Test public void canonicalFieldsHaveOneOrderedFixedWidthEncoding() {
        var hex = HexFormat.of();
        byte[] nonce = hex.parseHex("ee".repeat(32));
        var context = new DeviceChallenge(PIN, ACCOUNT, UUID.fromString("ffeeddcc-bbaa-9988-7766-554433221100"),
                nonce, DeviceChallenge.Mode.MIGRATE, 0x0102030405060708L);
        byte[] key = hex.parseHex("302a300506032b6570032100d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a");
        String expected = hex.formatHex("SecureLogin/device-proof\0".getBytes(StandardCharsets.US_ASCII))
                + "08" + PIN + "00112233445566778899aabbccddeeff" + "ffeeddccbbaa99887766554433221100"
                + "ee".repeat(32) + "04" + "0102030405060708" + hex.formatHex(key);
        nonce[0] = 0;
        context.nonce()[1] = 0;
        assertEquals(expected, hex.formatHex(context.signingBytes(key)));
        assertEquals(context, DeviceChallenge.decode(context.encode()));
    }

    @Test public void proofBindsContextAndDeviceKey() throws Exception {
        var generator = KeyPairGenerator.getInstance("Ed25519");
        var key = generator.generateKeyPair();
        byte[] pub = key.getPublic().getEncoded();
        var context = DeviceChallenge.create(PIN, ACCOUNT, DeviceChallenge.Mode.LOGIN, 1_900_000_000_000L);
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(context.signingBytes(pub));
        byte[] proof = signer.sign();
        assertTrue(context.verify(pub, proof));
        byte[] encoded = context.encode();
        // Change the TLS key digest, account, connection, nonce, purpose, and expiration independently.
        for (int index : new int[]{1, 33, 49, 65, 97, 105}) {
            byte[] changed = encoded.clone();
            if (index == 97) changed[index] = 2;
            else changed[index] ^= 1;
            assertFalse(DeviceChallenge.decode(changed).verify(pub, proof));
        }
        assertFalse(context.verify(generator.generateKeyPair().getPublic().getEncoded(), proof));
        assertFalse(context.verify(pub, Arrays.copyOf(proof, 63)));
        assertFalse(context.verify(pub, Arrays.copyOf(proof, 65)));
        proof[0] ^= 1;
        assertFalse(context.verify(pub, proof));
    }

    @Test public void rejectsUnsupportedVersionNoncanonicalSpkiAndInvalidPoints() throws Exception {
        var context = DeviceChallenge.create(PIN, ACCOUNT, DeviceChallenge.Mode.LOGIN, 100);
        byte[] encoded = context.encode();
        encoded[0] = 2;
        assertThrows(IllegalArgumentException.class, () -> DeviceChallenge.decode(encoded));
        assertThrows(IllegalArgumentException.class, () -> DeviceChallenge.decode(Arrays.copyOf(encoded, 99)));
        byte[] spki = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded();
        assertFalse(context.verify(Arrays.copyOf(spki, 45), new byte[64]));
        spki[7] ^= 1;
        assertThrows(IllegalArgumentException.class, () -> context.signingBytes(spki));
        spki[7] ^= 1;
        Arrays.fill(spki, 12, spki.length, (byte) 0);
        spki[12] = 1;
        assertFalse(context.verify(spki, new byte[64]));
    }

    @Test public void separateConnectionsReceiveIndependentIdentifiersAndNonces() {
        var a = DeviceChallenge.create(PIN, ACCOUNT, DeviceChallenge.Mode.LOGIN, 100);
        var b = DeviceChallenge.create(PIN, ACCOUNT, DeviceChallenge.Mode.LOGIN, 100);
        assertNotEquals(a.connectionId(), b.connectionId());
        assertFalse(Arrays.equals(a.nonce(), b.nonce()));
        assertEquals(32, a.nonce().length);
    }
}
