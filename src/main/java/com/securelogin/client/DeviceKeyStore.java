package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import com.securelogin.network.DeviceRotation;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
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
import java.security.DigestInputStream;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/** The public key and login protocol are independent of the local storage format. */
final class DeviceKeyStore {
    private static final System.Logger LOG = System.getLogger("SecureLogin");
    private static final int PORTABLE = 0x534c4b01;
    private static final int PROTECTED = 0x534c4b02;
    private static final int MAX_BLOB = 8192;
    static final int MAX_FILE = MAX_BLOB + 136;
    private final Path root;
    private final WindowsDeviceProtection windows;
    private final PlatformProtector platform;
    private final long lockWaitMillis;

    static final class Busy extends IOException {
        Busy() { super("Device directory is busy"); }
    }

    private static final class UnlockFailure extends IOException {
        UnlockFailure(Throwable cause) { super("Cannot unlock device key", cause); }
    }

    private static final class Malformed extends IOException {
        Malformed(String reason) { super(reason); }
    }

    abstract static sealed class ChoiceRequired extends IOException permits Unusable, PendingChoice {
        private ChoiceRequired(String message, Throwable cause) { super(message, cause); }
        boolean hasBackup() { return false; }
    }

    abstract static sealed class Unusable extends ChoiceRequired permits Locked, Damaged {
        final String original;
        final String backup;
        private Unusable(String reason, String original, String backup) {
            super(reason, null);
            this.original = original;
            this.backup = backup;
        }
        @Override final boolean hasBackup() { return backup != null; }
    }

    static final class Locked extends Unusable {
        private Locked(String original, String backup) {
            super("Cannot unlock this device key", original, backup);
        }
    }

    static final class Damaged extends Unusable {
        private Damaged(String original, String backup) {
            super("Malformed device key", original, backup);
        }
    }

    // The UI retains only digests, never device file contents. A missing binding is a
    // distinct state: a damaged candidate may still be archived after an original login.
    record Sidecars(String candidate, String binding) {}

    static final class PendingChoice extends ChoiceRequired {
        private final String original;
        final Sidecars sidecars;
        final Unusable previous;

        private PendingChoice(String original, Sidecars sidecars, Unusable previous) {
            super("A device key change is pending", null);
            this.original = original;
            this.sidecars = sidecars;
            this.previous = previous;
        }
        @Override boolean hasBackup() { return previous != null && previous.hasBackup(); }
    }

    static final class Changed extends IOException {
        private Changed() { super("Device files changed during key selection"); }
    }

    DeviceKeyStore(Path devicesDirectory) {
        this(devicesDirectory, java.io.File.separatorChar == '\\'
                ? new WindowsDeviceProtection(new WindowsTpm("SecureLogin.DeviceWrap.v1")) : null,
                java.io.File.separatorChar == '\\' ? null : PlatformProtector.current(devicesDirectory), 5_000);
    }

    DeviceKeyStore(Path devicesDirectory, WindowsDeviceProtection windows) {
        this(devicesDirectory, windows, 5_000);
    }

    DeviceKeyStore(Path devicesDirectory, WindowsDeviceProtection windows, long lockWaitMillis) {
        this(devicesDirectory, windows, null, lockWaitMillis);
    }

    DeviceKeyStore(Path devicesDirectory, WindowsDeviceProtection windows, PlatformProtector platform, long lockWaitMillis) {
        if (windows != null && platform != null) throw new IllegalArgumentException("Conflicting protectors");
        this.platform = platform;
        if (lockWaitMillis < 0) throw new IllegalArgumentException("Invalid lock timeout");
        root = devicesDirectory;
        this.windows = windows;
        this.lockWaitMillis = lockWaitMillis;
    }

    private record Slot(Path file, byte[] scope) {
        Path candidate() { return file.resolveSibling(file.getFileName() + ".pending"); }
        Path origin() { return file.resolveSibling(file.getFileName() + ".pending.origin"); }
        Path backup() { return file.resolveSibling(file.getFileName() + ".verified.bak"); }
        Path archive(String suffix) { return file.resolveSibling(file.getFileName() + "." + UUID.randomUUID() + suffix); }
    }

    private Slot slot(String fingerprint, UUID account) throws IOException {
        if (!fingerprint.matches("[a-f0-9]{64}") || account == null) throw new IOException("Invalid device identity");
        Path file = root.resolve(fingerprint).resolve(account + ".device");
        return new Slot(file, ("SecureLogin/device/v2/" + fingerprint + "/" + account).getBytes(StandardCharsets.US_ASCII));
    }

    @FunctionalInterface
    private interface Operation<T> {
        T run(Slot slot, DeviceKeyScope keys) throws IOException, GeneralSecurityException;
    }

    private <T> T locked(Slot slot, Operation<T> operation)
            throws IOException, GeneralSecurityException {
        return locked(slot, lockWaitMillis, operation);
    }

