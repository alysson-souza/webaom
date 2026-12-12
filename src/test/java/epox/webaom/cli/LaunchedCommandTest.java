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
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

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
        Path jar = Path.of("/opt/webaom/webaom-2.7.0-full.jar");

        assertEquals("java -jar " + jar.toAbsolutePath(), LaunchedCommand.resolve(Map.of(), null, jar, HOME));
    }

    @Test
    void aPathWithSpacesIsQuoted() {
        Path jar = Path.of("/srv/my tools/webaom-2.7.0-lite.jar");

        assertEquals("java -jar \"" + jar.toAbsolutePath() + "\"", LaunchedCommand.resolve(Map.of(), null, jar, HOME));
    }

    @Test
    void theAppImageIsNamedByItsOwnPathNotTheMountedLauncher() {
        Map<String, String> environment = Map.of("APPIMAGE", "/home/alex/Apps/WebAOM-2.7.0-x86_64.AppImage");

        assertEquals(
                "/home/alex/Apps/WebAOM-2.7.0-x86_64.AppImage",
                LaunchedCommand.resolve(environment, "/tmp/.mount_WebAOMx/bin/WebAOM", null, HOME));
    }

    @Test
    void aNativeLauncherOnPathIsNamedByItsBareName(@TempDir Path temporaryDirectory) throws Exception {
        // Not "WebAOM": on a case-insensitive disk that would also be found as "webaom", the preferred name.
        Path launcher = executable(temporaryDirectory.resolve("opt/webaom/bin/WebAOM-portable"));
        Path local = Files.createDirectories(temporaryDirectory.resolve("usr/local/bin"));
        Map<String, String> environment = Map.of("PATH", searchPath(local, launcher.getParent()));

        assertEquals("WebAOM-portable", LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
    }

    @Test
    void aSameNamedProgramEarlierOnPathShadowsTheLauncher(@TempDir Path temporaryDirectory) throws Exception {
        Path launcher = executable(temporaryDirectory.resolve("opt/webaom/bin/WebAOM"));
        Path other =
                executable(temporaryDirectory.resolve("usr/local/bin/WebAOM")).getParent();
        Map<String, String> environment = Map.of("PATH", searchPath(other, launcher.getParent()));

        assertEquals(launcher.toString(), LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
    }

    @Test
    void aWebaomLinkOnPathToTheLauncherIsNamedWebaom(@TempDir Path temporaryDirectory) throws Exception {
        Path launcher = executable(temporaryDirectory.resolve("opt/webaom/bin/WebAOM"));
        Path bin = Files.createDirectories(temporaryDirectory.resolve("usr/bin"));
        Files.createSymbolicLink(bin.resolve("webaom"), launcher);
        Map<String, String> environment = Map.of("PATH", bin.toString());

        assertEquals("webaom", LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
    }

    @Test
    void anEarlierWebaomOnPathShadowsTheLinkToTheLauncher(@TempDir Path temporaryDirectory) throws Exception {
        Path launcher = executable(temporaryDirectory.resolve("opt/webaom/bin/WebAOM"));
        Path other =
                executable(temporaryDirectory.resolve("usr/local/bin/webaom")).getParent();
        Path bin = Files.createDirectories(temporaryDirectory.resolve("usr/bin"));
        Files.createSymbolicLink(bin.resolve("webaom"), launcher);
        Map<String, String> environment = Map.of("PATH", searchPath(other, bin));

        assertEquals(launcher.toString(), LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
    }

    @Test
    void aWebaomOnPathThatIsAnotherProgramIsNotUsed(@TempDir Path temporaryDirectory) throws Exception {
        Path launcher = executable(temporaryDirectory.resolve("opt/webaom/bin/WebAOM"));
        Path bin = executable(temporaryDirectory.resolve("usr/bin/webaom")).getParent();
        Map<String, String> environment = Map.of("PATH", bin.toString());

        assertEquals(launcher.toString(), LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
    }

    @Test
    void aNativeLauncherOffPathIsNamedByItsFullPath() {
        String launcher = "/Applications/WebAOM.app/Contents/MacOS/WebAOM";

        assertEquals(
                Path.of(launcher).toAbsolutePath().toString(),
                LaunchedCommand.resolve(Map.of("PATH", "/usr/bin"), launcher, null, HOME));
    }

    @Test
    void theWindowsConsoleLauncherOnPathIsNamedWithoutItsExtension(@TempDir Path temporaryDirectory) throws Exception {
        Path launcher = Files.writeString(
                Files.createDirectories(temporaryDirectory.resolve("WebAOM")).resolve("webaom-cli.exe"), "");
        Map<String, String> environment =
                Map.of("PATH", launcher.getParent().toString(), "PATHEXT", ".COM;.EXE;.BAT;.CMD");

        assertEquals("webaom-cli", LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
    }

    @Test
    void theWindowsConsoleLauncherOffPathIsNamedByItsFullPath(@TempDir Path temporaryDirectory) throws Exception {
        Path launcher = Files.writeString(
                Files.createDirectories(temporaryDirectory.resolve("Program Files/WebAOM"))
                        .resolve("webaom-cli.exe"),
                "");
        // An earlier webaom-cli.cmd is what cmd would run for "webaom-cli", so the bare name isn't this launcher.
        Path other = Files.writeString(
                        Files.createDirectories(temporaryDirectory.resolve("tools"))
                                .resolve("webaom-cli.cmd"),
                        "")
                .getParent();
        Map<String, String> environment =
                Map.of("PATH", searchPath(other, launcher.getParent()), "PATHEXT", ".COM;.EXE;.BAT;.CMD");

        assertEquals("\"" + launcher + "\"", LaunchedCommand.resolve(environment, launcher.toString(), null, HOME));
        assertEquals("\"" + launcher + "\"", LaunchedCommand.resolve(Map.of(), launcher.toString(), null, HOME));
    }

    @Test
    void aRerunRepeatsTheArgumentsQuotingThoseWithSpaces() {
        assertEquals(
                "webaom --config \"/srv/web aom/config\" mylist add ./incoming --format jsonl",
                LaunchedCommand.withArguments(List.of(
                        "--config", "/srv/web aom/config", "mylist", "add", "./incoming", "--format", "jsonl")));
    }

    @Test
    @DisabledOnOs(OS.WINDOWS)
    void aRerunQuotesShellSyntaxInTitlesAndOtherArguments() {
        assertEquals(
                "webaom hash \"JoJo's.mkv\" \"[Group] ep & 1.mkv\" \"\\$HOME.mkv\"",
                LaunchedCommand.withArguments(List.of("hash", "JoJo's.mkv", "[Group] ep & 1.mkv", "$HOME.mkv")));
    }

    @Test
    void recoveryKeepsFlagsAndOnlyTheRemainingExplicitInputs() {
        var parsed = new CommandLine(new Cli())
                .setCaseInsensitiveEnumValuesAllowed(true)
                .parseArgs(
                        "--config",
                        "my profile",
                        "process",
                        "done.mkv",
                        "--apply",
                        "--storage",
                        "done.mkv",
                        "--no-move",
                        "--format=jsonl",
                        "next.mkv");
        CliFileResult moved = new CliFileResult(Path.of("done.mkv").toAbsolutePath());
        moved.applied = true;
        moved.status = CliFileResult.Status.RENAMED;
        assertEquals(
                "Rerun: webaom --config \"my profile\" process --apply --storage done.mkv --no-move --format jsonl --"
                        + " next.mkv",
                LaunchedCommand.recovery(parsed, List.of(moved)));
    }

    @Test
    void recoveryDoesNotTurnOnAnExplicitlyDisabledAction() {
        var parsed = new CommandLine(new Cli())
                .setCaseInsensitiveEnumValuesAllowed(true)
                .parseArgs("rename", "--apply", "--move=false", "done.mkv", "next.mkv");
        CliFileResult moved = new CliFileResult(Path.of("done.mkv").toAbsolutePath());
        moved.applied = true;
        assertEquals(
                "Rerun: webaom rename --apply --move=false -- next.mkv",
                LaunchedCommand.recovery(parsed, List.of(moved)));
    }

    @Test
    void recoveryExplainsHowToRepeatListInput() {
        var parsed = new CommandLine(new Cli())
                .setCaseInsensitiveEnumValuesAllowed(true)
                .parseArgs("process", "--files-from", "-", "-0", "--apply");
        assertEquals(
                "Regenerate the input pipeline with the remaining paths before rerunning." + System.lineSeparator()
                        + "Rerun: webaom process --files-from - -0 --apply",
                LaunchedCommand.recovery(parsed, List.of()));
    }

    @Test
    void commandAppendsTheSubcommandPath() {
        assertEquals("webaom db upgrade", LaunchedCommand.command("db upgrade"));
    }

    private static Path executable(Path file) throws Exception {
        Files.createDirectories(file.getParent());
        Files.writeString(file, "#!/bin/sh\n");
        if (!file.toFile().setExecutable(true)) {
            throw new IllegalStateException("could not make " + file + " executable");
        }
        return file;
    }

    private static String searchPath(Path... entries) {
        return String.join(
                File.pathSeparator,
                java.util.Arrays.stream(entries).map(Path::toString).toList());
    }
}
