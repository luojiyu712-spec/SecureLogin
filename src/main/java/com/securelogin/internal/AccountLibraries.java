package com.securelogin.internal;

import java.io.IOException;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public final class AccountLibraries {
    private static final List<String> JARS = List.of("account-backend.jar", "sqlite-jdbc.jar", "bcprov-jdk18on.jar");
    public static final AccountBackend BACKEND = load();

    private static AccountBackend load() {
        // Delegate JDK types and our interface only. JDBC's native resource lookup
        // and BC's multi-release classes must both come from our own upstream jars.
        var parent = new ClassLoader(ClassLoader.getPlatformClassLoader()) {
            @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
                if (name.equals(AccountBackend.class.getName())) return AccountBackend.class;
                throw new ClassNotFoundException(name);
            }
        };
        try {
            Path directory = Files.createTempDirectory("securelogin-libraries-");
            directory.toFile().deleteOnExit();
            URL[] urls = new URL[JARS.size()];
            for (int i = 0; i < urls.length; i++) {
                String name = JARS.get(i);
                Path jar = directory.resolve(name);
                jar.toFile().deleteOnExit();
                try (var in = AccountLibraries.class.getResourceAsStream("/META-INF/securelogin/libraries/" + name)) {
                    if (in == null) throw new IOException("Missing bundled library: " + name);
                    Files.copy(in, jar);
                }
                urls[i] = jar.toUri().toURL();
            }
            var loader = new URLClassLoader("SecureLogin account libraries", urls, parent);
            URL sqliteRoot = new URL("jar:" + directory.resolve("sqlite-jdbc.jar").toUri() + "!/");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    loader.close();
                    // SQLite resource lookups also open a JDK-cached JarFile outside
                    // the loader. Release its Windows file lock before deleteOnExit.
                    ((JarURLConnection) sqliteRoot.openConnection()).getJarFile().close();
                } catch (IOException ignored) {
                    // Temporary files are already registered for deletion on exit.
                }
            }, "SecureLogin library cleanup"));
            return loader.loadClass("com.securelogin.backend.PrivateAccountBackend")
                    .asSubclass(AccountBackend.class).getConstructor().newInstance();
        } catch (IOException | ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not load SecureLogin's bundled account libraries", failure);
        }
    }

    private AccountLibraries() {}
}
