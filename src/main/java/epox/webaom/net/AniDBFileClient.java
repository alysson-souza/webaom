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

/*
 * Created on 10.des.2005 18:58:48
 * Filename: aConEx.java
 */
package epox.webaom.net;

import epox.swing.Log;
import epox.util.StringUtilities;
import epox.webaom.Job;
import epox.webaom.data.Mylist;

public class AniDBFileClient extends AniDBConnection {
    /** Query parameters for file and anime data fields bitmasks */
    private static final String FILE_AND_ANIME_CODES = "&fcode=123682590&acode=75435779";

    public AniDBFileClient(Log log, AniDBConnectionSettings settings) {
        super(log, settings);
    }

    /** Escapes special characters for XML/HTML encoding and converts newlines to BR tags. */
    public static String escapeForXml(String input) {
        String escaped = input.replace("&", "&amp;");
        escaped = escaped.replace("\r", "");
        escaped = escaped.replace("\n", "<br />");
        return escaped;
    }

    /**
     * Answer to a FILE lookup.
     *
     * @param fields the reply's data fields, or null when AniDB sent no file data
     * @param noSuchFile whether AniDB definitively answered that it has no such file (reply 320)
     * @param error why there are no fields, or null when there are
     */
    public record FileLookup(String[] fields, boolean noSuchFile, String error) {}

    /** Looks a file up by size and ED2K hash, telling "no such file" apart from any other failure. */
    public FileLookup lookupFile(long fileSize, String ed2kHash, String fileName) throws AniDBException {
        String query = "size=" + fileSize + "&ed2k=" + ed2kHash + FILE_AND_ANIME_CODES;
        String ed2kLink = "ed2k://|file|" + fileName + "|" + fileSize + "|" + ed2kHash + "|";
        return lookupFile(send("FILE", query, true), ed2kLink);
    }

    /** Looks a file up by its AniDB file id, telling "no such file" apart from any other failure. */
    public FileLookup lookupFile(int fileId, String fileName) throws AniDBException {
        return lookupFile(send("FILE", "fid=" + fileId + FILE_AND_ANIME_CODES, true), fileName);
    }

    private FileLookup lookupFile(AniDBConnectionResponse response, String fileName) {
        String failure;
        if (response == null) {
            failure = "AniDB sent no reply for " + fileName + ".";
        } else {
            switch (response.code) {
                case AniDBConnectionResponse.FILE:
                    return new FileLookup(StringUtilities.split(response.data, '|'), false, null);
                case AniDBConnectionResponse.NO_SUCH_FILE:
                    failure = "No such file in AniDB: " + fileName;
                    error(failure);
                    return new FileLookup(null, true, failure);
                case AniDBConnectionResponse.INTERNAL_SERVER_ERROR:
                    failure = "Internal server error on " + fileName + ". (Illegal char in epname?)";
                    break;
                default:
                    failure = "Unexpected response (" + response.code + "): " + response.message;
            }
        }
        error(failure);
        return new FileLookup(null, false, failure);
    }

    /**
     * Outcome of a MYLISTADD request.
     *
     * @param listEntryId the MyList entry id, or 0 when the request failed
     * @param result what happened to the entry
     */
    public record MylistAddOutcome(int listEntryId, Result result) {
        static final MylistAddOutcome FAILED = new MylistAddOutcome(0, Result.FAILED);

        /** What a MYLISTADD request did to the file's entry. */
        public enum Result {
            /** A new entry was created. */
            CREATED,
            /** An existing entry had the requested fields changed. */
            EDITED,
            /** An existing entry was left as it was, because no field was requested. */
            KEPT,
            /** An entry exists, but AniDB refused to change the requested fields. */
            EDIT_REJECTED,
            /** The request failed; there is no entry id. */
            FAILED
        }

        public boolean succeeded() {
            return listEntryId > 0;
        }
    }

    /**
     * Fields to change on an existing MyList entry. A null field is left out of the request, so AniDB keeps
     * the value it has.
     */
    public record MylistEdit(Integer state, Boolean viewed, String source, String storage, String other) {
        public static MylistEdit none() {
            return new MylistEdit(null, null, null, null, null);
        }

        public boolean isEmpty() {
            return state == null && viewed == null && source == null && storage == null && other == null;
        }
    }

    /**
     * Adds the file to MyList, leaving any existing entry untouched.
     *
     * <p>This is the behaviour the desktop job pipeline relies on: a bulk run must never rewrite the
     * state of entries the user already curated.
     */
    public int addFileToMylist(Job job, Mylist mylistEntry) throws AniDBException {
        return addToMylist(job, mylistEntry, MylistEdit.none()).listEntryId();
    }

