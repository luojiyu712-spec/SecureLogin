package com.securelogin.client;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.WString;
import com.sun.jna.ptr.PointerByReference;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;
import java.util.UUID;
import org.junit.Assume;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class WindowsTpmTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void rejectsInvalidSizesBeforeTouchingTheProvider() {
        var tpm = new WindowsTpm("SecureLogin.Test." + UUID.randomUUID());
        assertThrows(IOException.class, () -> tpm.wrap(new byte[0]));
        assertThrows(IOException.class, () -> tpm.wrap(new byte[191]));
        assertThrows(IOException.class, () -> tpm.unwrap(new byte[255]));
        assertThrows(IOException.class, () -> tpm.unwrap(new byte[257]));
    }

    @Test public void onlyTheOriginalTpmKeyCanOpenTheCiphertext() throws Exception {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"));
        try {
            WindowsTpm.requireTpm2();
        } catch (WindowsTpm.Unavailable e) {
            if (Boolean.getBoolean("securelogin.requireTpm")) throw e;
            Assume.assumeNoException(e);
        }
        try (TestKey first = new TestKey(); TestKey other = new TestKey()) {
            byte[] input = new byte[48];
            new SecureRandom().nextBytes(input);
            byte[] wrapped;
            try {
                wrapped = first.tpm().wrap(input);
            } catch (WindowsTpm.Unavailable e) {
                if (Boolean.getBoolean("securelogin.requireTpm")) throw e;
                Assume.assumeNoException(e);
                return;
            }
            assertEquals(256, wrapped.length);
            assertArrayEquals(input, first.tpm().unwrap(wrapped));
            assertFalse(Arrays.equals(wrapped, first.tpm().wrap(input)));
            assertThrows(IOException.class, () -> other.tpm().unwrap(wrapped));
            assertFalse(other.exists());
            byte[] differentKey = other.tpm().wrap(input);
            assertArrayEquals(input, other.tpm().unwrap(differentKey));
            assertThrows(IOException.class, () -> other.tpm().unwrap(wrapped));
            assertArrayEquals(input, first.tpm().unwrap(wrapped));
            verifyDeviceFile(first, other);
        }
    }

    private void verifyDeviceFile(TestKey original, TestKey other) throws Exception {
        Path root = folder.getRoot().toPath().resolve("devices");
        String server = "51".repeat(32);
        UUID account = UUID.randomUUID();
        Path file = root.resolve(server).resolve(account + ".device");
        byte[] expected = original.store(root).loadOrCreate(server, account).getPublic().getEncoded();
        byte[] saved = Files.readAllBytes(file);
        assertArrayEquals(expected, original.store(root).loadOrCreate(server, account).getPublic().getEncoded());
        assertThrows(DeviceKeyStore.Locked.class, () -> other.store(root).loadOrCreate(server, account));
        assertArrayEquals(saved, Files.readAllBytes(file));
        assertArrayEquals(expected, original.store(root).loadOrCreate(server, account).getPublic().getEncoded());
    }

    // Keep the delete operation out of production code. Each scope owns only its unique test name.
    private interface Cleanup extends WindowsTpm.Cng {
        Cleanup API = Native.load("ncrypt", Cleanup.class, Map.of(Library.OPTION_OPEN_FLAGS, 0x800));
        int NCryptDeleteKey(Pointer key, int flags);
    }

    private static final class TestKey implements AutoCloseable {
        private final String name = "SecureLogin.Test." + UUID.randomUUID();
        private final Pointer provider;

        TestKey() {
            var ref = new PointerByReference();
            int result = Cleanup.API.NCryptOpenStorageProvider(ref, new WString("Microsoft Platform Crypto Provider"), 0);
            if (!Boolean.getBoolean("securelogin.requireTpm")) Assume.assumeTrue(result == 0);
            assertEquals(0, result);
            provider = ref.getValue();
            try {
                assertFalse(exists());
            } catch (RuntimeException | Error e) {
                Cleanup.API.NCryptFreeObject(provider);
                throw e;
            }
        }

        WindowsTpm tpm() { return new WindowsTpm(name); }

        DeviceKeyStore store(Path root) {
            return new DeviceKeyStore(root, new WindowsDeviceProtection(tpm()));
        }

        private Pointer open() {
            var key = new PointerByReference();
            int result = Cleanup.API.NCryptOpenKey(provider, key, new WString(name), 0, 0x40);
            if (result == 0x80090016) return null; // NTE_BAD_KEYSET
            assertEquals(0, result);
            return key.getValue();
        }

        boolean exists() {
            Pointer key = open();
            if (key == null) return false;
            assertEquals(0, Cleanup.API.NCryptFreeObject(key));
            return true;
        }

        @Override public void close() {
            try {
                Pointer key = open();
                if (key != null) {
                    int result = Cleanup.API.NCryptDeleteKey(key, 0);
                    if (result != 0) Cleanup.API.NCryptFreeObject(key);
                    assertEquals("Could not remove temporary " + name, 0, result);
                    assertFalse(exists());
                }
            } finally {
                assertEquals(0, Cleanup.API.NCryptFreeObject(provider));
            }
        }
    }
}
