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

import static epox.webaom.cli.CliText.blankToNull;
import static epox.webaom.cli.CliText.firstNonBlank;
import static epox.webaom.cli.CliText.usefulMessage;
import static epox.webaom.cli.CliText.valueOr;

import epox.util.UserPass;
import epox.webaom.AppContext;
import epox.webaom.Cache;
import epox.webaom.Job;
import epox.webaom.Options;
import epox.webaom.Rules;
import epox.webaom.data.Mylist;
import epox.webaom.data.MylistStates;
import epox.webaom.db.DatabaseManager;
import epox.webaom.db.DatabaseManagerFactory;
import epox.webaom.db.SQLiteDatabaseManager;
import epox.webaom.net.AniDBConnection;
import epox.webaom.net.AniDBConnectionSettings;
import epox.webaom.net.AniDBException;
import epox.webaom.net.AniDBFileClient;
import epox.webaom.net.AniDBFileClient.MylistAddOutcome;
import epox.webaom.net.AniDBRequestPacing;
import epox.webaom.net.AniDBSessionLock;
import epox.webaom.util.PlatformPaths;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/** Headless, one-shot application service used by the CLI commands. */
public final class CliApplication implements AutoCloseable {
    private final Options options;
    private final Rules rules;
    private final FileDiscovery discovery = new FileDiscovery();
    private final FileHasher hasher = new FileHasher();
    private final Set<String> extensions;
    private final ConnectionFactory connectionFactory;
    private boolean openDatabaseOnIdentification;
    private AniDBFileClient connection;
    private Path sessionLockPath = AniDBSessionLock.defaultPath();
    private AniDBSessionLock sessionLock;
    private Thread shutdownHook;
    private CliPrompt.Cancelled promptCancellation;
    private CliProgress progress = CliProgress.disabled();
    private CliCancellation cancellation = CliCancellation.none();
    private final AtomicLong requestsSent = new AtomicLong();

    private CliApplication(Options options, Rules rules, Set<String> extensions) {
        this(options, rules, extensions, settings -> new AniDBFileClient(null, settings));
    }

    CliApplication(Options options, Rules rules, Set<String> extensions, ConnectionFactory connectionFactory) {
        this.options = options;
        this.rules = rules;
        this.extensions = extensions;
        this.connectionFactory = connectionFactory;
    }

    /** Opens the configuration immediately. File commands open their cache only after input validation. */
    public static CliApplication open(Path configPath, boolean requireDatabase) throws CliException {
        return open(configPath, requireDatabase, null);
    }

    /** Opens as {@link #open(Path, boolean)} does, reaching AniDB through {@code connections} unless it is null. */
    static CliApplication open(Path configPath, boolean requireDatabase, ConnectionFactory connections)
            throws CliException {
        Options options = configPath == null
                ? Options.forCommandLine()
                : new Options(configPath.toAbsolutePath().normalize());
        AppContext.initCore(options);
        boolean configExists = options.existsOnDisk();
        boolean loaded = options.loadFromFileQuietly();
        if (configExists && !loaded) {
            throw new CliException(
                    "Could not load WebAOM configuration: " + options.getFilePath(), CliExitCode.NEEDS_USER);
        }
        AppContext.userPass.clear();

        if (loaded) {
            AppContext.fileHandler.loadOptions(options);
            AppContext.rules.loadFromOptions(options);
            String credentials = options.getString(Options.STR_USERNAME);
            if (credentials != null && !credentials.isBlank()) {
                AppContext.userPass.set(credentials);
                AppContext.storeLegacyLoginAgain(options);
            }
        } else {
            AppContext.fileHandler.loadDefaultExtensions();
            hydrateFreshOptions(options);
            options.rememberDefaults();
        }

        Set<String> extensions =
                FileDiscovery.normalizeExtensions(AppContext.fileHandler.allowedExtensions.getStrings());
        CliApplication application = connections == null
                ? new CliApplication(options, AppContext.rules, extensions)
                : new CliApplication(options, AppContext.rules, extensions, connections);
        application.openDatabaseOnIdentification = requireDatabase;
        application.registerShutdownHook();
        return application;
    }