    /**
     * Makes sure the file is in MyList. A missing entry is created from {@code newEntry}. An existing entry
     * is kept as it is when {@code edit} is empty; otherwise it is edited with only the fields {@code edit}
     * supplies, and AniDB keeps every other field.
     */
    public MylistAddOutcome addToMylist(Job job, Mylist newEntry, MylistEdit edit) throws AniDBException {
        AniDBConnectionResponse response = send("MYLISTADD", newEntryParameters(job, newEntry), true);
        if (response == null) {
            return MylistAddOutcome.FAILED;
        }
        switch (response.code) {
            case AniDBConnectionResponse.MYLIST_ENTRY_ADDED:
                return new MylistAddOutcome(Integer.parseInt(response.data), MylistAddOutcome.Result.CREATED);
            case AniDBConnectionResponse.FILE_ALREADY_IN_MYLIST: {
                // Response format: {lid}|{fid}|{eid}|{aid}|{gid}|{date}|{state}|...
                String[] fields = StringUtilities.split(response.data, '|');
                int listEntryId = Integer.parseInt(fields[0]);
                if (edit.isEmpty()) {
                    error(job.anidbFile.getDefaultName() + " is already in mylist.");
                    return new MylistAddOutcome(listEntryId, MylistAddOutcome.Result.KEPT);
                }
                AniDBConnectionResponse editResponse = send("MYLISTADD", editParameters(listEntryId, edit), true);
                if (editResponse != null && editResponse.code == AniDBConnectionResponse.MYLIST_ENTRY_EDITED) {
                    return new MylistAddOutcome(listEntryId, MylistAddOutcome.Result.EDITED);
                }
                error(job.anidbFile.getDefaultName() + " is already in mylist and could not be updated"
                        + (editResponse == null ? "." : ": " + editResponse.message));
                return new MylistAddOutcome(listEntryId, MylistAddOutcome.Result.EDIT_REJECTED);
            }
            case AniDBConnectionResponse.NO_SUCH_MYLIST_FILE:
                error(job.anidbFile.getDefaultName() + " was not found in AniDB.");
                break;
            case AniDBConnectionResponse.MYLIST_ENTRY_EDITED:
            case AniDBConnectionResponse.NO_SUCH_MYLIST_ENTRY:
            default:
                error("Unexpected response (" + response.code + "): " + response.message);
        }
        return MylistAddOutcome.FAILED;
    }

    private static String newEntryParameters(Job job, Mylist mylistEntry) {
        return "fid=" + job.anidbFile.getFileId() + "&state="
                + mylistEntry.state + "&filestate="
                + mylistEntry.filestate + "&viewed="
                + mylistEntry.viewed + "&source="
                + escapeForXml(mylistEntry.source) + "&storage="
                + escapeForXml(mylistEntry.storage) + "&other="
                + escapeForXml(mylistEntry.other) + "&edit=0";
    }

    private static String editParameters(int listEntryId, MylistEdit edit) {
        StringBuilder parameters = new StringBuilder("lid=").append(listEntryId);
        if (edit.state() != null) {
            parameters.append("&state=").append(edit.state());
        }
        if (edit.viewed() != null) {
            parameters.append("&viewed=").append(edit.viewed() ? 1 : 0);
        }
        if (edit.source() != null) {
            parameters.append("&source=").append(escapeForXml(edit.source()));
        }
        if (edit.storage() != null) {
            parameters.append("&storage=").append(escapeForXml(edit.storage()));
        }
        if (edit.other() != null) {
            parameters.append("&other=").append(escapeForXml(edit.other()));
        }
        return parameters.append("&edit=1").toString();
    }

    /** Whether the requested entry is absent after the desktop removal. */
    public boolean removeFromMylist(int listEntryId, String fileName) throws AniDBException {
        return removeMylistEntry(listEntryId, fileName) != MylistRemoveOutcome.FAILED;
    }

    /** The result of a MYLISTDEL request, including an entry removed since the FILE lookup. */
    public enum MylistRemoveOutcome {
        REMOVED,
        ABSENT,
        FAILED
    }

    /** Removes one entry, distinguishing an already absent entry from a refused request. */
    public MylistRemoveOutcome removeMylistEntry(int listEntryId, String fileName) throws AniDBException {
        AniDBConnectionResponse response = send("MYLISTDEL", "lid=" + listEntryId, true);
        switch (response.code) {
            case AniDBConnectionResponse.MYLIST_ENTRY_DELETED:
                return MylistRemoveOutcome.REMOVED;
            case AniDBConnectionResponse.NO_SUCH_MYLIST_ENTRY:
                return MylistRemoveOutcome.ABSENT;
            default:
                error(response.message + " (" + fileName + ")");
        }
        return MylistRemoveOutcome.FAILED;
    }
}
