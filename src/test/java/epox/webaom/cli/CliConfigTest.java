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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import epox.webaom.Options;
import epox.webaom.data.MylistStates;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CliConfigTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void setStoresEachKindOfValueAndGetReadsItBack() {
        Path config = savedConfig("set-get-config");

        assertEquals(
                0,
                invoke("config", "set", "anidb.delay", "6", "--config", config.toString())
                        .exitCode());
        assertEquals(
                0,
                invoke("config", "set", "anidb.keep-alive", "true", "--config", config.toString())
                        .exitCode());
        assertEquals(
                0,
                invoke("config", "set", "mylist.state", "CD", "--config", config.toString())
                        .exitCode());
        assertEquals(
                0,
                invoke("config", "set", "mylist.storage", "NAS 2", "--config", config.toString())
                        .exitCode());
        Invocation extensions = invoke("config", "set", "files.extensions", "mkv, .MP4", "--config", config.toString());

        assertEquals(0, extensions.exitCode(), extensions.err());
        assertEquals("Set files.extensions to mkv,mp4.", extensions.out().trim());
        Options loaded = load(config);
        assertEquals(6, loaded.getInteger(Options.INT_DATAGRAM_DELAY));
        assertTrue(loaded.getBoolean(Options.BOOL_NAT_KEEP_ALIVE));
        assertEquals(MylistStates.LOCATION_CD, loaded.getInteger(Options.INT_FILE_STATE));
        assertEquals("NAS 2", loaded.getString(Options.STR_STORAGE));
        assertEquals("api.example.test", loaded.getString(Options.STR_HOST_URL));
        assertEquals("6", get(config, "anidb.delay"));
        assertEquals("true", get(config, "anidb.keep-alive"));
        assertEquals("cd", get(config, "mylist.state"));
        assertEquals("NAS 2", get(config, "mylist.storage"));
        assertEquals("mkv,mp4", get(config, "files.extensions"));
    }

    @Test
    void getWritesTypedJson() {
        Path config = savedConfig("get-json-config");

        Invocation delay = invoke("config", "get", "anidb.delay", "--config", config.toString(), "--format", "json");
        Invocation add = invoke("config", "get", "mylist.add", "--config", config.toString(), "--format", "jsonl");

        assertEquals("[{\"key\":\"anidb.delay\",\"value\":4}]", delay.out().trim());
        assertEquals("{\"key\":\"mylist.add\",\"value\":true}", add.out().trim());
    }

    @Test
    void anidbDelayRejectsLessThanFourSeconds() throws Exception {
        Path config = savedConfig("short-delay-config");
        byte[] before = Files.readAllBytes(config);

        Invocation invocation = invoke("config", "set", "anidb.delay", "3", "--config", config.toString());

        assertEquals(2, invocation.exitCode());
        assertTrue(invocation.err().contains("anidb.delay must be at least 4"), invocation.err());
        assertArrayEquals(before, Files.readAllBytes(config));
    }

    @Test
    void invalidValuesAreUsageErrorsThatChangeNothing() throws Exception {
        Path config = savedConfig("invalid-values-config");
        byte[] before = Files.readAllBytes(config);

        for (String[] setting : new String[][] {
            {"anidb.keep-alive", "maybe"},
            {"anidb.port", "70000"},
            {"anidb.timeout", "soon"},
            // The desktop app's slider stops at 10 and would put a longer delay back to 10 on its next save.
            {"anidb.delay", "11"},
            {"anidb.host", " "},
            // The configuration file separates its sections with \u0002; a value holding one would shift the rest.
            {"mylist.other", "note\u0002more"},
            {"anidb.host", "api.anidb.net\u0007"},
            {"mylist.state", "shelf"},
            {"files.extensions", " , "},
            {"database.url", "jdbc:oracle:thin:@db.example:1521/webaom"}
        }) {
            Invocation invocation = invoke("config", "set", setting[0], setting[1], "--config", config.toString());

            assertEquals(2, invocation.exitCode(), String.join(" ", setting));
            assertTrue(invocation.err().contains(setting[0]), invocation.err());
        }
        assertArrayEquals(before, Files.readAllBytes(config));
    }

    @Test
    void unknownKeysAndCredentialsAreRejected() throws Exception {
        Path config = savedConfig("unknown-keys-config");
        byte[] before = Files.readAllBytes(config);

        Invocation unknown = invoke("config", "get", "ui.theme", "--config", config.toString());
        Invocation password = invoke("config", "set", "anidb.password", "secret", "--config", config.toString());

        assertEquals(2, unknown.exitCode());
        assertTrue(unknown.err().contains("Unknown setting 'ui.theme'"), unknown.err());
        assertTrue(unknown.err().contains("config keys"), unknown.err());
        assertEquals(2, password.exitCode());
        assertTrue(password.err().contains("login"), password.err());
        assertArrayEquals(before, Files.readAllBytes(config));
    }

    @ParameterizedTest
    @ValueSource(strings = {"secret", "#secret", "a;secret", "a&secret", "a&option=secret"})
    void databaseUrlIsRedactedOnGet(String password) {
        Path config = savedConfig("database-url-config");
        String url = "jdbc:postgresql://db.example/webaom?user=alice&password=" + password;

        Invocation set = invoke("config", "set", "database.url", url, "--config", config.toString());
        Invocation get = invoke("config", "get", "database.url", "--config", config.toString());

        assertEquals(0, set.exitCode(), set.err());
        for (Invocation invocation : List.of(
                set,
                get,
                invoke("config", "keys", "--config", config.toString(), "--format", "jsonl"),
                invoke("config", "show", "--config", config.toString(), "--format", "json"),
                invoke("config", "path", "--config", config.toString()))) {
            assertEquals(0, invocation.exitCode());
            assertFalse((invocation.out() + invocation.err()).contains("secret"));
        }
        assertEquals(
                "jdbc:postgresql://db.example/webaom?user=<redacted>&password=<redacted>",
                get.out().trim());
        assertEquals(url, load(config).getString(Options.STR_DATABASE_URL));
    }

    @Test
    void keysListsEverySettableKeyWithItsTypeAndValue() {
        Path config = savedConfig("keys-config");

        Invocation table = invoke("config", "keys", "--config", config.toString());
        Invocation jsonl = invoke("config", "keys", "--config", config.toString(), "--format", "jsonl");

        assertEquals(0, table.exitCode(), table.err());
        for (String key : List.of(
                "anidb.host",
                "anidb.port",
                "anidb.local-port",
                "anidb.timeout",
                "anidb.delay",
                "anidb.keep-alive",
                "hash.crc32",
                "hash.md5",
                "hash.sha1",
                "hash.tth",
                "files.extensions",
                "mylist.add",
                "mylist.state",
                "mylist.watched",
                "mylist.source",
                "mylist.storage",
                "mylist.other",
                "rename.auto",
                "database.url")) {
            assertTrue(table.out().contains(key), key);
        }
        List<String> lines = jsonl.out().lines().toList();
        assertEquals(19, lines.size(), jsonl.out());
        assertTrue(lines.contains("{\"key\":\"anidb.host\",\"type\":\"text\",\"value\":\"api.example.test\"}"));
        assertTrue(lines.contains("{\"key\":\"anidb.delay\",\"type\":\"integer\",\"value\":4}"), jsonl.out());
        assertTrue(
                lines.contains(
                        "{\"key\":\"mylist.state\",\"type\":\"unknown|hdd|cd|deleted|remote\",\"value\":\"hdd\"}"),
                jsonl.out());
    }

    private Path savedConfig(String name) {
        Path config = temporaryDirectory.resolve(name);
        Options options = new Options(config);
        options.setString(Options.STR_HOST_URL, "api.example.test");
        options.setInteger(Options.INT_DATAGRAM_DELAY, 4);
        options.setInteger(Options.INT_REMOTE_PORT, 9000);
        options.setInteger(Options.INT_TIMEOUT, 20);
        options.setInteger(Options.INT_FILE_STATE, MylistStates.LOCATION_HDD);
        options.setBoolean(Options.BOOL_ADD_FILE, true);
        assertTrue(options.saveToFileUnchecked());
        return config;
    }

    private static Options load(Path config) {
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        return loaded;
    }

    private static String get(Path config, String key) {
        Invocation invocation = invoke("config", "get", key, "--config", config.toString());
        assertEquals(0, invocation.exitCode(), invocation.err());
        return invocation.out().trim();
    }

    private static Invocation invoke(String... arguments) {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int exitCode = Cli.execute(new PrintWriter(out, true), new PrintWriter(err, true), arguments);
        return new Invocation(exitCode, out.toString(), err.toString());
    }

    private record Invocation(int exitCode, String out, String err) {}
}
