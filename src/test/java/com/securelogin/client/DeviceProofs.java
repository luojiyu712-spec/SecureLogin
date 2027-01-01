package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import com.securelogin.network.DeviceRotation;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.UUID;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Verify every successful store operation using the same verifiers as the server. */
final class DeviceProofs {
    private DeviceProofs() {}

    static DeviceKeyStore.LoginProof active(DeviceKeyStore store, String server, UUID account)
            throws IOException, GeneralSecurityException {
        try {
            return login(store, server, account, DeviceKeyStore.Source.ACTIVE, null);
        } catch (DeviceKeyStore.PendingChoice choice) {
            return login(store, server, account, DeviceKeyStore.Source.ORIGINAL, choice);
        }
    }

    static DeviceKeyStore.PendingChoice prompt(DeviceKeyStore store, String server, UUID account) {
        return assertThrows(DeviceKeyStore.PendingChoice.class,
                () -> login(store, server, account, DeviceKeyStore.Source.ACTIVE, null));
    }

    static DeviceKeyStore.LoginProof pending(DeviceKeyStore store, String server, UUID account)
            throws IOException, GeneralSecurityException {
        return login(store, server, account, DeviceKeyStore.Source.PENDING, prompt(store, server, account));
    }

    static DeviceKeyStore.LoginProof recover(DeviceKeyStore store, String server, UUID account, DeviceKeyStore.Locked observed)
            throws IOException, GeneralSecurityException {
        return login(store, server, account, DeviceKeyStore.Source.RECOVER, observed);
    }

    static DeviceKeyStore.LoginProof login(DeviceKeyStore store, String server, UUID account,
                                           DeviceKeyStore.Source source, DeviceKeyStore.ChoiceRequired observed)
            throws IOException, GeneralSecurityException {
        var challenge = DeviceChallenge.create(server, account, DeviceChallenge.Mode.LOGIN, System.currentTimeMillis() + 60_000);
        var signed = store.signLogin(challenge, source, observed);
        assertTrue("Login proof rejected for " + source, challenge.verify(signed.key(), signed.signature()));
        return signed;
    }

    static byte[] rotate(DeviceKeyStore store, String server, UUID account, byte[] current)
            throws IOException, GeneralSecurityException {
        UUID nonce = UUID.randomUUID(), device = UUID.randomUUID();
        var signed = store.signRotation(server, account, current, nonce, device);
        assertArrayEquals(signed.key(), DeviceRotation.verify(nonce, account, device, signed.proof()));
        return signed.key();
    }
}
