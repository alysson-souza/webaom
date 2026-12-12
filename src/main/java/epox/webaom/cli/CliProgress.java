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

package epox.webaom.cli;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.function.LongSupplier;

/**
 * Reports what a long batch is doing on stderr. On a terminal, one line updates in place with the phase, the
 * position, the current file and what it is waiting on, so a slow disk and a deliberate AniDB pause look
 * different. Without a terminal (a journal, a log file) there are no carriage returns or countdowns: a line for
 * each phase change and a count once a minute.
 */
final class CliProgress implements AutoCloseable {
    private static final String CLEAR_TO_END = "\u001B[K";
    private static final long MINUTE = 60_000;
    private static final long REDRAW_INTERVAL = 100;

    private final PrintWriter err;
    private final boolean terminal;
    private final IntSupplier width;
    private final LongSupplier clock;
    private final boolean enabled;
    private ScheduledExecutorService ticker;

    private String phase;
    private int total;
    private int position;
    private int completed;
    private long phaseStart;
    private long nextMinuteReport;
    private String fileName;
    private Activity activity = Activity.NONE;
    private long hashedBytes;
    private long hashTotal;
    private long waitUntil;
    private String description;
    private boolean drawn;
    private long lastDraw;
    private boolean closed;

    private enum Activity {
        NONE,
        HASHING,
        WAITING,
        QUERYING,
        OTHER
    }

    CliProgress(PrintWriter err, boolean terminal, IntSupplier width, LongSupplier clock) {
        this(err, terminal, width, clock, true);
    }

    private CliProgress(PrintWriter err, boolean terminal, IntSupplier width, LongSupplier clock, boolean enabled) {
        this.err = err;
        this.terminal = terminal;
        this.width = width;
        this.clock = clock;
        this.enabled = enabled;
    }

    /** A reporter that writes nothing. */
    static CliProgress disabled() {
        return disabled(null);
    }

    /** A reporter for quiet runs: no progress, while other messages still reach {@code err}. */
    static CliProgress disabled(PrintWriter err) {
        return new CliProgress(err, false, () -> 80, System::currentTimeMillis, false);
    }

