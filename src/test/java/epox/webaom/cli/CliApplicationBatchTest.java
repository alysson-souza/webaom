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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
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

        assertEquals(CliFileResult.Status.SKIPPED, result.status);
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
        assertTrue(!out.toString().contains("\r"), out.toString());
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
        when(AppContext.cache.parseFileWithPersistence(any(), any(Job.class))).thenAnswer(invocation -> {
            Job job = invocation.getArgument(1);
            AniDBFile anidbFile = new AniDBFile(4242);
            anidbFile.setFileId(4242);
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
