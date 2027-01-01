package com.securelogin.client;

import com.sun.jna.platform.win32.Crypt32Util;
import java.io.IOException;
import java.util.Arrays;

import static com.sun.jna.platform.win32.WinCrypt.CRYPTPROTECT_LOCAL_MACHINE;
import static com.sun.jna.platform.win32.WinCrypt.CRYPTPROTECT_UI_FORBIDDEN;

/** A per-user DPAPI envelope over either a TPM ciphertext or a machine DPAPI blob. */
final class WindowsDeviceProtection {
    interface HardwareKey {
        byte[] wrap(byte[] secret) throws IOException;
        byte[] unwrap(byte[] ciphertext) throws IOException;
    }

    private static final byte TPM = 1;
    private static final byte MACHINE = 2;
    private final HardwareKey hardware;

    WindowsDeviceProtection(HardwareKey hardware) {
        this.hardware = hardware;
    }

    // Include the storage mode in DPAPI's authenticated context so a changed header
    // cannot select a weaker provider. The scope also binds the server and account.
    private static byte[] entropy(byte[] scope, byte mode) {
        byte[] result = Arrays.copyOf(scope, scope.length + 1);
        result[scope.length] = mode;
        return result;
    }

    byte[] protect(byte[] secret, byte[] scope) throws IOException {
        try {
            return protectWithTpm(secret, scope);
        } catch (WindowsTpm.Unavailable unavailable) {
            return forUser(secret, scope, MACHINE);
        }
    }

    byte[] protectWithTpm(byte[] secret, byte[] scope) throws IOException {
        return forUser(secret, scope, TPM);
    }

    // A damaged archive is not a login key. Use a separate purpose and a marker
    // for an empty input, which some Windows providers cannot encrypt directly.
    byte[] protectArchive(byte[] original, byte[] scope) throws IOException {
        byte[] purpose = entropy(scope, (byte) 3);
        byte[] framed = Arrays.copyOf(original, original.length + 1);
        framed[original.length] = 1;
        try {
            byte[] archive = forUser(framed, purpose, MACHINE);
            byte[] verified = unprotect(archive, purpose);
            try {
                if (!Arrays.equals(framed, verified)) throw new IOException("Damaged file archive mismatch");
                return archive;
            } finally {
                clear(verified);
            }
        } finally {
            clear(framed);
            clear(purpose);
        }
    }

    private byte[] forUser(byte[] secret, byte[] scope, byte mode) throws IOException {
        byte[] inner = mode == TPM ? hardware.wrap(secret) : encrypt(secret, scope, CRYPTPROTECT_LOCAL_MACHINE);
        byte[] context = null;
        byte[] encrypted = null;
        try {
            context = entropy(scope, mode);
            encrypted = encrypt(inner, context, 0);
            byte[] result = new byte[encrypted.length + 1];
            result[0] = mode;
            System.arraycopy(encrypted, 0, result, 1, encrypted.length);
            return result;
        } finally {
            // A provider may return its input. The caller still owns both input arrays.
            if (inner != secret && inner != scope) clear(inner);
            clear(context);
            clear(encrypted);
        }
    }

    boolean usesMachineDpapi(byte[] data) {
        return data.length > 0 && data[0] == MACHINE;
    }

    byte[] unprotect(byte[] data, byte[] scope) throws IOException {
        if (data.length < 2 || (data[0] != TPM && data[0] != MACHINE))
            throw new IOException("Unknown Windows device protection");
        byte mode = data[0];
        byte[] encrypted = Arrays.copyOfRange(data, 1, data.length);
        byte[] context = null;
        byte[] inner;
        try {
            context = entropy(scope, mode);
            inner = decrypt(encrypted, context);
        } finally {
            clear(encrypted);
            clear(context);
        }
        byte[] secret = null;
        try {
            // A failed TPM read can never fall through to machine DPAPI.
            secret = mode == TPM ? hardware.unwrap(inner) : decrypt(inner, scope);
            return secret;
        } finally {
            if (inner != secret) clear(inner);
        }
    }

    private static void clear(byte[] temporary) {
        if (temporary != null) Arrays.fill(temporary, (byte) 0);
    }

    private static byte[] encrypt(byte[] data, byte[] context, int flags) throws IOException {
        try {
            return Crypt32Util.cryptProtectData(data, context, flags | CRYPTPROTECT_UI_FORBIDDEN, "SecureLogin", null);
        } catch (RuntimeException | LinkageError failure) {
            throw new IOException("Windows could not protect the device key", failure);
        }
    }

    private static byte[] decrypt(byte[] data, byte[] context) throws IOException {
        try {
            return Crypt32Util.cryptUnprotectData(data, context, CRYPTPROTECT_UI_FORBIDDEN, null);
        } catch (RuntimeException | LinkageError failure) {
            throw new IOException("Windows could not unlock the device key", failure);
        }
    }
}
