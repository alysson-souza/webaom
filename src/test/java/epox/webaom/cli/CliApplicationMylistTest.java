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
import static org.mockito.ArgumentMatchers.eq;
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
import epox.webaom.net.AniDBFileClient.MylistRemoveOutcome;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class CliApplicationMylistTest {
    @TempDir
    Path temporaryDirectory;

    private JobList previousJobs;
    private JobCounter previousJobCounter;
    private DatabaseManager previousDatabaseManager;
    private Cache previousCache;
    private String previousUsername;
    private String previousPassword;
    private String previousApiKey;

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
    void addReportsCreatedWhenAniDBCreatesANewEntry() throws Exception {
        AniDBFileClient client = identifiedClient();
        when(client.addToMylist(any(Job.class), any(), any())).thenReturn(outcome(98765, Result.CREATED));
        CliApplication application = application(client);

        List<CliFileResult> results = application.mylist(
                List.of(mediaFile()),
                CliApplication.MylistAction.ADD,
                CliApplication.MylistOverrides.none(),
                silentOutput());

        assertEquals(1, results.size());
        assertEquals(CliFileResult.Status.MYLIST_ADDED, results.getFirst().status);
        assertEquals(98765, results.getFirst().job.mylistId);
    }

    @Test
    void addKeepsAnExistingEntryWhenNoFieldFlagIsGiven() throws Exception {
        AniDBFileClient client = identifiedClient();
        when(client.addToMylist(any(Job.class), any(), any())).thenReturn(outcome(55555, Result.KEPT));

        CliFileResult result = application(client)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.ADD,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        ArgumentCaptor<AniDBFileClient.MylistEdit> edit = ArgumentCaptor.forClass(AniDBFileClient.MylistEdit.class);
        verify(client).addToMylist(any(Job.class), any(), edit.capture());
        assertTrue(edit.getValue().isEmpty());
        assertEquals(CliFileResult.Status.MYLIST_PRESENT, result.status);
        assertEquals("already listed (kept)", result.message);
        assertFalse(result.failed());
        assertEquals(55555, result.job.mylistId);
    }

    @Test
    void addReportsUpdatedWhenAniDBEditsAnExistingEntry() throws Exception {
        AniDBFileClient client = identifiedClient();
        when(client.addToMylist(any(Job.class), any(), any())).thenReturn(outcome(55555, Result.EDITED));
        CliApplication application = application(client);

        List<CliFileResult> results = application.mylist(
                List.of(mediaFile()),
                CliApplication.MylistAction.ADD,
                new CliApplication.MylistOverrides(null, null, null, "NAS", null),
                silentOutput());

        assertEquals(1, results.size());
        assertEquals(CliFileResult.Status.MYLIST_ADDED, results.getFirst().status);
        assertTrue(results.getFirst().message.contains("entry updated"));
    }

    @Test
    void addReportsFailedWhenAniDBRejectsTheEdit() throws Exception {
        AniDBFileClient client = identifiedClient();
        when(client.addToMylist(any(Job.class), any(), any())).thenReturn(outcome(55555, Result.EDIT_REJECTED));
        when(client.getLastError()).thenReturn("Entry is locked");
        CliApplication application = application(client);

        List<CliFileResult> results = application.mylist(
                List.of(mediaFile()),
                CliApplication.MylistAction.ADD,
                new CliApplication.MylistOverrides(true, null, null, null, null),
                silentOutput());

        assertEquals(1, results.size());
        assertEquals(CliFileResult.Status.FAILED, results.getFirst().status);
        assertTrue(results.getFirst().message.contains("Entry is locked"));
    }

    @Test
    void statusReportsStoredMylistPresenceWithoutContactingAniDB() throws Exception {
        AniDBFileClient client = mock(AniDBFileClient.class);
        storedIdentification(321);

        CliFileResult result = application(client)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.STATUS,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.MYLIST_PRESENT, result.status);
        assertEquals(321, result.job.mylistId);
        verify(client, never()).connect();
    }

    @Test
    void statusOfAFileWebAOMHasNeverSeenIsNotCachedAndNeedsNoLogin() throws Exception {
        AppContext.userPass.username = null;
        AppContext.userPass.password = null;
        when(AppContext.databaseManager.getJob(any(Job.class), eq(false))).thenReturn(-1);
        AniDBFileClient client = mock(AniDBFileClient.class);

        CliFileResult result = application(client)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.STATUS,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.NOT_CACHED, result.status);
        assertFalse(result.failed());
        assertTrue(result.hashes.isEmpty());
        verify(client, never()).connect();
    }

    @Test
    void statusOfAFileStoredAsUnknownToAniDBIsUnknown() throws Exception {
        when(AppContext.databaseManager.getJob(any(Job.class), eq(false))).thenAnswer(invocation -> {
            Job job = invocation.getArgument(0);
            job.fileModifiedTime = job.currentFile.lastModified();
            job.ed2kHash = "stored-ed2k";
            return Job.UNKNOWN;
        });
        AniDBFileClient client = mock(AniDBFileClient.class);

        CliFileResult result = application(client)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.STATUS,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.UNKNOWN, result.status);
        verify(client, never()).connect();
    }

    @Test
    void mylistWritesAskForALoginBeforeTouchingAnyFile() throws Exception {
        AppContext.userPass.username = null;
        AppContext.userPass.password = null;
        storedIdentification(321);
        AniDBFileClient client = mock(AniDBFileClient.class);

        CliException failure = assertThrows(CliException.class, () -> application(client)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.REMOVE,
                        CliApplication.MylistOverrides.none(),
                        silentOutput()));

        assertEquals(4, failure.exitCode());
        assertTrue(failure.getMessage().startsWith("AniDB login required to update MyList for these files."));
        verify(client, never()).connect();
    }

    @Test
    void statusAndRemoveReportAnAbsentMylistEntry() throws Exception {
        storedIdentification(0);
        CliFileResult status = application(mock(AniDBFileClient.class))
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.STATUS,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();
        assertEquals(CliFileResult.Status.MYLIST_ABSENT, status.status);

        AppContext.jobs = new JobList();
        AppContext.databaseManager = mock(DatabaseManager.class);
        AniDBFileClient removeClient = identifiedClient();
        CliFileResult remove = application(removeClient)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.REMOVE,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();
        assertEquals(CliFileResult.Status.MYLIST_ABSENT, remove.status);
        assertEquals("File is not in MyList.", remove.message);
    }

    @Test
    void whenAnEntryWasRemovedExternallyReportItAbsentAndClearCachedMembership() throws Exception {
        AniDBFileClient client = identifiedClient(654);
        when(client.removeMylistEntry(654, "episode.mkv")).thenReturn(MylistRemoveOutcome.ABSENT);

        CliFileResult result = application(client)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.REMOVE,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.MYLIST_ABSENT, result.status);
        assertFalse(result.failed());
        assertEquals(0, result.job.mylistId);
        assertTrue(result.message.contains("already absent"), result.message);
    }

    @Test
    void removeClearsAnExistingMylistEntryAndPersistsTheJob() throws Exception {
        AniDBFileClient client = identifiedClient(654);
        when(client.removeMylistEntry(654, "episode.mkv")).thenReturn(MylistRemoveOutcome.REMOVED);

        CliFileResult result = application(client)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.REMOVE,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.MYLIST_REMOVED, result.status);
        assertEquals(0, result.job.mylistId);
        verify(client).removeMylistEntry(654, "episode.mkv");
    }

    @Test
    void addingAFileAndItsSymlinkAppliesFieldChangesOnlyOnce() throws Exception {
        Path file = mediaFile();
        Path link = CliApplicationRenameCharacterizationTest.createSymbolicLinkOrSkip(
                temporaryDirectory.resolve("link.mkv"), file.getFileName());
        AniDBFileClient client = identifiedClient(654);
        when(client.addToMylist(any(), any(), any())).thenReturn(outcome(654, Result.EDITED));

        List<CliFileResult> results = application(client)
                .mylist(
                        List.of(file, link),
                        CliApplication.MylistAction.ADD,
                        new CliApplication.MylistOverrides(null, null, null, "NAS", null),
                        silentOutput());

        verify(client).addToMylist(any(), any(), any());
        assertEquals(
                List.of(file, link),
                results.stream().map(result -> result.source).toList());
        assertEquals(CliFileResult.Status.MYLIST_ADDED, results.getFirst().status);
        assertEquals(CliFileResult.Status.MYLIST_PRESENT, results.getLast().status);
        assertTrue(results.stream().allMatch(result -> result.job.mylistId == 654 && !result.failed()));
    }

    @Test
    void removingAFileAndItsSymlinkDeletesOneEntryAndReportsBothPaths() throws Exception {
        Path file = mediaFile();
        Path link = CliApplicationRenameCharacterizationTest.createSymbolicLinkOrSkip(
                temporaryDirectory.resolve("link.mkv"), file.getFileName());
        AniDBFileClient client = identifiedClient(654);
        when(client.removeMylistEntry(eq(654), anyString())).thenReturn(MylistRemoveOutcome.REMOVED);

        List<CliFileResult> results = application(client)
                .mylist(
                        List.of(file, link),
                        CliApplication.MylistAction.REMOVE,
                        CliApplication.MylistOverrides.none(),
                        silentOutput());

        verify(client).removeMylistEntry(eq(654), anyString());
        assertEquals(
                List.of(file, link),
                results.stream().map(result -> result.source).toList());
        assertEquals(CliFileResult.Status.MYLIST_REMOVED, results.getFirst().status);
        assertEquals(CliFileResult.Status.MYLIST_ABSENT, results.getLast().status);
        assertTrue(results.stream().allMatch(result -> result.job.mylistId == 0 && !result.failed()));
    }

    @Test
    void removeHashesTheFileAndRemovesTheEntryAniDBHasForThatHash() throws Exception {
        // The cached identification still looks current, but a same-size replacement can keep the old time;
        // removing the wrong entry can't be undone, so remove never trusts the cached file id.
        Path file = mediaFile();
        storedIdentification(321);
        AniDBFileClient client = identifiedClient(654);
        when(client.removeMylistEntry(654, "episode.mkv")).thenReturn(MylistRemoveOutcome.REMOVED);

        CliFileResult result = application(client)
                .mylist(
                        List.of(file),
                        CliApplication.MylistAction.REMOVE,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.MYLIST_REMOVED, result.status);
        assertEquals(ed2k(file), result.job.ed2kHash);
        verify(client).lookupFile(eq(Files.size(file)), eq(ed2k(file)), anyString());
        verify(client, never()).lookupFile(anyInt(), anyString());
        verify(client).removeMylistEntry(654, "episode.mkv");
        verify(client, never()).removeMylistEntry(eq(321), anyString());
    }

    @Test
    void addRehashesAJobStoredWithoutAModificationTimeAndLooksItUpByTheNewHash() throws Exception {
        Path file = mediaFile();
        storedIdentification(321, false);
        AniDBFileClient client = identifiedClient();
        when(client.addToMylist(any(Job.class), any(), any())).thenReturn(outcome(98765, Result.CREATED));

        CliFileResult result = application(client)
                .mylist(
                        List.of(file),
                        CliApplication.MylistAction.ADD,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.MYLIST_ADDED, result.status);
        assertEquals(ed2k(file), result.job.ed2kHash);
        assertEquals(file.toFile().lastModified(), result.job.fileModifiedTime);
        verify(client).lookupFile(eq(Files.size(file)), eq(ed2k(file)), anyString());
        verify(client, never()).lookupFile(anyInt(), anyString());
    }

    @Test
    void failedRemoveUsesTheCurrentConnectionError() throws Exception {
        AniDBFileClient client = identifiedClient(654);
        when(client.removeMylistEntry(654, "episode.mkv")).thenReturn(MylistRemoveOutcome.FAILED);
        when(client.getLastError()).thenReturn("Removal rejected");

        CliFileResult result = application(client)
                .mylist(
                        List.of(mediaFile()),
                        CliApplication.MylistAction.REMOVE,
                        CliApplication.MylistOverrides.none(),
                        silentOutput())
                .getFirst();

        assertEquals(CliFileResult.Status.FAILED, result.status);
        assertEquals("Removal rejected", result.message);
    }

    @Test
    void fieldFlagsFillTheNewEntryAndAreTheOnlyFieldsEditedOnAnExistingOne() throws Exception {
        AniDBFileClient client = identifiedClient();
        when(client.addToMylist(any(Job.class), any(), any())).thenReturn(outcome(123, Result.CREATED));
        CliApplication.MylistOverrides overrides =
                new CliApplication.MylistOverrides(true, 4, "BluRay", "Shelf", "Loaned");

        CliFileResult result = application(client)
                .mylist(List.of(mediaFile()), CliApplication.MylistAction.ADD, overrides, silentOutput())
                .getFirst();

        ArgumentCaptor<epox.webaom.data.Mylist> captured = ArgumentCaptor.forClass(epox.webaom.data.Mylist.class);
        ArgumentCaptor<AniDBFileClient.MylistEdit> edit = ArgumentCaptor.forClass(AniDBFileClient.MylistEdit.class);
        verify(client).addToMylist(any(Job.class), captured.capture(), edit.capture());
        epox.webaom.data.Mylist mylist = captured.getValue();
        assertEquals(CliFileResult.Status.MYLIST_ADDED, result.status);
        assertEquals(4, mylist.state);
        assertEquals(1, mylist.viewed);
        assertEquals("Shelf", mylist.storage);
        assertEquals("BluRay", mylist.source);
        assertEquals("Loaned", mylist.other);
        assertEquals(new AniDBFileClient.MylistEdit(4, true, "BluRay", "Shelf", "Loaned"), edit.getValue());
    }

    @Test
    void banDuringMylistWritesStopsTheBatchAndKeepsCompletedOutcomes() throws Exception {
        AniDBFileClient client = identifiedClient();
        when(client.addToMylist(any(Job.class), any(), any()))
                .thenReturn(outcome(1, Result.CREATED))
                .thenThrow(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"), mediaFile("c.mkv"), mediaFile("d.mkv"));

        CliException stopped = assertThrows(CliException.class, () -> application(client)
                .mylist(files, CliApplication.MylistAction.ADD, CliApplication.MylistOverrides.none(), silentOutput()));

        assertEquals(5, stopped.exitCode());
        assertTrue(stopped.getMessage().contains("2 files were not tried."));
        // During the apply phase the counts are the real step totals.
        assertTrue(
                stopped.getMessage().contains("Stopped after 2/4 files: 1 added to MyList, 1 failed."),
                stopped.getMessage());
        verify(client, times(2)).addToMylist(any(Job.class), any(), any());
        List<CliFileResult> completed = stopped.completedResults();
        assertEquals(2, completed.size());
        assertEquals(CliFileResult.Status.MYLIST_ADDED, completed.get(0).status);
        assertEquals(CliFileResult.Status.FAILED, completed.get(1).status);
    }

    @Test
    void illegalInputDuringMylistWritesStopsTheBatchAsNeedingTheUser() throws Exception {
        AniDBFileClient client = identifiedClient();
        when(client.addToMylist(any(Job.class), any(), any()))
                .thenThrow(new AniDBException(AniDBException.ILLEGAL_INPUT, "Illegal Input or Access Denied"));
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"));

        CliException stopped = assertThrows(CliException.class, () -> application(client)
                .mylist(files, CliApplication.MylistAction.ADD, CliApplication.MylistOverrides.none(), silentOutput()));

        // Reply 505: sending the same request again later gets the same answer.
        assertEquals(4, stopped.exitCode());
        assertTrue(stopped.getMessage().contains("illegal input or access denied"), stopped.getMessage());
        assertFalse(stopped.getMessage().contains("again later is safe"), stopped.getMessage());
        verify(client, times(1)).addToMylist(any(Job.class), any(), any());
    }

    @Test
    void timeoutDuringMylistRemoveStopsTheBatchAsUnavailable() throws Exception {
        AniDBFileClient client = identifiedClient(654);
        when(client.removeMylistEntry(anyInt(), anyString()))
                .thenThrow(new AniDBException(AniDBException.ANIDB_UNREACHABLE, "timed out"));
        List<Path> files = List.of(mediaFile("a.mkv"), mediaFile("b.mkv"));

        CliException stopped = assertThrows(CliException.class, () -> application(client)
                .mylist(
                        files,
                        CliApplication.MylistAction.REMOVE,
                        CliApplication.MylistOverrides.none(),
                        silentOutput()));

        assertEquals(3, stopped.exitCode());
        assertTrue(stopped.getMessage().contains("1 file was not tried."));
        verify(client, times(1)).removeMylistEntry(anyInt(), anyString());
        CliFileResult inFlight = stopped.completedResults().getFirst();
        assertEquals(CliFileResult.Status.FAILED, inFlight.status);
        assertTrue(inFlight.message.contains("may or may not have been applied"));
    }

    private static String ed2k(Path file) throws Exception {
        return new FileHasher()
                .hash(file, java.util.EnumSet.of(FileHasher.Algorithm.ED2K))
                .get(FileHasher.Algorithm.ED2K);
    }

    private static AniDBFileClient.MylistAddOutcome outcome(int listEntryId, Result result) {
        return new AniDBFileClient.MylistAddOutcome(listEntryId, result);
    }

    private Path mediaFile(String name) throws Exception {
        return Files.writeString(temporaryDirectory.resolve(name), "video content " + name);
    }

    private static CliOutput silentOutput() {
        PrintWriter discard = new PrintWriter(java.io.OutputStream.nullOutputStream());
        return new CliOutput(discard, discard, CliOutput.Format.TABLE, true, false);
    }

    private Path mediaFile() throws Exception {
        return Files.writeString(temporaryDirectory.resolve("episode.mkv"), "video content");
    }

    private CliApplication application(AniDBFileClient client) {
        Options options = new Options(temporaryDirectory.resolve("config"));
        return new CliApplication(options, new Rules(), Set.of("mkv"), settings -> client);
    }

    /** A mock client whose identify flow produces a complete IDENTIFIED result. */
    private AniDBFileClient identifiedClient() throws Exception {
        return identifiedClient(0);
    }

    private AniDBFileClient identifiedClient(int mylistEntryId) throws Exception {
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenReturn(true);
        when(client.encrypt()).thenReturn(25);
        when(client.login()).thenReturn(true);
        when(client.lookupFile(anyInt(), anyString()))
                .thenReturn(new AniDBFileClient.FileLookup(fileFields(), false, null));
        when(client.lookupFile(anyLong(), any(), anyString()))
                .thenReturn(new AniDBFileClient.FileLookup(fileFields(), false, null));

        var ids = new HashMap<String, Integer>();
        Anime anime = new Anime(10);
        anime.romajiTitle = "Test Anime";
        Episode episode = new Episode(20);
        episode.num = "1";
        Group group = new Group(30);
        group.shortName = "TestGroup";
        when(AppContext.cache.parseFileWithPersistence(any(), any(Job.class))).thenAnswer(invocation -> {
            Job job = invocation.getArgument(1);
            int fileId = ids.computeIfAbsent(job.ed2kHash, ignored -> 4242 + ids.size());
            AniDBFile anidbFile = new AniDBFile(fileId);
            anidbFile.setFileId(fileId);
            anidbFile.setMylistEntryId(mylistEntryId);
            job.anidbFile = anidbFile;
            job.anidbFile.setAnime(anime);
            job.anidbFile.setEpisode(episode);
            job.anidbFile.setGroup(group);
            return new Cache.FileParseResult(anidbFile, true);
        });
        when(AppContext.databaseManager.update(anyInt(), any(), anyInt())).thenReturn(true);
        return client;
    }

    /** Makes the database return a complete stored identification for any file the job list loads. */
    private static void storedIdentification(int mylistEntryId) {
        storedIdentification(mylistEntryId, true);
    }

    /**
     * Like {@link #storedIdentification(int)}; {@code withModifiedTime} false stands for a job stored before the
     * database kept modification times.
     */
    private static void storedIdentification(int mylistEntryId, boolean withModifiedTime) {
        when(AppContext.databaseManager.getJob(any(Job.class), eq(false))).thenAnswer(invocation -> {
            Job job = invocation.getArgument(0);
            job.fileModifiedTime = withModifiedTime ? job.currentFile.lastModified() : 0;
            AniDBFile file = new AniDBFile(4242);
            file.setFileId(4242);
            file.setAnime(new Anime(10));
            file.setEpisode(new Episode(20));
            file.setGroup(new Group(30));
            job.anidbFile = file;
            job.mylistId = mylistEntryId;
            job.ed2kHash = "stored-ed2k";
            return Job.FINISHED;
        });
    }

    private static String[] fileFields() {
        // Minimal field array matching the AniDB FILE response format.
        String[] fields = new String[40];
        fields[0] = "4242"; // file id
        fields[1] = "10"; // anime id
        fields[2] = "20"; // episode id
        fields[3] = "30"; // group id
        fields[9] = "1"; // mylist id
        return fields;
    }
}
