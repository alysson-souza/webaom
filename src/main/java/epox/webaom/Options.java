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

package epox.webaom;

import epox.swing.FlatLafTheme;
import epox.webaom.util.PlatformPaths;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.StringTokenizer;

public class Options {
    /** Primary field separator character (ASCII SOH) for serialization. */
    public static final String FIELD_SEPARATOR = "\1";
    // Boolean option indices
    public static final int BOOL_UNUSED_0 = 0;
    public static final int BOOL_HASH_CRC = 1;
    public static final int BOOL_HASH_MD5 = 2;
    public static final int BOOL_HASH_SHA = 3;
    public static final int BOOL_HASH_TTH = 4;
    public static final int BOOL_ADD_FILE = 5;
    public static final int BOOL_WATCHED = 6;
    public static final int BOOL_UNUSED_1 = 7;
    public static final int BOOL_NAT_KEEP_ALIVE = 8;
    public static final int BOOL_STORE_PASSWORD = 9;
    public static final int BOOL_AUTO_LOAD_DATABASE = 10;
    public static final int BOOL_AUTO_LOG = 11;
    public static final int BOOL_AUTO_SAVE = 12;
    /** When disabled, files won't be automatically renamed/moved after identification. */
    public static final int BOOL_AUTO_RENAME = 13;
    /** Load all jobs including finished ones. */
    public static final int BOOL_LOAD_ALL_JOBS = 14;

    public static final int BOOLEAN_OPTIONS_COUNT = 15;
    // Integer option indices
    public static final int INT_REMOTE_PORT = 0;
    public static final int INT_LOCAL_PORT = 1;
    /** File state on mylist add. */
    public static final int INT_FILE_STATE = 2;
    /** Network timeout in milliseconds. */
    public static final int INT_TIMEOUT = 3;
    /** Datagram delay between packets. */
    public static final int INT_DATAGRAM_DELAY = 4;
    /** Rename mode setting. */
    public static final int INT_RENAME_MODE = 5;

    public static final int INTEGER_OPTIONS_COUNT = 6;
    // String option indices
    public static final int STR_USERNAME = 0;
    public static final int STR_HOST_URL = 1;
    public static final int STR_DATABASE_URL = 2;
    public static final int STR_HASH_DIRECTORY = 3;
    public static final int STR_BROWSER = 4;
    public static final int STR_EXTENSIONS = 5;
    public static final int STR_SOURCE_FOLDER = 6;
    public static final int STR_STORAGE = 7;
    public static final int STR_OTHER_INFO = 8;
    public static final int STR_RENAME_RULES = 9;
    public static final int STR_MOVE_RULES = 10;
    public static final int STR_REPLACE_RULES = 11;
    public static final int STR_HTML_COLORS = 12;
    public static final int STR_LOG_FILE = 13;
    public static final int STR_PATH_REGEX = 14;
    public static final int STR_FONT = 15;
    public static final int STR_LOG_HEADER = 16;
    public static final int STR_JOB_COLUMNS = 17;
    public static final int STR_LAST_DIRECTORY = 18;
    public static final int STR_THEME_LIGHT = 19;
    public static final int STR_THEME_DARK = 20;
    public static final int STRING_OPTIONS_COUNT = 21;
    private static final String OPTIONS_VERSION = "001";
    /** Secondary separator character (ASCII STX) for section boundaries. */
    /** Ends each section and each string value in the configuration file, so no value can hold it. */
    public static final String SECTION_SEPARATOR = "\2";
    /** Stands for an empty string value, which the file cannot hold as an empty token. */
    private static final String EMPTY_STRING_TOKEN = "null";
    /** Marks a string value that would otherwise read as {@link #EMPTY_STRING_TOKEN} (ASCII ETX). */
    private static final String LITERAL_STRING_ESCAPE = "\3";
    /**
     * Follows the last string value in a file whose values use {@link #LITERAL_STRING_ESCAPE}. Earlier versions
     * wrote every value as it was and read only as many values as they know, so they skip it.
     */
    private static final String ESCAPED_STRINGS_MARKER = LITERAL_STRING_ESCAPE;
    /**
     * The most string values a version without {@link #ESCAPED_STRINGS_MARKER} wrote (2.6.0 wrote 21), so a token
     * past them can only be the marker, even when the last of them is the escape character alone.
     */
    private static final int STRING_VALUES_WITHOUT_MARKER = 21;

