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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class CliCancellationTest {
    private final List<String> events = new ArrayList<>();

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    @Test
    void theFirstSignalStopsTheRunAndInterruptsWhatItIsWaitingOn() {
        CliCancellation cancellation = cancellation();

        cancellation.signal();

        assertTrue(cancellation.cancelled());
        assertTrue(Thread.currentThread().isInterrupted());
        assertEquals(List.of("first"), events);
    }

    @Test
    void theSecondSignalExitsAtOnce() {
        CliCancellation cancellation = cancellation();

        cancellation.signal();
        cancellation.signal();

        assertEquals(List.of("first", "second"), events);
    }

    @Test
    void aMoveInProgressFinishesWithoutBeingInterrupted() throws Exception {
        CliCancellation cancellation = cancellation();
        List<Boolean> interruptedDuringMove = new ArrayList<>();

        boolean ran = cancellation.runUninterruptibly(() -> {
            cancellation.signal();
            interruptedDuringMove.add(Thread.currentThread().isInterrupted());
            events.add("moved");
        });

        assertTrue(ran);
        assertEquals(List.of(false), interruptedDuringMove);
        assertEquals(List.of("first", "moved"), events);
        assertTrue(cancellation.cancelled());
    }

    @Test
    void noMoveStartsAfterTheFirstSignal() throws Exception {
        CliCancellation cancellation = cancellation();
        cancellation.signal();

        boolean ran = cancellation.runUninterruptibly(() -> events.add("moved"));

        assertFalse(ran);
        assertEquals(List.of("first"), events);
    }

    @Test
    void signalsReachTheRunOnlyWhileItHandlesThem() throws Exception {
        List<Runnable> handlers = new ArrayList<>();
        CliCancellation cancellation = new CliCancellation(Thread.currentThread(), "webaom hash a.mkv", onSignal -> {
            handlers.add(onSignal);
            return () -> handlers.remove(onSignal);
        });

        try (AutoCloseable handling = cancellation.handleSignals()) {
            assertEquals(1, handlers.size());
            handlers.getFirst().run();
        }

        assertTrue(cancellation.cancelled());
        assertTrue(handlers.isEmpty());
        assertEquals("Rerun: webaom hash a.mkv", cancellation.recovery(List.of()));
    }

    @Test
    void aPromptCanTakeCtrlCForItselfAndHandItBackWhenItCloses() throws Exception {
        List<Runnable> handlers = new ArrayList<>();
        CliCancellation cancellation = new CliCancellation(Thread.currentThread(), "webaom process a", onSignal -> {
            handlers.add(onSignal);
            return () -> handlers.remove(onSignal);
        });

        try (AutoCloseable handling = cancellation.handleSignals()) {
            try (AutoCloseable lifted = cancellation.liftSignals()) {
                assertTrue(handlers.isEmpty());
            }
            assertEquals(1, handlers.size());
        }

        assertTrue(handlers.isEmpty());
        assertFalse(cancellation.cancelled());
    }

    private CliCancellation cancellation() {
        CliCancellation cancellation =
                new CliCancellation(Thread.currentThread(), "webaom hash a.mkv", CliCancellation.NO_SIGNALS);
        cancellation.onFirstSignal(() -> events.add("first"));
        cancellation.onSecondSignal(() -> events.add("second"));
        return cancellation;
    }
}
