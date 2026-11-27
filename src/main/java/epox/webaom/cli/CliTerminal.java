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

import java.util.logging.Level;
import java.util.logging.Logger;
import org.jline.terminal.spi.SystemStream;
import org.jline.terminal.spi.TerminalProvider;

/**
 * What the process's stderr is attached to, asked without opening a terminal: opening one would change how the
 * terminal handles input and signals for the whole run.
 */
final class CliTerminal {
    private static final int DEFAULT_WIDTH = 80;

    private CliTerminal() {}

    /** Whether stderr is a terminal that a progress line can be redrawn on. */
    static boolean stderrIsTerminal() {
        String terminal = System.getenv("TERM");
        if (terminal != null && "dumb".equalsIgnoreCase(terminal)) {
            return false;
        }
        TerminalProvider provider = Provider.INSTANCE;
        try {
            return provider != null && provider.isSystemStream(SystemStream.Error);
        } catch (RuntimeException | LinkageError exception) {
            return false;
        }
    }

    /**
     * The width of the terminal on stderr, for fitting the progress line to it. It is asked again at most every
     * two seconds, which follows a resized window without asking on every redraw.
     */
    static int stderrWidth() {
        long now = System.currentTimeMillis();
        if (now - widthReadAt > 2_000) {
            width = readWidth();
            widthReadAt = now;
        }
        return width;
    }

    private static volatile int width = DEFAULT_WIDTH;
    private static volatile long widthReadAt;

    private static int readWidth() {
        TerminalProvider provider = Provider.INSTANCE;
        try {
            int columns = provider == null ? 0 : provider.systemStreamWidth(SystemStream.Error);
            if (columns > 0) {
                return columns;
            }
        } catch (RuntimeException | LinkageError exception) {
            // Fall back to the environment below.
        }
        try {
            int columns = Integer.parseInt(System.getenv().getOrDefault("COLUMNS", ""));
            return columns > 0 ? columns : DEFAULT_WIDTH;
        } catch (NumberFormatException exception) {
            return DEFAULT_WIDTH;
        }
    }

    /**
     * Loaded once, on first use. JLine logs a warning to stderr when its native library can't be unpacked, as on
     * a NAS whose temporary directory is mounted noexec; the exec provider covers that case, so the warning is
     * only noise in front of the command's own output.
     */
    private static final class Provider {
        private static final Logger JLINE_LOG = Logger.getLogger("org.jline");
        static final TerminalProvider INSTANCE = load();

        private static TerminalProvider load() {
            JLINE_LOG.setLevel(Level.OFF);
            for (String name : new String[] {"jni", "exec"}) {
                try {
                    TerminalProvider provider = TerminalProvider.load(name);
                    // Asking once here makes the provider load its native parts while JLine's log is quiet.
                    provider.isSystemStream(SystemStream.Error);
                    return provider;
                } catch (Exception | LinkageError exception) {
                    // Try the next provider; none at all means no terminal to draw on.
                }
            }
            return null;
        }
    }
}
