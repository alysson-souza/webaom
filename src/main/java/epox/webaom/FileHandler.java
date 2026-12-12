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

import com.formdev.flatlaf.util.SystemFileChooser;
import epox.swing.UniqueStringList;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.StringTokenizer;

public class FileHandler {

    private static final String[] DEFAULT_EXTENSIONS = {
        "3gp", "asf", "avi", "dat", "divx", "f4v", "flv", "m2ts", "m2v", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg",
        "mts", "ogm", "ogv", "qt", "ram", "rm", "rmvb", "ts", "vob", "webm", "wmv",
    };

    public final UniqueStringList allowedExtensions;

    public FileHandler() {
        allowedExtensions = new UniqueStringList(Options.FIELD_SEPARATOR);
    }

    public void loadDefaultExtensions() {
        for (String ext : DEFAULT_EXTENSIONS) {
            addExtension(ext);
        }
    }

    public javax.swing.filechooser.FileFilter createExtensionFilter() {
        return new javax.swing.filechooser.FileFilter() {
            @Override
            public boolean accept(File file) {
                if (file.isDirectory()) {
                    return true;
                }
                return (allowedExtensions.includes(getExtension(file)) || allowedExtensions.getSize() == 0);
            }

            @Override
            public String getDescription() {
                return "Allowed video files";
            }
        };
    }

    public SystemFileChooser.FileFilter createSystemExtensionFilter() {
        if (allowedExtensions.getSize() == 0) {
            return null;
        }

        String[] extensions = Arrays.stream(allowedExtensions.getStrings())
                .map(Object::toString)
                .toArray(String[]::new);
        return new SystemFileChooser.FileNameExtensionFilter("Allowed video files", extensions);
    }

    public java.io.FileFilter createFileFilter() {
        return file -> {
            if (file.isDirectory()) {
                return true;
            }
            return (allowedExtensions.includes(getExtension(file)) || allowedExtensions.getSize() == 0);
        };
    }

    public synchronized void addExtension(String extension) {
        allowedExtensions.add(extension);
    }

    public synchronized void removeExtension(int index) {
        allowedExtensions.removeElementAt(index);
    }

    public synchronized boolean addFile(File file) {
        if (AppContext.isInteractionBlocked()) {
            return false;
        }
        if ((allowedExtensions.includes(getExtension(file)) || allowedExtensions.getSize() == 0)
                && !AppContext.jobs.has(file)
                && !isFileLocked(file)) {
            Job job = AppContext.jobs.add(file);
            if (job != null) {
                if (job.getHealth() == Job.H_PAUSED) {
                    job.updateHealth(Job.H_PAUSED);
                }
                return true;
            }
        }
        return false;
    }

    protected String getExtension(File file) {
        int dotIndex = file.getName().lastIndexOf(".");
        // A leading dot marks a hidden file such as ".profile", not an extension.
        if (dotIndex <= 0) {
            return null;
        }
        return file.getName().substring(dotIndex + 1).toLowerCase();
    }

    private boolean isFileLocked(File file) {
        try {
            InputStream inputStream = new FileInputStream(file);
            inputStream.close();
            return false;
        } catch (FileNotFoundException e) {
            // File not found means it's inaccessible
        } catch (IOException e) {
            e.printStackTrace();
        }
        return true;
    }

    public synchronized void saveOptions(Options options) {
        String extensionList = "";
        Object[] extensions = allowedExtensions.getStrings();
        for (Object extension : extensions) {
            extensionList += extension + Options.FIELD_SEPARATOR;
        }
        options.setString(Options.STR_EXTENSIONS, extensionList);
    }

    public synchronized void loadOptions(Options options) {
        String encodedExtensions = options.getString(Options.STR_EXTENSIONS);
        if (encodedExtensions == null) {
            loadDefaultExtensions();
            return;
        }
        if (encodedExtensions.isBlank()) {
            return;
        }
        StringTokenizer tokenizer = new StringTokenizer(encodedExtensions, Options.FIELD_SEPARATOR);
        while (tokenizer.hasMoreTokens()) {
            allowedExtensions.add(tokenizer.nextToken());
        }
    }
}
