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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import epox.util.UserPass;
import epox.webaom.AppContext;
import epox.webaom.Options;
import epox.webaom.net.AniDBException;
import epox.webaom.net.AniDBFileClient;
import java.io.ByteArrayInputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CliLoginTest {
    @TempDir
    Path temporaryDirectory;

    @AfterEach
    void forgetCredentials() {
        AppContext.userPass.clear();
    }

    @Test
    void loginExplainsWhereItSavesBeforeAskingAnything() throws Exception {
        Path config = temporaryDirectory.resolve("explained-config");
        AniDBFileClient client = acceptingClient();
        StringWriter err = new StringWriter();
        List<String> prompts = new ArrayList<>();
        List<String> errorOutputAtFirstPrompt = new ArrayList<>();
        CliInput input = new CliInput() {
            @Override
            public String readLine(String prompt) {
                errorOutputAtFirstPrompt.add(err.toString());
                prompts.add(prompt);
                return "alex";
            }

            @Override
            public String readSecret(String prompt) {
                prompts.add(prompt);
                return prompt.contains("password") ? "secret" : "";
            }

            @Override
            public void close() {}
        };
        StringWriter out = new StringWriter();

        int exitCode = Cli.execute(
                new PrintWriter(out, true),
                new PrintWriter(err, true),
                true,
                style -> input,
                new ByteArrayInputStream(new byte[0]),
                settings -> client,
                temporaryDirectory.resolve("anidb.lock"),
                "login",
                "--config",
                config.toString());

        assertEquals(0, exitCode, err.toString());
        String notice = errorOutputAtFirstPrompt.get(0);
        assertTrue(
                notice.contains("WebAOM saves your AniDB login in " + config + ", shared with the desktop app."),
                notice);
        assertTrue(notice.contains("This also turns on \"store password\" in the desktop app."), notice);
        assertTrue(
                notice.contains("The password is obscured, not securely encrypted: anyone who can read that file as "
                        + "you can recover it."),
                notice);
        assertEquals(
                List.of(
                        "AniDB username: ",
                        "AniDB password (hidden): ",
                        "AniDB UDP API key (optional: encrypts the connection and must match the UDP API Key in "
                                + "your AniDB profile settings; Enter to skip): "),
                prompts);
        assertTrue(out.toString().contains("Authenticated as alex. Credentials saved."), out.toString());
        verify(client).set("alex", "secret", null);
        assertEquals("secret", saved(config).password);
    }

    @Test
    void firstLoginPreservesSettingsSavedWhileWaitingForAniDB() throws Exception {
        Path config = temporaryDirectory.resolve("first-login");
        Path password = Files.writeString(temporaryDirectory.resolve("password"), "secret");
        AniDBFileClient client = acceptingClient();
        when(client.login()).thenAnswer(request -> {
            Options concurrent = new Options(config);
            concurrent.setBoolean(Options.BOOL_ADD_FILE, false);
            concurrent.setString(Options.STR_RENAME_RULES, "DO SET 'Mine'");
            assertTrue(concurrent.saveToFileUnchecked());
            return true;
        });

        Invocation login = invoke(
                client,
                "login",
                "--config",
                config.toString(),
                "--username",
                "alice",
                "--password-file",
                password.toString());

        assertEquals(0, login.exitCode(), login.err());
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        assertFalse(loaded.getBoolean(Options.BOOL_ADD_FILE));
        assertEquals("DO SET 'Mine'", loaded.getString(Options.STR_RENAME_RULES));
        assertEquals("secret", saved(config).password);
    }

    @Test
    void logoutDuringLoginVerificationDoesNotLeaveAPartiallySavedLogin() throws Exception {
        Path config = configWithSavedLogin("concurrent-logout");
        Path password = Files.writeString(temporaryDirectory.resolve("password"), "old-secret");
        AniDBFileClient client = acceptingClient();
        when(client.login()).thenAnswer(request -> {
            Options concurrent = new Options(config);
            assertTrue(concurrent.loadFromFileQuietly());
            concurrent.setBoolean(Options.BOOL_STORE_PASSWORD, false);
            concurrent.setString(Options.STR_USERNAME, "old");
            assertTrue(concurrent.saveToFileUnchecked());
            return true;
        });

        Invocation login = invoke(
                client,
                "login",
                "--config",
                config.toString(),
                "--username",
                "old",
                "--password-file",
                password.toString());

        assertEquals(4, login.exitCode(), login.err());
        assertTrue(login.err().contains("changed elsewhere"), login.err());
        assertFalse(login.out().contains("Credentials saved"));
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        assertFalse(loaded.getBoolean(Options.BOOL_STORE_PASSWORD));
        assertEquals("old", loaded.getString(Options.STR_USERNAME));
    }

    @Test
    void loginChecksTheCredentialsItWasGivenNotTheSavedOnes() throws Exception {
        Path config = configWithSavedLogin("saved-login-config");
        Path passwordFile = Files.writeString(temporaryDirectory.resolve("password"), "new-secret\n");
        AniDBFileClient client = acceptingClient();

        Invocation invocation = invoke(
                client,
                "login",
                "--username",
                "alice",
                "--password-file",
                passwordFile.toString(),
                "--config",
                config.toString());

        assertEquals(0, invocation.exitCode(), invocation.err());
        verify(client).set("alice", "new-secret", null);
        verify(client).logout();
        UserPass saved = saved(config);
        assertEquals("alice", saved.username);
        assertEquals("new-secret", saved.password);
    }

    @Test
    void aRejectedLoginKeepsTheSavedOne() throws Exception {
        Path config = configWithSavedLogin("rejected-login-config");
        byte[] before = Files.readAllBytes(config);
        Path passwordFile = Files.writeString(temporaryDirectory.resolve("password"), "wrong\n");
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenReturn(true);
        when(client.login()).thenThrow(new AniDBException(AniDBException.CLIENT_USER, "AniDB authentication failed."));

        Invocation invocation = invoke(
                client,
                "login",
                "--username",
                "alice",
                "--password-file",
                passwordFile.toString(),
                "--config",
                config.toString());

        assertEquals(4, invocation.exitCode());
        assertTrue(invocation.err().contains("AniDB authentication failed."), invocation.err());
        assertTrue(invocation.err().contains("Your saved login was not changed."), invocation.err());
        assertTrue(invocation.out().isEmpty(), invocation.out());
        assertArrayEquals(before, Files.readAllBytes(config));
    }

    @Test
    void loginThatCannotReachAniDBKeepsTheSavedOne() throws Exception {
        Path config = configWithSavedLogin("unreachable-login-config");
        byte[] before = Files.readAllBytes(config);
        Path passwordFile = Files.writeString(temporaryDirectory.resolve("password"), "new-secret\n");
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenReturn(false);
        when(client.getLastError()).thenReturn("Network is unreachable");

        Invocation invocation = invoke(
                client,
                "login",
                "--username",
                "alice",
                "--password-file",
                passwordFile.toString(),
                "--config",
                config.toString());

        assertEquals(3, invocation.exitCode());
        assertTrue(invocation.err().contains("Verification unavailable: Network is unreachable"), invocation.err());
        assertTrue(invocation.err().contains("Your saved login was not changed."), invocation.err());
        assertTrue(invocation.err().contains("--no-verify"), invocation.err());
        assertArrayEquals(before, Files.readAllBytes(config));
    }

    @Test
    void aBanOnLogoutPreservesTheResultAndWarnsAgainstRetrying() throws Exception {
        Path config = temporaryDirectory.resolve("banned-on-logout");
        Path password = Files.writeString(temporaryDirectory.resolve("password"), "secret");
        AniDBFileClient client = acceptingClient();
        when(client.logout()).thenThrow(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));

        Invocation login = invoke(
                client,
                "login",
                "--config",
                config.toString(),
                "--username",
                "alice",
                "--password-file",
                password.toString());

        assertEquals(5, login.exitCode());
        assertTrue(login.out().contains("Credentials saved."));
        assertTrue(login.err().contains("temporary ban"), login.err());
        assertTrue(login.err().contains("Pause scheduled runs"), login.err());
        verify(client).disconnect();
    }

    @Test
    void loginDuringABanKeepsTheSavedOne() throws Exception {
        Path config = configWithSavedLogin("banned-login-config");
        byte[] before = Files.readAllBytes(config);
        Path passwordFile = Files.writeString(temporaryDirectory.resolve("password"), "new-secret\n");
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenReturn(true);
        when(client.login()).thenThrow(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));

        Invocation invocation = invoke(
                client,
                "login",
                "--username",
                "alice",
                "--password-file",
                passwordFile.toString(),
                "--config",
                config.toString());

        assertEquals(5, invocation.exitCode());
        assertTrue(invocation.err().contains("Verification unavailable: AniDB reported a temporary ban"));
        assertTrue(invocation.err().contains("Your saved login was not changed."), invocation.err());
        assertArrayEquals(before, Files.readAllBytes(config));
    }

    @Test
    void noVerifySavesWithoutContactingAniDB() throws Exception {
        Path config = configWithSavedLogin("unverified-login-config");
        Path passwordFile = Files.writeString(temporaryDirectory.resolve("password"), "new-secret\n");

        Invocation invocation = invoke(
                null,
                "login",
                "--username",
                "alice",
                "--password-file",
                passwordFile.toString(),
                "--no-verify",
                "--config",
                config.toString());

        assertEquals(0, invocation.exitCode(), invocation.err());
        assertTrue(invocation.out().contains("Credentials saved for alice, not checked with AniDB."));
        assertFalse(invocation.err().contains("Verification"), invocation.err());
        assertEquals("new-secret", saved(config).password);
    }

    @Test
    void logoutRemovesTheSavedPasswordAndKeyAndKeepsEverythingElse() throws Exception {
        Path config = temporaryDirectory.resolve("logout-config");
        Options options = new Options(config);
        options.setBoolean(Options.BOOL_STORE_PASSWORD, true);
        options.setString(Options.STR_USERNAME, new UserPass("alice", "secret", "api-key").get(true));
        options.setString(Options.STR_HOST_URL, "api.example.test");
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke(null, "logout", "--config", config.toString());

        assertEquals(0, invocation.exitCode(), invocation.err());
        assertTrue(invocation.out().contains("Logged out: removed the saved AniDB password and API key for alice."));
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("alice", loaded.getString(Options.STR_USERNAME));
        assertFalse(loaded.getBoolean(Options.BOOL_STORE_PASSWORD));
        assertEquals("api.example.test", loaded.getString(Options.STR_HOST_URL));
    }

    @Test
    void logoutAlsoRemovesALoginThatCanNoLongerBeRead() throws Exception {
        Path config = temporaryDirectory.resolve("logout-unreadable-config");
        Options options = new Options(config);
        options.setBoolean(Options.BOOL_STORE_PASSWORD, true);
        options.setString(Options.STR_USERNAME, "alice:NOTREADABLEUNDERANYKEY:");
        assertTrue(options.saveToFileUnchecked());

        Invocation invocation = invoke(null, "logout", "--config", config.toString());

        assertEquals(0, invocation.exitCode(), invocation.err());
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        assertEquals("alice", loaded.getString(Options.STR_USERNAME));
    }

    @Test
    void logoutWithNothingSavedChangesNothing() {
        Path config = temporaryDirectory.resolve("logout-missing-config");

        Invocation invocation = invoke(null, "logout", "--config", config.toString());

        assertEquals(0, invocation.exitCode(), invocation.err());
        assertTrue(invocation.out().contains("No AniDB password is saved."), invocation.out());
        assertFalse(Files.exists(config));
    }

    private Path configWithSavedLogin(String name) {
        Path config = temporaryDirectory.resolve(name);
        Options options = new Options(config);
        options.setBoolean(Options.BOOL_STORE_PASSWORD, true);
        options.setString(Options.STR_USERNAME, new UserPass("old", "old-secret", null).get(true));
        assertTrue(options.saveToFileUnchecked());
        return config;
    }

    private static UserPass saved(Path config) {
        Options loaded = new Options(config);
        assertTrue(loaded.loadFromFileQuietly());
        UserPass stored = new UserPass(null, null, null);
        stored.set(loaded.getString(Options.STR_USERNAME));
        return stored;
    }

    private static AniDBFileClient acceptingClient() throws Exception {
        AniDBFileClient client = mock(AniDBFileClient.class);
        when(client.connect()).thenReturn(true);
        when(client.login()).thenReturn(true);
        return client;
    }

    /** Runs without a terminal; a null {@code client} fails the test if AniDB is contacted. */
    private Invocation invoke(AniDBFileClient client, String... arguments) {
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        int exitCode = Cli.execute(
                new PrintWriter(out, true),
                new PrintWriter(err, true),
                false,
                CliPrompt.SYSTEM,
                new ByteArrayInputStream("".getBytes(StandardCharsets.UTF_8)),
                settings -> {
                    if (client == null) {
                        throw new AssertionError("AniDB must not be contacted");
                    }
                    return client;
                },
                temporaryDirectory.resolve("anidb.lock"),
                arguments);
        return new Invocation(exitCode, out.toString(), err.toString());
    }

    private record Invocation(int exitCode, String out, String err) {}
}
