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

import epox.av.FileInfo;
import epox.util.StringUtilities;
import epox.webaom.AppContext;
import epox.webaom.Job;
import epox.webaom.data.AniDBEntity;
import epox.webaom.data.AniDBFile;
import epox.webaom.data.Anime;
import epox.webaom.data.Episode;
import epox.webaom.data.Group;
import epox.webaom.io.RemoteFileResolver;
import java.io.File;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Abstract base class for database operations. Subclasses implement database-specific behavior.
 */
public abstract class DatabaseManager {

    /** Cache index for Anime objects. */
    public static final int INDEX_ANIME = 0;
    /** Cache index for Episode objects. */
    public static final int INDEX_EPISODE = 1;
    /** Cache index for Group objects. */
    public static final int INDEX_GROUP = 2;
    /** Cache index for AFile objects. */
    public static final int INDEX_FILE = 3;
    /** Cache index for Job objects. */
    public static final int INDEX_JOB = 4;
    /** Total count of cache indices (array size). */
    public static final int INDEX_COUNT = 5;
    /** A job lookup failed. A successful lookup with no matching row returns -1. */
    public static final int JOB_READ_FAILED = -2;

    /** {@link #getStoredSchemaVersion()} of a database that holds no WebAOM schema. */
    public static final int NO_SCHEMA = -1;
    /** The schema version found in a database from before the migration chain (the {@code mylist} table). */
    private static final int UNMIGRATABLE_SCHEMA = -2;
    /** A schema older than this is upgraded only with the user's consent. */
    private static final int OLDEST_SCHEMA_UPGRADED_WITHOUT_CONSENT = 4;

    /** SQL query for loading jobs with file, episode, and directory data. */
    protected static final String SQL_JOB_QUERY =
            "select d.name,j.name,j.status,j.jobs_visible,j.alt_visible,j.orig,j.ed2k,j.md5,j.sha1,j.tth,"
                    + "j.crc32,j.size,j.did,j.uid,j.lid,j.avxml,f.fid,f.aid,f.eid,f.gid,f.def_name,f.state,f.size,"
                    + "f.ed2k,f.md5,f.sha1,f.crc32,f.dublang,f.sublang,f.quality,f.ripsource,f.audio,f.video,"
                    + "f.resolution,f.ext,f.len,e.eid,e.number,e.english,e.romaji,e.kanji,j.remote_uri,j.mtime "
                    + "from dtb d,jtb j,ftb f,etb e where d.did=j.did and j.fid=f.fid and f.eid=e.eid"
                    + " and (j.jobs_visible<>0 or j.alt_visible<>0)";

    protected final Map<String, Integer> directoryIdCache = new HashMap<>();

    protected Connection connection;
    protected Statement statement;
    protected String connectionUrl;
    protected String username;
    protected String password;

    protected PreparedStatement[] updateStatements;
    protected PreparedStatement[] insertStatements;

    protected boolean isConnectionReady = false;
    protected boolean isInitialized = false;
    protected boolean loadAllJobs = false;
    protected final boolean shouldCleanDatabase = false;
    protected boolean debug = false;
    private boolean unsupportedFutureSchemaDetected = false;
    private boolean unsupportedLegacySchemaDetected = false;
    private boolean legacySchemaUpgradeDeclined = false;
    private String schemaFailureDetail;
    private String driverFailureDetail;
    private boolean schemaWasCreated = false;
    private int storedSchemaVersion = NO_SCHEMA;
    /** Opened by {@link #initializeWithoutMigrating}: the schema is the stored one, and nothing is written. */
    private boolean readOnly = false;

    private boolean uiPromptsAvailable = true;
    private BooleanSupplier legacySchemaUpgradeConfirmationSource;
    private Runnable schemaUpgradeNotice;

    // ========== Debug control ==========

    public void setDebug(boolean enabled) {
        this.debug = enabled;
    }

    public boolean isDebug() {
        return debug;
    }

    public void setLoadAllJobs(boolean loadAll) {
        this.loadAllJobs = loadAll;
    }

    public boolean isLoadAllJobs() {
        return loadAllJobs;
    }

    /**
     * Overrides how {@link #confirmLegacySchemaUpgrade()} obtains consent for a legacy schema upgrade. The
     * CLI's {@code db upgrade} command uses this to grant explicit, one-time consent without touching the
     * desktop confirmation dialog, which keeps using {@link AppContext#confirm} when this is left unset.
     */
    public void setLegacySchemaUpgradeConfirmationSource(BooleanSupplier confirmationSource) {
        this.legacySchemaUpgradeConfirmationSource = confirmationSource;
    }

    /** Notifies the caller before an existing schema is upgraded, after any required consent. */
    public void setSchemaUpgradeNotice(Runnable notice) {
        schemaUpgradeNotice = notice;
    }

    /**
     * Declares whether a desktop UI is available to show schema prompts and warnings.
     *
     * <p>Headless callers set this false. {@link AppContext#confirm} and {@link AppContext#dialog} fall
     * back to printing their body text on stderr when there is no component, which on a terminal means a
     * user is shown a dialog's wording — including questions they have no way to answer — ahead of the
     * real error. Callers that turn this off are expected to report the outcome themselves from
     * {@link #hasUnsupportedFutureSchema()} and friends.
     */
    public void setUiPromptsAvailable(boolean available) {
        this.uiPromptsAvailable = available;
    }

    // ========== Abstract methods for database-specific behavior ==========

