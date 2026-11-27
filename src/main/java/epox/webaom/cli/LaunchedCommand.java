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

import java.io.File;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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

    /** The launched command followed by {@code arguments}, for a line that runs the same command again. */
    public static String withArguments(List<String> arguments) {
        StringBuilder command = new StringBuilder(current());
        for (String argument : arguments) {
            command.append(' ').append(argument.isEmpty() ? "\"\"" : quote(argument));
        }
        return command.toString();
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
        if (name.toLowerCase(Locale.ROOT).endsWith(".exe")) {
            // Windows users run the console launcher by name; cmd and PowerShell add the extension.
            return name.substring(0, name.length() - ".exe".length());
        }
        // The .deb installs /usr/bin/webaom, and macOS users are told to link one, pointing at this launcher.
        if (linkedOnPath(environment.get("PATH"), launcher)) {
            return FALLBACK;
        }
        if (onPath(environment.get("PATH"), launcher.getParent())) {
            return name;
        }
        return quote(launcher.toString());
    }

    /** Whether a {@code webaom} command on {@code searchPath} is this launcher, under a link or otherwise. */
    private static boolean linkedOnPath(String searchPath, Path launcher) {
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
            try {
                if (Path.of(entry).resolve(FALLBACK).toRealPath().equals(target)) {
                    return true;
                }
            } catch (IOException | RuntimeException ignored) {
                // No such command in this entry, or one this platform cannot parse.
            }
        }
        return false;
    }

    private static boolean onPath(String searchPath, Path directory) {
        if (searchPath == null || directory == null) {
            return false;
        }
        for (String entry : searchPath.split(File.pathSeparator)) {
            if (entry.isBlank()) {
                continue;
            }
            try {
                if (Path.of(entry).toAbsolutePath().normalize().equals(directory)) {
                    return true;
                }
            } catch (InvalidPathException ignored) {
                // Skip entries this platform cannot parse.
            }
        }
        return false;
    }

    private static String quote(String value) {
        return value.chars().anyMatch(Character::isWhitespace) ? '"' + value + '"' : value;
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
