package com.securelogin.client;

import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Platform;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.PointerByReference;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Arrays;

/** ECIES wrapping with a per-user P-256 key. The game identity remains Ed25519. */
final class MacDeviceProtector implements PlatformProtector {
    static final byte ENCLAVE = 1;
    static final byte KEYCHAIN = 2;
    private static final int DIGEST = 32;
    private static final int MAX_BLOB = 8192;
    private final Keys keys;

    interface Keys {
        byte[] crypt(byte mode, boolean encrypt, byte[] input) throws IOException, GeneralSecurityException;

        default byte[] encryptExisting(byte mode, byte[] input) throws IOException, GeneralSecurityException {
            return crypt(mode, true, input);
        }
    }

    private static final class NativeKeys implements Keys {
        @Override public byte[] crypt(byte mode, boolean encrypt, byte[] input) throws IOException {
            return nativeCrypt(mode, encrypt, input, encrypt);
        }

        @Override public byte[] encryptExisting(byte mode, byte[] input) throws IOException {
            return nativeCrypt(mode, true, input, false);
        }
    }

    static final class Unavailable extends IOException {
        Unavailable(String message) { super(message); }
    }

    MacDeviceProtector() { this(new NativeKeys()); }
    MacDeviceProtector(Keys keys) { this.keys = keys; }

    @Override public int format() { return MAC; }

    @Override public Wrapper wrapperFor(DeviceKeyStore.Protection previous, boolean upgrading) {
        if (previous == DeviceKeyStore.Protection.MAC_KEYCHAIN) {
            if (!upgrading) return this::rotateKeychain;
            // Only try the enclave. A second software wrap would just churn the file and backup.
            return (secret, scope) -> seal(ENCLAVE, secret, scope, true);
        }
        if (!upgrading && previous == DeviceKeyStore.Protection.MAC_ENCLAVE)
            return (secret, scope) -> seal(ENCLAVE, secret, scope, false);
        return PlatformProtector.super.wrapperFor(previous, upgrading);
    }

