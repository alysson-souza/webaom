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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JobListTest {
    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        AppContext.jobCounter = new JobCounter();
    }

    @Test
    void diskAndNetworkWorkersCanScanWhileJobsChangeQueues() throws Exception {
        JobList jobs = new JobList();
        Job waiting = new Job(Files.createFile(tempDir.resolve("waiting.mkv")).toFile(), Job.HASHWAIT);
        Job moving = new Job(Files.createFile(tempDir.resolve("moving.mkv")).toFile(), Job.HASHWAIT);
        jobs.updateQueues(waiting, -1, Job.HASHWAIT);
        jobs.updateQueues(moving, -1, Job.HASHWAIT);
        CountDownLatch start = new CountDownLatch(1);
        try (var worker = Executors.newSingleThreadExecutor()) {
            var changes = worker.submit(() -> {
                start.await();
                for (int i = 0; i < 10_000; i++) {
                    jobs.updateQueues(moving, Job.HASHWAIT, Job.IDENTWAIT);
                    jobs.updateQueues(moving, Job.IDENTWAIT, Job.HASHWAIT);
                }
                return null;
            });
            start.countDown();
            for (int i = 0; i < 10_000; i++) {
                assertEquals(waiting, jobs.getJobsDio(2, Job.HASHWAIT, Set.of()).getFirst());
                Job network = jobs.getJobNio();
                assertTrue(network == null || network == moving);
            }
            changes.get();
        }
    }

    @Test
    void jobListUpdateQueues_movesBetweenDiskAndNetworkOnlyOnStatusChange() throws IOException {
        JobList jobList = new JobList();
        Job job = new Job(Files.createFile(tempDir.resolve("episode.mkv")).toFile(), Job.HASHWAIT);

        jobList.updateQueues(job, -1, Job.HASHWAIT);
        assertTrue(jobList.getJobsDio(10, Job.HASHWAIT, Set.of()).contains(job));

        jobList.updateQueues(job, Job.HASHWAIT, Job.IDENTWAIT);
        assertFalse(jobList.getJobsDio(10, Job.HASHWAIT, Set.of()).contains(job));
        assertEquals(job, jobList.getJobNio());
    }
}
