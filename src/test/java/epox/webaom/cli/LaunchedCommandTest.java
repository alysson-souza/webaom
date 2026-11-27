/*
 * WebAOM - Web Anime-O-Matic
 * Copyright (C) 2005-2010 epoximator 2026 Alysson Souza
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

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LaunchedCommandTest {
    private static final Path HOME = Path.of("/home/alex");

    @Test
    void withoutALauncherOrJarHintsSayWebaom() {
        assertEquals("webaom", LaunchedCommand.resolve(Map.of(), null, Path.of("/build/classes/java/main"), HOME));
    }

    @Test
    void aJarInTheWorkingDirectoryIsNamedAsTyped() {
        assertEquals(
                "java -jar webaom-2.7.0-lite.jar",
                LaunchedCommand.resolve(Map.of(), null, HOME.resolve("webaom-2.7.0-lite.jar"), HOME));
    }

    @Test
    void aJarElsewhereIsNamedByItsFullPath() {
        assertEquals(
                "java -jar /opt/webaom/webaom-2.7.0-full.jar",
                LaunchedCommand.resolve(Map.of(), null, Path.of("/opt/webaom/webaom-2.7.0-full.jar"), HOME));
    }

    @Test
    void aPathWithSpacesIsQuoted() {
        assertEquals(
                "java -jar \"/srv/my tools/webaom-2.7.0-lite.jar\"",
                LaunchedCommand.resolve(Map.of(), null, Path.of("/srv/my tools/webaom-2.7.0-lite.jar"), HOME));
    }

    @Test
    void theAppImageIsNamedByItsOwnPathNotTheMountedLauncher() {
        Map<String, String> environment = Map.of("APPIMAGE", "/home/alex/Apps/WebAOM-2.7.0-x86_64.AppImage");

        assertEquals(
                "/home/alex/Apps/WebAOM-2.7.0-x86_64.AppImage",
                LaunchedCommand.resolve(environment, "/tmp/.mount_WebAOMx/bin/WebAOM", null, HOME));
    }

    @Test
    void aNativeLauncherOnPathIsNamedByItsBareName() {
        Map<String, String> environment = Map.of("PATH", "/usr/local/bin" + File.pathSeparator + "/opt/webaom/bin");

        assertEquals("WebAOM", LaunchedCommand.resolve(environment, "/opt/webaom/bin/WebAOM", null, HOME));
    }

    @Test
    void aWebaomLinkOnPathToTheLauncherIsNamedWebaom(@TempDir Path temporaryDirectory) throws Exception {
        Path launcher = Files.writeString(
                Files.createDirectories(temporaryDirectory.resolve("opt/webaom/bin"))
                        .resolve("WebAOM"),
                "");
        Path bin = Files.createDirectories(temporaryDirectory.resolve("usr/bin"));
        Files.createSymbolicLink(bin.resolve("webaom"), launcher);
        Map<String, String> environment = Map.of("PATH", bin.toString());

        assertEquals("webaom", LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
    }

    @Test
    void aWebaomOnPathThatIsAnotherProgramIsNotUsed(@TempDir Path temporaryDirectory) throws Exception {
        Path launcher = Files.writeString(
                Files.createDirectories(temporaryDirectory.resolve("opt/webaom/bin"))
                        .resolve("WebAOM"),
                "");
        Path bin = Files.createDirectories(temporaryDirectory.resolve("usr/bin"));
        Files.writeString(bin.resolve("webaom"), "#!/bin/sh\n");
        Map<String, String> environment = Map.of("PATH", bin.toString());

        assertEquals(launcher.toString(), LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
    }

    @Test
    void aNativeLauncherOffPathIsNamedByItsFullPath() {
        assertEquals(
                "/Applications/WebAOM.app/Contents/MacOS/WebAOM",
                LaunchedCommand.resolve(
                        Map.of("PATH", "/usr/bin"), "/Applications/WebAOM.app/Contents/MacOS/WebAOM", null, HOME));
    }

    @Test
    void theWindowsConsoleLauncherIsNamedWithoutItsExtension() {
        assertEquals(
                "webaom-cli", LaunchedCommand.resolve(Map.of(), "/Program Files/WebAOM/webaom-cli.exe", null, HOME));
    }

    @Test
    void aRerunRepeatsTheArgumentsQuotingThoseWithSpaces() {
        assertEquals(
                "webaom --config \"/srv/web aom/config\" mylist add ./incoming --format jsonl",
                LaunchedCommand.withArguments(List.of(
                        "--config", "/srv/web aom/config", "mylist", "add", "./incoming", "--format", "jsonl")));
    }

    @Test
    void commandAppendsTheSubcommandPath() {
        assertEquals("webaom db upgrade", LaunchedCommand.command("db upgrade"));
    }
}