    /**
     * Returns all SQL files for this database type.
     * Index 0 = schema file (db00*.sql) for new database creation.
     * Index 1-6 = migration files to upgrade from version (index-1) to version index.
     * Example: index 1 = v0→v1, index 5 = v4→v5, index 6 = v5→v6.
     */
    protected abstract String[] getSqlFiles();

    /** Creates a Statement appropriate for this database type. */
    protected abstract Statement createStatement() throws SQLException;

    /** Gets the last inserted auto-increment ID. */
    protected abstract int getLastInsertId() throws SQLException;

    /** Escapes a string value for use in SQL queries. */
    protected abstract String escapeString(String value);

    /** Quotes a string value for use in SQL, handling null. */
    public abstract String quoteString(String value);

    /** Opens a connection to the database. */
    protected abstract Connection openConnection() throws SQLException;

    // ========== Common initialization ==========

    public boolean initialize(String databaseString) {
        if (isInitialized) {
            return false;
        }
        resetSchemaState();
        try {
            parseConnectionString(databaseString);

            if (!connect()) {
                return false;
            }
            if (!updateSchema()) {
                shutdown();
                return false;
            }
            if (!prepareStatements()) {
                shutdown();
                return false;
            }
            if (shouldCleanDatabase) {
                cleanDatabase();
            }
            return true;
        } catch (Exception e) {
            log("Database initialization failed: " + e.getMessage());
            e.printStackTrace();
            AppContext.dialog("Database:", e.toString());
        }
        return false;
    }

    /**
     * Opens an existing database to read it, leaving it exactly as it is: its schema is checked but never created
     * or migrated, and the methods that write refuse. A schema older than this build's is read as its migrations
     * would leave it, so {@link #getStoredSchemaVersion()} can be below {@link #getSupportedSchemaVersion()}.
     *
     * <p>Returns false when the database cannot be read as it is; the reasons are reported as for
     * {@link #initialize(String)}, with a pre-v4 schema reported as an upgrade without consent. A database holding
     * no WebAOM schema stores nothing: it is closed again, {@link #isConnected()} stays false, and this returns
     * true with the stored version {@link #NO_SCHEMA}.
     */
    public boolean initializeWithoutMigrating(String databaseString) {
        if (isInitialized) {
            return false;
        }
        resetSchemaState();
        try {
            parseConnectionString(databaseString);
            if (!connect()) {
                return false;
            }
            storedSchemaVersion = detectSchemaVersion();
            int supportedVersion = getSupportedSchemaVersion();
            boolean readable = false;
            if (storedSchemaVersion == NO_SCHEMA) {
                log("No WebAOM schema found; nothing is stored");
            } else if (storedSchemaVersion > supportedVersion) {
                rejectFutureSchema(storedSchemaVersion, supportedVersion);
            } else if (storedSchemaVersion >= OLDEST_SCHEMA_UPGRADED_WITHOUT_CONSENT) {
                readable = true;
            } else if (storedSchemaVersion != UNMIGRATABLE_SCHEMA) {
                legacySchemaUpgradeDeclined = true;
            }
            if (!readable) {
                shutdown();
                return storedSchemaVersion == NO_SCHEMA;
            }
            readOnly = true;
            // Version alone cannot tell whether an earlier upgrade left the job tables incomplete.
            // Check the query used by doctor, jobs and MyList without loading any library rows.
            statement.executeQuery(jobQuery() + " and 1=0").close();
            isInitialized = true;
            log("Opened schema version " + storedSchemaVersion + " without migrating it");
            return true;
        } catch (Exception e) {
            schemaFailureDetail = e.getMessage();
            log("Database check failed: " + e.getMessage());
            shutdown();
        }
        return false;
    }

    private void resetSchemaState() {
        unsupportedFutureSchemaDetected = false;
        unsupportedLegacySchemaDetected = false;
        legacySchemaUpgradeDeclined = false;
        schemaFailureDetail = null;
        driverFailureDetail = null;
        schemaWasCreated = false;
        storedSchemaVersion = NO_SCHEMA;
        readOnly = false;
    }

    protected void parseConnectionString(String databaseString) {
        String lowercaseDbString = databaseString.toLowerCase();
        int passwordIndex = lowercaseDbString.indexOf("&password=");
        if (passwordIndex < 0) {
            passwordIndex = databaseString.length();
        } else {
            password = databaseString.substring(passwordIndex + 10);
        }
        int userIndex = lowercaseDbString.indexOf("?user=");
        if (userIndex < 0) {
            userIndex = passwordIndex;
        } else {
            username = databaseString.substring(userIndex + 6, passwordIndex);
        }
        connectionUrl = databaseString.substring(0, userIndex);
    }

    /** Loads a driver only when its database is opened. The lite JAR and native apps omit external drivers. */
    protected void requireExternalDriver(String className, String database) throws SQLException {
        try {
            Class.forName(className);
        } catch (ClassNotFoundException | LinkageError failure) {
            driverFailureDetail = "The " + database
                    + " driver is unavailable in this build. Use the full JAR or select built-in SQLite.";
            throw new SQLException(driverFailureDetail, failure);
        }
    }

    /** User-facing advice when the selected database driver is unavailable. */
    public String getDriverFailureDetail() {
        return driverFailureDetail;
    }

