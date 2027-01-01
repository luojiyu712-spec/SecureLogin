package com.securelogin.client;

import java.io.IOException;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.util.UUID;
import javax.security.auth.DestroyFailedException;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class DeviceKeyScopeTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    private static final class TestKey implements PrivateKey {
        final boolean supported;
        int attempts;
        TestKey(boolean supported) { this.supported = supported; }
        @Override public void destroy() throws DestroyFailedException {
            attempts++;
            if (!supported) throw new DestroyFailedException();
        }
        @Override public String getAlgorithm() { return "test"; }
        @Override public String getFormat() { return null; }
        @Override public byte[] getEncoded() { throw new AssertionError("Cleanup must not export a key"); }
    }

    @Test public void unsupportedDestructionDoesNotBlockOtherKeysOrMaskOperationFailure() {
        var unsupported = new TestKey(false);
        var supported = new TestKey(true);
        var scope = new DeviceKeyScope();
        var problem = new IOException("Test failure");
        assertSame(problem, assertThrows(IOException.class, () -> {
            try (scope) {
                scope.own(new KeyPair(null, unsupported));
                scope.own(new KeyPair(null, supported));
                throw problem;
            }
        }));
        scope.close();
        assertEquals(1, unsupported.attempts);
        assertEquals(1, supported.attempts);
    }

    @Test public void successfulScopeReleasesAllLocalKeys() {
        var one = new TestKey(true);
        var two = new TestKey(true);
        try (var scope = new DeviceKeyScope()) {
            scope.own(new KeyPair(null, one));
            scope.own(new KeyPair(null, two));
            assertEquals(0, one.attempts + two.attempts);
        }
        assertEquals(1, one.attempts);
        assertEquals(1, two.attempts);
    }

    @Test public void clearsEncodedKeysBeforeReadbackAndAfterFailedDecoding() throws Exception {
        Assume.assumeTrue(java.io.File.separatorChar == '\\');
        // This synthetic wrapping provider only observes the lifetime of store-owned buffers.
        var provider = new WindowsDeviceProtection.HardwareKey() {
            byte[] encoded, opened;
            boolean invalid;
            @Override public byte[] wrap(byte[] input) {
                encoded = input;
                return input.clone();
            }
            @Override public byte[] unwrap(byte[] ciphertext) {
                assertArrayEquals(new byte[encoded.length], encoded);
                opened = invalid ? new byte[] {1, 2, 3} : ciphertext.clone();
                return opened;
            }
        };
        var root = folder.getRoot().toPath().resolve("devices");
        var store = new DeviceKeyStore(root, new WindowsDeviceProtection(provider));
        String server = "cb".repeat(32);
        UUID account = UUID.randomUUID();
        var first = DeviceProofs.active(store, server, account);
        assertArrayEquals(new byte[provider.opened.length], provider.opened);
        var file = root.resolve(server).resolve(account + ".device");
        byte[] saved = Files.readAllBytes(file);
        provider.invalid = true;
        assertThrows(GeneralSecurityException.class, () -> DeviceProofs.active(store, server, account));
        assertArrayEquals(new byte[3], provider.opened);
        assertArrayEquals(saved, Files.readAllBytes(file));
        provider.invalid = false;
        assertArrayEquals(first.key(), DeviceProofs.active(store, server, account).key());
    }
}
