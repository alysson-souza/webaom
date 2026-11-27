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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import epox.webaom.net.AniDBFileClient;
import epox.webaom.net.AniDBFileClient.MylistAddOutcome.Result;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliApplicationProcessTest {
    @TempDir
    Path temporaryDirectory;

    private JobList previousJobs;
    private JobCounter previousJobCounter;
    private DatabaseManager previousDatabaseManager;
    private Cache previousCache;
    private String previousUsername;
    private String previousPassword;
    private JobList jobs;
    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    @BeforeEach
    void setUp() {
        previousJobs = AppContext.jobs;
        previousJobCounter = AppContext.jobCounter;
        previousDatabaseManager = AppContext.databaseManager;
        previousCache = AppContext.cache;
        previousUsername = AppContext.userPass.username;
        previousPassword = AppContext.userPass.password;
        jobs = mock(JobList.class);
        AppContext.jobs = jobs;
        AppContext.jobCounter = new JobCounter();
        AppContext.databaseManager = mock(DatabaseManager.class);
        AppContext.cache = mock(Cache.class);
        when(AppContext.databaseManager.update(anyInt(), any(), anyInt())).thenReturn(true);
        AppContext.userPass.username = "user";
        AppContext.userPass.password = "password";
    }

    @AfterEach
    void tearDown() {
        AppContext.jobs = previousJobs;
        AppContext.jobCounter = previousJobCounter;
        AppContext.databaseManager = previousDatabaseManager;
        AppContext.cache = previousCache;
        AppContext.userPass.username = previousUsername;
        AppContext.userPass.password = previousPassword;
    }

    @Test
    void aPreviewShowsEveryStepAndTheHeaderAndChangesNothing() throws Exception {
        Path source = cachedFile("episode.mkv", 0);
        CliApplication application = application(rules("renamed", null), offline());

        CliFileResult result = application
                .process(List.of(source), settings(CliApplication.ProcessMode.PREVIEW), output(), refuse())
                .getFirst();

        assertEquals("matched", result.steps.identify);
        assertEquals("add if absent", result.steps.mylist);
        assertEquals("rename", result.steps.rename);
        assertEquals(temporaryDirectory.resolve("renamed.mkv"), result.target);
        assertTrue(Files.exists(source));
        assertTrue(
                err.toString()
                        .contains("Preview only | 1 file | MyList on (config) | rename: custom (1 line) (config) | "
                                + "move: none"),
                err.toString());
        assertTrue(err.toString().contains("1 file would be renamed in place. Up to 1 MyList add."), err.toString());
        assertTrue(err.toString().contains("Run again with --apply"), err.toString());
        assertTrue(out.toString().contains("MyList:   add if absent"), out.toString());
        assertTrue(out.toString().contains("Rename:   rename → " + temporaryDirectory.resolve("renamed.mkv")));
    }

    @Test
    void aPreviewNamesTheMylistActionForEachCaseAndCountsAMoveOnceWithItsNewName() throws Exception {
        Path library = temporaryDirectory.resolve("library");
        Path listed = cachedFile("a-listed.mkv", 321, "1");
        Path fresh = cachedFile("b-fresh.mkv", 0, "2");
        CliApplication application = application(rules("%enr", library), offline());

        List<CliFileResult> results = application.process(
                List.of(listed, fresh), settings(CliApplication.ProcessMode.PREVIEW), output(), refuse());

        assertEquals("already listed (kept)", results.get(0).steps.mylist);
        assertEquals("add if absent", results.get(1).steps.mylist);
        assertEquals("move", results.get(0).steps.rename);
        assertTrue(
                err.toString()
                        .contains("2 files would move to " + library + "; 2 would also change name. Up to 1 "
                                + "MyList add. 1 already listed."),
                err.toString());
    }

    @Test
    void withAFieldOptionThePreviewSaysWhatChangesIfTheFileIsListedAlready() throws Exception {
        Path listed = cachedFile("listed.mkv", 321);
        CliApplication.ProcessSettings withStorage = new CliApplication.ProcessSettings(
                CliApplication.ProcessMode.PREVIEW,
                on(),
                on(),
                new CliApplication.Action(true, null),
                new CliApplication.MylistOverrides(false, null, null, "NAS", null),
                null,
                null,
                CliApplication.Refresh.NONE,
                false);

        CliFileResult result = application(rules("renamed", null), offline())
                .process(List.of(listed), withStorage, output(), refuse())
                .getFirst();

        assertEquals("add if absent; otherwise set unwatched, storage", result.steps.mylist);
    }

    @Test
    void rulesThatLeaveFilesWhereTheyAreSaySoDirectly() throws Exception {
        Path source = cachedFile("episode.mkv", 0);
        CliApplication application = application(new Rules(), offline());
        CliApplication.ProcessSettings renameOnly = new CliApplication.ProcessSettings(
                CliApplication.ProcessMode.PREVIEW,
                new CliApplication.Action(false, "--no-mylist"),
                on(),
                new CliApplication.Action(true, null),
                CliApplication.MylistOverrides.none(),
                null,
                null,
                CliApplication.Refresh.NONE,
                false);

        CliFileResult result = application
                .process(List.of(source), renameOnly, output(), refuse())
                .getFirst();

        assertEquals("unchanged", result.steps.rename);
        assertNull(result.steps.mylist);
        assertTrue(
                err.toString()
                        .contains("Preview only | 1 file | MyList off (--no-mylist) | rename: default template "
                                + "(config) | move: none"),
                err.toString());
        assertTrue(err.toString().contains("1 file would stay in " + temporaryDirectory + "."), err.toString());
    }

    @Test
    void applyingAddsToMylistThenMovesEachFileWritingOneStatusPerStep() throws Exception {
        Path library = temporaryDirectory.resolve("library");
        Path first = cachedFile("first.mkv", 0, "1");
        Path second = cachedFile("second.mkv", 321, "2");
        Files.writeString(temporaryDirectory.resolve("first.en.srt"), "subtitle");
        AniDBFileClient client = loggedInClient();
        when(client.addToMylist(any(Job.class), any(), any()))
                .thenReturn(new AniDBFileClient.MylistAddOutcome(98765, Result.CREATED))
                .thenReturn(new AniDBFileClient.MylistAddOutcome(321, Result.KEPT));

        List<CliFileResult> results = application(rules("%enr", library), client)
                .process(
                        List.of(first, second),
                        settings(CliApplication.ProcessMode.APPLY),
                        output(CliOutput.Format.JSONL),
                        refuse());

        assertEquals("added", results.get(0).steps.mylist);
        assertEquals("kept", results.get(1).steps.mylist);
        assertEquals("moved", results.get(0).steps.rename);
        assertEquals(CliFileResult.Status.MOVED, results.get(0).status);
        assertEquals(library, results.get(0).target.getParent());
        assertTrue(Files.exists(results.get(0).target));
        assertTrue(Files.exists(results.get(0).companionMoves.getFirst().target));
        assertTrue(Files.exists(results.get(1).target));
        assertFalse(Files.exists(first));
        List<String> rows = out.toString().lines().toList();
        assertEquals(2, rows.size(), out.toString());
        assertTrue(rows.getFirst().contains("\"identify\":\"matched\",\"mylist\":\"added\",\"rename\":\"moved\""));
        assertTrue(err.toString().contains("Applying | 2 files | MyList on (config)"), err.toString());
        assertTrue(
                err.toString().contains("Done: 1 added to MyList, 1 already listed (kept), 2 moved."), err.toString());
    }

    @Test
    void aFileWhoseMylistStepFailsStaysInTheInbox() throws Exception {
        Path source = cachedFile("episode.mkv", 0);
        AniDBFileClient client = loggedInClient();
        when(client.addToMylist(any(Job.class), any(), any()))
                .thenReturn(new AniDBFileClient.MylistAddOutcome(0, Result.FAILED));
        when(client.getLastError()).thenReturn("Server busy");

        CliFileResult result = application(rules("renamed", null), client)
                .process(List.of(source), settings(CliApplication.ProcessMode.APPLY), output(), refuse())
                .getFirst();

        assertEquals("failed", result.steps.mylist);
        assertEquals("not started", result.steps.rename);
        assertTrue(result.failed());
        assertTrue(Files.exists(source));
        assertTrue(err.toString().contains("Done: 1 failed."), err.toString());
    }

    @Test
    void aRenameThePlanRefusesStillGetsItsMylistAddAndTheFileCountsAsFailed() throws Exception {
        Path source = cachedFile("episode.mkv", 0);
        Files.writeString(temporaryDirectory.resolve("renamed.mkv"), "someone else's file");
        AniDBFileClient client = loggedInClient();
        when(client.addToMylist(any(Job.class), any(), any()))
                .thenReturn(new AniDBFileClient.MylistAddOutcome(98765, Result.CREATED));

        CliFileResult result = application(rules("renamed", null), client)
                .process(List.of(source), settings(CliApplication.ProcessMode.APPLY), output(), refuse())
                .getFirst();

        assertEquals("added", result.steps.mylist);
        assertEquals("failed", result.steps.rename);
        assertTrue(result.failed());
        assertTrue(result.message.contains("Destination already exists"), result.message);
        assertTrue(Files.exists(source));
    }

    @Test
    void twoFilesBoundForOnePathStopTheRunBeforeAnyMylistWrite() throws Exception {
        Path first = cachedFile("first.mkv", 0);
        Path second = cachedFile("second.mkv", 0);
        AniDBFileClient client = loggedInClient();

        List<CliFileResult> results = application(rules("same", null), client)
                .process(List.of(first, second), settings(CliApplication.ProcessMode.APPLY), output(), refuse());

        assertTrue(results.stream().allMatch(CliFileResult::failed));
        verify(client, never()).addToMylist(any(Job.class), any(), any());
        assertTrue(Files.exists(first) && Files.exists(second));
    }

    @Test
    void aConfirmedPlanAsksAboutTheFilesShownAndAppliesOnlyOnYes() throws Exception {
        Path source = cachedFile("episode.mkv", 0);
        AniDBFileClient client = loggedInClient();
        when(client.addToMylist(any(Job.class), any(), any()))
                .thenReturn(new AniDBFileClient.MylistAddOutcome(98765, Result.CREATED));
        List<String> questions = new ArrayList<>();

        List<CliFileResult> declined = application(rules("renamed", null), client)
                .process(List.of(source), settings(CliApplication.ProcessMode.CONFIRM), output(), question -> {
                    questions.add(question);
                    return false;
                });

        assertEquals(List.of("Apply this plan to the 1 file shown? [y/N] "), questions);
        assertEquals("add if absent", declined.getFirst().steps.mylist);
        assertTrue(Files.exists(source));
        assertTrue(err.toString().contains("Nothing was applied."), err.toString());
        verify(client, never()).addToMylist(any(Job.class), any(), any());

        AppContext.jobs = jobs = mock(JobList.class);
        cachedFile("episode.mkv", 0);
        out.getBuffer().setLength(0);
        CliFileResult approved = application(rules("renamed", null), client)
                .process(List.of(source), settings(CliApplication.ProcessMode.CONFIRM), output(), question -> true)
                .getFirst();

        assertEquals("renamed", approved.steps.rename);
        assertTrue(Files.exists(temporaryDirectory.resolve("renamed.mkv")));
        // The plan's row, then the same file again with what applying it did.
        assertTrue(out.toString().contains("Rename:   rename →"), out.toString());
        assertTrue(out.toString().contains("Rename:   renamed →"), out.toString());
    }

    @Test
    void theProgressLineStaysOffTheScreenWhileThePromptWaits() throws Exception {
        Path source = cachedFile("episode.mkv", 0);
        CliProgress progress = new CliProgress(new PrintWriter(err, true), true, () -> 120, System::currentTimeMillis);
        CliOutput output = new CliOutput(
                new PrintWriter(out, true),
                new PrintWriter(err, true),
                CliOutput.Format.TABLE,
                false,
                false,
                CliStyle.plain(),
                progress);
        output.beginResults(CliOutput.ResultView.PROCESS);
        List<String> screenAtQuestion = new ArrayList<>();
        List<String> drawnWhileAsking = new ArrayList<>();

        application(rules("renamed", null), loggedInClient())
                .process(List.of(source), settings(CliApplication.ProcessMode.CONFIRM), output, question -> {
                    screenAtQuestion.add(err.toString());
                    int before = err.getBuffer().length();
                    // The once-a-second redraw, which would write over the question and the answer being typed.
                    progress.tick();
                    drawnWhileAsking.add(err.getBuffer().substring(before));
                    return false;
                });

        assertTrue(screenAtQuestion.getFirst().endsWith(System.lineSeparator()), screenAtQuestion.getFirst());
        assertEquals(List.of(""), drawnWhileAsking);
    }

    @Test
    void ctrlCAtThePromptCancelsWithNothingApplied() throws Exception {
        Path source = cachedFile("episode.mkv", 0);
        AniDBFileClient client = loggedInClient();

        CliException cancelled = assertThrows(CliException.class, () -> application(rules("renamed", null), client)
                .process(List.of(source), settings(CliApplication.ProcessMode.CONFIRM), output(), question -> {
                    throw new CliPrompt.Cancelled(CliExitCode.CANCELLED);
                }));

        assertEquals(CliExitCode.CANCELLED, cancelled.exitCode());
        assertTrue(cancelled.getMessage().contains("nothing was applied"), cancelled.getMessage());
        assertTrue(Files.exists(source));
        verify(client, never()).addToMylist(any(Job.class), any(), any());
    }

    @Test
    void aRunThatMayWriteToMylistAsksForALoginEvenWhenEveryFileIsCached() throws Exception {
        AppContext.userPass.username = null;
        AppContext.userPass.password = null;
        Path source = cachedFile("episode.mkv", 0);

        CliException apply = assertThrows(CliException.class, () -> application(rules("renamed", null), offline())
                .process(List.of(source), settings(CliApplication.ProcessMode.APPLY), output(), refuse()));
        List<CliFileResult> preview = application(rules("renamed", null), offline())
                .process(List.of(source), settings(CliApplication.ProcessMode.PREVIEW), output(), refuse());

        assertEquals(CliExitCode.NEEDS_USER, apply.exitCode());
        assertTrue(apply.getMessage().startsWith("AniDB login required to process these files."));
        assertEquals("matched", preview.getFirst().steps.identify);
    }

    @Test
    void rulesAreNamedWithoutMakingTheUserReadThem() {
        assertEquals("default template", CliApplication.rulesLabel(new Rules().getRenameRules(), null, true));
        assertEquals("none", CliApplication.rulesLabel("#MOVE", null, false));
        assertEquals(
                "custom (2 lines)", CliApplication.rulesLabel("# comment\nDO ADD '%ann'\n\nDO ADD '%enr'", null, true));
        assertEquals("mine.txt (1 line)", CliApplication.rulesLabel("DO ADD '%ann'", Path.of("/rules/mine.txt"), true));
    }

    private CliApplication.ProcessSettings settings(CliApplication.ProcessMode mode) {
        return new CliApplication.ProcessSettings(
                mode,
                on(),
                on(),
                new CliApplication.Action(true, null),
                CliApplication.MylistOverrides.none(),
                null,
                null,
                CliApplication.Refresh.NONE,
                false);
    }

    private static CliApplication.Action on() {
        return new CliApplication.Action(true, "config");
    }

    private static CliApplication.Confirmation refuse() {
        return question -> {
            throw new AssertionError("Only a confirmed plan asks: " + question);
        };
    }

    private CliOutput output() {
        return output(CliOutput.Format.TABLE);
    }

    private CliOutput output(CliOutput.Format format) {
        CliOutput output = new CliOutput(new PrintWriter(out, true), new PrintWriter(err, true), format, false, false);
        output.beginResults(CliOutput.ResultView.PROCESS);
        return output;
    }

    private CliApplication application(Rules rules, AniDBFileClient client) {
        return new CliApplication(
                new Options(temporaryDirectory.resolve("config")), rules, Set.of("mkv"), settings -> client);
    }

    /** A client the run must never use: every file is a cache hit and nothing is written to MyList. */
    private static AniDBFileClient offline() {
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenThrow(new AssertionError("A preview of cached files needs no AniDB session"));
        return client;
    }

    private static AniDBFileClient loggedInClient() throws Exception {
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenReturn(true);
        when(client.encrypt()).thenReturn(25);
        when(client.login()).thenReturn(true);
        return client;
    }

    /** Rename rules that set the name to {@code name}, and move rules that file it in {@code folder} when given. */
    private static Rules rules(String name, Path folder) {
        Rules rules = new Rules();
        rules.setRenameRules("DO SET '" + name + "'");
        rules.setMoveRules(folder == null ? "#MOVE" : "DO SET '" + folder + "/'");
        return rules;
    }

    private Path cachedFile(String name, int mylistEntryId) throws Exception {
        return cachedFile(name, mylistEntryId, "1");
    }

    /** A file WebAOM has identified before, as episode {@code episodeNumber}, with the MyList entry it saw. */
    private Path cachedFile(String name, int mylistEntryId, String episodeNumber) throws Exception {
        Path source = temporaryDirectory.resolve(name);
        if (!Files.exists(source)) {
            Files.writeString(source, "video " + name);
        }
        Job job = new Job(source.toFile(), Job.FINISHED);
        job.ed2kHash = "cached-ed2k";
        job.fileSize = source.toFile().length();
        job.fileModifiedTime = source.toFile().lastModified();
        job.mylistId = mylistEntryId;
        AniDBFile file = new AniDBFile(100);
        file.setFileId(100);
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
        file.setMylistEntryId(mylistEntryId);
        Anime anime = new Anime(10);
        anime.year = 2026;
        anime.endYear = 2026;
        anime.episodeCount = 2;
        anime.latestEpisode = 2;
        anime.type = "TV";
        anime.romajiTitle = "Anime";
        anime.kanjiTitle = "Anime";
        anime.englishTitle = "Anime";
        anime.categories = "test";
        anime.init();
        Episode episode = new Episode(20);
        episode.num = episodeNumber;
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
        when(jobs.add(source.toFile())).thenReturn(job);
        return source;
    }
}
