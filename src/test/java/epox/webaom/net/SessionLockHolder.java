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
package epox.webaom.net;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Holds the AniDB session lock from a separate JVM, as another WebAOM process would. In-process acquisitions share
 * the lock, so only another process can show what a second WebAOM sees.
 */
public final class SessionLockHolder implements AutoCloseable {
    private final Process process;

    private SessionLockHolder(Process process) {
        this.process = process;
    }

    /** Starts a process that takes the lock at {@code file} as {@code holder} and keeps it until closed. */
    public static SessionLockHolder hold(Path file, String holder) throws IOException {
        List<String> command = new ArrayList<>();
        command.add(ProcessHandle.current().info().command().orElse("java"));
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add(SessionLockHolder.class.getName());
        command.add(file.toString());
        command.add(holder);
        Process process = new ProcessBuilder(command)
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        BufferedReader reader =
                new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8));
        String line;
        while ((line = reader.readLine()) != null && !line.equals("held")) {
            // Skip JVM notices such as "Picked up JAVA_TOOL_OPTIONS".
        }
        if (line == null) {
            process.destroyForcibly();
            throw new IOException("The lock holder process exited before taking the lock.");
        }
        return new SessionLockHolder(process);
    }

    public long pid() {
        return process.pid();
    }

    @Override
    public void close() throws Exception {
        process.getOutputStream().close();
        if (!process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)) {
            process.destroyForcibly();
        }
    }

    public static void main(String[] arguments) throws Exception {
        try (AniDBSessionLock ignored = AniDBSessionLock.acquire(Path.of(arguments[0]), arguments[1])) {
            System.out.println("held");
            System.out.flush();
            while (System.in.read() >= 0) {
                // Hold the lock until the test closes standard input.
            }
        }
    }
}
