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

import epox.swing.layout.TableColumnSizing;
import epox.util.StringUtilities;
import epox.util.UserPass;
import epox.webaom.data.AniDBEntity;
import epox.webaom.db.DatabaseManager;
import epox.webaom.db.DatabaseManagerFactory;
import epox.webaom.io.RemoteFileResolver;
import epox.webaom.net.AniDBConnectionSettings;
import epox.webaom.net.AniDBFileClient;
import epox.webaom.ui.DialogHelper;
import epox.webaom.ui.MainPanel;
import epox.webaom.ui.shortcuts.ShortcutRegistry;
import epox.webaom.util.PlatformPaths;
import java.awt.Component;
import java.awt.Font;
import java.awt.GraphicsEnvironment;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Properties;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Global state singleton holding all subsystems and configuration.
 * This is a legacy pattern from the original codebase.
 */
public final class AppContext {
    private static final Logger LOGGER = Logger.getLogger(AppContext.class.getName());

    public enum AppMode {
        NORMAL,
        INCOMPATIBLE_DATABASE
    }

    /** AniDB hostname for API and web URLs. */
    public static final String ANIDB_HOST = "anidb.net";
    /** Line separator for file export (Windows-style CRLF). */
    public static final String LINE_SEPARATOR = "\r\n";
    /** Application version string with build date. */
    public static final String VERSION = loadVersion();
    /** True when running in development mode (e.g. via Gradle run). */
    public static final boolean IS_DEVELOPMENT = detectDevelopmentMode();
    /** HTML template for file info dialog. */
    public static String fileSchemaTemplate;
    /** Last used directory for file/folder dialogs. */
    public static String lastDirectory = null;
    /** Path regex filter for alternate view (null means show all). */
    public static String pathRegex = null;

    public static String font = "";
    /** Assumed episode count for normal episodes when actual count unknown (for zero-padding). */
    public static int assumedEpisodeCount = 99;
    /** Assumed episode count for special episodes when actual count unknown (for zero-padding). */
    public static int assumedSpecialCount = 99;

    public static java.awt.Component component = null;
    public static java.awt.Frame frame = null;
    public static DatabaseManager databaseManager;
    public static NetworkIOManager nio;
    public static DiskIOManager dio;
    public static Options opt;
    public static Rules rules;
    public static Cache cache;
    public static AniDBFileClient conn;
    /** Job counter for tracking job status distribution. */
    public static JobCounter jobCounter;

    public static JobList jobs;
    public static AniDBConnectionSettings usetup;
    public static MainPanel gui;
    /** File handler for managing file extensions and file operations. */
    public static FileHandler fileHandler;
    /** Optional remote-file bridge. Local files never start a desktop service. */
    public static RemoteFileResolver remoteFiles = new RemoteFileResolver();
    /** Primary popup menu component (jobs table context menu). */
    public static Component primaryPopupMenu;
    /** Secondary popup menu component (alternate view context menu). */
    public static Component secondaryPopupMenu;
    /** Root node of the anime tree structure for alternate view. */
    public static final AniDBEntity animeTreeRoot = new AniDBEntity();

    public static final ShortcutRegistry shortcutRegistry = new ShortcutRegistry();

    public static boolean autoadd = false;
    public static boolean optionsChanged = false;
    private static volatile AppMode appMode = AppMode.NORMAL;
    public static final UserPass userPass = new UserPass(null, null, null);

    private AppContext() {
        // static only
    }

    /**
     * Stores the login {@link #userPass} read from {@code options} with the legacy key again, with the key an OS
     * update does not change. If another WebAOM changed the stored login after {@code options} was read, as a
     * logout does, that change stands, and the login it left is the one used here. A save that fails changes
     * nothing: the legacy key still reads the login until the next attempt.
     */
    public static void storeLegacyLoginAgain(Options options) {
        if (!userPass.decodedWithLegacyKey()) {
            return;
        }
        String read = options.getString(Options.STR_USERNAME);
        options.setString(Options.STR_USERNAME, userPass.get(true));
        Options.SaveResult result = options.saveToFileUncheckedUnlessConflicting();
        if (result == Options.SaveResult.SAVED) {
            return;
        }
        // Left changed, the login would go into the file with whatever this WebAOM saves next.
        options.setString(Options.STR_USERNAME, read);
        // Only the login is reloaded: the caller has already applied the other settings as it read them.
        if (result == Options.SaveResult.CONFLICT && options.reloadString(Options.STR_USERNAME)) {
            String current = options.getString(Options.STR_USERNAME);
            if (current == null || current.isBlank()) {
                userPass.clear();
            } else {
                userPass.set(current);
            }
        }
    }

