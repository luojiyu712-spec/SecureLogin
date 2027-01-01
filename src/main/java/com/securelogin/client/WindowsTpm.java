package com.securelogin.client;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.Structure;
import com.sun.jna.WString;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Map;

/** A per-user RSA wrapping key held by the Windows TPM provider. */
final class WindowsTpm implements WindowsDeviceProtection.HardwareKey {
    private static final int RSA_BYTES = 256;
    private static final int MAX_INPUT = RSA_BYTES - 2 * 32 - 2; // OAEP SHA-256
    private static final int NCRYPT_PAD_OAEP_FLAG = 4;
    private static final int NCRYPT_SILENT_FLAG = 0x40;
    private static final int NCRYPT_IMPL_HARDWARE_FLAG = 1;
    private static final int NTE_EXISTS = 0x8009000f;
    private static final int NTE_BAD_KEYSET = 0x80090016;
    private static final int TPM_VERSION_20 = 2;
    private static final Map<String, Integer> SYSTEM32 = Map.of(Library.OPTION_OPEN_FLAGS, 0x800);
    private final String keyName;

    static final class Unavailable extends IOException {
        Unavailable(String message) { super(message); }
    }

    WindowsTpm(String keyName) {
        if (keyName.isBlank() || keyName.indexOf(0) >= 0) throw new IllegalArgumentException("Invalid key name");
        this.keyName = keyName;
    }

    /** Optional local diagnostic. A null key name asks CNG for an ephemeral key.
     * Never reuse the RSA wrapping key, persist a name, or fall back to software. */
    static void checkSigning() throws IOException, GeneralSecurityException {
        byte[] challenge = new byte[32];
        new SecureRandom().nextBytes(challenge);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(challenge);
        try (Handle provider = provider()) {
            var ref = new PointerByReference();
            check(Cng.API.NCryptCreatePersistedKey(provider.value, ref, new WString("ECDSA_P256"), null, 0, 0),
                    "create signing test key");
            try (Handle key = new Handle(ref.getValue())) {
                check(Cng.API.NCryptFinalizeKey(key.value, NCRYPT_SILENT_FLAG), "finalize signing test key");
                // The platform provider can report Length=0 on an unnamed ECC key.
                // Check the curve and coordinate size on its exported public blob below.
                if (property(key.value, "Export Policy") != 0)
                    throw new IOException("Unexpected signing test key policy");
                byte[] publicBlob = new byte[72];
                var length = new IntByReference();
                check(Cng.API.NCryptExportKey(key.value, null, new WString("ECCPUBLICBLOB"), null,
                        publicBlob, publicBlob.length, length, NCRYPT_SILENT_FLAG), "export test public key");
                if (length.getValue() != publicBlob.length) throw new IOException("Unexpected test public key length");
                byte[] signature = new byte[64];
                check(Cng.API.NCryptSignHash(key.value, null, digest, digest.length, signature,
                        signature.length, length, NCRYPT_SILENT_FLAG), "test signature");
                if (length.getValue() != signature.length || !TpmSignatureCheck.verify(publicBlob, challenge, signature))
                    throw new GeneralSecurityException("TPM test signature did not verify");
            }
        }
    }

    @Override public byte[] wrap(byte[] secret) throws IOException {
        if (secret.length == 0 || secret.length > MAX_INPUT) throw new IOException("Invalid TPM input size");
        return crypt(secret, true);
    }

    @Override public byte[] unwrap(byte[] wrapped) throws IOException {
        if (wrapped.length != RSA_BYTES) throw new IOException("Invalid TPM ciphertext size");
        try {
            return crypt(wrapped, false);
        } catch (Unavailable e) {
            throw new IOException("TPM required for this device key", e);
        }
    }

    private byte[] crypt(byte[] data, boolean wrapping) throws IOException {
        try (Handle provider = provider(); Handle key = key(provider.value, new WString(keyName), wrapping)) {
            if (property(key.value, "Length") != 8 * RSA_BYTES || property(key.value, "Export Policy") != 0)
                throw new IOException("Unexpected TPM key policy");
            try (Memory input = new Memory(data.length); Memory output = new Memory(RSA_BYTES)) {
                try {
                    input.write(0, data, 0, data.length);
                    var length = new IntByReference();
                    int flags = NCRYPT_PAD_OAEP_FLAG | NCRYPT_SILENT_FLAG;
                    var padding = new Oaep();
                    if (wrapping) {
                        check(Cng.API.NCryptEncrypt(key.value, input, data.length, padding, output, RSA_BYTES, length, flags), "encrypt");
                    } else {
                        check(Cng.API.NCryptDecrypt(key.value, input, data.length, padding, output, RSA_BYTES, length, flags), "decrypt");
                    }
                    int size = length.getValue();
                    if (wrapping ? size != RSA_BYTES : size < 1 || size > MAX_INPUT)
                        throw new IOException("Invalid TPM output size");
                    return output.getByteArray(0, size);
                } finally {
                    input.clear();
                    output.clear();
                }
            }
        } catch (LinkageError | RuntimeException e) {
            throw new IOException("Cannot use Windows TPM provider", e);
        }
    }

    static void requireTpm2() throws IOException {
        // Avoid creating a key on TPM 1.2 devices which cannot decrypt RSA OAEP with SHA-256.
        int[] info = {TPM_VERSION_20, 0, 0, 0}; // TPM_DEVICE_INFO
        try {
            check(Tbs.API.Tbsi_GetDeviceInfo(info.length * Integer.BYTES, info), "query version");
        } catch (UnsatisfiedLinkError | NoClassDefFoundError missingTbs) {
            // Some Windows installations have DPAPI but no TPM Base Services API.
            throw new Unavailable("TPM Base Services unavailable");
        }
        if (info[1] != TPM_VERSION_20) throw new Unavailable("TPM 2.0 required");
    }

