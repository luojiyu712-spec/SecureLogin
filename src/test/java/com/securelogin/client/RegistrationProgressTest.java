package com.securelogin.client;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.Test;

import static org.junit.Assert.*;

/** No dependency on filesystem support for extended attributes. */
public class RegistrationProgressTest {
    private static final String ATTRIBUTE = "SecureLogin.registration.v1";
    private static final String SERVER = "ba".repeat(32);
    private static final List<String> NAMES = IntStream.range(0, 33).mapToObj(i -> name(i * 10)).toList();
    private static final List<String> SMALL = NAMES.subList(0, 16);

    private static String name(int rank) {
        var account = new UUID(0x1122334455664778L, Long.MIN_VALUE + rank);
        var attempt = new UUID(0x1234123412344567L, Long.MIN_VALUE + rank);
        return account + ".device." + attempt + ".registering.lock";
    }

    private enum Fault { NONE, UNSUPPORTED, DENIED, SIZE, OVERSIZE, READ, SHORT_READ, WRITE, SHORT_WRITE, DELETE }

    private static final class View implements UserDefinedFileAttributeView {
        byte[] value;
        Fault fault = Fault.NONE;
        int reads, writes, deletes;

        View() {}
        View(byte[] saved) { value = saved.clone(); }

        private void available() {
            if (fault == Fault.UNSUPPORTED) throw new UnsupportedOperationException();
            if (fault == Fault.DENIED) throw new SecurityException();
        }

        @Override public String name() { return "user"; }

        @Override public List<String> list() {
            available();
            return value == null ? List.of("other") : List.of("other", ATTRIBUTE);
        }

        @Override public int size(String name) throws IOException {
            available();
            assertEquals(ATTRIBUTE, name);
            if (value == null || fault == Fault.SIZE) throw new IOException("Cannot read size");
            return fault == Fault.OVERSIZE ? Integer.MAX_VALUE : value.length;
        }

        @Override public int read(String name, ByteBuffer dst) throws IOException {
            available();
            assertEquals(ATTRIBUTE, name);
            reads++;
            if (value == null || fault == Fault.READ) throw new IOException("Cannot read attribute");
            int size = value.length - (fault == Fault.SHORT_READ ? 1 : 0);
            dst.put(value, 0, size);
            return size;
        }

        @Override public int write(String name, ByteBuffer src) throws IOException {
            available();
            assertEquals(ATTRIBUTE, name);
            writes++;
            if (fault == Fault.WRITE) throw new IOException("Read only");
            value = new byte[src.remaining() - (fault == Fault.SHORT_WRITE ? 1 : 0)];
            src.get(value);
            return value.length;
        }

        @Override public void delete(String name) throws IOException {
            available();
            assertEquals(ATTRIBUTE, name);
            deletes++;
            if (fault == Fault.DELETE) throw new IOException("Read only");
            value = null;
        }
    }

    private static int advance(View view, List<String> names, String after) {
        return RegistrationProgress.advance(view, SERVER, names, 16, after);
    }

    private static byte[] firstPass() {
        var view = new View();
        assertEquals(0, advance(view, NAMES, null));
        assertNotNull(view.value);
        return view.value;
    }

    @Test public void restartUsesOnlySavedBytesAndWrapsAtTheEnd() {
        var view = new View();
        for (int index : new int[]{0, 16, 32, 15, 31, 14}) {
            assertEquals(index, advance(view, NAMES, null));
            view = new View(view.value);
        }
    }

    @Test public void validAttributeTakesPriorityOverStaleMemory() {
        var view = new View(firstPass());
        assertEquals(16, advance(view, NAMES, NAMES.get(5)));
        assertEquals(32, advance(view, NAMES, NAMES.get(1)));
    }

    @Test public void nullViewUsesExactOrMissingMemoryNameAndWraps() {
        assertEquals(0, advance(null, NAMES, null));
        assertEquals(16, advance(null, NAMES, NAMES.get(15)));
        assertEquals(16, advance(null, NAMES, name(155)));
        assertEquals(0, advance(null, NAMES, NAMES.get(32)));
        assertEquals(0, advance(null, NAMES, name(400)));
    }

    @Test public void insertionAfterTheLastCheckedNameIsNotSkipped() {
        var changed = new ArrayList<>(NAMES);
        changed.add(16, name(155));
        int next = advance(new View(firstPass()), List.copyOf(changed), null);
        assertEquals(name(155), changed.get(next));
    }

    @Test public void missingLastNameUsesTheSavedSuccessor() {
        var changed = new ArrayList<>(NAMES);
        changed.remove(15);
        int next = advance(new View(firstPass()), List.copyOf(changed), NAMES.get(4));
        assertEquals(NAMES.get(16), changed.get(next));
    }

