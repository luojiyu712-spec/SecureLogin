package com.securelogin.client;

import com.securelogin.network.DeviceChallenge;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Source.ACTIVE;
import static com.securelogin.network.DeviceChallenge.Mode.*;
import static org.junit.Assert.*;

/** Each call opens a new store. Account IDs, not directory enumeration order, set the expected rank. */
public class RegistrationSweepTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private static final String SERVER = "3d".repeat(32);
    private final List<DeviceKeyStore.Registration> handles = new ArrayList<>();

    @After public void releaseHandles() {
        handles.forEach(DeviceKeyStore.Registration::release);
    }

    private Path directory() { return temp.getRoot().toPath().resolve("devices").resolve(SERVER); }
    private static UUID id(int rank) { return new UUID(0x1111111111114111L, Long.MIN_VALUE + rank); }
    private static Path marker(Path path) { return path.resolveSibling(path.getFileName() + ".lock"); }

    private DeviceKeyStore.LoginProof sign(Path dir, int rank, DeviceChallenge.Mode mode) throws Exception {
        var store = new DeviceKeyStore(dir.getParent(), null);
        var challenge = DeviceChallenge.create(dir.getFileName().toString(), id(rank), mode,
                System.currentTimeMillis() + 60_000);
        var proof = store.signLogin(challenge, ACTIVE, null);
        if (proof.registration() != null) handles.add(proof.registration());
        assertTrue(challenge.verify(proof.key(), proof.signature()));
        return proof;
    }

    private void sweep(Path dir) throws Exception {
        var attempt = sign(dir, 900, INVITE);
        assertNotNull(attempt.registration());
        attempt.registration().discard();
    }

    private static Path staged(Path dir, int rank) throws IOException {
        try (var paths = Files.list(dir)) {
            var found = paths.filter(p -> p.getFileName().toString().startsWith(id(rank) + ".device.")
                    && p.toString().endsWith(".registering")).toList();
            assertEquals(1, found.size());
            return found.get(0);
        }
    }

    private static void pair(Path path, boolean present) {
        for (var p : List.of(path, marker(path)))
            assertTrue(p.toString(), present ? Files.isRegularFile(p) : Files.notExists(p));
    }

    private static Path filler(Path dir, int rank) {
        return dir.resolve(id(rank) + ".device." + id(999) + ".registering");
    }

    // Strictly matching names, invalid records. Never copy a usable registration for padding.
    private static void pad(Path dir, int start, int end) throws IOException {
        for (int rank = end; rank >= start; rank--) {
            var path = filler(dir, rank);
            Files.write(path, new byte[]{1, 2, 3});
            Files.write(marker(path), new byte[36]);
        }
    }

    private Path abandonedLast(Path dir, int rank) throws Exception {
        sign(dir, rank, REGISTER).registration().release();
        var path = staged(dir, rank);
        pair(path, true);
        pad(dir, 1, rank - 1);
        return path;
    }

    private static Set<Path> entries(Path root) throws IOException {
        try (var walk = Files.walk(root)) { return Set.copyOf(walk.toList()); }
    }

    private void boundary(int rank, int passes) throws Exception {
        var dir = directory();
        var old = abandonedLast(dir, rank);
        var root = temp.getRoot().toPath();
        var names = entries(root);
        for (int pass = 1; pass < passes; pass++) {
            sweep(dir);
            pair(old, true);
            assertEquals(names, entries(root));
        }
        sweep(dir);
        pair(old, false);
        var expected = new java.util.HashSet<>(names);
        expected.remove(old);
        expected.remove(marker(old));
        assertEquals(expected, entries(root));
        for (int i = 1; i < rank; i++) {
            assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(filler(dir, i)));
            assertArrayEquals(new byte[36], Files.readAllBytes(marker(filler(dir, i))));
        }
    }

    @Test public void sixteenthRecordFitsInFirstPass() throws Exception { boundary(16, 1); }
    @Test public void seventeenthRecordWaitsForSecondPass() throws Exception { boundary(17, 2); }
    @Test public void thirtySecondRecordFitsInSecondPass() throws Exception { boundary(32, 2); }
    @Test public void thirtyThirdRecordWaitsForThirdPass() throws Exception { boundary(33, 3); }

    @Test public void activeLeaseCountsTowardBudgetAndCanStillConfirmAfterSeveralPasses() throws Exception {
        var dir = directory();
        var live = sign(dir, 1, REGISTER);
        var busy = staged(dir, 1);
        sign(dir, 17, INVITE).registration().release();
        var old = staged(dir, 17);
        pad(dir, 2, 16);
        sweep(dir);
        pair(old, true);
        sweep(dir);
        pair(old, false);
        pair(busy, true);
        live.registration().confirm();
        pair(busy, false);
        assertArrayEquals(live.key(), sign(dir, 1, LOGIN).key());
    }

    @Test public void wrapsToAnEarlierLeaseReleasedAfterTheFirstPass() throws Exception {
        var dir = directory();
        var live = sign(dir, 1, REGISTER);
        var first = staged(dir, 1);
        pad(dir, 2, 17);
        sweep(dir);
        pair(first, true);
        live.registration().release();
        sweep(dir);
        pair(first, false);
    }

    @Test public void aSmallBatchResetsThePreviousPositionBeforeTheDirectoryGrowsAgain() throws Exception {
        var dir = directory();
        var live = sign(dir, 17, INVITE);
        var path = staged(dir, 17);
        pad(dir, 1, 16);
        sweep(dir);
        Files.delete(marker(filler(dir, 16)));
        Files.delete(filler(dir, 16));
        sweep(dir);
        pair(path, true);
        pad(dir, 16, 16);
        live.registration().release();
        sweep(dir);
        pair(path, true);
        sweep(dir);
        pair(path, false);
    }

    private void independent(Path other) throws Exception {
        var dir = directory();
        var first = abandonedLast(dir, 17);
        var second = abandonedLast(other, 17);
        sweep(dir);
        pair(first, true);
        sweep(other);
        pair(second, true);
        sweep(dir);
        pair(first, false);
        sweep(other);
        pair(second, false);
    }

    @Test public void differentServersDoNotShareProgress() throws Exception {
        independent(directory().resolveSibling("3e".repeat(32)));
    }

    @Test public void sameServerInAnotherLauncherHasIndependentProgress() throws Exception {
        independent(temp.newFolder().toPath().resolve("devices").resolve(SERVER));
    }

    @Test public void onlyNewRegistrationAdvancesProgress() throws Exception {
        var dir = directory();
        var old = abandonedLast(dir, 33);
        sweep(dir);
        var original = sign(dir, 700, LOGIN);
        assertNull(sign(dir, 701, MIGRATE).registration());
        for (var mode : DeviceChallenge.Mode.values()) {
            var proof = sign(dir, 700, mode);
            assertNull(proof.registration());
            assertArrayEquals(original.key(), proof.key());
        }
        sign(dir, 702, REGISTER).registration().discard();
        pair(old, true);
        sweep(dir);
        pair(old, false);
    }

    @Test public void deletionOfLastCheckedNameDoesNotSkipItsSuccessor() throws Exception {
        var dir = directory();
        var old = abandonedLast(dir, 17);
        pad(dir, 18, 33);
        sweep(dir);
        pair(old, true);
        Files.delete(marker(filler(dir, 16)));
        Files.delete(filler(dir, 16));
        sweep(dir);
        pair(old, false);
    }

    @Test public void insertionBeforeLastCheckedNameDoesNotRepeatWork() throws Exception {
        var dir = directory();
        var old = abandonedLast(dir, 32);
        sweep(dir);
        pair(old, true);
        pad(dir, 0, 0);
        sweep(dir);
        pair(old, false);
        pair(filler(dir, 0), true);
    }

    @Test public void namesOutsideThePatternDoNotConsumeTheRecordBudget() throws Exception {
        var dir = directory();
        var old = abandonedLast(dir, 16);
        for (int i = 0; i < 20; i++)
            Files.createFile(dir.resolve("000-" + i + ".device." + id(i) + ".registering.lock"));
        sweep(dir);
        pair(old, false);
    }
}
