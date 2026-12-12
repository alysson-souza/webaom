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

import java.io.IOException;
import java.util.List;
import java.util.function.Function;
import org.jline.utils.Signals;

/**
 * Ctrl-C for a long batch. The first one stops now: hashing and waits between AniDB requests are interrupted and
 * no new work starts, while a file move in progress finishes so that no file is left half copied. The run then
 * reports what it finished. A second Ctrl-C exits at once.
 */
final class CliCancellation {
    /** Routes Ctrl-C to a handler until the returned handle is closed. */
    @FunctionalInterface
    interface SignalHandling {
        Handle install(Runnable onSignal);
    }

    /** Ends the routing of Ctrl-C to a run; the previous handling applies again. */
    @FunctionalInterface
    interface Handle extends AutoCloseable {
        @Override
        void close();
    }

    /** No signal is ever delivered, for runs inside another program such as a test. */
    static final SignalHandling NO_SIGNALS = onSignal -> () -> {};

    /** Ctrl-C (SIGINT, or the Windows console's Ctrl-C event) through JLine, which knows each platform's way. */
    static final SignalHandling INTERRUPT_SIGNAL = onSignal -> {
        Object previous = Signals.register("INT", onSignal);
        return () -> Signals.unregister("INT", previous);
    };

    /** Work that must not be interrupted once it has started. */
    @FunctionalInterface
    interface Uninterruptible {
        void run() throws IOException;
    }

    private final Thread worker;
    private final Function<List<CliFileResult>, String> recovery;
    private final SignalHandling signals;
    private Runnable onFirstSignal = () -> {};
    private Runnable onSecondSignal = () -> {};
    private int signalCount;
    private Handle installed;
    private boolean uninterruptible;
    private volatile boolean cancelled;

    /**
     * @param worker the thread running the batch, which the first signal interrupts
     * @param rerunCommand the command that runs the batch again, as the user launched it
     */
    CliCancellation(Thread worker, String rerunCommand, SignalHandling signals) {
        this(worker, completed -> "Rerun: " + rerunCommand, signals);
    }

    CliCancellation(Thread worker, Function<List<CliFileResult>, String> recovery, SignalHandling signals) {
        this.worker = worker;
        this.recovery = recovery;
        this.signals = signals;
    }

    /** A cancellation that never happens. */
    static CliCancellation none() {
        return new CliCancellation(Thread.currentThread(), LaunchedCommand.current(), NO_SIGNALS);
    }

    synchronized void onFirstSignal(Runnable action) {
        onFirstSignal = action;
    }

    synchronized void onSecondSignal(Runnable action) {
        onSecondSignal = action;
    }

    /** Delivers Ctrl-C to this run until the returned handle is closed. */
    Handle handleSignals() {
        synchronized (this) {
            installed = signals.install(this::signal);
        }
        return () -> {
            Handle current;
            synchronized (this) {
                current = installed;
                installed = null;
            }
            if (current != null) {
                current.close();
            }
        };
    }

    /**
     * Stops delivering Ctrl-C to this run while a prompt reads it itself, as the cancel key, until the returned
     * handle is closed. Does nothing when no signals are being handled.
     */
    Handle liftSignals() {
        Handle current;
        synchronized (this) {
            current = installed;
            installed = null;
        }
        if (current == null) {
            return () -> {};
        }
        current.close();
        return () -> {
            synchronized (this) {
                installed = signals.install(this::signal);
            }
        };
    }

    /** One Ctrl-C. */
    void signal() {
        Runnable action;
        synchronized (this) {
            signalCount++;
            if (signalCount == 1) {
                cancelled = true;
                if (!uninterruptible) {
                    worker.interrupt();
                }
                action = onFirstSignal;
            } else {
                action = onSecondSignal;
            }
        }
        action.run();
    }

    boolean cancelled() {
        return cancelled;
    }

    String recovery(List<CliFileResult> completed) {
        return recovery.apply(completed);
    }

    /**
     * Runs {@code work}, such as a file move, so that Ctrl-C lets it finish. Returns false without running it
     * when the run was already cancelled.
     */
    boolean runUninterruptibly(Uninterruptible work) throws IOException {
        synchronized (this) {
            if (cancelled) {
                return false;
            }
            uninterruptible = true;
        }
        try {
            work.run();
            return true;
        } finally {
            synchronized (this) {
                uninterruptible = false;
            }
        }
    }

    /**
     * Clears the interrupt the first signal left on the worker, so that reporting and logging out after the stop
     * are not cut short too. Called on the worker thread.
     */
    void acknowledge() {
        if (cancelled && Thread.currentThread() == worker) {
            Thread.interrupted();
        }
    }
}
