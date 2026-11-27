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

import epox.util.StringUtilities;
import epox.webaom.Job;
import epox.webaom.data.AniDBFile;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Formats CLI results without mixing machine-readable output with progress. */
public final class CliOutput {
    public enum Format {
        TABLE,
        JSON,
        JSONL
    }

    public enum ResultView {
        STANDARD,
        IDENTIFY,
        RENAME_PREVIEW,
        /** One status per step of {@code process}, with the identification and the full destination. */
        PROCESS
    }

    private final PrintWriter out;
    private final PrintWriter err;
    private final Format format;
    private final boolean quiet;
    private final boolean verbose;
    private final CliStyle style;
    private final CliProgress progress;
    private ResultView resultView = ResultView.STANDARD;
    private final List<CliFileResult> bufferedJson = new ArrayList<>();
    private final List<String> bufferedRecords = new ArrayList<>();
    private final Set<CliFileResult> emitted = Collections.newSetFromMap(new IdentityHashMap<>());

    public CliOutput(PrintWriter out, PrintWriter err, Format format, boolean quiet, boolean verbose) {
        this(out, err, format, quiet, verbose, CliStyle.plain());
    }

    CliOutput(PrintWriter out, PrintWriter err, Format format, boolean quiet, boolean verbose, CliStyle style) {
        this(
                out,
                err,
                format,
                quiet,
                verbose,
                style,
                quiet ? CliProgress.disabled(err) : new CliProgress(err, false, () -> 80, System::currentTimeMillis));
    }

    CliOutput(
            PrintWriter out,
            PrintWriter err,
            Format format,
            boolean quiet,
            boolean verbose,
            CliStyle style,
            CliProgress progress) {
        this.out = out;
        this.err = err;
        this.format = format;
        this.quiet = quiet;
        this.verbose = verbose;
        this.style = format == Format.TABLE ? style : CliStyle.plain();
        this.progress = progress;
    }

    /** Where a long batch reports what it is doing; it shares stderr with every other message. */
    CliProgress progress() {
        return progress;
    }

    public void error(String message) {
        stderr(style.error("Error:") + " " + style.text(message));
    }

    /**
     * Writes an unprefixed message to stderr, for narration that is neither an error nor part of the
     * command's output. Unlike {@link #progress(String)} this is never suppressed, so it can carry
     * text the user must read before answering a prompt.
     */
    public void notice(String message) {
        stderr(style.warning(message));
    }

    private void stderr(String rendered) {
        progress.println(rendered);
    }

    /** Writes a finished run's results at once: rows on stdout, then the summary on stderr. */
    public void printResults(List<CliFileResult> results, ResultView view) {
        beginResults(view);
        finishResults(results);
    }

    /** Starts a run whose results are written with {@link #emit} as each file finishes. */
    public void beginResults(ResultView view) {
        resultView = view;
        bufferedJson.clear();
        emitted.clear();
    }

    /**
     * Writes one file's result as soon as its outcome is known: a table row or a JSONL line at once, while JSON
     * keeps it for the array written at the end. A result already written is not written again.
     */
    public void emit(CliFileResult result) {
        if (!emitted.add(result)) {
            return;
        }
        if (format == Format.JSON) {
            bufferedJson.add(result);
            return;
        }
        // stdout and stderr often share a terminal: the row must not land in the middle of the progress line.
        progress.whileCleared(() -> {
            if (format == Format.TABLE) {
                printTableRow(result, resultView);
            } else {
                out.println(toJson(result));
            }
            out.flush();
        });
    }

    /**
     * Lets results already written be written again by {@link #emit}: the rows of a plan shown before the user
     * approved it, which are written once more with what applying them did.
     */
    void reopen(List<CliFileResult> results) {
        results.forEach(emitted::remove);
    }

    /**
     * Ends a run that finished: writes any result not written yet, the JSON array, and the summary on stderr.
     */
    public void finishResults(List<CliFileResult> results) {
        writeRemaining(results);
        if (!results.isEmpty()) {
            long failed = results.stream().filter(CliFileResult::failed).count();
            String summary =
                    results.size() + " file" + (results.size() == 1 ? "" : "s") + ", " + failed + " failed or unknown";
            stderr(failed == 0 ? style.success(summary) : style.error(summary));
        }
    }