    protected boolean connect() {
        isConnectionReady = false;
        closeConnection();

        try {
            log("Connecting to database");
            connection = openConnection();
            statement = createStatement();
            log("Database connection established successfully");
            isConnectionReady = true;
            return true;
        } catch (SQLException ex) {
            log("Database connection failed: " + ex.getMessage());
            if (driverFailureDetail != null && uiPromptsAvailable) {
                AppContext.dialog("Database driver unavailable", driverFailureDetail);
            }
            return false;
        }
    }

    protected void closeConnection() {
        if (connection != null) {
            try {
                connection.close();
            } catch (SQLException ex) {
                // ignore
            }
        }
    }

    protected boolean prepareStatements() {
        try {
            log("Preparing SQL statements...");
            updateStatements = new PreparedStatement[INDEX_COUNT];
            updateStatements[INDEX_ANIME] = connection.prepareStatement(
                    "update atb set romaji=?,kanji=?,english=?,year=?,episodes=?,last_ep=?,type=?,genre=?,img=0 where"
                            + " aid=?");
            updateStatements[INDEX_EPISODE] =
                    connection.prepareStatement("update etb set english=?,kanji=?,romaji=?,number=? where eid=?");
            updateStatements[INDEX_FILE] = connection.prepareStatement("update ftb set"
                + " aid=?,eid=?,gid=?,def_name=?,state=?,size=?,len=?,ed2k=?,md5=?,sha1=?,crc32=?,dublang=?,sublang=?,quality=?,ripsource=?,audio=?,video=?,resolution=?,ext=?"
                + " where fid=?");
            updateStatements[INDEX_GROUP] = connection.prepareStatement("update gtb set name=?,short=? where gid=?");
            updateStatements[INDEX_JOB] = connection.prepareStatement(
                    "update jtb set name=?,did=?,status=?,jobs_visible=?,alt_visible=?,md5=?,sha1=?,tth=?,crc32=?,"
                            + "fid=?,lid=?,avxml=?,remote_uri=?,mtime=case when mtime=0 and ?=0 then 0 else ? end "
                            + "where size=? and ed2k=?");

            insertStatements = new PreparedStatement[INDEX_COUNT];
            insertStatements[INDEX_ANIME] = connection.prepareStatement(
                    "insert into atb (romaji,kanji,english,year,episodes,last_ep,type,genre,img,aid) values"
                            + " (?,?,?,?,?,?,?,?,0,?)");
            insertStatements[INDEX_EPISODE] =
                    connection.prepareStatement("insert into etb (english,kanji,romaji,number,eid) values (?,?,?,?,?)");
            insertStatements[INDEX_FILE] = connection.prepareStatement("insert into ftb"
                + " (aid,eid,gid,def_name,state,size,len,ed2k,md5,sha1,crc32,dublang,sublang,quality,ripsource,audio,video,resolution,ext,fid)"
                + " values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
            insertStatements[INDEX_GROUP] =
                    connection.prepareStatement("insert into gtb (name,short,gid) values (?,?,?)");
            insertStatements[INDEX_JOB] = connection.prepareStatement(
                    "insert into jtb (name,did,status,jobs_visible,alt_visible,md5,sha1,tth,crc32,fid,lid,avxml,"
                            + "remote_uri,mtime,size,ed2k,orig,uid) values (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,1)");

            isInitialized = true;
            log("SQL statements prepared successfully");
            return true;
        } catch (SQLException ex) {
            log("Failed to prepare SQL statements: " + ex.getMessage());
            ex.printStackTrace();
            return false;
        }
    }

    // ========== Schema management ==========

    protected boolean updateSchema() {
        log("Checking database schema...");
        try {
            int version = detectSchemaVersion();
            storedSchemaVersion = version;
            if (version == UNMIGRATABLE_SCHEMA) {
                return false;
            }
            String[] sqlFiles = getSqlFiles();

            if (version != NO_SCHEMA) {
                log("Detected existing database with schema version " + version);

                if (!validateExistingSchemaVersion(version)) {
                    return false;
                }

                if (version < getSupportedSchemaVersion() && schemaUpgradeNotice != null) {
                    schemaUpgradeNotice.run();
                }
                // Apply migrations from current version to latest
                applySchemaChanges(() -> {
                    for (int v = version + 1; v < sqlFiles.length; v++) {
                        log("Applying migration: " + sqlFiles[v]);
                        executeSchemaBatch(prepareSchemaSql(readSchemaFile(sqlFiles[v])));
                    }
                });
            } else {
                // New database - use schema file at index 0
                log("No existing database found, creating new schema...");
                log("Using schema file: " + sqlFiles[0]);
                applySchemaChanges(() -> executeSchemaBatch(prepareSchemaSql(readSchemaFile(sqlFiles[0]))));
                schemaWasCreated = true;
                log("Database schema created successfully");
            }
        } catch (Exception ex) {
            schemaFailureDetail = ex.getMessage();
            log("Schema update failed: " + ex.getMessage());
            return false;
        }
        log("Database schema is up to date");
        return true;
    }

    /**
     * The schema version the database records, {@link #NO_SCHEMA} when it holds none, or
     * {@link #UNMIGRATABLE_SCHEMA} (marked as such) when it predates the migration chain.
     */
    private int detectSchemaVersion() throws SQLException {
        // Check for ancient legacy schema (mylist table from ~2005)
        ResultSet legacy = query("select state from mylist where lid=0", true);
        if (legacy != null) {
            try (legacy) {
                if (legacy.next()) {
                    log("Detected legacy database schema (mylist table) - too old to migrate");
                    markUnsupportedLegacySchema();
                    return UNMIGRATABLE_SCHEMA;
                }
            }
        }
        ResultSet read = query("select ver from vtb", true);
        if (read == null) {
            // query() hides why the read failed. Only a missing table means no schema: a file that is no database
            // or a lock held past the busy timeout fails here, and a table that cannot be read fails below.
            if (!tableExists("vtb")) {
                return NO_SCHEMA;
            }
            read = statement.executeQuery("select ver from vtb");
        }
        try (ResultSet version = read) {
            if (!version.next()) {
                // Every schema WebAOM creates records its version, so an empty table is damage, not an empty
                // database: reading it as one would show no jobs, and creating a schema over it would fail.
                throw new SQLException("The database records no schema version: table vtb is empty.");
            }
            return version.getInt(1);
        }
    }

    /** Whether the database's catalog lists a table of this name, so that a failed read is not taken for none. */
    private boolean tableExists(String tableName) throws SQLException {
        try (ResultSet tables = connection.getMetaData().getTables(connection.getCatalog(), null, tableName, null)) {
            return tables.next();
        }
    }

    /** Hook for dialects that must rewrite the shipped schema SQL. */
    protected String prepareSchemaSql(String sqlBatch) {
        return sqlBatch;
    }

    /**
     * Whether this dialect rolls schema changes back with the surrounding transaction. MySQL commits
     * implicitly on DDL, so a failure part-way through a migration file cannot be undone there.
     */
    protected boolean supportsTransactionalSchemaChanges() {
        return true;
    }

    /** A database change that may fail part-way through. */
    @FunctionalInterface
    protected interface DatabaseChange {
        void apply() throws SQLException;
    }

    /**
     * Runs schema work inside a transaction where the dialect supports it, so a migration that fails
     * part-way leaves nothing behind.
     */
    protected void applySchemaChanges(DatabaseChange change) throws SQLException {
        if (connection == null || !supportsTransactionalSchemaChanges()) {
            change.apply();
            return;
        }
        inTransaction(change);
    }

    private void inTransaction(DatabaseChange change) throws SQLException {
        boolean previousAutoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            change.apply();
            connection.commit();
        } catch (SQLException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            throw ex;
        } catch (RuntimeException ex) {
            try {
                connection.rollback();
            } catch (SQLException rollbackFailure) {
                ex.addSuppressed(rollbackFailure);
            }
            throw ex;
        } finally {
            try {
                connection.setAutoCommit(previousAutoCommit);
            } catch (SQLException ignored) {
                // Best-effort restore; the caller is already handling any real failure.
            }
        }
    }

