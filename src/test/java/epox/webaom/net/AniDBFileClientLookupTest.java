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

package epox.webaom.net;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

import org.junit.jupiter.api.Test;

class AniDBFileClientLookupTest {

    private static AniDBFileClient clientReplying(String raw) throws Exception {
        AniDBFileClient client =
                spy(new AniDBFileClient(null, new AniDBConnectionSettings("localhost", 9000, 0, 20, 4000, 3, false)));
        doReturn(raw == null ? null : new AniDBConnectionResponse(null, 0, raw))
                .when(client)
                .send(eq("FILE"), anyString(), eq(true));
        return client;
    }

    @Test
    void fileReplyCarriesTheFields() throws Exception {
        AniDBFileClient.FileLookup lookup = clientReplying("220 FILE\n1|2|3").lookupFile(1, "ep.mkv");

        assertArrayEquals(new String[] {"1", "2", "3"}, lookup.fields());
        assertFalse(lookup.noSuchFile());
        assertNull(lookup.error());
    }

    @Test
    void onlyReply320MeansNoSuchFile() throws Exception {
        AniDBFileClient.FileLookup lookup = clientReplying("320 NO SUCH FILE\n").lookupFile(10, "abc", "ep.mkv");

        assertNull(lookup.fields());
        assertTrue(lookup.noSuchFile());
        assertTrue(lookup.error().startsWith("No such file in AniDB"));
    }

    @Test
    void serverErrorIsAFailedLookupWithItsReason() throws Exception {
        AniDBFileClient.FileLookup lookup =
                clientReplying("600 INTERNAL SERVER ERROR\n").lookupFile(1, "ep.mkv");

        assertNull(lookup.fields());
        assertFalse(lookup.noSuchFile());
        assertTrue(lookup.error().contains("Internal server error"));
    }

    @Test
    void unexpectedReplyIsAFailedLookupWithItsReason() throws Exception {
        AniDBFileClient.FileLookup lookup =
                clientReplying("330 NO SUCH ANIME\n").lookupFile(1, "ep.mkv");

        assertFalse(lookup.noSuchFile());
        assertTrue(lookup.error().contains("Unexpected response (330)"));
    }

    @Test
    void missingReplyIsAFailedLookup() throws Exception {
        AniDBFileClient.FileLookup lookup = clientReplying(null).lookupFile(1, "ep.mkv");

        assertFalse(lookup.noSuchFile());
        assertTrue(lookup.error().contains("no reply"));
    }
}