    /**
     * Ends a run that stopped early with the results it completed. JSON still gets one valid array, even an
     * empty one; the reason the run stopped goes to stderr from the caller.
     */
    public void finishStoppedResults(List<CliFileResult> completed) {
        writeRemaining(completed);
    }

    private void writeRemaining(List<CliFileResult> results) {
        results.forEach(this::emit);
        if (format == Format.JSON) {
            out.println(bufferedJson.stream().map(this::toJson).collect(Collectors.joining(",", "[", "]")));
            bufferedJson.clear();
        }
        out.flush();
    }

    public void printText(String text) {
        String safeText = style.text(text);
        out.print(safeText);
        if (!text.endsWith(System.lineSeparator())) {
            out.println();
        }
        out.flush();
    }

    public void printSuccess(String text) {
        out.println(style.success(text));
        out.flush();
    }

    public void printWarning(String text) {
        out.println(style.warning(text));
        out.flush();
    }

    public void printValue(String label, String value) {
        out.println(style.label(label + ":") + " " + style.text(value));
        out.flush();
    }

    public void printPath(String label, java.nio.file.Path path) {
        out.println(style.label(label + ":") + " " + style.path(path));
        out.flush();
    }

    /**
     * Writes one setting: {@code Label: value} in a table, {@code {"key":..., "value":...}} in JSON. {@code value}
     * is a {@link java.nio.file.Path}, a {@link Boolean} or text.
     */
    public void printSetting(String key, String label, Object value) {
        emitRecord(
                () -> {
                    if (value instanceof java.nio.file.Path path) {
                        printPath(label, path);
                    } else {
                        printValue(label, String.valueOf(value));
                    }
                },
                json -> {
                    json.string("key", key);
                    if (value instanceof Boolean bool) {
                        json.bool("value", bool);
                    } else {
                        json.string("value", String.valueOf(value));
                    }
                });
    }

    /** Writes one setting's value: the value alone in a table, for scripts; {@code {"key":..., "value":...}} in JSON. */
    public void printConfigValue(String key, Object value) {
        emitRecord(
                () -> {
                    out.println(style.text(String.valueOf(value)));
                    out.flush();
                },
                json -> {
                    json.string("key", key);
                    typedValue(json, value);
                });
    }

    /**
     * Writes one settable key: name, type and value, then its description, in a table; {@code {"key":...,
     * "type":..., "value":...}} in JSON.
     */
    public void printConfigKey(String key, String type, Object value, String description) {
        emitRecord(
                () -> {
                    out.println(
                            style.label(key) + "  " + style.detail(type) + "  " + style.text(String.valueOf(value)));
                    out.println("    " + style.detail(description));
                    out.flush();
                },
                json -> {
                    json.string("key", key);
                    json.string("type", type);
                    typedValue(json, value);
                });
    }

    private static void typedValue(JsonObject json, Object value) {
        if (value instanceof Boolean bool) {
            json.bool("value", bool);
        } else if (value instanceof Integer number) {
            json.number("value", number);
        } else {
            json.string("value", String.valueOf(value));
        }
    }

    /** Writes one check: {@code Label: value} in a table, {@code {"check":..., "ok":..., "message":...}} in JSON. */
    public void printCheck(String key, String label, String value, boolean healthy) {
        emitRecord(
                () -> {
                    out.println(style.label(label + ":") + " " + (healthy ? style.success(value) : style.error(value)));
                    out.flush();
                },
                json -> {
                    json.string("check", key);
                    json.bool("ok", healthy);
                    json.string("message", value);
                });
    }

    /** Writes one check whose value is a path, as {@link #printCheck(String, String, String, boolean)} does. */
    public void printCheck(String key, String label, java.nio.file.Path path) {
        emitRecord(() -> printPath(label, path), json -> {
            json.string("check", key);
            json.bool("ok", true);
            json.string("message", path.toString());
        });
    }

    /**
     * Writes one section of a rules document as a JSON object. A table shows the whole document as text instead,
     * through {@link #printText(String)}.
     */
    public void printRuleSection(String section, String rules) {
        emitRecord(() -> {}, json -> {
            json.string("section", section);
            json.string("rules", rules);
        });
    }

