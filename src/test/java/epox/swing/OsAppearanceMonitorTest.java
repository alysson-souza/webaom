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

package epox.swing;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

class OsAppearanceMonitorTest {

    @AfterEach
    void forgetTheAppearanceSeen() {
        OsAppearanceMonitor.resetForTesting();
    }

    @Test
    void detectMacOs_darkOutput_returnsDark() {
        assertEquals(OsAppearanceMonitor.Appearance.DARK, OsAppearanceMonitor.parseMacOsOutput("Dark\n"));
        assertEquals(OsAppearanceMonitor.Appearance.DARK, OsAppearanceMonitor.parseMacOsOutput("Dark"));
        assertEquals(OsAppearanceMonitor.Appearance.DARK, OsAppearanceMonitor.parseMacOsOutput("dark\n"));
    }

    @Test
    void detectMacOs_lightOutput_returnsLight() {
        // macOS `defaults read` returns empty/error for light mode; empty string → LIGHT
        assertEquals(OsAppearanceMonitor.Appearance.LIGHT, OsAppearanceMonitor.parseMacOsOutput(""));
        assertEquals(OsAppearanceMonitor.Appearance.LIGHT, OsAppearanceMonitor.parseMacOsOutput("Light\n"));
    }

    @Test
    void detectMacOs_nullOutput_returnsUnknown() {
        assertEquals(OsAppearanceMonitor.Appearance.UNKNOWN, OsAppearanceMonitor.parseMacOsOutput(null));
    }

    @Test
    void detectWindows_dark_returnsDark() {
        String output = "HKEY_CURRENT_USER\\...\\Personalize\n    AppsUseLightTheme    REG_DWORD    0x0\n";
        assertEquals(OsAppearanceMonitor.Appearance.DARK, OsAppearanceMonitor.parseWindowsOutput(output));
    }

    @Test
    void detectWindows_light_returnsLight() {
        String output = "HKEY_CURRENT_USER\\...\\Personalize\n    AppsUseLightTheme    REG_DWORD    0x1\n";
        assertEquals(OsAppearanceMonitor.Appearance.LIGHT, OsAppearanceMonitor.parseWindowsOutput(output));
    }

    @Test
    void detectWindows_nullOutput_returnsUnknown() {
        assertEquals(OsAppearanceMonitor.Appearance.UNKNOWN, OsAppearanceMonitor.parseWindowsOutput(null));
    }

    @Test
    void detectLinux_portal_preferDark_returnsDark() {
        assertEquals(
                OsAppearanceMonitor.Appearance.DARK,
                OsAppearanceMonitor.parseLinuxPortal("   variant    variant       uint32 1\n"));
    }

    @Test
    void detectLinux_portal_noPreference_returnsLight() {
        assertEquals(
                OsAppearanceMonitor.Appearance.LIGHT,
                OsAppearanceMonitor.parseLinuxPortal("   variant    variant       uint32 0\n"));
    }

    @Test
    void detectLinux_portal_preferLight_returnsLight() {
        assertEquals(
                OsAppearanceMonitor.Appearance.LIGHT,
                OsAppearanceMonitor.parseLinuxPortal("   variant    variant       uint32 2\n"));
    }

    @Test
    void runCommand_nonZeroExit_returnsNull() {
        assertNull(OsAppearanceMonitor.runCommand(javaBinary(), "--definitely-invalid-option"));
    }

