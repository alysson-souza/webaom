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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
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
import epox.webaom.db.DatabaseManager;
import epox.webaom.net.AniDBException;
import epox.webaom.net.AniDBFileClient;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliApplicationIdentifyFailureCharacterizationTest {
    @TempDir
    Path tempDirectory;

    private JobList previousJobs;
    private JobCounter previousJobCounter;
    private DatabaseManager previousDatabaseManager;
    private Cache previousCache;
    private String previousUsername;
    private String previousPassword;
    private JobList jobs;
    private DatabaseManager databaseManager;

    @BeforeEach
    void setUp() {
        previousJobs = AppContext.jobs;
        previousJobCounter = AppContext.jobCounter;
        previousDatabaseManager = AppContext.databaseManager;
        previousCache = AppContext.cache;
        previousUsername = AppContext.userPass.username;
        previousPassword = AppContext.userPass.password;
        jobs = mock(JobList.class);
        databaseManager = mock(DatabaseManager.class);
        AppContext.jobs = jobs;
        AppContext.jobCounter = new JobCounter();
        AppContext.databaseManager = databaseManager;
        AppContext.cache = mock(Cache.class);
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
    void duplicateQueueEntryBecomesAPerFileFailure() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("duplicate.mkv"), "video");
        when(jobs.add(source.toFile())).thenReturn(null);

        CliFileResult result = application(mock(AniDBFileClient.class))
                .identify(List.of(source), silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.FAILED, result.status);
        assertEquals("File is already queued.", result.message);
    }

    @Test
    void emptyFileBecomesAPerFileFailureBeforeNetworkAccess() throws Exception {
        Path source = Files.createFile(tempDirectory.resolve("empty.mkv"));
        when(jobs.add(source.toFile())).thenReturn(new Job(source.toFile(), Job.FINISHED));

        CliFileResult result = application(mock(AniDBFileClient.class))
                .identify(List.of(source), silentOutput(), CliApplication.Refresh.FULL)
                .getFirst();

        assertEquals(CliFileResult.Status.FAILED, result.status);
        assertEquals("File size is less than 1 byte.", result.message);
    }

    @Test
    void protocolFailureAbortsTheWholeIdentificationBatch() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("timeout.mkv"), "video");
        Job job = new Job(source.toFile(), Job.FINISHED);
        job.fileSize = Files.size(source);
        job.fileModifiedTime = Files.getLastModifiedTime(source).toMillis();
        job.ed2kHash = "cached-hash";
        when(jobs.add(source.toFile())).thenReturn(job);
        AniDBFileClient client = connectedClient();
        when(client.lookupFile(eq(job.fileSize), eq("cached-hash"), anyString()))
                .thenThrow(new AniDBException(AniDBException.ANIDB_UNREACHABLE, "timed out"));

        CliException failure = assertThrows(CliException.class, () -> application(client)
                .identify(List.of(source), silentOutput(), CliApplication.Refresh.REMOTE));

        assertEquals(3, failure.exitCode());
        assertTrue(
                failure.getMessage().startsWith("timed out. Stopped after 0/1 identifications."), failure.getMessage());
        assertTrue(failure.getMessage().endsWith("Running the same command again later is safe."));
    }

    @Test
    void banDuringIdentificationStopsTheBatchWithTheBanCode() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("banned.mkv"), "video");
        Job job = new Job(source.toFile(), Job.FINISHED);
        job.fileSize = Files.size(source);
        job.fileModifiedTime = Files.getLastModifiedTime(source).toMillis();
        job.ed2kHash = "cached-hash";
        when(jobs.add(source.toFile())).thenReturn(job);
        AniDBFileClient client = connectedClient();
        when(client.lookupFile(eq(job.fileSize), eq("cached-hash"), anyString()))
                .thenThrow(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));

        CliException failure = assertThrows(CliException.class, () -> application(client)
                .identify(List.of(source), silentOutput(), CliApplication.Refresh.REMOTE));

        assertEquals(5, failure.exitCode());
        assertTrue(failure.getMessage().contains("AniDB reported a temporary ban"));
    }

    @Test
    void missingRemoteFileClearsTheStaleIdentificationAndReportsPersistenceFailure() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("unknown.mkv"), "video");
        Job job = new Job(source.toFile(), Job.FINISHED);
        job.fileSize = Files.size(source);
        job.fileModifiedTime = Files.getLastModifiedTime(source).toMillis();
        job.ed2kHash = "cached-hash";
        job.mylistId = 77;
        AniDBFile cachedFile = new AniDBFile(55);
        cachedFile.setFileId(55);
        job.anidbFile = cachedFile;
        when(jobs.add(source.toFile())).thenReturn(job);
        when(databaseManager.update(0, job, DatabaseManager.INDEX_JOB)).thenReturn(false);
        AniDBFileClient client = connectedClient();
        when(client.lookupFile(55, source.getFileName().toString()))
                .thenReturn(new AniDBFileClient.FileLookup(null, true, "No such file"));

        CliFileResult result = application(client)
                .identify(List.of(source), silentOutput(), CliApplication.Refresh.REMOTE)
                .getFirst();

        assertEquals(CliFileResult.Status.UNKNOWN, result.status);
        assertTrue(result.persistenceFailed);
        assertTrue(result.message.startsWith("No such file"));
        assertTrue(result.message.contains("not saved locally"));
        verify(client).lookupFile(55, source.getFileName().toString());
        // The stored row is written without the old file and MyList ids, so no later run reuses them.
        assertNull(job.anidbFile);
        assertEquals(0, job.mylistId);
        assertTrue(job.check(Job.UNKNOWN));
        verify(databaseManager).update(0, job, DatabaseManager.INDEX_JOB);
    }

    @Test
    void aStoredUnknownFileIsNotACacheHitAndIsLookedUpByHash() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("stale-unknown.mkv"), "video");
        Job job = new Job(source.toFile(), Job.UNKNOWN);
        job.fileSize = Files.size(source);
        job.fileModifiedTime = Files.getLastModifiedTime(source).toMillis();
        job.ed2kHash = "cached-hash";
        AniDBFile staleFile = new AniDBFile(55);
        staleFile.setFileId(55);
        staleFile.setAnime(new Anime(1));
        staleFile.setEpisode(new Episode(2));
        job.anidbFile = staleFile;
        when(jobs.add(source.toFile())).thenReturn(job);
        AniDBFileClient client = connectedClient();
        when(client.lookupFile(eq(job.fileSize), eq("cached-hash"), anyString()))
                .thenReturn(new AniDBFileClient.FileLookup(null, true, "No such file"));

        CliFileResult result =
                application(client).identify(List.of(source), silentOutput()).getFirst();

        assertEquals(CliFileResult.Status.UNKNOWN, result.status);
        verify(client).lookupFile(eq(job.fileSize), eq("cached-hash"), anyString());
        verify(client, never()).lookupFile(anyInt(), anyString());
    }

    @Test
    void serverErrorFailsTheLookupAndKeepsThePreviousIdentification() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("server-error.mkv"), "video");
        Job job = cachedIdentifiedJob(source);
        AniDBFile cachedFile = job.anidbFile;
        AniDBFileClient client = connectedClient();
        when(client.lookupFile(55, source.getFileName().toString()))
                .thenReturn(new AniDBFileClient.FileLookup(null, false, "Internal server error on server-error.mkv."));

        CliFileResult result = application(client)
                .identify(List.of(source), silentOutput(), CliApplication.Refresh.REMOTE)
                .getFirst();

        assertEquals(CliFileResult.Status.FAILED, result.status);
        assertTrue(result.message.contains("Internal server error"));
        assertSame(cachedFile, job.anidbFile);
        assertTrue(job.check(Job.FINISHED));
        verify(databaseManager, never()).update(anyInt(), any(), anyInt());
    }

    @Test
    void unreadableMetadataFailsTheLookupAndKeepsThePreviousIdentification() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("garbled.mkv"), "video");
        Job job = cachedIdentifiedJob(source);
        AniDBFile cachedFile = job.anidbFile;
        AniDBFileClient client = connectedClient();
        String[] garbled = {"55", "too", "short"};
        when(client.lookupFile(55, source.getFileName().toString()))
                .thenReturn(new AniDBFileClient.FileLookup(garbled, false, null));
        when(AppContext.cache.parseFileWithPersistence(garbled, job))
                .thenReturn(new Cache.FileParseResult(null, false));

        CliFileResult result = application(client)
                .identify(List.of(source), silentOutput(), CliApplication.Refresh.REMOTE)
                .getFirst();

        assertEquals(CliFileResult.Status.FAILED, result.status);
        assertTrue(result.message.contains("could not be read"));
        assertSame(cachedFile, job.anidbFile);
        verify(databaseManager, never()).update(anyInt(), any(), anyInt());
    }

    @Test
    void missingLoginIsReportedBeforeAnyFileIsHashed() throws Exception {
        AppContext.userPass.username = null;
        AppContext.userPass.password = null;
        Path cached = Files.writeString(tempDirectory.resolve("cached.mkv"), "video");
        Job cachedJob = completeCachedJob(cached);
        Path fresh = Files.writeString(tempDirectory.resolve("fresh.mkv"), "new video");
        Job freshJob = new Job(fresh.toFile(), Job.HASHWAIT);
        when(jobs.add(fresh.toFile())).thenReturn(freshJob);
        AniDBFileClient client = connectedClient();

        CliException failure = assertThrows(
                CliException.class, () -> application(client).identify(List.of(cached, fresh), silentOutput()));

        assertEquals(4, failure.exitCode());
        assertTrue(failure.getMessage().startsWith("AniDB login required to identify these files. Run `"));
        assertTrue(
                failure.getMessage()
                        .endsWith(LaunchedCommand.withArguments(List.of(
                                        "login",
                                        "--config",
                                        tempDirectory.resolve("config").toString()))
                                + "`, then repeat this command."),
                failure.getMessage());
        assertNull(freshJob.ed2kHash);
        assertEquals("cached-hash", cachedJob.ed2kHash);
        verify(client, never()).connect();
    }

    @Test
    void refreshNeedsALoginEvenWhenEveryFileIsCached() throws Exception {
        AppContext.userPass.username = null;
        AppContext.userPass.password = null;
        Path cached = Files.writeString(tempDirectory.resolve("cached.mkv"), "video");
        completeCachedJob(cached);

        CliException failure = assertThrows(CliException.class, () -> application(connectedClient())
                .identify(List.of(cached), silentOutput(), CliApplication.Refresh.FULL));

        assertEquals(4, failure.exitCode());
        assertTrue(failure.getMessage().startsWith("AniDB login required"));
    }

    @Test
    void cacheHitsNeedNoLogin() throws Exception {
        AppContext.userPass.username = null;
        AppContext.userPass.password = null;
        Path cached = Files.writeString(tempDirectory.resolve("cached.mkv"), "video");
        completeCachedJob(cached);
        AniDBFileClient client = connectedClient();

        CliFileResult result =
                application(client).identify(List.of(cached), silentOutput()).getFirst();

        assertEquals(CliFileResult.Status.IDENTIFIED, result.status);
        verify(client, never()).connect();
    }

    @Test
    void aJobStoredWithoutAModificationTimeIsRehashedOnceAndKeptWhenTheContentMatches() throws Exception {
        AppContext.userPass.username = null;
        AppContext.userPass.password = null;
        Path source = Files.writeString(tempDirectory.resolve("legacy.mkv"), "video");
        Job job = completeCachedJob(source);
        job.ed2kHash = ed2k(source);
        job.fileModifiedTime = 0; // stored before the database kept modification times
        when(databaseManager.update(0, job, DatabaseManager.INDEX_JOB)).thenReturn(true);
        AniDBFileClient client = connectedClient();

        CliFileResult result =
                application(client).identify(List.of(source), silentOutput()).getFirst();

        assertEquals(CliFileResult.Status.IDENTIFIED, result.status, result.message);
        assertEquals(55, job.anidbFile.getFileId());
        assertEquals(Files.getLastModifiedTime(source).toMillis(), job.fileModifiedTime);
        verify(databaseManager).update(0, job, DatabaseManager.INDEX_JOB);
        verify(client, never()).connect();
    }

    @Test
    void aSameSizeReplacementIsLookedUpByItsNewHashNotTheCachedFileId() throws Exception {
        Path source = Files.writeString(tempDirectory.resolve("current.mkv"), "episode B");
        Job job = completeCachedJob(source);
        job.mylistId = 77;
        job.fileModifiedTime -= 60_000; // the time stored for episode A, which used to be at this path
        AniDBFileClient client = connectedClient();
        when(client.lookupFile(eq(job.fileSize), eq(ed2k(source)), anyString()))
                .thenReturn(new AniDBFileClient.FileLookup(null, true, "No such file"));

        CliFileResult result =
                application(client).identify(List.of(source), silentOutput()).getFirst();

        assertEquals(CliFileResult.Status.UNKNOWN, result.status, result.message);
        assertEquals(ed2k(source), job.ed2kHash);
        assertNull(job.anidbFile);
        assertEquals(0, job.mylistId);
        verify(client, never()).lookupFile(anyInt(), anyString());
    }

    private static String ed2k(Path source) throws Exception {
        return new FileHasher()
                .hash(source, java.util.EnumSet.of(FileHasher.Algorithm.ED2K))
                .get(FileHasher.Algorithm.ED2K);
    }

    private Job completeCachedJob(Path source) throws Exception {
        Job job = cachedIdentifiedJob(source);
        job.anidbFile.setAnime(new Anime(1));
        job.anidbFile.setEpisode(new Episode(2));
        return job;
    }

    private Job cachedIdentifiedJob(Path source) throws Exception {
        Job job = new Job(source.toFile(), Job.FINISHED);
        job.fileSize = Files.size(source);
        job.fileModifiedTime = Files.getLastModifiedTime(source).toMillis();
        job.ed2kHash = "cached-hash";
        AniDBFile cachedFile = new AniDBFile(55);
        cachedFile.setFileId(55);
        job.anidbFile = cachedFile;
        when(jobs.add(source.toFile())).thenReturn(job);
        return job;
    }

    private CliApplication application(AniDBFileClient client) {
        return new CliApplication(
                new Options(tempDirectory.resolve("config")), new Rules(), Set.of("mkv"), settings -> client);
    }

    private static AniDBFileClient connectedClient() throws Exception {
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenReturn(true);
        when(client.encrypt()).thenReturn(20);
        when(client.login()).thenReturn(true);
        return client;
    }

    private static CliOutput silentOutput() {
        PrintWriter discard = new PrintWriter(OutputStream.nullOutputStream());
        return new CliOutput(discard, discard, CliOutput.Format.TABLE, true, false);
    }
}