    /**
     * Writes one problem {@code rules check} found as a JSON object. A table reports problems on stderr instead, as
     * the error the command fails with. A problem with the document as a whole has no line.
     */
    public void printRuleProblem(RuleDocument.Problem problem) {
        emitRecord(() -> {}, json -> {
            if (problem.line() > 0) {
                json.number("line", problem.line());
                json.number("column", problem.column());
            }
            json.string("message", problem.message());
        });
    }

    /**
     * Writes one stored job of {@code jobs list}: its ID, state and stored path on one line in a table, the
     * identification in brief in JSON.
     */
    void printJobRow(Job job) {
        StoredJobs.State state = StoredJobs.state(job);
        boolean missing = StoredJobs.missing(job);
        emitRecord(
                () -> {
                    out.println(style.text(StoredJobs.id(job)) + "  " + jobState(state, missing, true) + "  "
                            + style.path(job.currentFile.toPath()));
                    out.flush();
                },
                json -> {
                    writeJobHeader(json, job, state, missing);
                    if (state == StoredJobs.State.IDENTIFIED) {
                        AniDBFile file = job.anidbFile;
                        json.number("fileId", file.getFileId());
                        json.optionalString("anime", title(file));
                        if (file.getEpisode() != null) {
                            json.optionalString("episode", file.getEpisode().num);
                        }
                        json.optionalString("group", group(file));
                    }
                });
    }

    /**
     * Writes everything stored for one job, as the desktop app's info pane shows it: the file, its hashes, its
     * MyList entry, the anime, episode and group, and their AniDB links. JSON gives the whole record.
     */
    void printJob(Job job) {
        StoredJobs.State state = StoredJobs.state(job);
        boolean missing = StoredJobs.missing(job);
        CliIdentification identification = CliIdentification.from(job);
        Map<FileHasher.Algorithm, String> hashes = storedHashes(job);
        String mylistUrl = identification == null ? null : mylistUrl(job);
        emitRecord(
                () -> {
                    out.println(style.path(job.currentFile.toPath()));
                    printSection("Job");
                    printMetadataValue("ID", StoredJobs.id(job));
                    printRenderedValue(
                            "Status", jobState(state, missing, false) + style.detail(" (" + job.getStatusText() + ")"));
                    printMetadataValue("Original name", job.originalName);
                    printMetadataValue("Size", StringUtilities.sbyte(job.fileSize) + " (" + job.fileSize + " bytes)");
                    if (identification != null && job.mylistId <= 0) {
                        // An entry's ID is under File, with the anime and episode it belongs to.
                        printMetadataValue("MyList", "not in MyList when last seen");
                    }
                    printSection("Local Hashes");
                    printHashes(hashes);
                    if (identification != null) {
                        printMetadataSections(identification);
                        printAniDBHashes(identification.file());
                        printSection("AniDB Links");
                        printLink("Anime", identification.anime().url());
                        printLink("Episode", identification.episode().url());
                        printLink("File", identification.file().url());
                        printLink("Group", identification.group().url());
                        printLink("MyList", mylistUrl);
                    }
                    out.println();
                    out.flush();
                },
                json -> {
                    writeJobHeader(json, job, state, missing);
                    json.string("statusText", job.getStatusText());
                    json.optionalString("originalName", job.originalName);
                    if (job.mylistId > 0) {
                        json.number("mylistId", job.mylistId);
                    }
                    json.object("hashes", object -> {
                        for (FileHasher.Algorithm algorithm : FileHasher.Algorithm.values()) {
                            object.optionalString(algorithm.name().toLowerCase(Locale.ROOT), hashes.get(algorithm));
                        }
                    });
                    if (identification != null) {
                        json.object("anidb", anidb -> writeIdentification(anidb, identification));
                        json.optionalString("mylistUrl", mylistUrl);
                    }
                });
    }

    /** Writes what {@code jobs forget} did with one argument; {@code failure} is null when the job was forgotten. */
    void printForgotten(String reference, Job job, String failure) {
        emitRecord(
                () -> {
                    if (failure == null) {
                        out.println(style.success("Forgot") + " " + style.path(job.currentFile.toPath()) + " "
                                + style.detail("(" + StoredJobs.id(job) + ")"));
                        out.flush();
                    } else {
                        error(failure);
                    }
                },
                json -> {
                    json.string("argument", reference);
                    if (job != null) {
                        json.string("id", StoredJobs.id(job));
                        json.string("path", job.currentFile.toString());
                    }
                    json.bool("forgotten", failure == null);
                    if (failure != null) {
                        json.string("message", failure);
                    }
                });
    }

