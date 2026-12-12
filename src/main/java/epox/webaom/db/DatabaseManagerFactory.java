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

import epox.webaom.util.PlatformPaths;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Factory for creating the appropriate DatabaseManager based on connection string.
 */
public final class DatabaseManagerFactory {

    private DatabaseManagerFactory() {}

    /**
     * Creates a DatabaseManager for the given connection string.
     *
     * @param connectionString JDBC connection string (e.g., "jdbc:sqlite:...", "jdbc:postgresql:...", "jdbc:mysql:...")
     * @return the appropriate DatabaseManager implementation, or null if unsupported
     */
    public static DatabaseManager create(String connectionString) {
        if (connectionString == null || connectionString.isEmpty()) {
            return createEmbedded();
        }
        Supplier<DatabaseManager> constructor = constructorFor(connectionString);
        return constructor == null ? null : constructor.get();
    }

    private static Supplier<DatabaseManager> constructorFor(String connectionString) {
        String lowerCase = connectionString.toLowerCase(Locale.ROOT);

        if (lowerCase.startsWith("jdbc:sqlite:")) {
            return SQLiteDatabaseManager::new;
        } else if (lowerCase.startsWith("jdbc:postgresql:")) {
            return PostgreSQLDatabaseManager::new;
        } else if (lowerCase.startsWith("jdbc:mysql:")) {
            return MySQLDatabaseManager::new;
        }
        return null;
    }

    /** Whether this explicit connection string names a database type {@link #create} supports. */
    public static boolean isSupported(String connectionString) {
        return connectionString != null && constructorFor(connectionString) != null;
    }

    /**
     * Creates a DatabaseManager for the embedded SQLite database.
     *
     * @return SQLiteDatabaseManager configured for the default embedded path
     */
    public static DatabaseManager createEmbedded() {
        return new SQLiteDatabaseManager();
    }

    /**
     * Gets the default embedded database connection string.
     *
     * @return JDBC connection string for the embedded SQLite database
     */
    public static String getEmbeddedConnectionString() {
        String dbPath = PlatformPaths.getDefaultEmbeddedDatabasePath();
        return "jdbc:sqlite:" + dbPath;
    }
}