    /** Serializes saves within this JVM; the lock file serializes them between processes. */
    private static final Object SAVE_MONITOR = new Object();

    /** The outcome of a save that refuses to overwrite a key someone else changed as well. */
    public enum SaveResult {
        SAVED,
        /** A key changed here was also changed in the file since it was read; nothing was written. */
        CONFLICT,
        /** The user declined the location shown before the first save; nothing was written. */
        CANCELLED,
        FAILED
    }

    private final File optionsFile;
    private final PrintStream diagnostics;
    public final int[] integerOptions = new int[INTEGER_OPTIONS_COUNT];
    public final String[] stringOptions = new String[STRING_OPTIONS_COUNT];
    public final boolean[] booleanOptions = new boolean[BOOLEAN_OPTIONS_COUNT];
    /**
     * The values as this instance last read or wrote them. A save writes only the keys that differ from these,
     * onto what the file holds at that moment, so changes another process saved in between survive.
     */
    private Options baseline;

    public Options() {
        this(System.out);
    }

    private Options(PrintStream migrationDiagnostics) {
        diagnostics = migrationDiagnostics;
        // Migrate legacy config to XDG-compliant path if needed (skip in dev mode)
        if (!AppContext.IS_DEVELOPMENT) {
            PlatformPaths.migrateIfNeeded(
                    PlatformPaths.getLegacyConfigFilePath(), PlatformPaths.getConfigFilePath(), migrationDiagnostics);
        }

        optionsFile = new File(PlatformPaths.getConfigFilePath());
        // Default auto-rename to true to preserve existing behavior
        booleanOptions[BOOL_AUTO_RENAME] = true;
        baseline = snapshot();
    }

    /** Creates the default options model while keeping command output on standard output clean. */
    public static Options forCommandLine() {
        return new Options(System.err);
    }

    /** Creates an options model backed by an explicit file path. */
    public Options(Path optionsPath) {
        this(optionsPath.toAbsolutePath().normalize().toFile(), System.err);
        booleanOptions[BOOL_AUTO_RENAME] = true;
        baseline = snapshot();
    }

    private Options(File optionsFile, PrintStream diagnostics) {
        this.optionsFile = optionsFile;
        this.diagnostics = diagnostics;
    }

    /**
     * A copy backed by the same file, with the same values and the same record of what was last read, so that
     * saving the copy writes only what was changed on it or on this instance since then.
     */
    public Options copy() {
        Options copy = snapshot();
        copy.baseline = baseline == null ? null : baseline.snapshot();
        return copy;
    }

    /** Treat the initial defaults of a new profile as unchanged when merging another process's first save. */
    public void rememberDefaults() {
        baseline = snapshot();
    }

    private Options snapshot() {
        Options copy = new Options(optionsFile, diagnostics);
        copy.copyValuesFrom(this);
        return copy;
    }

    private void copyValuesFrom(Options source) {
        System.arraycopy(source.booleanOptions, 0, booleanOptions, 0, BOOLEAN_OPTIONS_COUNT);
        System.arraycopy(source.integerOptions, 0, integerOptions, 0, INTEGER_OPTIONS_COUNT);
        System.arraycopy(source.stringOptions, 0, stringOptions, 0, STRING_OPTIONS_COUNT);
    }

    public boolean existsOnDisk() {
        return Files.exists(optionsFile.toPath());
    }

    public String getFilePath() {
        return optionsFile.getAbsolutePath();
    }

    public boolean equals(Options other) {
        for (int index = 0; index < BOOLEAN_OPTIONS_COUNT; index++) {
            if (booleanOptions[index] != other.booleanOptions[index]) {
                return false;
            }
        }
        for (int index = 0; index < INTEGER_OPTIONS_COUNT; index++) {
            if (integerOptions[index] != other.integerOptions[index]) {
                return false;
            }
        }
        for (int index = 0; index < STRING_OPTIONS_COUNT; index++) {
            if (!areStringsEqual(stringOptions[index], other.stringOptions[index])) {
                return false;
            }
        }
        return true;
    }

