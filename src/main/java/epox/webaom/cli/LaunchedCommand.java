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

import epox.webaom.Options;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import picocli.CommandLine.Model.OptionSpec;
import picocli.CommandLine.ParseResult;

/**
 * The command the user typed to start WebAOM, for usage hints and rerun lines: {@code webaom-cli} from the
 * Windows console launcher, {@code webaom} when that command on {@code PATH} is the launcher, the AppImage's own
 * path, {@code java -jar webaom-<version>-lite.jar} from the JAR, and {@code webaom} when none of these can be
 * told.
 */
public final class LaunchedCommand {
    static final String FALLBACK = "webaom";

    private static volatile String current;

    private LaunchedCommand() {}

    /** The command as this process was launched, without any subcommand. */
    public static String current() {
        String resolved = current;
        if (resolved == null) {
            resolved = resolve(
                    System.getenv(),
                    System.getProperty("jpackage.app-path"),
                    codeSource(),
                    Path.of("").toAbsolutePath());
            current = resolved;
        }
        return resolved;
    }

    /** The launched command followed by {@code subcommand}, for example {@code command("db upgrade")}. */
    public static String command(String subcommand) {
        return current() + " " + subcommand;
    }

    static String command(String subcommand, Options options) {
        return command(subcommand, Path.of(options.getFilePath()));
    }

    static String command(String subcommand, Path profile) {
        String command = command(subcommand);
        return profile == null || profile.equals(CliApplication.defaultConfigPath())
                ? command
                : command + " --config " + quote(profile.toString());
    }

    /** The launched command followed by {@code arguments}, for a line that runs the same command again. */
    public static String withArguments(List<String> arguments) {
        StringBuilder command = new StringBuilder(current());
        for (String argument : arguments) {
            command.append(' ').append(argument.isEmpty() ? "\"\"" : quote(argument));
        }
        return command.toString();
    }

    /** Keeps option values intact even when they happen to equal the name of a file already moved. */
    static String recovery(ParseResult parsed, List<CliFileResult> completed) {
        Set<Path> moved = completed.stream()
                .filter(result -> result.applied)
                .map(result -> result.source.toAbsolutePath().normalize())
                .collect(Collectors.toSet());
        ParseResult command = parsed;
        while (command.hasSubcommand()) {
            command = command.subcommand();
        }
        String list = command.matchedOptionValue("--files-from", null);
        String notice = "";
        if ("-".equals(list)) {
            notice =
                    "Regenerate the input pipeline with the remaining paths before rerunning." + System.lineSeparator();
        } else if (list != null && !moved.isEmpty()) {
            notice = "Update " + quote(list) + " to list only the remaining paths before rerunning."
                    + System.lineSeparator();
        }
        if (moved.isEmpty() || !command.hasMatchedPositional(0)) {
            return notice + "Rerun: " + withArguments(parsed.originalArgs());
        }
        List<String> remaining = new ArrayList<>();
        for (String name : command.matchedPositional(0).originalStringValues()) {
            Path file = Path.of(name).toAbsolutePath().normalize();
            if (!moved.contains(file) && !(Files.isSymbolicLink(file) && Files.notExists(file))) {
                remaining.add(name);
            }
        }
        if (remaining.isEmpty() && list == null) {
            return "No input paths remain to rerun.";
        }
        List<String> arguments = new ArrayList<>();
        for (ParseResult level = parsed; level != null; level = level.subcommand()) {
            if (level != parsed) {
                arguments.add(level.commandSpec().name());
            }
            for (OptionSpec option : level.matchedOptionsSet()) {
                String name = option.longestName();
                if (Boolean.FALSE.equals(option.getValue())) {
                    name = option.negatable() ? "--no-" + name.substring(2) : name + "=false";
                }
                arguments.add(name);
                if (option.arity().min() > 0) {
                    arguments.addAll(option.originalStringValues());
                }
            }
        }
        if (!remaining.isEmpty()) {
            arguments.add("--");
            arguments.addAll(remaining);
        }
        return notice + "Rerun: " + withArguments(arguments);
    }

