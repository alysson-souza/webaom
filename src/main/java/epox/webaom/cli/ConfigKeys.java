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

import epox.webaom.FileHandler;
import epox.webaom.Options;
import epox.webaom.net.AniDBConnectionSettings;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The settings {@code config get}, {@code config set} and {@code config keys} name. {@link Options} stores values
 * by position, so this table maps each name to its option, type and validation. Only settings that matter without
 * the desktop app are named; credentials go through {@code login} and {@code logout}.
 */
final class ConfigKeys {
    /** One named setting: how to read it for display and how to validate and store a new value. */
    record Key(
            String name,
            String type,
            String description,
            Function<Options, Object> read,
            BiConsumer<Options, String> write) {
        /**
         * Validates {@code value} and stores it in {@code options}.
         *
         * @throws IllegalArgumentException naming the key and what it accepts, when {@code value} is invalid
         */
        void set(Options options, String value) {
            write.accept(options, value);
        }

        Object get(Options options) {
            return read.apply(options);
        }
    }

    private static final Set<String> BOOLEAN_TRUE = Set.of("true", "yes", "on");
    private static final Set<String> BOOLEAN_FALSE = Set.of("false", "no", "off");
    private static final Set<String> CREDENTIALS =
            Set.of("anidb.username", "anidb.user", "anidb.password", "anidb.api-key", "anidb.apikey");
    private static final int MIN_DELAY_SECONDS = AniDBConnectionSettings.MIN_PACKET_DELAY_MILLIS / 1000;
    // The desktop app's slider ends here and would lower a longer delay to it the next time it saves its settings.
    private static final int MAX_DELAY_SECONDS = AniDBConnectionSettings.MAX_PACKET_DELAY_SECONDS;

    static final List<Key> KEYS = List.of(
            text("anidb.host", Options.STR_HOST_URL, "AniDB UDP API host.", false),
            integer("anidb.port", Options.INT_REMOTE_PORT, 1, 65_535, "AniDB UDP API port."),
            integer("anidb.local-port", Options.INT_LOCAL_PORT, 0, 65_535, "Local UDP port; 0 lets the system pick."),
            integer("anidb.timeout", Options.INT_TIMEOUT, 10, 60, "Seconds to wait for an AniDB reply."),
            integer(
                    "anidb.delay",
                    Options.INT_DATAGRAM_DELAY,
                    MIN_DELAY_SECONDS,
                    MAX_DELAY_SECONDS,
                    "Seconds between AniDB requests, " + MIN_DELAY_SECONDS + " to " + MAX_DELAY_SECONDS
                            + "; AniDB's long-term limit is one every " + MIN_DELAY_SECONDS + "."),
            bool("anidb.keep-alive", Options.BOOL_NAT_KEEP_ALIVE, "Keep the connection open through NAT routers."),
            bool("hash.crc32", Options.BOOL_HASH_CRC, "Also compute CRC32 when identifying."),
            bool("hash.md5", Options.BOOL_HASH_MD5, "Also compute MD5 when identifying."),
            bool("hash.sha1", Options.BOOL_HASH_SHA, "Also compute SHA-1 when identifying."),
            bool("hash.tth", Options.BOOL_HASH_TTH, "Also compute TTH when identifying."),
            new Key(
                    "files.extensions",
                    "list",
                    "File types to process, separated by commas.",
                    ConfigKeys::extensions,
                    ConfigKeys::setExtensions),
            bool("mylist.add", Options.BOOL_ADD_FILE, "Add identified files to MyList (process, desktop app)."),
            new Key(
                    "mylist.state",
                    Arrays.stream(Cli.MylistState.values())
                            .map(ConfigKeys::stateName)
                            .collect(Collectors.joining("|")),
                    "Where new MyList entries say the file is kept.",
                    options -> stateName(options.getInteger(Options.INT_FILE_STATE)),
                    ConfigKeys::setState),
            bool("mylist.watched", Options.BOOL_WATCHED, "Mark new MyList entries watched."),
            text("mylist.source", Options.STR_SOURCE_FOLDER, "Source on new MyList entries.", true),
            text("mylist.storage", Options.STR_STORAGE, "Storage on new MyList entries.", true),
            text("mylist.other", Options.STR_OTHER_INFO, "Note on new MyList entries.", true),
            bool(
                    "rename.auto",
                    Options.BOOL_AUTO_RENAME,
                    "Rename identified files by the rules (process, desktop app)."),
            new Key(
                    "database.url",
                    "text",
                    "JDBC URL of the database; empty for the built-in SQLite database. Shown redacted.",
                    options -> {
                        String configured = options.getString(Options.STR_DATABASE_URL);
                        return configured == null || configured.isBlank() ? "" : Cli.databaseLocation(options);
                    },
                    ConfigKeys::setDatabaseUrl));

    private ConfigKeys() {}