    private boolean areStringsEqual(String first, String second) {
        boolean firstBlank = first == null || first.isEmpty();
        boolean secondBlank = second == null || second.isEmpty();
        if (firstBlank || secondBlank) {
            return firstBlank == secondBlank;
        }
        return first.equals(second);
    }

    /**
     * Saves the keys changed since the file was read, keeping whatever else the file holds now. A key changed
     * both here and in the file takes the value set here.
     */
    public boolean saveToFile() {
        return saveToFileWithResult() == SaveResult.SAVED;
    }

    /** Saves options as {@link #saveToFile()} does, telling a declined first-save location from a failure. */
    public SaveResult saveToFileWithResult() {
        return saveToFile(true, MergePolicy.LOCAL_CHANGES);
    }

    /** Saves options as {@link #saveToFile()} does, without the first-run location confirmation dialog. */
    public boolean saveToFileUnchecked() {
        return saveToFile(false, MergePolicy.LOCAL_CHANGES) == SaveResult.SAVED;
    }

    /**
     * Saves options as {@link #saveToFileUnchecked()} does, unless a key changed here was also changed in the
     * file since it was read; then nothing is written and the result is {@link SaveResult#CONFLICT}.
     */
    public SaveResult saveToFileUncheckedUnlessConflicting() {
        return saveToFile(false, MergePolicy.REJECT_CONFLICTS);
    }

    /** Saves an explicit login or logout, checking the credentials and storage preference together. */
    public SaveResult saveLogin(String encodedLogin, boolean storePassword) {
        setString(STR_USERNAME, encodedLogin);
        setBoolean(BOOL_STORE_PASSWORD, storePassword);
        return saveToFile(false, MergePolicy.LOGIN);
    }

    private enum MergePolicy {
        LOCAL_CHANGES,
        REJECT_CONFLICTS,
        LOGIN
    }

    private boolean sameLogin(Options other) {
        return getBoolean(BOOL_STORE_PASSWORD) == other.getBoolean(BOOL_STORE_PASSWORD)
                && areStringsEqual(getString(STR_USERNAME), other.getString(STR_USERNAME));
    }

    private SaveResult saveToFile(boolean confirmLocation, MergePolicy policy) {
        if (!existsOnDisk()
                && confirmLocation
                && !AppContext.confirm(
                        "Warning", "Options will be stored here:\n" + getFilePath(), "Continue", "Cancel")) {
            return SaveResult.CANCELLED;
        }
        try {
            Path savePath = resolveSavePath(optionsFile.toPath());
            Path parentDir = savePath.getParent();
            if (parentDir != null && !Files.exists(parentDir)) {
                Files.createDirectories(parentDir);
            }
            synchronized (SAVE_MONITOR) {
                try (FileChannel lockChannel = FileChannel.open(
                                savePath.resolveSibling(savePath.getFileName() + ".lock"),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE);
                        FileLock ignored = lockChannel.lock()) {
                    Options merged = readCurrent(savePath);
                    if (!mergeChangesInto(merged, policy)) {
                        diagnostics.println("! Options changed elsewhere; not saved: " + optionsFile);
                        return SaveResult.CONFLICT;
                    }
                    writeAtomically(savePath, merged.encodeAllOptions());
                }
            }
            baseline = snapshot();
            diagnostics.println("$ File written:" + optionsFile);
            return SaveResult.SAVED;
        } catch (IOException e) {
            System.err.println("! Failed to save options: " + e.getMessage());
            e.printStackTrace();
            return SaveResult.FAILED;
        }
    }

