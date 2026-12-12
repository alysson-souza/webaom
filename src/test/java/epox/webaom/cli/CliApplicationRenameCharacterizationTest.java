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
 */

package epox.webaom.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import epox.webaom.AppContext;
import epox.webaom.Cache;
import epox.webaom.Job;
import epox.webaom.JobCounter;
import epox.webaom.JobList;
import epox.webaom.Options;
import epox.webaom.Rules;
import epox.webaom.data.AniDBFile;
import epox.webaom.data.Anime;
import epox.webaom.data.Episode;
import epox.webaom.data.Group;
import epox.webaom.db.DatabaseManager;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CliApplicationRenameCharacterizationTest {
    @TempDir
    Path tempDirectory;

    private JobList previousJobs;
    private JobCounter previousJobCounter;
    private DatabaseManager previousDatabaseManager;
    private Cache previousCache;
    private JobList jobs;
    private DatabaseManager databaseManager;

    @BeforeEach
    void setUp() {
        previousJobs = AppContext.jobs;
        previousJobCounter = AppContext.jobCounter;
        previousDatabaseManager = AppContext.databaseManager;
        previousCache = AppContext.cache;
        jobs = mock(JobList.class);
        databaseManager = mock(DatabaseManager.class);
        AppContext.jobs = jobs;
        AppContext.jobCounter = new JobCounter();
        AppContext.databaseManager = databaseManager;
        AppContext.cache = mock(Cache.class);
        when(databaseManager.update(anyInt(), any(), anyInt())).thenReturn(true);
    }

    @AfterEach
    void tearDown() {
        AppContext.jobs = previousJobs;
        AppContext.jobCounter = previousJobCounter;
        AppContext.databaseManager = previousDatabaseManager;
        AppContext.cache = previousCache;
    }

    @Test
    void cachedIdentificationProducesARenamePreviewWithoutNetworkAccess() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);
        Rules rules = renameRules("renamed");
        CliApplication application = application(rules);

        List<CliFileResult> results = application.rename(List.of(source), false, false, null, silentOutput());

        CliFileResult result = results.getFirst();
        assertEquals(CliFileResult.Status.RENAME_PLANNED, result.status, result.message);
        assertEquals(tempDirectory.resolve("renamed.mkv"), result.target);
        assertEquals("Preview only.", result.message);
        assertFalse(result.applied);
        assertTrue(Files.exists(source));
    }

    @Test
    void applyingRenameMovesPrimaryAndCompanionAndPersistsTheNewJobPath() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Path subtitle = Files.writeString(tempDirectory.resolve("episode.en.srt"), "subtitle");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);
        CliApplication application = application(renameRules("renamed"));

        CliFileResult result = application
                .rename(List.of(source), true, true, null, silentOutput(), CliApplication.Refresh.NONE)
                .getFirst();

        Path target = tempDirectory.resolve("renamed.mkv");
        assertEquals(CliFileResult.Status.RENAMED, result.status, result.message);
        assertTrue(result.applied);
        assertEquals(target.toFile(), job.currentFile);
        assertNull(job.targetFile);
        assertEquals(-1, job.directoryId);
        assertTrue(Files.exists(target));
        assertTrue(Files.exists(tempDirectory.resolve("renamed.en.srt")));
        assertFalse(Files.exists(source));
        assertFalse(Files.exists(subtitle));
        verify(databaseManager).update(0, job, DatabaseManager.INDEX_JOB);
    }

    @Test
    void withMovesOffARenameRuleThatChangesDirectoryIsAnErrorAndNothingIsApplied() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Path subtitle = Files.writeString(tempDirectory.resolve("episode.en.srt"), "subtitle");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);
        CliApplication application = application(renameRules("Season 1/renamed"));
        Path ruleOutput = tempDirectory.resolve("Season 1").resolve("renamed.mkv");

        CliFileResult preview = application
                .rename(List.of(source), false, false, null, silentOutput())
                .getFirst();
        CliFileResult applied = application
                .rename(List.of(source), false, true, null, silentOutput())
                .getFirst();

        for (CliFileResult result : List.of(preview, applied)) {
            assertEquals(CliFileResult.Status.FAILED, result.status, result.message);
            assertEquals(ruleOutput, result.target);
            assertTrue(result.message.contains("--move"), result.message);
            assertTrue(result.companionMoves.isEmpty());
            assertFalse(result.applied);
        }
        assertTrue(Files.exists(source));
        assertTrue(Files.exists(subtitle));
        assertFalse(Files.exists(tempDirectory.resolve("Season 1")));
        assertEquals(source.toFile(), job.currentFile);
    }

    @Test
    void withMovesOnARenameRuleMayChangeDirectory() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);

        CliFileResult result = application(renameRules("Season 1/renamed"))
                .rename(List.of(source), true, false, null, silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.MOVE_PLANNED, result.status, result.message);
        assertEquals(tempDirectory.resolve("Season 1").resolve("renamed.mkv"), result.target);
    }

    @Test
    void aFileSymlinkIsRenamedInItsOwnDirectoryAndItsTargetIsUntouched() throws Exception {
        Path library = Files.createDirectories(tempDirectory.resolve("library"));
        Path original = Files.writeString(library.resolve("original.mkv"), "video");
        Path originalSubtitle = Files.writeString(library.resolve("original.en.srt"), "subtitle");
        Path incoming = Files.createDirectories(tempDirectory.resolve("incoming"));
        Path link = createSymbolicLinkOrSkip(incoming.resolve("ep07.mkv"), Path.of("../library/original.mkv"));
        Job job = identifiedJob(link);
        when(jobs.add(link.toFile())).thenReturn(job);

        CliFileResult result = application(renameRules("renamed"))
                .rename(List.of(link), false, true, null, silentOutput())
                .getFirst();

        Path renamedLink = incoming.resolve("renamed.mkv");
        assertEquals(CliFileResult.Status.RENAMED, result.status, result.message);
        assertTrue(Files.isSymbolicLink(renamedLink));
        assertTrue(Files.isSameFile(original, renamedLink));
        assertFalse(Files.exists(link, java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertEquals("video", Files.readString(original));
        assertTrue(Files.exists(originalSubtitle));
        assertTrue(result.companionMoves.isEmpty());
    }

    @Test
    void renamingALinkNeverTakesItsBackingFileAsACompanion() throws Exception {
        Path backing = Files.writeString(tempDirectory.resolve("episode.mkv.bak"), "video");
        Path link = createSymbolicLinkOrSkip(tempDirectory.resolve("episode.mkv"), backing.getFileName());
        Files.writeString(tempDirectory.resolve("episode.en.srt"), "subtitle");
        when(jobs.add(link.toFile())).thenReturn(identifiedJob(link));

        CliFileResult result = application(renameRules("renamed"))
                .rename(List.of(link), false, true, null, silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.RENAMED, result.status, result.message);
        assertTrue(Files.exists(backing));
        assertTrue(Files.isSymbolicLink(result.target));
        assertTrue(Files.isSameFile(backing, result.target));
        assertEquals("subtitle", Files.readString(tempDirectory.resolve("renamed.en.srt")));
    }

    @Test
    void aFileSymlinkWhoseDestinationIsInAnotherDirectoryIsSkipped() throws Exception {
        Path library = Files.createDirectories(tempDirectory.resolve("library"));
        Path original = Files.writeString(library.resolve("original.mkv"), "video");
        Path link = createSymbolicLinkOrSkip(tempDirectory.resolve("ep07.mkv"), original);
        Job job = identifiedJob(link);
        when(jobs.add(link.toFile())).thenReturn(job);

        CliFileResult result = application(renameRules("Season 1/renamed"))
                .rename(List.of(link), true, true, null, silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.SKIPPED, result.status, result.message);
        assertEquals("symlink can't be moved", result.message);
        assertFalse(result.failed());
        assertFalse(result.applied);
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(Files.exists(original));
        assertFalse(Files.exists(tempDirectory.resolve("Season 1")));
    }

    @Test
    void followingLinksRenamesTheTargetWithItsCompanionsAndSaysSo() throws Exception {
        Path library = Files.createDirectories(tempDirectory.resolve("library"));
        Path original = Files.writeString(library.resolve("original.mkv"), "video");
        Files.writeString(library.resolve("original.en.srt"), "subtitle");
        Path link = createSymbolicLinkOrSkip(tempDirectory.resolve("ep07.mkv"), original);
        Path realOriginal = original.toRealPath();
        Job job = identifiedJob(realOriginal);
        when(jobs.add(realOriginal.toFile())).thenReturn(job);
        java.io.StringWriter err = new java.io.StringWriter();
        CliOutput output = new CliOutput(
                new PrintWriter(OutputStream.nullOutputStream()),
                new PrintWriter(err, true),
                CliOutput.Format.TABLE,
                true,
                false);

        CliFileResult result = application(renameRules("renamed"))
                .rename(List.of(link), false, true, null, output, CliApplication.Refresh.NONE, true)
                .getFirst();

        Path realLibrary = library.toRealPath();
        assertEquals(CliFileResult.Status.RENAMED, result.status, result.message);
        assertTrue(Files.exists(realLibrary.resolve("renamed.mkv")));
        assertTrue(Files.exists(realLibrary.resolve("renamed.en.srt")));
        assertTrue(Files.isSymbolicLink(link));
        assertTrue(err.toString().contains("following symlinks"), err.toString());
    }

    @Test
    void aCaseOnlyRenameChangesTheSpellingInTheDirectory() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);

        CliFileResult result = application(renameRules("Episode"))
                .rename(List.of(source), false, true, null, silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.RENAMED, result.status, result.message);
        assertEquals(tempDirectory.resolve("Episode.mkv"), result.target);
        try (java.util.stream.Stream<Path> entries = Files.list(tempDirectory)) {
            assertEquals(
                    List.of("Episode.mkv"),
                    entries.map(entry -> entry.getFileName().toString())
                            .filter(name -> name.endsWith(".mkv"))
                            .toList());
        }
        assertEquals("video", Files.readString(tempDirectory.resolve("Episode.mkv")));
    }

    @Test
    void unchangedRulesPreserveTheSourceAndExplainTheCurrentResult() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);
        CliApplication application = application(renameRules("episode"));

        CliFileResult result = application
                .rename(List.of(source), true, false, null, silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.UNCHANGED, result.status, result.message);
        assertEquals("Rules leave the path unchanged.", result.message);
        assertEquals(source, result.target);
    }

    @Test
    void commandRuleDocumentOverridesConfiguredRules() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);
        RuleDocument override = RuleDocument.parse("[rename]\nDO  SET 'override'\n[move]\n# no move rule");

        CliFileResult result = application(renameRules("configured"))
                .rename(List.of(source), true, false, override, silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.RENAME_PLANNED, result.status);
        assertEquals(tempDirectory.resolve("override.mkv"), result.target);
    }

    @ParameterizedTest
    @ValueSource(strings = {"DO INVALID 'name'", "IF A(Anime DO SET 'name'", "IF A([) DO SET 'name'"})
    void aBrokenSavedScriptIsAFileFailureInsteadOfAnUnchangedRename(String broken) throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        when(jobs.add(source.toFile())).thenReturn(identifiedJob(source));
        Rules rules = renameRules("discarded");
        rules.setRenameRules("# existing script\n" + broken);

        CliFileResult result = application(rules)
                .rename(List.of(source), true, true, null, silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.FAILED, result.status);
        assertTrue(result.message.contains("rename rule"), result.message);
        assertTrue(result.message.contains("line 2"), result.message);
        assertTrue(result.message.contains("episode.mkv"), result.message);
        assertTrue(Files.exists(source));
    }

    @Test
    void persistedRulesAreLoadedWhenTheOptionsContainScripts() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);
        Options options = new Options(tempDirectory.resolve("configured-options"));
        renameRules("from-options").saveToOptions(options);

        CliFileResult result = application(options, renameRules("ignored"))
                .rename(List.of(source), true, false, null, silentOutput())
                .getFirst();

        assertEquals(tempDirectory.resolve("from-options.mkv"), result.target);
    }

    @Test
    void excessivelyLongRuleResultIsTruncatedBeforePreflight() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Job job = identifiedJob(source);
        when(jobs.add(source.toFile())).thenReturn(job);

        CliFileResult result = application(renameRules("x".repeat(300)))
                .rename(List.of(source), true, false, null, silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.RENAME_PLANNED, result.status);
        assertTrue(result.target.getFileName().toString().endsWith(".mkv"));
        assertTrue(result.target.getFileName().toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                <= Rules.MAX_FILENAME_BYTES);
    }

    @Test
    void twoFilesWithTheSameTargetFailTheirPlanAndNothingIsApplied() throws Exception {
        Path first = Files.writeString(tempDirectory.resolve("first.mkv"), "first");
        Path second = Files.writeString(tempDirectory.resolve("second.mkv"), "second");
        when(jobs.add(first.toFile())).thenReturn(identifiedJob(first));
        when(jobs.add(second.toFile())).thenReturn(identifiedJob(second));
        StringWriter err = new StringWriter();

        List<CliFileResult> results = application(renameRules("same"))
                .rename(List.of(first, second), false, true, null, output(new PrintWriter(err, true)));

        for (CliFileResult result : results) {
            assertEquals(CliFileResult.Status.FAILED, result.status);
            assertTrue(result.message.contains(first.toString()), result.message);
            assertTrue(result.message.contains(second.toString()), result.message);
            assertFalse(result.applied);
        }
        assertTrue(Files.exists(first));
        assertTrue(Files.exists(second));
        assertFalse(Files.exists(tempDirectory.resolve("same.mkv")));
        assertTrue(err.toString().contains("nothing was applied"), err.toString());
    }

    @Test
    void anOccupiedDestinationFailsOnlyThatFileAndTheRestIsApplied() throws Exception {
        Path blockedDirectory = Files.createDirectories(tempDirectory.resolve("blocked"));
        Path freeDirectory = Files.createDirectories(tempDirectory.resolve("free"));
        Path blocked = Files.writeString(blockedDirectory.resolve("episode.mkv"), "blocked");
        Path occupant = Files.writeString(blockedDirectory.resolve("renamed.mkv"), "already here");
        Path free = Files.writeString(freeDirectory.resolve("episode.mkv"), "free");
        when(jobs.add(blocked.toFile())).thenReturn(identifiedJob(blocked));
        when(jobs.add(free.toFile())).thenReturn(identifiedJob(free));
        StringWriter err = new StringWriter();

        List<CliFileResult> results = application(renameRules("renamed"))
                .rename(List.of(blocked, free), false, true, null, output(new PrintWriter(err, true)));

        CliFileResult blockedResult = resultFor(results, blocked);
        CliFileResult freeResult = resultFor(results, free);
        assertEquals(CliFileResult.Status.FAILED, blockedResult.status);
        assertTrue(blockedResult.message.contains("Destination already exists: " + occupant), blockedResult.message);
        assertEquals("already here", Files.readString(occupant));
        assertTrue(Files.exists(blocked));
        assertEquals(CliFileResult.Status.RENAMED, freeResult.status, freeResult.message);
        assertTrue(Files.exists(freeDirectory.resolve("renamed.mkv")));
        assertTrue(err.toString().contains("Plan validated. Applying 1 file."), err.toString());
    }

    @Test
    void aSourceThatChangesAfterThePlanIsSkippedAndLeftInPlace() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        when(jobs.add(source.toFile())).thenReturn(identifiedJob(source));
        PrintWriter err = onStderr("Plan validated", () -> {
            Files.writeString(source, "a different, longer video");
        });

        CliFileResult result = application(renameRules("renamed"))
                .rename(List.of(source), false, true, null, output(err))
                .getFirst();

        assertTrue(result.failed());
        assertTrue(result.message.contains("changed since the plan"), result.message);
        assertTrue(Files.exists(source));
        assertFalse(Files.exists(tempDirectory.resolve("renamed.mkv")));
    }

    @Test
    void aCompanionThatChangesAfterThePlanKeepsTheWholeFileInPlace() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Path subtitle = Files.writeString(tempDirectory.resolve("episode.en.srt"), "subtitle");
        when(jobs.add(source.toFile())).thenReturn(identifiedJob(source));
        PrintWriter err = onStderr("Plan validated", () -> {
            Files.writeString(subtitle, "a corrected, longer subtitle");
        });

        CliFileResult result = application(renameRules("renamed"))
                .rename(List.of(source), false, true, null, output(err))
                .getFirst();

        assertTrue(result.failed());
        assertTrue(result.message.contains(subtitle.toString()), result.message);
        assertTrue(Files.exists(source));
        assertTrue(Files.exists(subtitle));
    }

    @Test
    void aDestinationTakenAfterThePlanIsSkippedBeforeAnythingMoves() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("episode.mkv"), "video");
        Path target = tempDirectory.resolve("renamed.mkv");
        when(jobs.add(source.toFile())).thenReturn(identifiedJob(source));
        PrintWriter err = onStderr("Plan validated", () -> {
            Files.writeString(target, "arrived meanwhile");
        });

        CliFileResult result = application(renameRules("renamed"))
                .rename(List.of(source), false, true, null, output(err))
                .getFirst();

        assertTrue(result.failed());
        assertTrue(result.message.contains("Destination now exists: " + target), result.message);
        assertTrue(result.message.contains("run again"), result.message);
        assertEquals("arrived meanwhile", Files.readString(target));
        assertTrue(Files.exists(source));
    }

    private static CliFileResult resultFor(List<CliFileResult> results, Path source) {
        return results.stream()
                .filter(result -> result.source.equals(source))
                .findFirst()
                .orElseThrow();
    }

    private static CliOutput output(PrintWriter err) {
        return new CliOutput(
                new PrintWriter(OutputStream.nullOutputStream()), err, CliOutput.Format.TABLE, true, false);
    }

    @FunctionalInterface
    interface FileChange {
        void run() throws Exception;
    }

    /** A stderr that runs {@code change} once, as soon as {@code marker} is written to it. */
    static PrintWriter onStderr(String marker, FileChange change) {
        return new PrintWriter(
                new Writer() {
                    private final StringBuilder written = new StringBuilder();
                    private boolean fired;

                    @Override
                    public void write(char[] characters, int offset, int length) {
                        written.append(characters, offset, length);
                        if (!fired && written.indexOf(marker) >= 0) {
                            fired = true;
                            try {
                                change.run();
                            } catch (Exception exception) {
                                throw new IllegalStateException(exception);
                            }
                        }
                    }

                    @Override
                    public void flush() {}

                    @Override
                    public void close() {}
                },
                true);
    }

    private CliApplication application(Rules rules) {
        return application(new Options(tempDirectory.resolve("config")), rules);
    }

    private CliApplication application(Options options, Rules rules) {
        return new CliApplication(options, rules, Set.of("mkv"), settings -> {
            throw new AssertionError("Cached identification must not access the network");
        });
    }

    private static Rules renameRules(String baseName) {
        Rules rules = new Rules();
        rules.setRenameRules("DO SET '" + baseName + "'");
        rules.setMoveRules("# no move rule");
        return rules;
    }

    private static Job identifiedJob(Path source) {
        Job job = new Job(source.toFile(), Job.FINISHED);
        job.ed2kHash = "cached-ed2k";
        job.fileSize = source.toFile().length();
        job.fileModifiedTime = source.toFile().lastModified();
        AniDBFile file = new AniDBFile(100);
        file.setExtension("mkv");
        file.setDefaultName("episode");
        file.setEd2kHash("cached-ed2k");
        file.setCrcHash("crc");
        file.setMd5Hash("md5");
        file.setShaHash("sha1");
        file.setDubLanguage("jap");
        file.setSubLanguage("eng");
        file.setQuality("HD");
        file.setRipSource("BluRay");
        file.setResolution("1920x1080");
        file.setVideoCodec("H264");
        file.setAudioCodec("AAC");
        Anime anime = new Anime(10);
        anime.year = 2026;
        anime.endYear = 2026;
        anime.episodeCount = 1;
        anime.latestEpisode = 1;
        anime.type = "TV";
        anime.romajiTitle = "Anime";
        anime.kanjiTitle = "Anime";
        anime.englishTitle = "Anime";
        anime.categories = "test";
        anime.init();
        Episode episode = new Episode(20);
        episode.num = "1";
        episode.eng = "Episode";
        episode.rom = "Episode";
        episode.kan = "Episode";
        Group group = new Group(30);
        group.name = "Group";
        group.shortName = "Group";
        file.setAnime(anime);
        file.setEpisode(episode);
        file.setGroup(group);
        file.setJob(job);
        job.anidbFile = file;
        return job;
    }

    static Path createSymbolicLinkOrSkip(Path link, Path target) {
        try {
            return Files.createSymbolicLink(link, target);
        } catch (Exception exception) {
            Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + exception.getMessage());
            return link;
        }
    }

    private static CliOutput silentOutput() {
        PrintWriter discard = new PrintWriter(OutputStream.nullOutputStream());
        return new CliOutput(discard, discard, CliOutput.Format.TABLE, true, false);
    }
}