    /**
     * Updates the reporter once a second from a background thread, so countdowns, elapsed time and the minutely
     * count move while the current file is still busy.
     */
    synchronized CliProgress startTicking() {
        if (enabled && ticker == null && !closed) {
            ticker = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "webaom-cli-progress");
                thread.setDaemon(true);
                return thread;
            });
            ticker.scheduleAtFixedRate(this::tick, 1, 1, TimeUnit.SECONDS);
        }
        return this;
    }

    /**
     * Starts a phase of {@code total} files. Without a terminal the change gets a line of its own, unless the
     * caller already {@code announced} it.
     */
    synchronized void phase(String name, int total, boolean announced) {
        if (!enabled || closed) {
            return;
        }
        phase = name;
        this.total = total;
        position = 0;
        completed = 0;
        fileName = null;
        activity = Activity.NONE;
        phaseStart = clock.getAsLong();
        nextMinuteReport = phaseStart + MINUTE;
        if (terminal) {
            clearLine();
        } else if (!announced && total > 0) {
            writeLine(name + " " + total + " file" + (total == 1 ? "." : "s."));
        }
    }

    /**
     * Ends the current phase and takes its line off the screen until the next phase starts, so that nothing is
     * drawn over a question while it waits for an answer.
     */
    synchronized void endPhase() {
        if (!enabled || closed) {
            return;
        }
        clearLine();
        phase = null;
    }

    /** Moves to the file at {@code position} (counting from 1) in the current phase. */
    synchronized void file(int position, Path file) {
        if (!enabled || closed) {
            return;
        }
        this.position = position;
        Path name = file.getFileName();
        fileName = name == null ? file.toString() : name.toString();
        activity = Activity.NONE;
        update(true);
    }

    /** Counts the current file as done, for the estimate of the time left. */
    synchronized void completed() {
        if (!enabled || closed) {
            return;
        }
        completed++;
    }

    synchronized void hashing(long hashed, long size) {
        if (!enabled || closed) {
            return;
        }
        boolean changed = activity != Activity.HASHING || hashed >= size;
        activity = Activity.HASHING;
        hashedBytes = hashed;
        hashTotal = size;
        update(changed);
    }

    /** The next AniDB request may not go out before {@code untilMillis}. */
    synchronized void waitingForAniDB(long untilMillis) {
        if (!enabled || closed) {
            return;
        }
        activity = Activity.WAITING;
        waitUntil = untilMillis;
        update(true);
    }

    synchronized void queryingAniDB() {
        if (!enabled || closed) {
            return;
        }
        activity = Activity.QUERYING;
        update(true);
    }

    /** What the current file is doing, in a few words, such as {@code moving}. */
    synchronized void activity(String text) {
        if (!enabled || closed) {
            return;
        }
        activity = Activity.OTHER;
        description = text;
        update(true);
    }

    /** Redraws countdowns and elapsed time, and writes the minutely count when one is due. */
    synchronized void tick() {
        if (!enabled || closed || phase == null) {
            return;
        }
        update(true);
    }

    /** Writes a message on its own line without breaking the progress line, which is drawn again after it. */
    synchronized void println(String message) {
        if (!enabled) {
            if (err != null) {
                writeLine(message);
            }
            return;
        }
        clearLine();
        writeLine(message);
        redraw();
    }

    /** Runs {@code output}, such as a result row on stdout, while the progress line is off the screen. */
    synchronized void whileCleared(Runnable output) {
        if (!enabled) {
            output.run();
            return;
        }
        clearLine();
        output.run();
        redraw();
    }

    @Override
    public synchronized void close() {
        if (ticker != null) {
            ticker.shutdownNow();
            ticker = null;
        }
        clearLine();
        closed = true;
    }

    /** The progress line as it would be drawn now. */
    synchronized String line() {
        long now = clock.getAsLong();
        String prefix = phase + " " + position + "/" + total + " | ";
        String suffix = "";
        String detail = activityText(now);
        if (detail != null) {
            suffix += " | " + detail;
        }
        String timing = timing(now);
        if (timing != null) {
            suffix += " | " + timing;
        }
        String name = fileName == null ? "" : fileName;
        int room = width.getAsInt() - 1 - prefix.length() - suffix.length();
        if (name.length() > room) {
            name = room > 1 ? "…" + name.substring(name.length() - (room - 1)) : "";
        }
        String line = prefix + name + suffix;
        int limit = Math.max(1, width.getAsInt() - 1);
        return line.length() > limit ? line.substring(0, limit) : line;
    }

    private String activityText(long now) {
        return switch (activity) {
            case NONE -> null;
            case HASHING ->
                hashTotal <= 0
                        ? "hashing"
                        : "hashing " + (int) (hashedBytes * 100 / hashTotal) + "% (" + sizes(hashedBytes, hashTotal)
                                + ")";
            case WAITING -> {
                long seconds = (waitUntil - now + 999) / 1000;
                yield seconds > 0 ? "waiting " + seconds + "s before next AniDB request" : "querying AniDB";
            }
            case QUERYING -> "querying AniDB";
            case OTHER -> description;
        };
    }

    private String timing(long now) {
        long elapsed = now - phaseStart;
        if (elapsed < MINUTE) {
            return null;
        }
        String text = "elapsed " + duration(elapsed);
        if (completed >= 3 && completed < total) {
            long left = elapsed / completed * (total - completed);
            text += ", about " + duration(left) + " left";
        }
        return text;
    }

    private void update(boolean force) {
        long now = clock.getAsLong();
        if (!terminal) {
            if (phase != null && now >= nextMinuteReport) {
                writeLine(phase + " " + position + "/" + total + ", elapsed " + duration(now - phaseStart));
                while (nextMinuteReport <= now) {
                    nextMinuteReport += MINUTE;
                }
            }
            return;
        }
        if (force || now - lastDraw >= REDRAW_INTERVAL) {
            draw(now);
        }
    }

    private void redraw() {
        if (enabled && terminal && !closed && phase != null && position > 0) {
            draw(clock.getAsLong());
        }
    }

    private void draw(long now) {
        if (phase == null || position == 0) {
            return;
        }
        err.print("\r" + line() + CLEAR_TO_END);
        err.flush();
        drawn = true;
        lastDraw = now;
    }

    private void clearLine() {
        if (enabled && terminal && drawn) {
            err.print("\r" + CLEAR_TO_END);
            err.flush();
            drawn = false;
        }
    }

    private void writeLine(String line) {
        err.println(line);
        err.flush();
    }

    static String duration(long millis) {
        long minutes = millis / MINUTE;
        if (minutes < 1) {
            return (millis / 1000) + "s";
        }
        if (minutes < 60) {
            return minutes + "m";
        }
        return String.format(Locale.ROOT, "%dh %02dm", minutes / 60, minutes % 60);
    }

    private static String sizes(long done, long size) {
        String[] units = {"B", "KB", "MB", "GB", "TB"};
        int unit = 0;
        double scale = 1;
        while (unit < units.length - 1 && size / scale >= 1024) {
            scale *= 1024;
            unit++;
        }
        if (unit == 0) {
            return done + "/" + size + " B";
        }
        return String.format(Locale.ROOT, "%.1f/%.1f %s", done / scale, size / scale, units[unit]);
    }
}
