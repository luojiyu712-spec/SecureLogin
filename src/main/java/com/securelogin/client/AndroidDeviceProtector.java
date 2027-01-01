package com.securelogin.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.Security;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.KeySpec;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;

/** Android framework APIs are optional: launchers may embed a separate OpenJDK VM. */
final class AndroidDeviceProtector implements PlatformProtector {
    private static final String PROVIDER = "AndroidKeyStore";
    private static final String ALIAS = "SecureLogin.DeviceWrap.Android.v1";
    private static final int SYSTEM = 1, APP = 2, IV_BYTES = 12, TAG_BITS = 128;
    private final Path directory;
    private final SystemKeys system;

    interface SystemKeys {
        SecretKey open(boolean create) throws IOException, GeneralSecurityException;
        boolean hardware(SecretKey key);
    }

    AndroidDeviceProtector(Path devices) {
        this(devices, Security.getProvider(PROVIDER) == null ? null : new AndroidKeys());
    }

    AndroidDeviceProtector(Path devices, SystemKeys system) {
        // DeviceStorage resolves this inside the launcher's private no_backup directory.
        this.directory = devices.getParent();
        this.system = system;
    }

    @Override public int format() { return ANDROID; }

    @Override public Wrapper wrapperFor(DeviceKeyStore.Protection previous, boolean upgrading) {
        if (previous == DeviceKeyStore.Protection.ANDROID_APP) {
            if (upgrading) return system == null ? null : this::protect;
            // Rotation has already unlocked the app key. Never replace it if it disappears.
            if (system == null) return (secret, scope) -> seal(APP, secret, scope, false);
            return (secret, scope) -> withAppFallback(secret, scope, true, false);
        }
        if (!upgrading && (previous == DeviceKeyStore.Protection.ANDROID_KEYSTORE
                || previous == DeviceKeyStore.Protection.ANDROID_HARDWARE))
            return (secret, scope) -> seal(SYSTEM, secret, scope, false);
        if (previous == DeviceKeyStore.Protection.FILE && system != null)
            return (secret, scope) -> withAppFallback(secret, scope, !upgrading, true);
        return PlatformProtector.super.wrapperFor(previous, upgrading);
    }

