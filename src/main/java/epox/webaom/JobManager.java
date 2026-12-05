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

import epox.webaom.db.DatabaseManager;
import epox.webaom.ui.actions.jobs.JobDeleteScope;
import java.awt.Desktop;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

public final class JobManager {
    private JobManager() {}

    private static final Object batchChoiceLock = new Object();
    private static volatile Integer batchFilenameLengthChoice = null;

    public static void resetBatchChoice() {
        synchronized (batchChoiceLock) {
            batchFilenameLengthChoice = null;
        }
    }

    private static int getBatchChoiceOrAsk(String filename, int currentBytes, int maxBytes) {
        synchronized (batchChoiceLock) {
            if (batchFilenameLengthChoice != null) {
                return batchFilenameLengthChoice;
            }
            int choice = AppContext.showFilenameTooLongDialog(filename, currentBytes, maxBytes);
            if (choice == AppContext.FILENAME_TRUNCATE_ALL || choice == AppContext.FILENAME_SKIP_ALL) {
                batchFilenameLengthChoice = choice;
            }
            return choice;
        }
    }

    public static void setPath(Job job, String path, boolean includeParent) {
        synchronized (job) {
            if (job.check(Job.S_DOING)) {
                return;
            }
            int newStatus = Job.FAILED;
            File destinationFolder = new File(path);
            File originalFile = job.targetFile != null ? job.targetFile : job.currentFile;
            String fileName = "";
            if (includeParent) {
                fileName += originalFile.getParentFile().getName() + File.separatorChar;
            }
            fileName += originalFile.getName();
            File newFile = new File(destinationFolder + File.separator + fileName);
            if (job.getHealth() == Job.H_MISSING) {
                job.find(newFile);
                AppContext.databaseManager.update(0, job, DatabaseManager.INDEX_JOB);
            } else if (updatePath(job, newFile)) {
                if (job.targetFile != null) {
                    newStatus = Job.MOVEWAIT;
                } else {
                    newStatus = Job.FINISHED;
                }
                job.setStatus(newStatus, true);
                AppContext.databaseManager.update(0, job, DatabaseManager.INDEX_JOB);
            }
        }
    }

    public static void setName(Job job, String newName) {
        synchronized (job) {
            if (job.check(Job.S_DOING)) {
                return;
            }
            if (job.getHealth() != Job.H_MISSING
                    && job.getStatus() == Job.FINISHED
                    && newName != null
                    && !newName.isEmpty()) {
                File renamedFile = new File(job.currentFile.getParent() + File.separatorChar + newName);
                if (job.currentFile.renameTo(renamedFile)) {
                    JobManager.setJobFile(job, renamedFile);
                }
                updateStatus(job, Job.FINISHED);
            }
        }
    }

    public static void restoreName(Job job) {
        setName(job, job.originalName);
    }