    private static String loadVersion() {
        try (InputStream inputStream =
                AppContext.class.getClassLoader().getResourceAsStream("webaom-version.properties")) {
            if (inputStream != null) {
                Properties props = new Properties();
                props.load(inputStream);

                String version = props.getProperty("webaom.version");
                String buildDate = props.getProperty("webaom.buildDate");
                if (version != null && !version.isBlank()) {
                    if (buildDate != null && !buildDate.isBlank()) {
                        return version + " (" + buildDate + ")";
                    }
                    return version;
                }
            }
        } catch (Exception e) {
            // Fallback if properties file can't be loaded
        }

        Package appPackage = AppContext.class.getPackage();
        if (appPackage != null) {
            String implementationVersion = appPackage.getImplementationVersion();
            if (implementationVersion != null && !implementationVersion.isBlank()) {
                return implementationVersion;
            }
        }

        return "Unknown";
    }

    private static boolean detectDevelopmentMode() {
        String devProperty = System.getProperty("webaom.dev");
        if (devProperty != null) {
            return Boolean.parseBoolean(devProperty);
        }

        String devEnv = System.getenv("WEBAOM_DEV");
        return devEnv != null && Boolean.parseBoolean(devEnv);
    }

    public static void init() {
        initCore();
        gui = new MainPanel();

        String legacyTemplatePath = getLegacyTemplatePath(IS_DEVELOPMENT);
        if (legacyTemplatePath != null) {
            PlatformPaths.migrateIfNeeded(legacyTemplatePath, PlatformPaths.getTemplateFilePath());
        }
        fileSchemaTemplate = loadFileSchemaTemplate(
                PlatformPaths.getTemplateFilePath(), legacyTemplatePath, () -> AppContext.getFileString("file.htm"));

        if (!font.isEmpty()) {
            setFont(font, true);
        }
        // A.mem2 = A.getUsed();
    }

    /** Initializes the application services that do not require Swing. */
    public static void initCore() {
        initCore(new Options());
    }

    /** Initializes the application services that do not require Swing with the selected options. */
    public static void initCore(Options selectedOptions) {
        // A.mem0 = A.getUsed();
        Thread.currentThread().setName("Main");
        jobs = new JobList();
        jobCounter = new JobCounter();
        rules = new Rules();
        cache = new Cache();
        databaseManager = DatabaseManagerFactory.createEmbedded();
        fileHandler = new FileHandler();
        opt = selectedOptions;
        dio = new DiskIOManager();
        nio = new NetworkIOManager();
        // A.mem1 = A.getUsed();
        gui = null;
    }

    static String getLegacyTemplatePath(boolean isDevelopment) {
        return isDevelopment ? null : PlatformPaths.getLegacyTemplateFilePath();
    }

    static String loadFileSchemaTemplate(
            String templatePath, String legacyTemplatePath, Supplier<String> bundledTemplate) {
        String template = StringUtilities.fileToString(templatePath);
        if (template == null && legacyTemplatePath != null) {
            template = StringUtilities.fileToString(legacyTemplatePath);
        }
        if (template == null) {
            template = bundledTemplate.get();
        }
        return template;
    }

    public static AppMode getAppMode() {
        return appMode;
    }

    public static void setAppMode(AppMode mode) {
        appMode = mode == null ? AppMode.NORMAL : mode;
    }

    public static boolean isInteractionBlocked() {
        return appMode == AppMode.INCOMPATIBLE_DATABASE;
    }

    public static boolean shutdown(boolean opx) {
        if (opx) {
            // A copy keeps what was read at startup, so the save writes only what changed in this session.
            Options o = AppContext.opt.copy();
            gui.saveOptions(o);
            if (!AppContext.opt.equals(o)) {
                if (o.getBoolean(Options.BOOL_AUTO_SAVE)) {
                    if (!savedOrLeftUnsaved(o)) {
                        return false;
                    }
                } else {
                    String dialogTitle = "The options has changed";
                    String dialogMessage = "Do you want to save them?";
                    int response = showYesNoCancelDialog(dialogTitle, dialogMessage);
                    switch (response) {
                        case 0:
                            if (!savedOrLeftUnsaved(o)) {
                                return false;
                            }
                            break;
                        case -1:
                        case 2:
                            return false;
                        default:
                            // No (case 1) - continue without saving
                            break;
                    }
                }
            }
        }
        gui.reset();
        gui.shutdown();
        return true;
    }

