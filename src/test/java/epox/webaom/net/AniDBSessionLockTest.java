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
package epox.webaom.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AniDBSessionLockTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void theNextHolderWaitsUntilTheTimeThePreviousHolderRecorded() throws Exception {
        Path file = temporaryDirectory.resolve("cache/anidb.lock");
        long next = System.currentTimeMillis() + 3_000;
        try (AniDBSessionLock first = AniDBSessionLock.acquire(file, "command line, pid 1")) {
            assertEquals(0, first.nextPermittedSendMillis());
            first.recordSend(next);
            assertEquals(next, first.nextPermittedSendMillis());
        }

        try (AniDBSessionLock second = AniDBSessionLock.acquire(file, "command line, pid 2")) {
            assertEquals(next, second.nextPermittedSendMillis());
        }
    }

    @Test
    void anotherProcessHoldingTheLockIsNamed() throws Exception {
        Path file = temporaryDirectory.resolve("anidb.lock");
        try (SessionLockHolder holder = SessionLockHolder.hold(file, "desktop app, pid 4121")) {
            AniDBSessionLock.HeldElsewhereException exception = assertThrows(
                    AniDBSessionLock.HeldElsewhereException.class,
                    () -> AniDBSessionLock.acquire(file, "command line, pid 2"));

            assertEquals("desktop app, pid 4121", exception.holder());
            assertEquals(
                    "Another WebAOM process is using AniDB (desktop app, pid 4121). Close it or try again later.",
                    exception.getMessage());
        }

        try (AniDBSessionLock released = AniDBSessionLock.acquire(file, "command line, pid 2")) {
            assertEquals(0, released.nextPermittedSendMillis());
        }
    }

    @Test
    void partsOfOneProcessShareTheLockUntilTheLastOneCloses() throws Exception {
        Path file = temporaryDirectory.resolve("anidb.lock");
        AniDBSessionLock outer = AniDBSessionLock.acquire(file, "desktop app, pid 1");
        try (AniDBSessionLock inner = AniDBSessionLock.acquire(file, "desktop app, pid 1")) {
            inner.recordSend(12_345);
            assertEquals(12_345, outer.nextPermittedSendMillis());
        }

        assertThrows(java.io.IOException.class, () -> SessionLockHolder.hold(file, "command line, pid 2"));

        outer.close();
        try (SessionLockHolder holder = SessionLockHolder.hold(file, "command line, pid 2")) {
            assertEquals(true, holder.pid() > 0);
        }
    }
}
