package kr.hirest.plugman.core.store;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;

/**
 * One writer per jars folder: a file lock on {@code jars/store.lock}, so that a second store (PlugManX enabled again
 * while the old instance still finishes) cannot write the same index. Inside one JVM the lock always holds, across class
 * loaders too. Against another process it holds until a second store of this JVM has tried and failed: on Linux closing
 * that second channel gives up the lock of the whole process at the operating system, and only the exclusion inside
 * the JVM is left. The monitor of this object guards the channel and the lock, and is never held while {@link #acquire}
 * sleeps: it belongs off the main thread, {@link #release} never waits.
 */
final class StoreLock {
    private static final long RETRY_MILLIS = 50;
    private final Path file;
    private FileChannel channel;
    private FileLock lock;
    private String problem = "";

    StoreLock(Path folder) {
        file = folder.resolve("store.lock");
    }

    /**
     * Tries until the lock is taken or the time is over.
     */
    boolean acquire(Duration wait) {
        var end = System.nanoTime() + wait.toNanos();
        while (!tryOnce()) {
            if (System.nanoTime() >= end) return false;
            try {
                Thread.sleep(RETRY_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    /**
     * Why the last try failed, for the console.
     */
    synchronized String problem() {
        return problem;
    }

    synchronized void release() {
        if (channel == null) return;
        try {
            channel.close();
        } catch (IOException e) {
            problem = e.toString();
        }
        channel = null;
        lock = null;
    }

    private synchronized boolean tryOnce() {
        if (lock != null) return true;
        try {
            Files.createDirectories(file.getParent());
            var opened = FileChannel.open(file, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
            try {
                var taken = opened.tryLock();
                if (taken != null) {
                    channel = opened;
                    lock = taken;
                    return true;
                }
                problem = file + " is locked by another process";
            } catch (OverlappingFileLockException e) {
                problem = file + " is locked by another store of this server";
            }
            opened.close();
        } catch (IOException e) {
            problem = e.toString();
        }
        return false;
    }
}
