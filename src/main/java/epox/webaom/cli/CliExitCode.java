/*
 * WebAOM - Web Anime-O-Matic
 * Copyright (C) 2005-2010 epoximator 2026 Alysson Souza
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

import epox.webaom.net.AniDBException;

/**
 * Process exit codes of the command line, as documented in the CLI design's exit code table. When a run stops
 * early, the code for why it stopped takes precedence over {@link #FAILED}.
 */
public final class CliExitCode {
    /** Every file succeeded, a preview had no failed files, or there was nothing to do. */
    public static final int OK = 0;
    /** At least one file failed or is unknown to AniDB; the rest were processed. */
    public static final int FAILED = 1;
    /** Bad flags or values, a named path that doesn't exist, or a prompt was needed with no terminal. */
    public static final int USAGE = 2;
    /** AniDB is unavailable for now (timeout, lost connection); trying again later is safe. */
    public static final int UNAVAILABLE = 3;
    /** A person has to fix something: credentials, configuration, database, WebAOM version, or a refused request. */
    public static final int NEEDS_USER = 4;
    /** AniDB reported a temporary ban (reply 555); do not retry soon. */
    public static final int BANNED = 5;
    /** Cancelled at a prompt or by Ctrl-C. */
    public static final int CANCELLED = 130;

    private CliExitCode() {}

    /** The exit code for a connection-level AniDB failure that stops a run. */
    static int forAniDB(AniDBException exception) {
        if (exception.is(AniDBException.USER_BANNED)) {
            return BANNED;
        }
        if (exception.is(AniDBException.CLIENT_USER)
                || exception.is(AniDBException.API_KEY_MISMATCH)
                || exception.is(AniDBException.CLIENT_BANNED)
                || exception.is(AniDBException.CLIENT_OUTDATED)
                || exception.is(AniDBException.ILLEGAL_INPUT)) {
            return NEEDS_USER;
        }
        return UNAVAILABLE;
    }
}
