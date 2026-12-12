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
 */

package epox.webaom.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import epox.webaom.AppContext;
import epox.webaom.Cache;
import epox.webaom.Job;
import epox.webaom.JobCounter;
import epox.webaom.JobList;
import epox.webaom.data.AniDBFile;
import epox.webaom.data.Anime;
import epox.webaom.data.Episode;
import epox.webaom.data.Group;
import epox.webaom.io.RemoteFileResolver;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SQLiteDatabaseManagerCrudTest {
    @TempDir
    Path tempDir;

    private DatabaseManager previousDatabaseManager;
    private Cache previousCache;
    private JobCounter previousJobCounter;
    private JobList previousJobs;
    private RemoteFileResolver previousRemoteFiles;
    private TestableSQLiteDatabaseManager manager;

    @BeforeEach
    void setUp() {
        previousDatabaseManager = AppContext.databaseManager;
        previousCache = AppContext.cache;
        previousJobCounter = AppContext.jobCounter;
        previousJobs = AppContext.jobs;
        previousRemoteFiles = AppContext.remoteFiles;

        manager = new TestableSQLiteDatabaseManager();
        manager.setUiPromptsAvailable(false);
        AppContext.databaseManager = manager;
        AppContext.cache = new Cache();
        AppContext.jobCounter = new JobCounter();
        AppContext.jobs = new JobList();

        Path database = tempDir.resolve("nested/database/webaom.sqlite");
        assertTrue(manager.initialize("jdbc:sqlite:" + database));
    }

    @AfterEach
    void tearDown() {
        if (manager != null) {
            manager.shutdown();
        }
        AppContext.databaseManager = previousDatabaseManager;
        AppContext.cache = previousCache;
        AppContext.jobCounter = previousJobCounter;
        AppContext.jobs = previousJobs;
        AppContext.remoteFiles = previousRemoteFiles;
    }

    @Test
    void entityInsertUpdateAndGetRoundTripAllSupportedMetadataTypes() {
        Anime anime = anime(10);
        Episode episode = episode(20);
        Group group = group(30);

        assertTrue(manager.update(anime.getId(), anime, DatabaseManager.INDEX_ANIME));
        assertTrue(manager.update(episode.getId(), episode, DatabaseManager.INDEX_EPISODE));
        assertTrue(manager.update(group.getId(), group, DatabaseManager.INDEX_GROUP));

        Anime loadedAnime =
                assertInstanceOf(Anime.class, manager.getGeneric(anime.getId(), DatabaseManager.INDEX_ANIME));
        assertEquals("Romaji", loadedAnime.romajiTitle);
        assertEquals("Kanji", loadedAnime.kanjiTitle);
        assertEquals("English", loadedAnime.englishTitle);
        assertEquals(2024, loadedAnime.year);
        assertEquals(12, loadedAnime.episodeCount);
        assertEquals(8, loadedAnime.latestEpisode);
        assertEquals("TV", loadedAnime.type);
        assertEquals("Comedy", loadedAnime.categories);

        Episode loadedEpisode =
                assertInstanceOf(Episode.class, manager.getGeneric(episode.getId(), DatabaseManager.INDEX_EPISODE));
        assertEquals("1", loadedEpisode.num);
        assertEquals("Episode English", loadedEpisode.eng);
        assertEquals("Episode Romaji", loadedEpisode.rom);
        assertEquals("Episode Kanji", loadedEpisode.kan);

        Group loadedGroup =
                assertInstanceOf(Group.class, manager.getGeneric(group.getId(), DatabaseManager.INDEX_GROUP));
        assertEquals("Group's Name", loadedGroup.name);
        assertEquals("GN", loadedGroup.shortName);

        group.name = "Updated Group";
        assertTrue(manager.update(group.getId(), group, DatabaseManager.INDEX_GROUP));
        Group updated = assertInstanceOf(Group.class, manager.getGeneric(group.getId(), DatabaseManager.INDEX_GROUP));
        assertEquals("Updated Group", updated.name);

        assertNull(manager.getGeneric(999, DatabaseManager.INDEX_ANIME));
        assertNull(manager.getGeneric(999, DatabaseManager.INDEX_FILE));
    }

    @Test
    void directoryIdsAreStableCachedAndHandleQuotedAndNullPaths() {
        int quotedPathId =
                manager.getDirectoryId(tempDir.resolve("Group's Shows").toString());
        assertTrue(quotedPathId > 0);
        assertEquals(
                quotedPathId,
                manager.getDirectoryId(tempDir.resolve("Group's Shows").toString()));

        int otherPathId = manager.getDirectoryId(tempDir.resolve("Other").toString());
        assertTrue(otherPathId > 0);
        assertNotEquals(quotedPathId, otherPathId);

        int nullPathId = manager.getDirectoryId(null);
        assertTrue(nullPathId > 0);
        assertEquals(nullPathId, manager.getDirectoryId(""));
    }

    @Test
    void aFreshExternalSchemaSupportsTheSameJobQueryAsAnUpgradedDatabase() throws Exception {
        String url = "jdbc:sqlite:" + tempDir.resolve("external.sqlite");
        // Execute the shared PostgreSQL/MySQL table definitions with SQLite as the local JDBC backend.
        PostgreSQLDatabaseManager external = new PostgreSQLDatabaseManager() {
            @Override
            protected Connection openConnection() throws SQLException {
                return DriverManager.getConnection(url);
            }

            @Override
            protected Statement createStatement() throws SQLException {
                return connection.createStatement();
            }
        };
        try {
            assertTrue(external.initialize(url), external.getSchemaFailureDetail());
            external.shutdown();
            assertTrue(external.initializeWithoutMigrating(url), external.getSchemaFailureDetail());
            assertEquals(List.of(), external.readListedJobs());
        } finally {
            external.shutdown();
        }
    }

    @Test
    void postgresqlDirectoryLookupHonorsReadOnlyMode() throws Exception {
        String url = "jdbc:sqlite:" + tempDir.resolve("nested/database/webaom.sqlite");
        int known = manager.getDirectoryId("known");
        manager.shutdown();

        // Exercise the PostgreSQL directory lookup against the same schema without a database server.
        PostgreSQLDatabaseManager reader = new PostgreSQLDatabaseManager() {
            @Override
            protected Connection openConnection() throws SQLException {
                return DriverManager.getConnection(url);
            }

            @Override
            protected Statement createStatement() throws SQLException {
                return connection.createStatement();
            }
        };
        assertTrue(reader.initializeWithoutMigrating(url));
        try {
            assertEquals(known, reader.getDirectoryId("known"));
            assertEquals(-1, reader.getDirectoryId("unseen"));
            assertEquals(-1, reader.getDirectoryId("unseen"), "the first lookup inserted an unseen directory");
        } finally {
            reader.shutdown();
        }
    }

    @Test
    void remoteJobReloadsFromANewMountAndKeepsItsUrlWhenOffline() throws Exception {
        Path firstMount = Files.createDirectories(tempDir.resolve("mount-one"));
        File firstFile = Files.writeString(firstMount.resolve("episode #1.mkv"), "media bytes")
                .toFile();
        URI uri = URI.create("smb://nas.example/Anime/episode%20%231.mkv");
        AppContext.remoteFiles = new RemoteFileResolver("Linux", location -> firstMount.toFile());
        assertEquals(firstFile, AppContext.remoteFiles.resolve(uri));
        Job stored = job(firstFile, "remote-hash");
        persistFileDependencies();
        assertTrue(manager.update(0, stored, DatabaseManager.INDEX_JOB));

        AppContext.remoteFiles = new RemoteFileResolver("Linux", location -> {
            throw new AssertionError("Looking up an existing local path must not mount a share");
        });
        Job localLookup = new Job(firstFile, Job.HASHWAIT);
        assertEquals(Job.HASHWAIT, manager.getJob(localLookup, false));
        assertEquals(uri, localLookup.getRemoteUri());

        Path secondMount = Files.createDirectories(tempDir.resolve("mount-two"));
        File secondFile = Files.move(firstFile.toPath(), secondMount.resolve(firstFile.getName()))
                .toFile();
        AppContext.remoteFiles = new RemoteFileResolver("Linux", location -> secondMount.toFile());
        manager.getJobs();
        Job loaded = AppContext.jobs.array()[0];
        assertEquals(secondFile, loaded.getFile());
        assertEquals(uri, loaded.getRemoteUri());
        assertEquals(Job.H_PAUSED, loaded.getHealth());
        assertTrue(manager.update(0, loaded, DatabaseManager.INDEX_JOB));

        AppContext.jobs.clear();
        AppContext.remoteFiles = new RemoteFileResolver("Linux", location -> {
            throw new IOException("Share is unavailable.");
        });
        manager.getJobs();
        Job offline = AppContext.jobs.array()[0];
        assertEquals(uri, offline.getRemoteUri());
        assertEquals(Job.H_MISSING, offline.getHealth());
        assertEquals("Share is unavailable.", offline.errorMessage);
    }

    @Test
    void loadingSavedJobsRequestsAnUnavailableShareOnce() throws Exception {
        Path mount = Files.createDirectories(tempDir.resolve("mount"));
        AppContext.remoteFiles = new RemoteFileResolver("Linux", location -> mount.toFile());
        persistFileDependencies();
        for (String name : List.of("one.mkv", "two.mkv")) {
            File file = AppContext.remoteFiles.resolve(URI.create("smb://nas.example/Anime/" + name));
            Files.writeString(file.toPath(), "media bytes");
            assertTrue(manager.update(0, job(file, "hash-" + name), DatabaseManager.INDEX_JOB));
        }

        List<URI> requests = new ArrayList<>();
        AppContext.remoteFiles = new RemoteFileResolver("Linux", location -> {
            requests.add(location);
            throw new IOException("Share is unavailable.");
        });
        manager.getJobs();

        assertEquals(List.of(URI.create("smb://nas.example/Anime")), requests);
        assertEquals(2, AppContext.jobs.size());
        for (Job job : AppContext.jobs.array()) {
            assertEquals(Job.H_MISSING, job.getHealth());
            assertEquals("Share is unavailable.", job.errorMessage);
        }
    }

    @Test
    void jobInsertUpdateLookupAndBulkLoadRoundTripPersistentFields() throws Exception {
        File mediaFile = createMediaFile("episode.mkv");
        persistFileDependencies();
        Job stored = job(mediaFile, "ed2k-job");

        assertTrue(manager.update(0, stored, DatabaseManager.INDEX_JOB));

        Job lookup = new Job(mediaFile, Job.HASHWAIT);
        int status = manager.getJob(lookup, false);
        assertEquals(Job.HASHWAIT, status);
        assertFalse(lookup.isFresh);
        assertNull(lookup.targetFile);
        assertEquals("ed2k-job", lookup.ed2kHash);
        assertEquals("md5", lookup.md5Hash);
        assertEquals("sha1", lookup.sha1Hash);
        assertEquals("tth", lookup.tthHash);
        assertEquals("crc32", lookup.crc32Hash);
        assertEquals(77, lookup.mylistId);
        assertTrue(lookup.isJobsVisible());
        assertTrue(lookup.isAltVisible());
        assertNotNull(lookup.anidbFile);
        assertEquals(40, lookup.anidbFile.getFileId());
        assertNull(lookup.anidbFile.getEpisode());
        Episode cachedEpisode =
                assertInstanceOf(Episode.class, AppContext.cache.get(20, DatabaseManager.INDEX_EPISODE));
        assertEquals("Episode English", cachedEpisode.eng);

        stored.md5Hash = "updated-md5";
        stored.setAltVisible(false);
        assertTrue(manager.update(0, stored, DatabaseManager.INDEX_JOB));
        Job hashLookup = new Job(mediaFile, Job.HASHWAIT);
        hashLookup.ed2kHash = stored.ed2kHash;
        assertEquals(Job.HASHWAIT, manager.getJob(hashLookup, true));
        assertEquals("updated-md5", hashLookup.md5Hash);
        assertFalse(hashLookup.isAltVisible());

        AppContext.jobs.clear();
        manager.setLoadAllJobs(true);
        assertTrue(manager.isLoadAllJobs());
        manager.getJobs();
        assertEquals(1, AppContext.jobs.array().length);
        assertEquals("ed2k-job", AppContext.jobs.array()[0].ed2kHash);
    }

    @Test
    void jobLookupByPathTreatsAChangedModificationTimeAsStale() throws Exception {
        File mediaFile = createMediaFile("timed.mkv");
        persistFileDependencies();
        Job stored = job(mediaFile, "timed-hash");
        stored.fileModifiedTime = mediaFile.lastModified();
        assertTrue(manager.update(0, stored, DatabaseManager.INDEX_JOB));

        Job current = new Job(mediaFile, Job.HASHWAIT);
        assertEquals(Job.HASHWAIT, manager.getJob(current, false));
        assertEquals(mediaFile.lastModified(), current.fileModifiedTime);

        // Same path and size, different time: a replacement the stored hashes don't describe.
        Files.setLastModifiedTime(
                mediaFile.toPath(), java.nio.file.attribute.FileTime.fromMillis(mediaFile.lastModified() - 60_000));
        Job replaced = new Job(mediaFile, Job.HASHWAIT);
        assertEquals(-1, manager.getJob(replaced, false));
        assertNull(replaced.ed2kHash);

        Files.writeString(mediaFile.toPath(), "a different episode");
        Job replacement = job(mediaFile, "replacement-hash");
        replacement.fileModifiedTime = mediaFile.lastModified();
        replacement.hashVerified = true;
        assertTrue(manager.update(0, replacement, DatabaseManager.INDEX_JOB));
        // A desktop still holding the old row may persist a status change after the CLI refresh.
        current.setStatus(Job.FAILED, false);
        assertTrue(manager.update(0, current, DatabaseManager.INDEX_JOB));
        manager.getJobs();
        assertEquals(1, AppContext.jobs.size());
        assertEquals("replacement-hash", AppContext.jobs.array()[0].ed2kHash);
    }

    @Test
    void aRehashSupersedesTheOldContentEvenWhenSizeAndTimeMatch() throws Exception {
        File mediaFile = createMediaFile("replaced.mkv");
        persistFileDependencies();
        Job stored = job(mediaFile, "old-hash");
        stored.fileModifiedTime = mediaFile.lastModified();
        assertTrue(manager.update(0, stored, DatabaseManager.INDEX_JOB));

        Job replacement = job(mediaFile, "new-hash");
        replacement.fileModifiedTime = mediaFile.lastModified();
        replacement.hashVerified = true;
        replacement.mylistId = 99;
        assertTrue(manager.update(0, replacement, DatabaseManager.INDEX_JOB));
        manager.shutdown();
        assertTrue(manager.initialize("jdbc:sqlite:" + tempDir.resolve("nested/database/webaom.sqlite")));

        Job lookup = new Job(mediaFile, Job.HASHWAIT);
        assertEquals(Job.HASHWAIT, manager.getJob(lookup, false));
        assertEquals("new-hash", lookup.ed2kHash);
        assertEquals(99, lookup.mylistId);

        Job unknown = job(mediaFile, "unknown-hash");
        unknown.fileModifiedTime = mediaFile.lastModified();
        unknown.hashVerified = true;
        unknown.anidbFile = null;
        unknown.mylistId = 0;
        unknown.setStatus(Job.UNKNOWN, false);
        assertTrue(manager.update(0, unknown, DatabaseManager.INDEX_JOB));
        manager.shutdown();
        assertTrue(
                manager.initializeWithoutMigrating("jdbc:sqlite:" + tempDir.resolve("nested/database/webaom.sqlite")));

        Job next = new Job(mediaFile, Job.HASHWAIT);
        assertEquals(Job.UNKNOWN, manager.getJob(next, false));
        assertEquals("unknown-hash", next.ed2kHash);
        assertNull(next.anidbFile);
        assertEquals(0, next.mylistId);
    }

    @Test
    void aJobStoredWithoutAModificationTimeIsFoundWithTheTimeUnknown() throws Exception {
        File mediaFile = createMediaFile("legacy.mkv");
        persistFileDependencies();
        Job stored = job(mediaFile, "legacy-hash");
        stored.fileModifiedTime = 0;
        assertTrue(manager.update(0, stored, DatabaseManager.INDEX_JOB));

        Job lookup = new Job(mediaFile, Job.HASHWAIT);
        assertEquals(Job.HASHWAIT, manager.getJob(lookup, false));
        assertEquals("legacy-hash", lookup.ed2kHash);
        assertEquals(0, lookup.fileModifiedTime);

        // Once a re-hash stores the time for new content at the same path, that row wins over the old one.
        Job rehashed = job(mediaFile, "rehashed-hash");
        rehashed.fileModifiedTime = mediaFile.lastModified();
        assertTrue(manager.update(0, rehashed, DatabaseManager.INDEX_JOB));
        Job next = new Job(mediaFile, Job.HASHWAIT);
        assertEquals(Job.HASHWAIT, manager.getJob(next, false));
        assertEquals("rehashed-hash", next.ed2kHash);
        assertEquals(mediaFile.lastModified(), next.fileModifiedTime);
    }

    @Test
    void visibilityUpdateCanHideOneViewOrDeleteThePersistentJob() throws Exception {
        File mediaFile = createMediaFile("visibility.mkv");
        persistFileDependencies();
        Job stored = job(mediaFile, "visibility-hash");
        assertTrue(manager.update(0, stored, DatabaseManager.INDEX_JOB));
        assertTrue(manager.hasPersistentJobIdentity(stored));

        stored.setJobsVisible(false);
        stored.setAltVisible(true);
        assertTrue(manager.updateJobVisibility(stored));
        Job visibleInAlternateView = new Job(mediaFile, Job.HASHWAIT);
        visibleInAlternateView.ed2kHash = stored.ed2kHash;
        assertEquals(Job.HASHWAIT, manager.getJob(visibleInAlternateView, true));
        assertFalse(visibleInAlternateView.isJobsVisible());
        assertTrue(visibleInAlternateView.isAltVisible());

        stored.setAltVisible(false);
        assertTrue(manager.updateJobVisibility(stored));
        assertFalse(manager.removeJob(stored));
        assertEquals(-1, manager.getJob(visibleInAlternateView, true));

        assertFalse(manager.hasPersistentJobIdentity(null));
        assertFalse(manager.hasPersistentJobIdentity(new Job(mediaFile, Job.HASHWAIT)));
    }

    @Test
    void shutdownIsIdempotentAndDisablesCrudOperations() {
        assertTrue(manager.isConnected());
        assertTrue(manager.wasSchemaCreated());
        assertFalse(manager.initialize("jdbc:sqlite:" + tempDir.resolve("other.sqlite")));

        manager.shutdown();
        manager.shutdown();

        assertFalse(manager.isConnected());
        assertEquals(-1, manager.getDirectoryId("after-shutdown"));
        assertNull(manager.getGeneric(1, DatabaseManager.INDEX_ANIME));
        assertFalse(manager.update(1, anime(1), DatabaseManager.INDEX_ANIME));
    }

    @Test
    void factorySelectsTheDialectByJdbcPrefixAndRejectsUnsupportedUrls() {
        assertInstanceOf(SQLiteDatabaseManager.class, DatabaseManagerFactory.create(null));
        assertInstanceOf(SQLiteDatabaseManager.class, DatabaseManagerFactory.create(""));
        assertInstanceOf(SQLiteDatabaseManager.class, DatabaseManagerFactory.create("JDBC:SQLITE:file.sqlite"));
        assertInstanceOf(PostgreSQLDatabaseManager.class, DatabaseManagerFactory.create("jdbc:postgresql://db/test"));
        assertInstanceOf(MySQLDatabaseManager.class, DatabaseManagerFactory.create("jdbc:mysql://db/test"));
        assertInstanceOf(
                PostgreSQLDatabaseManager.class, DatabaseManagerFactory.create("jdbc:postgresql://db/sqlite_archive"));

        assertNull(DatabaseManagerFactory.create("jdbc:unknown:test"));
        assertNull(DatabaseManagerFactory.create("jdbc:h2:mem:mysql"));

        assertEquals("'O''Brien'", manager.quoteString("O'Brien"));
        assertEquals("NULL", manager.quoteString(null));
        assertEquals("", manager.escape(null));
        assertEquals("O''Brien", manager.escape("O'Brien"));
        assertEquals(9, manager.supportedSchemaVersion());
        assertTrue(manager.transactionalSchemaChanges());
        assertTrue(DatabaseManagerFactory.getEmbeddedConnectionString().startsWith("jdbc:sqlite:"));
    }

    private File createMediaFile(String name) throws Exception {
        Path file = tempDir.resolve("media").resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "media bytes");
        return file.toFile();
    }

    private void persistFileDependencies() {
        Anime anime = anime(10);
        Episode episode = episode(20);
        Group group = group(30);
        assertTrue(manager.update(anime.getId(), anime, DatabaseManager.INDEX_ANIME));
        assertTrue(manager.update(episode.getId(), episode, DatabaseManager.INDEX_EPISODE));
        assertTrue(manager.update(group.getId(), group, DatabaseManager.INDEX_GROUP));
        assertTrue(manager.update(40, file(), DatabaseManager.INDEX_FILE));
    }

    private static Anime anime(int id) {
        Anime anime = new Anime(id);
        anime.romajiTitle = "Romaji";
        anime.kanjiTitle = "Kanji";
        anime.englishTitle = "English";
        anime.year = 2024;
        anime.endYear = 2024;
        anime.episodeCount = 12;
        anime.latestEpisode = 8;
        anime.type = "TV";
        anime.categories = "Comedy";
        anime.init();
        return anime;
    }

    private static Episode episode(int id) {
        Episode episode = new Episode(id);
        episode.num = "1";
        episode.eng = "Episode English";
        episode.rom = "Episode Romaji";
        episode.kan = "Episode Kanji";
        return episode;
    }

    private static Group group(int id) {
        Group group = new Group(id);
        group.name = "Group's Name";
        group.shortName = "GN";
        return group;
    }

    private static AniDBFile file() {
        AniDBFile file = new AniDBFile(40);
        file.setAnimeId(10);
        file.setEpisodeId(20);
        file.setGroupId(30);
        file.setDefaultName("Default Name.mkv");
        file.setState(AniDBFile.F_CRCOK);
        file.setTotalSize(11);
        file.setLengthInSeconds(1500);
        file.setEd2kHash("file-ed2k");
        file.setMd5Hash("file-md5");
        file.setShaHash("file-sha1");
        file.setCrcHash("file-crc32");
        file.setDubLanguage("japanese");
        file.setSubLanguage("english");
        file.setQuality("high");
        file.setRipSource("BluRay");
        file.setAudioCodec("AAC");
        file.setVideoCodec("H264");
        file.setResolution("1920x1080");
        file.setExtension("mkv");
        return file;
    }

    private static Job job(File mediaFile, String ed2k) {
        Job job = new Job(mediaFile, Job.HASHWAIT);
        job.ed2kHash = ed2k;
        job.md5Hash = "md5";
        job.sha1Hash = "sha1";
        job.tthHash = "tth";
        job.crc32Hash = "crc32";
        job.mylistId = 77;
        job.anidbFile = file();
        return job;
    }

    private static final class TestableSQLiteDatabaseManager extends SQLiteDatabaseManager {
        String escape(String value) {
            return escapeString(value);
        }

        int supportedSchemaVersion() {
            return getSupportedSchemaVersion();
        }

        boolean transactionalSchemaChanges() {
            return supportsTransactionalSchemaChanges();
        }
    }
}