    /**
     * Executes a schema batch, stopping at the first statement that fails.
     *
     * <p>Every migration file ends by stamping the new version number. Swallowing an earlier failure
     * would leave a database that claims to be migrated while missing the columns the rest of the
     * application selects, which is unrecoverable. Failing here keeps the recorded version on its old
     * value so the upgrade can be diagnosed and retried.
     */
    private static String readSchemaFile(String name) throws SQLException {
        String sql = AppContext.getFileString(name);
        if (sql == null) {
            throw new SQLException("Schema file " + name + " is missing from this build of WebAOM");
        }
        return sql;
    }

    protected void executeSchemaBatch(String sqlBatch) throws SQLException {
        for (String rawStatement : sqlBatch.split(";")) {
            String sql = rawStatement.trim();
            if (sql.isEmpty()) {
                continue;
            }
            try {
                statement.execute(sql);
            } catch (SQLException ex) {
                throw new SQLException(
                        "Schema statement failed [" + summarizeStatement(sql) + "]: " + ex.getMessage(), ex);
            }
        }
    }

    private static String summarizeStatement(String sql) {
        String collapsed = sql.replaceAll("\\s+", " ").trim();
        return collapsed.length() <= 90 ? collapsed : collapsed.substring(0, 87) + "...";
    }

    /** The reason the last schema update failed, or null when it did not fail. */
    public String getSchemaFailureDetail() {
        return schemaFailureDetail;
    }

    /** True when the last successful initialize created the schema rather than finding an existing one. */
    public boolean wasSchemaCreated() {
        return schemaWasCreated;
    }

    /** The schema version this build creates and migrates to. */
    public int getSupportedSchemaVersion() {
        return getSqlFiles().length - 1;
    }

    /**
     * The schema version the database recorded when it was last opened, before any migration, or {@link #NO_SCHEMA}
     * when it held none.
     */
    public int getStoredSchemaVersion() {
        return storedSchemaVersion;
    }

    protected boolean validateExistingSchemaVersion(int version) {
        int supportedVersion = getSupportedSchemaVersion();
        if (version > supportedVersion) {
            rejectFutureSchema(version, supportedVersion);
            return false;
        }
        if (version < OLDEST_SCHEMA_UPGRADED_WITHOUT_CONSENT && !confirmLegacySchemaUpgrade()) {
            legacySchemaUpgradeDeclined = true;
            return false;
        }
        return true;
    }

    private void rejectFutureSchema(int version, int supportedVersion) {
        unsupportedFutureSchemaDetected = true;
        log("Detected newer database schema version " + version + " but this build only supports up to schema version "
                + supportedVersion);
        showFutureSchemaWarning(version, supportedVersion);
    }