    /** The state, then "missing" when the file is gone; in columns of fixed width when {@code aligned}. */
    private String jobState(StoredJobs.State state, boolean missing, boolean aligned) {
        String label = aligned ? String.format(Locale.ROOT, "%-10s", state.label()) : state.label();
        String rendered =
                switch (state) {
                    case IDENTIFIED -> style.success(label);
                    case UNKNOWN, FAILED -> style.error(label);
                    case PENDING -> style.text(label);
                };
        if (missing) {
            return rendered + (aligned ? "  " : " ") + style.warning("missing");
        }
        return aligned ? rendered + "         " : rendered;
    }

    private static void writeJobHeader(JsonObject json, Job job, StoredJobs.State state, boolean missing) {
        json.string("id", StoredJobs.id(job));
        json.string("path", job.currentFile.toString());
        json.string("status", state.label());
        json.bool("missing", missing);
        json.number("sizeBytes", job.fileSize);
    }

    private static Map<FileHasher.Algorithm, String> storedHashes(Job job) {
        Map<FileHasher.Algorithm, String> hashes = new EnumMap<>(FileHasher.Algorithm.class);
        putHash(hashes, FileHasher.Algorithm.ED2K, job.ed2kHash);
        putHash(hashes, FileHasher.Algorithm.CRC32, job.crc32Hash);
        putHash(hashes, FileHasher.Algorithm.MD5, job.md5Hash);
        putHash(hashes, FileHasher.Algorithm.SHA1, job.sha1Hash);
        putHash(hashes, FileHasher.Algorithm.TTH, job.tthHash);
        return hashes;
    }

    private static void putHash(
            Map<FileHasher.Algorithm, String> hashes, FileHasher.Algorithm algorithm, String value) {
        if (value != null && !value.isBlank()) {
            hashes.put(algorithm, value);
        }
    }

    private static String mylistUrl(Job job) {
        try {
            return job.anidbFile.getMylistEditUrl(job.mylistId);
        } catch (RuntimeException exception) {
            // Without the anime's title AniDB's MyList page can't be addressed; the other links still stand.
            return null;
        }
    }

    private void printLink(String label, String url) {
        if (url != null) {
            printRenderedValue(label, style.webLink(url, url));
        }
    }

    /** Whether data goes to stdout as a table, rather than as JSON or JSONL. */
    public boolean isTable() {
        return format == Format.TABLE;
    }

    /**
     * Writes one logical result of a command that prints data but no file rows: the table rendering at once, a
     * JSONL line at once, or an object kept for the JSON array {@link #finishRecords()} writes.
     */
    private void emitRecord(Runnable table, Consumer<JsonObject> json) {
        if (format == Format.TABLE) {
            table.run();
            return;
        }
        JsonObject object = new JsonObject();
        json.accept(object);
        if (format == Format.JSON) {
            bufferedRecords.add(object.finish());
        } else {
            out.println(object.finish());
            out.flush();
        }
    }

    /** Ends a command that printed records: JSON gets its one array, even an empty one. */
    public void finishRecords() {
        if (format == Format.JSON) {
            out.println("[" + String.join(",", bufferedRecords) + "]");
            bufferedRecords.clear();
        }
        out.flush();
    }

    private void printTableRow(CliFileResult result, ResultView view) {
        if (view == ResultView.PROCESS && result.steps != null) {
            printProcessRow(result, result.steps);
            return;
        }
        if (view == ResultView.RENAME_PREVIEW && result.target != null) {
            printRenamePreview(result);
            return;
        }
        CliIdentification identification = CliIdentification.from(result.job);
        if (view == ResultView.IDENTIFY && identification != null) {
            printIdentification(result, identification);
        } else {
            printCompactResult(result);
        }
    }