    private void registerShutdownHook() {
        shutdownHook = new Thread(this::disconnect, "webaom-cli-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
    }

    private static void hydrateFreshOptions(Options options) {
        options.setBoolean(Options.BOOL_ADD_FILE, true);
        options.setInteger(Options.INT_REMOTE_PORT, AniDBConnection.DEFAULT_REMOTE_PORT);
        options.setInteger(Options.INT_LOCAL_PORT, AniDBConnection.DEFAULT_LOCAL_PORT);
        options.setInteger(Options.INT_FILE_STATE, MylistStates.LOCATION_HDD);
        options.setInteger(Options.INT_TIMEOUT, 20);
        options.setInteger(Options.INT_DATAGRAM_DELAY, 4);
        options.setString(Options.STR_HOST_URL, AniDBConnection.DEFAULT_HOST);
        AppContext.fileHandler.saveOptions(options);
        AppContext.rules.saveToOptions(options);
    }

    private static void initializeDatabase(Options options) throws CliException {
        initializeDatabase(options, null);
    }

    static void initializeDatabase(Options options, Runnable schemaUpgradeNotice) throws CliException {
        String failure = openDatabase(options, true, schemaUpgradeNotice);
        if (failure != null) {
            throw new CliException(failure, CliExitCode.NEEDS_USER);
        }
    }

    /**
     * Opens the database, returning null on success or a user-facing reason on failure. Without {@code migrate} the
     * database is left exactly as it is: an older schema is read as it is, and one that holds no WebAOM schema is
     * left unopened, so the command finds nothing stored.
     */
    private static String openDatabase(Options options, boolean migrate, Runnable schemaUpgradeNotice) {
        String connectionString = resolveConnectionString(options);
        if (!isSupportedDatabaseUrl(connectionString)) {
            return "Unsupported database type in WebAOM configuration.";
        }
        AppContext.databaseManager = DatabaseManagerFactory.create(connectionString);
        AppContext.databaseManager.setLoadAllJobs(false);
        AppContext.databaseManager.setUiPromptsAvailable(false);
        AppContext.databaseManager.setSchemaUpgradeNotice(schemaUpgradeNotice);
        boolean opened = migrate
                ? AppContext.databaseManager.initialize(connectionString)
                : AppContext.databaseManager.initializeWithoutMigrating(connectionString);
        if (!opened) {
            String detail = !migrate && AppContext.databaseManager.getSchemaFailureDetail() != null
                    ? "Could not read the WebAOM database: " + AppContext.databaseManager.getSchemaFailureDetail()
                    : databaseFailureDetail(AppContext.databaseManager, options);
            AppContext.databaseManager.shutdown();
            AppContext.databaseManager = null;
            return detail;
        }
        AppContext.databaseManager.setDebug(false);
        return null;
    }

    /**
     * Opens the database for a command that only reads it, leaving it exactly as it is. An SQLite database that
     * doesn't exist yet stores nothing, so it is left unopened instead of created, and the command finds nothing
     * stored. An older schema is read as it is rather than upgraded, which would lock out older WebAOM versions.
     */
    public void openDatabaseForReading() throws CliException {
        if (!SQLiteDatabaseManager.isMissingDatabaseFile(resolveConnectionString(options))) {
            String failure = openDatabase(options, false, null);
            if (failure != null) {
                throw new CliException(failure, CliExitCode.NEEDS_USER);
            }
        }
    }

    /**
     * Opens the database for a command that changes only what is already stored. An SQLite database that doesn't
     * exist yet is left unopened instead of created, as for {@link #openDatabaseForReading()}; an existing one is
     * upgraded as for any command that writes.
     */
    public void openExistingDatabase() throws CliException {
        if (!SQLiteDatabaseManager.isMissingDatabaseFile(resolveConnectionString(options))) {
            initializeDatabase(options);
        }
    }

    private static String resolveConnectionString(Options options) {
        String connectionString = blankToNull(options.getString(Options.STR_DATABASE_URL));
        return connectionString == null ? DatabaseManagerFactory.getEmbeddedConnectionString() : connectionString;
    }

    /**
     * Upgrades the database schema with explicit consent from the {@code webaom db upgrade} command. Consent
     * is only ever sought (and only ever takes effect) for the pre-v4 legacy-schema case: a database that is
     * too old to migrate, or from a newer WebAOM version, is refused unconditionally regardless of consent.
     */
    public boolean upgradeDatabase(CliOutput output, boolean assumeYes) throws CliException {
        String connectionString = resolveConnectionString(options);
        if (!isSupportedDatabaseUrl(connectionString)) {
            throw new CliException("Unsupported database type in WebAOM configuration.", CliExitCode.NEEDS_USER);
        }
        DatabaseManager manager = DatabaseManagerFactory.create(connectionString);
        manager.setLoadAllJobs(false);
        manager.setUiPromptsAvailable(false);
        promptCancellation = null;
        manager.setLegacySchemaUpgradeConfirmationSource(() -> confirmUpgrade(output, assumeYes));
        if (!manager.initialize(connectionString)) {
            if (promptCancellation != null) {
                manager.shutdown();
                CliPrompt.Cancelled cancelled = promptCancellation;
                promptCancellation = null;
                throw CliException.cancelled("Database upgrade cancelled.", cancelled.exitCode());
            }
            boolean declined = manager.isLegacySchemaUpgradeDeclined();
            String detail = declined
                    ? "Database schema upgrade was not confirmed; nothing was changed."
                    : databaseFailureDetail(manager, options);
            manager.shutdown();
            if (!declined) {
                // Configuration or environment problem: same exit code the other commands use.
                throw new CliException(detail, CliExitCode.NEEDS_USER);
            }
            output.error(detail);
            return false;
        }
        // Drop the consent callback before publishing the manager: nothing else should be able to
        // reach an --yes supplier that answers "upgrade" without the user being asked.
        manager.setLegacySchemaUpgradeConfirmationSource(null);
        manager.setDebug(false);
        boolean created = manager.wasSchemaCreated();
        AppContext.databaseManager = manager;
        output.printSuccess(created ? "Created a new WebAOM database." : "Database schema is up to date.");
        return true;
    }

    /** Reads a confirmation line, returning null when there is no interactive terminal. */
    @FunctionalInterface
    interface ConsoleReader {
        String readLine(String prompt);
    }

    private ConsoleReader consoleReader = prompt -> null;

    void setConsoleReader(ConsoleReader reader) {
        this.consoleReader = reader;
    }

    private boolean confirmUpgrade(CliOutput output, boolean assumeYes) {
        // Consent narration belongs on stderr: it precedes an interactive prompt and must not be
        // captured as command output.
        output.notice("The database schema must be upgraded. Back up the database now if you have not "
                + "already: this will make it incompatible with older WebAOM versions.");
        if (assumeYes) {
            output.notice("Proceeding because --yes was given.");
            return true;
        }
        String answer;
        try {
            answer = consoleReader.readLine("Continue with the upgrade? [y/N]: ");
        } catch (CliPrompt.Cancelled cancelled) {
            promptCancellation = cancelled;
            return false;
        }
        if (answer == null) {
            output.notice("Re-run with --yes to confirm without an interactive prompt.");
            return false;
        }
        String normalized = answer.trim();
        return normalized.equalsIgnoreCase("y") || normalized.equalsIgnoreCase("yes");
    }

    private static String databaseFailureDetail(DatabaseManager manager, Options options) {
        if (manager.getDriverFailureDetail() != null) {
            return manager.getDriverFailureDetail();
        }
        if (manager.hasUnsupportedFutureSchema()) {
            return "The database was created by a newer WebAOM version.";
        }
        if (manager.hasUnsupportedLegacySchema()) {
            return "The database uses a schema that predates WebAOM's migrations and cannot be upgraded. "
                    + "Point the database URL in your WebAOM configuration at a new database, or keep "
                    + "using the old one with a matching WebAOM release.";
        }
        if (manager.isLegacySchemaUpgradeDeclined()) {
            return "The database schema must be upgraded before it can be used. Back up the database, then "
                    + "run `" + LaunchedCommand.command("db upgrade", options)
                    + "` to grant consent (or open the database "
                    + "once in the WebAOM desktop app instead).";
        }
        String schemaFailure = manager.getSchemaFailureDetail();
        if (schemaFailure != null) {
            // Name the statement that broke rather than making the user guess. Claiming the database is
            // untouched would over-promise on MySQL, where DDL cannot be rolled back; what is always
            // true is that the recorded version was not advanced, so the upgrade can be retried.
            return "The database schema could not be updated: " + schemaFailure
                    + " The recorded schema version was left unchanged.";
        }
        return "Could not open the WebAOM database.";
    }

    static boolean isSupportedDatabaseUrl(String connectionString) {
        return DatabaseManagerFactory.isSupported(connectionString);
    }

    public Options options() {
        return options;
    }

    public Rules rules() {
        return rules;
    }

    /**
     * Resolves the inputs to the files to work on. A readable directory with nothing supported in it is zero
     * work, not a failure: the result is empty and stderr says which input held nothing.
     */
    public List<Path> discover(List<Path> inputs, CliOutput output) throws CliException {
        return discover(inputs, output, false);
    }

    /**
     * Resolves the inputs as {@link #discover(List, CliOutput)} does. Unless {@code followLinks} is set, a
     * file symlink stays at the path given and a directory symlink is not entered; stderr names each one
     * skipped.
     */
    public List<Path> discover(List<Path> inputs, CliOutput output, boolean followLinks) throws CliException {
        try {
            FileDiscovery.Result discovered = discovery.discover(inputs, extensions, followLinks);
            for (Path link : discovered.skippedDirectoryLinks()) {
                output.notice("Skipped " + link + ": directory symlinks are not followed.");
            }
            for (Path link : discovered.skippedFileLinks()) {
                output.notice("Skipped " + link + ": symlinks found in a folder are not followed. Name the link "
                        + "itself to include it.");
            }
            List<Path> files = discovered.files();
            // An empty input list was already reported by whoever built it (an empty --files-from list).
            if (files.isEmpty() && !inputs.isEmpty()) {
                List<String> names = new ArrayList<>();
                for (Path input : inputs) {
                    names.add(input.toAbsolutePath().normalize().toString());
                }
                output.notice("No supported files in " + String.join(", ", names) + ".");
            }
            return files;
        } catch (IOException exception) {
            throw new CliException(exception.getMessage(), CliExitCode.USAGE, exception);
        }
    }

    public List<CliFileResult> hash(List<Path> inputs, EnumSet<FileHasher.Algorithm> algorithms, CliOutput output)
            throws CliException {
        progress = output.progress();
        List<Path> files = discover(inputs, output);
        progress.phase("Hashing", files.size(), false);
        List<CliFileResult> results = new ArrayList<>();
        for (int index = 0; index < files.size(); index++) {
            Path file = files.get(index);
            CliFileResult result = new CliFileResult(file);
            if (cancellation.cancelled()) {
                throw cancelled(plural(results.size(), "file") + " hashed.", results, files.size() - index);
            }
            try {
                progress.file(index + 1, file);
                result.hashes = hasher.hash(file, algorithms, progress::hashing);
                result.status = CliFileResult.Status.HASHED;
            } catch (IOException exception) {
                if (cancellation.cancelled()) {
                    throw cancelled(
                            plural(results.size(), "file") + " hashed. Stopped while hashing " + file.getFileName()
                                    + ".",
                            results,
                            files.size() - index - 1);
                }
                result.status = CliFileResult.Status.FAILED;
                result.message = exception.getMessage();
            }
            results.add(result);
            output.emit(result);
            progress.completed();
        }
        return results;
    }

    /** How much of a cached identification to discard before identifying again. */
    public enum Refresh {
        /** Reuse a complete cached identification. */
        NONE,
        /** Re-query AniDB using the cached hash, to pick up server-side changes such as MyList state. */
        REMOTE,
        /** Re-hash the file and resolve its identity from scratch. */
        FULL
    }

    public List<CliFileResult> identify(List<Path> inputs, CliOutput output) throws CliException {
        return identify(inputs, output, Refresh.NONE);
    }

    /**
     * Identifies files, discarding as much of any cached identification as {@code refresh} asks for.
     *
     * <p>A cached job is only reused while its stored size and modification time match the file on disk, so
     * a replaced file is re-hashed automatically. A job stored before WebAOM kept the time is re-hashed once
     * and the time stored with it. {@link Refresh#FULL} covers a replacement that kept both the size and the
     * time of the file it replaced.
     */
    public List<CliFileResult> identify(List<Path> inputs, CliOutput output, Refresh refresh) throws CliException {
        return identify(inputs, output, refresh, "identify these files", false, true, null);
    }

    /**
     * Identifies files after checking, before anything is hashed, that a login is available when the run
     * needs AniDB. {@code purpose} completes "AniDB login required to ..." in the message when it is not.
     * With {@code emitRows} each file's result is written as soon as it is identified; otherwise the caller
     * writes it once the later steps are done. {@code notStarted} says what a stop during identification leaves
     * undone, such as "No moves started.", or is null when nothing follows identification.
     */
    private List<CliFileResult> identify(
            List<Path> inputs,
            CliOutput output,
            Refresh refresh,
            String purpose,
            boolean followLinks,
            boolean emitRows,
            String notStarted)
            throws CliException {
        progress = output.progress();
        return identifyFiles(
                discover(inputs, output, followLinks), output, refresh, purpose, false, emitRows, notStarted);
    }

    /**
     * Identifies files already discovered, as {@link #identify(List, CliOutput, Refresh, String, boolean, boolean,
     * String)} does. {@code writesToAniDB} says the run will send MyList writes later, which needs a login even
     * when every file is a cache hit.
     */
    private List<CliFileResult> identifyFiles(
            List<Path> files,
            CliOutput output,
            Refresh refresh,
            String purpose,
            boolean writesToAniDB,
            boolean emitRows,
            String notStarted)
            throws CliException {
        progress = output.progress();
        if (files.isEmpty()) {
            return new ArrayList<>();
        }
        if (openDatabaseOnIdentification) {
            if (resolvedUsername() == null || resolvedPassword() == null) {
                // Find out whether the cache can serve the entire run offline before a one-way upgrade.
                openDatabaseForReading();
            } else {
                openIdentificationCache(output);
            }
        }
        List<Job> jobs = new ArrayList<>(files.size());
        boolean needsAniDB = writesToAniDB;
        for (Path file : files) {
            Job job = AppContext.jobs.add(file.toFile());
            if (job != null && job.storedStatus == DatabaseManager.JOB_READ_FAILED) {
                throw new CliException("Could not read the WebAOM database for " + file + ".", CliExitCode.NEEDS_USER);
            }
            jobs.add(job);
            needsAniDB |= job != null && (refresh != Refresh.NONE || !isCacheHit(job));
        }
        if (needsAniDB) {
            requireLogin(purpose);
        }
        if (openDatabaseOnIdentification) {
            // A cached result can still need a write, for example to store a newly verified timestamp.
            AppContext.databaseManager.shutdown();
            openIdentificationCache(output);
        }

        // identify has no later phase; everywhere else identification is the plan for what comes next.
        progress.phase(emitRows ? "Identifying" : "Planning", files.size(), false);
        List<CliFileResult> results = new ArrayList<>();
        for (int index = 0; index < files.size(); index++) {
            if (cancellation.cancelled()) {
                throw cancelledWhilePlanning(results, files.size() - index, notStarted);
            }
            CliFileResult result = new CliFileResult(files.get(index));
            results.add(result);
            try {
                progress.file(index + 1, result.source);
                identify(result, jobs.get(index), refresh);
            } catch (CliException exception) {
                // Nothing was sent for this file (no session), so it counts as not tried.
                results.removeLast();
                if (cancellation.cancelled()) {
                    throw cancelledWhilePlanning(results, files.size() - index, notStarted);
                }
                throw CliException.stopped(exception, results, files.size() - index);
            } catch (AniDBException exception) {
                if (cancellation.cancelled()) {
                    // Ctrl-C cut the wait or the reply short: this file was not identified.
                    results.removeLast();
                    throw cancelledWhilePlanning(results, files.size() - index, notStarted);
                }
                // Connection-level failures (ban, dead session, timeouts) are fatal for the whole
                // batch; keeping on querying AniDB per file would violate its flood policy.
                result.status = CliFileResult.Status.FAILED;
                result.message = usefulMessage(exception);
                String where = "Stopped after " + index + "/" + files.size() + " identifications.";
                String left = (notStarted == null ? "" : notStarted + " ") + "Completed identifications are cached.";
                throw stopped(exception, where, left, results, files.size() - index - 1);
            } catch (Exception exception) {
                if (cancellation.cancelled()) {
                    results.removeLast();
                    throw cancelledWhilePlanning(results, files.size() - index, notStarted);
                }
                result.status = CliFileResult.Status.FAILED;
                result.message = usefulMessage(exception);
            }
            if (emitRows) {
                output.emit(result);
            }
            progress.completed();
        }
        return results;
    }

    private void openIdentificationCache(CliOutput output) throws CliException {
        initializeDatabase(
                options,
                () -> output.notice(
                        "Upgrading the shared database. After this upgrade, older versions of WebAOM cannot open it."));
        openDatabaseOnIdentification = false;
    }

    private void requireLogin(String purpose) throws CliException {
        requireReadableStoredPassword();
        if (resolvedUsername() == null || resolvedPassword() == null) {
            throw new CliException(
                    "AniDB login required to " + purpose + ". Run `" + LaunchedCommand.command("login", options)
                            + "`, then repeat this command.",
                    CliExitCode.NEEDS_USER);
        }
    }

    /**
     * Fails when the run would need the stored password and it can't be decrypted here. Without this, the user
     * who did log in would be told to log in, with no reason given.
     */
    private void requireReadableStoredPassword() throws CliException {
        if (storedPasswordUnreadable()) {
            throw new CliException(
                    UNREADABLE_CREDENTIALS_MESSAGE.formatted(LaunchedCommand.command("login", options)),
                    CliExitCode.NEEDS_USER);
        }
    }

    private static final String UNREADABLE_CREDENTIALS_MESSAGE =
            "Saved AniDB credentials can't be read on this machine (they were saved under a different system or "
                    + "OS version). Run `%s` to save them again.";

    private boolean storedPasswordUnreadable() {
        return resolvedPassword() == null && AppContext.userPass.hasUnreadableStoredSecret();
    }

    private void identify(CliFileResult result, Job job, Refresh refresh)
            throws IOException, AniDBException, CliException {
        if (job == null) {
            throw new IOException("File is already queued.");
        }
        result.job = job;
        Map<FileHasher.Algorithm, String> hashes = jobHashes(job);
        String storedEd2k = hashes.get(FileHasher.Algorithm.ED2K);
        // Re-hash on a full refresh: reusing the cached hash would re-confirm the very identity being
        // re-checked. Re-hash too when the stored hashes may not describe the file on disk any more.
        boolean rehash = refresh == Refresh.FULL || storedEd2k == null || !matchesFileOnDisk(job, result.source);
        if (!rehash && refresh == Refresh.NONE && isCacheHit(job)) {
            result.status = CliFileResult.Status.IDENTIFIED;
            result.hashes = hashes;
            return;
        }

        if (rehash) {
            if (Files.size(result.source) < 1) {
                throw new IOException("File size is less than 1 byte.");
            }
            long modifiedTime = Files.getLastModifiedTime(result.source).toMillis();
            hashes = hasher.hash(result.source, configuredAlgorithms(), progress::hashing);
            applyHashes(job, hashes);
            job.fileSize = Files.size(result.source);
            job.fileModifiedTime = modifiedTime;
            job.hashVerified = true;
            if (!hashes.get(FileHasher.Algorithm.ED2K).equals(storedEd2k)) {
                // Different content at this path: the old identification and MyList entry belong to the file
                // that used to be here, so neither may be used to look this one up or act on MyList.
                job.anidbFile = null;
                job.mylistId = 0;
            } else if (refresh == Refresh.NONE && isCacheHit(job)) {
                // A job stored without a modification time, now confirmed by its hash; store the time so the
                // next run can trust the cache without hashing again.
                result.status = CliFileResult.Status.IDENTIFIED;
                result.hashes = hashes;
                recordPersistenceResult(result, AppContext.databaseManager.update(0, job, DatabaseManager.INDEX_JOB));
                return;
            }
        }
        result.hashes = hashes;

        AniDBFileClient client = connection();
        progress.waitingForAniDB(nextPermittedRequest());
        // A full refresh must resolve by hash; the cached file id is part of the stale identity.
        AniDBFileClient.FileLookup lookup =
                refresh != Refresh.FULL && isIdentified(job) && job.anidbFile.getFileId() > 0
                        ? client.lookupFile(job.anidbFile.getFileId(), job.currentFile.getName())
                        : client.lookupFile(job.fileSize, job.ed2kHash, job.currentFile.getName());
        if (lookup.noSuchFile()) {
            // A definitive answer: whatever this file was identified as before no longer holds, so the
            // stored row loses its AniDB file and MyList ids rather than offering them to the next run.
            result.status = CliFileResult.Status.UNKNOWN;
            result.message = lookup.error();
            job.anidbFile = null;
            job.mylistId = 0;
            job.setStatus(Job.UNKNOWN, false);
            recordPersistenceResult(result, AppContext.databaseManager.update(0, job, DatabaseManager.INDEX_JOB));
            return;
        }
        // Only a definitive "no such file" says anything about the file. A server error or an unexpected
        // reply says nothing, so whatever the database holds for it stays as it was.
        if (lookup.fields() == null) {
            result.status = CliFileResult.Status.FAILED;
            result.message = valueOr(lookup.error(), "AniDB lookup failed.");
            return;
        }
        Cache.FileParseResult parseResult;
        try {
            parseResult = AppContext.cache.parseFileWithPersistence(lookup.fields(), job);
        } catch (RuntimeException malformed) {
            parseResult = null;
        }
        if (parseResult == null || parseResult.file() == null) {
            result.status = CliFileResult.Status.FAILED;
            result.message = "AniDB's reply for this file could not be read.";
            return;
        }

        job.mylistId = job.anidbFile.getMylistEntryId();
        job.anidbFile.setJob(job);
        job.setStatus(Job.FINISHED, false);
        result.status = CliFileResult.Status.IDENTIFIED;
        boolean jobPersisted = AppContext.databaseManager.update(0, job, DatabaseManager.INDEX_JOB);
        recordPersistenceResult(result, parseResult.persisted() && jobPersisted);
    }

    /** Whether the job carries an AniDB identification that still holds for its file. */
    static boolean isIdentified(Job job) {
        return job != null && job.anidbFile != null && !job.check(Job.F_UNK);
    }

    /**
     * Whether the job's stored hashes still describe {@code file}: its size and modification time are those
     * recorded when it was hashed. A job stored before the time was kept has none, so it never matches.
     */
    static boolean matchesFileOnDisk(Job job, Path file) throws IOException {
        return job.fileModifiedTime > 0
                && job.fileSize == Files.size(file)
                && job.fileModifiedTime == Files.getLastModifiedTime(file).toMillis();
    }

    /** Whether the stored identification is complete enough to answer without asking AniDB. */
    static boolean isCacheHit(Job job) {
        return isIdentified(job) && !job.incompl();
    }

    public List<CliFileResult> rename(
            List<Path> inputs, boolean includeMoveRules, boolean apply, RuleDocument overrideRules, CliOutput output)
            throws CliException {
        return rename(inputs, includeMoveRules, apply, overrideRules, output, Refresh.NONE);
    }

    public List<CliFileResult> rename(
            List<Path> inputs,
            boolean includeMoveRules,
            boolean apply,
            RuleDocument overrideRules,
            CliOutput output,
            Refresh refresh)
            throws CliException {
        return rename(inputs, includeMoveRules, apply, overrideRules, output, refresh, false);
    }

    public List<CliFileResult> rename(
            List<Path> inputs,
            boolean includeMoveRules,
            boolean apply,
            RuleDocument overrideRules,
            CliOutput output,
            Refresh refresh,
            boolean followLinks)
            throws CliException {
        if (followLinks) {
            output.notice("Rename is following symlinks: linked files are renamed where they are stored.");
        }
        if (!apply) {
            output.notice("Preview only. WebAOM may cache identifications in the shared database.");
        }
        List<CliFileResult> results = identify(
                inputs,
                output,
                refresh,
                "identify these files",
                followLinks,
                false,
                apply ? "No moves started." : null);
        planDestinations(results, effectiveRules(overrideRules, includeMoveRules), includeMoveRules, apply);

        boolean collision = planCompanionMoves(results, extensions);
        collision |= validateDestinations(results);
        if (collision) {
            output.notice("Two or more files would end up at the same path"
                    + (apply ? ", so nothing was applied" : "")
                    + ". Change the rules so that each file gets its own name, then run again.");
        }
        if (!apply || collision) {
            results.forEach(output::emit);
            return results;
        }
        return applyPlan(results, CliApplication::canApplyMove, null, output);
    }

    /** How a {@code process} run treats the plan it shows. */
    public enum ProcessMode {
        /** Show the plan and change nothing. */
        PREVIEW,
        /** Show the plan, then apply it only if the user approves at the prompt. */
        CONFIRM,
        /** Apply the plan without asking. */
        APPLY
    }

    /**
     * One action of {@code process}, on or off, and where that setting came from: {@code config}, or the option
     * that set it. A null source means it follows another action, as move rules follow renaming.
     */
    public record Action(boolean on, String source) {}

    /** Everything a {@code process} run was asked to do. {@code rulesFile} is where {@code rules} came from. */
    public record ProcessSettings(
            ProcessMode mode,
            Action mylist,
            Action rename,
            Action move,
            MylistOverrides overrides,
            RuleDocument rules,
            Path rulesFile,
            Refresh refresh,
            boolean followLinks) {}

    /** Asks whether to apply the plan just shown; false leaves everything unapplied. */
    @FunctionalInterface
    public interface Confirmation {
        boolean confirm(String question) throws CliException;
    }

    private static final String MATCHED = "matched";

    /**
     * Does what the desktop app's Start does, in one pass: identify each file, then add it to MyList and rename
     * and move it by the rules, as {@code settings} turns each action on. The plan is made and checked for every
     * file first. A preview shows it and stops; {@link ProcessMode#CONFIRM} shows it and applies it only when
     * {@code confirmation} approves; {@link ProcessMode#APPLY} applies it at once, writing each file's row as it
     * completes.
     */
    public List<CliFileResult> process(
            List<Path> inputs, ProcessSettings settings, CliOutput output, Confirmation confirmation)
            throws CliException {
        progress = output.progress();
        List<Path> files = discover(inputs, output, settings.followLinks());
        if (files.isEmpty()) {
            return new ArrayList<>();
        }
        Rules effectiveRules = settings.rename().on()
                ? effectiveRules(settings.rules(), settings.move().on())
                : null;
        // Before the first file is hashed, so that the user sees what is about to happen while it still can be
        // stopped cheaply.
        output.notice(processHeader(files.size(), settings));
        if (settings.rename().on() && settings.rules() == null) {
            explainInactiveRenameRules(output);
        }

        ProcessMode mode = settings.mode();
        if (mode != ProcessMode.APPLY) {
            output.notice("WebAOM may cache identifications in the shared database before applying the plan.");
        }
        List<CliFileResult> results = identifyFiles(
                files,
                output,
                settings.refresh(),
                "process these files",
                settings.mylist().on() && mode != ProcessMode.PREVIEW,
                false,
                mode == ProcessMode.PREVIEW ? null : "No MyList changes or moves started.");
        for (CliFileResult result : results) {
            result.steps = new CliFileResult.Steps();
            result.steps.identify = canContinueAfterIdentify(result)
                    ? MATCHED
                    : result.status == CliFileResult.Status.UNKNOWN ? "unknown" : "failed";
        }
        boolean collision = false;
        if (effectiveRules != null) {
            planDestinations(results, effectiveRules, settings.move().on(), true);
            collision = planCompanionMoves(results, extensions);
            collision |= validateDestinations(results);
        }
        for (CliFileResult result : results) {
            planSteps(result, settings);
        }
        // Planning is over. Its line would otherwise be drawn again under the plan and, once a second, over the
        // question that follows it on a terminal.
        progress.endPhase();
        if (collision) {
            output.notice("Two or more files would end up at the same path, so nothing was applied. Change the "
                    + "rules so that each file gets its own name, then run again.");
            results.forEach(output::emit);
            return results;
        }

        Predicate<CliFileResult> applicable =
                result -> matched(result) && (settings.mylist().on() || canApplyMove(result));
        List<CliFileResult> toApply = results.stream().filter(applicable).toList();
        if (mode != ProcessMode.APPLY) {
            results.forEach(output::emit);
            String summary = previewSummary(results, settings, mode == ProcessMode.PREVIEW ? "would" : "will");
            if (summary != null) {
                output.notice(summary);
            }
            if (toApply.isEmpty()) {
                return results;
            }
            if (mode == ProcessMode.PREVIEW) {
                output.notice(
                        "Preview only. Files and MyList are unchanged. Run again with --apply to apply this plan.");
                return results;
            }
            int companions = toApply.stream()
                    .filter(CliApplication::canApplyMove)
                    .mapToInt(result -> result.companionMoves.size())
                    .sum();
            String scope = companions == 0
                    ? plural(toApply.size(), "file")
                    : plural(toApply.size(), "video") + " and " + plural(companions, "companion");
            if (!confirmed(confirmation, "Apply this plan to " + scope + "? [y/N] ", results)) {
                output.notice("Nothing was applied.");
                return results;
            }
            // The rows shown were the plan; each file applied is written again with what happened.
            output.reopen(toApply);
        }

        ApplyStep mylistStep =
                settings.mylist().on() && !toApply.isEmpty() ? mylistAddStep(settings.overrides()) : null;
        applyPlan(results, applicable, mylistStep, output);
        output.notice("Done: " + appliedCounts(results) + ".");
        return results;
    }

    /** Asks {@code confirmation}; Ctrl-C at the prompt stops the run with nothing applied. */
    private boolean confirmed(Confirmation confirmation, String question, List<CliFileResult> results)
            throws CliException {
        try {
            return confirmation.confirm(question);
        } catch (CliPrompt.Cancelled cancelled) {
            cancellation.acknowledge();
            throw CliException.stopped(
                    CliException.cancelled("Cancelled; nothing was applied.", cancelled.exitCode()), results, 0);
        }
    }

    private static boolean matched(CliFileResult result) {
        return result.steps != null && MATCHED.equals(result.steps.identify);
    }

    /** Fills in what the plan will do to an identified file at each step that is on. */
    private static void planSteps(CliFileResult result, ProcessSettings settings) {
        if (!matched(result)) {
            return;
        }
        if (settings.mylist().on()) {
            // From the last time WebAOM saw the file, which can be out of date; the action says what happens
            // either way.
            String fields = settings.overrides().describe();
            if (fields != null) {
                result.steps.mylist = "add if absent, otherwise set " + fields;
            } else {
                result.steps.mylist =
                        result.job.mylistId > 0 ? "listed at last check, add if now absent" : "add if absent";
            }
        }
        if (settings.rename().on()) {
            result.steps.rename = switch (result.status) {
                case RENAME_PLANNED -> "rename";
                case MOVE_PLANNED -> "move";
                case UNCHANGED -> "unchanged";
                case SKIPPED -> "skipped";
                default -> "failed";
            };
        }
    }

    /**
     * The line that opens a {@code process} run, naming each action and where its setting came from:
     * {@code Preview with confirmation | 12 files | MyList on (config) | rename: default template (config) | move:
     * none}.
     */
    String processHeader(int fileCount, ProcessSettings settings) {
        Rules named = effectiveRules(settings.rules(), true);
        List<String> parts = new ArrayList<>();
        parts.add(
                switch (settings.mode()) {
                    case PREVIEW -> "Preview only";
                    case CONFIRM -> "Preview with confirmation";
                    case APPLY -> "Applying";
                });
        parts.add(plural(fileCount, "file"));
        parts.add("MyList " + onOff(settings.mylist()) + sourceOf(settings.mylist()));
        Action rename = settings.rename();
        parts.add("rename: "
                + (rename.on() ? rulesLabel(named.getRenameRules(), settings.rulesFile(), true) : "off")
                + sourceOf(rename));
        Action move = settings.move();
        if (!rename.on()) {
            parts.add("move: off");
        } else {
            parts.add("move: "
                    + (move.on() ? rulesLabel(named.getMoveRules(), settings.rulesFile(), false) : "off")
                    + sourceOf(move));
        }
        if (settings.followLinks()) {
            parts.add("following symlinks");
        }
        return String.join(" | ", parts);
    }

    private static String onOff(Action action) {
        return action.on() ? "on" : "off";
    }

    private static String sourceOf(Action action) {
        return action.source() == null ? "" : " (" + action.source() + ")";
    }

    /**
     * Names the active rules. A fresh profile contains only a commented example.
     */
    static String rulesLabel(String script, Path rulesFile, boolean renameRules) {
        int lines = activeLines(script);
        if (lines == 0) {
            return renameRules ? "no active rename rules" : "none";
        }
        String count = plural(lines, "line");
        return rulesFile == null ? "custom (" + count + ")" : rulesFile.getFileName() + " (" + count + ")";
    }

    void explainInactiveRenameRules(CliOutput output) {
        if (output.isTable() && activeLines(rules.getRenameRules()) == 0) {
            output.notice("Filenames will stay the same. To enable renaming, run `"
                    + LaunchedCommand.command("rules edit", options) + "`.");
        }
    }

    /** The lines of a rules script the engine acts on: neither blank nor a comment. */
    private static int activeLines(String script) {
        if (script == null) {
            return 0;
        }
        return (int) script.lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty() && !line.startsWith("#") && !line.startsWith("//"))
                .count();
    }

