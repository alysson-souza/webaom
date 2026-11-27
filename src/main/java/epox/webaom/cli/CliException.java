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

import java.nio.file.Path;
import java.util.List;

/** Expected command failure with a stable process exit code. */
public final class CliException extends Exception {
    private final int exitCode;
    private final boolean error;
    private final Path linkedPath;
    private final transient List<CliFileResult> completedResults;

    public CliException(String message, int exitCode) {
        this(message, exitCode, null, true, null);
    }

    public CliException(String message, int exitCode, Throwable cause) {
        this(message, exitCode, cause, true, null);
    }

    static CliException cancelled(String message, int exitCode) {
        return new CliException(message, exitCode, null, false, null);
    }

    static CliException withPath(String message, int exitCode, Throwable cause, Path linkedPath) {
        return new CliException(message, exitCode, cause, true, linkedPath);
    }

    /**
     * A batch that stopped early: {@code reason} says why and sets the exit code, {@code completed} holds the
     * results to report, and {@code notTried} counts the files the run never reached.
     */
    static CliException stopped(CliException reason, List<CliFileResult> completed, int notTried) {
        String message = reason.getMessage();
        if (notTried > 0) {
            message +=
                    System.lineSeparator() + notTried + (notTried == 1 ? " file was" : " files were") + " not tried.";
        }
        return new CliException(
                message, reason.exitCode, reason.getCause(), reason.error, reason.linkedPath, List.copyOf(completed));
    }

    private CliException(String message, int exitCode, Throwable cause, boolean error, Path linkedPath) {
        this(message, exitCode, cause, error, linkedPath, null);
    }

    private CliException(
            String message,
            int exitCode,
            Throwable cause,
            boolean error,
            Path linkedPath,
            List<CliFileResult> completedResults) {
        super(message, cause);
        this.exitCode = exitCode;
        this.error = error;
        this.linkedPath = linkedPath;
        this.completedResults = completedResults;
    }

    public int exitCode() {
        return exitCode;
    }

    boolean isError() {
        return error;
    }

    Path linkedPath() {
        return linkedPath;
    }

    /** Results finished before a batch stopped, or null when the failure did not stop a batch. */
    List<CliFileResult> completedResults() {
        return completedResults;
    }
}