    /**
     * Replaces one string value, and what this instance read for it, with the value the file holds now, so that
     * the next save neither treats it as changed here nor reverts it. Every other value stays as it is, along with
     * what was read for it. Returns false, changing nothing, when the file can't be read.
     */
    public boolean reloadString(int optionId) {
        Options current = new Options(optionsFile, diagnostics);
        if (!current.loadFromFileQuietly()) {
            return false;
        }
        stringOptions[optionId] = current.stringOptions[optionId];
        if (baseline != null) {
            baseline.stringOptions[optionId] = current.stringOptions[optionId];
        }
        return true;
    }

    /** What the file holds now, or this instance's values when there is nothing readable to merge into. */
    private Options readCurrent(Path savePath) {
        Options current = new Options(optionsFile, diagnostics);
        try {
            if (Files.exists(savePath)
                    && current.decodeAllOptions(Files.readString(savePath, StandardCharsets.UTF_8))) {
                return current;
            }
        } catch (IOException | RuntimeException unreadable) {
            // Fall through: an unreadable file is replaced as a whole, as it was before saves merged.
        }
        return snapshot();
    }

    /**
     * Copies every key changed since {@link #baseline} into {@code target}. Returns false, leaving {@code target}
     * unchanged, when conflicts are refused and the file changed one of those keys to a different value.
     */
    private boolean mergeChangesInto(Options target, MergePolicy policy) {
        Options base = baseline == null ? new Options(optionsFile, diagnostics) : baseline;
        if (policy == MergePolicy.LOGIN) {
            if (!target.sameLogin(base) && !target.sameLogin(this)) {
                return false;
            }
            target.setBoolean(BOOL_STORE_PASSWORD, getBoolean(BOOL_STORE_PASSWORD));
            target.setString(STR_USERNAME, getString(STR_USERNAME));
            return true;
        }
        if (policy == MergePolicy.REJECT_CONFLICTS) {
            for (int index = 0; index < BOOLEAN_OPTIONS_COUNT; index++) {
                boolean mine = booleanOptions[index];
                boolean before = base.booleanOptions[index];
                boolean theirs = target.booleanOptions[index];
                if (mine != before && theirs != before && theirs != mine) {
                    return false;
                }
            }
            for (int index = 0; index < INTEGER_OPTIONS_COUNT; index++) {
                int mine = integerOptions[index];
                int before = base.integerOptions[index];
                int theirs = target.integerOptions[index];
                if (mine != before && theirs != before && theirs != mine) {
                    return false;
                }
            }
            for (int index = 0; index < STRING_OPTIONS_COUNT; index++) {
                String mine = stringOptions[index];
                String before = base.stringOptions[index];
                String theirs = target.stringOptions[index];
                if (!areStringsEqual(mine, before)
                        && !areStringsEqual(theirs, before)
                        && !areStringsEqual(theirs, mine)) {
                    return false;
                }
            }
        }
        for (int index = 0; index < BOOLEAN_OPTIONS_COUNT; index++) {
            if (booleanOptions[index] != base.booleanOptions[index]) {
                target.booleanOptions[index] = booleanOptions[index];
            }
        }
        for (int index = 0; index < INTEGER_OPTIONS_COUNT; index++) {
            if (integerOptions[index] != base.integerOptions[index]) {
                target.integerOptions[index] = integerOptions[index];
            }
        }
        for (int index = 0; index < STRING_OPTIONS_COUNT; index++) {
            if (!areStringsEqual(stringOptions[index], base.stringOptions[index])) {
                target.stringOptions[index] = stringOptions[index];
            }
        }
        return true;
    }

