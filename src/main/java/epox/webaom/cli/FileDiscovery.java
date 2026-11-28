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

import java.io.IOException;
import java.nio.file.FileSystemLoopException;
import java.nio.file.FileVisitOption;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Resolves files and recursively scans directories in stable order.
 *
 * <p>Symbolic links are not followed unless asked: a file symlink is returned at the path given, so a rename
 * acts on the link rather than on the file it points to, and a directory symlink, given or found while
 * scanning, is not entered. A file symlink found while scanning is skipped. Following links returns each file
 * at its real path and enters linked directory trees.
 */
public final class FileDiscovery {
    /**
     * The files found, the directory symlinks given or found that were not followed, and the file symlinks with
     * a wanted extension that scanning skipped.
     */
    public record Result(List<Path> files, List<Path> skippedDirectoryLinks, List<Path> skippedFileLinks) {}

    public List<Path> discover(Collection<Path> inputs, Set<String> extensions) throws IOException {
        return discover(inputs, extensions, false).files();
    }

    public Result discover(Collection<Path> inputs, Set<String> extensions, boolean followLinks) throws IOException {
        LinkedHashSet<Path> discovered = new LinkedHashSet<>();
        List<Path> skippedDirectoryLinks = new ArrayList<>();
        List<Path> skippedFileLinks = new ArrayList<>();
        for (Path input : inputs) {
            Path absolute = input.toAbsolutePath().normalize();
            if (!Files.exists(absolute)) {
                throw new IOException("Path does not exist: " + input);
            }
            if (Files.isSymbolicLink(absolute)) {
                if (followLinks) {
                    Path resolved = absolute.toRealPath();
                    if (Files.isDirectory(resolved)) {
                        scanDirectory(resolved, extensions, true, discovered, skippedDirectoryLinks, skippedFileLinks);
                    } else if (Files.isRegularFile(resolved)) {
                        discovered.add(resolved);
                    }
                } else if (Files.isDirectory(absolute)) {
                    skippedDirectoryLinks.add(absolute);
                } else if (Files.isRegularFile(absolute)) {
                    discovered.add(absolute);
                }
            } else if (Files.isDirectory(absolute, LinkOption.NOFOLLOW_LINKS)) {
                scanDirectory(absolute, extensions, followLinks, discovered, skippedDirectoryLinks, skippedFileLinks);
            } else if (Files.isRegularFile(absolute, LinkOption.NOFOLLOW_LINKS)) {
                discovered.add(absolute);
            }
        }
        ArrayList<Path> sorted = new ArrayList<>(discovered);
        sorted.sort(Comparator.comparing(Path::toString));
        skippedDirectoryLinks.sort(Comparator.comparing(Path::toString));
        skippedFileLinks.sort(Comparator.comparing(Path::toString));
        return new Result(sorted, skippedDirectoryLinks, skippedFileLinks);
    }

    private static void scanDirectory(
            Path directory,
            Set<String> extensions,
            boolean followLinks,
            Set<Path> output,
            List<Path> skippedDirectoryLinks,
            List<Path> skippedFileLinks)
            throws IOException {
        Set<FileVisitOption> options = followLinks ? EnumSet.of(FileVisitOption.FOLLOW_LINKS) : Set.of();
        Files.walkFileTree(directory, options, Integer.MAX_VALUE, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                // Without FOLLOW_LINKS a symlink is visited as itself; it is skipped, and said so.
                if (attributes.isSymbolicLink()) {
                    if (Files.isDirectory(file)) {
                        skippedDirectoryLinks.add(file.toAbsolutePath().normalize());
                    } else if (accepts(file, extensions)) {
                        skippedFileLinks.add(file.toAbsolutePath().normalize());
                    }
                } else if (attributes.isRegularFile() && accepts(file, extensions)) {
                    output.add(
                            followLinks
                                    ? file.toRealPath()
                                    : file.toAbsolutePath().normalize());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exception) throws IOException {
                if (exception instanceof FileSystemLoopException) {
                    // A linked tree that leads back to one of its ancestors; its files are already found.
                    return FileVisitResult.CONTINUE;
                }
                throw traversalFailure(file, exception);
            }
        });
    }

    static IOException traversalFailure(Path file, IOException cause) {
        return new IOException("Could not access " + file + ": " + cause.getMessage(), cause);
    }

    static boolean accepts(Path path, Set<String> extensions) {
        if (extensions.isEmpty()) {
            return true;
        }
        String name = path.getFileName().toString();
        int dot = name.lastIndexOf('.');
        // A leading dot marks a hidden file such as ".profile", not an extension.
        return dot > 0 && extensions.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    public static Set<String> normalizeExtensions(Object[] values) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Object value : values) {
            if (value != null) {
                String extension = value.toString().trim().toLowerCase(Locale.ROOT);
                if (extension.startsWith(".")) {
                    extension = extension.substring(1);
                }
                if (!extension.isEmpty()) {
                    result.add(extension);
                }
            }
        }
        return result;
    }
}
