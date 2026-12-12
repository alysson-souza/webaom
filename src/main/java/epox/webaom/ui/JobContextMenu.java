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

package epox.webaom.ui;

import epox.av.AVInfo;
import epox.swing.FileChooserBuilder;
import epox.webaom.AppContext;
import epox.webaom.Job;
import epox.webaom.ui.actions.jobs.JobActionCommand;
import epox.webaom.ui.actions.jobs.JobActionController;
import epox.webaom.ui.actions.jobs.JobDeleteScope;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JTable;
import javax.swing.SwingUtilities;

public class JobContextMenu extends JPopupMenu implements MouseListener, ActionListener {
    protected final JTable table;
    protected final RowModel rowModel;
    private final JobActionController controller;
    private final JMenuItem[] menuItems;
    protected transient MenuWorker worker = null;

    public JobContextMenu(final JTable table, final RowModel rowModel) {
        this(table, rowModel, JobActionController.createDefault());
    }

    public JobContextMenu(final JTable table, final RowModel rowModel, JobDeleteScope deleteScope) {
        this(table, rowModel, JobActionController.createDefault(deleteScope));
    }

    JobContextMenu(final JTable table, final RowModel rowModel, JobActionController controller) {
        this.table = table;
        this.rowModel = rowModel;
        this.controller = controller;

        menuItems = new JMenuItem[JobActionCommand.values().length];
        for (int index = 0; index < menuItems.length; index++) {
            JobActionCommand command = JobActionCommand.fromId(index);
            if (command == null || command.separator()) {
                this.addSeparator();
            } else {
                String label = command == JobActionCommand.REMOVE_LOCAL
                        ? controller.localRemoveActionLabel()
                        : command.label();
                menuItems[index] = new JMenuItem(label);
                menuItems[index].addActionListener(this);
                menuItems[index].setActionCommand("" + index);
                this.add(menuItems[index]);
            }
        }
    }

    /** Returns the menu label of a command, or null for a separator or an unknown command ID. */
    public static String commandText(int commandId) {
        JobActionCommand command = JobActionCommand.fromId(commandId);
        return command == null ? null : command.label();
    }

    public static boolean separator(int commandId) {
        JobActionCommand command = JobActionCommand.fromId(commandId);
        return command != null && command.separator();
    }

    /** Returns true if the command only applies to a single selected job. */
    public static boolean single(int commandId) {
        JobActionCommand command = JobActionCommand.fromId(commandId);
        return command != null && command.single();
    }

    final synchronized Thread currentWorkerThread() {
        return worker;
    }

    private synchronized boolean hasWorker() {
        return worker != null;
    }

    private synchronized void setWorker(MenuWorker menuWorker) {
        worker = menuWorker;
    }

    public void stop() {
        try {
            MenuWorker currentWorker = worker;
            if (currentWorker != null) {
                currentWorker.requestStop();
            }
        } catch (Exception ignored) {
            // don't care
        }
    }

    @Override
    public void mouseEntered(MouseEvent event) {
        /* don't care */
    }

    @Override
    public void mouseExited(MouseEvent event) {
        /* don't care */
    }

    @Override
    public void mousePressed(MouseEvent event) {
        if (table instanceof JTableJobs) {
            ((JTableJobs) table).updateEnabled = false;
        }
    }

    @Override
    public void mouseReleased(MouseEvent event) {
        if (table instanceof JTableJobs) {
            ((JTableJobs) table).updateEnabled = true;
        }
    }

    @Override
    public void mouseClicked(MouseEvent event) {
        if (AppContext.isInteractionBlocked()) {
            return;
        }
        if (!hasWorker() && SwingUtilities.isRightMouseButton(event)) {
            menuItems[JobActionCommand.PARSE.id()].setEnabled(AVInfo.ok());
            this.updateUI();
            show(table, event.getX(), event.getY());
        }
    }

    @Override
    public void actionPerformed(ActionEvent event) {
        if (AppContext.isInteractionBlocked()) {
            return;
        }
        if (table.getSelectedRowCount() > 0) {
            JobActionCommand command = JobActionCommand.fromId(Integer.parseInt(event.getActionCommand()));
            if (command != null) {
                MenuWorker menuWorker = new MenuWorker(command);
                setWorker(menuWorker);
                menuWorker.start();
            }
        }
    }

