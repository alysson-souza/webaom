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

import java.awt.desktop.QuitHandler;
import java.util.function.BooleanSupplier;

/**
 * Closes the desktop application once, however it is asked to: the window's close button, or quitting from the
 * menu, the Dock or Cmd-Q on macOS. Both run the same shutdown, which saves the options or asks about them.
 */
final class ApplicationCloser {
    private final BooleanSupplier shutdown;
    private final Runnable stopAppearanceMonitor;
    private boolean closing;
    private boolean closed;

    /**
     * @param shutdown saves and closes the application, returning false when the user cancels
     * @param stopAppearanceMonitor stops following the system appearance once the application has closed
     */
    ApplicationCloser(BooleanSupplier shutdown, Runnable stopAppearanceMonitor) {
        this.shutdown = shutdown;
        this.stopAppearanceMonitor = stopAppearanceMonitor;
    }

    /**
     * Saves and closes the application. Returns false when the user cancels; the window then stays open and keeps
     * following the system appearance. A request made while the save prompt is open returns false, leaving the
     * decision to that prompt, and a request after the application has closed returns true without saving again.
     */
    synchronized boolean close() {
        if (closed) {
            return true;
        }
        if (closing) {
            return false;
        }
        closing = true;
        try {
            if (!shutdown.getAsBoolean()) {
                return false;
            }
            stopAppearanceMonitor.run();
            closed = true;
            return true;
        } finally {
            closing = false;
        }
    }

    /**
     * Quits when {@link #close()} closes the application and cancels the quit otherwise. The request is answered
     * even when closing fails, since macOS waits for the answer before it can log out or shut down.
     */
    QuitHandler quitHandler() {
        return (event, response) -> {
            boolean quit = false;
            try {
                quit = close();
            } finally {
                if (quit) {
                    response.performQuit();
                } else {
                    response.cancelQuit();
                }
            }
        };
    }
}
