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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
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
import epox.webaom.net.AniDBException;
import epox.webaom.net.AniDBFileClient;
import epox.webaom.net.AniDBFileClient.MylistAddOutcome.Result;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Long batches: results stream as files finish, plan then apply, progress, Ctrl-C and bans. */
class CliApplicationBatchTest {
    @TempDir
    Path temporaryDirectory;

    private JobList previousJobs;
    private JobCounter previousJobCounter;
    private DatabaseManager previousDatabaseManager;
    private Cache previousCache;
    private String previousUsername;
    private String previousPassword;
    private String previousApiKey;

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
        previousApiKey = AppContext.userPass.apiKey;

        AppContext.jobs = new JobList();
        AppContext.jobCounter = new JobCounter();
        AppContext.databaseManager = mock(DatabaseManager.class);
        AppContext.cache = mock(Cache.class);
        AppContext.userPass.username = "user";
        AppContext.userPass.password = "password";
        AppContext.userPass.apiKey = null;
    }

    @AfterEach
    void tearDown() {
        AppContext.jobs = previousJobs;
        AppContext.jobCounter = previousJobCounter;
        AppContext.databaseManager = previousDatabaseManager;
        AppContext.cache = previousCache;
        AppContext.userPass.username = previousUsername;
        AppContext.userPass.password = previousPassword;
        AppContext.userPass.apiKey = previousApiKey;
    }

    @Test
    void identifyWritesEachJsonlRowAsSoonAsThatFileIsIdentified() throws Exception {
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"), mediaFile("c.mkv"));
        AniDBFileClient client = identifiedClient();
        List<String> stdoutAtEachLookup = new ArrayList<>();
        when(client.lookupFile(anyLong(), any(), anyString())).thenAnswer(invocation -> {
            stdoutAtEachLookup.add(out.toString());
            return new AniDBFileClient.FileLookup(fileFields(), false, null);
        });
        CliOutput output = output(CliOutput.Format.JSONL);

        Cli.runFiles(
                output, CliOutput.ResultView.IDENTIFY, () -> application(client).identify(files, output));

        assertEquals(List.of(0L, 1L, 2L), lineCounts(stdoutAtEachLookup));
        assertEquals(3, out.toString().lines().count());
    }

    @Test
    void mylistAddWritesEachTableRowBeforeTheNextFileIsSent() throws Exception {
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"));
        AniDBFileClient client = identifiedClient();
        List<String> stdoutAtEachWrite = new ArrayList<>();
        when(client.addToMylist(any(Job.class), any(), any())).thenAnswer(invocation -> {
            stdoutAtEachWrite.add(out.toString());
            return new AniDBFileClient.MylistAddOutcome(stdoutAtEachWrite.size(), Result.CREATED);
        });
        CliOutput output = output(CliOutput.Format.TABLE);

        Cli.runFiles(output, CliOutput.ResultView.STANDARD, () -> application(client)
                .mylist(files, CliApplication.MylistAction.ADD, CliApplication.MylistOverrides.none(), output));

        assertTrue(stdoutAtEachWrite.get(0).isEmpty(), stdoutAtEachWrite.get(0));
        assertTrue(stdoutAtEachWrite.get(1).contains("a.mkv"), stdoutAtEachWrite.get(1));
        assertTrue(!stdoutAtEachWrite.get(1).contains("b.mkv"), stdoutAtEachWrite.get(1));
    }

    @Test
    void theRunSummaryGoesToStderrInEveryFormat() throws Exception {
        for (CliOutput.Format format : CliOutput.Format.values()) {
            out.getBuffer().setLength(0);
            err.getBuffer().setLength(0);
            AppContext.jobs = new JobList();
            Path file = mediaFile("summary-" + format + ".mkv");
            CliOutput output = output(format);
            CliApplication application = application(identifiedClient());

            Cli.runFiles(
                    output,
                    CliOutput.ResultView.STANDARD,
                    () -> application.hash(List.of(file), java.util.EnumSet.of(FileHasher.Algorithm.ED2K), output));

            assertTrue(err.toString().contains("1 file, 0 failed or unknown"), format + ": " + err);
            assertTrue(!out.toString().contains("failed or unknown"), format + ": " + out);
        }
    }

    @Test
    void aFileThatChangesAfterThePlanGetsNoMylistWrite() throws Exception {
        Path file = mediaFile("a.mkv");
        AniDBFileClient client = identifiedClient();
        CliOutput output = new CliOutput(
                new PrintWriter(out, true),
                CliApplicationRenameCharacterizationTest.onStderr("Plan validated", () -> {
                    Files.writeString(file, "replaced by a different, longer episode");
                }),
                CliOutput.Format.TABLE,
                false,
                false);

        CliFileResult result = application(client)
                .mylist(List.of(file), CliApplication.MylistAction.ADD, CliApplication.MylistOverrides.none(), output)
                .getFirst();

        assertTrue(result.failed());
        assertTrue(result.message.contains("changed since the plan"), result.message);
        verify(client, never()).addToMylist(any(Job.class), any(), any());
    }

    @Test
    void aTerminalProgressLineShowsHashingAndTheAniDBQueryForTheCurrentFile() throws Exception {
        Path file = mediaFile("ep07.mkv");
        AniDBFileClient client = identifiedClient();
        CliProgress progress = new CliProgress(new PrintWriter(err, true), true, () -> 120, System::currentTimeMillis);
        CliOutput output = new CliOutput(
                new PrintWriter(out, true),
                new PrintWriter(err, true),
                CliOutput.Format.JSONL,
                false,
                false,
                CliStyle.plain(),
                progress);

        Cli.runFiles(
                output, CliOutput.ResultView.IDENTIFY, () -> application(client).identify(List.of(file), output));

        assertTrue(err.toString().contains("\rIdentifying 1/1 | ep07.mkv | hashing 100% ("), err.toString());
        assertTrue(err.toString().contains("\rIdentifying 1/1 | ep07.mkv | querying AniDB"), err.toString());
        assertTrue(err.toString().contains("1 file, 0 failed or unknown"), err.toString());
        assertTrue(!out.toString().replace(System.lineSeparator(), "\n").contains("\r"), out.toString());
    }

    @Test
    void aFirstCtrlCStopsBeforeTheNextFileKeepsWhatFinishedAndSaysHowToRerun() throws Exception {
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"), mediaFile("c.mkv"));
        AniDBFileClient client = identifiedClient();
        CliCancellation cancellation = cancellation("webaom identify ./incoming");
        when(client.lookupFile(anyLong(), any(), anyString())).thenAnswer(invocation -> {
            // Ctrl-C while AniDB answers the first file: its reply still counts.
            cancellation.signal();
            return new AniDBFileClient.FileLookup(fileFields(), false, null);
        });
        CliApplication application = application(client);
        application.setCancellation(cancellation);
        CliOutput output = output(CliOutput.Format.JSON);

        CliException stopped = assertThrows(
                CliException.class,
                () -> Cli.runFiles(output, CliOutput.ResultView.IDENTIFY, () -> application.identify(files, output)));

        assertEquals(130, stopped.exitCode());
        assertEquals(
                lines("1 identification cached.", "2 files were not tried.", "Rerun: webaom identify ./incoming"),
                stopped.getMessage());
        assertEquals(1, stopped.completedResults().size());
        assertTrue(out.toString().startsWith("[{") && out.toString().trim().endsWith("}]"), out.toString());
        assertEquals(1, out.toString().split("\"path\"").length - 1, out.toString());
        verify(client, times(1)).lookupFile(anyLong(), any(), anyString());
        assertFalse(Thread.currentThread().isInterrupted());
    }

    @Test
    void anAniDBWaitCutShortByCtrlCIsACancellationAndThatFileIsNotReported() throws Exception {
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"), mediaFile("c.mkv"));
        AniDBFileClient client = identifiedClient();
        CliCancellation cancellation = cancellation("webaom identify ./incoming");
        when(client.lookupFile(anyLong(), any(), anyString()))
                .thenReturn(new AniDBFileClient.FileLookup(fileFields(), false, null))
                .thenAnswer(invocation -> {
                    cancellation.signal();
                    throw new AniDBException(AniDBException.CLIENT_SYSTEM, "Java: sleep interrupted");
                });
        CliApplication application = application(client);
        application.setCancellation(cancellation);

        CliException stopped =
                assertThrows(CliException.class, () -> application.identify(files, output(CliOutput.Format.JSONL)));

        assertEquals(130, stopped.exitCode());
        assertEquals(
                lines("1 identification cached.", "2 files were not tried.", "Rerun: webaom identify ./incoming"),
                stopped.getMessage());
        assertEquals(1, stopped.completedResults().size());
        assertEquals(1, out.toString().lines().count(), out.toString());
    }

    @Test
    void aCtrlCAfterAMylistRequestWasSentReportsThatFileAsOutcomeUnknown() throws Exception {
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"));
        AniDBFileClient client = identifiedClient();
        CliCancellation cancellation = cancellation("webaom mylist add ./incoming");
        CliApplication application = application(client);
        application.setCancellation(cancellation);
        when(client.addToMylist(any(Job.class), any(), any())).thenAnswer(invocation -> {
            application.noteRequestSent();
            cancellation.signal();
            throw new AniDBException(AniDBException.CLIENT_SYSTEM, "Java: interrupted");
        });

        CliOutput output = output(CliOutput.Format.JSONL);

        CliException stopped = assertThrows(
                CliException.class,
                () -> Cli.runFiles(
                        output,
                        CliOutput.ResultView.STANDARD,
                        () -> application.mylist(
                                files,
                                CliApplication.MylistAction.ADD,
                                CliApplication.MylistOverrides.none(),
                                output)));

        assertEquals(130, stopped.exitCode());
        CliFileResult uncertain = stopped.completedResults().getFirst();
        assertEquals(CliFileResult.Status.OUTCOME_UNKNOWN, uncertain.status);
        assertTrue(uncertain.message.contains("next run"), uncertain.message);
        assertTrue(out.toString().contains("\"status\":\"outcome_unknown\""), out.toString());
        assertTrue(stopped.getMessage().startsWith("Stopped after 1/2 files: 1 with an unknown outcome."));
        assertTrue(stopped.getMessage().contains("1 file was not tried."), stopped.getMessage());
        assertTrue(stopped.getMessage().endsWith("Rerun: webaom mylist add ./incoming"), stopped.getMessage());
        verify(client, times(1)).addToMylist(any(Job.class), any(), any());
    }

    @Test
    void aCtrlCOnceThePlanIsValidatedStartsNoMylistWrite() throws Exception {
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"));
        AniDBFileClient client = identifiedClient();
        CliCancellation cancellation = cancellation("webaom mylist add ./incoming");
        CliApplication application = application(client);
        application.setCancellation(cancellation);
        CliOutput output = new CliOutput(
                new PrintWriter(out, true),
                CliApplicationRenameCharacterizationTest.onStderr("Plan validated", cancellation::signal),
                CliOutput.Format.TABLE,
                false,
                false);

        CliException stopped = assertThrows(
                CliException.class,
                () -> application.mylist(
                        files, CliApplication.MylistAction.ADD, CliApplication.MylistOverrides.none(), output));

        assertEquals(130, stopped.exitCode());
        assertEquals(
                lines(
                        "Stopped after 0/2 files; nothing was changed.",
                        "2 files were not tried.",
                        "Rerun: webaom mylist add ./incoming"),
                stopped.getMessage());
        verify(client, never()).addToMylist(any(Job.class), any(), any());
    }

    @Test
    void aBanWhilePlanningSaysWhereTheRunStoppedAndThatNothingWasChanged() throws Exception {
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"), mediaFile("c.mkv"));
        AniDBFileClient client = identifiedClient();
        when(client.lookupFile(anyLong(), any(), anyString()))
                .thenReturn(new AniDBFileClient.FileLookup(fileFields(), false, null))
                .thenThrow(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));

        CliException stopped = assertThrows(CliException.class, () -> application(client)
                .mylist(
                        files,
                        CliApplication.MylistAction.ADD,
                        CliApplication.MylistOverrides.none(),
                        output(CliOutput.Format.JSONL)));

        assertEquals(5, stopped.exitCode());
        assertEquals(
                lines(
                        "AniDB reported a temporary ban (flooding). Stopped after 1/3 identifications.",
                        "No MyList changes started. Completed identifications are cached.",
                        "1 file was not tried.",
                        "AniDB gives no expiry; bans last from 15 minutes to several hours.",
                        "Pause scheduled runs and wait before running the same command again."),
                stopped.getMessage());
        verify(client, never()).addToMylist(any(Job.class), any(), any());
    }

    @Test
    void anInterruptedHashIsDistinguishedFromFilesThatWereNeverStarted() throws Exception {
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"));
        CliCancellation cancellation = cancellation("webaom hash a.mkv b.mkv");
        CliApplication application = application(identifiedClient());
        application.setCancellation(cancellation);
        PrintWriter terminal = CliApplicationRenameCharacterizationTest.onStderr("hashing 0%", cancellation::signal);
        CliProgress progress = new CliProgress(terminal, true, () -> 100, System::currentTimeMillis);
        CliOutput output = new CliOutput(
                new PrintWriter(out, true), terminal, CliOutput.Format.JSON, false, false, CliStyle.plain(), progress);
        CliException stopped = assertThrows(
                CliException.class,
                () -> Cli.runFiles(
                        output,
                        CliOutput.ResultView.STANDARD,
                        cancellation,
                        () -> application.hash(files, java.util.EnumSet.of(FileHasher.Algorithm.ED2K), output)));

        assertEquals(130, stopped.exitCode());
        assertEquals("[]", out.toString().strip());
        assertTrue(stopped.getMessage().contains("Stopped while hashing a.mkv."), stopped.getMessage());
        assertTrue(stopped.getMessage().contains("1 file was not tried."), stopped.getMessage());
    }

    @Test
    void aCtrlCAfterTheLastFileKeepsItsResultAndLeavesNoInterruptToCutTheLogoutShort() {
        CliCancellation cancellation = cancellation("webaom hash a.mkv");
        CliOutput output = output(CliOutput.Format.JSON);
        CliFileResult finished = new CliFileResult(Path.of("a.mkv"));
        finished.status = CliFileResult.Status.HASHED;

        CliException stop = assertThrows(
                CliException.class,
                () -> Cli.runFiles(output, CliOutput.ResultView.STANDARD, cancellation, () -> {
                    cancellation.signal();
                    return List.of(finished);
                }));

        assertEquals(130, stop.exitCode());
        assertEquals(
                "[{\"path\":\"a.mkv\",\"status\":\"hashed\"}]", out.toString().strip());
        assertFalse(Thread.currentThread().isInterrupted());
        assertTrue(err.toString().contains("Stopping…"), err.toString());
    }

    private CliCancellation cancellation(String rerun) {
        return new CliCancellation(Thread.currentThread(), rerun, CliCancellation.NO_SIGNALS);
    }

    private static String lines(String... lines) {
        return String.join(System.lineSeparator(), lines);
    }

    @AfterEach
    void clearInterrupt() {
        Thread.interrupted();
    }

    private static List<Long> lineCounts(List<String> snapshots) {
        return snapshots.stream().map(snapshot -> snapshot.lines().count()).toList();
    }

    private CliOutput output(CliOutput.Format format) {
        return new CliOutput(new PrintWriter(out, true), new PrintWriter(err, true), format, false, false);
    }

    private Path mediaFile(String name) throws Exception {
        return Files.writeString(temporaryDirectory.resolve(name), "video content " + name);
    }

    private CliApplication application(AniDBFileClient client) {
        Options options = new Options(temporaryDirectory.resolve("config"));
        CliApplication application = new CliApplication(options, new Rules(), Set.of("mkv"), settings -> client);
        application.setSessionLockPath(temporaryDirectory.resolve("anidb.lock"));
        return application;
    }

    /** A mock client whose identify flow produces a complete IDENTIFIED result. */
    private AniDBFileClient identifiedClient() throws Exception {
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenReturn(true);
        when(client.encrypt()).thenReturn(25);
        when(client.login()).thenReturn(true);
        when(client.lookupFile(anyInt(), anyString()))
                .thenReturn(new AniDBFileClient.FileLookup(fileFields(), false, null));
        when(client.lookupFile(anyLong(), any(), anyString()))
                .thenReturn(new AniDBFileClient.FileLookup(fileFields(), false, null));
        var ids = new HashMap<String, Integer>();
        when(AppContext.cache.parseFileWithPersistence(any(), any(Job.class))).thenAnswer(invocation -> {
            Job job = invocation.getArgument(1);
            int fileId = ids.computeIfAbsent(job.ed2kHash, ignored -> 4242 + ids.size());
            AniDBFile anidbFile = new AniDBFile(fileId);
            anidbFile.setFileId(fileId);
            anidbFile.setAnime(new Anime(10));
            anidbFile.setEpisode(new Episode(20));
            Group group = new Group(30);
            group.shortName = "TestGroup";
            anidbFile.setGroup(group);
            job.anidbFile = anidbFile;
            return new Cache.FileParseResult(anidbFile, true);
        });
        when(AppContext.databaseManager.update(anyInt(), any(), anyInt())).thenReturn(true);
        return client;
    }

    private static String[] fileFields() {
        String[] fields = new String[40];
        fields[0] = "4242";
        fields[1] = "10";
        fields[2] = "20";
        fields[3] = "30";
        return fields;
    }
}
