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

import epox.webaom.Job;
import epox.webaom.Options;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CliJobsTest {
    private static final String NARUTO_ED2K = "a448017aaf21d8525fc10ae87aa6729d";
    private static final String UNKNOWN_ED2K = "0123456789abcdef0123456789abcdef";

    @TempDir
    Path temporaryDirectory;

    private Path config;
    private Path database;
    private Path naruto;
    private Path vanished;

    @BeforeEach
    void setUp() throws Exception {
        database = temporaryDirectory.resolve("jobs.sqlite");
        config = temporaryDirectory.resolve("jobs-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + database);
        assertTrue(options.saveToFileUnchecked());
        Invocation created = invoke("db", "upgrade", "--yes", "--config", config.toString());
        assertEquals(0, created.exitCode(), created.err());

        Path library = Files.createDirectory(temporaryDirectory.resolve("library"));
        naruto = Files.writeString(library.resolve("Naruto - 07.mkv"), "abc");
        // Stored, but no longer on disk: moved by hand or deleted.
        vanished = temporaryDirectory.resolve("inbox").resolve("mystery.mkv");
        storeIdentifiedJob(naruto, NARUTO_ED2K, 321);
        storeJob(vanished, UNKNOWN_ED2K, 0, Job.UNKNOWN, 0);
    }

    @Test
    void listShowsEveryStoredJobWithItsIdStatusAndPath() {
        Invocation table = jobs("list");

        assertEquals(0, table.exitCode(), table.err());
        String narutoLine = lineContaining(table.out(), NARUTO_ED2K);
        assertTrue(narutoLine.contains("identified"), narutoLine);
        assertTrue(narutoLine.contains(naruto.toString()), narutoLine);
        String unknownLine = lineContaining(table.out(), UNKNOWN_ED2K);
        assertTrue(unknownLine.contains("unknown"), unknownLine);
        assertTrue(unknownLine.contains(vanished.toString()), unknownLine);
        assertTrue(unknownLine.contains("missing"), unknownLine);

        Invocation json = jobs("list", "--format", "json");

        assertEquals(0, json.exitCode(), json.err());
        assertTrue(json.out().startsWith("[{"), json.out());
        assertTrue(json.out().contains("\"id\":\"" + NARUTO_ED2K + "\""), json.out());
        assertTrue(json.out().contains("\"status\":\"identified\""), json.out());
        assertTrue(json.out().contains("\"status\":\"unknown\""), json.out());
        assertTrue(json.out().contains("\"missing\":true"), json.out());
        assertTrue(json.out().contains("\"missing\":false"), json.out());
    }

    @Test
    void listFiltersByStatusAnimeTitleAndMissingFiles() {
        Invocation unknown = jobs("list", "--status", "unknown");
        assertEquals(0, unknown.exitCode(), unknown.err());
        assertTrue(unknown.out().contains(UNKNOWN_ED2K), unknown.out());
        assertFalse(unknown.out().contains(NARUTO_ED2K), unknown.out());

        Invocation anime = jobs("list", "--anime", "naru.o");
        assertEquals(0, anime.exitCode(), anime.err());
        assertTrue(anime.out().contains(NARUTO_ED2K), anime.out());
        assertFalse(anime.out().contains(UNKNOWN_ED2K), anime.out());

        Invocation missing = jobs("list", "--missing");
        assertEquals(0, missing.exitCode(), missing.err());
        assertTrue(missing.out().contains(UNKNOWN_ED2K), missing.out());
        assertFalse(missing.out().contains(NARUTO_ED2K), missing.out());

        Invocation none = jobs("list", "--missing", "--status", "identified", "--format", "json");
        assertEquals(0, none.exitCode(), none.err());
        assertEquals("[]", none.out().strip());
    }

    @Test
    void anInvalidAnimePatternIsAUsageError() {
        Invocation invocation = jobs("list", "--anime", "(unclosed");

        assertEquals(2, invocation.exitCode());
        assertTrue(invocation.err().contains("--anime"), invocation.err());
        assertTrue(invocation.out().isEmpty(), invocation.out());
    }

    @Test
    void aFailedMylistAddStillHasMetadataAndAppearsInTheFailedJobs() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE jtb SET lid=0, status=" + Job.FAILED + " WHERE fid=444");
        }

        Invocation failed = jobs("list", "--status", "failed", "--format", "json");
        assertEquals(0, failed.exitCode(), failed.err());
        assertTrue(failed.out().contains("\"status\":\"failed\""), failed.out());
        assertTrue(failed.out().contains("\"fileId\":444"), failed.out());
        assertTrue(failed.out().contains("Naruto"), failed.out());
        assertFalse(jobs("list", "--status", "identified").out().contains(NARUTO_ED2K));
    }

    @Test
    void showAndForgetRequireAnIdWhenSeveralJobsShareAPath() throws Exception {
        storeAmbiguousPath();

        for (String action : new String[] {"show", "forget"}) {
            Invocation ambiguous = jobs(action, naruto.toString());
            assertTrue(ambiguous.exitCode() != 0, action);
            assertTrue(ambiguous.err().contains(NARUTO_ED2K), ambiguous.err());
            assertTrue(ambiguous.err().contains(UNKNOWN_ED2K), ambiguous.err());
        }
        assertEquals(0, jobs("show", NARUTO_ED2K).exitCode());
        assertEquals(0, jobs("forget", UNKNOWN_ED2K).exitCode());
        assertTrue(jobs("show", naruto.toString()).out().contains(NARUTO_ED2K));
    }

    @Test
    void statusCannotTrustTwoStoredHashesForTheSameFileAndTimestamp() throws Exception {
        storeAmbiguousPath();

        Invocation status =
                invoke("mylist", "status", naruto.toString(), "--format", "json", "--config", config.toString());

        assertEquals(0, status.exitCode(), status.err());
        assertTrue(status.out().contains("\"status\":\"not_cached\""), status.out());
        assertFalse(status.out().contains("\"anidb\""), status.out());
    }

    private void storeAmbiguousPath() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("UPDATE jtb SET did=(SELECT did FROM jtb WHERE fid=444), "
                    + "name=(SELECT name FROM jtb WHERE fid=444), mtime="
                    + naruto.toFile().lastModified());
        }
    }

    @Test
    void showPrintsWhatTheInfoPaneShowsForAStoredPath() {
        Invocation invocation = jobs("show", naruto.toString());

        assertEquals(0, invocation.exitCode(), invocation.err());
        String out = invocation.out();
        assertTrue(out.contains(NARUTO_ED2K), out);
        assertTrue(out.contains("Naruto"), out);
        assertTrue(out.contains("Enter: Konohamaru"), out);
        assertTrue(out.contains("Anime-Koi"), out);
        assertTrue(out.contains("444"), out);
        assertTrue(out.contains("321"), out);
        assertTrue(out.contains("https://anidb.net/f444"), out);
        assertTrue(out.contains("https://anidb.net/a111"), out);
        assertTrue(out.contains("d41d8cd98f00b204e9800998ecf8427e"), out);
    }

    @Test
    void showFindsAFileThatIsNoLongerOnDiskByItsStoredPathOrId() {
        Invocation byPath = jobs("show", vanished.toString(), "--format", "json");

        assertEquals(0, byPath.exitCode(), byPath.err());
        assertTrue(byPath.out().contains("\"id\":\"" + UNKNOWN_ED2K + "\""), byPath.out());
        assertTrue(byPath.out().contains("\"missing\":true"), byPath.out());
        assertFalse(byPath.out().contains("\"anidb\""), byPath.out());

        Invocation byId = jobs("show", UNKNOWN_ED2K.substring(0, 10).toUpperCase());

        assertEquals(0, byId.exitCode(), byId.err());
        assertTrue(byId.out().contains(vanished.toString()), byId.out());
    }

    @Test
    void showGivesScriptsTheFullRecordInJson() {
        Invocation invocation = jobs("show", NARUTO_ED2K, "--format", "json");

        assertEquals(0, invocation.exitCode(), invocation.err());
        String out = invocation.out();
        assertTrue(out.contains("\"path\":\"" + CliOutput.escape(naruto.toString()) + "\""), out);
        assertTrue(out.contains("\"mylistId\":321"), out);
        assertTrue(out.contains("\"md5\":\"d41d8cd98f00b204e9800998ecf8427e\""), out);
        assertTrue(out.contains("\"anidb\":{\"file\":{\"id\":444"), out);
        assertTrue(out.contains("\"romaji\":\"Naruto\""), out);
    }

    @Test
    void showOfSomethingNeverStoredFailsAndSaysWhereToLook() {
        Invocation invocation =
                jobs("show", temporaryDirectory.resolve("never.mkv").toString());

        assertEquals(1, invocation.exitCode());
        assertTrue(invocation.err().contains("No stored job matches"), invocation.err());
        assertTrue(invocation.err().contains("jobs list"), invocation.err());
    }

    @Test
    void forgetRemovesTheJobFromTheListAndLeavesTheFileAlone() {
        Invocation forget = jobs("forget", naruto.toString());

        assertEquals(0, forget.exitCode(), forget.err());
        assertTrue(forget.out().contains(naruto.toString()), forget.out());
        assertTrue(Files.exists(naruto));
        Invocation list = jobs("list");
        assertFalse(list.out().contains(NARUTO_ED2K), list.out());
        assertTrue(list.out().contains(UNKNOWN_ED2K), list.out());
    }

    @Test
    void forgetKeepsTheIdentificationForTheAlternativeViewAsTheDesktopAppDoes() throws Exception {
        assertEquals(0, jobs("forget", NARUTO_ED2K).exitCode());

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery(
                        "select jobs_visible, alt_visible from jtb where ed2k='" + NARUTO_ED2K + "'")) {
            assertTrue(row.next());
            assertEquals(0, row.getInt(1));
            assertEquals(1, row.getInt(2));
        }
    }

    @Test
    void forgetForgetsWhatItFindsAndFailsForWhatItDoesNot() {
        Invocation forget = jobs("forget", vanished.toString(), "nothing-like-this.mkv");

        assertEquals(1, forget.exitCode());
        assertTrue(forget.err().contains("nothing-like-this.mkv"), forget.err());
        assertFalse(jobs("list").out().contains(UNKNOWN_ED2K));
    }

    @Test
    void withNoDatabaseYetTheReadingCommandsReportNothingStoredAndCreateNoDatabase() throws Exception {
        Path absent = temporaryDirectory.resolve("not-yet").resolve("webaom.sqlite");
        Path freshConfig = temporaryDirectory.resolve("fresh-config");
        Options options = new Options(freshConfig);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + absent);
        assertTrue(options.saveToFileUnchecked());
        String configFlag = freshConfig.toString();

        Invocation list = invoke("jobs", "list", "--format", "json", "--config", configFlag);
        Invocation show = invoke("jobs", "show", naruto.toString(), "--config", configFlag);
        Invocation forget = invoke("jobs", "forget", naruto.toString(), "--config", configFlag);
        Invocation status = invoke("mylist", "status", naruto.toString(), "--format", "json", "--config", configFlag);

        assertEquals(0, list.exitCode(), list.err());
        assertEquals("[]", list.out().strip());
        assertEquals(1, show.exitCode(), show.err());
        assertTrue(show.err().contains("No stored job matches"), show.err());
        assertEquals(1, forget.exitCode(), forget.err());
        assertTrue(forget.err().contains("No stored job matches"), forget.err());
        assertEquals(0, status.exitCode(), status.err());
        assertTrue(status.out().contains("\"status\":\"not_cached\""), status.out());
        assertFalse(Files.exists(absent.getParent()), "the reading commands created " + absent.getParent());
    }

    @ParameterizedTest
    @ValueSource(ints = {4, 6, 8})
    void theReadingCommandsReadAnOlderSchemaWithoutUpgradingIt(int version) throws Exception {
        downgradeTo(version);
        Path unseen = Files.writeString(
                Files.createDirectory(temporaryDirectory.resolve("unseen")).resolve("unseen.mkv"), "new");
        int directories = count("select count(*) from dtb");

        Invocation list = jobs("list", "--format", "json");
        Invocation show = jobs("show", NARUTO_ED2K);
        Invocation status = invoke(
                "mylist",
                "status",
                naruto.toString(),
                unseen.toString(),
                "--format",
                "json",
                "--config",
                config.toString());

        assertEquals(0, list.exitCode(), list.err());
        assertTrue(list.out().contains("\"id\":\"" + NARUTO_ED2K + "\""), list.out());
        assertTrue(list.out().contains("\"id\":\"" + UNKNOWN_ED2K + "\""), list.out());
        assertEquals(0, show.exitCode(), show.err());
        assertTrue(show.out().contains("Enter: Konohamaru"), show.out());
        assertEquals(0, status.exitCode(), status.err());
        assertTrue(status.out().contains("\"status\":\"mylist_present\""), status.out());
        assertTrue(status.out().contains("\"status\":\"not_cached\""), status.out());
        assertEquals(version, schemaVersion());
        assertEquals(directories, count("select count(*) from dtb"), "a reading command stored a directory");
    }

    @Test
    void aDatabaseMissingARequiredColumnIsUnhealthyAndStatusDoesNotInventCacheMisses() throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("ALTER TABLE jtb DROP COLUMN mtime");
        }

        Invocation status =
                invoke("mylist", "status", naruto.toString(), "--format", "json", "--config", config.toString());
        Invocation doctor = invoke("doctor", "--config", config.toString(), "--format", "json");
        assertEquals(4, status.exitCode(), status.err());
        assertFalse(status.out().contains("not_cached"), status.out());
        assertTrue(status.err().contains("mtime"), status.err());
        assertEquals(1, doctor.exitCode(), doctor.err());
        assertTrue(doctor.out().contains("\"check\":\"database\",\"ok\":false"), doctor.out());
        assertTrue(doctor.out().contains("mtime"), doctor.out());
        assertEquals(9, schemaVersion());
    }

    @Test
    void aQueryFailureAfterOpeningCannotBecomeANotCachedStatus() throws Exception {
        try (CliApplication application = CliApplication.open(config, false)) {
            application.openDatabaseForReading();
            try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                    Statement statement = connection.createStatement()) {
                statement.executeUpdate("DROP TABLE dtb");
            }

            PrintWriter discard = new PrintWriter(new StringWriter());
            CliException failure = assertThrows(
                    CliException.class,
                    () -> application.mylist(
                            List.of(naruto),
                            CliApplication.MylistAction.STATUS,
                            CliApplication.MylistOverrides.none(),
                            new CliOutput(discard, discard, CliOutput.Format.JSON, true, false)));
            assertEquals(4, failure.exitCode());
            assertTrue(failure.getMessage().contains("database"), failure.getMessage());
        }
    }

    @Test
    void previewExplainsTheUpgradeWhenItCachesAVerifiedLegacyHash() throws Exception {
        downgradeTo(8);
        Invocation preview =
                invoke("process", "--dry-run", naruto.toString(), "--no-mylist", "--config", config.toString());

        assertEquals(0, preview.exitCode(), preview.err());
        assertTrue(preview.err().contains("cache"), preview.err());
        assertTrue(preview.err().contains("older versions"), preview.err());
        assertEquals(9, schemaVersion());
    }

    @Test
    void forgetUpgradesAnOlderSchemaAsTheOtherCommandsThatWriteDo() throws Exception {
        downgradeTo(8);

        Invocation forget = jobs("forget", NARUTO_ED2K);

        assertEquals(0, forget.exitCode(), forget.err());
        assertEquals(9, schemaVersion());
    }

    @Test
    void anIdentifyThatStopsBeforeAForgottenJobLeavesItForgotten() throws Exception {
        assertEquals(0, jobs("forget", NARUTO_ED2K).exitCode());
        Path unseen = Files.writeString(naruto.getParent().resolve("unseen.mkv"), "new content");

        // No login: the run stops after loading every file's job and before processing any of them.
        Invocation identify = invoke("identify", unseen.toString(), naruto.toString(), "--config", config.toString());

        assertEquals(4, identify.exitCode(), identify.err());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery(
                        "select jobs_visible, alt_visible from jtb where ed2k='" + NARUTO_ED2K + "'")) {
            assertTrue(row.next());
            assertEquals(0, row.getInt(1));
            assertEquals(1, row.getInt(2));
        }
    }

    private Invocation jobs(String... arguments) {
        String[] full = new String[arguments.length + 3];
        full[0] = "jobs";
        System.arraycopy(arguments, 0, full, 1, arguments.length);
        full[arguments.length + 1] = "--config";
        full[arguments.length + 2] = config.toString();
        return invoke(full);
    }

    private void storeIdentifiedJob(Path file, String ed2k, int mylistId) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO atb (aid, romaji, kanji, english, year, episodes, last_ep, type, "
                    + "genre) VALUES (111, 'Naruto', 'ナルト', 'Naruto', 2002, 220, 220, 'TV Series', 'Action')");
            statement.executeUpdate("INSERT INTO etb (eid, english, number) VALUES (222, 'Enter: Konohamaru!', '7')");
            statement.executeUpdate("INSERT INTO gtb (gid, name, short) VALUES (333, 'Anime-Koi', 'Koi')");
            statement.executeUpdate("INSERT INTO ftb (fid, aid, eid, gid, state, size, len, ed2k, md5, sha1, crc32, "
                    + "ripsource, quality, audio, video, resolution, def_name, sublang, dublang, ext) VALUES (444, "
                    + "111, 222, 333, 1, 3, 1420, '" + ed2k + "', 'd41d8cd98f00b204e9800998ecf8427e', NULL, "
                    + "'352441c2', 'DVD', 'high', 'AAC', 'H264/AVC', '640x480', 'Naruto - 07.mkv', 'english', "
                    + "'japanese', 'mkv')");
        }
        storeJob(file, ed2k, 444, Job.FINISHED, mylistId);
    }

    private void storeJob(Path file, String ed2k, int fileId, int status, int mylistId) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database)) {
            int directoryId;
            try (PreparedStatement insert = connection.prepareStatement("INSERT INTO dtb (name) VALUES (?)")) {
                insert.setString(1, file.getParent().toString());
                insert.executeUpdate();
            }
            try (PreparedStatement select = connection.prepareStatement("SELECT did FROM dtb WHERE name=?")) {
                select.setString(1, file.getParent().toString());
                try (ResultSet row = select.executeQuery()) {
                    assertTrue(row.next());
                    directoryId = row.getInt(1);
                }
            }
            try (PreparedStatement insert = connection.prepareStatement(
                    "INSERT INTO jtb (orig, name, did, fid, status, ed2k, md5, size, uid, lid) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, 3, 1, ?)")) {
                insert.setString(1, file.getFileName().toString());
                insert.setString(2, file.getFileName().toString());
                insert.setInt(3, directoryId);
                insert.setInt(4, fileId);
                insert.setInt(5, status);
                insert.setString(6, ed2k);
                insert.setString(7, fileId > 0 ? "d41d8cd98f00b204e9800998ecf8427e" : null);
                insert.setInt(8, mylistId);
                insert.executeUpdate();
            }
        }
    }

    /** Takes the database back to {@code version} by dropping what the later migrations added. */
    private void downgradeTo(int version) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement()) {
            if (version < 9) {
                statement.executeUpdate("ALTER TABLE jtb DROP COLUMN mtime");
            }
            if (version < 8) {
                statement.executeUpdate("ALTER TABLE jtb DROP COLUMN remote_uri");
            }
            if (version < 7) {
                statement.executeUpdate("ALTER TABLE jtb DROP COLUMN jobs_visible");
                statement.executeUpdate("ALTER TABLE jtb DROP COLUMN alt_visible");
            }
            if (version < 5) {
                statement.executeUpdate("ALTER TABLE ftb DROP COLUMN ext");
            }
            statement.executeUpdate("UPDATE vtb SET ver=" + version);
        }
    }

    private int schemaVersion() throws Exception {
        return count("select ver from vtb");
    }

    private int count(String sql) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement();
                ResultSet row = statement.executeQuery(sql)) {
            assertTrue(row.next());
            return row.getInt(1);
        }
    }

    private static String lineContaining(String text, String fragment) {
        return text.lines().filter(line -> line.contains(fragment)).findFirst().orElse("");
    }

    private static Invocation invoke(String... arguments) {
        StringWriter outBuffer = new StringWriter();
        StringWriter errBuffer = new StringWriter();
        int exitCode = Cli.execute(new PrintWriter(outBuffer, true), new PrintWriter(errBuffer, true), arguments);
        return new Invocation(exitCode, outBuffer.toString(), errBuffer.toString());
    }

    private record Invocation(int exitCode, String out, String err) {}
}