    /**
     * Records that the schema predates the migration chain entirely. Subclasses that override
     * {@link #updateSchema()} must call this from their own ancient-schema branch, or callers cannot tell
     * an unmigratable database apart from a generic open failure.
     */
    protected void markUnsupportedLegacySchema() {
        unsupportedLegacySchemaDetected = true;
    }

    protected boolean confirmLegacySchemaUpgrade() {
        if (legacySchemaUpgradeConfirmationSource != null) {
            return legacySchemaUpgradeConfirmationSource.getAsBoolean();
        }
        if (!uiPromptsAvailable) {
            // Fail closed without printing a dialog the caller cannot answer.
            return false;
        }
        return AppContext.confirm("Warning", """
            The database definition has to be upgraded.
            This will make it incompatible with previous versions of WebAOM.
            Do you want to continue? (Backup now, if needed.)\
            """, "Yes", "No");
    }

    protected void showFutureSchemaWarning(int detectedVersion, int supportedVersion) {
        if (!uiPromptsAvailable) {
            return;
        }
        AppContext.dialog("Warning", buildFutureSchemaWarningMessage(detectedVersion, supportedVersion));
    }

    static String buildFutureSchemaWarningMessage(int detectedVersion, int supportedVersion) {
        return """
            This data is from a newer version of WebAOM.

            Please update WebAOM.\
            """;
    }

    protected void executeStatements(String sqlBatch) {
        String[] statements = sqlBatch.split(";");
        for (String sql : statements) {
            sql = sql.trim();
            if (!sql.isEmpty()) {
                exec(sql, true);
            }
        }
    }

    // ========== Core SQL operations ==========

    protected boolean exec(String command, boolean silent) {
        if (!isConnectionReady) {
            return false;
        }
        try {
            if (!silent) {
                log("} " + command);
            }
            statement.execute(command);
            return true;
        } catch (SQLException ex) {
            if (!silent) {
                log("! DB Error: " + ex.getMessage());
                ex.printStackTrace();
            }
            return false;
        }
    }

    protected ResultSet query(String command, boolean silent) {
        if (!isConnectionReady) {
            return null;
        }
        try {
            if (!silent) {
                log("} " + command);
            }
            return statement.executeQuery(command);
        } catch (SQLException ex) {
            if (!silent) {
                log("! DB Error: " + ex.getMessage());
            }
            return null;
        }
    }

    // ========== Directory ID management ==========

    public int getDirectoryId(String path) {
        if (!isInitialized) {
            return -1;
        }
        if (path == null) {
            path = "";
        }
        try {
            String escapedPath = escapeString(path);
            Integer cachedId = directoryIdCache.get(path);
            if (cachedId != null) {
                return cachedId;
            }

            ResultSet rs = query("select did from dtb where name='" + escapedPath + "'", false);
            if (rs != null && rs.next()) {
                int directoryId = rs.getInt(1);
                rs.close();
                directoryIdCache.put(path, directoryId);
                return directoryId;
            }
            if (rs != null) rs.close();
            if (readOnly) {
                // Nothing is stored under a directory the database doesn't know.
                return -1;
            }

            // Insert new directory
            log("} insert into dtb (name) values ('" + escapedPath + "')");
            statement.executeUpdate("insert into dtb (name) values ('" + escapedPath + "')");
            int directoryId = getLastInsertId();
            if (directoryId > 0) {
                directoryIdCache.put(path, directoryId);
            }
            return directoryId;
        } catch (SQLException ex) {
            ex.printStackTrace();
        }
        return -1;
    }

    // ========== Entity operations ==========

    public synchronized AniDBEntity getGeneric(int entityId, int entityType) {
        if (!isInitialized) {
            return null;
        }
        try {
            if (entityType == INDEX_EPISODE) {
                ResultSet rs = query("select english,kanji,romaji,number from etb where eid=" + entityId, false);
                if (rs != null && rs.next()) {
                    Episode episode = new Episode(entityId);
                    episode.eng = rs.getString(1);
                    episode.kan = rs.getString(2);
                    episode.rom = rs.getString(3);
                    episode.num = rs.getString(4).intern();
                    rs.close();
                    log("{ " + episode);
                    return episode;
                }
                if (rs != null) rs.close();
            } else if (entityType == INDEX_GROUP) {
                ResultSet rs = query("select name,short from gtb where gid=" + entityId, false);
                if (rs != null && rs.next()) {
                    Group group = new Group(entityId);
                    group.name = rs.getString(1);
                    group.shortName = rs.getString(2);
                    rs.close();
                    log("{ " + group);
                    return group;
                }
                if (rs != null) rs.close();
            } else if (entityType == INDEX_ANIME) {
                ResultSet rs = query(
                        "select episodes,last_ep,year,type,romaji,kanji,english,genre,img from atb where aid="
                                + entityId,
                        false);
                if (rs != null && rs.next()) {
                    String[] fields = new String[9];
                    fields[0] = String.valueOf(entityId);
                    for (int i = 1; i < 9; i++) {
                        fields[i] = rs.getString(i);
                    }
                    rs.close();
                    Anime anime = new Anime(fields);
                    log("{ " + anime);
                    return anime;
                }
                if (rs != null) rs.close();
            }
        } catch (SQLException ex) {
            ex.printStackTrace();
        }
        return null;
    }