    // Only rotation of a verified Keychain identity can reuse its existing software key.
    private byte[] rotateKeychain(byte[] secret, byte[] scope) throws IOException, GeneralSecurityException {
        try {
            return verify(seal(ENCLAVE, secret, scope, true), secret, scope);
        } catch (DeviceKeyStore.Busy | java.io.InterruptedIOException busy) {
            throw busy;
        } catch (IOException | GeneralSecurityException | RuntimeException | LinkageError unavailable) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            return seal(KEYCHAIN, secret, scope, false);
        }
    }

    @Override public DeviceKeyStore.Protection protection(byte[] blob) throws IOException {
        if (blob == null || blob.length <= DIGEST + 1 || blob.length > MAX_BLOB)
            throw new IOException("Invalid macOS device envelope");
        return switch (blob[0]) {
            case ENCLAVE -> DeviceKeyStore.Protection.MAC_ENCLAVE;
            case KEYCHAIN -> DeviceKeyStore.Protection.MAC_KEYCHAIN;
            default -> throw new IOException("Unknown macOS device protection");
        };
    }

    private static byte[] context(byte mode, byte[] scope) throws GeneralSecurityException {
        if (scope == null || scope.length == 0) throw new GeneralSecurityException("Missing device scope");
        var hash = MessageDigest.getInstance("SHA-256");
        hash.update(mode);
        return hash.digest(scope);
    }

    @Override public byte[] protect(byte[] secret, byte[] scope) throws IOException, GeneralSecurityException {
        if (secret == null || secret.length == 0 || secret.length > MAX_BLOB - DIGEST - 1)
            throw new GeneralSecurityException("Invalid macOS device secret");
        byte[] blob;
        try {
            blob = seal(ENCLAVE, secret, scope, true);
        } catch (Unavailable unsupported) {
            blob = seal(KEYCHAIN, secret, scope, true);
        }
        return verify(blob, secret, scope);
    }

    private byte[] verify(byte[] blob, byte[] secret, byte[] scope) throws IOException, GeneralSecurityException {
        // Reopen by tag before handing anything to the file publisher. This also
        // detects a denied ACL or an unusable freshly generated persistent key.
        byte[] check = unprotect(blob, scope);
        try {
            if (!MessageDigest.isEqual(secret, check)) throw new GeneralSecurityException("macOS key check failed");
            return blob;
        } finally {
            Arrays.fill(check, (byte) 0);
        }
    }

    private byte[] seal(byte mode, byte[] secret, byte[] scope, boolean create) throws IOException, GeneralSecurityException {
        byte[] binding = context(mode, scope);
        byte[] input = Arrays.copyOf(binding, DIGEST + secret.length);
        try {
            System.arraycopy(secret, 0, input, DIGEST, secret.length);
            byte[] encrypted = create ? keys.crypt(mode, true, input) : keys.encryptExisting(mode, input);
            if (encrypted == null || encrypted.length <= input.length || encrypted.length >= MAX_BLOB)
                throw new IOException("Invalid macOS encrypted key length");
            byte[] blob = new byte[1 + encrypted.length];
            blob[0] = mode;
            System.arraycopy(encrypted, 0, blob, 1, encrypted.length);
            return blob;
        } finally {
            Arrays.fill(binding, (byte) 0);
            Arrays.fill(input, (byte) 0);
        }
    }

    @Override public byte[] unprotect(byte[] blob, byte[] scope) throws IOException, GeneralSecurityException {
        protection(blob);
        byte mode = blob[0];
        byte[] expected = context(mode, scope);
        byte[] input = Arrays.copyOfRange(blob, 1, blob.length);
        byte[] plain = null;
        byte[] actual = null;
        try {
            plain = keys.crypt(mode, false, input);
            if (plain == null || plain.length <= DIGEST || plain.length >= input.length)
                throw new GeneralSecurityException("Invalid macOS device plaintext");
            actual = Arrays.copyOf(plain, DIGEST);
            if (!MessageDigest.isEqual(expected, actual)) throw new GeneralSecurityException("Wrong macOS key context");
            return Arrays.copyOfRange(plain, DIGEST, plain.length);
        } finally {
            Arrays.fill(expected, (byte) 0);
            Arrays.fill(input, (byte) 0);
            if (actual != null) Arrays.fill(actual, (byte) 0);
            if (plain != null) Arrays.fill(plain, (byte) 0);
        }
    }

    private static synchronized byte[] nativeCrypt(byte mode, boolean encrypt, byte[] input, boolean create) throws IOException {
        try {
            if (!Platform.isMac() || !Platform.is64Bit()) throw new IOException("macOS security services unavailable");
            try (var refs = new Apple()) {
                Pointer key = mode == ENCLAVE ? refs.enclave(create) : refs.software(create);
                return refs.crypt(key, encrypt, input);
            }
        } catch (LinkageError | RuntimeException e) {
            throw new IOException("Could not access macOS security services", e);
        }
    }

    // Both frameworks use 64-bit CFIndex/CFOptionFlags on every supported Mac.
    private interface Foundation extends Library {
        void CFRelease(Pointer value);
        long CFGetTypeID(Pointer value);
        long CFDataGetTypeID();
        long CFErrorGetCode(Pointer error);
        byte CFEqual(Pointer left, Pointer right);
        Pointer CFDictionaryCreate(Pointer allocator, Pointer[] keys, Pointer[] values, long size,
                                   Pointer keyCallbacks, Pointer valueCallbacks);
        Pointer CFDictionaryGetValue(Pointer dictionary, Pointer key);
        Pointer CFArrayCreate(Pointer allocator, Pointer[] values, long size, Pointer callbacks);
        Pointer CFStringCreateWithCString(Pointer allocator, String value, int encoding);
        Pointer CFNumberCreate(Pointer allocator, long type, IntByReference value);
        Pointer CFDataCreate(Pointer allocator, byte[] bytes, long size);
        Pointer CFDataCreateWithBytesNoCopy(Pointer allocator, Pointer bytes, long size, Pointer deallocator);
        Pointer CFDataGetBytePtr(Pointer data);
        long CFDataGetLength(Pointer data);
    }

    private interface Security extends Library {
        int SecItemCopyMatching(Pointer query, PointerByReference result);
        int SecItemAdd(Pointer query, Pointer result);
        int SecKeychainCopyDomainDefault(int domain, PointerByReference result);
        int SecKeychainGetStatus(Pointer keychain, IntByReference status);
        long SecKeyGetTypeID();
        Pointer SecAccessControlCreateWithFlags(Pointer allocator, Pointer protection, long flags, Pointer error);
        Pointer SecKeyCreateRandomKey(Pointer attributes, PointerByReference error);
        Pointer SecKeyCreateWithData(Pointer data, Pointer attributes, Pointer error);
        Pointer SecKeyCopyAttributes(Pointer key);
        Pointer SecKeyCopyPublicKey(Pointer key);
        Pointer SecKeyCopyExternalRepresentation(Pointer key, Pointer error);
        Pointer SecKeyCreateEncryptedData(Pointer key, Pointer algorithm, Pointer data, Pointer error);
        Pointer SecKeyCreateDecryptedData(Pointer key, Pointer algorithm, Pointer data, Pointer error);
    }

    /** One native operation owns all its Create/Copy results. Constants and Get results are borrowed. */
    private static final class Apple implements AutoCloseable {
        private static final String BASE = "/System/Library/Frameworks/";
        private static final String CORE = BASE + "CoreFoundation.framework/CoreFoundation";
        private static final String SECURITY = BASE + "Security.framework/Security";
        private static final NativeLibrary CORE_LIB = NativeLibrary.getInstance(CORE);
        private static final NativeLibrary SEC_LIB = NativeLibrary.getInstance(SECURITY);
        private static final Foundation CF = Native.load(CORE, Foundation.class);
        private static final Security SEC = Native.load(SECURITY, Security.class);
        private static final int MISSING = -25300, DUPLICATE = -25299, ENTITLEMENT = -34018;
        private static final long PRIVATE_KEY_USAGE = 1L << 30;
        private static final String TAG = "com.securelogin.DeviceWrap.enclave.v1";
        private static final String SERVICE = "com.securelogin.DeviceWrap.keychain.v1";
        private final ArrayDeque<Pointer> owned = new ArrayDeque<>();

        @Override public void close() {
            while (!owned.isEmpty()) CF.CFRelease(owned.pop());
        }

        private Pointer keep(Pointer value) throws IOException {
            if (value == null) throw new IOException("macOS security operation failed");
            owned.push(value);
            return value;
        }

        private static Pointer constant(String name) throws IOException {
            NativeLibrary library = name.startsWith("kCF") ? CORE_LIB : SEC_LIB;
            Pointer value = library.getGlobalVariableAddress(name).getPointer(0);
            if (value == null) throw new IOException("Missing macOS security constant");
            return value;
        }

        private Pointer string(String value) throws IOException {
            return keep(CF.CFStringCreateWithCString(null, value, 0x08000100)); // kCFStringEncodingUTF8
        }

        private Pointer dictionary(Object... pairs) throws IOException {
            var keys = new Pointer[pairs.length / 2];
            var values = new Pointer[keys.length];
            for (int i = 0; i < keys.length; i++) {
                keys[i] = constant((String) pairs[2 * i]);
                Object value = pairs[2 * i + 1];
                values[i] = value instanceof String name ? constant(name) : (Pointer) value;
            }
            return keep(CF.CFDictionaryCreate(null, keys, values, keys.length,
                    CORE_LIB.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"),
                    CORE_LIB.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks")));
        }

        private static void require(int status) throws IOException {
            if (status != 0) throw new IOException("Keychain operation failed (OSStatus " + status + ")");
        }

        private Pointer find(Pointer query, boolean hardware) throws IOException {
            var result = new PointerByReference();
            int status = SEC.SecItemCopyMatching(query, result);
            if (status == MISSING) return null;
            if (hardware && status == ENTITLEMENT) throw new Unavailable("Secure Enclave entitlement unavailable");
            require(status);
            return keep(result.getValue());
        }

        private Pointer bits() throws IOException {
            return keep(CF.CFNumberCreate(null, 3, new IntByReference(256))); // kCFNumberSInt32Type
        }

        private Pointer enclave(boolean create) throws IOException {
            try {
                constant("kSecUseDataProtectionKeychain"); // Probe only the optional macOS 10.15+ API.
            } catch (UnsatisfiedLinkError oldMac) {
                throw new Unavailable("Data protection keychain unavailable");
            }
            byte[] tagBytes = TAG.getBytes(StandardCharsets.US_ASCII);
            Pointer tag = keep(CF.CFDataCreate(null, tagBytes, tagBytes.length));
            Pointer query = dictionary("kSecClass", "kSecClassKey", "kSecAttrApplicationTag", tag,
                    "kSecAttrKeyType", "kSecAttrKeyTypeECSECPrimeRandom", "kSecAttrKeyClass", "kSecAttrKeyClassPrivate",
                    "kSecUseDataProtectionKeychain", "kCFBooleanTrue", "kSecReturnRef", "kCFBooleanTrue",
                    "kSecUseAuthenticationUI", "kSecUseAuthenticationUIFail");
            Pointer key = find(query, true);
            if (key == null && create) {
                Pointer acl = keep(SEC.SecAccessControlCreateWithFlags(null,
                        constant("kSecAttrAccessibleWhenUnlockedThisDeviceOnly"), PRIVATE_KEY_USAGE, null));
                Pointer attributes = dictionary("kSecAttrIsPermanent", "kCFBooleanTrue",
                        "kSecAttrApplicationTag", tag, "kSecAttrAccessControl", acl);
                Pointer parameters = dictionary("kSecAttrKeyType", "kSecAttrKeyTypeECSECPrimeRandom",
                        "kSecAttrKeySizeInBits", bits(), "kSecAttrTokenID", "kSecAttrTokenIDSecureEnclave",
                        "kSecPrivateKeyAttrs", attributes, "kSecUseDataProtectionKeychain", "kCFBooleanTrue");
                var error = new PointerByReference();
                Pointer generated = SEC.SecKeyCreateRandomKey(parameters, error);
                if (error.getValue() != null) keep(error.getValue());
                if (generated != null) keep(generated);
                else {
                    long code = error.getValue() == null ? 0 : CF.CFErrorGetCode(error.getValue());
                    // Some Macs without the token report errSecParam or errSecUnimplemented.
                    if (code == ENTITLEMENT || code == -25291 || code == -50 || code == -4)
                        throw new Unavailable("Secure Enclave creation unsupported");
                    if (code != DUPLICATE) throw new IOException("Secure Enclave key creation failed (" + code + ")");
                }
                key = find(query, true);
            }
            if (key == null || CF.CFGetTypeID(key) != SEC.SecKeyGetTypeID())
                throw new IOException("Secure Enclave key unavailable");
            Pointer attrs = keep(SEC.SecKeyCopyAttributes(key));
            Pointer token = CF.CFDictionaryGetValue(attrs, constant("kSecAttrTokenID"));
            if (token == null || CF.CFEqual(token, constant("kSecAttrTokenIDSecureEnclave")) == 0)
                throw new IOException("Unexpected macOS key provider");
            return key;
        }

        // The file-based user keychain works for Java launchers lacking a signed access group.
        // Pin both queries to this keychain. It has no iCloud synchronization (Apple TN3137).
        private Pointer software(boolean create) throws IOException {
            var ref = new PointerByReference();
            require(SEC.SecKeychainCopyDomainDefault(0, ref)); // kSecPreferencesDomainUser
            Pointer chain = keep(ref.getValue());
            var state = new IntByReference();
            require(SEC.SecKeychainGetStatus(chain, state));
            if ((state.getValue() & 1) == 0) throw new IOException("User keychain locked");
            Pointer search = keep(CF.CFArrayCreate(null, new Pointer[]{chain}, 1,
                    CORE_LIB.getGlobalVariableAddress("kCFTypeArrayCallBacks")));
            Pointer service = string(SERVICE);
            Pointer account = string("SecureLogin P-256");
            Pointer query = dictionary("kSecClass", "kSecClassGenericPassword", "kSecAttrService", service,
                    "kSecAttrAccount", account, "kSecMatchSearchList", search, "kSecReturnData", "kCFBooleanTrue",
                    "kSecUseAuthenticationUI", "kSecUseAuthenticationUIFail");
            Pointer data = find(query, false);
            if (data == null && create) {
                Pointer options = dictionary("kSecAttrKeyType", "kSecAttrKeyTypeECSECPrimeRandom",
                        "kSecAttrKeySizeInBits", bits());
                Pointer generated = keep(SEC.SecKeyCreateRandomKey(options, null));
                // Only this ephemeral software key is exported, directly to an in-memory CFData.
                Pointer bytes = keep(SEC.SecKeyCopyExternalRepresentation(generated, null));
                Pointer add = dictionary("kSecClass", "kSecClassGenericPassword", "kSecAttrService", service,
                        "kSecAttrAccount", account, "kSecUseKeychain", chain, "kSecValueData", bytes,
                        "kSecUseAuthenticationUI", "kSecUseAuthenticationUIFail");
                int status = SEC.SecItemAdd(add, null);
                if (status != DUPLICATE) require(status);
                data = find(query, false);
            }
            if (data == null || CF.CFGetTypeID(data) != CF.CFDataGetTypeID() || CF.CFDataGetLength(data) != 97)
                throw new IOException("Missing or invalid Keychain P-256 private key");
            Pointer options = dictionary("kSecAttrKeyType", "kSecAttrKeyTypeECSECPrimeRandom",
                    "kSecAttrKeyClass", "kSecAttrKeyClassPrivate");
            return keep(SEC.SecKeyCreateWithData(data, options, null));
        }

        private byte[] crypt(Pointer key, boolean encrypt, byte[] input) throws IOException {
            Pointer algorithm = constant("kSecKeyAlgorithmECIESEncryptionCofactorX963SHA256AESGCM");
            try (Memory memory = new Memory(input.length)) {
                memory.write(0, input, 0, input.length);
                try {
                    Pointer bytes = CF.CFDataCreateWithBytesNoCopy(null, memory, input.length, constant("kCFAllocatorNull"));
                    if (bytes == null) throw new IOException("Cannot allocate macOS input");
                    try {
                        Pointer output = encrypt
                                ? keep(SEC.SecKeyCreateEncryptedData(keep(SEC.SecKeyCopyPublicKey(key)), algorithm, bytes, null))
                                : keep(SEC.SecKeyCreateDecryptedData(key, algorithm, bytes, null));
                        long length = CF.CFDataGetLength(output);
                        if (length <= 0 || length >= MAX_BLOB) throw new IOException("Invalid macOS key output length");
                        return CF.CFDataGetBytePtr(output).getByteArray(0, (int) length);
                    } finally {
                        CF.CFRelease(bytes);
                    }
                } finally {
                    memory.clear();
                }
            }
        }
    }
}