    public static void openInDefaultPlayer(Job job) {
        if (!job.getFile().exists()) {
            return;
        }
        try {
            String os = System.getProperty("os.name").toLowerCase();
            if (os.contains("mac")) {
                new ProcessBuilder("open", job.getFile().getAbsolutePath()).start();
            } else if (os.contains("win")) {
                new ProcessBuilder("cmd", "/c", "start", "", job.getFile().getAbsolutePath()).start();
            } else if (os.contains("nix") || os.contains("nux")) {
                new ProcessBuilder("xdg-open", job.getFile().getAbsolutePath()).start();
            } else if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(job.getFile());
            }
        } catch (IOException ex) {
            ex.printStackTrace();
        }
    }

    public static void openInExplorer(Job job) {
        if (!job.getFile().exists()) {
            return;
        }
        try {
            String os = System.getProperty("os.name").toLowerCase();
            if (os.contains("mac")) {
                new ProcessBuilder("open", "-R", job.getFile().getAbsolutePath()).start();
            } else if (os.contains("win")) {
                new ProcessBuilder("explorer", "/select,", job.getFile().getAbsolutePath()).start();
            } else if (os.contains("nix") || os.contains("nux")) {
                new ProcessBuilder("xdg-open", job.getFile().getParentFile().getAbsolutePath()).start();
            } else if (Desktop.isDesktopSupported()) {
                Desktop.getDesktop().open(job.getFile().getParentFile());
            }
        } catch (IOException ex) {
            ex.printStackTrace();
        }
    }

    public static void runAvdump(Job job) {
        if (!job.getFile().exists()) {
            return;
        }
        try {
            new ProcessBuilder(
                            "cmd", "/C", "start", "avdump", "-ps", job.getFile().getAbsolutePath())
                    .start();
        } catch (IOException ex) {
            ex.printStackTrace();
        }
    }

    /**
     * Permanently remove jobs from the UI list.
     * Caller is responsible for filtering out running jobs before calling this method.
     *
     * @param jobs jobs to delete (should not contain running jobs)
     * @return number of jobs removed
     */
    public static int deleteJobs(Collection<Job> jobs, JobDeleteScope scope) {
        if (jobs == null || jobs.isEmpty() || scope == null) {
            return 0;
        }
        Set<Job> uniqueJobs = new LinkedHashSet<>();
        for (Job job : jobs) {
            if (job != null) {
                uniqueJobs.add(job);
            }
        }
        if (uniqueJobs.isEmpty()) {
            return 0;
        }

        ArrayList<Job> physicallyRemovedJobs = new ArrayList<>();
        int removedCount = 0;
        boolean altViewChanged = false;
        for (Job job : uniqueJobs) {
            boolean originalJobsVisible = job.isJobsVisible();
            boolean originalAltVisible = job.isAltVisible();

            if (scope == JobDeleteScope.JOBS) {
                if (!originalJobsVisible) {
                    continue;
                }
                job.setJobsVisible(false);
            } else {
                if (!originalAltVisible) {
                    continue;
                }
                job.setAltVisible(false);
                altViewChanged = true;
            }

            boolean persisted = true;
            if (AppContext.databaseManager != null && AppContext.databaseManager.hasPersistentJobIdentity(job)) {
                persisted = AppContext.databaseManager.updateJobVisibility(job);
            }
            if (!persisted) {
                job.setJobsVisible(originalJobsVisible);
                job.setAltVisible(originalAltVisible);
                continue;
            }

            if (scope == JobDeleteScope.JOBS && originalJobsVisible) {
                if (job.check(Job.H_NORMAL)) {
                    AppContext.jobs.updateQueues(job, job.getStatus(), -1);
                }
                AppContext.jobCounter.unregister(job.getStatus(), job.getHealth());
            }
            removedCount++;
            if (!job.isJobsVisible() && !job.isAltVisible()) {
                physicallyRemovedJobs.add(job);
            }
        }

        if (!physicallyRemovedJobs.isEmpty()) {
            AppContext.jobs.removeJobs(physicallyRemovedJobs);
        } else if (scope == JobDeleteScope.JOBS) {
            AppContext.jobs.refreshView();
        }
        if (scope == JobDeleteScope.ALT && removedCount > 0) {
            refreshAltView();
        } else if (altViewChanged && removedCount > 0) {
            refreshAltView();
        }
        return removedCount;
    }

    private static void refreshAltView() {
        if (AppContext.gui != null && AppContext.gui.altViewPanel != null) {
            AppContext.gui.altViewPanel.updateAlternativeView(true);
        } else if (AppContext.cache != null) {
            AppContext.cache.rebuildTree();
        }
    }

    public static void updateStatus(Job job, int status) {
        updateStatus(job, status, false);
    }

    public static void updateStatus(Job job, int status, boolean checkIfBusy) {
        synchronized (job) {
            if (checkIfBusy && job.check(Job.S_DOING)) {
                return;
            }
            if ((status & Job.M_H) > 0) {
                job.updateHealth(status);
                return;
            }
            if (job.isLocked(status)) { // we don't wanna mess with all types
                return;
            }
            int newStatus = -1;
            switch (status) {
                case Job.HASHED:
                    if (job.ed2kHash == null) {
                        return;
                    }
                    if (job.anidbFile == null) {
                        newStatus = Job.IDENTWAIT;
                    } else {
                        newStatus = Job.FINISHED;
                    }
                    if (job.isFresh) {
                        if (AppContext.databaseManager.isConnected()
                                && !AppContext.databaseManager.update(
                                        0, job, DatabaseManager.INDEX_JOB)) { // add job to db, if it exist...
                            newStatus = AppContext.databaseManager.getJob(job, true); // then retrieve
                            if (newStatus >= 0) { // if job exist in db... (should be true, always)
                                AppContext.cache.gatherInfo(job, true); // retrieve info (like anime, group, etc.)
                                // File old = job.nfile; //copy the original location (little abuse
                                // of nfile)
                                job.targetFile = null;
                                // if(newStatus==Job.FINISHED&&old!=null&&old.exists()){ //presume old
                                // location is right
                                //	newStatus = Job.MOVEWAIT; //move (or rather check and delete)
                                //	job.nfile = old; //move function use nfile for this
                                // }else{ //the original file was moved, or the job never finished
                                if (updatePath(job)) { // apply rules
                                    if (job.targetFile != null) {
                                        newStatus = Job.MOVEWAIT; // we want to move to a new
                                    }
                                    // location, is it the same as
                                    // the orig?
                                    else {
                                        newStatus = Job.FINISHED;
                                    }
                                } else {
                                    newStatus = Job.FAILED;
                                }
                                // }
                                // old = null;
                            } else {
                                newStatus = Job.FAILED;
                                job.setError("Database error. See log/debug.");
                            }
                        }
                        job.isFresh = false;
                    }
                    break;
                case Job.IDENTIFIED:
                    if (job.anidbFile == null || job.anidbFile.getFileId() == 0 || !updatePath(job)) {
                        newStatus = Job.FAILED;
                    } else if (AppContext.autoadd && job.mylistId == 0) {
                        newStatus = Job.ADDWAIT;
                    } else if (job.targetFile != null) {
                        newStatus = Job.MOVEWAIT;
                    } else {
                        newStatus = Job.FINISHED;
                    }
                    break;
                case Job.ADDED:
                    if (job.anidbFile == null || job.anidbFile.getFileId() == 0) {
                        return;
                    }
                    if (job.targetFile != null) {
                        newStatus = Job.MOVEWAIT;
                    } else {
                        newStatus = Job.FINISHED;
                    }
                    break;
                case Job.MOVED:
                    newStatus = Job.FINISHED;
                    break;
                case Job.FAILED:
                    newStatus = Job.FAILED;
                    break;
                case Job.ADDWAIT:
                    if (job.anidbFile == null) {
                        newStatus = Job.FAILED;
                        job.setError("Can't add unknown file to mylist.");
                        break;
                    }
                case Job.FINISHED:
                    // if(job.afl==null||job.afl.fid==0) return; //is it ok to disable this?
                    job.targetFile = null;
                    newStatus = status;
                    break;
                default:
                    newStatus = status;
            }
            job.setStatus(newStatus, true);
            if (!job.isFresh && job.check(Job.F_DB)) {
                AppContext.databaseManager.update(0, job, DatabaseManager.INDEX_JOB);
            }
        }
    }

    public static boolean updatePath(Job job) {
        if (!AppContext.opt.getBoolean(Options.BOOL_AUTO_RENAME)) {
            return true; // Skip automatic renaming
        }
        if (job.incompl()) {
            job.setError("Extensive fileinfo not available.");
            AppContext.gui.println(HyperlinkBuilder.formatAsName(job.currentFile)
                    + " cannot be renamed: Extensive fileinfo not available.");
            return false;
        }
        return updatePath(job, AppContext.rules.apply(job));
    }

    public static boolean applyRulesForced(Job job) {
        if (job.incompl()) {
            job.setError("Extensive fileinfo not available.");
            AppContext.gui.println(HyperlinkBuilder.formatAsName(job.currentFile)
                    + " cannot be renamed: Extensive fileinfo not available.");
            return false;
        }
        File dest = AppContext.rules.apply(job);
        if (dest == null) {
            return false;
        }
        boolean success = updatePath(job, dest);
        if (success && job.targetFile != null) {
            job.setStatus(Job.MOVEWAIT, true);
        } else if (success) {
            job.setStatus(Job.FINISHED, true);
        }
        return success;
    }

    public static boolean updatePath(Job job, File destinationFile) { // only want to use renameTo if same partition
        job.targetFile = null;
        if (destinationFile == null) {
            return true;
        }

        // CHECK FILENAME LENGTH
        String destFilename = destinationFile.getName();
        if (Rules.isFilenameTooLong(destFilename)) {
            int currentBytes = Rules.getFilenameByteLength(destFilename);
            int choice = getBatchChoiceOrAsk(destFilename, currentBytes, Rules.MAX_FILENAME_BYTES);

            if (choice == AppContext.FILENAME_TRUNCATE || choice == AppContext.FILENAME_TRUNCATE_ALL) {
                String truncatedName = Rules.smartTruncateFilename(destFilename, Rules.MAX_FILENAME_BYTES);
                destinationFile = new File(destinationFile.getParent(), truncatedName);
                AppContext.gui.println("Truncated filename to: " + HyperlinkBuilder.formatAsName(destinationFile));
            } else {
                String displayName = destFilename.length() > 50 ? destFilename.substring(0, 50) + "..." : destFilename;
                AppContext.gui.println("Skipped rename due to long filename: "
                        + HyperlinkBuilder.formatAsName(displayName) + " (" + currentBytes + " bytes)");
                return true;
            }
        }

        // EQUAL
        boolean isNormalMove = true;
        if (job.currentFile.equals(destinationFile)) {
            if (job.currentFile.getName().equals(destinationFile.getName())) // win case sens
            {
                return true;
            }
            isNormalMove = false;
        }
        String sourceDisplayName = HyperlinkBuilder.formatAsName(job.currentFile);
        String destDisplayName = HyperlinkBuilder.formatAsName(destinationFile);
        // SOURCE FILE HEALTHY?
        if (!job.currentFile.exists()) {
            job.setError("File does not exist.");
            AppContext.gui.println(sourceDisplayName + " cannot be moved. File not found.");
            return false;
        }
        // DESTINATION FILE HEALTHY?
        if (isNormalMove && destinationFile.exists()) {
            if (job.currentFile.length() == destinationFile.length()) { // could be the same
                job.targetFile = destinationFile;
                AppContext.gui.println(sourceDisplayName + " will be moved to " + destDisplayName + " later.");
                return true;
            }
            job.setError("File cannot be moved. Destination file already exists!");
            AppContext.gui.println(sourceDisplayName + " cannot be moved to " + destDisplayName
                    + ": Destination file already exists!");
            return false;
        }
        // DESTINATION FOLDER OK?
        File parentFolder = destinationFile.getParentFile();
        if (!parentFolder.exists() && !parentFolder.mkdirs()) {
            job.setError("Folder " + parentFolder + " cannot be created!");
            AppContext.gui.println("Folder " + HyperlinkBuilder.formatAsName(parentFolder) + " cannot be created!");
            return false;
        }
        AppContext.jobs.addPath(destinationFile);
        job.directoryId = -1;
        // TRY TO MOVE: WINDOWS
        String sourcePath = job.currentFile.getAbsolutePath().toLowerCase();
        String destPath = destinationFile.getAbsolutePath().toLowerCase();
        String cleanupMessage = "Cleanup after successful rename operation.";
        if (sourcePath.charAt(1) == ':' || destPath.charAt(1) == ':') { // windows (not network)
            if (sourcePath.charAt(0) == destPath.charAt(0)) {
                if (job.currentFile.renameTo(destinationFile)) {
                    moveSiblingFiles(job.currentFile, destinationFile);
                    AppContext.deleteEmptyFolder(job.currentFile.getParentFile(), cleanupMessage);
                    JobManager.setJobFile(job, destinationFile);
                    AppContext.gui.println("Renamed " + sourceDisplayName + " to " + destDisplayName);
                    return true;
                }
                AppContext.gui.println(HyperlinkBuilder.formatAsError("Renaming failed!") + " (" + sourceDisplayName
                        + " to " + destDisplayName + ")");
                return false;
            }
            job.targetFile = destinationFile;
            AppContext.gui.println(sourceDisplayName + " will be moved to " + destDisplayName + " later.");
            return true;
        }
        // TRY TO MOVE: *NIX
        if (job.currentFile.renameTo(destinationFile)) { // linux can't rename over partitions
            moveSiblingFiles(job.currentFile, destinationFile);
            AppContext.deleteEmptyFolder(job.currentFile.getParentFile(), cleanupMessage);
            JobManager.setJobFile(job, destinationFile);
            AppContext.gui.println("Renamed " + sourceDisplayName + " to " + destDisplayName);
            return true;
        }
        job.targetFile = destinationFile;
        AppContext.gui.println(sourceDisplayName + " will be moved to " + destDisplayName + " later.");
        return true;
        // THE END
    }

    public static void setJobFile(Job job, File file) {
        if (Cache.getTreeSortMode() == Cache.MODE_ANIME_FOLDER_FILE) {
            AppContext.cache.treeRemove(job);
            job.currentFile = file;
            AppContext.cache.treeAdd(job);
        } else {
            job.currentFile = file;
        }
    }

    public static void showInfo(Job job) {
        AppContext.dialog2(job.currentFile.getName(), job.convert(AppContext.fileSchemaTemplate));
    }

    public static void moveSiblingFiles(File sourceFile, File destinationFile) {
        File destParent = destinationFile.getParentFile();
        for (File sibling : siblingFiles(sourceFile)) {
            if (sibling.getName().equals(destinationFile.getName())
                    && isSameFile(sibling.getParentFile(), destinationFile.getParentFile())) {
                // Renamed within its folder to a name that starts with the old one, such as Show.1080p.mkv for
                // Show.mkv: the file itself, already renamed, is not one of its companions.
                continue;
            }
            File destSibling =
                    new File(destParent, siblingDestinationName(sibling.getName(), sourceFile, destinationFile));
            if (destSibling.exists()) {
                continue;
            }
            if (!sibling.renameTo(destSibling)) {
                AppContext.gui.println(
                        "Failed to rename sibling file: " + HyperlinkBuilder.formatAsName(sibling.getName()));
            } else {
                AppContext.gui.println("Renamed sibling: " + HyperlinkBuilder.formatAsName(sibling.getName()));
            }
        }
    }

    /**
     * Whether both name the same folder, through symlinks included. Compared this way rather than file to file, a
     * companion hard-linked to the renamed file, under its own name, still counts as a companion.
     */
    private static boolean isSameFile(File first, File second) {
        try {
            return Files.isSameFile(first.toPath(), second.toPath());
        } catch (IOException | SecurityException ex) {
            return false;
        }
    }

    /**
     * Lists the files that belong with a file being renamed or moved: those named after its base name followed by a
     * dot, such as {@code episode.srt} and {@code episode.en.srt} for {@code episode.mkv}. Files of other episodes
     * that only start with the same text, such as {@code episode 10.srt}, are not included.
     */
    static File[] siblingFiles(File sourceFile) {
        String sourceFileName = sourceFile.getName();
        String siblingPrefix = baseNameOf(sourceFileName) + ".";
        File[] siblings = sourceFile.getParentFile().listFiles(f -> {
            String name = f.getName();
            return name.startsWith(siblingPrefix) && !name.equals(sourceFileName);
        });
        return siblings == null ? new File[0] : siblings;
    }

    /**
     * Names a sibling such as {@code episode.en.srt} after the renamed file, keeping everything that follows the
     * source's base name.
     */
    static String siblingDestinationName(String siblingName, File sourceFile, File destinationFile) {
        String suffix = siblingName.substring(baseNameOf(sourceFile.getName()).length());
        return baseNameOf(destinationFile.getName()) + suffix;
    }

    private static String baseNameOf(String fileName) {
        int dotIndex = fileName.lastIndexOf('.');
        return dotIndex > 0 ? fileName.substring(0, dotIndex) : fileName;
    }

    private static String getBaseName(File file) {
        String path = file.getAbsolutePath();
        int dotIndex = path.lastIndexOf('.');
        if (dotIndex > 0) {
            return path.substring(0, dotIndex);
        }
        return path;
    }
}