    private <T> T locked(Slot slot, long waitMillis, Operation<T> operation)
            throws IOException, GeneralSecurityException {
        Path directory = slot.file.getParent();
        Path root = directory.getParent();
        T result = null;
        try (var gate = new DeviceFileLock(directory, waitMillis)) {
            Files.createDirectories(root.getParent());
            privateDirectory(root);
            privateDirectory(directory);
            Path lock = directory.resolve(".create.lock");
            try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var held = gate.acquire(channel, false);
                 var keys = new DeviceKeyScope()) {
                result = operation.run(slot, keys);
            }
        } catch (IOException | RuntimeException failure) {
            // A close error can prevent delivery of an already signed registration.
            if (result instanceof LoginProof proof && proof.registration() != null) proof.registration().release();
            throw failure;
        }
        return result;
    }

    enum Source { ACTIVE, ORIGINAL, PENDING, RECOVER, BACKUP }
    enum Check { MATCH, PENDING, MISSING, LOCKED, DAMAGED, DIFFERENT, UNREADABLE, BUSY, CHANGED, TIMED_OUT }
    record LoginProof(byte[] key, byte[] signature, Protection protection, String fileDigest,
                      Registration registration) {}
    record RotationProof(byte[] key, String proof) {}

    // A fresh enrollment has its own name. Login, key rotation and backup code never
    // see it as the active device, even if a different launcher is running an older mod.
    final class Registration {
        private final Slot slot;
        private final Path staged;
        private final String digest;
        private final byte[] publicKey;
        private RegistrationLease lease;
        private boolean finished;

        private Registration(Slot slot, Path staged, Stored stored) {
            this.slot = slot;
            this.staged = staged;
            digest = stored.digest;
            publicKey = stored.pair.getPublic().getEncoded();
        }

        // Called on the key worker before allowing CONFIRM_SAVED onto the wire.
        synchronized void confirm() throws IOException, GeneralSecurityException {
            if (finished) throw new Changed();
            locked(slot, (current, keys) -> {
                requireRegistrationSlot(current);
                try (var data = DeviceFileData.read(staged)) {
                    if (!digest.equals(data.digest())) throw new Changed();
                    var checked = readVerified(data.input(), current.scope, keys);
                    if (!Arrays.equals(publicKey, checked.pair.getPublic().getEncoded())) throw new Changed();
                }
                // The provider can take time. Recheck both files before the same-directory
                // move. ATOMIC_MOVE can overwrite an existing target on some providers.
                requireRegistrationSlot(current);
                if (!digest.equals(snapshot(staged))) throw new Changed();
                Files.move(staged, current.file);
                retire();
                return null;
            });
        }

        // Called under the directory lock only after moving or removing our file.
        private void retire() {
            if (lease != null) lease.removeRecord(digest);
            release();
        }

        // No directory access. If cleanup cannot run, leave the pair for a later attempt.
        synchronized void release() {
            finished = true;
            if (lease != null) {
                lease.close();
                lease = null;
            }
        }

        synchronized void discard() {
            if (finished) return;
            try {
                locked(slot, (current, keys) -> {
                    if (Files.notExists(staged, LinkOption.NOFOLLOW_LINKS)) {
                        retire();
                    } else if (digest.equals(snapshot(staged))) {
                        Files.delete(staged);
                        retire();
                    }
                    return null;
                });
            } catch (IOException | GeneralSecurityException | RuntimeException unavailable) {
                LOG.log(System.Logger.Level.WARNING, "Could not remove temporary registration file.");
            } finally {
                release();
            }
        }
    }

    void requireUnusedRegistration(String fingerprint, UUID account) throws IOException {
        requireRegistrationSlot(slot(fingerprint, account));
    }

    private static void requireRegistrationSlot(Slot slot) throws Changed {
        if (!Files.notExists(slot.file, LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(slot.candidate(), LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(slot.origin(), LinkOption.NOFOLLOW_LINKS)
                || !Files.notExists(slot.backup(), LinkOption.NOFOLLOW_LINKS)) throw new Changed();
    }

    // The slow provider calls run between two short read-only snapshots, without
    // holding either the JVM gate or the cross-launcher lock.
    Check inspect(String fingerprint, UUID account, byte[] expectedKey) {
        byte[] buffer = new byte[MAX_FILE];
        try {
            if (expectedKey == null || expectedKey.length == 0) return Check.UNREADABLE;
            var slot = slot(fingerprint, account);
            var before = capture(slot, buffer);
            if (before.problem != null) return before.problem;
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(buffer, 0, before.size);
            var original = digest.digest();
            Check result;
            try (var keys = new DeviceKeyScope();
                 var in = new DataInputStream(new ByteArrayInputStream(buffer, 0, before.size))) {
                var stored = readVerified(in, slot.scope, keys);
                result = Arrays.equals(stored.pair.getPublic().getEncoded(), expectedKey) ? Check.MATCH : Check.DIFFERENT;
            } catch (UnlockFailure unavailable) {
                result = Check.LOCKED;
            } catch (Malformed | EOFException broken) {
                result = Check.DAMAGED;
            } finally {
                Arrays.fill(buffer, (byte) 0);
            }
            var after = capture(slot, buffer);
            if (after.problem != null) return after.problem;
            digest.update(buffer, 0, after.size);
            return Arrays.equals(original, digest.digest()) ? result : Check.CHANGED;
        } catch (Busy occupied) {
            return Check.BUSY;
        } catch (IOException | GeneralSecurityException | RuntimeException | LinkageError unavailable) {
            return Check.UNREADABLE;
        } finally {
            Arrays.fill(buffer, (byte) 0);
        }
    }

    private record Capture(Check problem, int size) {}

    private static Capture capture(Slot slot, byte[] buffer) throws IOException {
        Path directory = slot.file.getParent();
        for (Path path : List.of(directory.getParent(), directory)) {
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return new Capture(Check.MISSING, 0);
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) return new Capture(Check.UNREADABLE, 0);
        }
        Path lock = directory.resolve(".create.lock");
        if (!Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS))
            return new Capture(Files.notExists(slot.file, LinkOption.NOFOLLOW_LINKS) ? Check.MISSING : Check.UNREADABLE, 0);
        try (var gate = new DeviceFileLock(directory, 0);
             var channel = FileChannel.open(lock, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS);
             var held = gate.acquire(channel, true)) {
            if (hasPending(slot)) return new Capture(Check.PENDING, 0);
            requireNoPending(slot);
            if (Files.notExists(slot.file, LinkOption.NOFOLLOW_LINKS)) return new Capture(Check.MISSING, 0);
            if (!Files.isRegularFile(slot.file, LinkOption.NOFOLLOW_LINKS)) return new Capture(Check.UNREADABLE, 0);
            try (var in = Files.newInputStream(slot.file, LinkOption.NOFOLLOW_LINKS)) {
                int size = in.readNBytes(buffer, 0, buffer.length);
                if (in.read() != -1) throw new IOException("Oversized device file");
                return new Capture(null, size);
            }
        }
    }

    // Only public proof material may leave the locked operation. In particular, never pass
    // a PrivateKey to a screen, connection attribute or a callback on the client thread.
    LoginProof signLogin(DeviceChallenge challenge, Source source, ChoiceRequired observed)
            throws IOException, GeneralSecurityException {
        return locked(slot(challenge.serverFingerprint(), challenge.accountId()), (slot, keys) -> {
            if (source == Source.ACTIVE && (challenge.mode() == DeviceChallenge.Mode.REGISTER
                    || challenge.mode() == DeviceChallenge.Mode.INVITE)
                    && Files.notExists(slot.file, LinkOption.NOFOLLOW_LINKS) && !hasPending(slot)) {
                requireRegistrationSlot(slot);
                RegistrationLease.cleanup(slot.file.getParent(), this);
                Path staged = slot.file.resolveSibling(slot.file.getFileName() + "." + UUID.randomUUID() + ".registering");
                var fresh = publish(staged, generate(keys), slot.scope, Protection.FILE, keys);
                var registration = new Registration(slot, staged, fresh);
                try {
                    var proof = signed(challenge, fresh, registration);
                    registration.lease = RegistrationLease.create(staged, fresh.digest);
                    return proof;
                } catch (GeneralSecurityException | RuntimeException failed) {
                    if (fresh.digest.equals(snapshot(staged))) Files.delete(staged);
                    throw failed;
                }
            }
            Stored stored = switch (source) {
                case ACTIVE -> {
                    // Check and sign under the same launcher lock. Never silently select a
                    // different candidate that appeared while the player was choosing.
                    if (hasPending(slot))
                        throw pendingChoice(slot, keys);
                    yield active(slot, keys, source, challenge.mode());
                }
                case ORIGINAL, PENDING -> {
                    if (!(observed instanceof PendingChoice choice)) throw new Changed();
                    checkChoice(slot, choice, source);
                    yield source == Source.ORIGINAL ? active(slot, keys, source, challenge.mode()) : checkedPending(slot, keys).stored;
                }
                case RECOVER -> {
                    if (!(observed instanceof Unusable problem)) throw new Changed();
                    yield recover(slot, problem, keys);
                }
                case BACKUP -> {
                    yield checkedBackup(slot, observed, keys, null);
                }
            };
            return signed(challenge, stored, null);
        });
    }

    private static LoginProof signed(DeviceChallenge challenge, Stored stored, Registration registration)
            throws GeneralSecurityException {
        byte[] encoded = stored.pair.getPublic().getEncoded();
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(stored.pair.getPrivate());
        signer.update(challenge.signingBytes(encoded));
        return new LoginProof(encoded, signer.sign(), stored.protection(),
                stored.format == PORTABLE ? null : stored.digest, registration);
    }

    private Stored active(Slot slot, DeviceKeyScope keys, Source source, DeviceChallenge.Mode mode)
            throws IOException, GeneralSecurityException {
        Path target = slot.file;
        byte[] scope = slot.scope;
        // Only create a new identity on definite absence. Inaccessible keys must survive.
        if (Files.notExists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (source == Source.ORIGINAL) throw new Changed();
            requireNoPending(slot);
            return publish(target, generate(keys), scope, Protection.FILE, keys);
        }
        var stored = readCurrent(slot, keys, source == Source.ACTIVE);
        if (windows != null && stored.format == PORTABLE) {
            return publish(target, stored.pair, scope, Protection.FILE, keys);
        } else if (platform != null && source == Source.ACTIVE
                && (stored.format == PORTABLE || mode == DeviceChallenge.Mode.LOGIN)
                && Files.notExists(slot.candidate(), LinkOption.NOFOLLOW_LINKS)) {
            var wrapper = platform.wrapperFor(stored.protection, true);
            if (wrapper == null) return stored;
            var upgrade = new Upgrade(slot, stored.digest);
            try {
                return publishPlatform(target, stored.pair, scope, stored.protection, keys, wrapper, upgrade);
            } catch (GeneralSecurityException | IOException | RuntimeException | LinkageError unavailable) {
                // The original identity was already verified. Sign with it only if still current.
                upgrade.check();
                LOG.log(stored.format == PORTABLE ? System.Logger.Level.WARNING : System.Logger.Level.DEBUG,
                        "Optional protection upgrade unavailable. Existing device file retained.");
            }
        } else if (stored.protection == Protection.DPAPI && source == Source.ACTIVE) {
            // Recovery binds the exact original ciphertext. Defer optional rewrapping
            // until a successful original login has retired the pending recovery.
            try {
                return publish(target, stored.pair, scope, Protection.TPM, keys);
            } catch (WindowsTpm.Unavailable unavailable) {
                // Expected on machines without a suitable TPM.
            } catch (IOException | GeneralSecurityException failedUpgrade) {
                LOG.log(System.Logger.Level.WARNING,
                        "Could not upgrade device protection to TPM. Keeping Windows DPAPI protection.");
            }
        }
        return stored;
    }

    // Only an ordinary, bounded file that was read completely may trigger recovery.
    // Filesystem errors, unsupported versions and provider failures stay distinct.
    private Stored readCurrent(Slot slot, DeviceKeyScope keys, boolean offerBackup)
            throws IOException, GeneralSecurityException {
        if (!Files.isRegularFile(slot.file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid device key file");
        restrict(slot.file, false);
        try (var data = DeviceFileData.read(slot.file)) {
            try {
                return readVerified(data.input(), slot.scope, keys);
            } catch (Malformed | EOFException broken) {
                throw new Damaged(data.digest(), offerBackup ? availableBackup(slot, data, false, keys) : null);
            } catch (UnlockFailure locked) {
                throw new Locked(data.digest(), offerBackup ? availableBackup(slot, data, true, keys) : null);
            }
        }
    }

    private String availableBackup(Slot slot, DeviceFileData current, boolean locked, DeviceKeyScope keys) {
        if ((windows == null && platform == null) || !Files.isRegularFile(slot.backup(), LinkOption.NOFOLLOW_LINKS)) return null;
        try (var saved = DeviceFileData.read(slot.backup())) {
            String digest = saved.digest();
            if (digest.equals(current.digest())) return null;
            var verified = protectedKey(slot, saved, keys);
            // An otherwise well-formed locked file may have been copied from another
            // machine. Never switch its key or protection mode to unlock it.
            if (locked && !current.sameHeader(saved, 9 + verified.pair.getPublic().getEncoded().length)) return null;
            return digest;
        } catch (IOException | GeneralSecurityException | RuntimeException | LinkageError unusable) {
            return null;
        }
    }

    private boolean localFormat(int format) {
        return (windows != null && format == PROTECTED) || (platform != null && format == platform.format());
    }

    private Stored protectedKey(Slot slot, DeviceFileData data, DeviceKeyScope keys)
            throws GeneralSecurityException, IOException {
        if (!localFormat(data.input().readInt())) throw new IOException("Expected protected key");
        return readVerified(data.input(), slot.scope, keys);
    }

    // Called after an accepted login or rotation. Never copy a portable private
    // key. Reuse the ciphertext and do not rewrite an unchanged backup.
    void refreshBackup(String fingerprint, UUID account, byte[] expectedKey, String signedDigest)
            throws IOException, GeneralSecurityException {
        if (windows == null && platform == null) return;
        // Keep this optional step out of the login queue. The digest was computed
        // over the exact bytes we already unlocked and verified before signing.
        locked(slot(fingerprint, account), 0, (slot, keys) -> {
            requireNoPending(slot);
            try (var data = DeviceFileData.read(slot.file)) {
                var header = data.input();
                if (!data.digest().equals(signedDigest) || !localFormat(header.readInt())
                        || !Arrays.equals(readField(header, 128), expectedKey))
                    throw new Changed();
                if (Files.isRegularFile(slot.backup(), LinkOption.NOFOLLOW_LINKS)
                        && signedDigest.equals(snapshot(slot.backup()))) return null;
                data.publish(slot.backup(), () -> {
                    requireNoPending(slot);
                    if (!signedDigest.equals(snapshot(slot.file))) throw new Changed();
                });
            }
            return null;
        });
    }

    void restoreBackup(String fingerprint, UUID account, byte[] expectedKey, ChoiceRequired observed)
            throws IOException, GeneralSecurityException {
        if (expectedKey == null) throw new Changed();
        locked(slot(fingerprint, account), (slot, keys) -> {
            checkedBackup(slot, observed, keys, expectedKey);
            return null;
        });
    }

    // The choice pins both files at the prompt. Signing is read-only. Only the
    // later join callback supplies the public key accepted on this connection.
    private Stored checkedBackup(Slot slot, ChoiceRequired observed, DeviceKeyScope keys, byte[] accepted)
            throws IOException, GeneralSecurityException {
        if (observed == null || !observed.hasBackup()) throw new Changed();
        var pending = observed instanceof PendingChoice choice ? choice : null;
        if (pending == null) requireNoPending(slot);
        else checkChoice(slot, pending, Source.BACKUP);
        Unusable problem = pending == null ? (Unusable) observed : pending.previous;
        try (var current = DeviceFileData.read(slot.file); var saved = DeviceFileData.read(slot.backup())) {
            if (!problem.original.equals(current.digest()) || !problem.backup.equals(saved.digest())) throw new Changed();
            var restored = protectedKey(slot, saved, keys);
            if (accepted != null) {
                requireCandidate(restored.pair, accepted);
                if (problem instanceof Damaged) current.archive(slot.archive(".damaged.bak"), windows, slot.scope);
                else current.archive(slot.archive(".locked.bak"), null, slot.scope);
                saved.publish(slot.file, () -> {
                    if (pending == null) requireNoPending(slot);
                    else checkChoice(slot, pending, Source.BACKUP);
                    if (!problem.backup.equals(snapshot(slot.backup())) || !problem.original.equals(snapshot(slot.file)))
                        throw new Changed();
                    if (pending != null) archivePending(slot);
                });
            }
            return restored;
        }
    }

    private static KeyPair generate(DeviceKeyScope keys) throws GeneralSecurityException {
        return keys.own(KeyPairGenerator.getInstance("Ed25519").generateKeyPair());
    }

    // A missing sidecar is the common path. No directory creation or key-provider work on a probe.
    boolean hasPending(String fingerprint, UUID account) throws IOException {
        return hasPending(slot(fingerprint, account));
    }

    private static boolean hasPending(Slot slot) {
        return Files.isRegularFile(slot.candidate(), LinkOption.NOFOLLOW_LINKS);
    }

    private static void requireNoPending(Slot slot) throws IOException {
        if (!Files.notExists(slot.candidate(), LinkOption.NOFOLLOW_LINKS))
            throw new IOException("Another device key is pending");
    }

    RotationProof signRotation(String fingerprint, UUID account, byte[] expectedCurrent, UUID nonce, UUID device)
            throws IOException, GeneralSecurityException {
        return locked(slot(fingerprint, account), (slot, keys) -> {
            requireNoPending(slot);
            var existing = load(slot.file, slot.scope, keys);
            byte[] current = existing.pair.getPublic().getEncoded();
            if (!Arrays.equals(expectedCurrent, current)) throw new IOException("The current device key has changed");
            var candidate = generate(keys);
            // Sign before publishing so a failed signature cannot strand a pending identity.
            String proof = DeviceRotation.sign(nonce, account, device, candidate);
            var staged = stage(slot, ROTATE, current, candidate, existing.protection(), keys);
            return new RotationProof(staged.pair.getPublic().getEncoded(), proof);
        });
    }

    // Values 0 and 1 keep the original 1.0.21+ sidecar encoding and digest.
    private static final int ROTATE = 0, RECOVER_LOCKED = 1, RECOVER_DAMAGED = 2;

    private Stored recover(Slot slot, Unusable observed, DeviceKeyScope keys)
            throws IOException, GeneralSecurityException {
        if (!Files.notExists(slot.candidate(), LinkOption.NOFOLLOW_LINKS)
                || !observed.original.equals(snapshot(slot.file))) throw new Changed();
        try {
            readCurrent(slot, keys, false);
        } catch (Unusable unchanged) {
            if (unchanged.getClass() != observed.getClass() || !observed.original.equals(unchanged.original))
                throw new Changed();
            boolean locked = unchanged instanceof Locked;
            byte[] binding = locked ? encryptedSnapshot(slot.file) : HexFormat.of().parseHex(observed.original);
            // Explicit recovery enrolls a separate device, which may lack TPM hardware.
            return stage(slot, locked ? RECOVER_LOCKED : RECOVER_DAMAGED, binding, generate(keys), Protection.FILE, keys);
        }
        throw new Changed();
    }

    // Write and force the binding first. Only the atomic publication of the checked candidate makes
    // it pending. After a crash an orphan binding has no effect and can be replaced by the next stage.
    private Stored stage(Slot slot, int mode, byte[] original, KeyPair candidate, Protection previous, DeviceKeyScope keys)
            throws IOException, GeneralSecurityException {
        byte[] binding = binding(slot, mode, original, candidate);
        Files.deleteIfExists(slot.origin());
        try (var file = FileChannel.open(slot.origin(), StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var out = new DataOutputStream(Channels.newOutputStream(file))) {
            restrict(slot.origin(), false);
            out.writeByte(mode);
            out.write(binding);
            out.flush();
            file.force(true);
        }
        try {
            return publish(slot.candidate(), candidate, slot.scope, previous, keys);
        } finally {
            if (Files.notExists(slot.candidate(), LinkOption.NOFOLLOW_LINKS)) clearOrigin(slot);
        }
    }

    private static byte[] binding(Slot slot, int mode, byte[] original, KeyPair candidate)
            throws GeneralSecurityException {
        var hash = MessageDigest.getInstance("SHA-256");
        hash.update(slot.scope);
        hash.update((byte) mode);
        hash.update(original);
        return hash.digest(candidate.getPublic().getEncoded());
    }

    private record Pending(Stored stored, int mode, byte[] original) {}

    private Pending checkedPending(Slot slot, DeviceKeyScope keys) throws IOException, GeneralSecurityException {
        Path origin = slot.origin();
        if (!Files.isRegularFile(origin, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Missing device key binding");
        try (var in = new DataInputStream(Files.newInputStream(origin, LinkOption.NOFOLLOW_LINKS))) {
            int mode = in.readUnsignedByte();
            byte[] expected = in.readNBytes(32);
            if (mode > RECOVER_DAMAGED || expected.length != 32 || in.read() != -1) throw new IOException("Invalid device key binding");
            var staged = load(slot.candidate(), slot.scope, keys);
            if (windows != null && staged.format != PROTECTED) throw new IOException("Unprotected pending key");
            // Normal rotation survives DPAPI-to-TPM rewrapping. Locked recovery must match the
            // exact encrypted file the player saw before confirming, even if it now opens again.
            byte[] original = switch (mode) {
                case RECOVER_LOCKED -> encryptedSnapshot(slot.file);
                case RECOVER_DAMAGED -> HexFormat.of().parseHex(snapshot(slot.file));
                default -> {
                    var current = load(slot.file, slot.scope, keys);
                    if (!staged.protection.canReplace(current.protection))
                        throw new IOException("Pending key would lower device protection");
                    yield current.pair.getPublic().getEncoded();
                }
            };
            if (!Arrays.equals(expected, binding(slot, mode, original, staged.pair)))
                throw new IOException("The pending key no longer matches this device");
            return new Pending(staged, mode, original);
        }
    }

    private PendingChoice pendingChoice(Slot slot, DeviceKeyScope keys) throws IOException, GeneralSecurityException {
        String original = snapshot(slot.file);
        Sidecars staged;
        try {
            staged = sidecars(slot);
        } catch (IOException unreadable) {
            // An unreadable / oversized candidate must not strand a usable original.
            // Without its snapshot the candidate cannot be used or moved.
            return new PendingChoice(original, null, null);
        }
        // A failed or cancelled re-enrollment must not hide the usable backup.
        // The mode is only a UI hint. checkedPending verifies the binding on use.
        if (!staged.binding().isEmpty()) {
            try (var in = Files.newInputStream(slot.origin(), LinkOption.NOFOLLOW_LINKS)) {
                int mode = in.read();
                if (mode == RECOVER_DAMAGED || mode == RECOVER_LOCKED) readCurrent(slot, keys, true);
            } catch (Unusable previous) {
                if (previous.original.equals(original)) return new PendingChoice(original, staged, previous);
            } catch (IOException | GeneralSecurityException ignored) {
                // Preserve the ordinary pending choices when inspection isn't conclusive.
            }
        }
        return new PendingChoice(original, staged, null);
    }

    private static Sidecars sidecars(Slot slot) throws IOException, GeneralSecurityException {
        return new Sidecars(snapshot(slot.candidate()),
                Files.notExists(slot.origin(), LinkOption.NOFOLLOW_LINKS) ? "" : snapshot(slot.origin()));
    }

    private static void checkChoice(Slot slot, PendingChoice choice, Source source)
            throws Changed, GeneralSecurityException {
        try {
            boolean stagedMatches = choice.sidecars == null
                    ? source == Source.ORIGINAL
                    : choice.sidecars.equals(sidecars(slot));
            if (stagedMatches && choice.original.equals(snapshot(slot.file))) return;
        } catch (IOException missing) {
            // Another launcher may have finished or discarded the attempt.
        }
        throw new Changed();
    }

    private static String snapshot(Path file) throws IOException, GeneralSecurityException {
        try (var data = DeviceFileData.read(file)) { return data.digest(); }
    }

    void keepOriginal(String fingerprint, UUID account, byte[] original, Sidecars declined)
            throws IOException, GeneralSecurityException {
        locked(slot(fingerprint, account), (slot, keys) -> {
            var active = load(slot.file, slot.scope, keys).pair;
            if (!Arrays.equals(active.getPublic().getEncoded(), original)
                    || !sidecars(slot).equals(declined)) throw new Changed();
            archivePending(slot);
            return null;
        });
    }

    private static void archivePending(Slot slot) throws IOException {
        String name = slot.file.getFileName() + "." + UUID.randomUUID();
        Files.move(slot.candidate(), slot.file.resolveSibling(name + ".pending.bak"), StandardCopyOption.ATOMIC_MOVE);
        if (Files.isRegularFile(slot.origin(), LinkOption.NOFOLLOW_LINKS))
            Files.move(slot.origin(), slot.file.resolveSibling(name + ".pending.origin.bak"), StandardCopyOption.ATOMIC_MOVE);
    }

    String promote(String fingerprint, UUID account, byte[] expectedNew) throws IOException, GeneralSecurityException {
        return locked(slot(fingerprint, account), (slot, keys) -> {
            var staged = sidecars(slot);
            var change = checkedPending(slot, keys);
            requireCandidate(change.stored.pair, expectedNew);
            if (change.mode != ROTATE) {
                try (var current = DeviceFileData.read(slot.file)) {
                    if (change.mode == RECOVER_DAMAGED) {
                        if (!current.digest().equals(HexFormat.of().formatHex(change.original))) throw new Changed();
                        current.archive(slot.archive(".damaged.bak"), windows, slot.scope);
                    } else {
                        Path archive = slot.archive(".locked.bak");
                        current.archive(archive, null, slot.scope);
                        if (!Arrays.equals(change.original, encryptedSnapshot(archive))) throw new Changed();
                    }
                    if (!current.digest().equals(snapshot(slot.file))) throw new Changed();
                }
            }
            if (!staged.equals(sidecars(slot)) || !change.stored.digest.equals(staged.candidate())) throw new Changed();
            Files.move(slot.candidate(), slot.file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            clearOrigin(slot);
            return change.stored.format == PORTABLE ? null : change.stored.digest;
        });
    }

    void discard(String fingerprint, UUID account, byte[] expectedNew) throws IOException, GeneralSecurityException {
        locked(slot(fingerprint, account), (slot, keys) -> {
            if (Files.notExists(slot.candidate(), LinkOption.NOFOLLOW_LINKS)) return null;
            requireCandidate(load(slot.candidate(), slot.scope, keys).pair, expectedNew);
            Files.delete(slot.candidate());
            clearOrigin(slot);
            return null;
        });
    }

    private static void requireCandidate(KeyPair candidate, byte[] expectedNew) throws IOException {
        if (!Arrays.equals(expectedNew, candidate.getPublic().getEncoded())) throw new IOException("Pending device key changed");
    }

    private static void clearOrigin(Slot slot) {
        try {
            Files.deleteIfExists(slot.origin());
        } catch (IOException ignored) {
            // The candidate is already gone. A stale digest alone never selects an identity.
            LOG.log(System.Logger.Level.WARNING, "Could not remove unused device key binding.");
        }
    }

    private static byte[] encryptedSnapshot(Path file) throws IOException, GeneralSecurityException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid locked device file");
        try (var in = new DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            int format = in.readInt();
            if (format != PROTECTED && !PlatformProtector.known(format)) throw new IOException("Expected protected device key");
            byte[] encrypted = in.readNBytes(2 + 128 + 2 + MAX_BLOB);
            if (in.read() != -1) throw new IOException("Oversized locked device file");
            var digest = MessageDigest.getInstance("SHA-256");
            if (format != PROTECTED) digest.update((byte) format); // Keep the original Windows recovery binding.
            return digest.digest(encrypted);
        }
    }

    private record Upgrade(Slot slot, String original) {
        void check() throws IOException, GeneralSecurityException {
            if (!Files.notExists(slot.candidate(), LinkOption.NOFOLLOW_LINKS)
                    || !original.equals(snapshot(slot.file))) throw new Changed();
        }
    }

    private Stored publishPlatform(Path target, KeyPair pair, byte[] scope, Protection previous, DeviceKeyScope keys,
                                   PlatformProtector.Wrapper wrapper, Upgrade upgrade)
            throws IOException, GeneralSecurityException {
        byte[] secret = pair.getPrivate().getEncoded();
        byte[] blob;
        try {
            blob = wrapper.wrap(secret, scope);
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
        try {
            if (blob.length == 0 || blob.length > MAX_BLOB) throw new IOException("Invalid protected key length");
            return writeChecked(target, pair.getPublic().getEncoded(), blob, scope, platform.format(), previous, keys, upgrade);
        } finally {
            Arrays.fill(blob, (byte) 0);
        }
    }

    private Stored publish(Path target, KeyPair pair, byte[] scope, Protection previous, DeviceKeyScope keys)
            throws IOException, GeneralSecurityException {
        if (platform != null) {
            try {
                return publishPlatform(target, pair, scope, previous, keys, platform.wrapperFor(previous, false), null);
            } catch (Busy | java.io.InterruptedIOException busy) {
                throw busy;
            } catch (IOException | GeneralSecurityException | RuntimeException | LinkageError unavailable) {
                // Only an unprotected identity (or explicit enrollment) may use the legacy format.
                if (previous != Protection.FILE || !Files.notExists(target, LinkOption.NOFOLLOW_LINKS))
                    throw new IOException("Cannot retain platform protection", unavailable);
                LOG.log(System.Logger.Level.WARNING, "Local protection unavailable. Using private file permissions.");
            }
        }
        byte[] secret = pair.getPrivate().getEncoded();
        byte[] data = secret;
        try {
            if (windows != null) {
                try {
                    data = previous == Protection.TPM ? windows.protectWithTpm(secret, scope) : windows.protect(secret, scope);
                } finally {
                    // Never retain plaintext while writing and verifying a Windows envelope.
                    Arrays.fill(secret, (byte) 0);
                }
            }
            if (data.length == 0 || data.length > MAX_BLOB) throw new IOException("Invalid protected key length");
            return writeChecked(target, pair.getPublic().getEncoded(), data, scope,
                    windows == null ? PORTABLE : PROTECTED, previous, keys, null);
        } finally {
            Arrays.fill(data, (byte) 0);
        }
    }

    private Stored writeChecked(Path target, byte[] publicKey, byte[] data, byte[] scope,
                                int format, Protection previous, DeviceKeyScope keys, Upgrade upgrade)
            throws IOException, GeneralSecurityException {
        Path staged = Files.createTempFile(target.getParent(), ".device-", ".tmp");
        try {
            restrict(staged, false);
            try (FileChannel file = FileChannel.open(staged, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var out = new DataOutputStream(Channels.newOutputStream(file))) {
                out.writeInt(format);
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
                verified = load(staged, scope, keys);
            } catch (UnlockFailure locked) {
                throw new IOException("Could not verify the new device file", locked);
            }
            if (verified.format != format || !verified.protection.canReplace(previous)
                    || !Arrays.equals(publicKey, verified.pair.getPublic().getEncoded()))
                throw new IOException("Staged device key mismatch");
            if (upgrade != null) {
                if (verified.protection == previous) throw new IOException("No protection upgrade");
                upgrade.check();
            }
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            if (windows != null) {
                LOG.log(System.Logger.Level.INFO, verified.protection == Protection.DPAPI
                        ? "Device key protected by Windows DPAPI (machine and user)."
                        : "Device key protected by TPM 2.0 and Windows DPAPI.");
            }
            return verified;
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

    static void restrict(Path path, boolean directory) throws IOException {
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

    enum Protection {
        FILE, DPAPI, TPM, ANDROID_APP, ANDROID_KEYSTORE, ANDROID_HARDWARE, LINUX_TPM, MAC_KEYCHAIN, MAC_ENCLAVE;

        boolean canReplace(Protection previous) {
            return previous == this || previous == FILE || (previous == DPAPI && this == TPM)
                    || (previous == ANDROID_APP && (this == ANDROID_KEYSTORE || this == ANDROID_HARDWARE))
                    || (previous == ANDROID_KEYSTORE && this == ANDROID_HARDWARE)
                    || (previous == MAC_KEYCHAIN && this == MAC_ENCLAVE);
        }
    }

    // Only a verified read (including post-migration readback) determines the displayed protection.
    private record Stored(KeyPair pair, int format, Protection protection, String digest) {}

    private Stored load(Path file, byte[] scope, DeviceKeyScope keys)
            throws IOException, GeneralSecurityException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid device key file");
        restrict(file, false);
        try (var in = new DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
            return readVerified(in, scope, keys);
        }
    }

    private Stored readVerified(DataInputStream source, byte[] scope, DeviceKeyScope keys)
            throws IOException, GeneralSecurityException {
        var hash = MessageDigest.getInstance("SHA-256");
        var in = new DataInputStream(new DigestInputStream(source, hash));
        var factory = KeyFactory.getInstance("Ed25519");
        int format = in.readInt();
        if (format != PORTABLE && format != PROTECTED && !PlatformProtector.known(format)) {
            if ((format >>> 8) == (PORTABLE >>> 8)) throw new IOException("Unsupported device key version");
            throw new Malformed("Invalid device key format");
        }
        java.security.PublicKey publicKey;
        try {
            publicKey = factory.generatePublic(new X509EncodedKeySpec(readField(in, 128)));
        } catch (InvalidKeySpecException invalid) {
            throw new Malformed("Invalid device public key");
        }
        byte[] data = readField(in, format == PORTABLE ? 128 : MAX_BLOB);
        byte[] secret = data;
        KeyPair pair;
        Protection protection = Protection.FILE;
        try {
            if (in.read() != -1) throw new Malformed("Trailing device key data");
            if (format != PORTABLE) {
                if (!localFormat(format)) throw new UnlockFailure(null);
                try {
                    if (format == PROTECTED) {
                        protection = windows.usesMachineDpapi(data) ? Protection.DPAPI : Protection.TPM;
                        secret = windows.unprotect(data, scope);
                    } else {
                        var opened = platform.open(data, scope);
                        secret = opened.secret();
                        protection = opened.protection();
                    }
                } catch (GeneralSecurityException | IOException | RuntimeException | LinkageError ex) {
                    throw new UnlockFailure(ex);
                }
                if (secret.length == 0 || secret.length > 128) throw new IOException("Invalid private key length");
            }
            pair = keys.own(new KeyPair(publicKey, factory.generatePrivate(new PKCS8EncodedKeySpec(secret))));
        } catch (InvalidKeySpecException invalid) {
            if (format != PORTABLE) throw invalid; // A provider may have returned unusable data.
            throw new Malformed("Invalid portable private key");
        } finally {
            Arrays.fill(secret, (byte) 0);
            if (data != secret) Arrays.fill(data, (byte) 0);
        }
        var check = Signature.getInstance("Ed25519");
        check.initSign(pair.getPrivate());
        check.update(publicKey.getEncoded());
        byte[] proof = check.sign();
        check.initVerify(publicKey);
        check.update(publicKey.getEncoded());
        if (!check.verify(proof)) throw new Malformed("Device key pair mismatch");
        return new Stored(pair, format, protection, HexFormat.of().formatHex(hash.digest()));
    }

    private static byte[] readField(DataInputStream in, int maximum) throws IOException {
        int size = in.readUnsignedShort();
        if (size == 0 || size > maximum) throw new Malformed("Invalid device key length");
        byte[] data = new byte[size];
        try {
            in.readFully(data);
            return data;
        } catch (IOException | RuntimeException failure) {
            Arrays.fill(data, (byte) 0);
            throw failure;
        }
    }
}