    private static Handle provider() throws IOException {
        requireTpm2();
        var ref = new PointerByReference();
        check(Cng.API.NCryptOpenStorageProvider(ref, new WString("Microsoft Platform Crypto Provider"), 0), "open provider");
        var provider = new Handle(ref.getValue());
        try {
            if ((property(provider.value, "Impl Type") & NCRYPT_IMPL_HARDWARE_FLAG) == 0)
                throw new Unavailable("TPM hardware unavailable");
            return provider;
        } catch (IOException | RuntimeException | Error e) {
            provider.close();
            throw e;
        }
    }

    private static Handle key(Pointer provider, WString name, boolean create) throws IOException {
        if (create) return openOrCreate(provider, name);
        // Each reader owns its provider and key handles. A read-only inspection
        // must not hold the creation monitor while waiting on the native provider.
        var ref = new PointerByReference();
        check(Cng.API.NCryptOpenKey(provider, ref, name, 0, NCRYPT_SILENT_FLAG), "open key");
        return new Handle(ref.getValue());
    }

    private static synchronized Handle openOrCreate(Pointer provider, WString name) throws IOException {
        var ref = new PointerByReference();
        int result = Cng.API.NCryptOpenKey(provider, ref, name, 0, NCRYPT_SILENT_FLAG);
        if (result != NTE_BAD_KEYSET) {
            check(result, "open key");
            return new Handle(ref.getValue());
        }
        // No machine or overwrite flag. A concurrent launcher may win during creation or finalization.
        result = Cng.API.NCryptCreatePersistedKey(provider, ref, new WString("RSA"), name, 0, 0);
        if (result != NTE_EXISTS) {
            check(result, "create key");
            try (Handle pending = new Handle(ref.getValue())) {
                check(Cng.API.NCryptSetProperty(pending.value, new WString("Length"), new IntByReference(8 * RSA_BYTES), 4, 0), "set length");
                result = Cng.API.NCryptFinalizeKey(pending.value, NCRYPT_SILENT_FLAG);
                if (result != NTE_EXISTS) check(result, "finalize key");
            }
        }
        check(Cng.API.NCryptOpenKey(provider, ref, name, 0, NCRYPT_SILENT_FLAG), "reopen key");
        return new Handle(ref.getValue());
    }

    private static int property(Pointer handle, String name) throws IOException {
        var value = new IntByReference();
        var size = new IntByReference();
        check(Cng.API.NCryptGetProperty(handle, new WString(name), value, 4, size, NCRYPT_SILENT_FLAG), "get " + name);
        if (size.getValue() != 4) throw new IOException("Invalid TPM property size");
        return value.getValue();
    }

    private static void check(int status, String operation) throws IOException {
        if (status == 0) return;
        String message = "Windows TPM " + operation + " failed (0x" + Integer.toHexString(status) + ")";
        // Allow DPAPI only for absent/unready providers or unsupported operations.
        // Permission, policy, corruption, lockout and unknown errors fail closed.
        switch (status) {
            case 0x80090013, 0x80090029, 0x80090030, 0x80090035, // NTE_BAD_PROVIDER, NOT_SUPPORTED, DEVICE_NOT_READY, DEVICE_NOT_FOUND
                 0x8028400f, 0x80284010, // TBS_E_TPM_NOT_FOUND, TBS_E_SERVICE_DISABLED
                 0x80290401, 0x80290405, 0x8029041d -> throw new Unavailable(message); // PCP not ready / unsupported
            default -> throw new IOException(message);
        }
    }

    private record Handle(Pointer value) implements AutoCloseable {
        @Override public void close() { Cng.API.NCryptFreeObject(value); }
    }

    @Structure.FieldOrder({"algorithm", "label", "labelSize"})
    public static final class Oaep extends Structure {
        public WString algorithm = new WString("SHA256");
        public Pointer label;
        public int labelSize;
    }

    private interface Tbs extends StdCallLibrary {
        Tbs API = Native.load("tbs", Tbs.class, SYSTEM32);
        int Tbsi_GetDeviceInfo(int size, int[] info);
    }

    interface Cng extends StdCallLibrary {
        Cng API = Native.load("ncrypt", Cng.class, SYSTEM32);
        int NCryptOpenStorageProvider(PointerByReference result, WString name, int flags);
        int NCryptOpenKey(Pointer provider, PointerByReference result, WString name, int legacy, int flags);
        int NCryptCreatePersistedKey(Pointer provider, PointerByReference result, WString algorithm, WString name, int legacy, int flags);
        int NCryptSetProperty(Pointer handle, WString name, IntByReference value, int size, int flags);
        int NCryptGetProperty(Pointer handle, WString name, IntByReference value, int size, IntByReference result, int flags);
        int NCryptFinalizeKey(Pointer key, int flags);
        int NCryptExportKey(Pointer key, Pointer exportKey, WString type, Pointer params,
                           byte[] output, int capacity, IntByReference size, int flags);
        int NCryptSignHash(Pointer key, Pointer padding, byte[] hash, int length,
                          byte[] signature, int capacity, IntByReference size, int flags);
        int NCryptEncrypt(Pointer key, Pointer input, int length, Oaep padding, Pointer output, int capacity, IntByReference size, int flags);
        int NCryptDecrypt(Pointer key, Pointer input, int length, Oaep padding, Pointer output, int capacity, IntByReference size, int flags);
        int NCryptFreeObject(Pointer handle);
    }
}
