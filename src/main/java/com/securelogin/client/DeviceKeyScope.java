package com.securelogin.client;

import java.security.KeyPair;
import java.security.PrivateKey;
import java.util.ArrayList;
import javax.security.auth.DestroyFailedException;

/** Owns only keys generated or decoded during a single local device operation. */
final class DeviceKeyScope implements AutoCloseable {
    private final ArrayList<PrivateKey> keys = new ArrayList<>(3);

    KeyPair own(KeyPair pair) {
        keys.add(pair.getPrivate());
        return pair;
    }

    @Override public void close() {
        for (PrivateKey key : keys) {
            try {
                key.destroy();
            } catch (DestroyFailedException | RuntimeException unsupported) {
                // Some JCA providers only implement Destroyable's throwing default.
                // Cleanup must not prevent delivery of a valid proof or hide the original failure.
            }
        }
        keys.clear();
    }
}