    /**
     * What the plan shown will do, counting a file that changes both name and directory once:
     * {@code 12 files will move to /library/Anime; 9 will also change name. Up to 12 MyList adds.} Null when the
     * plan does nothing to any file.
     */
    static String previewSummary(List<CliFileResult> results, ProcessSettings settings, String will) {
        List<String> sentences = new ArrayList<>();
        if (settings.rename().on()) {
            List<CliFileResult> moving = new ArrayList<>();
            int renamedInPlace = 0;
            int staying = 0;
            for (CliFileResult result : results) {
                if (canApplyMove(result) && result.status == CliFileResult.Status.MOVE_PLANNED) {
                    moving.add(result);
                } else if (canApplyMove(result)) {
                    renamedInPlace++;
                } else if (matched(result) && result.status == CliFileResult.Status.UNCHANGED) {
                    staying++;
                }
            }
            if (!moving.isEmpty()) {
                Set<Path> folders = new java.util.LinkedHashSet<>();
                int alsoRenamed = 0;
                for (CliFileResult result : moving) {
                    folders.add(result.target.getParent());
                    if (!result.source
                            .getFileName()
                            .toString()
                            .equals(result.target.getFileName().toString())) {
                        alsoRenamed++;
                    }
                }
                String where =
                        folders.size() == 1 ? "to " + folders.iterator().next() : "into " + folders.size() + " folders";
                sentences.add(plural(moving.size(), "file") + " " + will + " move " + where
                        + (alsoRenamed == 0 ? "" : "; " + alsoRenamed + " " + will + " also change name") + ".");
            }
            if (renamedInPlace > 0) {
                sentences.add(plural(renamedInPlace, "file") + " " + will + " be renamed in place.");
            }
            if (moving.isEmpty() && renamedInPlace == 0 && staying > 0) {
                Set<Path> folders = new java.util.LinkedHashSet<>();
                results.stream()
                        .filter(result -> result.status == CliFileResult.Status.UNCHANGED)
                        .forEach(result ->
                                folders.add(result.source.toAbsolutePath().getParent()));
                sentences.add(plural(staying, "file") + " would stay "
                        + (folders.size() == 1 ? "in " + folders.iterator().next() : "in their folders") + ".");
            }
        }
        if (settings.mylist().on()) {
            long adds = results.stream().filter(CliApplication::matched).count();
            if (adds > 0) {
                sentences.add("Up to " + adds + " MyList add" + (adds == 1 ? "." : "s."));
            }
        }
        return sentences.isEmpty() ? null : String.join(" ", sentences);
    }

