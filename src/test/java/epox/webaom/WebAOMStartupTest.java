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

package epox.webaom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.AWTError;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class WebAOMStartupTest {
    private final ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
    private final PrintStream err = new PrintStream(errBytes, true, StandardCharsets.UTF_8);
    private final List<String> dialogs = new ArrayList<>();

    private String errText() {
        return errBytes.toString(StandardCharsets.UTF_8);
    }

    @Test
    void withoutDisplayPrintsCliHelpAndExitsZeroWithoutStartingTheDesktopApp() {
        AtomicBoolean helpShown = new AtomicBoolean();
        AtomicBoolean desktopStarted = new AtomicBoolean();

        OptionalInt exitCode = WebAOM.startWithoutArguments(
                true,
                () -> {
                    helpShown.set(true);
                    return 0;
                },
                () -> desktopStarted.set(true),
                err,
                dialogs::add);

        assertEquals(OptionalInt.of(0), exitCode);
        assertTrue(helpShown.get());
        assertFalse(desktopStarted.get());
        assertEquals("", errText());
        assertEquals(List.of(), dialogs);
    }

    @Test
    void withDisplayStartsTheDesktopAppAndKeepsRunning() {
        AtomicBoolean desktopStarted = new AtomicBoolean();

        OptionalInt exitCode = WebAOM.startWithoutArguments(
                false,
                () -> {
                    throw new AssertionError("CLI help must not be shown when a display is available");
                },
                () -> desktopStarted.set(true),
                err,
                dialogs::add);

        assertEquals(OptionalInt.empty(), exitCode);
        assertTrue(desktopStarted.get());
        assertEquals(List.of(), dialogs);
    }

    @Test
    void desktopStartFailureShowsTheReasonInADialogAndOneLineAndExitsNonZero() {
        OptionalInt exitCode = WebAOM.startWithoutArguments(
                false,
                () -> 0,
                () -> {
                    throw new IllegalStateException("Theme files are missing");
                },
                err,
                dialogs::add);

        assertTrue(exitCode.isPresent());
        assertNotEquals(0, exitCode.getAsInt());
        assertEquals("Error: Could not start WebAOM: Theme files are missing" + System.lineSeparator(), errText());
        assertEquals(List.of("Could not start WebAOM: Theme files are missing"), dialogs);
    }

    @Test
    void failureToShowTheDialogStillReportsTheReasonAndExitsNonZero() {
        OptionalInt exitCode = WebAOM.startWithoutArguments(
                false,
                () -> 0,
                () -> {
                    throw new AWTError("Can't connect to X11 window server");
                },
                err,
                message -> {
                    throw new AWTError("Can't connect to X11 window server");
                });

        assertNotEquals(0, exitCode.orElse(0));
        assertEquals(
                "Error: Could not start WebAOM: Can't connect to X11 window server" + System.lineSeparator(),
                errText());
    }

    @Test
    void unreachableWindowServerIsReportedTheSameWay() {
        // AWT reports an unreachable X server with an Error, not an Exception.
        OptionalInt exitCode = WebAOM.startWithoutArguments(
                false,
                () -> 0,
                () -> {
                    throw new AWTError("Can't connect to X11 window server using ':9' as the value of the DISPLAY");
                },
                err,
                dialogs::add);

        assertNotEquals(0, exitCode.orElse(0));
        assertEquals(
                "Error: Could not start WebAOM: Can't connect to X11 window server using ':9' as the value of the"
                        + " DISPLAY"
                        + System.lineSeparator(),
                errText());
    }

    @Test
    void failureWithoutMessageNamesTheExceptionType() {
        OptionalInt exitCode = WebAOM.startWithoutArguments(
                false,
                () -> 0,
                () -> {
                    throw new NullPointerException();
                },
                err,
                dialogs::add);

        assertNotEquals(0, exitCode.orElse(0));
        assertEquals("Error: Could not start WebAOM: NullPointerException" + System.lineSeparator(), errText());
    }
}