    void command(JobActionCommand command, Job[] jobs, String folderPath) {
        if (jobs.length < 1) {
            return;
        }
        if (command == JobActionCommand.EDIT_PATH) {
            folderPath = DialogHelper.showInputDialog(
                    AppContext.frame, "Edit path", jobs[0].getFile().getParent());
            if (folderPath == null || folderPath.length() < 2) {
                return;
            }
        }
        for (Job job : jobs) {
            if (job != null) {
                controller.executeCommand(command, job, folderPath);
            }
        }
    }

    void executeSelectedRowsCommand(JobActionCommand command, int[] selectedRows, String folderPath) {
        if (command == null || selectedRows.length == 0) {
            return;
        }
        if (command == JobActionCommand.REMOVE_LOCAL) {
            Set<Job> selectedJobs = collectSelectedJobs(selectedRows);
            controller.deleteSelectedJobs(selectedJobs);
            return;
        }
        for (int selectedRow : selectedRows) {
            Job[] jobs = rowModel.getJobs(toModelRow(selectedRow));
            if (jobs != null) {
                command(command, jobs, folderPath);
            }
        }
    }

    void commandSingle(JobActionCommand command, Job job) {
        switch (command) {
            case EDIT_NAME:
                String currentName = job.getFile().getName();
                String editedName = DialogHelper.showInputDialog(AppContext.frame, "Edit name", currentName);
                controller.executeSingleCommand(command, job, editedName, null);
                break;
            case SET_FID:
                String fidInput = DialogHelper.showInputDialog(AppContext.frame, "Insert fid", "");
                controller.executeSingleCommand(command, job, null, fidInput);
                break;
            default:
                controller.executeSingleCommand(command, job, null, null);
                break;
        }
    }

    private Job getSingleSelectedJob() {
        int selectedRow = toModelRow(table.getSelectedRow());
        if (selectedRow < 0) {
            return null;
        }
        Job[] jobs = rowModel.getJobs(selectedRow);
        if (jobs == null || jobs.length == 0) {
            return null;
        }
        return jobs[0];
    }

    String getFolder() {
        FileChooserBuilder.FileChooserResult chooserResult = FileChooserBuilder.createWithLastDirectory(
                        AppContext.lastDirectory)
                .forDirectories()
                .multiSelection(false)
                .withStateStoreId("job-folder")
                .showDialog(AppContext.component, "Select Directory");

        String currentDirectory = chooserResult.getCurrentDirectory();
        if (currentDirectory != null && !currentDirectory.isEmpty()) {
            AppContext.lastDirectory = currentDirectory;
        }

        if (chooserResult.isApproved() && chooserResult.getSelectedFile() != null) {
            AppContext.lastDirectory = chooserResult.getSelectedFile().getAbsolutePath();
            return chooserResult.getSelectedFile().getAbsolutePath();
        }

        return null;
    }

    private int toModelRow(int viewRow) {
        if (viewRow < 0) {
            return viewRow;
        }
        try {
            return table.convertRowIndexToModel(viewRow);
        } catch (Exception ex) {
            return viewRow;
        }
    }

    private Set<Job> collectSelectedJobs(int[] selectedRows) {
        Set<Job> selectedJobs = new LinkedHashSet<>();
        for (int selectedRow : selectedRows) {
            Job[] jobs = rowModel.getJobs(toModelRow(selectedRow));
            if (jobs == null) {
                continue;
            }
            for (Job job : jobs) {
                if (job != null) {
                    selectedJobs.add(job);
                }
            }
        }
        return selectedJobs;
    }

    private class MenuWorker extends Thread {
        final JobActionCommand command;
        private final AtomicBoolean run = new AtomicBoolean(true);

        MenuWorker(JobActionCommand command) {
            super("pMenu");
            this.command = command;
        }

        void requestStop() {
            run.set(false);
        }

        @Override
        public void run() {
            try {
                if (command.single()) {
                    try {
                        Job selectedJob = getSingleSelectedJob();
                        if (selectedJob != null) {
                            commandSingle(command, selectedJob);
                        }
                    } catch (ArrayIndexOutOfBoundsException ignored) {
                        // Selection may be empty
                    }
                    return;
                }

                String folderPath = null;
                if (command.requiresFolderSelection()) {
                    folderPath = getFolder();
                    if (folderPath == null) {
                        return;
                    }
                }
                int[] selectedRows = table.getSelectedRows();

                table.clearSelection();
                if (run.get()) {
                    executeSelectedRowsCommand(command, selectedRows, folderPath);
                }
            } finally {
                synchronized (JobContextMenu.this) {
                    if (worker == this) {
                        worker = null;
                    }
                }
            }
        }
    }
}