    private void printRenamePreview(CliFileResult result) {
        out.println(style.path(result.source));
        out.println(style.warning("→") + " " + style.path(result.target));
        for (CliFileResult.CompanionMove companionMove : result.companionMoves) {
            out.println(style.label("  Companion:") + " " + style.path(companionMove.source));
            out.println("             " + style.warning("→") + " " + style.path(companionMove.target));
        }
        if (result.status == CliFileResult.Status.SKIPPED) {
            out.println(
                    style.label("  Status:") + " " + style.status(result.status) + ": " + style.detail(result.message));
        } else if (result.failed()) {
            out.println(style.label("  Status:") + " " + style.status(result.status));
        }
        if (result.message != null && result.status != CliFileResult.Status.SKIPPED && (verbose || result.failed())) {
            out.println(style.label("  Detail:") + " " + style.detail(result.message));
        }
        out.println();
    }

    /**
     * One file of a {@code process} run: the source, then a line per step. The identification names the episode,
     * and the destination is shown in full, wrapping rather than cut, since two can differ only at the end.
     */
    private void printProcessRow(CliFileResult result, CliFileResult.Steps steps) {
        out.println(style.path(result.source));
        String identify = step(steps.identify);
        if (CliApplication.isIdentified(result.job)) {
            AniDBFile file = result.job.anidbFile;
            identify += " "
                    + style.webLink(file.getFileUrl(), title(file) + " — " + episode(file) + " [" + group(file) + "]");
        }
        out.println(style.label("  Identify:") + " " + identify);
        if (steps.mylist != null) {
            out.println(style.label("  MyList:") + "   " + step(steps.mylist));
        }
        if (steps.rename != null) {
            boolean showTarget =
                    result.target != null && !CliApplication.rulesLeavePathUnchanged(result.source, result.target);
            out.println(style.label("  Rename:") + "   " + step(steps.rename)
                    + (showTarget ? " " + style.warning("→") + " " + style.path(result.target) : ""));
            for (CliFileResult.CompanionMove companionMove : result.companionMoves) {
                out.println(style.label("  Companion:") + " " + style.path(companionMove.source) + " "
                        + style.warning("→") + " " + style.path(companionMove.target));
            }
        }
        if (result.message != null && (verbose || result.failed() || result.status == CliFileResult.Status.SKIPPED)) {
            out.println(style.label("  Detail:") + "   " + style.detail(result.message));
        }
        out.println();
    }

    private String step(String outcome) {
        return switch (outcome) {
            case "failed", "unknown", "outcome unknown" -> style.error(outcome);
            case "matched", "added", "edited", "kept", "renamed", "moved" -> style.success(outcome);
            default -> style.text(outcome);
        };
    }

    private void printCompactResult(CliFileResult result) {
        out.println(style.path(result.source));
        out.println(style.label("  Status:") + "  " + style.status(result.status));
        if (CliApplication.isIdentified(result.job)) {
            AniDBFile file = result.job.anidbFile;
            out.println(style.label("  Anime:") + "   " + style.webLink(file.getAnimeUrl(), title(file)));
            out.println(style.label("  Episode:") + " " + style.webLink(file.getEpisodeUrl(), episode(file)));
            String group = group(file);
            out.println(style.label("  Group:") + "   "
                    + (file.getGroupId() == 0 ? style.text(group) : style.webLink(file.getGroupUrl(), group)));
            out.println(style.label("  AniDB:") + "   " + style.webLink(file.getFileUrl(), "file " + file.getFileId()));
        }
        printCompactHashes(result.hashes);
        if (result.message != null) {
            out.println(style.label("  Detail:") + "  " + style.detail(result.message));
        }
        out.println();
    }

    private void printCompactHashes(Map<FileHasher.Algorithm, String> hashes) {
        for (FileHasher.Algorithm algorithm : FileHasher.Algorithm.values()) {
            String value = hashes.get(algorithm);
            if (value == null) {
                continue;
            }
            String label = String.format("%-8s", algorithm.name().toLowerCase(Locale.ROOT) + ":");
            out.println("  " + style.label(label) + " " + style.text(value));
        }
    }

    private void printIdentification(CliFileResult result, CliIdentification identification) {
        out.println(style.path(result.source));
        out.println(style.label("  Status:") + "  " + style.status(result.status));
        printMetadataSections(identification);
        if (!result.hashes.isEmpty()) {
            printSection("Local Hashes");
            printHashes(result.hashes);
        }
        printAniDBHashes(identification.file());
        if (result.message != null) {
            printRenderedValue("Detail", style.detail(result.message));
        }
        out.println();
    }

