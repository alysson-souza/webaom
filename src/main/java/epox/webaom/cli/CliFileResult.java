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

import epox.webaom.Job;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Per-file result shared by human and structured CLI output. */
public final class CliFileResult {
    public enum Status {
        IDENTIFIED,
        UNKNOWN,
        HASHED,
        RENAME_PLANNED,
        MOVE_PLANNED,
        RENAMED,
        MOVED,
        UNCHANGED,
        SKIPPED,
        MYLIST_ADDED,
        MYLIST_REMOVED,
        MYLIST_PRESENT,
        MYLIST_ABSENT,
        NOT_CACHED,
        /** A request was sent to AniDB and the run stopped before its reply; it may or may not have applied. */
        OUTCOME_UNKNOWN,
        FAILED
    }

    public final Path source;
    public Path target;
    public Status status;
    public String message;
    public Job job;
    public boolean applied;
    public boolean persistenceFailed;
    public Map<FileHasher.Algorithm, String> hashes = Map.of();
    public final List<CompanionMove> companionMoves = new ArrayList<>();
    /** What each step of a {@code process} run did, or will do in a preview; null for every other command. */
    public Steps steps;

    public CliFileResult(Path source) {
        this.source = source;
    }

    public boolean failed() {
        return status == Status.FAILED
                || status == Status.UNKNOWN
                || status == Status.OUTCOME_UNKNOWN
                || persistenceFailed;
    }

    /**
     * One status per step of a {@code process} run, so that "identified, added to MyList, rename failed" can be
     * told apart. A step that is off, or that doesn't apply to the file, is null.
     */
    public static final class Steps {
        /** {@code matched}, {@code unknown} or {@code failed}. */
        public String identify;
        /**
         * In a preview, the action: {@code add if absent}, {@code already listed (kept)}, or {@code add if absent;
         * otherwise set ...} when field options were given. Once applied: {@code added}, {@code edited},
         * {@code kept}, {@code failed}, {@code outcome unknown} or {@code skipped}.
         */
        public String mylist;
        /**
         * In a preview: {@code rename}, {@code move}, {@code unchanged}, {@code skipped} or {@code failed}. Once
         * applied: {@code renamed}, {@code moved}, {@code unchanged}, {@code skipped}, {@code not started} or
         * {@code failed}.
         */
        public String rename;
    }

    /** A subtitle or other companion file that follows the primary file's rename. */
    public static final class CompanionMove {
        public final Path source;
        public final Path target;
        public boolean applied;
        /** The source's size and modification time when the move was planned, or -1 when not read. */
        long plannedSize = -1;

        long plannedModifiedTime = -1;

        CompanionMove(Path source, Path target) {
            this.source = source;
            this.target = target;
        }
    }
}