    /**
     * {@link #SQL_JOB_QUERY} for the schema the open database has. One opened without migrating can be older than
     * the query expects; each column a missing migration adds is read as the value that migration gives every
     * existing row. A migration that adds a column the query selects must be added here as well.
     */
    private String jobQuery() {
        if (!readOnly || storedSchemaVersion >= getSupportedSchemaVersion()) {
            return SQL_JOB_QUERY;
        }
        List<String> addedJobColumns = new ArrayList<>();
        if (storedSchemaVersion < 7) {
            addedJobColumns.add("1 as jobs_visible");
            addedJobColumns.add("1 as alt_visible");
        }
        if (storedSchemaVersion < 8) {
            addedJobColumns.add("null as remote_uri");
        }
        if (storedSchemaVersion < 9) {
            // An integer null, so that comparing it with a time is valid in every dialect.
            addedJobColumns.add("nullif(0,0) as mtime");
        }
        String jobs =
                addedJobColumns.isEmpty() ? "jtb" : "(select *," + String.join(",", addedJobColumns) + " from jtb)";
        String files = storedSchemaVersion < 5 ? "(select *,'' as ext from ftb)" : "ftb";
        return SQL_JOB_QUERY.replace("jtb j,ftb f", jobs + " j," + files + " f");
    }

    public synchronized int getJob(Job job, boolean useEd2k) {
        if (!isInitialized) {
            return -1;
        }
        try {
            ResultSet rs;
            if (useEd2k) {
                rs = query(
                        jobQuery() + " and j.size=" + job.currentFile.length() + " and j.ed2k="
                                + quoteString(job.ed2kHash),
                        false);
            } else {
                // Older builds could leave two hashes matching the same path, size and time. Never
                // guess which one is current. Prefer a verified time over a legacy NULL, but reject ties.
                long modified = job.currentFile.lastModified();
                String competingTime = readOnly && storedSchemaVersion < 9
                        ? ""
                        : " and (other.mtime=" + modified + " or (other.mtime is null and j.mtime is null))";
                rs = query(
                        jobQuery() + " and j.size=" + job.currentFile.length() + " and j.name="
                                + quoteString(job.currentFile.getName()) + " and d.name="
                                + quoteString(job.currentFile.getParent())
                                + " and (j.mtime is null or (j.mtime>0 and j.mtime=" + modified + "))"
                                + " and not exists (select 1 from jtb other where other.did=j.did and other.name=j.name"
                                + " and other.size=j.size and other.ed2k<>j.ed2k" + competingTime + ")",
                        false);
            }
            if (rs == null) {
                return JOB_READ_FAILED;
            }
            if (rs.next()) {
                int colIndex = 1;
                job.targetFile = new File(rs.getString(colIndex++) + File.separatorChar + rs.getString(colIndex++));
                if (job.currentFile.equals(job.targetFile)) {
                    job.setSavedRemoteUri(rs.getString("remote_uri"));
                    job.targetFile = null;
                }
                int status = rs.getInt(colIndex++);
                job.setJobsVisible(rs.getInt(colIndex++) != 0);
                job.setAltVisible(rs.getInt(colIndex++) != 0);
                populateJobFromResultSet(rs, colIndex, job);
                rs.close();
                job.isFresh = false;
                log("{ Job found: " + job + ":" + status);
                return status;
            }
            rs.close();
        } catch (SQLException ex) {
            log("Error looking up a job: " + ex.getMessage());
            return JOB_READ_FAILED;
        }
        return -1;
    }

    public void getJobs() {
        List<Job> loaded = readJobs();
        if (loaded == null) return;
        // Mounting a share can wait on the network, so reconnect remote jobs after releasing the database lock.
        RemoteFileResolver.Batch remoteFiles = AppContext.remoteFiles.batch();
        for (Job job : loaded) {
            job.restoreRemoteFile(remoteFiles);
            if (!AppContext.jobs.add(job)) {
                StringUtilities.err("DB: Dupe: " + job);
            }
        }
        log("Loaded " + loaded.size() + " jobs from database");
    }

    /**
     * Reads every job the desktop app's Jobs list holds, whatever its status, oldest first, without loading them
     * into {@link AppContext#jobs} or reconnecting remote files. Returns null when the database cannot be queried.
     */
    public List<Job> readListedJobs() {
        return readJobs(jobQuery() + " and j.jobs_visible<>0 ORDER BY j.time");
    }

    /** Reads the saved jobs, or returns null when the database cannot be queried. */
    private List<Job> readJobs() {
        log("Loading jobs from database (loadAllJobs=" + loadAllJobs + ")...");
        // A superseded job can still be inspected by ID, but must never win the desktop's one slot per path.
        String current = jobQuery() + " and (j.mtime is null or j.mtime>0)";
        return readJobs(
                loadAllJobs
                        ? current + " ORDER BY j.time"
                        : current + " and (j.status!=" + Job.FINISHED + " or j.alt_visible<>0) ORDER BY j.time");
    }

    private synchronized List<Job> readJobs(String sql) {
        if (!isInitialized) {
            log("getJobs() called but database not initialized");
            return null;
        }
        List<Job> loaded = new ArrayList<>();
        try {
            ResultSet rs = query(sql, false);

            if (rs == null) {
                log("Job query returned null ResultSet");
                return null;
            }

            while (rs.next()) {
                int colIndex = 1;
                File file = new File(rs.getString(colIndex++) + File.separatorChar + rs.getString(colIndex++));
                Job job = new Job(file, rs.getInt(colIndex++));
                job.setJobsVisible(rs.getInt(colIndex++) != 0);
                job.setAltVisible(rs.getInt(colIndex++) != 0);
                populateJobFromResultSet(rs, colIndex, job);
                job.setSavedRemoteUri(rs.getString("remote_uri"));
                loaded.add(job);
            }
            rs.close();
        } catch (SQLException ex) {
            log("Error loading jobs: " + ex.getMessage());
            return null;
        }
        return loaded;
    }

