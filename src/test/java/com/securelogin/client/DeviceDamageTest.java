package com.securelogin.client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static com.securelogin.client.DeviceKeyStore.Check.*;
import static com.securelogin.client.DeviceKeyStore.Source.ACTIVE;
import static com.securelogin.client.DeviceKeyStore.Source.RECOVER;
import static com.securelogin.client.DeviceProofs.*;
import static org.junit.Assert.*;

/** Simulate recovery across launcher restarts using only portable keys in a temporary directory. */
public class DeviceDamageTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();
    private static final String SERVER = "ad".repeat(32);
    private final UUID account = UUID.randomUUID();
    private byte[] original;
    private Path root() { return folder.getRoot().toPath().resolve("devices"); }
    private Path file() { return root().resolve(SERVER).resolve(account + ".device"); }
    private Path origin() { return file().resolveSibling(account + ".device.pending.origin"); }
    private DeviceKeyStore store() { return new DeviceKeyStore(root(), null); }

    @Before public void createIdentity() throws Exception {
        original = active(store(), SERVER, account).key();
    }

    private DeviceKeyStore.Damaged damagePrompt() {
        return assertThrows(DeviceKeyStore.Damaged.class, () -> login(store(), SERVER, account, ACTIVE, null));
    }

    private byte[] stageRecovery() throws Exception {
        return login(store(), SERVER, account, RECOVER, damagePrompt()).key();
    }

    private List<Path> archives() throws IOException {
        try (var entries = Files.list(file().getParent())) {
            return entries.filter(p -> p.toString().endsWith(".damaged.bak")).toList();
        }
    }

    private void assertNoRecoveryFiles() throws IOException {
        assertFalse(store().hasPending(SERVER, account));
        assertTrue(Files.notExists(origin()));
        assertTrue(archives().isEmpty());
    }

    @Test public void inspectionAndDismissedPromptsNeverModifyTheDevice() throws Exception {
        var valid = Files.readAllBytes(file());
        var badLength = valid.clone();
        badLength[4] = badLength[5] = 0;
        var mismatched = valid.clone();
        var different = active(store(), SERVER, UUID.randomUUID()).key();
        System.arraycopy(different, 0, mismatched, 6, different.length);
        for (var broken : List.of(new byte[0], Arrays.copyOf(valid, 3), Arrays.copyOf(valid, valid.length - 1),
                badLength, mismatched, Arrays.copyOf(valid, valid.length + 1))) {
            Files.write(file(), broken);
            var modified = Files.getLastModifiedTime(file());
            assertEquals(DAMAGED, store().inspect(SERVER, account, original));
            damagePrompt();
            assertTrue(Arrays.equals(broken, Files.readAllBytes(file())));
            assertEquals(modified, Files.getLastModifiedTime(file()));
            assertNoRecoveryFiles();
        }
        Files.write(file(), valid);
        assertEquals(MATCH, store().inspect(SERVER, account, original));
        assertArrayEquals(original, active(store(), SERVER, account).key());
        assertNoRecoveryFiles();
    }

    @Test public void interruptedEnrollmentResumesTheSameKeyAndArchivesOnlyOnConfirmation() throws Exception {
        var broken = new byte[]{0x53, 0x4c, 0x4b};
        Files.write(file(), broken);
        byte[] next = stageRecovery();
        assertFalse(Arrays.equals(original, next));
        assertEquals(PENDING, store().inspect(SERVER, account, original));
        assertArrayEquals(next, pending(store(), SERVER, account).key());
        assertThrows(IOException.class, () -> store().promote(SERVER, account, original));
        assertTrue(archives().isEmpty());
        assertArrayEquals(broken, Files.readAllBytes(file()));

        store().promote(SERVER, account, next);
        assertFalse(store().hasPending(SERVER, account));
        assertTrue(Files.notExists(origin()));
        assertEquals(1, archives().size());
        assertArrayEquals(broken, Files.readAllBytes(archives().get(0)));
        assertArrayEquals(next, active(store(), SERVER, account).key());
        assertEquals(MATCH, store().inspect(SERVER, account, next));
    }

    @Test public void emptyExistingFileIsArchivedAndNeverTreatedAsFirstLogin() throws Exception {
        Files.write(file(), new byte[0]);
        byte[] next = stageRecovery();
        assertEquals(0L, Files.size(file()));
        assertTrue(archives().isEmpty());
        store().promote(SERVER, account, next);
        assertEquals(1, archives().size());
        assertEquals(0L, Files.size(archives().get(0)));
        assertArrayEquals(next, active(store(), SERVER, account).key());
    }

    @Test public void staleConsentCannotStageAgainstDifferentDamageOrARepairedFile() throws Exception {
        var valid = Files.readAllBytes(file());
        Files.write(file(), new byte[]{1, 2, 3});
        var choice = damagePrompt();
        for (var replacement : List.of(new byte[]{1, 2, 4}, valid)) {
            Files.write(file(), replacement);
            assertThrows(DeviceKeyStore.Changed.class, () -> login(store(), SERVER, account, RECOVER, choice));
            assertTrue(Arrays.equals(replacement, Files.readAllBytes(file())));
            assertNoRecoveryFiles();
        }
        assertArrayEquals(original, active(store(), SERVER, account).key());
    }

    @Test public void changesAfterStagingPreventBothResumeAndPromotion() throws Exception {
        byte[] damaged = {4, 5, 6};
        Files.write(file(), damaged);
        byte[] next = stageRecovery();
        var before = prompt(store(), SERVER, account).sidecars;
        var changed = new byte[]{7, 5, 6};
        Files.write(file(), changed);
        assertThrows(IOException.class, () -> pending(store(), SERVER, account));
        assertThrows(IOException.class, () -> store().promote(SERVER, account, next));
        assertArrayEquals(changed, Files.readAllBytes(file()));
        assertEquals(before, prompt(store(), SERVER, account).sidecars);
        assertTrue(archives().isEmpty());
        Files.write(file(), damaged);
        assertArrayEquals(next, pending(store(), SERVER, account).key());
    }

    @Test public void oversizedAndNonRegularFilesAreNotOfferedForReplacement() throws Exception {
        var oversized = new byte[8329];
        Files.write(file(), oversized);
        assertUnreadable();
        assertArrayEquals(oversized, Files.readAllBytes(file()));
        Files.delete(file());
        Files.createDirectory(file());
        assertUnreadable();
        assertTrue(Files.isDirectory(file()));
    }

    private void assertUnreadable() throws IOException {
        assertEquals(UNREADABLE, store().inspect(SERVER, account, original));
        var failure = assertThrows(IOException.class, () -> login(store(), SERVER, account, ACTIVE, null));
        assertFalse(failure instanceof DeviceKeyStore.ChoiceRequired);
        assertNoRecoveryFiles();
    }
}
