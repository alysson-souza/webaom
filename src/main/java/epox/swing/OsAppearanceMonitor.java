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

import com.formdev.flatlaf.util.SystemInfo;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import javax.swing.SwingUtilities;

/**
 * Monitors the operating system's dark/light mode preference and notifies a callback when it changes.
 * Detection is cross-platform: macOS (defaults), Windows (registry), Linux (gsettings).
 * Returns {@link Appearance#UNKNOWN} when detection is unavailable, in which case no switch occurs.
 *
 * <p>Polling runs on a background thread to avoid blocking the EDT.
 */
public final class OsAppearanceMonitor {
    private static final int POLL_INTERVAL_SECONDS = 3;
    private static final int COMMAND_TIMEOUT_SECONDS = 2;

    public enum Appearance {
        LIGHT,
        DARK,
        UNKNOWN
    }

    private static ScheduledExecutorService executor;
    private static volatile Appearance lastKnown = Appearance.UNKNOWN;

    private OsAppearanceMonitor() {
        // static only
    }

    /** Queries the OS and returns the current dark/light appearance. Thread-safe. */
    public static Appearance getOsAppearance() {
        if (SystemInfo.isMacOS) {
            return detectMacOs();
        } else if (SystemInfo.isWindows) {
            return detectWindows();
        } else if (SystemInfo.isLinux) {
            return detectLinux();
        }
        return Appearance.UNKNOWN;
    }

    /** Convenience: returns true only when the OS is definitively in dark mode. */
    public static boolean isOsDarkMode() {
        return getOsAppearance() == Appearance.DARK;
    }

    /**
     * Starts polling the OS appearance on a background thread.
     * When a change is detected (and the new state is not UNKNOWN), the callback
     * is invoked on the EDT with {@code true} for dark, {@code false} for light.
     */
    public static synchronized void start(Consumer<Boolean> onChanged) {
        stop();
        lastKnown = getOsAppearance();
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "OsAppearanceMonitor");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleAtFixedRate(
                () -> {
                    try {
                        Appearance current = getOsAppearance();
                        if (current != Appearance.UNKNOWN && current != lastKnown) {
                            lastKnown = current;
                            boolean dark = current == Appearance.DARK;
                            SwingUtilities.invokeLater(() -> onChanged.accept(dark));
                        }
                    } catch (Exception e) {
                        // Suppress to avoid killing the scheduled task
                    }
                },
                POLL_INTERVAL_SECONDS,
                POLL_INTERVAL_SECONDS,
                TimeUnit.SECONDS);
    }

    public static synchronized void stop() {
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    private static final MacOsAppearance MAC_OS_APPEARANCE =
            new MacOsAppearance(OsAppearanceMonitor::runCommand, System::currentTimeMillis);

    static Appearance detectMacOs() {
        return MAC_OS_APPEARANCE.detect();
    }

    /**
     * Reads the macOS appearance. {@code defaults read -g AppleInterfaceStyle} prints "Dark" in Dark mode and fails
     * in Light mode, but with Appearance set to Auto the key stays absent even while the system is dark, so then
     * AppKit is asked for the appearance in effect. That starts a process, so it is asked at most every
     * {@link #APP_KIT_RECHECK_MILLIS}; Auto switches at sunrise and sunset, so a short delay goes unnoticed.
     */
    static final class MacOsAppearance {
        static final long APP_KIT_RECHECK_MILLIS = 30_000;
        private static final String EFFECTIVE_APPEARANCE_SCRIPT =
                "ObjC.import(\"AppKit\"); $.NSApplication.sharedApplication.effectiveAppearance.name.js";

        private final Function<String[], String> run;
        private final LongSupplier clock;
        private Appearance appKitAppearance = Appearance.UNKNOWN;
        private long appKitAskedAt;
        private boolean appKitAsked;

        MacOsAppearance(Function<String[], String> run, LongSupplier clock) {
            this.run = run;
            this.clock = clock;
        }

        synchronized Appearance detect() {
            if (parseMacOsOutput(run.apply(new String[] {"defaults", "read", "-g", "AppleInterfaceStyle"}))
                    == Appearance.DARK) {
                return Appearance.DARK;
            }
            String automatic =
                    run.apply(new String[] {"defaults", "read", "-g", "AppleInterfaceStyleSwitchesAutomatically"});
            if (automatic == null || !automatic.trim().equals("1")) {
                // The key is absent in Light mode, so defaults failing above means light, not unknown.
                return Appearance.LIGHT;
            }
            long now = clock.getAsLong();
            if (!appKitAsked || now - appKitAskedAt >= APP_KIT_RECHECK_MILLIS) {
                appKitAppearance = parseEffectiveAppearance(
                        run.apply(new String[] {"osascript", "-l", "JavaScript", "-e", EFFECTIVE_APPEARANCE_SCRIPT}));
                appKitAskedAt = now;
                appKitAsked = true;
            }
            return appKitAppearance;
        }

        private static Appearance parseEffectiveAppearance(String output) {
            if (output == null) {
                return Appearance.UNKNOWN;
            }
            return output.trim().contains("Dark") ? Appearance.DARK : Appearance.LIGHT;
        }
    }

    // Windows: `reg query` for AppsUseLightTheme; value 0x0 means dark mode.
    static Appearance detectWindows() {
        String output = runCommand(
                "reg",
                "query",
                "HKCU\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
                "/v",
                "AppsUseLightTheme");
        return parseWindowsOutput(output);
    }

    // Linux: Use freedesktop portal (works on GNOME, KDE, and other compliant desktops).
    // Portal returns: variant uint32 1 = prefer-dark, 0 = no preference, 2 = prefer-light.
    static Appearance detectLinux() {
        String output = runCommand(
                "dbus-send",
                "--session",
                "--print-reply=literal",
                "--dest=org.freedesktop.portal.Desktop",
                "/org/freedesktop/portal/desktop",
                "org.freedesktop.portal.Settings.Read",
                "string:org.freedesktop.appearance",
                "string:color-scheme");
        if (output == null) {
            return Appearance.UNKNOWN;
        }
        return parseLinuxPortal(output);
    }

    /** Parses dbus-send portal output. "uint32 1" = dark, anything else = light. */
    static Appearance parseLinuxPortal(String output) {
        return output.contains("uint32 1") ? Appearance.DARK : Appearance.LIGHT;
    }

    static Appearance parseMacOsOutput(String output) {
        if (output == null) {
            return Appearance.UNKNOWN;
        }
        return output.trim().equalsIgnoreCase("Dark") ? Appearance.DARK : Appearance.LIGHT;
    }

    static Appearance parseWindowsOutput(String output) {
        if (output == null) {
            return Appearance.UNKNOWN;
        }
        return output.contains("0x0") ? Appearance.DARK : Appearance.LIGHT;
    }

    /** Runs a command with a timeout. Returns null on any failure. */
    static String runCommand(String... command) {
        try {
            Process process =
                    new ProcessBuilder(command).redirectErrorStream(true).start();
            try (BufferedReader reader =
                    new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append('\n');
                }
                boolean finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                if (!finished) {
                    process.destroyForcibly();
                    return null;
                }
                if (process.exitValue() != 0) {
                    return null;
                }
                return sb.toString();
            }
        } catch (Exception e) {
            return null;
        }
    }
}