    /**
     * What applying actually did, counted per step: {@code 3 added to MyList, 8 already listed (kept), 9 moved,
     * 1 failed}. A file counts once at each step it reached.
     */
    static String appliedCounts(List<CliFileResult> results) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String label : List.of(
                "added to MyList",
                "MyList entries edited",
                "already listed (kept)",
                "moved",
                "renamed",
                "skipped",
                "failed",
                "with an unknown outcome")) {
            counts.put(label, 0);
        }
        for (CliFileResult result : results) {
            CliFileResult.Steps steps = result.steps;
            if (steps != null && steps.mylist != null) {
                switch (steps.mylist) {
                    case "added" -> counts.merge("added to MyList", 1, Integer::sum);
                    case "edited" -> counts.merge("MyList entries edited", 1, Integer::sum);
                    case "kept" -> counts.merge("already listed (kept)", 1, Integer::sum);
                    default -> {
                        // Planned, failed or skipped: counted below by the file's status.
                    }
                }
            }
            if (steps != null && "moved".equals(steps.rename)) {
                counts.merge("moved", 1, Integer::sum);
            } else if (steps != null && "renamed".equals(steps.rename)) {
                counts.merge("renamed", 1, Integer::sum);
            }
            if (result.status == CliFileResult.Status.OUTCOME_UNKNOWN) {
                counts.merge("with an unknown outcome", 1, Integer::sum);
            } else if (result.status == CliFileResult.Status.SKIPPED) {
                counts.merge("skipped", 1, Integer::sum);
            } else if (result.failed()) {
                counts.merge("failed", 1, Integer::sum);
            }
        }
        List<String> parts = new ArrayList<>();
        counts.forEach((label, count) -> {
            if (count > 0) {
                parts.add(count + " " + (count == 1 ? label.replace("entries", "entry") : label));
            }
        });
        return parts.isEmpty() ? "nothing was changed" : String.join(", ", parts);
    }

    /**
     * The rules a run applies: the saved ones, or those of {@code overrideRules}, with the move rules left out
     * unless {@code includeMoveRules}.
     */
    Rules effectiveRules(RuleDocument overrideRules, boolean includeMoveRules) {
        Rules effectiveRules = new Rules();
        if (options.getString(Options.STR_RENAME_RULES) != null || options.getString(Options.STR_MOVE_RULES) != null) {
            effectiveRules.loadFromOptions(options);
        } else {
            effectiveRules.setRenameRules(rules.getRenameRules());
            effectiveRules.setMoveRules(rules.getMoveRules());
        }
        if (overrideRules != null) {
            effectiveRules.setRenameRules(overrideRules.renameRules());
            effectiveRules.setMoveRules(overrideRules.moveRules());
        }
        if (!includeMoveRules) {
            effectiveRules.setMoveRules("# Move rules disabled by CLI");
        }
        return effectiveRules;
    }

    /**
     * Works out each identified file's destination under {@code effectiveRules}. Each becomes planned, unchanged,
     * skipped or failed; a directory change fails unless {@code includeMoveRules}. A preview marks the planned
     * ones "Preview only." unless {@code apply}.
     */
    private static void planDestinations(
            List<CliFileResult> results, Rules effectiveRules, boolean includeMoveRules, boolean apply) {
        for (CliFileResult result : results) {
            if (!canContinueAfterIdentify(result)) {
                continue;
            }
            try {
                java.io.File destination = effectiveRules.apply(result.job);
                if (destination == null) {
                    throw new IOException("Rules did not produce a destination.");
                }
                Path target = expandHome(destination.toPath()).toAbsolutePath().normalize();
                String filename = target.getFileName().toString();
                if (Rules.isFilenameTooLong(filename)) {
                    target = target.resolveSibling(Rules.smartTruncateFilename(filename, Rules.MAX_FILENAME_BYTES));
                }
                result.target = target;
                boolean moved = !result.source.getParent().equals(target.getParent());
                if (rulesLeavePathUnchanged(result.source, target)) {
                    result.status = CliFileResult.Status.UNCHANGED;
                    result.message = "Rules leave the path unchanged.";
                } else if (moved && !includeMoveRules) {
                    // The rename script can produce a path of its own; without --move the user asked for
                    // files to stay where they are, so a directory change is refused rather than applied.
                    result.status = CliFileResult.Status.FAILED;
                    result.message = "The rename rules put this file in " + target.getParent()
                            + ", but moves are off. Run with --move to move it, or change the rules.";
                } else if (moved && Files.isSymbolicLink(result.source)) {
                    // A link moved to another directory can end up pointing elsewhere (a relative link) or be
                    // copied as its target across filesystems; only a rename in place is safe.
                    result.status = CliFileResult.Status.SKIPPED;
                    result.message = "symlink can't be moved";
                } else {
                    result.status = moved ? CliFileResult.Status.MOVE_PLANNED : CliFileResult.Status.RENAME_PLANNED;
                    result.message = apply ? null : "Preview only.";
                }
            } catch (Exception exception) {
                result.status = CliFileResult.Status.FAILED;
                result.message = usefulMessage(exception);
            }
        }
    }

    /**
     * Whether the rules leave the path spelled exactly as it is. {@link Path#equals} ignores case on Windows,
     * so it would report a case-only rename such as {@code episode.mkv} to {@code Episode.mkv} as no change.
     */
    static boolean rulesLeavePathUnchanged(Path source, Path target) {
        return source.toString().equals(target.toString());
    }

    /**
     * Plans the moves of each planned file's companions, such as subtitles. A file whose companions can't be
     * listed fails. Returns whether a companion would follow two files at once, which stops the whole run.
     */
    static boolean planCompanionMoves(List<CliFileResult> results, Set<String> mediaExtensions) {
        Set<Path> primarySources = new HashSet<>();
        Set<Path> linkTargets = new HashSet<>();
        for (CliFileResult result : results) {
            primarySources.add(result.source.toAbsolutePath().normalize());
            if (Files.isSymbolicLink(result.source)) {
                try {
                    linkTargets.add(result.source.toRealPath());
                } catch (IOException exception) {
                    failFile(result, "Cannot resolve " + result.source + ": " + usefulMessage(exception));
                }
            }
        }

        Map<Path, CliFileResult> ownerByCompanion = new HashMap<>();
        boolean collision = false;
        for (CliFileResult result : results) {
            if (result.target == null
                    || rulesLeavePathUnchanged(result.source, result.target)
                    || (result.status != CliFileResult.Status.RENAME_PLANNED
                            && result.status != CliFileResult.Status.MOVE_PLANNED)) {
                continue;
            }

            String sourceBase = baseName(result.source.getFileName().toString());
            String targetBase = baseName(result.target.getFileName().toString());
            List<Path> entries = new ArrayList<>();
            try (DirectoryStream<Path> stream = Files.newDirectoryStream(result.source.getParent())) {
                stream.forEach(entries::add);
            } catch (IOException exception) {
                failFile(
                        result,
                        "Cannot inspect companion files for " + result.source + ": " + usefulMessage(exception));
                continue;
            }
            entries.sort(Comparator.comparing(path -> path.getFileName().toString()));

            for (Path entry : entries) {
                Path companionSource = entry.toAbsolutePath().normalize();
                String companionName = entry.getFileName().toString();
                if (primarySources.contains(companionSource)
                        || !companionName.startsWith(sourceBase + ".")
                        || FileDiscovery.accepts(entry, mediaExtensions)
                        || !Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }

                // A backing file such as episode.mkv.bak may look like a companion of episode.mkv.
                // Compare real paths in case the folder itself was reached through a link.
                try {
                    if (!linkTargets.isEmpty() && linkTargets.contains(entry.toRealPath())) {
                        continue;
                    }
                } catch (IOException exception) {
                    failFile(result, "Cannot resolve " + entry + ": " + usefulMessage(exception));
                    continue;
                }

                String suffix = companionName.substring(sourceBase.length());
                String companionTargetName =
                        Rules.smartTruncateFilenamePreservingSuffix(targetBase, suffix, Rules.MAX_FILENAME_BYTES);
                Path companionTarget = result.target
                        .resolveSibling(companionTargetName)
                        .toAbsolutePath()
                        .normalize();
                if (rulesLeavePathUnchanged(companionSource, companionTarget)) {
                    continue;
                }

                CliFileResult previous = ownerByCompanion.putIfAbsent(companionSource, result);
                if (previous != null) {
                    String detail = "Companion file " + companionSource + " would follow both " + previous.source
                            + " and " + result.source + ".";
                    failFile(previous, detail);
                    failFile(result, detail);
                    collision = true;
                    continue;
                }
                CliFileResult.CompanionMove companionMove =
                        new CliFileResult.CompanionMove(companionSource, companionTarget);
                try {
                    companionMove.plannedSize = Files.size(companionSource);
                    companionMove.plannedModifiedTime =
                            Files.getLastModifiedTime(companionSource).toMillis();
                } catch (IOException exception) {
                    failFile(result, "Cannot read companion file " + companionSource + ": " + usefulMessage(exception));
                }
                result.companionMoves.add(companionMove);
            }
        }
        return collision;
    }

    /** Marks a file as failed, keeping any reason it already failed for. */
    private static void failFile(CliFileResult result, String detail) {
        boolean alreadyFailed = result.status == CliFileResult.Status.FAILED && result.message != null;
        result.status = CliFileResult.Status.FAILED;
        if (!alreadyFailed) {
            result.message = detail;
        } else if (!result.message.contains(detail)) {
            result.message += " " + detail;
        }
    }

    /**
     * Checks every planned destination together. A destination that is already taken fails that file. Returns
     * whether two files of the batch would end up at the same path; both are failed, naming each other, and the
     * run must stop before anything is applied.
     */
    static boolean validateDestinations(List<CliFileResult> results) {
        return validateDestinations(results, CliApplication::isCaseInsensitiveTarget);
    }

    static boolean validateDestinations(List<CliFileResult> results, Predicate<Path> caseInsensitiveTarget) {
        Map<String, Claim> claims = new HashMap<>();
        Map<Path, Boolean> caseSensitivityByParent = new HashMap<>();
        boolean collision = false;
        for (CliFileResult result : results) {
            // An unchanged input still owns its path. Another file claiming it is a batch collision.
            if (!canApplyMove(result) && result.status != CliFileResult.Status.UNCHANGED) {
                continue;
            }
            collision |= validateDestination(
                    result, result.source, result.target, caseInsensitiveTarget, claims, caseSensitivityByParent);
            for (CliFileResult.CompanionMove companionMove : result.companionMoves) {
                collision |= validateDestination(
                        result,
                        companionMove.source,
                        companionMove.target,
                        caseInsensitiveTarget,
                        claims,
                        caseSensitivityByParent);
            }
        }
        return collision;
    }

    /** A destination path claimed by a source in the plan. */
    private record Claim(CliFileResult owner, Path source) {}

    private static boolean validateDestination(
            CliFileResult owner,
            Path source,
            Path target,
            Predicate<Path> caseInsensitiveTarget,
            Map<String, Claim> claims,
            Map<Path, Boolean> caseSensitivityByParent) {
        Path parentKey = target.getParent().toAbsolutePath().normalize();
        boolean caseInsensitive =
                caseSensitivityByParent.computeIfAbsent(parentKey, ignored -> caseInsensitiveTarget.test(target));
        String targetKey = collisionKey(target, caseInsensitive);
        Claim previous = claims.putIfAbsent(targetKey, new Claim(owner, source));
        if (previous != null && !previous.source().equals(source)) {
            String detail = "Multiple files would become " + target + ": " + previous.source() + " and " + source + ".";
            failFile(previous.owner(), detail);
            failFile(owner, detail);
            return true;
        }
        if (rulesLeavePathUnchanged(source, target) || !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        if (Files.isSymbolicLink(target) || !isCaseOnlyRename(source, target, caseInsensitive)) {
            failFile(owner, "Destination already exists: " + target);
            return false;
        }
        try {
            if (!Files.isSameFile(source, target)) {
                failFile(owner, "Destination already exists: " + target);
            }
        } catch (IOException exception) {
            failFile(owner, "Cannot inspect destination: " + target);
        }
        return false;
    }

    private static boolean isCaseOnlyRename(Path source, Path target, boolean caseInsensitive) {
        String sourcePath = source.toAbsolutePath().normalize().toString();
        String targetPath = target.toAbsolutePath().normalize().toString();
        return caseInsensitive && !sourcePath.equals(targetPath) && sourcePath.equalsIgnoreCase(targetPath);
    }

    private static String collisionKey(Path target, boolean caseInsensitive) {
        String key = target.toAbsolutePath().normalize().toString();
        return caseInsensitive ? key.toLowerCase(Locale.ROOT) : key;
    }

    private static boolean isCaseInsensitiveTarget(Path target) {
        Path directory = target.getParent();
        while (directory != null && !Files.isDirectory(directory)) {
            directory = directory.getParent();
        }
        if (directory != null) {
            try {
                FileStore targetStore = Files.getFileStore(directory);
                Path current = directory;
                while (current != null && Files.getFileStore(current).equals(targetStore)) {
                    Boolean detected = detectCaseInsensitiveDirectory(current);
                    if (detected != null) {
                        return detected;
                    }
                    current = current.getParent();
                }
            } catch (IOException | SecurityException ignored) {
                // Fall through to the platform default.
            }
        }
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    private static Boolean detectCaseInsensitiveDirectory(Path directory) {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                String alternateName = toggleAsciiCase(entry.getFileName().toString());
                if (alternateName == null) {
                    continue;
                }
                if (hasExactEntry(directory, alternateName)) {
                    return false;
                }
                return Files.exists(directory.resolve(alternateName), LinkOption.NOFOLLOW_LINKS);
            }
        } catch (IOException | SecurityException ignored) {
            // Try an ancestor on the same file store.
        }
        return null;
    }

    private static boolean hasExactEntry(Path directory, String name) throws IOException {
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries) {
                if (entry.getFileName().toString().equals(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static String toggleAsciiCase(String value) {
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            char replacement;
            if (character >= 'a' && character <= 'z') {
                replacement = Character.toUpperCase(character);
            } else if (character >= 'A' && character <= 'Z') {
                replacement = Character.toLowerCase(character);
            } else {
                continue;
            }
            return value.substring(0, index) + replacement + value.substring(index + 1);
        }
        return null;
    }

    /** A step of the apply phase that acts on one planned file, such as its MyList write. */
    @FunctionalInterface
    interface ApplyStep {
        void apply(CliFileResult result) throws Exception;
    }

    /**
     * Applies a validated plan one file at a time, so that a run stopped part way leaves every file either done
     * or untouched. Each file in {@code applicable} goes through the same order: check that what the plan
     * assumed still holds, run {@code mylistStep} when one is given, move the file and its companions when the
     * plan moves it, then write its row. Any other file's row is written as planned.
     */
    List<CliFileResult> applyPlan(
            List<CliFileResult> results, Predicate<CliFileResult> applicable, ApplyStep mylistStep, CliOutput output)
            throws CliException {
        progress = output.progress();
        int total = (int) results.stream().filter(applicable).count();
        if (total > 0) {
            output.notice("Plan validated. Applying " + plural(total, "file") + ".");
        }
        progress.phase("Applying", total, true);
        Batch batch = new Batch(results, applicable, total);
        for (int index = 0; index < results.size(); index++) {
            CliFileResult result = results.get(index);
            if (!applicable.test(result)) {
                output.emit(result);
                continue;
            }
            if (cancellation.cancelled()) {
                throw batch.cancelled(index);
            }
            progress.file(batch.applied.size() + 1, result.source);
            if (mylistStep != null && connection == null) {
                batch.connectForWrite(index);
            }
            boolean moves = canApplyMove(result);
            if (!validateBeforeApply(result, moves)) {
                // Nothing has been sent to AniDB or moved for this file yet.
                if (result.steps != null && mylistStep != null) {
                    result.steps.mylist = "skipped";
                }
                batch.finish(result, output);
                continue;
            }
            if (mylistStep != null) {
                // This may become the final row if the request times out or is interrupted.
                if (moves && result.steps != null) {
                    result.steps.rename = "not started";
                }
                progress.waitingForAniDB(nextPermittedRequest());
                applyMylistStep(mylistStep, result, index, batch);
                if (result.failed()) {
                    // A file whose MyList step failed stays where it is, for the next run to pick up.
                    batch.finish(result, output);
                    continue;
                }
                // AniDB may have taken minutes to reply. The MyList outcome stands, but only move the files
                // the user approved if the entire set still matches the plan.
                if (moves && !validateBeforeApply(result, true)) {
                    batch.finish(result, output);
                    continue;
                }
            }
            if (moves) {
                progress.activity(result.source.getParent().equals(result.target.getParent()) ? "renaming" : "moving");
                if (!applyMove(result)) {
                    // Ctrl-C came before the move could start. A MyList change already made still counts.
                    if (mylistStep == null) {
                        throw batch.cancelled(index);
                    }
                    result.message = "Stopped before the move.";
                    batch.applied.add(result);
                    throw batch.cancelled(index + 1);
                }
            }
            batch.finish(result, output);
        }
        return results;
    }

    /**
     * Runs the MyList step for one file. A connection-level failure, or Ctrl-C, stops the run with the results it
     * completed; any other failure fails just this file.
     */
    private void applyMylistStep(ApplyStep step, CliFileResult result, int index, Batch batch) throws CliException {
        long sentBefore = requestsSent.get();
        try {
            step.apply(result);
        } catch (Exception exception) {
            if (cancellation.cancelled()) {
                if (requestsSent.get() == sentBefore) {
                    // Nothing reached AniDB for this file: it was not started.
                    throw batch.cancelled(index);
                }
                result.status = CliFileResult.Status.OUTCOME_UNKNOWN;
                result.message = "WebAOM stopped before AniDB replied, so this MyList change may or may not have "
                        + "been applied. The next run looks the file up before writing again.";
                if (result.steps != null) {
                    result.steps.mylist = "outcome unknown";
                }
                batch.applied.add(result);
                throw batch.cancelled(index + 1);
            }
            result.status = CliFileResult.Status.FAILED;
            result.message = usefulMessage(exception);
            if (result.steps != null) {
                result.steps.mylist = "failed";
            }
            if (exception instanceof AniDBException anidb) {
                // Same flood rule as identification: after a ban or a lost connection, every further write would
                // only extend the ban or sit through its own retries.
                if (anidb.is(AniDBException.ANIDB_UNREACHABLE)) {
                    result.message += " AniDB did not reply, so this MyList change may or may not have been applied.";
                }
                batch.applied.add(result);
                throw batch.stopped(anidb, index + 1);
            }
        }
    }

    /** The apply phase's progress, for the report of a run that stops part way. */
    private final class Batch {
        private final List<CliFileResult> results;
        private final Predicate<CliFileResult> applicable;
        private final int total;
        private final List<CliFileResult> applied = new ArrayList<>();

        Batch(List<CliFileResult> results, Predicate<CliFileResult> applicable, int total) {
            this.results = results;
            this.applicable = applicable;
            this.total = total;
        }

        /** A fully cached plan first needs a session here. A stop during login leaves this file untried. */
        void connectForWrite(int index) throws CliException {
            try {
                connection();
            } catch (CliException exception) {
                if (cancellation.cancelled()) {
                    throw cancelled(index);
                }
                throw CliException.stopped(exception, completedBefore(index), total - applied.size());
            }
            if (cancellation.cancelled()) {
                throw cancelled(index);
            }
        }

        void finish(CliFileResult result, CliOutput output) {
            applied.add(result);
            output.emit(result);
            progress.completed();
        }

        /** Ctrl-C stopped the run before the file at {@code end}. */
        CliException cancelled(int end) {
            return CliApplication.this.cancelled(where(), completedBefore(end), total - applied.size());
        }

        /** A connection-level failure stopped the run before the file at {@code end}. */
        CliException stopped(AniDBException exception, int end) {
            return CliApplication.stopped(exception, where(), null, completedBefore(end), total - applied.size());
        }

        /** Where the run stopped, with the real totals of what it did. */
        private String where() {
            if (applied.stream().anyMatch(result -> result.steps != null)) {
                return "Stopped after " + applied.size() + "/" + total + " files: " + appliedCounts(applied) + ".";
            }
            Map<String, Integer> counts = new LinkedHashMap<>();
            for (CliFileResult.Status status : List.of(
                    CliFileResult.Status.MYLIST_ADDED,
                    CliFileResult.Status.MYLIST_PRESENT,
                    CliFileResult.Status.MYLIST_REMOVED,
                    CliFileResult.Status.MYLIST_ABSENT,
                    CliFileResult.Status.MOVED,
                    CliFileResult.Status.SKIPPED,
                    CliFileResult.Status.FAILED,
                    CliFileResult.Status.OUTCOME_UNKNOWN)) {
                counts.put(outcomeLabel(status), 0);
            }
            for (CliFileResult result : applied) {
                counts.merge(outcomeLabel(result.status), 1, Integer::sum);
            }
            List<String> parts = new ArrayList<>();
            counts.forEach((label, count) -> {
                if (count > 0) {
                    parts.add(count + " " + label);
                }
            });
            String where = "Stopped after " + applied.size() + "/" + total + " files"
                    + (parts.isEmpty() ? "; nothing was changed." : ": " + String.join(", ", parts) + ".");
            if (counts.get(outcomeLabel(CliFileResult.Status.OUTCOME_UNKNOWN)) > 0) {
                where += System.lineSeparator() + "AniDB may or may not have applied a MyList change it was sent; "
                        + "the next run looks the file up before writing again.";
            }
            return where;
        }

        /**
         * The results to report when the run stops before the file at {@code end}: every file before it, and the
         * later files the plan never meant to apply, whose rows are final already.
         */
        private List<CliFileResult> completedBefore(int end) {
            List<CliFileResult> completed = new ArrayList<>(results.subList(0, end));
            for (CliFileResult later : results.subList(end, results.size())) {
                if (!applicable.test(later)) {
                    completed.add(later);
                }
            }
            return completed;
        }
    }

    /** How the report of a stopped run counts a file in this state. */
    private static String outcomeLabel(CliFileResult.Status status) {
        return switch (status) {
            case MYLIST_ADDED -> "added to MyList";
            case MYLIST_PRESENT -> "already listed";
            case MYLIST_REMOVED -> "removed from MyList";
            case MYLIST_ABSENT -> "not in MyList";
            case RENAMED, MOVED -> "renamed or moved";
            case SKIPPED -> "skipped";
            case OUTCOME_UNKNOWN -> "with an unknown outcome";
            default -> "failed";
        };
    }

    /** Moves a file and its companions; returns false when Ctrl-C came before the move could start. */
    private boolean applyMove(CliFileResult result) {
        try {
            boolean moved = !result.source.getParent().equals(result.target.getParent());
            // A move in progress finishes even after Ctrl-C, so that no file is left half copied.
            if (!cancellation.runUninterruptibly(() -> moveWithCompanions(result))) {
                return false;
            }
            result.applied = true;
            result.status = moved ? CliFileResult.Status.MOVED : CliFileResult.Status.RENAMED;
            result.message = null;
            if (result.steps != null) {
                result.steps.rename = moved ? "moved" : "renamed";
            }
            updateJobPathAfterMove(result.job, result.target);
            recordPersistenceResult(
                    result, AppContext.databaseManager.update(0, result.job, DatabaseManager.INDEX_JOB));
        } catch (FileAlreadyExistsException exception) {
            // Taken between the check and the move; the move never overwrites.
            result.status = CliFileResult.Status.FAILED;
            result.message = "Destination now exists: " + valueOr(exception.getFile(), String.valueOf(result.target));
        } catch (Exception exception) {
            result.status = CliFileResult.Status.FAILED;
            result.message = usefulMessage(exception);
        }
        if (result.status == CliFileResult.Status.FAILED && result.steps != null) {
            result.steps.rename = "failed";
        }
        return true;
    }

    /** A run stopped by Ctrl-C during identification. */
    private CliException cancelledWhilePlanning(List<CliFileResult> completed, int notTried, String notStarted) {
        String finished = plural(completed.size(), "identification") + " cached.";
        return cancelled(notStarted == null ? finished : finished + " " + notStarted, completed, notTried);
    }

    /**
     * A run stopped by Ctrl-C: what it finished, how many files it never tried, and the command that runs it
     * again. "Rerun" rather than "resume": a new scan can pick up files that arrived since.
     */
    private CliException cancelled(String finished, List<CliFileResult> completed, int notTried) {
        cancellation.acknowledge();
        String message = lines(finished, notTried(notTried), cancellation.recovery(completed));
        return CliException.stopped(CliException.cancelled(message, CliExitCode.CANCELLED), completed, 0);
    }

    /** A run stopped by a connection-level AniDB failure, saying where it stopped and what to do next. */
    private static CliException stopped(
            AniDBException exception, String where, String leftBehind, List<CliFileResult> completed, int notTried) {
        String message = lines(
                withPeriod(anidbHeadline(exception)) + " " + where,
                leftBehind,
                notTried(notTried),
                anidbAdvice(exception));
        CliException reason = new CliException(message, CliExitCode.forAniDB(exception), exception);
        return CliException.stopped(reason, completed, 0);
    }

    private static String notTried(int count) {
        return count <= 0 ? null : count + (count == 1 ? " file was" : " files were") + " not tried.";
    }

    private static String plural(int count, String noun) {
        return count + " " + noun + (count == 1 ? "" : "s");
    }

    private static String withPeriod(String text) {
        return text.endsWith(".") ? text : text + ".";
    }

    private static String lines(String... lines) {
        List<String> present = new ArrayList<>();
        for (String line : lines) {
            if (line != null && !line.isBlank()) {
                present.add(line);
            }
        }
        return String.join(System.lineSeparator(), present);
    }

    /** A stale plan leaves requested work outstanding, unlike a deliberate exclusion in the preview. */
    private static boolean validateBeforeApply(CliFileResult result, boolean moves) {
        String stale = planNoLongerHolds(result, moves);
        if (stale == null) {
            return true;
        }
        failFile(result, stale + ". Check the files and run again to make a new plan.");
        if (moves && result.steps != null) {
            result.steps.rename = "failed";
        }
        return false;
    }

    /**
     * Whether what the plan assumed still holds. The source and every companion
     * source must be unchanged in size and modification time, and each planned destination must still be free,
     * or for a case-only rename still be the source's own directory entry. Returns why not, or null.
     */
    static String planNoLongerHolds(CliFileResult result, boolean moves) {
        Job job = result.job;
        if (job != null && job.fileModifiedTime > 0) {
            String changed = changedSincePlan(result.source, job.fileSize, job.fileModifiedTime);
            if (changed != null) {
                return changed;
            }
        }
        for (CliFileResult.CompanionMove companionMove : result.companionMoves) {
            if (companionMove.plannedModifiedTime >= 0) {
                String changed = changedSincePlan(
                        companionMove.source, companionMove.plannedSize, companionMove.plannedModifiedTime);
                if (changed != null) {
                    return changed;
                }
            }
        }
        if (!moves) {
            return null;
        }
        if (destinationTaken(result.source, result.target)) {
            return "Destination now exists: " + result.target;
        }
        for (CliFileResult.CompanionMove companionMove : result.companionMoves) {
            if (destinationTaken(companionMove.source, companionMove.target)) {
                return "Destination now exists: " + companionMove.target;
            }
        }
        return null;
    }

    private static String changedSincePlan(Path file, long size, long modifiedTime) {
        try {
            if (Files.size(file) == size && Files.getLastModifiedTime(file).toMillis() == modifiedTime) {
                return null;
            }
            return file + " changed since the plan was made";
        } catch (IOException exception) {
            return file + " can't be read since the plan was made: " + usefulMessage(exception);
        }
    }

    private static boolean destinationTaken(Path source, Path target) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try {
            return !isCaseOnlyRenameOfOneEntry(source, target);
        } catch (IOException exception) {
            return true;
        }
    }

    void moveWithCompanions(CliFileResult result) throws IOException {
        Map<CliFileResult.CompanionMove, String> movedCompanions = new LinkedHashMap<>();
        try {
            for (CliFileResult.CompanionMove companionMove : result.companionMoves) {
                String expectedEd2k = hasher.hash(companionMove.source, EnumSet.of(FileHasher.Algorithm.ED2K))
                        .get(FileHasher.Algorithm.ED2K);
                moveVerified(companionMove.source, companionMove.target, expectedEd2k);
                companionMove.applied = true;
                movedCompanions.put(companionMove, expectedEd2k);
            }
            moveVerified(result.source, result.target, result.hashes.get(FileHasher.Algorithm.ED2K));
        } catch (IOException moveFailure) {
            boolean rollbackFailed = false;
            List<Map.Entry<CliFileResult.CompanionMove, String>> movedEntries =
                    new ArrayList<>(movedCompanions.entrySet());
            for (int index = movedEntries.size() - 1; index >= 0; index--) {
                Map.Entry<CliFileResult.CompanionMove, String> entry = movedEntries.get(index);
                CliFileResult.CompanionMove companionMove = entry.getKey();
                try {
                    moveVerified(companionMove.target, companionMove.source, entry.getValue());
                    companionMove.applied = false;
                } catch (IOException rollbackFailure) {
                    moveFailure.addSuppressed(rollbackFailure);
                    rollbackFailed = true;
                }
            }
            if (rollbackFailed) {
                throw new IOException(
                        usefulMessage(moveFailure) + " Companion rollback also failed; inspect the reported paths.",
                        moveFailure);
            }
            throw moveFailure;
        }
    }

    void moveVerified(Path source, Path target, String expectedEd2k) throws IOException {
        Files.createDirectories(target.getParent());
        // The store holding the source's directory entry: for a symlink, getFileStore(source) would name the
        // store of the file it points to and could send a same-directory rename down the copy path.
        FileStore sourceStore = Files.getFileStore(source.toAbsolutePath().getParent());
        FileStore targetStore = Files.getFileStore(target.getParent());
        if (sourceStore.equals(targetStore)) {
            if (isCaseOnlyRenameOfOneEntry(source, target)) {
                renameCaseOnly(source, target);
            } else {
                Files.move(source, target);
            }
            return;
        }

        // Keep the temporary name short and fixed-length: the target name may already be at the
        // filesystem's 255-byte limit, so deriving the temp name from it could overflow that cap.
        Path temporary = target.resolveSibling(".webaom-" + UUID.randomUUID() + ".part");
        try {
            copyPreservingAttributes(source, temporary);
            String copiedEd2k = hasher.hash(temporary, EnumSet.of(FileHasher.Algorithm.ED2K))
                    .get(FileHasher.Algorithm.ED2K);
            if (expectedEd2k != null && !expectedEd2k.equals(copiedEd2k)) {
                throw new IOException("Checksum verification failed for copied file.");
            }
            publishWithoutReplace(temporary, target);
            try {
                Files.delete(source);
            } catch (IOException deleteFailure) {
                if (Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
                    try {
                        Files.deleteIfExists(target);
                    } catch (IOException cleanupFailure) {
                        throw publishedCopyCleanupFailure(source, target, deleteFailure, cleanupFailure);
                    }
                }
                throw deleteFailure;
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * Whether {@code target} differs from {@code source} only in case and names the same directory entry, as
     * on a case-insensitive filesystem. {@link Files#move} treats such a pair as one file and does nothing.
     */
    private static boolean isCaseOnlyRenameOfOneEntry(Path source, Path target) throws IOException {
        String sourcePath = source.toAbsolutePath().normalize().toString();
        String targetPath = target.toAbsolutePath().normalize().toString();
        return !sourcePath.equals(targetPath)
                && sourcePath.equalsIgnoreCase(targetPath)
                && Files.exists(target, LinkOption.NOFOLLOW_LINKS)
                && Files.isSameFile(source, target);
    }

    /**
     * Renames through a temporary name so the new spelling is written, then checks that the directory lists
     * it before the rename is reported as done.
     */
    static void renameCaseOnly(Path source, Path target) throws IOException {
        Path temporary = source.resolveSibling(".webaom-" + UUID.randomUUID() + ".part");
        Files.move(source, temporary);
        try {
            Files.move(temporary, target);
        } catch (IOException moveFailure) {
            try {
                Files.move(temporary, source);
            } catch (IOException rollbackFailure) {
                moveFailure.addSuppressed(rollbackFailure);
            }
            throw moveFailure;
        }
        String name = target.getFileName().toString();
        if (!hasExactEntry(target.toAbsolutePath().getParent(), name)) {
            throw new IOException("The folder does not list " + name + " after the rename; check the file's name.");
        }
    }

    static void publishWithoutReplace(Path source, Path target) throws IOException {
        Files.move(source, target);
    }

    static void copyPreservingAttributes(Path source, Path target) throws IOException {
        Files.copy(source, target, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS);
    }

    static IOException publishedCopyCleanupFailure(
            Path source, Path target, IOException deleteFailure, IOException cleanupFailure) {
        IOException combinedFailure = new IOException(
                "Could not delete source " + source + " or remove copied target " + target + "; both files may remain.",
                deleteFailure);
        combinedFailure.addSuppressed(cleanupFailure);
        return combinedFailure;
    }

    public List<CliFileResult> mylist(
            List<Path> inputs, MylistAction action, MylistOverrides overrides, CliOutput output) throws CliException {
        if (action == MylistAction.STATUS) {
            return mylistStatus(inputs, output);
        }
        // ADD and REMOVE re-query AniDB first so they act on the current MyList entry. ADD trusts a cached hash
        // whose file is unchanged on disk. REMOVE always hashes and resolves the entry from that hash: a
        // replacement can keep the old size and time, and removing the wrong entry can't be undone.
        Refresh refresh = action == MylistAction.REMOVE ? Refresh.FULL : Refresh.REMOTE;
        List<CliFileResult> results = identify(
                inputs, output, refresh, "update MyList for these files", false, false, "No MyList changes started.");
        if (results.isEmpty()) {
            return results;
        }
        if (action == MylistAction.REMOVE) {
            Map<Integer, CliFileResult> removals = new HashMap<>();
            return applyPlan(
                    results,
                    CliApplication::canContinueAfterIdentify,
                    result -> removeMylist(result, removals),
                    output);
        }
        return applyPlan(results, CliApplication::canContinueAfterIdentify, mylistAddStep(overrides), output);
    }

    /** Aliases can share a MyList ID. Report every path but send only one delete for the entry. */
    private void removeMylist(CliFileResult result, Map<Integer, CliFileResult> removals)
            throws IOException, AniDBException {
        int id = result.job.mylistId;
        if (id <= 0) {
            result.status = CliFileResult.Status.MYLIST_ABSENT;
            result.message = "File is not in MyList.";
            return;
        }
        CliFileResult previous = removals.putIfAbsent(id, result);
        if (previous != null) {
            if (previous.status == CliFileResult.Status.FAILED) {
                throw new IOException(previous.message);
            }
            result.status = CliFileResult.Status.MYLIST_ABSENT;
            result.message = "Already absent after processing " + previous.source + ".";
        } else {
            switch (connection.removeMylistEntry(id, result.source.getFileName().toString())) {
                case REMOVED -> result.status = CliFileResult.Status.MYLIST_REMOVED;
                case ABSENT -> {
                    result.status = CliFileResult.Status.MYLIST_ABSENT;
                    result.message = "The entry was already absent from MyList.";
                }
                case FAILED -> throw new IOException(connection.getLastError());
            }
        }
        result.job.mylistId = 0;
        recordPersistenceResult(result, AppContext.databaseManager.update(0, result.job, DatabaseManager.INDEX_JOB));
    }

    /** MYLISTADD addresses a file ID, even when WebAOM has no entry ID yet. Apply each edit once per run. */
    private ApplyStep mylistAddStep(MylistOverrides overrides) {
        Mylist newEntry = mylistDefaults(overrides);
        AniDBFileClient.MylistEdit edit = overrides.edit();
        Map<Integer, Integer> listed = new HashMap<>();
        return result -> {
            int fileId = result.job.anidbFile.getFileId();
            Integer entryId = listed.get(fileId);
            MylistAddOutcome outcome = entryId == null
                    ? connection.addToMylist(result.job, newEntry, edit)
                    : new MylistAddOutcome(entryId, MylistAddOutcome.Result.KEPT);
            if (!outcome.succeeded()) {
                throw new IOException(connection.getLastError());
            }
            result.job.mylistId = outcome.listEntryId();
            if (outcome.result() != MylistAddOutcome.Result.EDIT_REJECTED) {
                listed.put(fileId, result.job.mylistId);
            }
            reportMylistAdd(result, outcome.result());
            recordPersistenceResult(
                    result, AppContext.databaseManager.update(0, result.job, DatabaseManager.INDEX_JOB));
        };
    }

    /** A process row keeps any independent rename outcome, including a failed destination check. */
    private void reportMylistAdd(CliFileResult result, MylistAddOutcome.Result outcome) {
        if (result.steps != null) {
            result.steps.mylist = switch (outcome) {
                case CREATED -> "added";
                case EDITED -> "edited";
                case KEPT -> "kept";
                default -> "failed";
            };
        }
        if (outcome == MylistAddOutcome.Result.EDIT_REJECTED) {
            failFile(result, valueOr(connection.getLastError(), "Already in MyList; entry could not be updated."));
        } else if (result.status == CliFileResult.Status.IDENTIFIED) {
            result.status = outcome == MylistAddOutcome.Result.KEPT
                    ? CliFileResult.Status.MYLIST_PRESENT
                    : CliFileResult.Status.MYLIST_ADDED;
            if (result.steps == null) {
                result.message = switch (outcome) {
                    case EDITED -> "Already in MyList; entry updated.";
                    case KEPT -> "already listed (kept)";
                    default -> null;
                };
            }
        }
    }

    /**
     * Reports MyList membership as WebAOM last saw it. This reads only the database: nothing is hashed and
     * AniDB is never contacted, so a file WebAOM has not identified is reported as not cached.
     */
    private List<CliFileResult> mylistStatus(List<Path> inputs, CliOutput output) throws CliException {
        List<CliFileResult> results = new ArrayList<>();
        List<Path> files = discover(inputs, output);
        for (Path file : files) {
            Job job = AppContext.jobs.add(file.toFile());
            if (job != null && job.storedStatus == DatabaseManager.JOB_READ_FAILED) {
                throw CliException.stopped(
                        new CliException(
                                "Could not read the WebAOM database for " + file + ".", CliExitCode.NEEDS_USER),
                        results,
                        files.size() - results.size());
            }
            CliFileResult result = new CliFileResult(file);
            results.add(result);
            if (job == null) {
                result.status = CliFileResult.Status.FAILED;
                result.message = "File is already queued.";
                output.emit(result);
                continue;
            }
            result.job = job;
            if (!isIdentified(job) && storedAsUnknown(job)) {
                result.hashes = jobHashes(job);
                result.status = CliFileResult.Status.UNKNOWN;
                result.message = "AniDB had no such file when WebAOM last looked it up. Run `"
                        + LaunchedCommand.command("identify --refresh", options) + " "
                        + LaunchedCommand.quote(file.toString()) + "` to look it up again.";
                output.emit(result);
                continue;
            }
            if (!isIdentified(job)) {
                result.status = CliFileResult.Status.NOT_CACHED;
                result.message = "WebAOM has no identification stored for this file. Run `"
                        + LaunchedCommand.command("identify", options) + " " + LaunchedCommand.quote(file.toString())
                        + "` to look it up.";
                output.emit(result);
                continue;
            }
            result.hashes = jobHashes(job);
            result.status = job.mylistId > 0 ? CliFileResult.Status.MYLIST_PRESENT : CliFileResult.Status.MYLIST_ABSENT;
            output.emit(result);
        }
        return results;
    }

    /** Whether the database holds AniDB's answer that it has no such file. */
    private static boolean storedAsUnknown(Job job) {
        return job.storedStatus >= 0 && (job.storedStatus & Job.F_UNK) == Job.F_UNK;
    }

    static boolean canContinueAfterIdentify(CliFileResult result) {
        return result.status == CliFileResult.Status.IDENTIFIED && !result.failed();
    }

    static boolean canApplyMove(CliFileResult result) {
        return !result.failed()
                && (result.status == CliFileResult.Status.RENAME_PLANNED
                        || result.status == CliFileResult.Status.MOVE_PLANNED);
    }

    static void updateJobPathAfterMove(Job job, Path target) {
        job.currentFile = target.toFile();
        job.targetFile = null;
        job.directoryId = -1;
        job.setStatus(Job.FINISHED, false);
    }

    static void recordPersistenceResult(CliFileResult result, boolean persisted) {
        if (persisted || result.persistenceFailed) {
            return;
        }
        result.persistenceFailed = true;
        String detail = "WebAOM could not update its database; this result was not saved locally.";
        result.message = result.message == null || result.message.isBlank() ? detail : result.message + " " + detail;
    }

    public enum MylistAction {
        ADD,
        REMOVE,
        STATUS
    }

    /** The MyList field flags given on the command line; a null field was not given. */
    public record MylistOverrides(Boolean watched, Integer state, String source, String storage, String other) {
        public static MylistOverrides none() {
            return new MylistOverrides(null, null, null, null, null);
        }

        /** The requested changes, including empty values that will clear fields. */
        String describe() {
            List<String> fields = new ArrayList<>();
            if (state != null) {
                fields.add("state=" + MylistStates.toLocationDisplayName(state));
            }
            if (watched != null) {
                fields.add(watched ? "watched" : "unwatched");
            }
            if (source != null) {
                fields.add("source=\"" + CliOutput.escape(source) + "\"");
            }
            if (storage != null) {
                fields.add("storage=\"" + CliOutput.escape(storage) + "\"");
            }
            if (other != null) {
                fields.add("other=\"" + CliOutput.escape(other) + "\"");
            }
            return fields.isEmpty() ? null : String.join(", ", fields);
        }

        /** The change to make to an existing entry: exactly the fields given, nothing from the config. */
        AniDBFileClient.MylistEdit edit() {
            return new AniDBFileClient.MylistEdit(state, watched, source, storage, other);
        }
    }

    public boolean doctor(CliOutput output) {
        boolean healthy = true;
        output.printCheck("configuration", "Configuration", Path.of(options.getFilePath()));
        // doctor opens without requiring the database so that database failures become a reported
        // check rather than an abort; diagnosing them is the point of the command.
        String connectionString = resolveConnectionString(options);
        if (AppContext.databaseManager != null && AppContext.databaseManager.isConnected()) {
            output.printCheck("database", "Database", "ok", true);
        } else if (SQLiteDatabaseManager.isMissingDatabaseFile(connectionString)) {
            // A diagnosis must not change anything, and opening the database would create it.
            output.printCheck(
                    "database",
                    "Database",
                    "none yet; it will be created at " + SQLiteDatabaseManager.databaseFile(connectionString)
                            + " when first needed",
                    true);
        } else {
            // A diagnosis must not upgrade the schema either: that would lock out older WebAOM versions.
            String failure = openDatabase(options, false, null);
            DatabaseManager manager = AppContext.databaseManager;
            if (failure != null) {
                output.printCheck("database", "Database", failure, false);
                healthy = false;
            } else if (!manager.isConnected()) {
                output.printCheck(
                        "database", "Database", "no WebAOM data yet; it will be set up when first needed", true);
            } else if (manager.getStoredSchemaVersion() < manager.getSupportedSchemaVersion()) {
                output.printCheck(
                        "database",
                        "Database",
                        "ok, schema version " + manager.getStoredSchemaVersion() + "; this WebAOM uses version "
                                + manager.getSupportedSchemaVersion() + ". The next command that writes to the "
                                + "database, or the desktop app, will upgrade it, after which older WebAOM versions "
                                + "can't open it.",
                        true);
            } else {
                output.printCheck("database", "Database", "ok", true);
            }
        }
        String username = resolvedUsername();
        if (storedPasswordUnreadable()) {
            output.printCheck(
                    "credentials",
                    "Credentials",
                    UNREADABLE_CREDENTIALS_MESSAGE.formatted(LaunchedCommand.command("login", options)),
                    false);
            healthy = false;
        } else if (username == null || resolvedPassword() == null) {
            output.printCheck(
                    "credentials",
                    "Credentials",
                    "missing (run `" + LaunchedCommand.command("login", options)
                            + "` or set WEBAOM_USERNAME/WEBAOM_PASSWORD)",
                    false);
            healthy = false;
        } else {
            output.printCheck("credentials", "Credentials", "configured for " + username, true);
            try {
                connection();
                output.printCheck("anidb", "AniDB", "authenticated", true);
            } catch (Exception exception) {
                output.printCheck("anidb", "AniDB", usefulMessage(exception), false);
                healthy = false;
            }
        }
        return healthy;
    }

    AniDBFileClient connection() throws CliException {
        if (connection != null) {
            return connection;
        }
        requireReadableStoredPassword();
        String username = resolvedUsername();
        String password = resolvedPassword();
        if (username == null || password == null) {
            throw new CliException(
                    "AniDB credentials are missing. Run `" + LaunchedCommand.command("login", options)
                            + "` or set WEBAOM_USERNAME and WEBAOM_PASSWORD.",
                    CliExitCode.NEEDS_USER);
        }
        return connect(username, password, resolvedApiKey());
    }

    /**
     * Logs in to AniDB with {@code candidate} alone, neither the saved login nor the WEBAOM_* variables, so that
     * {@code login} saves only credentials AniDB accepted. The session ends when this application closes.
     */
    void verifyLogin(UserPass candidate) throws CliException {
        if (connection != null) {
            throw new IllegalStateException("Already logged in to AniDB");
        }
        connect(candidate.username, candidate.password, candidate.apiKey);
    }

    private AniDBFileClient connect(String username, String password, String apiKey) throws CliException {
        String host = valueOr(options.getString(Options.STR_HOST_URL), AniDBConnection.DEFAULT_HOST);
        int remotePort = positiveOr(options.getInteger(Options.INT_REMOTE_PORT), AniDBConnection.DEFAULT_REMOTE_PORT);
        int localPort = options.getInteger(Options.INT_LOCAL_PORT);
        if (localPort < 0 || localPort > 65_535) {
            localPort = AniDBConnection.DEFAULT_LOCAL_PORT;
        }
        int timeout = positiveOr(options.getInteger(Options.INT_TIMEOUT), 20);
        int delaySeconds = positiveOr(options.getInteger(Options.INT_DATAGRAM_DELAY), 4);
        AniDBConnectionSettings settings = new AniDBConnectionSettings(
                host,
                remotePort,
                localPort,
                timeout,
                delaySeconds * 1000,
                3,
                options.getBoolean(Options.BOOL_NAT_KEEP_ALIVE));
        AniDBSessionLock lock = acquireSessionLock();
        AniDBFileClient candidate;
        try {
            candidate = connectionFactory.create(settings);
        } catch (RuntimeException exception) {
            lock.close();
            throw exception;
        }
        candidate.setRequestPacing(new ObservedPacing(lock));
        candidate.setLoginPromptEnabled(false);
        candidate.set(username, password, apiKey);
        try {
            if (!candidate.connect()) {
                throw new CliException(
                        valueOr(candidate.getLastError(), "Could not connect to AniDB."), CliExitCode.UNAVAILABLE);
            }
            if (encrypt(candidate) < 0) {
                throw new CliException("AniDB encryption setup failed.", CliExitCode.UNAVAILABLE);
            }
            if (!candidate.login()) {
                throw new CliException("AniDB authentication failed.", CliExitCode.NEEDS_USER);
            }
            connection = candidate;
            sessionLock = lock;
        } catch (IOException exception) {
            candidate.disconnect();
            lock.close();
            throw new CliException(usefulMessage(exception), CliExitCode.UNAVAILABLE, exception);
        } catch (AniDBException exception) {
            candidate.disconnect();
            lock.close();
            throw anidbFailure(exception);
        } catch (CliException | RuntimeException exception) {
            candidate.disconnect();
            lock.close();
            throw exception;
        }
        return connection;
    }

    /**
     * Takes the per-user AniDB lock before the first packet, so that this process and any other WebAOM keep to
     * one request rate between them. Another holder stops the run as "try again later".
     */
    private AniDBSessionLock acquireSessionLock() throws CliException {
        try {
            return AniDBSessionLock.acquire(sessionLockPath, AniDBSessionLock.describeThisProcess("command line"));
        } catch (AniDBSessionLock.HeldElsewhereException exception) {
            throw new CliException(exception.getMessage(), CliExitCode.UNAVAILABLE, exception);
        } catch (IOException exception) {
            throw new CliException(
                    "Could not take the AniDB lock " + sessionLockPath + ", which keeps WebAOM processes to one "
                            + "request rate: " + usefulMessage(exception),
                    CliExitCode.NEEDS_USER,
                    exception);
        }
    }

    void setSessionLockPath(Path path) {
        sessionLockPath = path;
    }

    /** Counts a request sent to AniDB, so that Ctrl-C can tell a MyList change not started from one in flight. */
    void noteRequestSent() {
        requestsSent.incrementAndGet();
        progress.queryingAniDB();
    }

    /** Lets Ctrl-C stop this application's batches. */
    void setCancellation(CliCancellation cancellation) {
        this.cancellation = cancellation;
    }

    /** When the next AniDB request may go out, for the progress line's countdown. */
    private long nextPermittedRequest() {
        AniDBSessionLock lock = sessionLock;
        return lock == null ? 0 : lock.nextPermittedSendMillis();
    }

    /** The session lock's request pacing, observed so that each request sent shows on the progress line. */
    private final class ObservedPacing implements AniDBRequestPacing {
        private final AniDBRequestPacing pacing;

        ObservedPacing(AniDBRequestPacing pacing) {
            this.pacing = pacing;
        }

        @Override
        public long nextPermittedSendMillis() {
            return pacing.nextPermittedSendMillis();
        }

        @Override
        public void recordSend(long nextPermittedSendMillis) {
            pacing.recordSend(nextPermittedSendMillis);
            noteRequestSent();
        }
    }

    private static int encrypt(AniDBFileClient candidate) throws IOException, AniDBException, CliException {
        try {
            return candidate.encrypt();
        } catch (AniDBException exception) {
            // ENCRYPT reports an unknown user or a missing AniPass this way; only the user can fix either.
            if (exception.is(AniDBException.ENCRYPTION)) {
                throw new CliException(usefulMessage(exception), CliExitCode.NEEDS_USER, exception);
            }
            throw exception;
        }
    }

    /** Turns a connection-level AniDB failure into the error that stops the run, with its exit code. */
    static CliException anidbFailure(AniDBException exception) {
        return new CliException(anidbMessage(exception), CliExitCode.forAniDB(exception), exception);
    }

    private static String anidbMessage(AniDBException exception) {
        String advice = anidbAdvice(exception);
        if (exception.is(AniDBException.USER_BANNED)
                || exception.is(AniDBException.CLIENT_BANNED)
                || exception.is(AniDBException.CLIENT_OUTDATED)
                || exception.is(AniDBException.ILLEGAL_INPUT)) {
            return anidbHeadline(exception) + " " + advice.replace(System.lineSeparator(), " ");
        }
        return anidbHeadline(exception);
    }

    /** What AniDB reported, in one sentence. */
    private static String anidbHeadline(AniDBException exception) {
        if (exception.is(AniDBException.USER_BANNED)) {
            String reason = valueOr(exception.getMessage(), "");
            if (reason.startsWith("Banned:")) {
                reason = reason.substring("Banned:".length()).trim();
            }
            String detail = reason.isBlank() || reason.equalsIgnoreCase("Unknown") ? "" : " (" + reason + ")";
            return "AniDB reported a temporary ban" + detail + ".";
        }
        if (exception.is(AniDBException.CLIENT_BANNED)) {
            return "AniDB no longer accepts this version of WebAOM.";
        }
        if (exception.is(AniDBException.CLIENT_OUTDATED)) {
            return "AniDB requires a newer version of WebAOM.";
        }
        if (exception.is(AniDBException.ILLEGAL_INPUT)) {
            return "AniDB refused the request as illegal input or access denied.";
        }
        return usefulMessage(exception);
    }

    /** What the user should do about an AniDB failure, or null when the headline says it all. */
    private static String anidbAdvice(AniDBException exception) {
        if (exception.is(AniDBException.USER_BANNED)) {
            return "AniDB gives no expiry; bans last from 15 minutes to several hours." + System.lineSeparator()
                    + "Pause scheduled runs and wait before running the same command again.";
        }
        if (exception.is(AniDBException.CLIENT_BANNED)) {
            return "Update WebAOM to the latest release; waiting will not fix this.";
        }
        if (exception.is(AniDBException.CLIENT_OUTDATED)) {
            return "Update WebAOM to the latest release.";
        }
        if (exception.is(AniDBException.ILLEGAL_INPUT)) {
            return "Running the same command again unchanged will not help. Check the AniDB login and any MyList "
                    + "values it sends, such as source, storage and note.";
        }
        if (CliExitCode.forAniDB(exception) == CliExitCode.UNAVAILABLE) {
            return "Running the same command again later is safe.";
        }
        return null;
    }

    private EnumSet<FileHasher.Algorithm> configuredAlgorithms() {
        EnumSet<FileHasher.Algorithm> result = EnumSet.of(FileHasher.Algorithm.ED2K);
        if (options.getBoolean(Options.BOOL_HASH_CRC)) result.add(FileHasher.Algorithm.CRC32);
        if (options.getBoolean(Options.BOOL_HASH_MD5)) result.add(FileHasher.Algorithm.MD5);
        if (options.getBoolean(Options.BOOL_HASH_SHA)) result.add(FileHasher.Algorithm.SHA1);
        if (options.getBoolean(Options.BOOL_HASH_TTH)) result.add(FileHasher.Algorithm.TTH);
        return result;
    }

    private static Map<FileHasher.Algorithm, String> jobHashes(Job job) {
        Map<FileHasher.Algorithm, String> hashes = new HashMap<>();
        putIfPresent(hashes, FileHasher.Algorithm.ED2K, job.ed2kHash);
        putIfPresent(hashes, FileHasher.Algorithm.CRC32, job.crc32Hash);
        putIfPresent(hashes, FileHasher.Algorithm.MD5, job.md5Hash);
        putIfPresent(hashes, FileHasher.Algorithm.SHA1, job.sha1Hash);
        putIfPresent(hashes, FileHasher.Algorithm.TTH, job.tthHash);
        return hashes;
    }

    private static void applyHashes(Job job, Map<FileHasher.Algorithm, String> hashes) {
        job.fileSize = job.currentFile.length();
        job.ed2kHash = hashes.get(FileHasher.Algorithm.ED2K);
        job.crc32Hash = hashes.get(FileHasher.Algorithm.CRC32);
        job.md5Hash = hashes.get(FileHasher.Algorithm.MD5);
        job.sha1Hash = hashes.get(FileHasher.Algorithm.SHA1);
        job.tthHash = hashes.get(FileHasher.Algorithm.TTH);
    }

    /** A new entry: the configured defaults, with any field flags given in their place. */
    private Mylist mylistDefaults(MylistOverrides overrides) {
        Mylist mylist = new Mylist();
        mylist.state = overrides.state() == null ? options.getInteger(Options.INT_FILE_STATE) : overrides.state();
        mylist.filestate = 0;
        boolean watched = overrides.watched() == null ? options.getBoolean(Options.BOOL_WATCHED) : overrides.watched();
        mylist.viewed = watched ? 1 : 0;
        mylist.storage =
                overrides.storage() == null ? valueOr(options.getString(Options.STR_STORAGE), "") : overrides.storage();
        mylist.source = overrides.source() == null
                ? valueOr(options.getString(Options.STR_SOURCE_FOLDER), "")
                : overrides.source();
        mylist.other =
                overrides.other() == null ? valueOr(options.getString(Options.STR_OTHER_INFO), "") : overrides.other();
        return mylist;
    }

    private String resolvedUsername() {
        return firstNonBlank(System.getenv("WEBAOM_USERNAME"), AppContext.userPass.username);
    }

    private String resolvedPassword() {
        return firstNonBlank(System.getenv("WEBAOM_PASSWORD"), AppContext.userPass.password);
    }

    private String resolvedApiKey() {
        return firstNonBlank(System.getenv("WEBAOM_API_KEY"), AppContext.userPass.apiKey);
    }

    @Override
    public void close() throws CliException {
        CliException failure = disconnect();
        if (failure != null) {
            throw failure;
        }
    }

    private synchronized CliException disconnect() {
        CliException failure = null;
        if (shutdownHook != null) {
            try {
                Runtime.getRuntime().removeShutdownHook(shutdownHook);
            } catch (IllegalStateException ignored) {
                // The JVM is already shutting down; the hook itself is running close().
            }
            shutdownHook = null;
        }
        if (connection != null) {
            try {
                connection.logout();
            } catch (AniDBException exception) {
                // Logout is best effort, but a scheduler must still learn about a ban on the last packet.
                if (exception.is(AniDBException.USER_BANNED)) {
                    failure = anidbFailure(exception);
                }
            } finally {
                connection.disconnect();
                connection = null;
            }
        }
        if (sessionLock != null) {
            sessionLock.close();
            sessionLock = null;
        }
        if (AppContext.databaseManager != null) {
            AppContext.databaseManager.shutdown();
            AppContext.databaseManager = null;
        }
        return failure;
    }

    private static Path expandHome(Path path) {
        String value = path.toString();
        if (value.equals("~")) {
            return Path.of(System.getProperty("user.home"));
        }
        if (value.startsWith("~" + java.io.File.separator)) {
            return Path.of(System.getProperty("user.home")).resolve(value.substring(2));
        }
        return path;
    }

    private static void putIfPresent(Map<FileHasher.Algorithm, String> map, FileHasher.Algorithm key, String value) {
        if (value != null && !value.isBlank()) {
            map.put(key, value);
        }
    }

    private static String baseName(String filename) {
        int dotIndex = filename.lastIndexOf('.');
        return dotIndex > 0 ? filename.substring(0, dotIndex) : filename;
    }

    private static int positiveOr(int value, int fallback) {
        return value > 0 ? value : fallback;
    }

    public static Path defaultConfigPath() {
        return Path.of(PlatformPaths.getConfigFilePath());
    }

    @FunctionalInterface
    interface ConnectionFactory {
        AniDBFileClient create(AniDBConnectionSettings settings);
    }
}
