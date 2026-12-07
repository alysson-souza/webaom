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

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class CliProgressTest {
    private static final long GB = 1024L * 1024 * 1024;

    private final StringWriter err = new StringWriter();
    private long now = 1_000_000;

    @Test
    void aTerminalLineNamesThePhasePositionFileAndHashingProgress() {
        CliProgress progress = terminal(120);

        progress.phase("Planning", 12, false);
        progress.file(7, Path.of("/inbox/ep07.mkv"));
        progress.hashing(2_750_000_000L, 4 * GB);

        assertEquals("Planning 7/12 | ep07.mkv | hashing 64% (2.6/4.0 GB)", progress.line());
        assertTrue(err.toString().endsWith("\r" + progress.line() + "\u001B[K"), err.toString());
    }

    @Test
    void anAniDBPauseCountsDownAndThenShowsTheQuery() {
        CliProgress progress = terminal(120);
        progress.phase("Planning", 12, false);
        progress.file(7, Path.of("ep07.mkv"));

        progress.waitingForAniDB(now + 3_000);
        assertEquals("Planning 7/12 | ep07.mkv | waiting 3s before next AniDB request", progress.line());
        now += 1_000;
        progress.tick();
        assertTrue(err.toString().contains("waiting 2s before next AniDB request"), err.toString());
        progress.queryingAniDB();
        assertEquals("Planning 7/12 | ep07.mkv | querying AniDB", progress.line());
    }

    @Test
    void longRunsAddElapsedTimeAndAnEstimateForThePhase() {
        CliProgress progress = terminal(160);
        progress.phase("Planning", 10, false);
        for (int position = 1; position <= 4; position++) {
            progress.file(position, Path.of("ep0" + position + ".mkv"));
            now += 30_000;
            progress.completed();
        }
        progress.file(5, Path.of("ep05.mkv"));
        progress.queryingAniDB();

        assertEquals("Planning 5/10 | ep05.mkv | querying AniDB | elapsed 2m, about 3m left", progress.line());
    }

    @Test
    void theFileNameShortensFirstWhenTheLineIsTooWide() {
        CliProgress progress = terminal(60);
        progress.phase("Planning", 12, false);
        progress.file(7, Path.of("[Group] A Very Long Anime Title - 07 [1080p][ABCDEF12].mkv"));
        progress.queryingAniDB();

        String line = progress.line();
        assertTrue(line.length() < 60, line);
        assertTrue(line.startsWith("Planning 7/12 | …"), line);
        assertTrue(line.endsWith("[ABCDEF12].mkv | querying AniDB"), line);
    }

    @Test
    void otherMessagesClearTheLineAndItIsDrawnAgainAfterwards() {
        CliProgress progress = terminal(120);
        progress.phase("Planning", 2, false);
        progress.file(1, Path.of("ep01.mkv"));
        err.getBuffer().setLength(0);

        progress.println("Skipped a link.");

        assertEquals(
                "\r\u001B[KSkipped a link." + System.lineSeparator() + "\rPlanning 1/2 | ep01.mkv\u001B[K",
                err.toString());
    }

    @Test
    void closingClearsTheLine() {
        CliProgress progress = terminal(120);
        progress.phase("Planning", 2, false);
        progress.file(1, Path.of("ep01.mkv"));
        err.getBuffer().setLength(0);

        progress.close();
        progress.file(2, Path.of("ep02.mkv"));

        assertEquals("\r\u001B[K", err.toString());
    }

    @Test
    void withoutATerminalOnlyPhaseChangesAndAMinutelyCountAreWritten() {
        CliProgress progress = plain();

        progress.phase("Planning", 500, false);
        for (int position = 1; position <= 187; position++) {
            progress.file(position, Path.of("ep" + position + ".mkv"));
            progress.hashing(position, 1000);
            progress.waitingForAniDB(now + 4_000);
            progress.queryingAniDB();
            now += 3_900;
            progress.tick();
            progress.completed();
        }

        String written = err.toString();
        assertFalse(written.replace(System.lineSeparator(), "\n").contains("\r"), written);
        assertFalse(written.contains("waiting"), written);
        assertTrue(written.startsWith("Planning 500 files." + System.lineSeparator()), written);
        assertTrue(written.contains("Planning 16/500, elapsed 1m" + System.lineSeparator()), written);
        assertTrue(written.contains("Planning 185/500, elapsed 12m" + System.lineSeparator()), written);
        assertEquals(13, written.lines().count(), written);
    }

    @Test
    void anAnnouncedPhaseWritesNoLineOfItsOwn() {
        CliProgress progress = plain();

        progress.phase("Applying", 12, true);

        assertEquals("", err.toString());
    }

    @Test
    void aDisabledReporterWritesNothing() {
        CliProgress progress = CliProgress.disabled();

        progress.phase("Planning", 12, false);
        progress.file(1, Path.of("ep01.mkv"));
        progress.queryingAniDB();
        progress.tick();

        assertEquals("", err.toString());
    }

    private CliProgress terminal(int width) {
        return new CliProgress(new PrintWriter(err, true), true, () -> width, () -> now);
    }

    private CliProgress plain() {
        return new CliProgress(new PrintWriter(err, true), false, () -> 80, () -> now);
    }
}
