package com.securelogin.transport;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.util.Locale;
import java.util.Objects;

final class PinStore {
    private final Path file;
    private final Path compatibility;
    private final String endpoint;

    PinStore(Path home, String endpoint) throws GeneralSecurityException {
        this.endpoint = endpoint;
        file = home.resolve("servers").resolve(TlsIdentity.digest(endpoint.getBytes(StandardCharsets.UTF_8)) + ".sha256");
        compatibility = home.resolve("config/plain-servers.txt");
    }

    String read() throws IOException {
        if (Files.notExists(file)) return null;
        if (Files.size(file) > 256) throw new IOException("Invalid SecureLogin server pin");
        String pin = Files.readString(file, StandardCharsets.US_ASCII).strip().toLowerCase(Locale.ROOT);
        if (!pin.matches("[0-9a-f]{64}")) throw new IOException("Invalid SecureLogin server pin");
        return pin;
    }

    boolean explicitlyPlain() throws IOException {
        if (Files.notExists(compatibility)) return false;
        try (var lines = Files.lines(compatibility, StandardCharsets.UTF_8)) {
            return lines.map(String::strip).anyMatch(endpoint::equalsIgnoreCase);
        }
    }

    // Serialize concurrent connections in this instance of the client and reject a stale UI decision.
    void commit(String observed, String approved) throws IOException {
        synchronized (PinStore.class) {
            Files.createDirectories(file.getParent());
            try (var channel = java.nio.channels.FileChannel.open(file.resolveSibling(file.getFileName() + ".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE); var lock = channel.tryLock()) {
                if (lock == null) throw new IOException("SecureLogin pin is being updated");
                String current = read();
                if (approved.equals(current)) return;
                if (!Objects.equals(current, observed)) throw new IOException("SecureLogin pin changed during confirmation");
                Path temp = Files.createTempFile(file.getParent(), ".pin-", ".tmp");
                try {
                    Files.writeString(temp, approved + "\n", StandardCharsets.US_ASCII);
                    Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally { Files.deleteIfExists(temp); }
            }
        }
    }
}
