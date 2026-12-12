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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OptionsExplicitPathTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void savesExplicitConfigAtomicallyAndLoadsItAgain() throws Exception {
        Path path = temporaryDirectory.resolve("x");
        Options written = new Options(path);
        written.setString(Options.STR_HOST_URL, "api.anidb.net");
        written.setInteger(Options.INT_REMOTE_PORT, 9000);

        assertTrue(written.saveToFileUnchecked());

        Options loaded = new Options(path);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("api.anidb.net", loaded.getString(Options.STR_HOST_URL));
        assertEquals(9000, loaded.getInteger(Options.INT_REMOTE_PORT));
        try (var files = Files.list(temporaryDirectory)) {
            // The config and the lock that serializes saves; no temporary file is left behind.
            assertEquals(
                    java.util.Set.of("x", "x.lock"),
                    files.map(file -> file.getFileName().toString()).collect(java.util.stream.Collectors.toSet()));
        }
    }

    @Test
    void savingWritesOnlyTheKeysThisProcessChanged() throws Exception {
        Path path = temporaryDirectory.resolve("config");
        Options initial = new Options(path);
        initial.setString(Options.STR_HOST_URL, "old.example");
        initial.setString(Options.STR_USERNAME, "old-user");
        assertTrue(initial.saveToFileUnchecked());
        Options rulesEditor = new Options(path);
        assertTrue(rulesEditor.loadFromFileQuietly());
        Options login = new Options(path);
        assertTrue(login.loadFromFileQuietly());

        login.setString(Options.STR_USERNAME, "new-user");
        assertTrue(login.saveToFileUnchecked());
        rulesEditor.setString(Options.STR_RENAME_RULES, "DO ADD 'edited'");
        assertTrue(rulesEditor.saveToFileUnchecked());

        Options loaded = new Options(path);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("new-user", loaded.getString(Options.STR_USERNAME));
        assertEquals("DO ADD 'edited'", loaded.getString(Options.STR_RENAME_RULES));
        assertEquals("old.example", loaded.getString(Options.STR_HOST_URL));
    }

    @Test
    void aKeyChangedHereAndElsewhereIsNotSavedWhenConflictsMustBeKept() throws Exception {
        Path path = temporaryDirectory.resolve("config");
        Options initial = new Options(path);
        initial.setString(Options.STR_RENAME_RULES, "DO ADD 'original'");
        assertTrue(initial.saveToFileUnchecked());
        Options here = new Options(path);
        assertTrue(here.loadFromFileQuietly());
        Options elsewhere = new Options(path);
        assertTrue(elsewhere.loadFromFileQuietly());
        elsewhere.setString(Options.STR_RENAME_RULES, "DO ADD 'elsewhere'");
        assertTrue(elsewhere.saveToFileUnchecked());

        here.setString(Options.STR_RENAME_RULES, "DO ADD 'here'");
        here.setString(Options.STR_HOST_URL, "new.example");

        assertEquals(Options.SaveResult.CONFLICT, here.saveToFileUncheckedUnlessConflicting());
        Options loaded = new Options(path);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("DO ADD 'elsewhere'", loaded.getString(Options.STR_RENAME_RULES));
        assertEquals("", loaded.getString(Options.STR_HOST_URL));
    }

    @Test
    void aChangeElsewhereToAKeyThisProcessLeftAloneIsNoConflict() throws Exception {
        Path path = temporaryDirectory.resolve("config");
        assertTrue(new Options(path).saveToFileUnchecked());
        Options here = new Options(path);
        assertTrue(here.loadFromFileQuietly());
        Options elsewhere = new Options(path);
        assertTrue(elsewhere.loadFromFileQuietly());
        elsewhere.setBoolean(Options.BOOL_STORE_PASSWORD, true);
        elsewhere.setString(Options.STR_USERNAME, "someone");
        assertTrue(elsewhere.saveToFileUnchecked());

        here.setInteger(Options.INT_DATAGRAM_DELAY, 6);

        assertEquals(Options.SaveResult.SAVED, here.saveToFileUncheckedUnlessConflicting());
        Options loaded = new Options(path);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals(6, loaded.getInteger(Options.INT_DATAGRAM_DELAY));
        assertTrue(loaded.getBoolean(Options.BOOL_STORE_PASSWORD));
        assertEquals("someone", loaded.getString(Options.STR_USERNAME));
    }

    @Test
    void savingThroughSymlinkPreservesTheLinkAndUpdatesItsTarget() throws Exception {
        Path target = temporaryDirectory.resolve("actual-config");
        Path link = temporaryDirectory.resolve("config");
        Options original = new Options(target);
        original.setString(Options.STR_HOST_URL, "old.example");
        assertTrue(original.saveToFileUnchecked());
        try {
            Files.createSymbolicLink(link, target.getFileName());
        } catch (IOException | UnsupportedOperationException exception) {
            Assumptions.assumeTrue(false, "Symbolic links are unavailable: " + exception.getMessage());
        }

        Options linked = new Options(link);
        assertTrue(linked.loadFromFileQuietly());
        linked.setString(Options.STR_HOST_URL, "new.example");
        assertTrue(linked.saveToFileUnchecked());

        assertTrue(Files.isSymbolicLink(link));
        Options loaded = new Options(target);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("new.example", loaded.getString(Options.STR_HOST_URL));
    }
}