    private void populateJobFromResultSet(ResultSet rs, int colIndex, Job job) throws SQLException {
        job.originalName = rs.getString(colIndex++);
        job.ed2kHash = rs.getString(colIndex++);
        job.md5Hash = rs.getString(colIndex++);
        job.sha1Hash = rs.getString(colIndex++);
        job.tthHash = rs.getString(colIndex++);
        job.crc32Hash = rs.getString(colIndex++);
        job.fileSize = rs.getLong(colIndex++);
        job.fileModifiedTime = rs.getLong("mtime");
        job.directoryId = rs.getInt(colIndex++);
        colIndex++; // skip user id field
        job.mylistId = rs.getInt(colIndex++);
        String xml = rs.getString(colIndex++);
        if (xml != null && !xml.isEmpty()) {
            try {
                job.avFileInfo = new FileInfo(xml);
            } catch (Exception ex) {
                job.avFileInfo = null;
            }
        }
        int fid = rs.getInt(colIndex);
        if (fid > 0) {
            String[] fields = new String[20];
            for (int i = 0; i < 20; i++) {
                fields[i] = rs.getString(colIndex++);
            }
            if (fields[18] == null || fields[18].isEmpty()) {
                fields[18] = job.getExtension();
            }
            String defaultName = fields[4];
            fields[4] = String.valueOf(job.mylistId);
            job.anidbFile = new AniDBFile(fields);
            job.anidbFile.pack();
            job.anidbFile.setJob(job);
            job.anidbFile.setDefaultName(defaultName);
            job.anidbFile.pack();

            fields = new String[5];
            for (int i = 0; i < 5; i++) {
                fields[i] = rs.getString(colIndex++);
            }
            AppContext.cache.add(new Episode(fields), 0, INDEX_EPISODE);
        }
    }

