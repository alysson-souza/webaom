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

package epox.webaom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import epox.webaom.ui.MainPanel;
import epox.webaom.ui.actions.jobs.JobDeleteScope;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JobManagerTest {
    @TempDir
    Path tempDir;

    private JobList originalJobs;
    private JobCounter originalJobCounter;
    private MainPanel originalGui;

    @BeforeEach
    void setUp() {
        originalJobs = AppContext.jobs;
        originalJobCounter = AppContext.jobCounter;
        originalGui = AppContext.gui;

        AppContext.jobs = new JobList();
        AppContext.jobCounter = new JobCounter();
        AppContext.gui = mock(MainPanel.class);
        Cache.setTreeSortMode(Cache.MODE_ANIME_EPISODE_FILE);
    }

    @AfterEach
    void tearDown() {
        AppContext.jobs = originalJobs;
        AppContext.jobCounter = originalJobCounter;
        AppContext.gui = originalGui;
        JobManager.resetBatchChoice();
    }

    @Test
    void jobManagerUpdatePath_sourceMissing_returnsFalseAndSetsError() {
        File missingSource = tempDir.resolve("missing.mkv").toFile();
        Job job = new Job(missingSource, Job.HASHWAIT);
        File destination = tempDir.resolve("dest.mkv").toFile();

        boolean success = JobManager.updatePath(job, destination);

        assertFalse(success);
        assertEquals("File does not exist.", job.errorMessage);
        assertNull(job.targetFile);
    }

    @Test
    void jobManagerUpdatePath_destinationExistsSameLength_setsTargetForLaterMove() throws IOException {
        File source = Files.writeString(tempDir.resolve("source.mkv"), "abc").toFile();
        Path destinationDir = Files.createDirectory(tempDir.resolve("dest"));
        File destination =
                Files.writeString(destinationDir.resolve("source.mkv"), "xyz").toFile();
        Job job = new Job(source, Job.HASHWAIT);

        boolean success = JobManager.updatePath(job, destination);

        assertTrue(success);
        assertEquals(destination.getAbsolutePath(), job.targetFile.getAbsolutePath());
        assertEquals(source.getAbsolutePath(), job.currentFile.getAbsolutePath());
        assertTrue(source.exists());
        assertTrue(destination.exists());
    }

    @Test
    void jobManagerUpdatePath_successfulRename_movesSiblingFiles() throws IOException {
        Path sourceDir = Files.createDirectory(tempDir.resolve("sourceDir"));
        Path destinationDir = Files.createDirectory(tempDir.resolve("destinationDir"));
        File source =
                Files.writeString(sourceDir.resolve("episode.mkv"), "video").toFile();
        Files.writeString(sourceDir.resolve("episode.srt"), "subtitle");
        Path extra = Files.writeString(sourceDir.resolve("episode.5.mkv"), "bonus");
        Path extraSubtitle = Files.writeString(sourceDir.resolve("episode.5.en.srt"), "bonus subtitle");
        File destination = destinationDir.resolve("renamed.mkv").toFile();
        Job job = new Job(source, Job.HASHWAIT);
        AppContext.jobs.add(job);
        AppContext.jobs.add(new Job(extra.toFile(), Job.HASHWAIT));

        boolean success = JobManager.updatePath(job, destination);

        assertTrue(success);
        assertNull(job.targetFile);
        assertEquals(destination.getAbsolutePath(), job.currentFile.getAbsolutePath());
        assertTrue(destination.exists());
        assertFalse(source.exists());
        assertTrue(destinationDir.resolve("renamed.srt").toFile().exists());
        assertTrue(Files.exists(extra));
        assertTrue(Files.exists(extraSubtitle));
    }

    @Test
    void jobManagerUpdatePath_renameThatKeepsTheNameAsPrefix_doesNotTakeTheRenamedFileAlongAsASibling()
            throws IOException {
        File source = Files.writeString(tempDir.resolve("Show.mkv"), "video").toFile();
        Files.writeString(tempDir.resolve("Show.srt"), "subtitle");
        File destination = tempDir.resolve("Show.1080p.mkv").toFile();
        Job job = new Job(source, Job.HASHWAIT);

        boolean success = JobManager.updatePath(job, destination);

        assertTrue(success);
        assertEquals(destination.getAbsolutePath(), job.currentFile.getAbsolutePath());
        assertEquals("video", Files.readString(tempDir.resolve("Show.1080p.mkv")));
        assertFalse(Files.exists(tempDir.resolve("Show.1080p.1080p.mkv")));
        assertEquals("subtitle", Files.readString(tempDir.resolve("Show.1080p.srt")));
    }

    @Test
    void jobManagerUpdatePath_renameWithinAFolderReachedThroughASymlink_doesNotRenameTheFileTwice() throws IOException {
        Path realFolder = Files.createDirectory(tempDir.resolve("real"));
        Path linkedFolder = Files.createSymbolicLink(tempDir.resolve("linked"), realFolder);
        File source =
                Files.writeString(linkedFolder.resolve("Show.mkv"), "video").toFile();
        File destination = realFolder.resolve("Show.1080p.mkv").toFile();
        Job job = new Job(source, Job.HASHWAIT);
        Path extra = Files.writeString(realFolder.resolve("Show.5.mkv"), "bonus");
        AppContext.jobs.add(new Job(extra.toFile(), Job.HASHWAIT));

        boolean success = JobManager.updatePath(job, destination);

        assertTrue(success);
        assertEquals("video", Files.readString(realFolder.resolve("Show.1080p.mkv")));
        assertTrue(Files.exists(extra));
        assertFalse(Files.exists(realFolder.resolve("Show.1080p.1080p.mkv")));
    }

    @Test
    void jobManagerUpdatePath_renameInAFolderReachedThroughASymlink_keepsTheSymlink() throws IOException {
        Path realFolder = Files.createDirectory(tempDir.resolve("real"));
        Path linkedFolder = Files.createSymbolicLink(tempDir.resolve("linked"), realFolder);
        File source =
                Files.writeString(linkedFolder.resolve("Show.mkv"), "video").toFile();
        Job job = new Job(source, Job.HASHWAIT);

        assertTrue(JobManager.updatePath(
                job, linkedFolder.resolve("Show S01E01.mkv").toFile()));

        assertTrue(Files.isSymbolicLink(linkedFolder));
        assertEquals("video", Files.readString(linkedFolder.resolve("Show S01E01.mkv")));
    }

    @Test
    void jobManagerUpdatePath_destinationNameTheFileSystemListsInAnotherUnicodeForm_isRenamedOnce() throws IOException {
        File source = Files.writeString(tempDir.resolve("Show.mkv"), "video").toFile();
        Files.writeString(tempDir.resolve("Show.srt"), "subtitle");
        // "e" followed by a combining acute accent; macOS lists the name back with a single "é".
        String destinationName = "Show.Cafe\u0301.mkv";
        File destination = tempDir.resolve(destinationName).toFile();
        Job job = new Job(source, Job.HASHWAIT);

        assertTrue(JobManager.updatePath(job, destination));

        assertTrue(destination.exists());
        assertEquals("video", Files.readString(destination.toPath()));
        assertEquals("subtitle", Files.readString(tempDir.resolve("Show.Cafe\u0301.srt")));
        try (java.util.stream.Stream<Path> listed = Files.list(tempDir)) {
            assertEquals(2, listed.count());
        }
    }

    @Test
    void jobManagerUpdatePath_companionHardLinkedToTheVideo_isRenamedWithIt() throws IOException {
        File source = Files.writeString(tempDir.resolve("Show.mkv"), "video").toFile();
        Files.createLink(tempDir.resolve("Show.alternate.mkv"), source.toPath());
        Job job = new Job(source, Job.HASHWAIT);

        assertTrue(JobManager.updatePath(job, tempDir.resolve("Show S01E01.mkv").toFile()));

        assertTrue(Files.exists(tempDir.resolve("Show S01E01.alternate.mkv")));
        assertFalse(Files.exists(tempDir.resolve("Show.alternate.mkv")));
    }

    @Test
    void deleteJobs_jobsScope_removesHiddenJobsFromQueuesAndDuplicateTracking() throws IOException {
        File source =
                Files.writeString(tempDir.resolve("queue-job.mkv"), "video").toFile();
        Job job = new Job(source, Job.HASHWAIT);
        assertTrue(AppContext.jobs.add(job));
        job.updateHealth(Job.H_PAUSED);
        assertTrue(job.check(Job.H_NORMAL));
        assertTrue(AppContext.jobs.has(source));
        assertTrue(AppContext.jobs.workForDio());
        assertNotNull(AppContext.jobs.getJobDio());

        int removed = JobManager.deleteJobs(java.util.List.of(job), JobDeleteScope.JOBS);

        assertEquals(1, removed);
        assertFalse(AppContext.jobs.has(source));
        assertFalse(AppContext.jobs.workForDio());
        assertNull(AppContext.jobs.getJobDio());
        assertEquals(
                0,
                AppContext.jobs.getJobsDio(10, Job.HASHWAIT, java.util.Set.of()).size());
        assertNotNull(AppContext.jobs.add(source));
    }
}