    static String resolve(Map<String, String> environment, String appPath, Path codeSource, Path workingDirectory) {
        if (appPath != null && !appPath.isBlank()) {
            // Inside an AppImage the jpackage launcher sits in a temporary mount; the user ran the AppImage.
            String appImage = environment.get("APPIMAGE");
            if (appImage != null && !appImage.isBlank()) {
                return quote(appImage);
            }
            return nativeLauncher(environment, appPath);
        }
        if (codeSource != null && codeSource.getFileName() != null) {
            String name = codeSource.getFileName().toString();
            if (name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                Path jar = codeSource.toAbsolutePath().normalize();
                boolean inWorkingDirectory = workingDirectory != null
                        && workingDirectory.toAbsolutePath().normalize().equals(jar.getParent());
                return "java -jar " + quote(inWorkingDirectory ? name : jar.toString());
            }
        }
        return FALLBACK;
    }

    private static String nativeLauncher(Map<String, String> environment, String appPath) {
        Path launcher;
        try {
            launcher = Path.of(appPath).toAbsolutePath().normalize();
        } catch (InvalidPathException exception) {
            return FALLBACK;
        }
        String name = launcher.getFileName() == null
                ? appPath
                : launcher.getFileName().toString();
        String searchPath = environment.get("PATH");
        if (name.toLowerCase(Locale.ROOT).endsWith(".exe")) {
            // Windows users run the console launcher by name; cmd and PowerShell add the extension.
            String command = name.substring(0, name.length() - ".exe".length());
            List<String> extensions = windowsExtensions(environment.get("PATHEXT"));
            return runsLauncher(searchPath, command, extensions, launcher) ? command : quote(launcher.toString());
        }
        // The .deb installs /usr/bin/webaom, and macOS users are told to link one, pointing at this launcher.
        if (runsLauncher(searchPath, FALLBACK, List.of(), launcher)) {
            return FALLBACK;
        }
        if (runsLauncher(searchPath, name, List.of(), launcher)) {
            return name;
        }
        return quote(launcher.toString());
    }

    /**
     * Whether typing {@code command} runs this launcher: the first program by that name on {@code searchPath}, the
     * one the shell would pick, is the launcher itself or a link to it. With {@code extensions} (Windows), each
     * entry is tried with them in order and any file counts; otherwise only executable files count, as in a Unix
     * shell.
     */
    private static boolean runsLauncher(String searchPath, String command, List<String> extensions, Path launcher) {
        if (searchPath == null) {
            return false;
        }
        Path target;
        try {
            target = launcher.toRealPath();
        } catch (IOException | RuntimeException exception) {
            return false;
        }
        for (String entry : searchPath.split(File.pathSeparator)) {
            if (entry.isBlank()) {
                continue;
            }
            for (String extension : extensions.isEmpty() ? List.of("") : extensions) {
                try {
                    Path candidate = Path.of(entry).resolve(command + extension);
                    boolean runnable =
                            Files.isRegularFile(candidate) && (!extensions.isEmpty() || Files.isExecutable(candidate));
                    if (runnable) {
                        return candidate.toRealPath().equals(target);
                    }
                } catch (IOException | RuntimeException ignored) {
                    // An entry this platform cannot parse, or a file that vanished while looking.
                }
            }
        }
        return false;
    }

    private static List<String> windowsExtensions(String pathExtensions) {
        String value = pathExtensions == null || pathExtensions.isBlank() ? ".COM;.EXE;.BAT;.CMD" : pathExtensions;
        // Windows matches extensions in any case; lower case also finds them on the case-sensitive disks tests use.
        return Arrays.stream(value.split(";"))
                .map(extension -> extension.trim().toLowerCase(Locale.ROOT))
                .filter(extension -> !extension.isEmpty())
                .toList();
    }

    static String quote(String value) {
        if (value.matches("[\\p{L}\\p{N}_@%+=:,./-]+")) {
            return value;
        }
        if (File.separatorChar == '\\') {
            if (value.matches("[\\p{L}\\p{N}_@+=:,./\\\\-]+")) {
                return value;
            }
            return '"' + value.replace("\"", "\\\"") + '"';
        }
        return '"'
                + value.replace("\\", "\\\\")
                        .replace("\"", "\\\"")
                        .replace("$", "\\$")
                        .replace("`", "\\`")
                + '"';
    }

    private static Path codeSource() {
        try {
            var source = LaunchedCommand.class.getProtectionDomain().getCodeSource();
            return source == null ? null : Path.of(source.getLocation().toURI());
        } catch (Exception exception) {
            return null;
        }
    }
}
