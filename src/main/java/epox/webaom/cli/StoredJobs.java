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

import epox.webaom.AppContext;
import epox.webaom.Job;
import epox.webaom.JobManager;
import epox.webaom.data.Anime;
import epox.webaom.ui.actions.jobs.JobDeleteScope;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The jobs in the desktop app's Jobs list, as the shared database stores them. Reading them needs no network and
 * touches no media file; a job's path is the one stored, so a file that has since gone can still be named.
 */
final class StoredJobs {
    /** Shortest ED2K prefix taken as a job ID rather than as a path. */
    static final int MINIMUM_ID_PREFIX = 8;

    private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]+");

    /** A stored job's state, in the words the other commands use for a file's identification. */
    enum State {
        IDENTIFIED,
        UNKNOWN,
        FAILED,
        PENDING;

        String label() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    private final List<Job> jobs;

    private StoredJobs(List<Job> jobs) {
        this.jobs = jobs;
    }

    /** Reads the stored jobs, with the anime, episode and group each identified one belongs to. */
    static StoredJobs read() throws CliException {
        if (!AppContext.databaseManager.isConnected()) {
            // No database, or none holding a WebAOM schema, exists yet (see CliApplication.openDatabaseForReading), so
            // nothing is stored.
            return new StoredJobs(List.of());
        }
        List<Job> jobs = AppContext.databaseManager.readListedJobs();
        if (jobs == null) {
            throw new CliException("Could not read the jobs from the WebAOM database.", CliExitCode.NEEDS_USER);
        }
        jobs.forEach(job -> AppContext.cache.gatherInfo(job, false));
        return new StoredJobs(jobs);
    }

    List<Job> all() {
        return jobs;
    }

    /** The job's ID: its ED2K hash, which with the size is what the database keys it by. */
    static String id(Job job) {
        return job.ed2kHash.toLowerCase(Locale.ROOT);
    }

    static State state(Job job) {
        if (job.check(Job.S_FAILED)) {
            return State.FAILED;
        }
        if (CliApplication.isIdentified(job)) {
            return State.IDENTIFIED;
        }
        return job.check(Job.F_UNK) ? State.UNKNOWN : State.PENDING;
    }

    /** Whether the file is gone from the stored path. */
    static boolean missing(Job job) {
        return !Files.exists(job.currentFile.toPath());
    }

    static boolean animeMatches(Job job, Pattern pattern) {
        Anime anime = job.anidbFile == null ? null : job.anidbFile.getAnime();
        return anime != null
                && Stream.of(anime.romajiTitle, anime.kanjiTitle, anime.englishTitle)
                        .anyMatch(
                                title -> title != null && pattern.matcher(title).find());
    }

    /**
     * The one job {@code reference} names: a job ID or a unique prefix of one, or a stored path. Paths are matched
     * against the stored paths, not the disk.
     */
    Job find(String reference) throws CliException {
        if (reference.length() >= MINIMUM_ID_PREFIX && HEX.matcher(reference).matches()) {
            String prefix = reference.toLowerCase(Locale.ROOT);
            List<Job> matches =
                    jobs.stream().filter(job -> id(job).startsWith(prefix)).toList();
            if (matches.size() > 1) {
                throw new CliException(
                        "ID " + reference + " matches " + matches.size() + " stored jobs; give more of it.",
                        CliExitCode.USAGE);
            }
            if (matches.size() == 1) {
                return matches.getFirst();
            }
        }
        File file = storedForm(reference);
        if (file != null) {
            List<Job> matches = jobs.stream()
                    .filter(job -> job.currentFile
                            .getAbsoluteFile()
                            .toPath()
                            .normalize()
                            .equals(file.toPath()))
                    .toList();
            if (matches.size() > 1) {
                String ids =
                        String.join(", ", matches.stream().map(StoredJobs::id).toList());
                throw new CliException(
                        "Several stored jobs share the path " + reference + ". Choose a job by ID from " + ids + ".",
                        CliExitCode.USAGE);
            }
            if (matches.size() == 1) {
                return matches.getFirst();
            }
        }
        throw new CliException(
                "No stored job matches " + reference + ". Run `" + LaunchedCommand.command("jobs list", AppContext.opt)
                        + "` to see the stored jobs and their IDs.",
                CliExitCode.FAILED);
    }

    private static File storedForm(String reference) {
        try {
            return Path.of(reference).toAbsolutePath().normalize().toFile();
        } catch (InvalidPathException exception) {
            return null;
        }
    }

    /**
     * Removes the job from the Jobs list as the desktop app's "Remove from Jobs" does. The file and its MyList
     * entry stay as they are, and the identification stays for the alternative view. Returns false when the
     * database could not be updated.
     */
    static boolean forget(Job job) {
        return !job.isJobsVisible() || JobManager.deleteJobs(List.of(job), JobDeleteScope.JOBS) == 1;
    }
}
