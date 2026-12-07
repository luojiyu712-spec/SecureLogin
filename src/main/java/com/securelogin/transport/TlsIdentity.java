package com.securelogin.transport;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.*;

final class TlsIdentity {
    static String digest(byte[] bytes) throws GeneralSecurityException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    static String fingerprint(X509Certificate cert) throws GeneralSecurityException {
        return digest(cert.getPublicKey().getEncoded());
    }

    static SSLContext load(Path directory) throws Exception {
        Files.createDirectories(directory.getParent());
        if (Files.notExists(directory)) create(directory);
        char[] password = Files.readString(directory.resolve("password"), StandardCharsets.US_ASCII).strip().toCharArray();
        try {
            KeyStore store = KeyStore.getInstance("PKCS12");
            try (InputStream in = Files.newInputStream(directory.resolve("server.p12"))) {
                store.load(in, password);
            }
            X509Certificate cert = (X509Certificate) store.getCertificate("securelogin");
            cert.checkValidity();
            String expected = Files.readString(directory.resolve("spki.sha256"), StandardCharsets.US_ASCII).strip();
            if (!fingerprint(cert).equals(expected)) throw new IOException("SecureLogin identity fingerprint mismatch");
            KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, password);
            SSLContext context = SSLContext.getInstance("TLSv1.3");
            context.init(keys.getKeyManagers(), null, null);
            return context;
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static void create(Path directory) throws Exception {
        Path stage = Files.createTempDirectory(directory.getParent(), ".identity-");
        try {
            restrictDirectory(stage);
            byte[] random = new byte[32];
            new SecureRandom().nextBytes(random);
            String password = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
            Arrays.fill(random, (byte) 0);
            boolean windows = System.getProperty("os.name").startsWith("Windows");
            Path keytool = Path.of(System.getProperty("java.home"), "bin", windows ? "keytool.exe" : "keytool");
            ProcessBuilder builder = new ProcessBuilder(keytool.toString(), "-genkeypair", "-noprompt", "-alias", "securelogin",
                    "-keyalg", "EC", "-groupname", "secp256r1", "-sigalg", "SHA256withECDSA", "-validity", "3650",
                    "-dname", "CN=SecureLogin", "-ext", "KU=digitalSignature", "-ext", "EKU=serverAuth",
                    "-storetype", "PKCS12", "-keystore", stage.resolve("server.p12").toString(),
                    "-storepass:env", "SECURELOGIN_P12_PASSWORD");
            builder.environment().put("SECURELOGIN_P12_PASSWORD", password);
            builder.redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process process = builder.start();
            try {
                if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0)
                    throw new IOException("SecureLogin keytool failed");
            } finally {
                if (process.isAlive()) process.destroyForcibly();
            }
            Files.writeString(stage.resolve("password"), password, StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
            KeyStore store = KeyStore.getInstance(stage.resolve("server.p12").toFile(), password.toCharArray());
            String pin = fingerprint((X509Certificate) store.getCertificate("securelogin"));
            Files.writeString(stage.resolve("spki.sha256"), pin + "\n", StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
            Files.move(stage, directory, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            for (String name : List.of("password", "server.p12", "spki.sha256")) Files.deleteIfExists(stage.resolve(name));
            Files.deleteIfExists(stage);
        }
    }

    private static void restrictDirectory(Path directory) throws IOException {
        var posix = Files.getFileAttributeView(directory, PosixFileAttributeView.class);
        if (posix != null) {
            posix.setPermissions(PosixFilePermissions.fromString("rwx------"));
            return;
        }
        var acl = Files.getFileAttributeView(directory, AclFileAttributeView.class);
        if (acl == null) throw new IOException("SecureLogin identity storage requires POSIX permissions or ACL support");
        var owner = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(acl.getOwner())
                .setFlags(AclEntryFlag.DIRECTORY_INHERIT, AclEntryFlag.FILE_INHERIT)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
        acl.setAcl(List.of(owner));
    }

    private TlsIdentity() {}
}
