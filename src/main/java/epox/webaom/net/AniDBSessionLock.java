/*
 * WebAOM - Web Anime-O-Matic
 * Copyright (C) 2005-2010 epoximator 2025 Alysson Souza
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License version 2 as published by the Free
 * Software Foundation.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program; if not, see <https://www.gnu.org/licenses/>.
 */
package epox.webaom.net;

import epox.webaom.util.PlatformPaths;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;

/**
 * The lock that lets only one WebAOM process per OS user talk to AniDB at a time. Two processes pacing themselves
 * separately would double the request rate, so the lock lives in the user's cache directory whatever configuration
 * a process uses. It is taken before the first AniDB packet and held until logout.
 *
 * <p>The lock file names its holder, for the message another process shows, and the time the next request may be
 * sent, which the next holder honours so a handoff keeps the gap between requests. Parts of one process share the
 * lock: it is released when the last of them closes it.
 */
public final class AniDBSessionLock implements AniDBRequestPacing, AutoCloseable {
    /**
     * Where the lock is taken, past the data, so that another process can still read the holder where locks are
     * mandatory (Windows).
     */
    private static final long LOCK_POSITION = 1L << 20;

    private static final int MAX_CONTENT_BYTES = 4096;
    /** A handoff time further ahead than this is treated as damaged rather than waited for. */
    private static final long MAX_HANDOFF_WAIT_MILLIS = 60_000;

    private static final Map<Path, Shared> HELD_BY_THIS_PROCESS = new HashMap<>();

    private Shared shared;

    private AniDBSessionLock(Shared shared) {
        this.shared = shared;
    }

    /** The lock every WebAOM process of this OS user takes. */
    public static Path defaultPath() {
        return Path.of(PlatformPaths.getCacheDirectory(), "anidb.lock");
    }

    /** Names this process for other processes' messages, such as {@code desktop app, pid 4121}. */
    public static String describeThisProcess(String application) {
        return application + ", pid " + ProcessHandle.current().pid();
    }

    /**
     * Takes the lock at {@code file}, or joins this process's hold on it.
     *
     * @throws HeldElsewhereException when another process holds it
     * @throws IOException when the lock file can't be created or locked
     */
    public static AniDBSessionLock acquire(Path file, String holder) throws HeldElsewhereException, IOException {
        Path key = file.toAbsolutePath().normalize();
        synchronized (HELD_BY_THIS_PROCESS) {
            Shared shared = HELD_BY_THIS_PROCESS.get(key);
            if (shared == null) {
                shared = Shared.take(key, holder);
                HELD_BY_THIS_PROCESS.put(key, shared);
            }
            shared.users++;
            return new AniDBSessionLock(shared);
        }
    }

    @Override
    public long nextPermittedSendMillis() {
        Shared current = shared;
        return current == null ? 0 : current.nextPermittedSendMillis;
    }

    @Override
    public void recordSend(long nextPermittedSendMillis) {
        Shared current = shared;
        if (current != null) {
            current.record(nextPermittedSendMillis);
        }
    }

    @Override
    public void close() {
        synchronized (HELD_BY_THIS_PROCESS) {
            if (shared == null) {
                return;
            }
            Shared released = shared;
            shared = null;
            if (--released.users == 0) {
                HELD_BY_THIS_PROCESS.remove(released.file);
                released.release();
            }
        }
    }

    /** Another process holds the lock. */
    public static final class HeldElsewhereException extends Exception {
        private final String holder;

        HeldElsewhereException(String holder) {
            super("Another WebAOM process is using AniDB"
                    + (holder == null || holder.isBlank() ? "" : " (" + holder + ")")
                    + ". Close it or try again later.");
            this.holder = holder;
        }

        /** The holder as it described itself, or null when the lock file doesn't say. */
        public String holder() {
            return holder;
        }
    }

    private static final class Shared {
        private final Path file;
        private final FileChannel channel;
        private final FileLock lock;
        private final String holder;
        private volatile long nextPermittedSendMillis;
        private int users;

        private Shared(Path file, FileChannel channel, FileLock lock, String holder, long nextPermittedSendMillis) {
            this.file = file;
            this.channel = channel;
            this.lock = lock;
            this.holder = holder;
            this.nextPermittedSendMillis = nextPermittedSendMillis;
        }

        static Shared take(Path file, String holder) throws HeldElsewhereException, IOException {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            FileChannel channel = FileChannel.open(
                    file, StandardOpenOption.CREATE, StandardOpenOption.READ, StandardOpenOption.WRITE);
            try {
                FileLock lock;
                try {
                    lock = channel.tryLock(LOCK_POSITION, 1, false);
                } catch (OverlappingFileLockException exception) {
                    lock = null;
                }
                Map<String, String> previous = read(channel);
                if (lock == null) {
                    throw new HeldElsewhereException(previous.get("holder"));
                }
                long next = parseLong(previous.get("next"));
                long latest = System.currentTimeMillis() + MAX_HANDOFF_WAIT_MILLIS;
                Shared shared = new Shared(file, channel, lock, holder, Math.min(next, latest));
                shared.write();
                return shared;
            } catch (HeldElsewhereException | IOException | RuntimeException exception) {
                channel.close();
                throw exception;
            }
        }

        synchronized void record(long next) {
            nextPermittedSendMillis = next;
            try {
                write();
            } catch (IOException ignored) {
                // The time in memory still paces this process; only a later holder loses the handoff time.
            }
        }

        void release() {
            try {
                lock.release();
            } catch (IOException ignored) {
                // Closing the channel releases the lock as well.
            }
            try {
                channel.close();
            } catch (IOException ignored) {
                // Nothing more can be done; the OS drops the lock with the process.
            }
        }

        private void write() throws IOException {
            String content = "holder=" + holder + "\nnext=" + nextPermittedSendMillis + "\n";
            channel.truncate(0);
            channel.write(ByteBuffer.wrap(content.getBytes(StandardCharsets.UTF_8)), 0);
        }

        private static Map<String, String> read(FileChannel channel) {
            Map<String, String> values = new HashMap<>();
            try {
                ByteBuffer buffer = ByteBuffer.allocate(MAX_CONTENT_BYTES);
                int length = Math.max(0, channel.read(buffer, 0));
                String content = new String(buffer.array(), 0, length, StandardCharsets.UTF_8);
                for (String line : content.split("\n")) {
                    int separator = line.indexOf('=');
                    if (separator > 0) {
                        values.put(
                                line.substring(0, separator),
                                line.substring(separator + 1).trim());
                    }
                }
            } catch (IOException ignored) {
                // An unreadable file names no holder and no handoff time.
            }
            return values;
        }

        private static long parseLong(String value) {
            try {
                return value == null ? 0 : Long.parseLong(value);
            } catch (NumberFormatException exception) {
                return 0;
            }
        }
    }
}