    @Test public void bothMissingNamesFallBackToMemoryOrTheBeginning() {
        var changed = new ArrayList<>(NAMES);
        changed.subList(15, 17).clear();
        var names = List.copyOf(changed);
        assertEquals(15, advance(new View(firstPass()), names, name(150)));
        assertEquals(0, advance(new View(firstPass()), names, null));
    }

    @Test public void backToSixteenRetiresOnlyValidProgress() {
        var view = new View(firstPass());
        assertEquals(0, advance(view, SMALL, name(50)));
        assertNull(view.value);
        assertEquals(1, view.deletes);
        assertEquals(0, advance(view, NAMES, null));
        assertEquals(0, advance(view, List.of(), name(50)));
        assertNull(view.value);
    }

    @Test public void smallDirectoryDoesNotAcquireAnAttribute() {
        var view = new View();
        assertEquals(0, advance(view, SMALL, name(30)));
        assertEquals(0, advance(view, List.of(), null));
        assertNull(view.value);
        assertEquals(0, view.writes);
    }

    private static void untouched(View view, String server) {
        byte[] before = view.value.clone();
        assertEquals(4, RegistrationProgress.advance(view, server, NAMES, 16, name(30)));
        assertEquals(0, RegistrationProgress.advance(view, server, SMALL, 16, name(30)));
        assertEquals(0, view.writes);
        assertEquals(0, view.deletes);
        assertArrayEquals(before, view.value);
    }

    @Test public void unrelatedServerCannotConsumeOrOverwriteTheHint() {
        var view = new View(firstPass());
        untouched(view, "bc".repeat(32));
        assertEquals(16, advance(view, NAMES, null));
    }

    @Test public void damagedOrUnknownPayloadIsNeverRewrittenOrRemoved() {
        byte[] valid = firstPass();
        for (int position : new int[]{0, valid.length / 2, valid.length - 1}) {
            var view = new View(valid);
            view.value[position] ^= 1;
            untouched(view, SERVER);
        }
        untouched(new View(Arrays.copyOf(valid, valid.length - 1)), SERVER);
        untouched(new View(Arrays.copyOf(valid, valid.length + 1)), SERVER);
        untouched(new View(new byte[0]), SERVER);
    }

    @Test public void hugeReportedSizeIsRejectedBeforeReading() {
        var view = new View(firstPass());
        view.fault = Fault.OVERSIZE;
        untouched(view, SERVER);
        assertEquals(0, view.reads);
    }

    @Test public void unsupportedOrInaccessibleAttributesDoNotBlockMemoryProgress() {
        for (var failure : List.of(Fault.UNSUPPORTED, Fault.DENIED)) {
            var view = new View(firstPass());
            view.fault = failure;
            untouched(view, SERVER);
        }
    }

    @Test public void failedOrShortReadDoesNotOverwriteExistingProgress() {
        for (var failure : List.of(Fault.SIZE, Fault.READ, Fault.SHORT_READ)) {
            var view = new View(firstPass());
            view.fault = failure;
            untouched(view, SERVER);
        }
    }

    @Test public void unwritableDirectoryStillAdvancesFromMemory() {
        var view = new View();
        view.fault = Fault.WRITE;
        assertEquals(12, advance(view, NAMES, name(110)));
        assertTrue(view.writes > 0);
        assertNull(view.value);
    }

    @Test public void staleReadableAttributeCannotPinRepeatedAttemptsWhenWritesFail() {
        var original = firstPass();
        var view = new View(original);
        view.fault = Fault.WRITE;
        assertEquals(0, advance(view, NAMES, null));
        assertEquals(16, advance(view, NAMES, NAMES.get(15)));
        assertEquals(32, advance(view, NAMES, NAMES.get(31)));
        assertArrayEquals(original, view.value);
    }

    @Test public void shortWriteFallsBackAndThePartialRecordIsNotTrusted() {
        var view = new View(firstPass());
        view.fault = Fault.SHORT_WRITE;
        assertEquals(32, advance(view, NAMES, NAMES.get(31)));
        var reopened = new View(view.value);
        untouched(reopened, SERVER);
    }

    @Test public void failedDeletionDoesNotBlockASmallBatch() {
        var view = new View(firstPass());
        view.fault = Fault.DELETE;
        assertEquals(0, advance(view, SMALL, name(50)));
        assertEquals(1, view.deletes);
        assertNotNull(view.value);
    }

    @Test public void noServerOrRegistrationNamesAreStoredInPlainText() {
        var record = new String(firstPass(), StandardCharsets.ISO_8859_1);
        assertFalse(record.contains(SERVER));
        assertFalse(record.contains(".device."));
        assertFalse(record.contains(".registering"));
        for (String name : NAMES) {
            assertFalse(record.contains(name.substring(0, 36)));
            assertFalse(record.contains(name.substring(44, 80)));
        }
    }
}
