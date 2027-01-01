package com.securelogin.client;

import java.math.BigInteger;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.Arrays;

/** Verify the local CNG probe with Java, independently of the TPM provider. */
final class TpmSignatureCheck {
    // BCRYPT_ECDSA_PUBLIC_P256_MAGIC and cbKey (little endian), then X and Y (big endian).
    private static final byte[] HEADER = {'E', 'C', 'S', '1', 32, 0, 0, 0};

    static boolean verify(byte[] publicBlob, byte[] challenge, byte[] signature) throws GeneralSecurityException {
        if (publicBlob.length != 72 || challenge.length != 32 || signature.length != 64
                || !Arrays.equals(publicBlob, 0, HEADER.length, HEADER, 0, HEADER.length)) return false;
        var parameters = AlgorithmParameters.getInstance("EC");
        parameters.init(new ECGenParameterSpec("secp256r1"));
        var point = new ECPoint(new BigInteger(1, publicBlob, 8, 32), new BigInteger(1, publicBlob, 40, 32));
        var publicKey = KeyFactory.getInstance("EC").generatePublic(
                new ECPublicKeySpec(point, parameters.getParameterSpec(ECParameterSpec.class)));
        var verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
        verifier.initVerify(publicKey);
        verifier.update(challenge);
        return verifier.verify(signature);
    }

    private TpmSignatureCheck() {}
}