    /**
     * The key called {@code name}.
     *
     * @throws IllegalArgumentException for a name not in the table, saying where credentials and the list go
     */
    static Key find(String name, Path profile) {
        for (Key key : KEYS) {
            if (key.name().equals(name)) {
                return key;
            }
        }
        if (CREDENTIALS.contains(name.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("AniDB credentials are not settings: save them with `"
                    + LaunchedCommand.command("login", profile) + "` and remove them with `"
                    + LaunchedCommand.command("logout", profile) + "`.");
        }
        throw new IllegalArgumentException("Unknown setting '" + name + "'. Run `"
                + LaunchedCommand.command("config keys", profile) + "` to list the settings.");
    }

    private static Key bool(String name, int option, String description) {
        return new Key(
                name,
                "boolean",
                description,
                options -> options.getBoolean(option),
                (options, value) -> options.setBoolean(option, parseBoolean(name, value)));
    }

    private static Key integer(String name, int option, int min, int max, String description) {
        return new Key(
                name,
                "integer",
                description,
                options -> options.getInteger(option),
                (options, value) -> options.setInteger(option, parseInteger(name, value, min, max)));
    }

    private static Key text(String name, int option, String description, boolean emptyAllowed) {
        return new Key(
                name,
                "text",
                description,
                options -> {
                    String value = options.getString(option);
                    return value == null ? "" : value;
                },
                (options, value) -> {
                    if (!emptyAllowed && value.isBlank()) {
                        throw new IllegalArgumentException(name + " can't be empty.");
                    }
                    value.chars()
                            .filter(character ->
                                    Character.isISOControl(character) && character != '\t' && character != '\n')
                            .findFirst()
                            .ifPresent(character -> {
                                throw new IllegalArgumentException(String.format(
                                        "%s can't contain control characters (found U+%04X).", name, character));
                            });
                    options.setString(option, value);
                });
    }

    private static boolean parseBoolean(String name, String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (BOOLEAN_TRUE.contains(normalized)) {
            return true;
        }
        if (BOOLEAN_FALSE.contains(normalized)) {
            return false;
        }
        throw new IllegalArgumentException(name + " is true or false, not '" + value + "'.");
    }

    private static int parseInteger(String name, String value, int min, int max) {
        int parsed;
        try {
            parsed = Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " is a whole number, not '" + value + "'.");
        }
        if (parsed < min) {
            String reason = name.equals("anidb.delay")
                    ? " seconds: AniDB allows one request every " + MIN_DELAY_SECONDS + " seconds over a long run."
                    : ".";
            throw new IllegalArgumentException(name + " must be at least " + min + reason);
        }
        if (parsed > max) {
            throw new IllegalArgumentException(name + " must be at most " + max + ".");
        }
        return parsed;
    }

    private static String stateName(Cli.MylistState state) {
        return state.name().toLowerCase(Locale.ROOT);
    }

    private static String stateName(int apiValue) {
        for (Cli.MylistState state : Cli.MylistState.values()) {
            if (state.apiValue() == apiValue) {
                return stateName(state);
            }
        }
        return stateName(Cli.MylistState.UNKNOWN);
    }

    private static void setState(Options options, String value) {
        for (Cli.MylistState state : Cli.MylistState.values()) {
            if (stateName(state).equalsIgnoreCase(value.trim())) {
                options.setInteger(Options.INT_FILE_STATE, state.apiValue());
                return;
            }
        }
        throw new IllegalArgumentException("mylist.state is one of "
                + Arrays.stream(Cli.MylistState.values())
                        .map(ConfigKeys::stateName)
                        .collect(Collectors.joining(", "))
                + ", not '" + value + "'.");
    }

    /** The extensions in effect: the saved list, or the defaults when none was ever saved. */
    private static String extensions(Options options) {
        FileHandler handler = new FileHandler();
        handler.loadOptions(options);
        return Arrays.stream(handler.allowedExtensions.getStrings())
                .map(String::valueOf)
                .collect(Collectors.joining(","));
    }

    private static void setExtensions(Options options, String value) {
        Set<String> extensions = FileDiscovery.normalizeExtensions(value.split(","));
        if (extensions.isEmpty()) {
            throw new IllegalArgumentException("files.extensions needs at least one file type, such as mkv,mp4.");
        }
        FileHandler handler = new FileHandler();
        extensions.forEach(handler::addExtension);
        handler.saveOptions(options);
    }

    private static void setDatabaseUrl(Options options, String value) {
        String url = value.trim();
        if (!url.isEmpty() && !CliApplication.isSupportedDatabaseUrl(url)) {
            throw new IllegalArgumentException(
                    "database.url must start with jdbc:sqlite:, jdbc:postgresql: or jdbc:mysql:, or be empty for "
                            + "the built-in database.");
        }
        options.setString(Options.STR_DATABASE_URL, url);
    }
}