    /**
     * Saves the options before closing. Returns false, keeping the window open, when the user cancels at the
     * first save's location prompt, or when the options can't be written and the user doesn't close without them.
     */
    private static boolean savedOrLeftUnsaved(Options options) {
        return switch (options.saveToFileWithResult()) {
            case SAVED -> true;
            case CANCELLED -> false;
            case CONFLICT, FAILED ->
                confirm(
                        "Options not saved",
                        "The options could not be saved to\n" + options.getFilePath()
                                + "\n\nClose without saving them?",
                        "Close",
                        "Cancel");
        };
    }

    public static void setFont(String f) {
        setFont(f, false);
    }

    public static void setFont(String f, boolean reapplyScaleAwareSizing) {
        Font currentUiFont = UIManager.getFont("Label.font");
        Font configuredFont = parseConfiguredFont(f);

        WebAOM.setGlobalFont(configuredFont, configuredFont);
        updateComponentTreeUi(gui);
        updateComponentTreeUi(primaryPopupMenu);
        updateComponentTreeUi(secondaryPopupMenu);

        if (gui != null) {
            if (reapplyScaleAwareSizing) {
                gui.applyScaleAwareSizing();
            } else {
                gui.scaleCurrentUi(resolveScaleFactor(currentUiFont, configuredFont));
            }
            WebAOM.refreshMainWindowLayout();
        }
    }

    private static Font parseConfiguredFont(String fontSpec) {
        if (fontSpec == null || fontSpec.isBlank()) {
            return new Font(Font.SANS_SERIF, Font.PLAIN, 11);
        }
        String fontFamily = fontSpec;
        int fontSize = 11;
        int separatorIndex = fontSpec.lastIndexOf(',');
        if (separatorIndex > 0) {
            try {
                String sizeText = fontSpec.substring(separatorIndex + 1);
                fontFamily = fontSpec.substring(0, separatorIndex).trim();
                fontSize = Integer.parseInt(sizeText);
            } catch (NumberFormatException e) {
                //
            }
        }
        return new Font(fontFamily, Font.PLAIN, fontSize);
    }

    private static void updateComponentTreeUi(Component component) {
        if (component != null) {
            SwingUtilities.updateComponentTreeUI(component);
        }
    }

    private static double resolveScaleFactor(Font currentUiFont, Font configuredFont) {
        if (currentUiFont == null || configuredFont == null) {
            return 1.0;
        }
        return TableColumnSizing.calculateFontScaleFactor(currentUiFont, configuredFont);
    }

    public static void dialog(String title, String msg) {
        if (component == null || GraphicsEnvironment.isHeadless()) {
            System.err.println(title + ": " + msg);
            return;
        }
        DialogHelper.showMessageDialog(component, msg, title, JOptionPane.PLAIN_MESSAGE);
    }

    public static void dialog2(String title, String msg) {
        new epox.webaom.ui.JFrameHtml(title, msg);
    }

    public static boolean confirm(String title, String msg, String pos, String neg) {
        if (component == null || GraphicsEnvironment.isHeadless()) {
            System.err.println(title + ": " + msg);
            return false;
        }
        Object[] o = {pos, neg};
        return DialogHelper.showOptionDialog(
                        AppContext.component,
                        msg,
                        title,
                        JOptionPane.DEFAULT_OPTION,
                        JOptionPane.WARNING_MESSAGE,
                        null,
                        o,
                        o[0])
                == 0;
    }

    /**
     * Shows a Yes/No/Cancel dialog.
     *
     * @param title
     *            dialog title
     * @param msg
     *            dialog message
     * @return 0 for Yes, 1 for No, 2 for Cancel, -1 if closed
     */
    public static int showYesNoCancelDialog(String title, String msg) {
        Object[] options = {"Yes", "No", "Cancel"};
        return DialogHelper.showOptionDialog(
                AppContext.component,
                msg,
                title,
                JOptionPane.YES_NO_CANCEL_OPTION,
                JOptionPane.WARNING_MESSAGE,
                null,
                options,
                options[0]);
    }

