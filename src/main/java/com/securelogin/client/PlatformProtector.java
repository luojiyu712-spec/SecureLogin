package com.securelogin.client;

import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Locale;

/** Local wrapping only. Opening an existing blob must never provision a replacement key. */
interface PlatformProtector {
    int ANDROID = 0x534c4b11;
    int LINUX = 0x534c4b12;
    int MAC = 0x534c4b13;

    int format();
    byte[] protect(byte[] secret, byte[] scope) throws GeneralSecurityException, IOException;
    byte[] unprotect(byte[] blob, byte[] scope) throws GeneralSecurityException, IOException;
    DeviceKeyStore.Protection protection(byte[] blob) throws GeneralSecurityException, IOException;

    record Opened(byte[] secret, DeviceKeyStore.Protection protection) {}

    default Opened open(byte[] blob, byte[] scope) throws GeneralSecurityException, IOException {
        var mode = protection(blob);
        return new Opened(unprotect(blob, scope), mode);
    }

    @FunctionalInterface
    interface Wrapper {
        byte[] wrap(byte[] secret, byte[] scope) throws GeneralSecurityException, IOException;
    }

    // Select before exporting any private material. No wrapper means leave the current file alone.
    default Wrapper wrapperFor(DeviceKeyStore.Protection previous, boolean upgrading) {
        if (upgrading && previous != DeviceKeyStore.Protection.FILE) return null;
        return this::protect;
    }

    static PlatformProtector current(Path directory) {
        String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (DeviceStorage.android(name, System.getenv())) return new AndroidDeviceProtector(directory);
        if (name.equals("linux")) return new LinuxDeviceProtector();
        if (name.contains("mac") || name.equals("darwin")) return new MacDeviceProtector();
        return null;
    }

    static boolean known(int format) {
        return format == ANDROID || format == LINUX || format == MAC;
    }
}