    @Test
    void runCommand_zeroExit_returnsOutput() {
        assertNotNull(OsAppearanceMonitor.runCommand(javaBinary(), "--version"));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void runCommand_commandStillRunningAfterTheTimeout_returnsNullAtTheTimeout() {
        long started = System.nanoTime();

        assertNull(OsAppearanceMonitor.runCommand("sh", "-c", "sleep 6; echo Dark"));

        assertTrue(System.nanoTime() - started < 4_000_000_000L, "the command limit is 2 seconds");
    }

    @Test
    void runCommand_outputHeldOpenAfterTheCommandExits_returnsNullAtTheTimeout() throws Exception {
        // The JVM can close a shell's stdout on exit before the reader starts, even if a child inherited it.
        // Keep the write end open ourselves so the reader always gets partial output without EOF.
        Process exited = mock(Process.class);
        when(exited.waitFor(anyLong(), any(TimeUnit.class))).thenReturn(true);
        when(exited.exitValue()).thenReturn(0);
        try (PipedInputStream output = new PipedInputStream();
                PipedOutputStream writer = new PipedOutputStream(output)) {
            writer.write("Dark\n".getBytes(StandardCharsets.UTF_8));
            when(exited.getInputStream()).thenReturn(output);

            assertTimeoutPreemptively(Duration.ofSeconds(4), () -> {
                long started = System.nanoTime();
                assertNull(OsAppearanceMonitor.readCommandOutput(exited));
                assertTrue(
                        System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(2),
                        "A successful exit must still allow the output to finish before the deadline");
            });
        }
    }

    @Test
    void theAppearanceLastSeenIsAnsweredWithoutAskingTheSystemAgain() {
        AtomicInteger asked = new AtomicInteger();
        OsAppearanceMonitor.useDetectorForTesting(() -> {
            asked.incrementAndGet();
            return OsAppearanceMonitor.Appearance.DARK;
        });

        assertTrue(OsAppearanceMonitor.wasOsDarkWhenLastChecked());
        assertTrue(OsAppearanceMonitor.wasOsDarkWhenLastChecked());

        assertEquals(1, asked.get(), "the theme picker runs on the event thread and must not wait on commands");
    }

    @Test
    void anAppearanceThatCouldNotBeReadIsAskedForAgain() {
        AtomicInteger asked = new AtomicInteger();
        OsAppearanceMonitor.useDetectorForTesting(() -> {
            asked.incrementAndGet();
            return OsAppearanceMonitor.Appearance.UNKNOWN;
        });

        assertFalse(OsAppearanceMonitor.wasOsDarkWhenLastChecked());
        assertFalse(OsAppearanceMonitor.wasOsDarkWhenLastChecked());

        assertEquals(2, asked.get());
    }

    private static String javaBinary() {
        String executableName = System.getProperty("os.name", "").toLowerCase().contains("win") ? "java.exe" : "java";
        return Path.of(System.getProperty("java.home"), "bin", executableName).toString();
    }

    @Test
    void macOsInDarkModeIsDarkWithoutAskingAppKit() {
        FakeMacOs macOs = new FakeMacOs("Dark\n", null, null);

        assertEquals(OsAppearanceMonitor.Appearance.DARK, macOs.appearance.detect());
        assertEquals(1, macOs.commands.size());
    }

    @Test
    void macOsInLightModeIsLightNotUnknown() {
        // defaults exits with an error when AppleInterfaceStyle is absent, as it is in Light mode.
        FakeMacOs macOs = new FakeMacOs(null, null, null);

        assertEquals(OsAppearanceMonitor.Appearance.LIGHT, macOs.appearance.detect());
    }

    @Test
    void macOsInAutoModeAsksAppKitForTheAppearanceInEffect() {
        assertEquals(
                OsAppearanceMonitor.Appearance.DARK,
                new FakeMacOs(null, "1\n", "NSAppearanceNameDarkAqua\n").appearance.detect());
        assertEquals(
                OsAppearanceMonitor.Appearance.LIGHT,
                new FakeMacOs(null, "1\n", "NSAppearanceNameAqua\n").appearance.detect());
        assertEquals(OsAppearanceMonitor.Appearance.UNKNOWN, new FakeMacOs(null, "1\n", null).appearance.detect());
    }

    @Test
    void macOsInAutoModeAsksAppKitAtMostEveryThirtySeconds() {
        FakeMacOs macOs = new FakeMacOs(null, "1\n", "NSAppearanceNameDarkAqua\n");
        macOs.appearance.detect();
        macOs.now += 29_000;
        macOs.appearance.detect();
        assertEquals(1, macOs.appKitQueries());

        macOs.now += 1_000;
        macOs.appearance.detect();

        assertEquals(2, macOs.appKitQueries());
    }

    @Test
    void macOsSwitchedBackToAutoAsksAppKitAgainRatherThanReusingAnEarlierAnswer() {
        FakeMacOs macOs = new FakeMacOs(null, "1\n", "NSAppearanceNameDarkAqua\n");
        assertEquals(OsAppearanceMonitor.Appearance.DARK, macOs.appearance.detect());

        macOs.switchesAutomatically = null;
        macOs.now += 5_000;
        assertEquals(OsAppearanceMonitor.Appearance.LIGHT, macOs.appearance.detect());

        macOs.switchesAutomatically = "1\n";
        macOs.effectiveAppearance = "NSAppearanceNameAqua\n";
        macOs.now += 5_000;
        assertEquals(OsAppearanceMonitor.Appearance.LIGHT, macOs.appearance.detect());
    }

    private static final class FakeMacOs {
        private final java.util.List<String> commands = new java.util.ArrayList<>();
        private long now = 1_000_000;
        private final OsAppearanceMonitor.MacOsAppearance appearance;
        private String interfaceStyle;
        private String switchesAutomatically;
        private String effectiveAppearance;

        FakeMacOs(String interfaceStyle, String switchesAutomatically, String effectiveAppearance) {
            this.interfaceStyle = interfaceStyle;
            this.switchesAutomatically = switchesAutomatically;
            this.effectiveAppearance = effectiveAppearance;
            appearance = new OsAppearanceMonitor.MacOsAppearance(
                    command -> {
                        String joined = String.join(" ", command);
                        commands.add(joined);
                        if (joined.endsWith("AppleInterfaceStyle")) {
                            return this.interfaceStyle;
                        }
                        if (joined.endsWith("AppleInterfaceStyleSwitchesAutomatically")) {
                            return this.switchesAutomatically;
                        }
                        return joined.startsWith("osascript") ? this.effectiveAppearance : null;
                    },
                    () -> now);
        }

        long appKitQueries() {
            return commands.stream()
                    .filter(command -> command.startsWith("osascript"))
                    .count();
        }
    }
}
