package com.securelogin.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Resolve a user-owned store independently of the selected game instance. */
final class DeviceStorage {
    private static final Pattern ANDROID_APP = Pattern.compile(
            "^(/data/(?:data|user/[0-9]+)/[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)(?:/.*)?$");

    static Path directory(Path game) throws IOException {
        var env = System.getenv();
        String os = System.getProperty("os.name", "");
        String home = System.getProperty("user.home", "");
        Path base = android(os, env) ? androidBase(home, env) : desktopBase(os, home, env);
        return outsideGame(base.resolve("SecureLogin").resolve("devices"), game);
    }

    static boolean android(String os, Map<String,String> env) {
        return System.getProperty("os.version", "").toLowerCase(Locale.ROOT).contains("android")
                || System.getProperty("java.runtime.name", "").contains("Android")
                || (os.equalsIgnoreCase("Linux") && (env.containsKey("ANDROID_ROOT") || Files.exists(Path.of("/system/bin/app_process"))));
    }

    static Path desktopBase(String os, String home, Map<String,String> env) throws IOException {
        String name = os.toLowerCase(Locale.ROOT);
        if (name.startsWith("windows")) {
            Path local = absolute(env.get("LOCALAPPDATA"));
            return local != null ? local : requiredHome(home).resolve("AppData/Local");
        }
        Path userHome = absolute(env.get("HOME"));
        if (name.contains("mac") || name.equals("darwin"))
            return (userHome != null ? userHome : requiredHome(home)).resolve("Library/Application Support");
        Path data = absolute(env.get("XDG_DATA_HOME"));
        return data != null ? data : (userHome != null ? userHome : requiredHome(home)).resolve(".local/share");
    }

    private static Path requiredHome(String value) throws IOException {
        Path home = absolute(value);
        if (home == null) throw new IOException("Missing user data directory");
        return home;
    }

    private static Path absolute(String value) {
        if (value == null || value.isBlank()) return null;
        Path path = Path.of(value);
        return path.isAbsolute() ? path.normalize() : null;
    }

    static String androidSandbox(String hint) {
        if (hint == null || hint.contains("/../") || hint.endsWith("/..")) return null;
        var match = ANDROID_APP.matcher(hint);
        return match.matches() ? match.group(1) : null;
    }

    private static Path androidBase(String home, Map<String,String> env) throws IOException {
        // FCL embeds OpenJDK; Android framework classes need not be on the game's classpath.
        for (String hint : new String[]{System.getProperty("java.home"), System.getProperty("java.io.tmpdir"),
                env.get("JAVA_HOME"), env.get("TMPDIR"), env.get("HOME"), home, "/data/data/com.tungsten.fcl",
                env.get("MOD_ANDROID_RUNTIME")}) {
            String app = androidSandbox(hint);
            if (app == null) continue;
            Path sandbox = Path.of(app);
            if (Files.isDirectory(sandbox.resolve("files")) && Files.isWritable(sandbox))
                return privateAndroidBase(sandbox);
        }
        throw new IOException("Cannot locate a writable Android app-private data directory");
    }

    static Path privateAndroidBase(Path sandbox) throws IOException {
        // /data/data itself may be an Android alias. Never follow links below the app root.
        Path root = sandbox.toRealPath();
        if (Files.isSymbolicLink(sandbox)) throw new IOException("Invalid Android app directory");
        Path base = root.resolve("no_backup");
        for (Path path : new Path[]{base, base.resolve("SecureLogin"), base.resolve("SecureLogin/devices")}) {
            if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS))
                throw new IOException("Invalid Android private directory");
        }
        return base;
    }

    static Path outsideGame(Path target, Path game) throws IOException {
        Path check = target.toAbsolutePath().normalize();
        while (Files.notExists(check, LinkOption.NOFOLLOW_LINKS)) check = check.getParent();
        Path resolved = check.toRealPath().resolve(check.relativize(target.toAbsolutePath().normalize()));
        Path logical = game.toAbsolutePath().normalize();
        if (resolved.startsWith(packRoot(logical).toRealPath()) || resolved.startsWith(packRoot(logical.toRealPath())))
            throw new IOException("Device keys must be stored outside the game directory");
        return resolved;
    }

    private static Path packRoot(Path instance) {
        Path pack = instance;
        for (Path part = instance; part != null && part.getFileName() != null; part = part.getParent()) {
            if (part.getFileName().toString().equalsIgnoreCase(".minecraft")) pack = part;
            if (part.getFileName().toString().equalsIgnoreCase("versions") && part.getParent() != null)
                pack = part.getParent();
        }
        return pack;
    }

    private DeviceStorage() {}
}
