package com.securelogin.client;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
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

/** Exportable private keys kept in an OS user or launcher-private store. */
final class DeviceKeyStore {
    private static final int MAGIC = 0x534c4b01;
    private final Path root;

    DeviceKeyStore(Path devicesDirectory) {
        root = devicesDirectory;
    }

    KeyPair loadOrCreate(String serverFingerprint, UUID account) throws IOException, GeneralSecurityException {
        if (!serverFingerprint.matches("[a-f0-9]{64}")) throw new IOException("Invalid server fingerprint");
        Files.createDirectories(root.getParent());
        privateDirectory(root);
        Path directory = root.resolve(serverFingerprint);
        privateDirectory(directory);
        Path target = directory.resolve(account + ".device");
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return load(target);

        return createLocked(directory, target);
    }

    // JVM synchronization avoids overlapping Java locks. The persistent filesystem lock coordinates launchers.
    private static synchronized KeyPair createLocked(Path directory, Path target) throws IOException, GeneralSecurityException {
        Path lock = directory.resolve(".create.lock");
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var held = channel.lock()) {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return load(target);
            return publish(directory, target);
        }
    }

    private static KeyPair publish(Path directory, Path target) throws IOException, GeneralSecurityException {
        KeyPair generated = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path staged = Files.createTempFile(directory, ".device-", ".tmp");
        try {
            restrict(staged, false);
            byte[] secret = generated.getPrivate().getEncoded();
            try (FileChannel file = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var out = new DataOutputStream(Channels.newOutputStream(file))) {
                byte[] publicKey = generated.getPublic().getEncoded();
                out.writeInt(MAGIC);
                out.writeShort(publicKey.length);
                out.write(publicKey);
                out.writeShort(secret.length);
                out.write(secret);
                out.flush();
                file.force(true);
            } finally {
                Arrays.fill(secret, (byte) 0);
            }
            Files.move(staged, target, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            return generated;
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

    private static KeyPair load(Path file) throws IOException, GeneralSecurityException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid device key file");
        restrict(file, false);
        var factory = KeyFactory.getInstance("Ed25519");
        try (var in = new DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            if (in.readInt() != MAGIC) throw new IOException("Invalid device key format");
            var publicKey = factory.generatePublic(new X509EncodedKeySpec(readField(in)));
            byte[] secret = readField(in);
            try {
                if (in.read() != -1) throw new IOException("Trailing device key data");
                var privateKey = factory.generatePrivate(new PKCS8EncodedKeySpec(secret));
                var check = Signature.getInstance("Ed25519");
                check.initSign(privateKey);
                check.update(publicKey.getEncoded());
                byte[] proof = check.sign();
                check.initVerify(publicKey);
                check.update(publicKey.getEncoded());
                if (!check.verify(proof)) throw new IOException("Device key pair mismatch");
                return new KeyPair(publicKey, privateKey);
            } finally {
                Arrays.fill(secret, (byte) 0);
            }
        }
    }

    private static byte[] readField(DataInputStream in) throws IOException {
        int size = in.readUnsignedShort();
        if (size == 0 || size > 128) throw new IOException("Invalid device key length");
        byte[] data = new byte[size];
        in.readFully(data);
        return data;
    }
}
