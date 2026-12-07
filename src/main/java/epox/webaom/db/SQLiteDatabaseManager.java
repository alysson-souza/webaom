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

package epox.webaom.db;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * SQLite-specific database manager implementation.
 */
public class SQLiteDatabaseManager extends DatabaseManager {
    private static final String SQLITE_JDBC_PREFIX = "jdbc:sqlite:";

    static {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new RuntimeException("SQLite JDBC driver not found", e);
        }
    }

    /**
     * SQL files for SQLite.
     * Index 0 = schema, Index 1-8 = migrations from version (index-1) to version index.
     */
    private static final String[] SQL_FILES = {
        "db00c.sql", // schema (creates at v9)
        "db03.sql", // v0 -> v1
        "db04.sql", // v1 -> v2
        "db05.sql", // v2 -> v3
        "db06.sql", // v3 -> v4
        "db07c.sql", // v4 -> v5
        "db08c.sql", // v5 -> v6
        "db09c.sql", // v6 -> v7
        "db10.sql", // v7 -> v8
        "db11.sql", // v8 -> v9
    };

    public SQLiteDatabaseManager() {
        this.username = null;
        this.password = null;
    }

    @Override
    protected String[] getSqlFiles() {
        return SQL_FILES;
    }

    @Override
    protected Statement createStatement() throws SQLException {
        // SQLite doesn't support scroll-sensitive or updatable result sets
        return connection.createStatement();
    }

    @Override
    protected Connection openConnection() throws SQLException {
        ensureParentDirectoryExists(connectionUrl);
        // SQLite doesn't need username/password
        return DriverManager.getConnection(connectionUrl);
    }

    private void ensureParentDirectoryExists(String jdbcUrl) throws SQLException {
        String databasePath = databasePath(jdbcUrl);
        if (databasePath == null) {
            return;
        }
        try {
            Path parentPath = Paths.get(databasePath).toAbsolutePath().getParent();
            if (parentPath != null && !Files.exists(parentPath)) {
                Files.createDirectories(parentPath);
            }
        } catch (Exception ex) {
            throw new SQLException("Failed to create SQLite database directory for: " + databasePath, ex);
        }
    }

    /**
     * Whether {@code jdbcUrl} names an SQLite database file that does not exist yet, so nothing is stored in it.
     * Opening it would create it.
     */
    public static boolean isMissingDatabaseFile(String jdbcUrl) {
        String databasePath = databasePath(jdbcUrl);
        if (databasePath == null) {
            return false;
        }
        try {
            // Only a file known to be absent: one in a folder that can't be searched may still exist.
            return Files.notExists(Paths.get(databasePath));
        } catch (Exception ex) {
            return false;
        }
    }

    /** The file an SQLite JDBC URL names, or null for an in-memory database or a URL of another kind. */
    public static Path databaseFile(String jdbcUrl) {
        String databasePath = databasePath(jdbcUrl);
        try {
            return databasePath == null
                    ? null
                    : Paths.get(databasePath).toAbsolutePath().normalize();
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * The path in the rest of an SQLite {@code file:} URI, as SQLite reads it: after an empty or {@code localhost}
     * authority, before any fragment, with each {@code %XX} escape decoded, and on Windows without the slash before
     * a drive letter. Null for any other authority, which SQLite refuses to open.
     */
    private static String fileUriPath(String uriRest) {
        String path = uriRest;
        int fragmentIndex = path.indexOf('#');
        if (fragmentIndex >= 0) {
            path = path.substring(0, fragmentIndex);
        }
        if (path.startsWith("//")) {
            int pathStart = path.indexOf('/', 2);
            String authority = pathStart < 0 ? path.substring(2) : path.substring(2, pathStart);
            if (!authority.isEmpty() && !authority.equals("localhost")) {
                return null;
            }
            path = pathStart < 0 ? "" : path.substring(pathStart);
        }
        path = decodePercentEscapes(path);
        if (File.separatorChar == '\\'
                && path.length() >= 3
                && path.charAt(0) == '/'
                && Character.isLetter(path.charAt(1))
                && path.charAt(2) == ':') {
            // file:///C:/webaom.db names C:/webaom.db on Windows.
            path = path.substring(1);
        }
        return path;
    }

    /** Decodes each {@code %} followed by two hex digits, as SQLite does, and keeps any other {@code %} as it is. */
    private static String decodePercentEscapes(String text) {
        if (text.indexOf('%') < 0) {
            return text;
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream decoded = new ByteArrayOutputStream(bytes.length);
        for (int index = 0; index < bytes.length; index++) {
            int high = index + 2 < bytes.length ? Character.digit(bytes[index + 1], 16) : -1;
            int low = index + 2 < bytes.length ? Character.digit(bytes[index + 2], 16) : -1;
            if (bytes[index] == '%' && high >= 0 && low >= 0) {
                decoded.write(high * 16 + low);
                index += 2;
            } else {
                decoded.write(bytes[index]);
            }
        }
        return decoded.toString(StandardCharsets.UTF_8);
    }

    /** The file an SQLite JDBC URL makes the driver open, read as the driver reads it, or null for none. */
    private static String databasePath(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.regionMatches(true, 0, SQLITE_JDBC_PREFIX, 0, SQLITE_JDBC_PREFIX.length())) {
            return null;
        }

        String databasePath = withoutDriverSettings(jdbcUrl.substring(SQLITE_JDBC_PREFIX.length()));
        if (databasePath.isEmpty() || databasePath.startsWith(":memory:") || databasePath.startsWith(":resource:")) {
            return null;
        }

        if (databasePath.startsWith("file:")) {
            if (databasePath.startsWith("file::memory:")) {
                return null;
            }
            // SQLite reads the rest of a file: URI from '?' on as its query; a plain file name keeps its '?'.
            int queryIndex = databasePath.indexOf('?');
            if (queryIndex >= 0) {
                databasePath = databasePath.substring(0, queryIndex);
            }
            databasePath = fileUriPath(databasePath.substring("file:".length()));
            if (databasePath == null) {
                return null;
            }
        }

        // No ~ expansion: the driver opens ~/webaom.db as a folder called ~ in the working directory.
        return databasePath;
    }

    /**
     * Drops the {@code key=value} parameters after a {@code '?'} that the driver takes as its own settings, such
     * as {@code journal_mode=WAL}, keeping any other parameter in the name as the driver does. The driver reads the
     * parameters last to first and keeps them in that order, so {@code a.db?x=1&y=2} opens {@code a.db?y=2&x=1}.
     */
    private static String withoutDriverSettings(String address) {
        int queryIndex = address.indexOf('?');
        if (queryIndex < 0) {
            return address;
        }
        StringBuilder kept = new StringBuilder(address.substring(0, queryIndex));
        int keptParameters = 0;
        String[] parameters = address.substring(queryIndex + 1).split("&");
        for (int index = parameters.length - 1; index >= 0; index--) {
            String trimmed = parameters[index].trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            String key = trimmed.split("=")[0].trim().toLowerCase(Locale.ROOT);
            if (DriverSettings.NAMES.contains(key)) {
                continue;
            }
            kept.append(keptParameters++ == 0 ? '?' : '&').append(trimmed);
        }
        return kept.toString();
    }

    /**
     * The setting names the SQLite driver reads from a URL: the names of its {@code SQLiteConfig.Pragma} values.
     * The driver is a runtime dependency only, so they are read reflectively, once.
     */
    private static final class DriverSettings {
        static final Set<String> NAMES = load();

        private static Set<String> load() {
            try {
                Class<?> pragma = Class.forName("org.sqlite.SQLiteConfig$Pragma");
                Method name = pragma.getMethod("getPragmaName");
                Set<String> names = new HashSet<>();
                for (Object value : pragma.getEnumConstants()) {
                    names.add((String) name.invoke(value));
                }
                return Set.copyOf(names);
            } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
                // Without the driver no SQLite database opens, so which file it would have opened is moot.
                return Set.of();
            }
        }
    }

    @Override
    protected int getLastInsertId() throws SQLException {
        try (ResultSet rs = statement.executeQuery("SELECT last_insert_rowid()")) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        }
        return -1;
    }

    @Override
    protected String escapeString(String value) {
        if (value == null) {
            return "";
        }
        // SQLite uses doubled single quotes for escaping
        return value.replace("'", "''");
    }

    @Override
    public String quoteString(String value) {
        if (value == null) {
            return "NULL";
        }
        return "'" + escapeString(value) + "'";
    }
}
