package com.securelogin.client;

import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.*;

public class TpmSignatureCheckTest {
    private record Proof(byte[] blob, byte[] challenge, byte[] signature) {}

    private static KeyPair generate() throws GeneralSecurityException {
        var generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static void coordinate(byte[] blob, int offset, BigInteger value) {
        byte[] encoded = value.toByteArray();
        int length = Math.min(32, encoded.length);
        System.arraycopy(encoded, encoded.length - length, blob, offset + 32 - length, length);
    }

    private static byte[] publicBlob(KeyPair pair) {
        byte[] blob = Arrays.copyOf(new byte[]{'E', 'C', 'S', '1', 32, 0, 0, 0}, 72);
        var point = ((ECPublicKey) pair.getPublic()).getW();
        coordinate(blob, 8, point.getAffineX());
        coordinate(blob, 40, point.getAffineY());
        return blob;
    }

    private static Proof proof() throws GeneralSecurityException {
        var pair = generate();
        byte[] challenge = new byte[32];
        new SecureRandom().nextBytes(challenge);
        var signer = Signature.getInstance("SHA256withECDSAinP1363Format");
        signer.initSign(pair.getPrivate());
        signer.update(challenge);
        return new Proof(publicBlob(pair), challenge, signer.sign());
    }

    @Test public void acceptsP256PublicBlobAndP1363Signature() throws Exception {
        var p = proof();
        assertEquals(64, p.signature.length);
        assertTrue(TpmSignatureCheck.verify(p.blob, p.challenge, p.signature));
    }

    @Test public void rejectsOtherChallengeOrKey() throws Exception {
        var p = proof();
        byte[] other = p.challenge.clone();
        other[0] ^= 1;
        assertFalse(TpmSignatureCheck.verify(p.blob, other, p.signature));
        assertFalse(TpmSignatureCheck.verify(publicBlob(generate()), p.challenge, p.signature));
    }

    @Test public void rejectsIncorrectMagicCoordinateSizeAndLengths() throws Exception {
        var p = proof();
        for (int index : new int[]{0, 3, 4, 7}) {
            byte[] invalid = p.blob.clone();
            invalid[index] ^= 1;
            assertFalse(TpmSignatureCheck.verify(invalid, p.challenge, p.signature));
        }
        for (int delta : new int[]{-1, 1}) {
            assertFalse(TpmSignatureCheck.verify(Arrays.copyOf(p.blob, 72 + delta), p.challenge, p.signature));
            assertFalse(TpmSignatureCheck.verify(p.blob, Arrays.copyOf(p.challenge, 32 + delta), p.signature));
            assertFalse(TpmSignatureCheck.verify(p.blob, p.challenge, Arrays.copyOf(p.signature, 64 + delta)));
        }
    }

    @Test public void repeatsRealWindowsTpmSigningWithIndependentEphemeralKeys() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        try {
            WindowsTpm.checkSigning();
        } catch (WindowsTpm.Unavailable unavailable) {
            if (Boolean.getBoolean("securelogin.requireTpm")) throw unavailable;
            Assume.assumeNoException(unavailable);
            return;
        }
        WindowsTpm.checkSigning();
    }
}