    // An existing Keystore identity never reaches this path, even if its alias is unavailable.
    private byte[] withAppFallback(byte[] secret, byte[] scope, boolean checkAlias, boolean createAppKey)
            throws IOException, GeneralSecurityException {
        try {
            byte[] encrypted = seal(SYSTEM, secret, scope, true);
            if (checkAlias) {
                // Check the alias before first use. An existing portable file instead keeps
                // its exact original bytes on failed staged readback.
                byte[] check = unprotect(encrypted, scope);
                try {
                    if (!MessageDigest.isEqual(check, secret))
                        throw new GeneralSecurityException("Android key verification failed");
                } finally {
                    Arrays.fill(check, (byte) 0);
                }
            }
            return encrypted;
        } catch (DeviceKeyStore.Busy | java.io.InterruptedIOException busy) {
            throw busy;
        } catch (GeneralSecurityException | IOException | RuntimeException | LinkageError unavailable) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            return seal(APP, secret, scope, createAppKey);
        }
    }

    @Override public byte[] protect(byte[] secret, byte[] scope) throws IOException, GeneralSecurityException {
        return seal(system == null ? APP : SYSTEM, secret, scope, true);
    }

    private byte[] seal(int mode, byte[] secret, byte[] scope, boolean create) throws IOException, GeneralSecurityException {
        // One alias across server/account folders. Serialize creation across game instances.
        try (var gate = new DeviceFileLock(directory, 1500);
             var channel = FileChannel.open(directory.resolve(".android-wrap.lock"), StandardOpenOption.CREATE,
                     StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var held = gate.acquire(channel, false)) {
            var cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key(mode, create));
            cipher.updateAAD(new byte[]{(byte) mode});
            cipher.updateAAD(scope);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length != IV_BYTES) throw new GeneralSecurityException("Unexpected Android IV");
            byte[] encrypted = cipher.doFinal(secret);
            return ByteBuffer.allocate(1 + IV_BYTES + encrypted.length).put((byte) mode).put(iv).put(encrypted).array();
        }
    }

    @Override public byte[] unprotect(byte[] blob, byte[] scope) throws IOException, GeneralSecurityException {
        int mode = mode(blob);
        return decrypt(blob, scope, mode, key(mode, false));
    }

    @Override public Opened open(byte[] blob, byte[] scope) throws IOException, GeneralSecurityException {
        int mode = mode(blob);
        SecretKey key = key(mode, false);
        var protection = mode == APP ? DeviceKeyStore.Protection.ANDROID_APP : systemProtection(key);
        return new Opened(decrypt(blob, scope, mode, key), protection);
    }

    private static byte[] decrypt(byte[] blob, byte[] scope, int mode, SecretKey key) throws GeneralSecurityException {
        var cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, blob, 1, IV_BYTES));
        cipher.updateAAD(new byte[]{(byte) mode});
        cipher.updateAAD(scope);
        return cipher.doFinal(blob, 1 + IV_BYTES, blob.length - 1 - IV_BYTES);
    }

    private static int mode(byte[] blob) throws IOException {
        if (blob.length <= 1 + IV_BYTES + TAG_BITS / 8 || (blob[0] != SYSTEM && blob[0] != APP))
            throw new IOException("Invalid Android key envelope");
        return blob[0];
    }

    @Override public DeviceKeyStore.Protection protection(byte[] blob) throws IOException, GeneralSecurityException {
        if (mode(blob) == APP) return DeviceKeyStore.Protection.ANDROID_APP;
        return systemProtection(key(SYSTEM, false));
    }

    private DeviceKeyStore.Protection systemProtection(SecretKey key) {
        return system.hardware(key) ? DeviceKeyStore.Protection.ANDROID_HARDWARE
                : DeviceKeyStore.Protection.ANDROID_KEYSTORE;
    }

    private SecretKey key(int mode, boolean create) throws IOException, GeneralSecurityException {
        if (mode == SYSTEM) {
            if (system == null) throw new GeneralSecurityException("Android Keystore unavailable");
            return system.open(create);
        }
        // OpenJDK fallback: keep the random key outside devices/. Copying a single
        // .device file does not suffice, but copying the entire sandbox still can.
        return AndroidAppKeyFile.load(directory.resolve(".android-wrap-v1"), create);
    }

    private static final class AndroidKeys implements SystemKeys {
        @Override public SecretKey open(boolean create) throws IOException, GeneralSecurityException {
            var store = KeyStore.getInstance(PROVIDER);
            store.load(null, null);
            SecretKey key = existing(store);
            if (key != null) return key;
            if (!create) throw new GeneralSecurityException("Missing Android key");
            try {
                return generate(true);
            } catch (GeneralSecurityException unavailable) {
                // No StrongBox or unsupported AES parameters. Never replace a published alias.
                key = existing(store);
                if (key != null) return key;
                return generate(false);
            }
        }

        private static SecretKey existing(KeyStore store) throws GeneralSecurityException {
            // containsAlias alone can report false on a transient keystore failure.
            // A failed getKey must abort provisioning rather than replace an existing alias.
            var found = store.getKey(ALIAS, null);
            if (found == null && !store.containsAlias(ALIAS)) return null;
            if (found instanceof SecretKey key && "AES".equals(key.getAlgorithm())) return key;
            throw new GeneralSecurityException("Invalid Android key");
        }

        private static SecretKey generate(boolean strongBox) throws GeneralSecurityException {
            try {
                var type = Class.forName("android.security.keystore.KeyGenParameterSpec$Builder");
                // KeyProperties.PURPOSE_ENCRYPT | PURPOSE_DECRYPT
                var builder = type.getConstructor(String.class, int.class).newInstance(ALIAS, 1 | 2);
                type.getMethod("setKeySize", int.class).invoke(builder, 256);
                type.getMethod("setBlockModes", String[].class).invoke(builder, (Object) new String[]{"GCM"});
                type.getMethod("setEncryptionPaddings", String[].class).invoke(builder, (Object) new String[]{"NoPadding"});
                if (strongBox) type.getMethod("setIsStrongBoxBacked", boolean.class).invoke(builder, true);
                var generator = KeyGenerator.getInstance("AES", PROVIDER);
                generator.init((AlgorithmParameterSpec) type.getMethod("build").invoke(builder));
                return generator.generateKey();
            } catch (ReflectiveOperationException | java.security.ProviderException unavailable) {
                throw new GeneralSecurityException("Android key generation unavailable", unavailable);
            }
        }

        @Override public boolean hardware(SecretKey key) {
            try {
                var type = Class.forName("android.security.keystore.KeyInfo").asSubclass(KeySpec.class);
                var info = SecretKeyFactory.getInstance("AES", PROVIDER).getKeySpec(key, type);
                try {
                    int level = (int) type.getMethod("getSecurityLevel").invoke(info);
                    return level == 1 || level == 2; // TRUSTED_ENVIRONMENT or STRONGBOX
                } catch (NoSuchMethodException olderApi) {
                    return Boolean.TRUE.equals(type.getMethod("isInsideSecureHardware").invoke(info));
                }
            } catch (ReflectiveOperationException | GeneralSecurityException | RuntimeException | LinkageError unavailable) {
                return false;
            }
        }
    }
}
