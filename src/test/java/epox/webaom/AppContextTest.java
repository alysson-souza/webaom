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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import epox.webaom.db.DatabaseManager;
import epox.webaom.ui.MainPanel;
import epox.webaom.util.PlatformPaths;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class AppContextTest {
    @TempDir
    Path tempDir;

    @Test
    void legacyLoginIsStoredAgainWithTheStableKey() throws Exception {
        Path config = tempDir.resolve("config");
        Options stored = new Options(config);
        stored.setString(Options.STR_USERNAME, epox.util.LegacyUserPassEncoding.encode("alice", "secret", null));
        assertTrue(stored.saveToFileUnchecked());
        Options options = new Options(config);
        assertTrue(options.loadFromFileQuietly());
        try {
            AppContext.userPass.set(options.getString(Options.STR_USERNAME));

            AppContext.storeLegacyLoginAgain(options);

            assertEquals("secret", storedLogin(config).password);
            assertFalse(storedLogin(config).decodedWithLegacyKey());
            assertEquals("secret", AppContext.userPass.password);
        } finally {
            AppContext.userPass.clear();
        }
    }

    @Test
    void legacyLoginIsNotStoredAgainOverALogoutSavedSinceItWasRead() throws Exception {
        Path config = tempDir.resolve("config");
        Options stored = new Options(config);
        stored.setString(Options.STR_USERNAME, epox.util.LegacyUserPassEncoding.encode("alice", "secret", null));
        assertTrue(stored.saveToFileUnchecked());
        Options options = new Options(config);
        assertTrue(options.loadFromFileQuietly());
        try {
            AppContext.userPass.set(options.getString(Options.STR_USERNAME));
            Options otherProcess = new Options(config);
            assertTrue(otherProcess.loadFromFileQuietly());
            otherProcess.setString(Options.STR_USERNAME, "alice");
            assertTrue(otherProcess.saveToFileUnchecked());

            AppContext.storeLegacyLoginAgain(options);

            assertNull(storedLogin(config).password);
            assertEquals("alice", AppContext.userPass.username);
            assertNull(AppContext.userPass.password);
            assertTrue(options.saveToFileUnchecked());
            assertNull(storedLogin(config).password, "a later save must not bring the password back");
        } finally {
            AppContext.userPass.clear();
        }
    }

    @Test
    void loginFromAConflictingLogoutLeavesOtherSettingsChangedThereToTheirNextSave() throws Exception {
        Path config = tempDir.resolve("config");
        Options stored = new Options(config);
        stored.setBoolean(Options.BOOL_ADD_FILE, true);
        stored.setString(Options.STR_USERNAME, epox.util.LegacyUserPassEncoding.encode("alice", "secret", null));
        assertTrue(stored.saveToFileUnchecked());
        Options options = new Options(config);
        assertTrue(options.loadFromFileQuietly());
        try {
            AppContext.userPass.set(options.getString(Options.STR_USERNAME));
            boolean shownInTheWindow = options.getBoolean(Options.BOOL_ADD_FILE);
            Options otherProcess = new Options(config);
            assertTrue(otherProcess.loadFromFileQuietly());
            otherProcess.setString(Options.STR_USERNAME, "alice");
            otherProcess.setBoolean(Options.BOOL_ADD_FILE, false);
            assertTrue(otherProcess.saveToFileUnchecked());

            AppContext.storeLegacyLoginAgain(options);
            // The desktop app saves what its window shows, which it read before the conversion.
            options.setBoolean(Options.BOOL_ADD_FILE, shownInTheWindow);
            assertTrue(options.saveToFileUnchecked());

            Options reloaded = new Options(config);
            assertTrue(reloaded.loadFromFileQuietly());
            assertFalse(reloaded.getBoolean(Options.BOOL_ADD_FILE));
            assertNull(storedLogin(config).password);
        } finally {
            AppContext.userPass.clear();
        }
    }

    private static epox.util.UserPass storedLogin(Path config) {
        Options reloaded = new Options(config);
        assertTrue(reloaded.loadFromFileQuietly());
        epox.util.UserPass login = new epox.util.UserPass(null, null, null);
        login.set(reloaded.getString(Options.STR_USERNAME));
        return login;
    }

    @Test
    void getLegacyTemplatePath_developmentModeDisablesLegacyTemplate() {
        assertNull(AppContext.getLegacyTemplatePath(true));
    }

    @Test
    void getLegacyTemplatePath_normalModeUsesLegacyTemplate() {
        assertEquals(PlatformPaths.getLegacyTemplateFilePath(), AppContext.getLegacyTemplatePath(false));
    }

    @Test
    void loadFileSchemaTemplate_skipsLegacyFallbackWhenDisabled() throws Exception {
        Path legacyTemplate = Files.writeString(tempDir.resolve("legacy-template.htm"), "legacy-template");

        String template = AppContext.loadFileSchemaTemplate(
                tempDir.resolve("missing-template.htm").toString(), null, () -> "bundled-template");

        assertEquals("bundled-template", template);
        assertEquals("legacy-template", Files.readString(legacyTemplate));
    }

    @Test
    void loadFileSchemaTemplate_usesLegacyFallbackWhenEnabled() throws Exception {
        Path legacyTemplate = Files.writeString(tempDir.resolve("legacy-template.htm"), "legacy-template");

        String template = AppContext.loadFileSchemaTemplate(
                tempDir.resolve("missing-template.htm").toString(),
                legacyTemplate.toString(),
                () -> "bundled-template");

        assertEquals("legacy-template", template);
    }

    @Test
    void confirmationFailsClosedWhenNoUiIsAvailable() {
        java.awt.Component previous = AppContext.component;
        AppContext.component = null;
        try {
            assertFalse(AppContext.confirm("Warning", "Proceed?", "Yes", "No"));
        } finally {
            AppContext.component = previous;
        }
    }

    @Test
    void initCoreUsesTheSelectedOptionsWithoutReplacingThem() {
        Options selectedOptions = new Options(tempDir.resolve("selected-config"));

        // initCore replaces every global subsystem, so the previous ones have to be put back or
        // later tests inherit this test's job list, database, and IO managers.
        JobList previousJobs = AppContext.jobs;
        JobCounter previousJobCounter = AppContext.jobCounter;
        Rules previousRules = AppContext.rules;
        Cache previousCache = AppContext.cache;
        DatabaseManager previousDatabaseManager = AppContext.databaseManager;
        FileHandler previousFileHandler = AppContext.fileHandler;
        Options previousOptions = AppContext.opt;
        DiskIOManager previousDiskIo = AppContext.dio;
        NetworkIOManager previousNetworkIo = AppContext.nio;
        try {
            AppContext.initCore(selectedOptions);

            assertSame(selectedOptions, AppContext.opt);
        } finally {
            AppContext.jobs = previousJobs;
            AppContext.jobCounter = previousJobCounter;
            AppContext.rules = previousRules;
            AppContext.cache = previousCache;
            AppContext.databaseManager = previousDatabaseManager;
            AppContext.fileHandler = previousFileHandler;
            AppContext.opt = previousOptions;
            AppContext.dio = previousDiskIo;
            AppContext.nio = previousNetworkIo;
        }
    }

    @Test
    void closingKeepsTheWindowOpenWhenTheFirstSaveIsCancelledAtTheLocationPrompt() {
        Options options = new Options(tempDir.resolve("first-run").resolve("config"));
        options.setBoolean(Options.BOOL_AUTO_SAVE, true);

        // Headless, the location prompt answers Cancel.
        assertFalse(closeWithAChangedTheme(options));
        assertFalse(Files.exists(tempDir.resolve("first-run").resolve("config")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void closingKeepsTheWindowOpenWhenTheOptionsCannotBeWrittenUnlessTheUserClosesWithoutThem() throws Exception {
        Path folder = Files.createDirectory(tempDir.resolve("read-only"));
        Path config = folder.resolve("config");
        Options stored = new Options(config);
        stored.setBoolean(Options.BOOL_AUTO_SAVE, true);
        assertTrue(stored.saveToFileUnchecked());
        Options options = new Options(config);
        assertTrue(options.loadFromFileQuietly());
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            // Headless, "Close without saving them?" answers Cancel.
            assertFalse(closeWithAChangedTheme(options));
        } finally {
            Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    /** Runs the close button's shutdown with a theme changed in this session; returns whether it closed. */
    private static boolean closeWithAChangedTheme(Options options) {
        Options previousOptions = AppContext.opt;
        MainPanel previousGui = AppContext.gui;
        MainPanel gui = mock(MainPanel.class);
        doAnswer(invocation -> {
                    invocation.<Options>getArgument(0).setString(Options.STR_THEME_DARK, "Catppuccin Mocha");
                    return null;
                })
                .when(gui)
                .saveOptions(any(Options.class));
        AppContext.opt = options;
        AppContext.gui = gui;
        try {
            boolean closed = AppContext.shutdown(true);
            if (!closed) {
                verify(gui, never()).shutdown();
            }
            return closed;
        } finally {
            AppContext.opt = previousOptions;
            AppContext.gui = previousGui;
        }
    }
}