    /** The file, anime, episode and group AniDB reported, a section each. */
    private void printMetadataSections(CliIdentification identification) {
        CliIdentification.FileMetadata file = identification.file();
        printSection("File");
        printLinkedValue("File ID", file.id(), file.url());
        printPositiveValue("MyList ID", file.mylistId());
        if (file.sizeBytes() > 0) {
            printMetadataValue("Size", StringUtilities.sbyte(file.sizeBytes()) + " (" + file.sizeBytes() + " bytes)");
        }
        if (file.lengthSeconds() > 0) {
            printMetadataValue(
                    "Length", formatDuration(file.lengthSeconds()) + " (" + file.lengthSeconds() + " seconds)");
        }
        printMetadataValue("Extension", file.extension());
        printMetadataValue(
                "State",
                file.state() + " (0x" + Integer.toHexString(file.state()).toUpperCase(Locale.ROOT) + ")");
        printMetadataValue("Version", file.version());
        printMetadataValue("Censorship", file.censorship());
        printMetadataValue("Integrity", file.integrity());
        printMetadataValue("Audio language", file.audioLanguages());
        printMetadataValue("Subtitle language", file.subtitleLanguages());
        printMetadataValue("Source", file.source());
        printMetadataValue("Quality", file.quality());
        printMetadataValue("Resolution", file.resolution());
        printMetadataValue("Video codec", file.videoCodec());
        printMetadataValue("Audio codec", file.audioCodec());
        printMetadataValue("Missing required", missingData(file.missingData().strict()));
        printMetadataValue("Missing optional", missingData(file.missingData().additional()));

        CliIdentification.AnimeMetadata anime = identification.anime();
        printSection("Anime");
        printLinkedValue("Anime ID", anime.id(), anime.url());
        printMetadataValue("Romaji title", anime.titles().romaji());
        printMetadataValue("Kanji title", anime.titles().kanji());
        printMetadataValue("English title", anime.titles().english());
        printMetadataValue("Type", anime.type());
        printPositiveValue("Year start", anime.yearStart());
        printPositiveValue("Year end", anime.yearEnd());
        printPositiveValue("Episodes", anime.episodeCount());
        printPositiveValue("Latest episode", anime.latestEpisode());
        if (!anime.categories().isEmpty()) {
            printMetadataValue("Categories", String.join(", ", anime.categories()));
        }

        CliIdentification.EpisodeMetadata episode = identification.episode();
        printSection("Episode");
        printLinkedValue("Episode ID", episode.id(), episode.url());
        printMetadataValue("Number", episode.number());
        printMetadataValue("English title", episode.titles().english());
        printMetadataValue("Romaji title", episode.titles().romaji());
        printMetadataValue("Kanji title", episode.titles().kanji());

        CliIdentification.GroupMetadata group = identification.group();
        printSection("Group");
        printLinkedValue("Group ID", group.id(), group.url());
        if (group.raw()) {
            printMetadataValue("Release", "RAW");
        } else {
            printMetadataValue("Name", group.name());
            printMetadataValue("Short name", group.shortName());
        }
    }

    private void printAniDBHashes(CliIdentification.FileMetadata file) {
        if (!file.hashes().isEmpty()) {
            printSection("AniDB Hashes");
            printMetadataValue("ED2K", file.hashes().ed2k());
            printMetadataValue("CRC32", file.hashes().crc32());
            printMetadataValue("MD5", file.hashes().md5());
            printMetadataValue("SHA-1", file.hashes().sha1());
        }
    }

    private void printSection(String title) {
        out.println(style.label("  " + title));
    }

    private void printPositiveValue(String label, int value) {
        if (value > 0) {
            printMetadataValue(label, Integer.toString(value));
        }
    }

    private void printLinkedValue(String label, int value, String url) {
        String text = Integer.toString(value);
        printRenderedValue(label, url == null ? style.text(text) : style.webLink(url, text));
    }

    private void printMetadataValue(String label, String value) {
        if (value != null) {
            printRenderedValue(label, style.text(value));
        }
    }

    private void printRenderedValue(String label, String renderedValue) {
        out.println(style.label(String.format(Locale.ROOT, "    %-20s", label + ":")) + " " + renderedValue);
    }

