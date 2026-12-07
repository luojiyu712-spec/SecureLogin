package com.securelogin.server.account;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import static java.nio.file.attribute.AclEntryType.ALLOW;

final class PrivateHandoff {
    static Path write(Path config, String token) throws IOException {
        return writeInto(config.resolve("private-invites"),token);
    }

    static Path writeInto(Path directory,String token) throws IOException {
        Files.createDirectories(directory);
        Path file = directory.resolve(UUID.randomUUID() + ".txt");
        writePrivate(file,token);
        return file;
    }

    static void writePrivate(Path file, String token) throws IOException {
        var store = Files.getFileStore(file.getParent());
        if (store.supportsFileAttributeView(PosixFileAttributeView.class)) {
            Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        } else if (store.supportsFileAttributeView(AclFileAttributeView.class)) {
            // Empty file first. Install and verify its DACL before writing any token.
            Files.createFile(file);
            try {
                var view = Files.getFileAttributeView(file, AclFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
                var lookup = file.getFileSystem().getUserPrincipalLookupService();
                String user = System.getProperty("user.name");
                String domain = System.getenv("USERDOMAIN");
                UserPrincipal owner = lookup.lookupPrincipalByName(domain != null ? domain + "\\" + user : user);
                if (!owner.equals(view.getOwner())) view.setOwner(owner);
                AclEntry sole = AclEntry.newBuilder().setType(ALLOW).setPrincipal(owner)
                        .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
                view.setAcl(List.of(sole));
                List<AclEntry> effective = view.getAcl();
                if (effective.stream().noneMatch(e -> e.type() == ALLOW && e.principal().equals(owner))
                        || effective.stream().anyMatch(e -> e.type() == ALLOW && !e.principal().equals(owner)))
                    throw new IOException("Cannot restrict invite file to the server user");
            } catch (IOException | RuntimeException e) {
                Files.deleteIfExists(file);
                throw e;
            }
        } else throw new IOException("Private file permissions unavailable");
        try {
            Files.writeString(file, token + System.lineSeparator(), StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            Files.deleteIfExists(file);
            throw e;
        }
    }
    private PrivateHandoff() {}
}
