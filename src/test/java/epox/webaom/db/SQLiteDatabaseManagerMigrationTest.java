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

package epox.webaom.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import epox.webaom.data.Group;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class SQLiteDatabaseManagerMigrationTest {
    @TempDir
    Path tempDir;

    @Test
    void initialize_existingV6Database_migratesToV9AndBackfillsVisibility() throws Exception {
        Path dbPath = tempDir.resolve("migrate-v6.sqlite");
        createLegacyV6Database(dbPath);

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();
        List<Integer> notices = new ArrayList<>();
        manager.setSchemaUpgradeNotice(() -> notices.add(manager.getStoredSchemaVersion()));
        assertTrue(manager.initialize("jdbc:sqlite:" + dbPath));
        manager.shutdown();
        assertEquals(List.of(6), notices);
        assertTrue(manager.initialize("jdbc:sqlite:" + dbPath));
        manager.shutdown();
        assertEquals(List.of(6), notices, "an up-to-date database needs no upgrade notice");

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("select ver from vtb")) {
                assertTrue(rs.next());
                assertEquals(9, rs.getInt(1));
            }
            try (ResultSet rs = statement.executeQuery(
                    "select jobs_visible, alt_visible, remote_uri, mtime from jtb where ed2k='hash-v6'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
                assertEquals(1, rs.getInt(2));
                assertNull(rs.getString(3));
                assertNull(rs.getObject(4), "A job stored before v9 has no modification time");
            }
        }
    }

    @Test
    void initialize_newDatabase_createsVisibilityColumnsWithDefaults() throws Exception {
        Path dbPath = tempDir.resolve("fresh.sqlite");

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();
        assertTrue(manager.initialize("jdbc:sqlite:" + dbPath));
        manager.shutdown();

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("PRAGMA table_info('jtb')")) {
            Map<String, String> defaultValues = new HashMap<>();
            while (rs.next()) {
                defaultValues.put(rs.getString("name"), rs.getString("dflt_value"));
            }
            assertEquals("1", defaultValues.get("jobs_visible"));
            assertEquals("1", defaultValues.get("alt_visible"));
        }
    }

    @Test
    void initialize_preV4Database_refusesWithoutConsentThenMigratesWhenConsentIsGranted() throws Exception {
        Path dbPath = tempDir.resolve("pre-v4.sqlite");
        createPreV4Database(dbPath);

        SQLiteDatabaseManager refused = new SQLiteDatabaseManager();
        assertFalse(refused.initialize("jdbc:sqlite:" + dbPath));
        assertTrue(refused.isLegacySchemaUpgradeDeclined());

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select ver from vtb")) {
            assertTrue(rs.next());
            assertEquals(3, rs.getInt(1), "A declined upgrade must not touch the schema");
        }

        SQLiteDatabaseManager consenting = new SQLiteDatabaseManager();
        consenting.setLegacySchemaUpgradeConfirmationSource(() -> true);
        assertTrue(consenting.initialize("jdbc:sqlite:" + dbPath));
        consenting.shutdown();

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select ver from vtb")) {
            assertTrue(rs.next());
            assertEquals(9, rs.getInt(1));
        }
    }

    @Test
    void initialize_ancientLegacySchema_refusesEvenWhenConsentIsGranted() throws Exception {
        Path dbPath = tempDir.resolve("ancient.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE mylist (lid INTEGER NOT NULL, state INTEGER NOT NULL)");
            statement.executeUpdate("INSERT INTO mylist (lid, state) VALUES (0, 1)");
        }

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();
        manager.setLegacySchemaUpgradeConfirmationSource(() -> true);

        assertFalse(manager.initialize("jdbc:sqlite:" + dbPath));
        assertTrue(manager.hasUnsupportedLegacySchema());
        assertFalse(manager.isLegacySchemaUpgradeDeclined());
    }

    @Test
    void initialize_existingFutureVersionDatabase_rejectsInitializationAndWarns() throws Exception {
        Path dbPath = tempDir.resolve("future-version.sqlite");
        createFutureVersionDatabase(dbPath, 10);

        CapturingSQLiteDatabaseManager manager = new CapturingSQLiteDatabaseManager();
        assertFalse(manager.initialize("jdbc:sqlite:" + dbPath));
        assertEquals(10, manager.warnedDetectedVersion);
        assertEquals(9, manager.warnedSupportedVersion);

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select ver from vtb")) {
            assertTrue(rs.next());
            assertEquals(10, rs.getInt(1));
        }
    }

    @Test
    void initialize_failedMigrationStatement_isReportedAndLeavesTheVersionUnstamped() throws Exception {
        // Every migration file ends with `UPDATE vtb SET ver=N`. If an earlier statement in the file
        // fails, stamping the version anyway would leave a database that claims to be migrated while
        // missing the columns the rest of the app selects, with no way back.
        Path dbPath = tempDir.resolve("partial-migration.sqlite");
        createLegacyV6Database(dbPath);
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            // Simulates a half-applied earlier attempt: the v6->v7 ALTER will now fail as a duplicate.
            statement.executeUpdate("ALTER TABLE jtb ADD COLUMN jobs_visible INTEGER NOT NULL DEFAULT 1");
        }

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();
        assertFalse(manager.initialize("jdbc:sqlite:" + dbPath), "A failed migration must not report success");
        manager.shutdown();

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select ver from vtb")) {
            assertTrue(rs.next());
            assertEquals(6, rs.getInt(1), "A failed migration must leave the recorded version untouched");
        }
    }

    @Test
    void initializeWithoutMigrating_olderDatabase_reportsBothVersionsAndChangesNothing() throws Exception {
        Path dbPath = tempDir.resolve("read-v6.sqlite");
        createLegacyV6Database(dbPath);

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();
        assertTrue(manager.initializeWithoutMigrating("jdbc:sqlite:" + dbPath));
        assertTrue(manager.isConnected());
        assertEquals(6, manager.getStoredSchemaVersion());
        assertEquals(9, manager.getSupportedSchemaVersion());
        assertFalse(manager.update(0, new Group(5), DatabaseManager.INDEX_GROUP));
        manager.shutdown();

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("select ver from vtb")) {
                assertTrue(rs.next());
                assertEquals(6, rs.getInt(1));
            }
            try (ResultSet rs = statement.executeQuery("select count(*) from gtb")) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }
            try (ResultSet rs = statement.executeQuery("PRAGMA table_info('jtb')")) {
                while (rs.next()) {
                    assertFalse(rs.getString("name").equals("jobs_visible"), "jtb was migrated");
                }
            }
        }
    }

    @Test
    void initializeWithoutMigrating_preV4Database_refusesAsAnUpgradeWithoutConsent() throws Exception {
        Path dbPath = tempDir.resolve("read-pre-v4.sqlite");
        createPreV4Database(dbPath);

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();
        manager.setLegacySchemaUpgradeConfirmationSource(() -> true);

        assertFalse(manager.initializeWithoutMigrating("jdbc:sqlite:" + dbPath));
        assertTrue(manager.isLegacySchemaUpgradeDeclined());
        assertEquals(3, manager.getStoredSchemaVersion());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select ver from vtb")) {
            assertTrue(rs.next());
            assertEquals(3, rs.getInt(1));
        }
    }

    @Test
    void initializeWithoutMigrating_futureDatabase_refusesAndWarns() throws Exception {
        Path dbPath = tempDir.resolve("read-future.sqlite");
        createFutureVersionDatabase(dbPath, 10);

        CapturingSQLiteDatabaseManager manager = new CapturingSQLiteDatabaseManager();

        assertFalse(manager.initializeWithoutMigrating("jdbc:sqlite:" + dbPath));
        assertTrue(manager.hasUnsupportedFutureSchema());
        assertEquals(10, manager.warnedDetectedVersion);
    }

    @Test
    void initializeWithoutMigrating_databaseWithoutSchema_opensNothingAndCreatesNoSchema() throws Exception {
        Path dbPath = tempDir.resolve("read-empty.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE unrelated (id INTEGER)");
        }

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();

        assertTrue(manager.initializeWithoutMigrating("jdbc:sqlite:" + dbPath));
        assertFalse(manager.isConnected());
        assertEquals(DatabaseManager.NO_SCHEMA, manager.getStoredSchemaVersion());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select count(*) from sqlite_master where name='vtb'")) {
            assertTrue(rs.next());
            assertEquals(0, rs.getInt(1));
        }
    }

    @Test
    void initializeWithoutMigrating_fileThatIsNoDatabase_failsWithTheReasonInsteadOfReadingAsEmpty() throws Exception {
        Path dbPath =
                Files.writeString(tempDir.resolve("notes.sqlite"), "these are notes, not a database\n".repeat(200));

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();

        assertFalse(manager.initializeWithoutMigrating("jdbc:sqlite:" + dbPath));
        assertFalse(manager.isConnected());
        assertNotNull(manager.getSchemaFailureDetail());
        assertTrue(manager.getSchemaFailureDetail().contains("not a database"), manager.getSchemaFailureDetail());
    }

    @Test
    void initializeWithoutMigrating_databaseLockedByAnotherConnection_failsInsteadOfReadingAsEmpty() throws Exception {
        Path dbPath = tempDir.resolve("locked.sqlite");
        createFutureVersionDatabase(dbPath, 9);
        try (Connection holder = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = holder.createStatement()) {
            statement.execute("BEGIN EXCLUSIVE");
            statement.executeUpdate("UPDATE vtb SET ver=9");

            SQLiteDatabaseManager manager = new SQLiteDatabaseManager();

            assertFalse(manager.initializeWithoutMigrating("jdbc:sqlite:" + dbPath));
            assertNotNull(manager.getSchemaFailureDetail());
            statement.execute("ROLLBACK");
        }
    }

    @Test
    void initializeWithoutMigrating_versionTableWithoutItsRow_failsInsteadOfReadingAsEmpty() throws Exception {
        Path dbPath = tempDir.resolve("no-version.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE vtb (ver INTEGER NOT NULL)");
            statement.executeUpdate("CREATE TABLE jtb (orig TEXT)");
            statement.executeUpdate("INSERT INTO jtb VALUES ('/anime/episode.mkv')");
        }

        SQLiteDatabaseManager manager = new SQLiteDatabaseManager();

        assertFalse(manager.initializeWithoutMigrating("jdbc:sqlite:" + dbPath));
        assertNotNull(manager.getSchemaFailureDetail());
        assertTrue(manager.getSchemaFailureDetail().contains("schema version"), manager.getSchemaFailureDetail());
    }

    @Test
    void fileUrlWithAnEncodedSpaceNamesTheFileSQLiteOpens() throws Exception {
        Path dbPath = tempDir.resolve("test library.db");
        createFutureVersionDatabase(dbPath, 9);
        String url = "jdbc:sqlite:" + dbPath.toUri();
        assertTrue(url.contains("%20"), url);

        assertFalse(SQLiteDatabaseManager.isMissingDatabaseFile(url));
        assertEquals(dbPath.toAbsolutePath().normalize(), SQLiteDatabaseManager.databaseFile(url));
        try (Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement();
                ResultSet version = statement.executeQuery("select ver from vtb")) {
            assertTrue(version.next());
            assertEquals(9, version.getInt(1));
        }
    }

    @Test
    void fileUrlDecodesEachValidEscapeAndKeepsAStrayPercentSignAsSQLiteDoes() throws Exception {
        Path dbPath = tempDir.resolve("100% done%.db");
        createFutureVersionDatabase(dbPath, 9);
        String url = "jdbc:sqlite:file://" + tempDir.toUri().getRawPath() + "100%25%20done%.db";

        assertFalse(SQLiteDatabaseManager.isMissingDatabaseFile(url));
        assertEquals(dbPath.toAbsolutePath().normalize(), SQLiteDatabaseManager.databaseFile(url));
        try (Connection connection = DriverManager.getConnection(url);
                Statement statement = connection.createStatement();
                ResultSet version = statement.executeQuery("select ver from vtb")) {
            assertTrue(version.next());
            assertEquals(9, version.getInt(1));
        }
    }

    @Test
    void databaseFileIsTheFileTheDriverOpensForEachFormOfAddress() throws Exception {
        String folder = tempDir.toAbsolutePath().toString();
        List<String> urls = new java.util.ArrayList<>(List.of(
                "jdbc:sqlite:" + folder + "/setting.db?journal_mode=WAL",
                "JDBC:SQLITE:" + folder + "/upper.db",
                "jdbc:sqlite:file:" + tempDir.toUri().getRawPath() + "uri-setting.db?mode=rwc"));
        if (java.io.File.separatorChar != '\\') {
            // The driver keeps a '?' in each of these file names, and Windows file names can't contain one.
            urls.addAll(List.of(
                    "jdbc:sqlite:" + folder + "/question?.db",
                    "jdbc:sqlite:" + folder + "/unknown.db?colour=blue",
                    "jdbc:sqlite:" + folder + "/mixed.db?journal_mode=WAL&colour=blue",
                    "jdbc:sqlite:" + folder + "/catalog.db?region=eu&edition=tv",
                    "jdbc:sqlite:" + folder + "/three.db?a=1&journal_mode=WAL&b=2&&c=3",
                    "jdbc:sqlite:file:" + folder + "/uri?.db"));
        }
        for (String url : urls) {
            Path opened;
            try (Connection connection = DriverManager.getConnection(url);
                    Statement statement = connection.createStatement();
                    ResultSet databases = statement.executeQuery("PRAGMA database_list")) {
                assertTrue(databases.next());
                opened = Path.of(databases.getString(3)).toRealPath();
            } catch (java.sql.SQLException exception) {
                throw new AssertionError("The driver could not open " + url, exception);
            }

            assertEquals(opened, SQLiteDatabaseManager.databaseFile(url).toRealPath(), url);
            assertFalse(SQLiteDatabaseManager.isMissingDatabaseFile(url), url);
        }
    }

    @Test
    void tildeNamesAFolderCalledTildeAsTheDriverReadsIt() {
        // The SQLite driver does not expand ~: every one of these opens ./~/webaom.db.
        Path driverPath = Path.of("~", "webaom.db").toAbsolutePath().normalize();

        assertEquals(driverPath, SQLiteDatabaseManager.databaseFile("jdbc:sqlite:~/webaom.db"));
        assertEquals(driverPath, SQLiteDatabaseManager.databaseFile("jdbc:sqlite:file:~/webaom.db"));
        assertEquals(driverPath, SQLiteDatabaseManager.databaseFile("jdbc:sqlite:file:%7E/webaom.db"));
    }

    @Test
    void fileUrlWithADriveLetterNamesAnAbsolutePathOutsideWindows() {
        org.junit.jupiter.api.Assumptions.assumeFalse(
                java.io.File.separatorChar == '\\', "Windows reads C: as a drive");

        assertEquals(
                Path.of("/C:/library.db"), SQLiteDatabaseManager.databaseFile("jdbc:sqlite:file:///C:/library.db"));
    }

    @Test
    void fileUrlWithAnAuthorityOtherThanLocalhostIsLeftForTheDriverToReject() {
        String folder = tempDir.toUri().getRawPath();
        String url = "jdbc:sqlite:file://remotehost" + folder + "absent.db";

        assertFalse(SQLiteDatabaseManager.isMissingDatabaseFile(url));
        assertNull(SQLiteDatabaseManager.databaseFile(url));
        assertEquals(
                tempDir.resolve("present.db").toAbsolutePath().normalize(),
                SQLiteDatabaseManager.databaseFile("jdbc:sqlite:file://localhost" + folder + "present.db"));
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "the folder is locked with POSIX permissions")
    void databaseInAFolderThatCannotBeSearchedIsNotTakenForMissing() throws Exception {
        Path folder = Files.createDirectory(tempDir.resolve("locked"));
        Path dbPath = folder.resolve("webaom.db");
        createFutureVersionDatabase(dbPath, 9);
        try {
            Files.setPosixFilePermissions(folder, java.util.Set.of());
            org.junit.jupiter.api.Assumptions.assumeFalse(
                    Files.isReadable(dbPath), "running as a user who can read any folder");

            assertFalse(SQLiteDatabaseManager.isMissingDatabaseFile("jdbc:sqlite:" + dbPath));
        } finally {
            Files.setPosixFilePermissions(folder, java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
        }
    }

    private void createLegacyV6Database(Path dbPath) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE vtb (ver INTEGER NOT NULL)");
            statement.executeUpdate(
                    "CREATE TABLE atb (aid INTEGER NOT NULL, romaji TEXT NOT NULL, kanji TEXT DEFAULT NULL, "
                            + "english TEXT DEFAULT NULL, year INTEGER NOT NULL, episodes INTEGER NOT NULL, "
                            + "last_ep INTEGER NOT NULL, type TEXT NOT NULL, genre TEXT NOT NULL, img INTEGER "
                            + "DEFAULT 0, PRIMARY KEY (aid))");
            statement.executeUpdate(
                    "CREATE TABLE etb (eid INTEGER NOT NULL, english TEXT NOT NULL, kanji TEXT DEFAULT NULL, "
                            + "romaji TEXT DEFAULT NULL, number TEXT NOT NULL, PRIMARY KEY (eid))");
            statement.executeUpdate("CREATE TABLE gtb (gid INTEGER NOT NULL, name TEXT NOT NULL, short TEXT NOT NULL, "
                    + "PRIMARY KEY (gid))");
            statement.executeUpdate(
                    "CREATE TABLE ftb (fid INTEGER NOT NULL, aid INTEGER NOT NULL, eid INTEGER NOT NULL, "
                            + "gid INTEGER NOT NULL, state INTEGER NOT NULL, size INTEGER NOT NULL, len INTEGER "
                            + "NOT NULL DEFAULT 0, ed2k TEXT DEFAULT NULL, md5 TEXT DEFAULT NULL, "
                            + "sha1 TEXT DEFAULT NULL, crc32 TEXT DEFAULT NULL, ripsource TEXT DEFAULT NULL, "
                            + "quality TEXT DEFAULT NULL, audio TEXT DEFAULT NULL, video TEXT DEFAULT NULL, "
                            + "resolution TEXT DEFAULT NULL, def_name TEXT NOT NULL, time TEXT NOT NULL DEFAULT "
                            + "(datetime('now')), sublang TEXT NOT NULL, dublang TEXT NOT NULL, ext TEXT DEFAULT '', "
                            + "PRIMARY KEY (fid))");
            statement.executeUpdate("CREATE TABLE utb (uid INTEGER PRIMARY KEY, name TEXT NOT NULL)");
            statement.executeUpdate("CREATE TABLE dtb (did INTEGER PRIMARY KEY, name TEXT NOT NULL)");
            statement.executeUpdate("CREATE TABLE jtb (orig TEXT NOT NULL, name TEXT NOT NULL, did INTEGER NOT NULL, "
                    + "fid INTEGER NOT NULL, status INTEGER NOT NULL, ed2k TEXT NOT NULL, md5 TEXT "
                    + "DEFAULT NULL, sha1 TEXT DEFAULT NULL, tth TEXT DEFAULT NULL, crc32 TEXT DEFAULT NULL, "
                    + "size INTEGER NOT NULL, uid INTEGER NOT NULL, lid INTEGER NOT NULL, time TEXT "
                    + "NOT NULL DEFAULT (datetime('now')), avxml TEXT DEFAULT NULL, PRIMARY KEY (size, ed2k))");
            statement.executeUpdate("INSERT INTO utb (uid, name) VALUES (1, 'default')");
            statement.executeUpdate("INSERT INTO dtb (did, name) VALUES (1, '/tmp')");
            statement.executeUpdate("INSERT INTO ftb (fid, aid, eid, gid, state, size, ed2k, def_name, sublang, "
                    + "dublang) VALUES (1, 1, 1, 0, 0, 123, 'hash-v6', 'legacy.mkv', '', '')");
            statement.executeUpdate("INSERT INTO jtb (orig, name, did, fid, status, ed2k, size, uid, lid) VALUES "
                    + "('legacy.mkv', 'legacy.mkv', 1, 1, 16777217, 'hash-v6', 123, 1, 0)");
            statement.executeUpdate("INSERT INTO vtb (ver) VALUES (6)");
        }
    }

    private void createPreV4Database(Path dbPath) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE vtb (ver INTEGER NOT NULL)");
            statement.executeUpdate(
                    "CREATE TABLE atb (aid INTEGER NOT NULL, romaji TEXT NOT NULL, kanji TEXT DEFAULT NULL, "
                            + "english TEXT DEFAULT NULL, year INTEGER NOT NULL, episodes INTEGER NOT NULL, "
                            + "last_ep INTEGER NOT NULL, type TEXT NOT NULL, genre TEXT NOT NULL, img INTEGER "
                            + "DEFAULT 0, PRIMARY KEY (aid))");
            statement.executeUpdate(
                    "CREATE TABLE etb (eid INTEGER NOT NULL, english TEXT NOT NULL, kanji TEXT DEFAULT NULL, "
                            + "romaji TEXT DEFAULT NULL, number TEXT NOT NULL, PRIMARY KEY (eid))");
            statement.executeUpdate("CREATE TABLE gtb (gid INTEGER NOT NULL, name TEXT NOT NULL, short TEXT NOT NULL, "
                    + "PRIMARY KEY (gid))");
            // No `len` (added migrating to v4) or `ext` (added migrating to v5) columns yet.
            statement.executeUpdate(
                    "CREATE TABLE ftb (fid INTEGER NOT NULL, aid INTEGER NOT NULL, eid INTEGER NOT NULL, "
                            + "gid INTEGER NOT NULL, state INTEGER NOT NULL, size INTEGER NOT NULL, "
                            + "ed2k TEXT DEFAULT NULL, md5 TEXT DEFAULT NULL, "
                            + "sha1 TEXT DEFAULT NULL, crc32 TEXT DEFAULT NULL, ripsource TEXT DEFAULT NULL, "
                            + "quality TEXT DEFAULT NULL, audio TEXT DEFAULT NULL, video TEXT DEFAULT NULL, "
                            + "resolution TEXT DEFAULT NULL, def_name TEXT NOT NULL, time TEXT NOT NULL DEFAULT "
                            + "(datetime('now')), sublang TEXT NOT NULL, dublang TEXT NOT NULL, "
                            + "PRIMARY KEY (fid))");
            statement.executeUpdate("CREATE TABLE utb (uid INTEGER PRIMARY KEY, name TEXT NOT NULL)");
            statement.executeUpdate("CREATE TABLE dtb (did INTEGER PRIMARY KEY, name TEXT NOT NULL)");
            statement.executeUpdate("CREATE TABLE jtb (orig TEXT NOT NULL, name TEXT NOT NULL, did INTEGER NOT NULL, "
                    + "fid INTEGER NOT NULL, status INTEGER NOT NULL, ed2k TEXT NOT NULL, md5 TEXT "
                    + "DEFAULT NULL, sha1 TEXT DEFAULT NULL, tth TEXT DEFAULT NULL, crc32 TEXT DEFAULT NULL, "
                    + "size INTEGER NOT NULL, uid INTEGER NOT NULL, lid INTEGER NOT NULL, time TEXT "
                    + "NOT NULL DEFAULT (datetime('now')), avxml TEXT DEFAULT NULL, PRIMARY KEY (size, ed2k))");
            statement.executeUpdate("INSERT INTO utb (uid, name) VALUES (1, 'default')");
            statement.executeUpdate("INSERT INTO dtb (did, name) VALUES (1, '/tmp')");
            statement.executeUpdate("INSERT INTO ftb (fid, aid, eid, gid, state, size, ed2k, def_name, sublang, "
                    + "dublang) VALUES (1, 1, 1, 0, 0, 123, 'hash-prev4', 'legacy.mkv', '', '')");
            statement.executeUpdate("INSERT INTO jtb (orig, name, did, fid, status, ed2k, size, uid, lid) VALUES "
                    + "('legacy.mkv', 'legacy.mkv', 1, 1, 16777217, 'hash-prev4', 123, 1, 0)");
            statement.executeUpdate("INSERT INTO vtb (ver) VALUES (3)");
        }
    }

    private void createFutureVersionDatabase(Path dbPath, int version) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE vtb (ver INTEGER NOT NULL)");
            statement.executeUpdate("INSERT INTO vtb (ver) VALUES (" + version + ")");
        }
    }

    private static final class CapturingSQLiteDatabaseManager extends SQLiteDatabaseManager {
        private int warnedDetectedVersion = -1;
        private int warnedSupportedVersion = -1;

        @Override
        protected void showFutureSchemaWarning(int detectedVersion, int supportedVersion) {
            warnedDetectedVersion = detectedVersion;
            warnedSupportedVersion = supportedVersion;
        }
    }
}
