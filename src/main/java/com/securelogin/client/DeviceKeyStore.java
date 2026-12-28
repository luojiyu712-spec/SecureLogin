package com.securelogin.client;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryFlag;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

/** The public key and login protocol are independent of the local storage format. */
final class DeviceKeyStore {
    private static final System.Logger LOG = System.getLogger("SecureLogin");
    private static final int PORTABLE = 0x534c4b01;
    private static final int PROTECTED = 0x534c4b02;
    private static final int MAX_BLOB = 8192;
    private final Path root;
    private final WindowsDeviceProtection windows;

    static final class Locked extends IOException {
        Locked(Throwable cause) { super("Cannot unlock this Windows device key", cause); }
    }

    DeviceKeyStore(Path devicesDirectory) {
        this(devicesDirectory, java.io.File.separatorChar == '\\'
                ? new WindowsDeviceProtection(new WindowsTpm("SecureLogin.DeviceWrap.v1")) : null);
    }

    DeviceKeyStore(Path devicesDirectory, WindowsDeviceProtection windows) {
        root = devicesDirectory;
        this.windows = windows;
    }

    KeyPair loadOrCreate(String serverFingerprint, UUID account) throws IOException, GeneralSecurityException {
        if (!serverFingerprint.matches("[a-f0-9]{64}")) throw new IOException("Invalid server fingerprint");
        Files.createDirectories(root.getParent());
        privateDirectory(root);
        Path directory = root.resolve(serverFingerprint);
        privateDirectory(directory);
        Path target = directory.resolve(account + ".device");
        byte[] scope = ("SecureLogin/device/v2/" + serverFingerprint + "/" + account).getBytes(StandardCharsets.US_ASCII);
        return loadLocked(target, scope, windows);
    }

    // JVM synchronization avoids overlapping Java locks. The persistent filesystem lock coordinates launchers.
    private static synchronized KeyPair loadLocked(Path target, byte[] scope, WindowsDeviceProtection windows)
            throws IOException, GeneralSecurityException {
        Path lock = target.resolveSibling(".create.lock");
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var held = channel.lock()) {
            // Only create a new identity on definite absence. Inaccessible keys must survive.
            if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
                KeyPair pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
                publish(target, pair, scope, windows, false);
                return pair;
            }
            var stored = load(target, scope, windows);
            if (windows != null && stored.format == PORTABLE) {
                publish(target, stored.pair, scope, windows, false);
            } else if (stored.machineDpapi) {
                try {
                    publish(target, stored.pair, scope, windows, true);
                } catch (WindowsTpm.Unavailable unavailable) {
                    // Expected on machines without a suitable TPM.
                } catch (IOException | GeneralSecurityException failedUpgrade) {
                    // This is only an optional upgrade of an already verified, machine-bound key.
                    LOG.log(System.Logger.Level.WARNING,
                            "Could not upgrade device protection to TPM. Keeping Windows DPAPI protection.");
                }
            }
            return stored.pair;
        }
    }

    private static void publish(Path target, KeyPair pair, byte[] scope, WindowsDeviceProtection windows,
                                boolean upgradeOnly) throws IOException, GeneralSecurityException {
        byte[] secret = pair.getPrivate().getEncoded();
        try {
            byte[] data = secret;
            if (windows != null) {
                data = upgradeOnly ? windows.protectWithTpm(secret, scope) : windows.protect(secret, scope);
            }
            if (data.length == 0 || data.length > MAX_BLOB) throw new IOException("Invalid protected key length");
            writeChecked(target, pair.getPublic().getEncoded(), data, scope, windows);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }

    private static void writeChecked(Path target, byte[] publicKey, byte[] data, byte[] scope,
                                     WindowsDeviceProtection windows) throws IOException, GeneralSecurityException {
        Path staged = Files.createTempFile(target.getParent(), ".device-", ".tmp");
        try {
            restrict(staged, false);
            try (FileChannel file = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var out = new DataOutputStream(Channels.newOutputStream(file))) {
                out.writeInt(windows == null ? PORTABLE : PROTECTED);
                out.writeShort(publicKey.length);
                out.write(publicKey);
                out.writeShort(data.length);
                out.write(data);
                out.flush();
                file.force(true);
            }
            // Check a fresh open and signature before replacing the only working copy.
            Stored verified;
            try {
                verified = load(staged, scope, windows);
            } catch (Locked locked) {
                throw new IOException("Could not verify the new device file", locked);
            }
            if (verified.format != (windows == null ? PORTABLE : PROTECTED)
                    || !Arrays.equals(publicKey, verified.pair.getPublic().getEncoded()))
                throw new IOException("Staged device key mismatch");
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (windows != null) {
                LOG.log(System.Logger.Level.INFO, verified.machineDpapi
                        ? "Device key protected by Windows DPAPI (machine and user)."
                        : "Device key protected by TPM 2.0 and Windows DPAPI.");
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void privateDirectory(Path directory) throws IOException {
        try {
            if (Files.getFileAttributeView(directory, PosixFileAttributeView.class) != null) {
                Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            } else {
                Files.createDirectory(directory);
            }
        } catch (FileAlreadyExistsException existing) {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid device directory");
        }
        restrict(directory, true);
    }

    private static void restrict(Path path, boolean directory) throws IOException {
        var posix = Files.getFileAttributeView(path, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString(directory ? "rwx------" : "rw-------"));
            return;
        }
        var acl = Files.getFileAttributeView(path, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (acl == null) throw new IOException("Private storage requires owner permissions");
        var owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setPermissions(EnumSet.allOf(AclEntryPermission.class));
        if (directory) owner.setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT);
        acl.setAcl(List.of(owner.build()));
    }

    private record Stored(KeyPair pair, int format, boolean machineDpapi) {}

    private static Stored load(Path file, byte[] scope, WindowsDeviceProtection windows)
            throws IOException, GeneralSecurityException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid device key file");
        restrict(file, false);
        var factory = KeyFactory.getInstance("Ed25519");
        try (var in = new DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            int format = in.readInt();
            if (format != PORTABLE && format != PROTECTED) throw new IOException("Invalid device key format");
            var publicKey = factory.generatePublic(new X509EncodedKeySpec(readField(in, 128)));
            byte[] data = readField(in, format == PORTABLE ? 128 : MAX_BLOB);
            byte[] secret = data;
            try {
                if (in.read() != -1) throw new IOException("Trailing device key data");
                if (format == PROTECTED) {
                    if (windows == null) throw new Locked(null);
                    try {
                        secret = windows.unprotect(data, scope);
                    } catch (IOException | LinkageError ex) {
                        throw new Locked(ex);
                    }
                    if (secret.length == 0 || secret.length > 128) throw new IOException("Invalid private key length");
                }
                var privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(secret));
                var check = Signature.getInstance("Ed25519");
                check.initSign(privateKey);
                check.update(publicKey.getEncoded());
                byte[] proof = check.sign();
                check.initVerify(publicKey);
                check.update(publicKey.getEncoded());
                if (!check.verify(proof)) throw new IOException("Device key pair mismatch");
                return new Stored(new KeyPair(publicKey, privateKey), format,
                        format == PROTECTED && windows.usesMachineDpapi(data));
            } finally {
                Arrays.fill(secret, (byte) 0);
            }
        }
    }

    private static byte[] readField(DataInputStream in, int maximum) throws IOException {
        int size = in.readUnsignedShort();
        if (size == 0 || size > maximum) throw new IOException("Invalid device key length");
        byte[] data = new byte[size];
        in.readFully(data);
        return data;
    }
}