    private static void writeAtomically(Path savePath, String content) throws IOException {
        String temporaryPrefix = savePath.getFileName().toString();
        if (temporaryPrefix.length() < 3) {
            temporaryPrefix = (temporaryPrefix + "___").substring(0, 3);
        }
        Path temporary = Files.createTempFile(savePath.getParent(), temporaryPrefix, ".tmp");
        try {
            Files.writeString(temporary, content, StandardCharsets.UTF_8);
            copyPermissionsIfPossible(savePath, temporary);
            try {
                Files.move(temporary, savePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException exception) {
                Files.move(temporary, savePath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void copyPermissionsIfPossible(Path existing, Path replacement) {
        try {
            if (Files.exists(existing)) {
                Files.setPosixFilePermissions(replacement, Files.getPosixFilePermissions(existing));
            }
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows and non-POSIX filesystems keep the temporary file's default permissions.
        }
    }

    private static Path resolveSavePath(Path configuredPath) throws IOException {
        if (!Files.isSymbolicLink(configuredPath)) {
            return configuredPath;
        }
        Path linkTarget = Files.readSymbolicLink(configuredPath);
        Path resolvedTarget = linkTarget.isAbsolute()
                ? linkTarget
                : configuredPath.toAbsolutePath().getParent().resolve(linkTarget);
        return Files.exists(resolvedTarget) ? resolvedTarget.toRealPath() : resolvedTarget.normalize();
    }

    public boolean loadFromFile() {
        return loadFromFile(true);
    }

    /** Loads options without writing informational messages to standard output. */
    public boolean loadFromFileQuietly() {
        return loadFromFile(false);
    }

    private boolean loadFromFile(boolean announce) {
        if (!existsOnDisk()) {
            return false;
        }
        try {
            String content = Files.readString(optionsFile.toPath(), StandardCharsets.UTF_8);
            if (announce) {
                diagnostics.println("$ File read:" + optionsFile);
            }
            boolean loaded = decodeAllOptions(content);
            if (loaded) {
                baseline = snapshot();
            }
            if (announce && !loaded) {
                diagnostics.println("! Options file is outdated. Could not load.");
            }
            return loaded;
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    public String encodeAllOptions() {
        return OPTIONS_VERSION
                + SECTION_SEPARATOR
                + encodeBooleans()
                + SECTION_SEPARATOR
                + encodeIntegers()
                + SECTION_SEPARATOR
                + encodeStrings()
                + ESCAPED_STRINGS_MARKER
                + SECTION_SEPARATOR;
    }

    public boolean decodeAllOptions(String encodedData) {
        StringTokenizer tokenizer = new StringTokenizer(encodedData, SECTION_SEPARATOR);
        if (tokenizer.countTokens() > 0 && tokenizer.nextToken().equals(OPTIONS_VERSION)) {
            decodeBooleans(tokenizer.nextToken());
            decodeIntegers(tokenizer.nextToken());
            decodeStrings(tokenizer);
            migrateThemeOptions();
            return true;
        }
        return false;
    }

    public boolean getBoolean(int optionId) {
        return booleanOptions[optionId];
    }

    public void setBoolean(int optionId, boolean value) {
        booleanOptions[optionId] = value;
    }

    public int getInteger(int optionId) {
        return integerOptions[optionId];
    }

    public void setInteger(int optionId, int value) {
        integerOptions[optionId] = value;
    }

    public String getString(int optionId) {
        return stringOptions[optionId];
    }

    public void setString(int optionId, String value) {
        stringOptions[optionId] = value;
    }

    private String encodeBooleans() {
        String encodedBooleans = "";
        for (int index = 0; index < BOOLEAN_OPTIONS_COUNT; index++) {
            encodedBooleans += booleanOptions[index] ? '1' : '0';
        }
        return encodedBooleans;
    }

    private void decodeBooleans(String encodedBooleans) {
        char[] characters = encodedBooleans.toCharArray();
        int count = Math.min(characters.length, BOOLEAN_OPTIONS_COUNT);
        for (int index = 0; index < count; index++) {
            booleanOptions[index] = (characters[index] == '1');
        }
    }

    private String encodeIntegers() {
        String encodedIntegers = "";
        for (int index = 0; index < INTEGER_OPTIONS_COUNT; index++) {
            encodedIntegers += integerOptions[index] + Options.FIELD_SEPARATOR;
        }
        return encodedIntegers;
    }

    private void decodeIntegers(String encodedData) {
        StringTokenizer tokenizer = new StringTokenizer(encodedData, Options.FIELD_SEPARATOR);
        for (int index = 0; index < INTEGER_OPTIONS_COUNT; index++) {
            integerOptions[index] = Integer.parseInt(tokenizer.nextToken());
        }
    }

    private String encodeStrings() {
        String encodedStrings = "";
        for (int index = 0; index < STRING_OPTIONS_COUNT; index++) {
            // A separator inside a value would end it early and shift every later string, the login included.
            String value = stringOptions[index] == null ? null : stringOptions[index].replace(SECTION_SEPARATOR, "");
            encodedStrings += encodeString(value) + SECTION_SEPARATOR;
        }
        return encodedStrings;
    }

    private void decodeStrings(StringTokenizer tokenizer) {
        List<String> tokens = new ArrayList<>();
        while (tokenizer.hasMoreTokens()) {
            tokens.add(tokenizer.nextToken());
        }
        boolean escaped =
                tokens.size() > STRING_VALUES_WITHOUT_MARKER && tokens.getLast().equals(ESCAPED_STRINGS_MARKER);
        if (escaped) {
            tokens.removeLast();
        }
        for (int index = 0; index < STRING_OPTIONS_COUNT; index++) {
            stringOptions[index] = decodeString(index < tokens.size() ? tokens.get(index) : null, escaped);
        }
    }

    // The tokenizer skips empty tokens, so an empty value is written as "null", as every earlier version did. A
    // value that is itself "null", or that would read back as an escaped one, is written behind the escape to keep
    // it apart. Every other value is written as it is, so earlier versions, which know no escape, read it the same.
    private static String encodeString(String value) {
        if (value == null || value.isEmpty()) {
            return EMPTY_STRING_TOKEN;
        }
        if (value.equals(EMPTY_STRING_TOKEN) || readsAsEscaped(value)) {
            return LITERAL_STRING_ESCAPE + value;
        }
        return value;
    }

    /** Whether a token is an escaped value: the escape, then "null" or another escape. */
    private static boolean readsAsEscaped(String token) {
        if (!token.startsWith(LITERAL_STRING_ESCAPE)) {
            return false;
        }
        String rest = token.substring(LITERAL_STRING_ESCAPE.length());
        return rest.equals(EMPTY_STRING_TOKEN) || rest.startsWith(LITERAL_STRING_ESCAPE);
    }

    /** Reads a value as {@link #encodeString} wrote it, or, unless {@code escaped}, as earlier versions did. */
    private static String decodeString(String token, boolean escaped) {
        if (token == null || token.equals(EMPTY_STRING_TOKEN)) {
            return "";
        }
        if (escaped && readsAsEscaped(token)) {
            return token.substring(LITERAL_STRING_ESCAPE.length());
        }
        return token;
    }

    /**
     * Migrates old single-theme config (STR_THEME_LIGHT only) to dual light/dark slots.
     * If STR_THEME_DARK is empty, the old theme in STR_THEME_LIGHT is classified as light or dark
     * using the raw stored string (before platform normalization) and placed in the correct slot.
     */
    void migrateThemeOptions() {
        String darkSlot = stringOptions[STR_THEME_DARK];
        if (darkSlot != null && !darkSlot.isEmpty()) {
            return; // already migrated
        }

        String oldTheme = stringOptions[STR_THEME_LIGHT];
        if (oldTheme == null || oldTheme.isEmpty()) {
            // No theme stored at all — use defaults
            stringOptions[STR_THEME_LIGHT] = FlatLafTheme.getDefaultLightTheme().getOptionValue();
            stringOptions[STR_THEME_DARK] = FlatLafTheme.getDefaultDarkTheme().getOptionValue();
            return;
        }

        // Classify the old theme using the raw string to avoid platform normalization
        FlatLafTheme oldResolved = FlatLafTheme.fromOptionValueRaw(oldTheme);
        if (oldResolved != null && oldResolved.isDark()) {
            stringOptions[STR_THEME_DARK] = oldTheme;
            stringOptions[STR_THEME_LIGHT] = FlatLafTheme.getDefaultLightTheme().getOptionValue();
        } else {
            // Light theme or unrecognized — keep in light slot, assign default dark
            stringOptions[STR_THEME_DARK] = FlatLafTheme.getDefaultDarkTheme().getOptionValue();
        }
    }
}
