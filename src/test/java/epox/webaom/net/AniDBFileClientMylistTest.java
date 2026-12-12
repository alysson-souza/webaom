/*
 * WebAOM - Web Anime-O-Matic
 * Copyright (C) 2005-2010 epoximator 2026 Alysson Souza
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

package epox.webaom.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import epox.webaom.AppContext;
import epox.webaom.Job;
import epox.webaom.JobCounter;
import epox.webaom.data.AniDBFile;
import epox.webaom.data.Mylist;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AniDBFileClientMylistTest {

    @TempDir
    Path temporaryDirectory;

    private JobCounter originalJobCounter;

    @BeforeEach
    void setUp() {
        originalJobCounter = AppContext.jobCounter;
        AppContext.jobCounter = new JobCounter();
    }

    @AfterEach
    void tearDown() {
        AppContext.jobCounter = originalJobCounter;
    }

    private static AniDBConnectionSettings settings() {
        return new AniDBConnectionSettings("localhost", 9000, 0, 20, 4000, 3, false);
    }

    private Job jobWithFile() throws Exception {
        File file = Files.createFile(temporaryDirectory.resolve("episode.mkv")).toFile();
        Job job = new Job(file, Job.HASHWAIT);
        AniDBFile anidbFile = new AniDBFile(4242);
        anidbFile.setFileId(4242);
        job.anidbFile = anidbFile;
        return job;
    }

    private static Mylist watchedEntry() {
        return entry(1);
    }

    /** Mirrors the desktop panel's defaults, where the "Watched" checkbox starts unchecked. */
    private static Mylist unwatchedEntry() {
        return entry(0);
    }

    private static Mylist entry(int viewed) {
        Mylist entry = new Mylist();
        entry.state = 1;
        entry.filestate = 0;
        entry.viewed = viewed;
        entry.source = "";
        entry.storage = "";
        entry.other = "";
        return entry;
    }

    private static AniDBConnectionResponse response(String raw) throws Exception {
        return new AniDBConnectionResponse(null, raw);
    }

    @Test
    void createsANewEntryFromTheSuppliedValues() throws Exception {
        AniDBFileClient client = spy(new AniDBFileClient(null, settings()));
        doReturn(response("210 MYLIST ENTRY ADDED\n98765"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=0"), eq(true));

        AniDBFileClient.MylistAddOutcome outcome =
                client.addToMylist(jobWithFile(), watchedEntry(), AniDBFileClient.MylistEdit.none());

        assertEquals(98765, outcome.listEntryId());
        assertEquals(AniDBFileClient.MylistAddOutcome.Result.CREATED, outcome.result());
        verify(client).send(eq("MYLISTADD"), contains("viewed=1"), eq(true));
    }

    @Test
    void keepsAnExistingEntryUntouchedWhenNoFieldIsGiven() throws Exception {
        AniDBFileClient client = spy(new AniDBFileClient(null, settings()));
        doReturn(response("310 FILE ALREADY IN MYLIST\n55555|4242|20|10|30|1700000000|1|0|0|||"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=0"), eq(true));

        AniDBFileClient.MylistAddOutcome outcome =
                client.addToMylist(jobWithFile(), unwatchedEntry(), AniDBFileClient.MylistEdit.none());

        assertEquals(55555, outcome.listEntryId());
        assertEquals(AniDBFileClient.MylistAddOutcome.Result.KEPT, outcome.result());
        assertTrue(outcome.succeeded());
        verify(client, never()).send(eq("MYLISTADD"), contains("edit=1"), eq(true));
    }

    @Test
    void editsOnlyTheGivenFieldsOfAnExistingEntry() throws Exception {
        // AniDB keeps every optional field an edit leaves out, so sending only storage changes storage alone.
        AniDBFileClient client = spy(new AniDBFileClient(null, settings()));
        doReturn(response("310 FILE ALREADY IN MYLIST\n55555|4242|20|10|30|1700000000|1|0|0|||"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=0"), eq(true));
        doReturn(response("311 MYLIST ENTRY EDITED\n"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=1"), eq(true));

        AniDBFileClient.MylistAddOutcome outcome = client.addToMylist(
                jobWithFile(), unwatchedEntry(), new AniDBFileClient.MylistEdit(null, null, null, "NAS", null));

        assertEquals(55555, outcome.listEntryId());
        assertEquals(AniDBFileClient.MylistAddOutcome.Result.EDITED, outcome.result());
        verify(client).send("MYLISTADD", "lid=55555&storage=NAS&edit=1", true);
    }

    @Test
    void editSendsEveryGivenField() throws Exception {
        AniDBFileClient client = spy(new AniDBFileClient(null, settings()));
        doReturn(response("310 FILE ALREADY IN MYLIST\n55555|4242|20|10|30|1700000000|1|0|0|||"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=0"), eq(true));
        doReturn(response("311 MYLIST ENTRY EDITED\n"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=1"), eq(true));

        client.addToMylist(
                jobWithFile(),
                unwatchedEntry(),
                new AniDBFileClient.MylistEdit(2, true, "BluRay", "Shelf", "Lent & back"));

        verify(client)
                .send(
                        "MYLISTADD",
                        "lid=55555&state=2&viewed=1&source=BluRay&storage=Shelf&other=Lent &amp; back&edit=1",
                        true);
    }

    @Test
    void reportsFailureWhenTheEditIsRejected() throws Exception {
        AniDBFileClient client = spy(new AniDBFileClient(null, settings()));
        doReturn(response("310 FILE ALREADY IN MYLIST\n55555|4242|20|10|30|1700000000|1|0|0|||"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=0"), eq(true));
        doReturn(response("411 NO SUCH MYLIST ENTRY\n"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=1"), eq(true));

        AniDBFileClient.MylistAddOutcome outcome = client.addToMylist(
                jobWithFile(), watchedEntry(), new AniDBFileClient.MylistEdit(null, true, null, null, null));

        // The entry id is still known and worth keeping, but the requested change was not applied.
        assertEquals(55555, outcome.listEntryId());
        assertEquals(AniDBFileClient.MylistAddOutcome.Result.EDIT_REJECTED, outcome.result());
    }

    @Test
    void keepsTheLegacyIntegerApiWorkingForTheDesktopPipeline() throws Exception {
        AniDBFileClient client = spy(new AniDBFileClient(null, settings()));
        doReturn(response("210 MYLIST ENTRY ADDED\n4321"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=0"), eq(true));

        assertEquals(4321, client.addFileToMylist(jobWithFile(), watchedEntry()));
    }

    @Test
    void desktopAddNeverRewritesAnEntryThatAlreadyExists() throws Exception {
        // A desktop bulk run supplies the MyList Options panel's current values, where "Watched" is
        // unchecked by default. Editing on 310 would mark already-watched episodes as unwatched and
        // blank their storage, so the desktop path must leave existing entries alone.
        AniDBFileClient client = spy(new AniDBFileClient(null, settings()));
        doReturn(response("310 FILE ALREADY IN MYLIST\n55555|4242|20|10|30|1700000000|1|0|0|||"))
                .when(client)
                .send(eq("MYLISTADD"), contains("edit=0"), eq(true));

        assertEquals(55555, client.addFileToMylist(jobWithFile(), unwatchedEntry()));

        verify(client, never()).send(eq("MYLISTADD"), contains("edit=1"), eq(true));
    }

    @Test
    void removingAnEntryThatAlreadyDisappearedLeavesMylistInTheRequestedState() throws Exception {
        AniDBFileClient client = spy(new AniDBFileClient(null, settings()));
        doReturn(response("411 NO SUCH MYLIST ENTRY\n")).when(client).send("MYLISTDEL", "lid=654", true);

        assertEquals(AniDBFileClient.MylistRemoveOutcome.ABSENT, client.removeMylistEntry(654, "episode.mkv"));
        assertTrue(client.removeFromMylist(654, "episode.mkv"));
    }

    @Test
    void refusesLoginPromptWhenDisabled() {
        AniDBFileClient client = new AniDBFileClient(null, settings());
        client.setLoginPromptEnabled(false);

        AniDBException exception = assertThrows(AniDBException.class, client::login);

        assertTrue(exception.is(AniDBException.CLIENT_USER));
    }
}