    /** Dialog result: truncate this filename. */
    public static final int FILENAME_TRUNCATE = 0;
    /** Dialog result: skip renaming this file. */
    public static final int FILENAME_SKIP = 1;
    /** Dialog result: truncate all long filenames in batch. */
    public static final int FILENAME_TRUNCATE_ALL = 2;
    /** Dialog result: skip all long filenames in batch. */
    public static final int FILENAME_SKIP_ALL = 3;

    /**
     * Shows a dialog when a generated filename exceeds OS limits.
     *
     * @param filename the filename that is too long
     * @param currentBytes current byte length of the filename
     * @param maxBytes maximum allowed bytes (typically 255)
     * @return one of FILENAME_TRUNCATE, FILENAME_SKIP, FILENAME_TRUNCATE_ALL, or FILENAME_SKIP_ALL
     */
    public static int showFilenameTooLongDialog(String filename, int currentBytes, int maxBytes) {
        if (GraphicsEnvironment.isHeadless()) {
            // Nobody can answer the dialog, so leave the file as it is.
            return FILENAME_SKIP;
        }
        String displayName = filename;
        if (displayName.length() > 60) {
            displayName = displayName.substring(0, 57) + "...";
        }

        String message = String.format(
                "<html><body style='width: 350px'>"
                        + "<p>The generated filename exceeds the OS limit:</p>"
                        + "<p style='font-family: monospace; word-wrap: break-word'>\"%s\"</p>"
                        + "<p>(%d bytes, max %d)</p>"
                        + "</body></html>",
                displayName, currentBytes, maxBytes);

        int result;
        try {
            Object[] options = {"Truncate", "Skip", "Truncate All", "Skip All"};
            result = DialogHelper.showOptionDialog(
                    AppContext.component,
                    message,
                    "Filename Too Long",
                    JOptionPane.DEFAULT_OPTION,
                    JOptionPane.WARNING_MESSAGE,
                    null,
                    options,
                    options[0]);
        } catch (IllegalStateException exception) {
            return FILENAME_SKIP;
        }

        switch (result) {
            case 0:
                return FILENAME_TRUNCATE;
            case 1:
                return FILENAME_SKIP;
            case 2:
                return FILENAME_TRUNCATE_ALL;
            case 3:
                return FILENAME_SKIP_ALL;
            default:
                return FILENAME_SKIP;
        }
    }

    public static boolean bitcmp(int s, int m) {
        return (s & m) == m;
    }

    /**
     * Reads a resource bundled with WebAOM as UTF-8 text.
     *
     * @return the resource's text, or null when this build does not contain it or it cannot be read
     */
    public static String getFileString(String name) {
        try (InputStream is = WebAOM.class.getClassLoader().getResourceAsStream(name)) {
            if (is == null) {
                LOGGER.warning("Bundled resource not found: " + name);
                return null;
            }
            return new String(is.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "Could not read bundled resource " + name, e);
            return null;
        }
    }

    public static void deleteFileAndFolder(File f, String s) {
        deleteFile(f, s);
        deleteEmptyFolder(f.getParentFile(), s);
    }

    /**
     * Deletes a folder left empty. A symlink to a folder is kept: deleting it would remove the link however many
     * files the folder it points to holds.
     */
    public static void deleteEmptyFolder(File folder, String s) {
        if (folder == null || Files.isSymbolicLink(folder.toPath()) || !folder.isDirectory()) {
            return;
        }
        deleteFile(folder, s);
    }

    public static void deleteFile(File f, String s) {
        if (f.delete()) {
            System.out.println("$ Deleted " + f + " (" + s + ")");
        }
    }

    public static void dumpStats() {
        System.out.println("@ JobList: " + AppContext.jobs);
        System.out.println("@ Cache: " + AppContext.cache);

        int sub0 = 0;
        int sub1 = 0;
        AniDBEntity b;
        AniDBEntity c;
        for (int i = 0; i < AppContext.animeTreeRoot.size(); i++) {
            b = AppContext.animeTreeRoot.get(i);
            if (b == null) {
                continue;
            }
            b.buildSortedChildArray();
            sub0 += b.size();
            for (int j = 0; j < b.size(); j++) {
                c = b.get(j);
                if (c != null) {
                    sub1 += c.size();
                }
            }
        }
        System.out.println("@ Tree: " + AppContext.animeTreeRoot.size() + ", " + sub0 + ", " + sub1);
    }
}
