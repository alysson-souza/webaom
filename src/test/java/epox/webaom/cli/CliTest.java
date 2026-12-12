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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import epox.webaom.AppContext;
import epox.webaom.FileHandler;
import epox.webaom.Options;
import epox.webaom.Rules;
import epox.webaom.data.MylistStates;
import epox.webaom.net.AniDBConnection;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class CliTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void rootHelpPresentsUserGoalCommands() {
        Invocation invocation = invoke("--help");

        assertEquals(0, invocation.exitCode());
        assertTrue(invocation.out().contains("process"));
        assertTrue(invocation.out().contains("identify"));
        assertTrue(invocation.out().contains("rename"));
        assertTrue(invocation.out().contains("mylist"));
        assertTrue(invocation.out().contains("rules"));
    }

    @Test
    void noArgumentsShowCliUsageWithoutLaunchingSwing() {
        Invocation invocation = invoke();

        assertEquals(0, invocation.exitCode());
        assertTrue(invocation.out().contains("Usage: webaom"));
        assertNull(AppContext.gui);
    }

    @Test
    void missingFileArgumentsReturnUsageExitCode() {
        Invocation invocation = invoke("identify");

        assertEquals(2, invocation.exitCode());
        assertTrue(invocation.err().contains("Missing required parameter"));
    }

    @Test
    void wrappedCommandFailuresPreserveTheirExitCode() {
        Path missing = temporaryDirectory.resolve("missing.mkv");

        Invocation invocation = invoke("hash", missing.toString());

        assertEquals(2, invocation.exitCode());
        assertTrue(invocation.err().contains("Path does not exist"));
    }

    @Test
    void hashRunsHeadlesslyAndSupportsJson() throws Exception {
        Path file = temporaryDirectory.resolve("sample.mkv");
        Files.writeString(file, "abc");
        Path config = temporaryDirectory.resolve("missing-config");

        Invocation invocation = invoke("hash", file.toString(), "--config", config.toString(), "--format", "json");

        assertEquals(0, invocation.exitCode());
        assertTrue(invocation.out().contains("\"status\":\"hashed\""));
        assertTrue(invocation.out().contains("\"ed2k\":\"a448017aaf21d8525fc10ae87aa6729d\""));
        assertTrue(Files.notExists(config));
        assertNull(AppContext.gui);
    }

    @Test
    void withoutATerminalProgressIsAPhaseLineNotALinePerFile() throws Exception {
        Path inbox = Files.createDirectory(temporaryDirectory.resolve("progress inbox"));
        Files.writeString(inbox.resolve("one.mkv"), "abc");
        Files.writeString(inbox.resolve("two.mkv"), "def");
        Path config = temporaryDirectory.resolve("progress-config");

        Invocation invocation = invoke("hash", inbox.toString(), "--config", config.toString());

        assertEquals(0, invocation.exitCode());
        assertTrue(invocation.err().contains("Hashing 2 files."), invocation.err());
        assertFalse(invocation.err().contains("one.mkv"), invocation.err());
        assertFalse(invocation.err().replace(System.lineSeparator(), "\n").contains("\r"), invocation.err());
    }

    @Test
    void jsonRemainsPlainWhenTerminalStylingIsForced() throws Exception {
        Path file = Files.writeString(temporaryDirectory.resolve("styled-json.mkv"), "abc");
        Path config = temporaryDirectory.resolve("styled-json-config");

        Invocation invocation = invoke(
                "hash",
                file.toString(),
                "--config",
                config.toString(),
                "--format=json",
                "--color=always",
                "--hyperlinks=always");

        assertEquals(0, invocation.exitCode());
        assertTrue(invocation.out().startsWith("[{"));
        assertFalse(invocation.out().contains("\u001B"));
    }

    @Test
    void existingMalformedConfigFailsClosedWithoutBeingOverwritten() throws Exception {
        Path file = Files.writeString(temporaryDirectory.resolve("sample.mkv"), "abc");
        Path config = Files.writeString(temporaryDirectory.resolve("broken-config"), "not a WebAOM config");

        Invocation invocation = invoke("hash", file.toString(), "--config", config.toString(), "--format", "json");

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.out().isEmpty());
        assertTrue(invocation.err().contains("Could not load WebAOM configuration"));
        assertEquals("not a WebAOM config", Files.readString(config));
    }

    @Test
    void nestedHelpShowsMylistOverrides() {
        Invocation invocation = invoke("mylist", "add", "--help");

        assertEquals(0, invocation.exitCode());
        assertTrue(invocation.out().contains("--[no-]watched"));
        assertTrue(invocation.out().contains("--state"));
        assertTrue(invocation.out().contains("--storage"));
    }

    @Test
    void helpColorCanBeForcedAndNoColorWins() {
        Invocation colored = invoke("--color=always", "--help");
        Invocation disabled = invoke("--color=always", "--no-color", "--help");

        assertTrue(colored.out().contains("\u001B["));
        assertFalse(disabled.out().contains("\u001B["));
    }

    @Test
    void stylingOptionsAfterOptionTerminatorArePositionalArguments() {
        Invocation invocation = invoke("config", "show", "--", "--color=always");

        assertEquals(2, invocation.exitCode());
        assertFalse(invocation.err().contains("\u001B"));
    }

    @Test
    void hyperlinksCanBeForcedForConfigurationPaths() {
        Path config = temporaryDirectory.resolve("linked config");

        Invocation invocation =
                invoke("config", "path", "--config", config.toString(), "--color=never", "--hyperlinks=always");

        assertEquals(0, invocation.exitCode());
        assertTrue(invocation
                .out()
                .contains("\u001B]8;;"
                        + config.toAbsolutePath().normalize().toUri().toASCIIString()));
    }

    @Test
    void formatIsOnlyAcceptedByCommandsThatPrintData() {
        for (String[] command : new String[][] {
            {"identify"}, {"doctor"}, {"config", "show"}, {"config", "path"}, {"rules", "show"}, {"rules", "check"}
        }) {
            List<String> help = new java.util.ArrayList<>(List.of(command));
            help.add("--help");
            assertTrue(invoke(help.toArray(String[]::new)).out().contains("--format"), String.join(" ", command));
        }
        Invocation unsupported = invoke("rules", "set", "--format", "json", "rules.conf");

        assertEquals(2, unsupported.exitCode());
        assertTrue(unsupported.err().contains("Unknown options"));
    }

    @Test
    void doctorWritesOneObjectPerCheck() {
        Path config = temporaryDirectory.resolve("doctor-format-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:oracle:thin:alice/secret@db.example:1521/webaom");
        assertTrue(options.saveToFileUnchecked());

        Invocation jsonl = invoke("doctor", "--config", config.toString(), "--format", "jsonl");
        Invocation json = invoke("doctor", "--config", config.toString(), "--format", "json");

        assertEquals(1, jsonl.exitCode());
        List<String> lines = jsonl.out().lines().toList();
        assertEquals(3, lines.size(), jsonl.out());
        assertEquals(
                "{\"check\":\"configuration\",\"ok\":true,\"message\":\"" + CliOutput.escape(config.toString()) + "\"}",
                lines.get(0));
        assertTrue(lines.get(1).startsWith("{\"check\":\"database\",\"ok\":false,\"message\":\"Unsupported database"));
        assertTrue(lines.get(2).startsWith("{\"check\":\"credentials\",\"ok\":false,"));
        assertFalse(jsonl.out().contains("alice"));
        assertEquals(1, json.exitCode());
        assertEquals("[" + String.join(",", lines) + "]", json.out().trim());
    }

    @Test
    void configShowAndPathWriteOneObjectPerSetting() {
        Path config = temporaryDirectory.resolve("config-format-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:postgresql://db.example/webaom?user=alice");
        options.setBoolean(Options.BOOL_AUTO_RENAME, true);
        options.setBoolean(Options.BOOL_ADD_FILE, false);
        assertTrue(options.saveToFileUnchecked());

        Invocation show = invoke("config", "show", "--config", config.toString(), "--format", "jsonl");
        Invocation path = invoke("config", "path", "--config", config.toString(), "--format", "json");

        assertEquals(0, show.exitCode());
        assertEquals(
                List.of(
                        "{\"key\":\"configuration\",\"value\":\"" + CliOutput.escape(config.toString()) + "\"}",
                        "{\"key\":\"rules\",\"value\":\"rename: no active rename rules | move: none\"}",
                        "{\"key\":\"anidb.host\",\"value\":\"api.anidb.net\"}",
                        "{\"key\":\"rename.auto\",\"value\":true}",
                        "{\"key\":\"mylist.add\",\"value\":false}",
                        "{\"key\":\"database\",\"value\":\"jdbc:postgresql://db.example/webaom?user=<redacted>\"}"),
                show.out().lines().toList());
        assertEquals(0, path.exitCode());
        assertEquals(
                "[{\"key\":\"configuration\",\"value\":\"" + CliOutput.escape(config.toString()) + "\"},"
                        + "{\"key\":\"database\",\"value\":\"jdbc:postgresql://db.example/webaom?user=<redacted>\"}]",
                path.out().trim());
    }

    @Test
    void configShowNamesTheActiveRulesWithoutPrintingThem() throws Exception {
        Path config = temporaryDirectory.resolve("config-show-rules-config");
        Path rules = Files.writeString(
                temporaryDirectory.resolve("custom.conf"),
                "[rename]\nDO ADD '%ann'\nDO ADD ' - %enr'\n[move]\n# keep files here\n");
        assertEquals(
                0,
                invoke("rules", "set", rules.toString(), "--config", config.toString())
                        .exitCode());

        Invocation show = invoke("config", "show", "--config", config.toString());

        assertEquals(0, show.exitCode(), show.err());
        List<String> lines = show.out().lines().toList();
        assertTrue(lines.get(0).startsWith("Configuration:"), show.out());
        assertEquals("Rules: rename: custom (2 lines) | move: none", lines.get(1));
        Invocation fresh = invoke(
                "config",
                "show",
                "--config",
                temporaryDirectory.resolve("fresh-config").toString(),
                "--format",
                "jsonl");
        assertTrue(
                fresh.out().contains("{\"key\":\"rules\",\"value\":\"rename: no active rename rules | move: none\"}"),
                fresh.out());
    }

    @Test
    void rulesCheckWritesOneObjectPerProblem() throws Exception {
        Path invalid = Files.writeString(
                temporaryDirectory.resolve("two-problems.conf"), "[rename]\nIF A(Test) ADD 'bad'\nDO BOGUS\n");
        Path valid = Files.writeString(temporaryDirectory.resolve("valid.conf"), "[rename]\nDO ADD %eng\n");

        Invocation problems = invoke("rules", "check", invalid.toString(), "--format", "jsonl");
        Invocation array = invoke("rules", "check", invalid.toString(), "--format", "json");
        Invocation clean = invoke("rules", "check", valid.toString(), "--format", "json");
        Invocation cleanLines = invoke("rules", "check", valid.toString(), "--format", "jsonl");

        assertEquals(1, problems.exitCode());
        assertEquals(
                List.of(
                        "{\"line\":2,\"column\":21,\"message\":\"conditional rule is missing DO\"}",
                        "{\"line\":3,\"column\":1,\"message\":\"unsupported operation\"}"),
                problems.out().lines().toList());
        assertTrue(problems.err().contains("Rules are invalid"), problems.err());
        assertEquals(1, array.exitCode());
        assertEquals(
                "[" + String.join(",", problems.out().lines().toList()) + "]",
                array.out().trim());
        assertEquals(0, clean.exitCode());
        assertEquals("[]", clean.out().trim());
        assertEquals(0, cleanLines.exitCode());
        assertTrue(cleanLines.out().isEmpty());
    }

    @Test
    void rulesShowWritesOneObjectPerSection() throws Exception {
        Path config = temporaryDirectory.resolve("rules-show-format-config");
        Path rules = Files.writeString(temporaryDirectory.resolve("show.conf"), "[rename]\nDO ADD %eng\n");
        assertEquals(
                0,
                invoke("rules", "set", rules.toString(), "--config", config.toString())
                        .exitCode());

        Invocation show = invoke("rules", "show", "--config", config.toString(), "--format", "jsonl");

        assertEquals(0, show.exitCode());
        assertEquals(
                List.of("{\"section\":\"rename\",\"rules\":\"DO ADD %eng\"}", "{\"section\":\"move\",\"rules\":\"\"}"),
                show.out().lines().toList());
    }

    @Test
    void rulesCheckReportsLineNumberAndPreservesUsageBoundary() throws Exception {
        Path rules = temporaryDirectory.resolve("invalid-rules.conf");
        Files.writeString(rules, "[rename]\nIF A(Test) ADD 'bad'\n");

        Invocation invocation = invoke("rules", "check", rules.toString());

        assertEquals(1, invocation.exitCode());
        assertTrue(invocation.err().contains("line 2"));
    }

    @Test
    void configCommandsUseConfiguredDatabaseAndRedactCredentials() {
        Path config = temporaryDirectory.resolve("config");
        Options options = new Options(config);
        options.setString(
                Options.STR_DATABASE_URL,
                "jdbc:postgresql://db.example/webaom?user=alice&password=correct-horse"
                        + "&sslpassword=tls-secret&clientCertificateKeyStorePassword=key-secret&ssl=true");
        assertTrue(options.saveToFileUnchecked());

        Invocation show = invoke("config", "show", "--config", config.toString());
        Invocation path = invoke("config", "path", "--config", config.toString());

        assertEquals(0, show.exitCode());
        assertEquals(0, path.exitCode());
        assertTrue(show.out().contains("user=<redacted>&password=<redacted>"));
        // The connection parser treats the entire remainder after &password= as the password.
        assertFalse(show.out().contains("sslpassword="));
        assertFalse(show.out().contains("clientCertificateKeyStorePassword="));
        assertTrue(path.out().contains("db.example/webaom"));
        assertFalse(show.out().contains("alice"));
        assertFalse(show.out().contains("correct-horse"));
        assertFalse(show.out().contains("tls-secret"));
        assertFalse(show.out().contains("key-secret"));
        assertFalse(path.out().contains("alice"));
        assertFalse(path.out().contains("correct-horse"));
        assertFalse(path.out().contains("tls-secret"));
        assertFalse(path.out().contains("key-secret"));
    }

    @Test
    void firstSavedCliConfigRetainsFreshApplicationDefaults() throws Exception {
        Path config = temporaryDirectory.resolve("first-cli-config");
        try (CliApplication application = CliApplication.open(config, false)) {
            assertTrue(application.options().saveToFileUnchecked());
        }

        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        FileHandler fileHandler = new FileHandler();
        fileHandler.loadOptions(loaded);
        Rules rules = new Rules();
        rules.loadFromOptions(loaded);

        assertEquals(AniDBConnection.DEFAULT_HOST, loaded.getString(Options.STR_HOST_URL));
        assertEquals(AniDBConnection.DEFAULT_REMOTE_PORT, loaded.getInteger(Options.INT_REMOTE_PORT));
        assertEquals(AniDBConnection.DEFAULT_LOCAL_PORT, loaded.getInteger(Options.INT_LOCAL_PORT));
        assertEquals(20, loaded.getInteger(Options.INT_TIMEOUT));
        assertEquals(4, loaded.getInteger(Options.INT_DATAGRAM_DELAY));
        assertEquals(MylistStates.LOCATION_HDD, loaded.getInteger(Options.INT_FILE_STATE));
        assertTrue(loaded.getBoolean(Options.BOOL_ADD_FILE));
        assertTrue(fileHandler.allowedExtensions.getSize() > 0);
        assertFalse(rules.getRenameRules().isBlank());
    }

    @Test
    void renameFailuresAlwaysShowTheirDetailInTableOutput() {
        Path source = temporaryDirectory.resolve("source.mkv").toAbsolutePath();
        CliFileResult result = new CliFileResult(source);
        result.target = temporaryDirectory.resolve("target.mkv").toAbsolutePath();
        result.status = CliFileResult.Status.FAILED;
        result.message = "Permission denied";
        StringWriter out = new StringWriter();

        new CliOutput(
                        new PrintWriter(out, true),
                        new PrintWriter(new StringWriter(), true),
                        CliOutput.Format.TABLE,
                        false,
                        false)
                .printResults(List.of(result), CliOutput.ResultView.RENAME_PREVIEW);

        assertTrue(out.toString().contains("Status: failed"));
        assertTrue(out.toString().contains("Detail: Permission denied"));
    }

    @Test
    void renamePreviewCountsOnlyTheChangesApplyWouldMake() {
        CliFileResult planned = new CliFileResult(temporaryDirectory.resolve("a.mkv"));
        planned.target = temporaryDirectory.resolve("b.mkv");
        planned.status = CliFileResult.Status.RENAME_PLANNED;
        planned.companionMoves.add(new CliFileResult.CompanionMove(
                temporaryDirectory.resolve("a.srt"), temporaryDirectory.resolve("b.srt")));
        CliFileResult refused = new CliFileResult(temporaryDirectory.resolve("c.mkv"));
        refused.target = temporaryDirectory.resolve("Season 1").resolve("c.mkv");
        refused.status = CliFileResult.Status.FAILED;

        assertEquals(2, Cli.plannedChangeCount(List.of(planned, refused)));
    }

    @Test
    void aSkippedRenameShowsWhyInTableOutput() {
        CliFileResult result = new CliFileResult(temporaryDirectory.resolve("ep07.mkv"));
        result.target = temporaryDirectory.resolve("Season 1").resolve("ep07.mkv");
        result.status = CliFileResult.Status.SKIPPED;
        result.message = "symlink can't be moved";
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();

        new CliOutput(new PrintWriter(out, true), new PrintWriter(err, true), CliOutput.Format.TABLE, false, false)
                .printResults(List.of(result), CliOutput.ResultView.RENAME_PREVIEW);

        assertTrue(out.toString().contains("skipped: symlink can't be moved"), out.toString());
        // The summary is not a result row; it goes to stderr in every format.
        assertTrue(err.toString().contains("0 failed"), err.toString());
    }

    @Test
    void renameOutputIncludesCompanionMovesInTableAndJson() {
        Path source = temporaryDirectory.resolve("episode.mkv").toAbsolutePath();
        Path target = temporaryDirectory.resolve("Anime - 01.mkv").toAbsolutePath();
        CliFileResult result = new CliFileResult(source);
        result.target = target;
        result.status = CliFileResult.Status.RENAME_PLANNED;
        result.companionMoves.add(new CliFileResult.CompanionMove(
                temporaryDirectory.resolve("episode.en.srt").toAbsolutePath(),
                temporaryDirectory.resolve("Anime - 01.en.srt").toAbsolutePath()));
        StringWriter table = new StringWriter();
        StringWriter json = new StringWriter();

        new CliOutput(
                        new PrintWriter(table, true),
                        new PrintWriter(new StringWriter(), true),
                        CliOutput.Format.TABLE,
                        false,
                        false)
                .printResults(List.of(result), CliOutput.ResultView.RENAME_PREVIEW);
        new CliOutput(
                        new PrintWriter(json, true),
                        new PrintWriter(new StringWriter(), true),
                        CliOutput.Format.JSON,
                        false,
                        false)
                .printResults(List.of(result), CliOutput.ResultView.RENAME_PREVIEW);

        assertTrue(table.toString().contains("Companion:"));
        assertTrue(table.toString().contains("episode.en.srt"));
        assertTrue(json.toString().contains("\"companions\":["));
        assertTrue(json.toString().contains("Anime - 01.en.srt"));
    }

    @Test
    void structuredOutputDistinguishesACompletedActionFromFailedDatabasePersistence() {
        Path source = temporaryDirectory.resolve("episode.mkv").toAbsolutePath();
        Path target = temporaryDirectory.resolve("Anime - 01.mkv").toAbsolutePath();
        CliFileResult result = new CliFileResult(source);
        result.target = target;
        result.status = CliFileResult.Status.RENAMED;
        result.applied = true;
        CliApplication.recordPersistenceResult(result, false);
        StringWriter json = new StringWriter();

        new CliOutput(
                        new PrintWriter(json, true),
                        new PrintWriter(new StringWriter(), true),
                        CliOutput.Format.JSON,
                        false,
                        false)
                .printResults(List.of(result), CliOutput.ResultView.RENAME_PREVIEW);

        assertTrue(result.failed());
        assertTrue(json.toString().contains("\"status\":\"renamed\""));
        assertTrue(json.toString().contains("\"applied\":true"));
        assertTrue(json.toString().contains("\"databasePersisted\":false"));
    }

    @Test
    void identifyReportsMissingCredentialsAsSomethingTheUserMustFix() throws Exception {
        Path file = Files.writeString(temporaryDirectory.resolve("sample.unknown"), "abc");
        Path config = temporaryDirectory.resolve("identify config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + temporaryDirectory.resolve("identify.sqlite"));
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("identify", file.toString(), "--config", config.toString());

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("AniDB login required to identify these files."));
        assertTrue(invocation.err().contains("login --config \"" + config + "\""), invocation.err());
    }

    @Test
    void unreadableSavedCredentialsBlockOnlyCommandsThatNeedAniDB() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getenv("WEBAOM_USERNAME") == null && System.getenv("WEBAOM_PASSWORD") == null);
        Path file = Files.writeString(temporaryDirectory.resolve("sample.mkv"), "abc");
        Path config = temporaryDirectory.resolve("unreadable-credentials-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + temporaryDirectory.resolve("unreadable.sqlite"));
        options.setBoolean(Options.BOOL_STORE_PASSWORD, true);
        options.setString(Options.STR_USERNAME, "alice:NOTREADABLEUNDERANYKEY:");
        assertTrue(options.saveToFileUnchecked());
        try {
            Invocation hash = invoke("hash", file.toString(), "--config", config.toString());
            Invocation identify = invoke("identify", file.toString(), "--config", config.toString());

            assertEquals(0, hash.exitCode());
            assertEquals(4, identify.exitCode());
            assertTrue(identify.err()
                    .contains("Saved AniDB credentials can't be read on this machine (they were saved under a "
                            + "different system or OS version). Run `"
                            + LaunchedCommand.withArguments(List.of("login", "--config", config.toString()))
                            + "` to save them again."));
        } finally {
            AppContext.userPass.clear();
        }
    }

    @Test
    void credentialsSavedWithTheLegacyKeyAreSavedAgainWithTheNewKey() throws Exception {
        Path config = temporaryDirectory.resolve("legacy-credentials-config");
        Options options = new Options(config);
        options.setBoolean(Options.BOOL_STORE_PASSWORD, true);
        options.setString(Options.STR_USERNAME, epox.util.LegacyUserPassEncoding.encode("alice", "secret", "api-key"));
        options.setString(Options.STR_HOST_URL, "api.example.test");
        assertTrue(options.saveToFileUnchecked());
        try {
            assertEquals(
                    0, invoke("config", "path", "--config", config.toString()).exitCode());

            Options loaded = new Options(config);
            assertTrue(loaded.loadFromFileQuietly());
            epox.util.UserPass stored = new epox.util.UserPass(null, null, null);
            stored.set(loaded.getString(Options.STR_USERNAME));
            assertEquals("secret", stored.password);
            assertEquals("api-key", stored.apiKey);
            assertFalse(stored.decodedWithLegacyKey());
            assertEquals("api.example.test", loaded.getString(Options.STR_HOST_URL));
        } finally {
            AppContext.userPass.clear();
        }
    }

    @Test
    void unsupportedDatabaseUrlFailsWithoutDisclosingIt() throws Exception {
        Files.writeString(temporaryDirectory.resolve("video.mkv"), "episode");
        Path config = temporaryDirectory.resolve("unsupported-database-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:oracle:thin:alice/secret@db.example:1521/webaom");
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("identify", "--config", config.toString(), temporaryDirectory.toString());

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("Unsupported database type"));
        assertFalse(invocation.out().contains("alice"));
        assertFalse(invocation.out().contains("secret"));
        assertFalse(invocation.err().contains("alice"));
        assertFalse(invocation.err().contains("secret"));
    }

    @Test
    void doctorReportsThatNoDatabaseExistsYetWithoutCreatingOne() {
        Path absent = temporaryDirectory.resolve("doctor-not-yet").resolve("webaom.sqlite");
        Path config = temporaryDirectory.resolve("doctor-no-database-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + absent);
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("doctor", "--config", config.toString(), "--format", "jsonl");

        String databaseCheck = invocation
                .out()
                .lines()
                .filter(line -> line.startsWith("{\"check\":\"database\""))
                .findFirst()
                .orElseThrow();
        assertEquals(
                "{\"check\":\"database\",\"ok\":true,\"message\":\"none yet; it will be created at "
                        + CliOutput.escape(absent.toString()) + " when first needed\"}",
                databaseCheck);
        assertFalse(Files.exists(absent.getParent()), "doctor created " + absent.getParent());
    }

    @Test
    void doctorReportsDatabaseFailureInsteadOfAborting() {
        Path config = temporaryDirectory.resolve("doctor-unsupported-database-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:oracle:thin:alice/secret@db.example:1521/webaom");
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("doctor", "--config", config.toString());

        // The database check must be reported alongside the rest of the checklist rather than
        // aborting it; diagnosing that failure is what doctor exists for.
        assertEquals(1, invocation.exitCode());
        assertTrue(invocation.out().contains("Configuration:"));
        assertTrue(invocation.out().contains("Database: Unsupported database type"));
        assertTrue(invocation.out().contains("Credentials:"));
        assertFalse(invocation.out().contains("alice"));
        assertFalse(invocation.out().contains("secret"));
        assertFalse(invocation.err().contains("alice"));
        assertFalse(invocation.err().contains("secret"));
    }

    @Test
    void readingCommandsReportAFileThatIsNoDatabaseInsteadOfFindingNothingStored() throws Exception {
        Path config = temporaryDirectory.resolve("not-a-database-config");
        Path dbPath = Files.writeString(temporaryDirectory.resolve("notes.sqlite"), "notes\n".repeat(500));
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        Invocation doctor = invoke("doctor", "--config", config.toString(), "--format", "jsonl");
        Invocation jobs = invoke("jobs", "list", "--config", config.toString());

        String databaseCheck = doctor.out()
                .lines()
                .filter(line -> line.startsWith("{\"check\":\"database\""))
                .findFirst()
                .orElseThrow();
        assertTrue(databaseCheck.startsWith("{\"check\":\"database\",\"ok\":false,"), databaseCheck);
        assertTrue(databaseCheck.contains("not a database"), databaseCheck);
        assertNotEquals(0, jobs.exitCode(), jobs.out());
        assertTrue(jobs.err().contains("not a database"), jobs.err());
    }

    @Test
    void identifyRefusesUndeclinedLegacyDatabaseAndPointsToDbUpgrade() throws Exception {
        Files.writeString(temporaryDirectory.resolve("video.mkv"), "episode");
        Path config = temporaryDirectory.resolve("legacy-database-config");
        Path dbPath = temporaryDirectory.resolve("legacy.sqlite");
        createPreV4Database(dbPath);
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("identify", "--config", config.toString(), temporaryDirectory.toString());

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("must be upgraded"));
        assertTrue(invocation.err().contains("webaom db upgrade"));
        // AppContext.confirm prints its dialog body to stderr when there is no Swing component. A
        // terminal user must not be shown a question they have no way to answer.
        assertFalse(invocation.err().contains("Do you want to continue?"));
        assertFalse(invocation.err().contains("Warning:"));
    }

    @Test
    void readingCommandsStopOnAPreV4DatabaseWithoutUpgradingIt() throws Exception {
        Path config = temporaryDirectory.resolve("legacy-reading-config");
        Path dbPath = temporaryDirectory.resolve("legacy-reading.sqlite");
        createPreV4Database(dbPath);
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        for (String[] command :
                new String[][] {{"jobs", "list"}, {"jobs", "show", "legacy.mkv"}, {"mylist", "status"}}) {
            List<String> arguments = new java.util.ArrayList<>(List.of(command));
            arguments.addAll(List.of("--config", config.toString()));
            if (command[0].equals("mylist")) {
                arguments.add(temporaryDirectory.toString());
            }
            Invocation invocation = invoke(arguments.toArray(String[]::new));

            assertEquals(4, invocation.exitCode(), String.join(" ", command) + ": " + invocation.err());
            assertTrue(invocation.err().contains("must be upgraded"), invocation.err());
            assertTrue(invocation.err().contains("webaom db upgrade"), invocation.err());
        }
        assertEquals(3, schemaVersion(dbPath));
    }

    @Test
    void doctorReportsAnOlderSchemaWithoutUpgradingIt() throws Exception {
        Path config = temporaryDirectory.resolve("doctor-older-schema-config");
        Path dbPath = temporaryDirectory.resolve("doctor-older-schema.sqlite");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());
        assertEquals(0, invoke("db", "upgrade", "--config", config.toString()).exitCode());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("ALTER TABLE jtb DROP COLUMN mtime");
            statement.executeUpdate("UPDATE vtb SET ver=8");
        }

        Invocation invocation = invoke("doctor", "--config", config.toString(), "--format", "jsonl");

        String databaseCheck = invocation
                .out()
                .lines()
                .filter(line -> line.startsWith("{\"check\":\"database\""))
                .findFirst()
                .orElseThrow();
        assertTrue(databaseCheck.startsWith("{\"check\":\"database\",\"ok\":true,"), databaseCheck);
        assertTrue(databaseCheck.contains("schema version 8"), databaseCheck);
        assertTrue(databaseCheck.contains("version 9"), databaseCheck);
        assertTrue(databaseCheck.contains("will upgrade it"), databaseCheck);
        assertEquals(8, schemaVersion(dbPath));
    }

    @Test
    void aPreviewDoesNotUpgradeTheCacheWhenInputOrLoginIsMissing() throws Exception {
        Path config = processConfig("preview", false, true);
        Path database = temporaryDirectory.resolve("preview.sqlite");
        assertEquals(0, invoke("db", "upgrade", "--config", config.toString()).exitCode());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + database);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("ALTER TABLE jtb DROP COLUMN mtime");
            statement.executeUpdate("UPDATE vtb SET ver=8");
        }
        Path inbox = temporaryDirectory.resolve("inbox");
        Invocation missing = invoke("--config", config.toString(), "process", "--dry-run", inbox.toString());
        assertEquals(2, missing.exitCode(), missing.err());
        assertEquals(8, schemaVersion(database));

        Files.createDirectory(inbox);
        Invocation empty =
                invoke("--config", config.toString(), "process", "--dry-run", inbox.toString(), "--format", "json");
        assertEquals(0, empty.exitCode(), empty.err());
        assertEquals("[]", empty.out().trim());
        assertEquals(8, schemaVersion(database));

        Path file = Files.writeString(inbox.resolve("video.mkv"), "episode");
        Invocation preview = invoke("--config", config.toString(), "process", "--dry-run", file.toString());
        assertEquals(4, preview.exitCode(), preview.err());
        assertTrue(preview.err().contains("login required"), preview.err());
        assertEquals(8, schemaVersion(database));
    }

    @Test
    void futureSchemaDatabaseDoesNotLeakTheDesktopWarningDialog() throws Exception {
        Files.writeString(temporaryDirectory.resolve("video.mkv"), "episode");
        Path config = temporaryDirectory.resolve("future-leak-config");
        Path dbPath = temporaryDirectory.resolve("future-leak.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE vtb (ver INTEGER NOT NULL)");
            statement.executeUpdate("INSERT INTO vtb (ver) VALUES (99)");
        }
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("identify", "--config", config.toString(), temporaryDirectory.toString());

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("newer WebAOM version"));
        assertFalse(invocation.err().contains("Please update WebAOM."));
        assertFalse(invocation.err().contains("Warning:"));
    }

    @Test
    void dbUpgradeWithoutYesAndWithoutConsoleRefusesAndLeavesSchemaUntouched() throws Exception {
        Path config = temporaryDirectory.resolve("db-upgrade-no-console-config");
        Path dbPath = temporaryDirectory.resolve("no-console.sqlite");
        createPreV4Database(dbPath);
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("db", "upgrade", "--config", config.toString());

        // The database still needs an upgrade a person has to approve: exit 4, and every word of it on
        // stderr so `db upgrade > file` cannot swallow the reason.
        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("must be upgraded"));
        assertTrue(invocation.err().contains("--yes"));
        assertTrue(invocation.err().contains("nothing was changed"));
        assertTrue(invocation.out().isEmpty());
        assertEquals(3, schemaVersion(dbPath));
    }

    @Test
    void dbUpgradeInterruptCancelsAndLeavesSchemaUntouched() throws Exception {
        Path config = temporaryDirectory.resolve("db-upgrade-cancel-config");
        Path dbPath = temporaryDirectory.resolve("cancel.sqlite");
        createPreV4Database(dbPath);
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());
        FakeInput input = FakeInput.interruptAt(0);

        Invocation invocation = invokeInteractive(input, "db", "upgrade", "--config", config.toString());

        assertEquals(130, invocation.exitCode());
        assertTrue(invocation.err().contains("Database upgrade cancelled."));
        assertFalse(invocation.err().contains("Error:"));
        assertEquals(3, schemaVersion(dbPath));
        assertTrue(input.closed);
    }

    @Test
    void dbUpgradeWithYesMigratesPreV4DatabaseAndUnblocksOtherCommands() throws Exception {
        Path config = temporaryDirectory.resolve("db-upgrade-yes-config");
        Path dbPath = temporaryDirectory.resolve("upgrade-me.sqlite");
        createPreV4Database(dbPath);
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        Invocation upgrade = invoke("db", "upgrade", "--yes", "--config", config.toString());

        assertEquals(0, upgrade.exitCode());
        assertTrue(upgrade.err().contains("--yes"));
        assertTrue(upgrade.out().contains("up to date"));
        assertEquals(9, schemaVersion(dbPath));

        Invocation doctor = invoke("doctor", "--config", config.toString());
        assertTrue(doctor.out().contains("Database: ok"));
    }

    @Test
    void dbUpgradeOnFreshDatabaseSucceedsWithoutRequestingConsent() throws Exception {
        Path config = temporaryDirectory.resolve("db-upgrade-fresh-config");
        Path dbPath = temporaryDirectory.resolve("fresh.sqlite");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("db", "upgrade", "--config", config.toString());

        assertEquals(0, invocation.exitCode());
        assertFalse(invocation.err().contains("must be upgraded"));
        // Creating a database is not the same as upgrading one; saying "up to date" would imply an
        // existing database was inspected.
        assertTrue(invocation.out().contains("Created a new WebAOM database."));
        assertEquals(9, schemaVersion(dbPath));
    }

    @Test
    void dbUpgradeRefusesAncientSchemaEvenWithYes() throws Exception {
        Path config = temporaryDirectory.resolve("db-upgrade-ancient-config");
        Path dbPath = temporaryDirectory.resolve("ancient.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE mylist (lid INTEGER NOT NULL, state INTEGER NOT NULL)");
            statement.executeUpdate("INSERT INTO mylist (lid, state) VALUES (0, 1)");
        }
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("db", "upgrade", "--yes", "--config", config.toString());

        // A database that cannot be migrated at all needs the user to act: exit 4, matching what every
        // other command returns for an unusable database.
        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("predates WebAOM's migrations and cannot be upgraded"));
        assertTrue(invocation.out().isEmpty());
    }

    @Test
    void dbUpgradeRefusesFutureSchemaEvenWithYes() throws Exception {
        Path config = temporaryDirectory.resolve("db-upgrade-future-config");
        Path dbPath = temporaryDirectory.resolve("future.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE vtb (ver INTEGER NOT NULL)");
            statement.executeUpdate("INSERT INTO vtb (ver) VALUES (99)");
        }
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + dbPath);
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("db", "upgrade", "--yes", "--config", config.toString());

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("newer WebAOM version"));
        assertTrue(invocation.out().isEmpty());
    }

    @Test
    void dbUpgradeReportsAnUnsupportedDatabaseUrlLikeEveryOtherCommand() {
        Path config = temporaryDirectory.resolve("db-upgrade-unsupported-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:oracle:thin:alice/secret@db.example:1521/webaom");
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke("db", "upgrade", "--yes", "--config", config.toString());

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("Unsupported database type"));
        assertFalse(invocation.err().contains("alice"));
        assertFalse(invocation.err().contains("secret"));
        assertTrue(invocation.out().isEmpty());
    }

    private static int schemaVersion(Path dbPath) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
                Statement statement = connection.createStatement();
                ResultSet rs = statement.executeQuery("select ver from vtb")) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private static void createPreV4Database(Path dbPath) throws Exception {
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

    @Test
    void windowsEditorCommandPreservesArgumentsAndQuotedExecutablePaths() throws Exception {
        Path rules = Path.of("C:\\Temp\\rules.conf");

        assertEquals(
                List.of("code", "--wait", rules.toString()),
                Cli.RulesEditCommand.windowsEditorCommand("code --wait", rules));
        assertEquals(
                List.of("C:\\Program Files\\Editor\\editor.exe", "--wait", rules.toString()),
                Cli.RulesEditCommand.windowsEditorCommand("\"C:\\Program Files\\Editor\\editor.exe\" --wait", rules));
    }

    @Test
    void rulesEditPreservesTheTemporaryFileWhenTheEditorFails() throws Exception {
        Path temporaryRules = temporaryDirectory.resolve("edited-rules.conf");
        Rules rules = new Rules();
        rules.setRenameRules("DO ADD 'original'");
        rules.setMoveRules("# none");
        CliApplication application = new CliApplication(
                new Options(temporaryDirectory.resolve("config")), rules, Set.of("mkv"), settings -> {
                    throw new AssertionError("Network access is not expected");
                });
        StringWriter out = new StringWriter();
        CliOutput output = new CliOutput(
                new PrintWriter(out, true),
                new PrintWriter(new StringWriter(), true),
                CliOutput.Format.TABLE,
                false,
                false);

        CliException exception = org.junit.jupiter.api.Assertions.assertThrows(
                CliException.class,
                () -> Cli.RulesEditCommand.editRules(application, output, temporaryRules, file -> {
                    Files.writeString(file, "[rename]\nDO ADD 'edited'\n");
                    throw new CliException("Editor exited with status 1.", 1);
                }));

        assertTrue(exception.getMessage().contains("was kept at " + temporaryRules));
        assertTrue(Files.exists(temporaryRules));
        assertTrue(Files.readString(temporaryRules).contains("edited"));
    }

    @Test
    void rulesEditKeepsTheEditedFileWhenTheRulesWereChangedElsewhereMeanwhile() throws Exception {
        Path config = temporaryDirectory.resolve("config");
        Options initial = new Options(config);
        initial.setString(Options.STR_RENAME_RULES, "DO ADD 'original'");
        initial.setString(Options.STR_MOVE_RULES, "# none");
        assertTrue(initial.saveToFileUnchecked());
        Options options = new Options(config);
        assertTrue(options.loadFromFileQuietly());
        Rules rules = new Rules();
        rules.loadFromOptions(options);
        CliApplication application = new CliApplication(options, rules, Set.of("mkv"), settings -> {
            throw new AssertionError("Network access is not expected");
        });
        Path temporaryRules = temporaryDirectory.resolve("edited-rules.conf");
        CliOutput output = new CliOutput(
                new PrintWriter(new StringWriter(), true),
                new PrintWriter(new StringWriter(), true),
                CliOutput.Format.TABLE,
                false,
                false);

        CliException exception = org.junit.jupiter.api.Assertions.assertThrows(
                CliException.class,
                () -> Cli.RulesEditCommand.editRules(application, output, temporaryRules, file -> {
                    Files.writeString(file, "[rename]\nDO ADD 'edited'\n");
                    Options elsewhere = new Options(config);
                    assertTrue(elsewhere.loadFromFileQuietly());
                    elsewhere.setString(Options.STR_RENAME_RULES, "DO ADD 'elsewhere'");
                    assertTrue(elsewhere.saveToFileUnchecked());
                }));

        assertEquals(4, exception.exitCode());
        assertTrue(exception.getMessage().contains("changed elsewhere"));
        assertTrue(exception.getMessage().contains("was kept at " + temporaryRules));
        assertTrue(Files.readString(temporaryRules).contains("edited"));
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("DO ADD 'elsewhere'", loaded.getString(Options.STR_RENAME_RULES));
    }

    @Test
    void rulesSetValidatesAndSavesARulesFileWithoutAnEditor() throws Exception {
        Path config = temporaryDirectory.resolve("rules-set-config");
        Options options = new Options(config);
        options.setString(Options.STR_HOST_URL, "api.example.test");
        assertTrue(options.saveToFileUnchecked());
        Path rules = Files.writeString(
                temporaryDirectory.resolve("rules.conf"), "[rename]\nDO ADD 'from-file'\n[move]\n# none\n");

        Invocation invocation = invoke("rules", "set", rules.toString(), "--config", config.toString());

        assertEquals(0, invocation.exitCode());
        assertTrue(invocation.out().contains("Rules saved."));
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("DO ADD 'from-file'", loaded.getString(Options.STR_RENAME_RULES));
        assertEquals("# none", loaded.getString(Options.STR_MOVE_RULES));
        assertEquals("api.example.test", loaded.getString(Options.STR_HOST_URL));
    }

    @Test
    void rulesSetReadsStandardInputForDash() throws Exception {
        Path config = temporaryDirectory.resolve("rules-set-stdin-config");

        Invocation invocation =
                invokeWithInput("[rename]\nDO ADD 'from-stdin'\n", "rules", "set", "-", "--config", config.toString());

        assertEquals(0, invocation.exitCode());
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("DO ADD 'from-stdin'", loaded.getString(Options.STR_RENAME_RULES));
    }

    @Test
    void rulesSetRejectsInvalidRulesAndKeepsTheSavedOnes() throws Exception {
        Path config = temporaryDirectory.resolve("rules-set-invalid-config");
        Options options = new Options(config);
        options.setString(Options.STR_RENAME_RULES, "DO ADD 'kept'");
        assertTrue(options.saveToFileUnchecked());
        byte[] before = Files.readAllBytes(config);
        Path rules =
                Files.writeString(temporaryDirectory.resolve("bad-rules.conf"), "[rename]\nIF A(Test) ADD 'bad'\n");

        Invocation invocation = invoke("rules", "set", rules.toString(), "--config", config.toString());

        assertEquals(1, invocation.exitCode());
        assertTrue(invocation.err().contains("line 2"));
        assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(config)));
    }

    @Test
    void loginStoresCredentialsFromFilesAndStandardInputWithoutATerminal() throws Exception {
        Path config = temporaryDirectory.resolve("login-files-config");
        Path passwordFile = Files.writeString(temporaryDirectory.resolve("anidb-password"), "pass word\n");
        try {
            Invocation invocation = invokeWithInput(
                    "api-key\n",
                    "login",
                    "--username",
                    "alice",
                    "--password-file",
                    passwordFile.toString(),
                    "--api-key-file",
                    "-",
                    "--no-verify",
                    "--config",
                    config.toString());

            assertEquals(0, invocation.exitCode());
            assertTrue(invocation.out().contains("Credentials saved for alice, not checked with AniDB."));
            assertFalse(invocation.out().contains("pass word"));
            Options loaded = new Options(config);
            assertTrue(loaded.loadFromFileQuietly());
            assertTrue(loaded.getBoolean(Options.BOOL_STORE_PASSWORD));
            epox.util.UserPass stored = new epox.util.UserPass(null, null, null);
            stored.set(loaded.getString(Options.STR_USERNAME));
            assertEquals("alice", stored.username);
            assertEquals("pass word", stored.password);
            assertEquals("api-key", stored.apiKey);
        } finally {
            AppContext.userPass.clear();
        }
    }

    @Test
    void loginAcceptsStandardInputForOnlyOneSecret() {
        Path config = temporaryDirectory.resolve("login-two-stdin-config");

        Invocation invocation = invokeWithInput(
                "secret\nkey\n",
                "login",
                "--username",
                "alice",
                "--password-file",
                "-",
                "--api-key-file",
                "-",
                "--config",
                config.toString());

        assertEquals(2, invocation.exitCode());
        assertTrue(invocation.err().contains("Only one of --password-file and --api-key-file can read standard input"));
        assertTrue(Files.notExists(config));
    }

    @Test
    void loginFromAPasswordFileWithoutAUsernameIsAUsageError() throws Exception {
        Path config = temporaryDirectory.resolve("login-no-username-config");
        Path passwordFile = Files.writeString(temporaryDirectory.resolve("password-only"), "secret");

        Invocation invocation =
                invoke("login", "--password-file", passwordFile.toString(), "--config", config.toString());

        assertEquals(2, invocation.exitCode());
        assertTrue(invocation.err().contains("--username"));
        assertTrue(Files.notExists(config));
    }

    @Test
    void loginInterruptsAtEveryPromptWithoutSavingPartialCredentials() throws Exception {
        for (int prompt = 0; prompt < 3; prompt++) {
            Path config = temporaryDirectory.resolve("login-cancel-" + prompt);
            Options options = new Options(config);
            options.setString(Options.STR_HOST_URL, "api.anidb.net");
            assertTrue(options.saveToFileUnchecked());
            byte[] before = Files.readAllBytes(config);
            FakeInput input = FakeInput.interruptAt(prompt);

            Invocation invocation = invokeInteractive(input, "login", "--config", config.toString());

            assertEquals(130, invocation.exitCode());
            assertTrue(invocation.err().contains("Login cancelled."));
            assertFalse(invocation.err().contains("Error:"));
            assertTrue(invocation.out().isEmpty());
            assertTrue(java.util.Arrays.equals(before, Files.readAllBytes(config)));
            assertTrue(input.closed);
        }
    }

    @Test
    void loginEndOfFileCancelsWithStatusOne() {
        Path config = temporaryDirectory.resolve("login-eof");
        FakeInput input = FakeInput.endOfFileAt(1);

        Invocation invocation = invokeInteractive(input, "login", "--config", config.toString());

        assertEquals(1, invocation.exitCode());
        assertTrue(invocation.err().contains("Login cancelled."));
        assertFalse(invocation.err().contains("Error:"));
        assertTrue(Files.notExists(config));
        assertTrue(input.closed);
    }

    @Test
    void loginThatCannotSaveTheConfigurationNeedsTheUserToAct() throws Exception {
        Path notADirectory = Files.writeString(temporaryDirectory.resolve("not-a-directory"), "file");
        Path config = notADirectory.resolve("config");
        FakeInput input = new FakeInput(-1, 0);

        Invocation invocation = invokeInteractive(input, "login", "--no-verify", "--config", config.toString());

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("Could not save the WebAOM configuration"));
    }

    @Test
    void aRunThatStopsEarlyStillWritesItsCompletedResultsAsOneJsonArray() {
        Path done = temporaryDirectory.resolve("done.mkv").toAbsolutePath();
        CliFileResult completed = new CliFileResult(done);
        completed.status = CliFileResult.Status.MYLIST_ADDED;
        StringWriter out = new StringWriter();
        CliOutput output = new CliOutput(
                new PrintWriter(out, true),
                new PrintWriter(new StringWriter(), true),
                CliOutput.Format.JSON,
                false,
                false);
        CliException stop = CliException.stopped(new CliException("banned", 5), List.of(completed), 3);

        CliException thrown = org.junit.jupiter.api.Assertions.assertThrows(
                CliException.class,
                () -> Cli.runFiles(output, CliOutput.ResultView.STANDARD, () -> {
                    throw stop;
                }));

        assertEquals(5, thrown.exitCode());
        assertTrue(out.toString().startsWith("[{"));
        assertTrue(out.toString().trim().endsWith("}]"));
        assertTrue(out.toString().contains("\"status\":\"mylist_added\""));
    }

    @Test
    void aReportThatCannotBeWrittenFailsTheRunAndSaysAppliedChangesStand() throws Exception {
        Path file = Files.writeString(temporaryDirectory.resolve("lost-report.mkv"), "abc");
        Path config = temporaryDirectory.resolve("lost-report-config");
        java.io.OutputStream full = new java.io.OutputStream() {
            @Override
            public void write(int value) throws java.io.IOException {
                throw new java.io.IOException("No space left on device");
            }
        };
        // Standard output is a PrintStream, which records a failed write instead of throwing it.
        java.io.PrintStream standardOutput = new java.io.PrintStream(full, true);
        StringWriter errBuffer = new StringWriter();

        int exitCode = Cli.execute(
                Cli.standardOutput(standardOutput),
                new PrintWriter(errBuffer, true),
                "hash",
                file.toString(),
                "--config",
                config.toString(),
                "--format",
                "json");

        assertEquals(4, exitCode);
        assertTrue(errBuffer.toString().contains("Could not write results to standard output"));
        assertTrue(errBuffer.toString().contains("did take effect"));
    }

    @Test
    void anEmptyInboxIsZeroWorkInEveryFormat() throws Exception {
        Path inbox = Files.createDirectory(temporaryDirectory.resolve("empty inbox"));
        Files.writeString(inbox.resolve("notes.txt"), "not a video");
        Path config = temporaryDirectory.resolve("empty-inbox-config");

        Invocation json = invoke("hash", inbox.toString(), "--config", config.toString(), "--format", "json");
        Invocation jsonl = invoke("hash", inbox.toString(), "--config", config.toString(), "--format", "jsonl");

        assertEquals(0, json.exitCode());
        assertEquals("[]", json.out().trim());
        assertTrue(json.err().contains("No supported files in " + inbox.toAbsolutePath() + "."));
        assertEquals(0, jsonl.exitCode());
        assertTrue(jsonl.out().isEmpty());
    }

    @Test
    void filesFromAListCombineWithPositionalPaths() throws Exception {
        Path first = Files.writeString(temporaryDirectory.resolve("listed one.mkv"), "abc");
        Path second = Files.writeString(temporaryDirectory.resolve("listed-two.mkv"), "def");
        Path positional = Files.writeString(temporaryDirectory.resolve("positional.mkv"), "ghi");
        Path list = Files.writeString(temporaryDirectory.resolve("list.txt"), first + "\n\n" + second + "\r\n");
        Path config = temporaryDirectory.resolve("files-from-config");

        Invocation invocation = invoke(
                "hash",
                positional.toString(),
                "--files-from",
                list.toString(),
                "--config",
                config.toString(),
                "--format",
                "jsonl");

        assertEquals(0, invocation.exitCode(), invocation.err());
        List<String> rows = invocation.out().lines().toList();
        assertEquals(3, rows.size(), invocation.out());
        assertTrue(invocation.out().contains(CliOutput.escape(first.toString())));
        assertTrue(invocation.out().contains(CliOutput.escape(second.toString())));
        assertTrue(invocation.out().contains(CliOutput.escape(positional.toString())));
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "Windows file names can't contain a line break")
    void filesFromStandardInputCanBeNulSeparated() throws Exception {
        Path first = Files.writeString(temporaryDirectory.resolve("line\nbreak.mkv"), "abc");
        Path second = Files.writeString(temporaryDirectory.resolve("second.mkv"), "def");
        Path config = temporaryDirectory.resolve("files-from-null-config");

        Invocation invocation = invokeWithInput(
                first + "\0" + second + "\0",
                "hash",
                "--files-from",
                "-",
                "-0",
                "--config",
                config.toString(),
                "--format",
                "json");

        assertEquals(0, invocation.exitCode(), invocation.err());
        assertTrue(invocation.out().contains(CliOutput.escape(first.toString())), invocation.out());
        assertTrue(invocation.out().contains(CliOutput.escape(second.toString())), invocation.out());
    }

    @Test
    void anEmptyFilesFromListIsZeroWork() throws Exception {
        Path list = Files.writeString(temporaryDirectory.resolve("empty-list.txt"), "");
        Path config = temporaryDirectory.resolve("empty-list-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + temporaryDirectory.resolve("empty-list.sqlite"));
        assertTrue(options.saveToFileUnchecked());

        Invocation json =
                invoke("hash", "--files-from", list.toString(), "--config", config.toString(), "--format", "json");
        Invocation jsonl = invokeWithInput(
                "", "identify", "--files-from", "-", "--null", "--config", config.toString(), "--format", "jsonl");

        assertEquals(0, json.exitCode(), json.err());
        assertEquals("[]", json.out().trim());
        assertTrue(json.err().contains("No files listed"), json.err());
        assertEquals(0, jsonl.exitCode(), jsonl.err());
        assertTrue(jsonl.out().isEmpty());
        assertFalse(Files.exists(temporaryDirectory.resolve("empty-list.sqlite")));
    }

    @Test
    void filesFromNeedsAReadableListAndNullNeedsFilesFrom() throws Exception {
        Path file = Files.writeString(temporaryDirectory.resolve("null-only.mkv"), "abc");

        Invocation missingList = invoke(
                "hash",
                "--files-from",
                temporaryDirectory.resolve("no-list.txt").toString());
        Invocation nullAlone = invoke("hash", "-0", file.toString());
        Invocation nothing = invoke("hash");

        assertEquals(2, missingList.exitCode());
        assertTrue(missingList.err().contains("no-list.txt"), missingList.err());
        assertEquals(2, nullAlone.exitCode());
        assertTrue(nullAlone.err().contains("--files-from"), nullAlone.err());
        assertEquals(2, nothing.exitCode());
        assertTrue(nothing.err().contains("Missing required parameter"), nothing.err());
    }

    @Test
    void scanningAFolderNamesEachSymlinkItSkips() throws Exception {
        Path inbox = Files.createDirectory(temporaryDirectory.resolve("linked-inbox"));
        Files.writeString(inbox.resolve("episode.mkv"), "content");
        Path target = Files.writeString(temporaryDirectory.resolve("original.mkv"), "linked");
        Path link = inbox.resolve("linked.mkv");
        try {
            Files.createSymbolicLink(link, target);
        } catch (Exception exception) {
            org.junit.jupiter.api.Assumptions.assumeTrue(false, "Symbolic links are unavailable");
        }

        Invocation invocation = invoke("hash", inbox.toString());

        assertEquals(0, invocation.exitCode(), invocation.err());
        assertTrue(invocation.err().contains("Skipped " + link.toAbsolutePath()), invocation.err());
        assertFalse(invocation.out().contains("linked.mkv"), invocation.out());
    }

    @Test
    void anEmptyInboxNeedsNoAniDBLogin() throws Exception {
        Path inbox = Files.createDirectory(temporaryDirectory.resolve("empty-mylist-inbox"));
        Path config = temporaryDirectory.resolve("empty-mylist-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + temporaryDirectory.resolve("empty.sqlite"));
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation =
                invoke("mylist", "add", inbox.toString(), "--config", config.toString(), "--format", "json");

        assertEquals(0, invocation.exitCode());
        assertEquals("[]", invocation.out().trim());
        assertFalse(invocation.err().contains("credentials"));
    }

    @Test
    void processOptionsThatContradictEachOtherAreUsageErrorsBeforeAnyFileIsRead() {
        String notRead = temporaryDirectory.resolve("not-read.mkv").toString();
        String[][] contradictions = {
            {"--apply", "--dry-run"},
            {"--no-rename", "--move"},
            {"--no-mylist", "--watched"},
            {"--no-rename", "--rules"}
        };

        for (String[] options : contradictions) {
            List<String> arguments = new java.util.ArrayList<>(List.of("process", notRead));
            arguments.addAll(List.of(options));
            if (options[1].equals("--rules")) {
                arguments.add("no-such-rules.txt");
            }
            Invocation invocation = invoke(arguments.toArray(String[]::new));

            assertEquals(2, invocation.exitCode(), String.join(" ", options));
            assertTrue(
                    invocation.err().contains(options[0] + " and " + options[1] + " contradict each other"),
                    invocation.err());
            assertTrue(invocation.err().contains("process --help"), invocation.err());
        }
    }

    @Test
    void anOptionForAProcessActionTheConfigurationTurnsOffIsAUsageError() throws Exception {
        Path file = Files.writeString(temporaryDirectory.resolve("episode.mkv"), "abc");
        Path config = processConfig("actions-off", false, false);

        Invocation storage = invoke("process", file.toString(), "--storage", "NAS", "--config", config.toString());
        Invocation move = invoke("process", file.toString(), "--move", "--config", config.toString());

        assertEquals(2, storage.exitCode());
        assertTrue(storage.err().contains("--storage needs MyList"), storage.err());
        assertTrue(storage.err().contains("--mylist"), storage.err());
        assertEquals(2, move.exitCode());
        assertTrue(move.err().contains("--move needs renaming"), move.err());
    }

    @Test
    void processAsksOnlyWhenEveryStreamIsATerminalAndTheResultsAreATable() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(
                System.getenv("WEBAOM_USERNAME") == null && System.getenv("WEBAOM_PASSWORD") == null);
        Path file = Files.writeString(temporaryDirectory.resolve("episode.mkv"), "abc");
        String config = processConfig("modes", true, true).toString();
        String path = file.toString();
        CliPrompt.Factory noPrompt = style -> {
            throw new AssertionError("Nothing was planned, so nothing may be asked");
        };

        // Each run stops at the missing login, after the header and before the first file is hashed.
        String asks = processHeader(true, true, noPrompt, "process", path, "--config", config);
        String logged = processHeader(true, false, noPrompt, "process", path, "--config", config);
        String json = processHeader(true, true, noPrompt, "process", path, "--format", "json", "--config", config);
        String dryRun = processHeader(true, true, noPrompt, "process", path, "--dry-run", "--config", config);
        String apply = processHeader(false, false, noPrompt, "process", path, "--apply", "--config", config);
        String options = processHeader(
                false, false, noPrompt, "process", path, "--no-mylist", "--rename", "--no-move", "--config", config);

        assertEquals(
                "Preview with confirmation | 1 file | MyList on (config) | rename: no active rename rules (config) | "
                        + "move: none",
                asks);
        assertTrue(logged.startsWith("Preview only | 1 file"), logged);
        assertTrue(json.startsWith("Preview only | 1 file"), json);
        assertTrue(dryRun.startsWith("Preview only | 1 file"), dryRun);
        assertTrue(apply.startsWith("Applying | 1 file"), apply);
        assertEquals(
                "Preview only | 1 file | MyList off (--no-mylist) | rename: no active rename rules (--rename) | move:"
                        + " off (--no-move)",
                options);
    }

    /** Runs process, which must stop for want of a login, and returns the header it wrote first. */
    private static String processHeader(
            boolean interactive, boolean stderrTerminal, CliPrompt.Factory prompts, String... arguments) {
        StringWriter outBuffer = new StringWriter();
        StringWriter errBuffer = new StringWriter();
        int exitCode = Cli.execute(
                new PrintWriter(outBuffer, true),
                new PrintWriter(errBuffer, true),
                interactive,
                stderrTerminal,
                prompts,
                arguments);
        assertEquals(4, exitCode, errBuffer.toString());
        assertTrue(errBuffer.toString().contains("AniDB login required to process these files."));
        // Terminal styling is on when stdout is a terminal; the words are what matter here.
        return errBuffer
                .toString()
                .lines()
                .findFirst()
                .orElse("")
                .replaceAll("\u001B\\[[0-9;]*m", "")
                .strip();
    }

    /** A configuration with its own database, the desktop app's default rules, and the two actions set. */
    private Path processConfig(String name, boolean addToMylist, boolean autoRename) {
        Path config = temporaryDirectory.resolve(name + "-config");
        Options options = new Options(config);
        options.setString(Options.STR_DATABASE_URL, "jdbc:sqlite:" + temporaryDirectory.resolve(name + ".sqlite"));
        options.setBoolean(Options.BOOL_ADD_FILE, addToMylist);
        options.setBoolean(Options.BOOL_AUTO_RENAME, autoRename);
        new Rules().saveToOptions(options);
        assertTrue(options.saveToFileUnchecked());
        return config;
    }

    private static Invocation invoke(String... arguments) {
        StringWriter outBuffer = new StringWriter();
        StringWriter errBuffer = new StringWriter();
        int exitCode = Cli.execute(new PrintWriter(outBuffer, true), new PrintWriter(errBuffer, true), arguments);
        return new Invocation(exitCode, outBuffer.toString(), errBuffer.toString());
    }

    private static Invocation invokeWithInput(String standardInput, String... arguments) {
        StringWriter outBuffer = new StringWriter();
        StringWriter errBuffer = new StringWriter();
        int exitCode = Cli.execute(
                new PrintWriter(outBuffer, true),
                new PrintWriter(errBuffer, true),
                new java.io.ByteArrayInputStream(standardInput.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                arguments);
        return new Invocation(exitCode, outBuffer.toString(), errBuffer.toString());
    }

    private static Invocation invokeInteractive(CliInput input, String... arguments) {
        StringWriter outBuffer = new StringWriter();
        StringWriter errBuffer = new StringWriter();
        int exitCode = Cli.execute(
                new PrintWriter(outBuffer, true), new PrintWriter(errBuffer, true), true, style -> input, arguments);
        return new Invocation(exitCode, outBuffer.toString(), errBuffer.toString());
    }

    private static final class FakeInput implements CliInput {
        private final int cancelAt;
        private final int exitCode;
        private int prompt;
        private boolean closed;

        private FakeInput(int cancelAt, int exitCode) {
            this.cancelAt = cancelAt;
            this.exitCode = exitCode;
        }

        static FakeInput interruptAt(int prompt) {
            return new FakeInput(prompt, 130);
        }

        static FakeInput endOfFileAt(int prompt) {
            return new FakeInput(prompt, 1);
        }

        @Override
        public String readLine(String ignored) {
            return answer("test-user");
        }

        @Override
        public String readSecret(String ignored) {
            return answer(prompt == 1 ? "test-password" : "");
        }

        private String answer(String value) {
            if (prompt++ == cancelAt) {
                throw new CliPrompt.Cancelled(exitCode);
            }
            return value;
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private record Invocation(int exitCode, String out, String err) {}
}
