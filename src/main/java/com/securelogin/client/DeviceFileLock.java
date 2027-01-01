package com.securelogin.client;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** One deadline for in-process ownership and the existing cross-launcher lock. */
final class DeviceFileLock implements AutoCloseable {
    // Only open a channel once we own this directory in the JVM. On some platforms
    // closing a second channel can drop locks held by the first channel.
    private static final Set<Path> OWNED = ConcurrentHashMap.newKeySet();
    private final Path directory;
    private final long deadline;

    DeviceFileLock(Path directory, long waitMillis) throws IOException {
        this.directory = directory.toAbsolutePath().normalize();
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMillis);
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        while (!OWNED.add(this.directory)) pause();
    }

    FileLock acquire(FileChannel channel, boolean shared) throws IOException {
        while (true) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            try {
                var lock = channel.tryLock(0, Long.MAX_VALUE, shared);
                if (lock != null) return lock;
            } catch (OverlappingFileLockException busy) {
                // Another channel in this JVM owns the same file.
            }
            pause();
        }
    }

    private void pause() throws IOException {
        long left = deadline - System.nanoTime();
        if (left <= 0) throw new DeviceKeyStore.Busy();
        try {
            TimeUnit.NANOSECONDS.sleep(Math.min(left, TimeUnit.MILLISECONDS.toNanos(25)));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted waiting for the device directory");
        }
        if (deadline - System.nanoTime() <= 0) throw new DeviceKeyStore.Busy();
    }

    @Override public void close() {
        OWNED.remove(directory);
    }
}
