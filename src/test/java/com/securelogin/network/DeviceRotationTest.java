package com.securelogin.network;

import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

public class DeviceRotationTest {
    private final UUID nonce = UUID.randomUUID();
    private final UUID account = UUID.randomUUID();
    private final UUID device = UUID.randomUUID();

    @Test public void replacementProofIsBoundToThisRequestAccountAndDevice() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String value = DeviceRotation.sign(nonce, account, device, pair);
        assertEquals(144, value.length());
        assertArrayEquals(pair.getPublic().getEncoded(), DeviceRotation.verify(nonce, account, device, value));
        assertThrows(SecurityException.class, () -> DeviceRotation.verify(UUID.randomUUID(), account, device, value));
        assertThrows(SecurityException.class, () -> DeviceRotation.verify(nonce, UUID.randomUUID(), device, value));
        assertThrows(SecurityException.class, () -> DeviceRotation.verify(nonce, account, UUID.randomUUID(), value));
    }

    @Test public void rejectsInvalidEncodingTruncationAndDamagedProofs() throws Exception {
        var pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String value = DeviceRotation.sign(nonce, account, device, pair);
        for (String invalid : new String[]{null, "", value.substring(1), value + "=", "!".repeat(144)}) {
            assertThrows(SecurityException.class, () -> DeviceRotation.verify(nonce, account, device, invalid));
        }
        for (int index : new int[]{0, 44, 107}) {
            byte[] bytes = Base64.getUrlDecoder().decode(value);
            bytes[index] ^= 1;
            var changed = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
            assertThrows(SecurityException.class, () -> DeviceRotation.verify(nonce, account, device, changed));
        }
    }

    @Test public void rotationIsAppendedWithoutChangingExistingActionNumbers() {
        assertEquals(15, Center.Action.DELETE_DEVICE.ordinal());
        assertEquals(16, Center.Action.SIGN_OUT_OTHERS.ordinal());
        assertEquals(17, Center.Action.ROTATE_KEY.ordinal());
        assertTrue(Center.Action.ROTATE_KEY.needsPassword());
    }
}