    private void printHashes(Map<FileHasher.Algorithm, String> hashes) {
        for (FileHasher.Algorithm algorithm : FileHasher.Algorithm.values()) {
            printMetadataValue(hashLabel(algorithm), hashes.get(algorithm));
        }
    }

    private static String hashLabel(FileHasher.Algorithm algorithm) {
        return switch (algorithm) {
            case ED2K -> "ED2K";
            case CRC32 -> "CRC32";
            case MD5 -> "MD5";
            case SHA1 -> "SHA-1";
            case TTH -> "TTH";
        };
    }

    private static String missingData(List<String> codes) {
        if (codes == null) {
            return null;
        }
        return codes.isEmpty() ? "none" : String.join(", ", codes);
    }

    private static String formatDuration(int seconds) {
        int hours = seconds / 3600;
        int minutes = (seconds % 3600) / 60;
        int remainingSeconds = seconds % 60;
        return String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, remainingSeconds);
    }

    private String toJson(CliFileResult result) {
        JsonObject json = new JsonObject();
        json.string("path", result.source.toString());
        json.string(
                "status",
                result.status == null ? "failed" : result.status.name().toLowerCase(Locale.ROOT));
        if (result.target != null) {
            json.string("target", result.target.toString());
            json.bool("applied", result.applied);
        }
        if (result.steps != null) {
            json.optionalString("identify", result.steps.identify);
            json.optionalString("mylist", result.steps.mylist);
            json.optionalString("rename", result.steps.rename);
        }
        if (result.message != null) {
            json.string("message", result.message);
        }
        if (result.persistenceFailed) {
            json.bool("databasePersisted", false);
        }
        if (!result.companionMoves.isEmpty()) {
            json.objectArray("companions", result.companionMoves, (companion, move) -> {
                companion.string("path", move.source.toString());
                companion.string("target", move.target.toString());
                companion.bool("applied", move.applied);
            });
        }
        CliIdentification identification = CliIdentification.from(result.job);
        if (identification != null) {
            json.object("anidb", anidb -> writeIdentification(anidb, identification));
        }
        if (!result.hashes.isEmpty()) {
            json.object("hashes", hashes -> {
                for (FileHasher.Algorithm algorithm : FileHasher.Algorithm.values()) {
                    hashes.optionalString(algorithm.name().toLowerCase(Locale.ROOT), result.hashes.get(algorithm));
                }
            });
        }
        return json.finish();
    }

    private static void writeIdentification(JsonObject json, CliIdentification identification) {
        json.object("file", object -> writeFile(object, identification.file()));
        json.object("anime", object -> writeAnime(object, identification.anime()));
        json.object("episode", object -> writeEpisode(object, identification.episode()));
        json.object("group", object -> writeGroup(object, identification.group()));
    }

    private static void writeFile(JsonObject json, CliIdentification.FileMetadata file) {
        json.number("id", file.id());
        if (file.mylistId() > 0) {
            json.number("mylistId", file.mylistId());
        }
        if (file.sizeBytes() > 0) {
            json.number("sizeBytes", file.sizeBytes());
        }
        if (file.lengthSeconds() > 0) {
            json.number("lengthSeconds", file.lengthSeconds());
        }
        json.optionalString("extension", file.extension());
        json.number("state", file.state());
        json.optionalString("version", file.version());
        json.optionalString("censorship", file.censorship());
        json.optionalString("integrity", file.integrity());
        json.optionalString("audioLanguages", file.audioLanguages());
        json.optionalString("subtitleLanguages", file.subtitleLanguages());
        json.optionalString("source", file.source());
        json.optionalString("quality", file.quality());
        json.optionalString("resolution", file.resolution());
        json.optionalString("videoCodec", file.videoCodec());
        json.optionalString("audioCodec", file.audioCodec());
        if (file.missingData().strict() != null || file.missingData().additional() != null) {
            json.object("missingData", missing -> {
                missing.stringArray("strict", file.missingData().strict());
                missing.stringArray("additional", file.missingData().additional());
            });
        }
        if (!file.hashes().isEmpty()) {
            json.object("hashes", hashes -> {
                hashes.optionalString("ed2k", file.hashes().ed2k());
                hashes.optionalString("crc32", file.hashes().crc32());
                hashes.optionalString("md5", file.hashes().md5());
                hashes.optionalString("sha1", file.hashes().sha1());
            });
        }
        json.optionalString("url", file.url());
    }

    private static void writeAnime(JsonObject json, CliIdentification.AnimeMetadata anime) {
        json.number("id", anime.id());
        writeTitles(json, anime.titles());
        json.optionalString("type", anime.type());
        if (anime.yearStart() > 0) {
            json.number("yearStart", anime.yearStart());
        }
        if (anime.yearEnd() > 0) {
            json.number("yearEnd", anime.yearEnd());
        }
        if (anime.episodeCount() > 0) {
            json.number("episodeCount", anime.episodeCount());
        }
        if (anime.latestEpisode() > 0) {
            json.number("latestEpisode", anime.latestEpisode());
        }
        if (!anime.categories().isEmpty()) {
            json.stringArray("categories", anime.categories());
        }
        json.optionalString("url", anime.url());
    }

    private static void writeEpisode(JsonObject json, CliIdentification.EpisodeMetadata episode) {
        json.number("id", episode.id());
        json.optionalString("number", episode.number());
        writeTitles(json, episode.titles());
        json.optionalString("url", episode.url());
    }

    private static void writeGroup(JsonObject json, CliIdentification.GroupMetadata group) {
        json.number("id", group.id());
        json.bool("raw", group.raw());
        if (!group.raw()) {
            json.optionalString("name", group.name());
            json.optionalString("shortName", group.shortName());
            json.optionalString("url", group.url());
        }
    }

    private static void writeTitles(JsonObject json, CliIdentification.Titles titles) {
        if (!titles.isEmpty()) {
            json.object("titles", object -> {
                object.optionalString("romaji", titles.romaji());
                object.optionalString("kanji", titles.kanji());
                object.optionalString("english", titles.english());
            });
        }
    }

    private static String title(AniDBFile file) {
        if (file.getAnime() == null) {
            return "";
        }
        String english = file.getAnime().englishTitle;
        if (english != null && !english.isBlank()) {
            return english;
        }
        String romaji = file.getAnime().romajiTitle;
        return romaji == null ? "" : romaji;
    }

    private static String episode(AniDBFile file) {
        if (file.getEpisode() == null) {
            return "";
        }
        return file.getEpisode().num + " — " + file.getEpisode().eng;
    }

    private static String group(AniDBFile file) {
        if (file.getGroup() == null || file.getGroupId() == 0) {
            return "RAW";
        }
        return file.getGroup().shortName;
    }

    static String escape(String value) {
        StringBuilder escaped = new StringBuilder();
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\b' -> escaped.append("\\b");
                case '\f' -> escaped.append("\\f");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.toString();
    }

    private static final class JsonObject {
        private final StringBuilder json = new StringBuilder("{");
        private boolean first = true;

        void string(String name, String value) {
            add(name, '"' + escape(value) + '"');
        }

        void optionalString(String name, String value) {
            if (value != null && !value.isBlank()) {
                string(name, value);
            }
        }

        void number(String name, long value) {
            add(name, Long.toString(value));
        }

        void bool(String name, boolean value) {
            add(name, Boolean.toString(value));
        }

        void object(String name, Consumer<JsonObject> writer) {
            JsonObject object = new JsonObject();
            writer.accept(object);
            add(name, object.finish());
        }

        <T> void objectArray(String name, List<T> values, BiConsumer<JsonObject, T> writer) {
            StringBuilder array = new StringBuilder("[");
            for (int index = 0; index < values.size(); index++) {
                if (index > 0) {
                    array.append(',');
                }
                JsonObject object = new JsonObject();
                writer.accept(object, values.get(index));
                array.append(object.finish());
            }
            add(name, array.append(']').toString());
        }

        void stringArray(String name, List<String> values) {
            if (values == null) {
                return;
            }
            String array =
                    values.stream().map(value -> '"' + escape(value) + '"').collect(Collectors.joining(",", "[", "]"));
            add(name, array);
        }

        String finish() {
            return json.toString() + '}';
        }

        private void add(String name, String value) {
            if (!first) {
                json.append(',');
            }
            first = false;
            json.append('"').append(escape(name)).append("\":").append(value);
        }
    }
}