    public synchronized boolean removeJob(Job job) {
        if (readOnly || !hasPersistentJobIdentity(job)) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement("delete from jtb where size=? and ed2k=?")) {
            ps.setLong(1, getPersistentJobSize(job));
            ps.setString(2, job.ed2kHash);
            return ps.executeUpdate() > 0;
        } catch (SQLException ex) {
            ex.printStackTrace();
            return false;
        }
    }

    public synchronized boolean updateJobVisibility(Job job) {
        if (readOnly || !hasPersistentJobIdentity(job)) {
            return false;
        }
        if (!job.isJobsVisible() && !job.isAltVisible()) {
            return removeJob(job);
        }
        try (PreparedStatement ps =
                connection.prepareStatement("update jtb set jobs_visible=?, alt_visible=? where size=? and ed2k=?")) {
            ps.setInt(1, job.isJobsVisible() ? 1 : 0);
            ps.setInt(2, job.isAltVisible() ? 1 : 0);
            ps.setLong(3, getPersistentJobSize(job));
            ps.setString(4, job.ed2kHash);
            return ps.executeUpdate() > 0;
        } catch (SQLException ex) {
            ex.printStackTrace();
            return false;
        }
    }

    private long getPersistentJobSize(Job job) {
        if (job.fileSize > 0) {
            return job.fileSize;
        }
        return job.currentFile != null ? job.currentFile.length() : 0;
    }

    public boolean hasPersistentJobIdentity(Job job) {
        return isInitialized && job != null && job.ed2kHash != null && !job.ed2kHash.isBlank();
    }

    public synchronized boolean update(int entityId, Object dataObject, int entityType) {
        if (!isInitialized || readOnly) {
            return false;
        }
        try {
            if (dataObject instanceof Job job && job.hashVerified) {
                inTransaction(() -> {
                    store(entityId, dataObject, entityType);
                    supersedePreviousHashes(job);
                });
                job.hashVerified = false;
            } else {
                store(entityId, dataObject, entityType);
            }
            return true;
        } catch (SQLException ex) {
            log("Could not save database record: " + ex.getMessage());
            return false;
        }
    }

    private void store(int entityId, Object dataObject, int entityType) throws SQLException {
        fillPreparedStatement(1, updateStatements[entityType], entityId, dataObject, false);
        if (updateStatements[entityType].executeUpdate() == 0) {
            fillPreparedStatement(1, insertStatements[entityType], entityId, dataObject, true);
            if (insertStatements[entityType].executeUpdate() == 0) {
                throw new SQLException("No record was inserted.");
            }
        }
    }

    // Keep history by hash. Zero marks a superseded association, distinct from NULL on legacy rows
    // whose contents can still be verified. Only the new hash may describe these bytes at this path.
    private void supersedePreviousHashes(Job job) throws SQLException {
        try (PreparedStatement supersede = connection.prepareStatement(
                "update jtb set mtime=0 where did=? and name=? and (size<>? or ed2k<>?) and (mtime is null or"
                        + " mtime<>0)")) {
            supersede.setInt(1, job.directoryId);
            supersede.setString(2, job.currentFile.getName());
            supersede.setLong(3, getPersistentJobSize(job));
            supersede.setString(4, job.ed2kHash);
            supersede.executeUpdate();
        }
    }

    private void fillPreparedStatement(
            int paramIndex, PreparedStatement ps, int entityId, Object dataObject, boolean isInsert)
            throws SQLException {
        if (dataObject instanceof Anime anime) {
            ps.setString(paramIndex++, anime.romajiTitle);
            ps.setString(paramIndex++, anime.kanjiTitle);
            ps.setString(paramIndex++, anime.englishTitle);
            ps.setInt(paramIndex++, anime.year);
            ps.setInt(paramIndex++, anime.episodeCount);
            ps.setInt(paramIndex++, anime.latestEpisode);
            ps.setString(paramIndex++, anime.type);
            ps.setString(paramIndex++, anime.categories);
            ps.setInt(paramIndex, entityId);
        } else if (dataObject instanceof Episode episode) {
            ps.setString(paramIndex++, episode.eng);
            ps.setString(paramIndex++, episode.kan);
            ps.setString(paramIndex++, episode.rom);
            ps.setString(paramIndex++, episode.num);
            ps.setInt(paramIndex, entityId);
        } else if (dataObject instanceof AniDBFile file) {
            ps.setInt(paramIndex++, file.getAnimeId());
            ps.setInt(paramIndex++, file.getEpisodeId());
            ps.setInt(paramIndex++, file.getGroupId());
            ps.setString(paramIndex++, file.getDefaultName());
            ps.setInt(paramIndex++, file.getState());
            ps.setLong(paramIndex++, file.getTotalSize());
            ps.setInt(paramIndex++, file.getLengthInSeconds());
            ps.setString(paramIndex++, file.getEd2kHash());
            ps.setString(paramIndex++, file.getMd5Hash());
            ps.setString(paramIndex++, file.getShaHash());
            ps.setString(paramIndex++, file.getCrcHash());
            ps.setString(paramIndex++, file.getDubLanguage());
            ps.setString(paramIndex++, file.getSubLanguage());
            ps.setString(paramIndex++, file.getQuality());
            ps.setString(paramIndex++, file.getRipSource());
            ps.setString(paramIndex++, file.getAudioCodec());
            ps.setString(paramIndex++, file.getVideoCodec());
            ps.setString(paramIndex++, file.getResolution());
            ps.setString(paramIndex++, file.getExtension());
            ps.setInt(paramIndex, file.getFileId());
        } else if (dataObject instanceof Group group) {
            ps.setString(paramIndex++, group.name);
            ps.setString(paramIndex++, group.shortName);
            ps.setInt(paramIndex, entityId);
        } else if (dataObject instanceof Job job) {
            if (job.directoryId < 1) {
                job.directoryId = getDirectoryId(job.currentFile.getParent());
            }
            ps.setString(paramIndex++, job.currentFile.getName());
            ps.setInt(paramIndex++, job.directoryId);
            ps.setInt(paramIndex++, job.getStatus());
            ps.setInt(paramIndex++, job.isJobsVisible() ? 1 : 0);
            ps.setInt(paramIndex++, job.isAltVisible() ? 1 : 0);
            ps.setString(paramIndex++, job.md5Hash);
            ps.setString(paramIndex++, job.sha1Hash);
            ps.setString(paramIndex++, job.tthHash);
            ps.setString(paramIndex++, job.crc32Hash);
            ps.setInt(paramIndex++, job.anidbFile != null ? job.anidbFile.getFileId() : 0);
            ps.setInt(paramIndex++, job.mylistId);
            ps.setString(paramIndex++, job.avFileInfo == null ? null : job.avFileInfo.m_xml);
            URI remoteUri = job.getRemoteUri();
            ps.setString(paramIndex++, remoteUri == null ? null : remoteUri.toASCIIString());
            if (!isInsert) {
                // A stale status-only save from another process must not reactivate a superseded path.
                ps.setInt(paramIndex++, job.hashVerified ? 1 : 0);
            }
            if (job.fileModifiedTime > 0) {
                ps.setLong(paramIndex++, job.fileModifiedTime);
            } else {
                ps.setNull(paramIndex++, Types.BIGINT);
            }
            ps.setLong(paramIndex++, getPersistentJobSize(job));
            ps.setString(paramIndex++, job.ed2kHash);
            if (isInsert) {
                ps.setString(paramIndex, job.originalName);
            }
        }
    }

    // ========== Utility methods ==========

    public boolean isConnected() {
        return isInitialized;
    }

    public boolean hasUnsupportedFutureSchema() {
        return unsupportedFutureSchemaDetected;
    }

    /** True when the schema predates the migration chain entirely and cannot be upgraded. */
    public boolean hasUnsupportedLegacySchema() {
        return unsupportedLegacySchemaDetected;
    }

    /** True when a pre-v4 schema needs an upgrade but consent was not given. */
    public boolean isLegacySchemaUpgradeDeclined() {
        return legacySchemaUpgradeDeclined;
    }

    public void shutdown() {
        if (!isInitialized && !isConnectionReady) {
            return;
        }
        try {
            if (statement != null) statement.close();
            if (connection != null) connection.close();
        } catch (SQLException ex) {
            ex.printStackTrace();
        }
        isInitialized = false;
        isConnectionReady = false;
    }

    protected void cleanDatabase() {
        exec("delete from jtb", false);
        exec("delete from dtb", false);
        exec("delete from ftb where fid>0", false);
        exec("delete from atb", false);
        exec("delete from gtb", false);
        exec("delete from etb", false);
    }

    protected void log(Object message) {
        if (debug) {
            System.out.println(message);
        }
    }
}
