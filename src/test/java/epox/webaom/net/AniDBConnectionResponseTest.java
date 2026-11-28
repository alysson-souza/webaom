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
 */

package epox.webaom.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.SocketTimeoutException;
import org.junit.jupiter.api.Test;

class AniDBConnectionResponseTest {
    @Test
    void parsesTaggedResponseAndDecodesNumericHtmlData() throws Exception {
        AniDBConnectionResponse response = new AniDBConnectionResponse("t00001", "t00001 220 FILE\nTitle &#65;");

        assertEquals("t00001", response.tag);
        assertEquals(220, response.code);
        assertEquals("FILE", response.message);
        assertEquals("Title A", response.data);
        assertEquals("220 FILE [Title A]", response.toString());
    }

    @Test
    void parsesATagThatHasOutgrownItsPadding() throws Exception {
        AniDBConnectionResponse response = new AniDBConnectionResponse("t100000", "t100000 220 FILE\ndata");

        assertEquals("t100000", response.tag);
        assertEquals(220, response.code);
        assertEquals("data", response.data);
    }

    @Test
    void mismatchedOrMissingTagIsRejectedExceptOnErrorsThatCanAnswerAnyCommand() throws Exception {
        assertThrows(TagMismatchException.class, () -> new AniDBConnectionResponse("t00001", "t00002 220 FILE"));
        assertThrows(TagMismatchException.class, () -> new AniDBConnectionResponse("t00001", "220 FILE"));
        assertThrows(TagMismatchException.class, () -> new AniDBConnectionResponse("t00001", "300 PONG"));

        AniDBConnectionResponse unknownCommand = new AniDBConnectionResponse("t00001", "598 UNKNOWN COMMAND");
        assertNull(unknownCommand.tag);
        assertEquals(598, unknownCommand.code);
        AniDBException banned =
                assertThrows(AniDBException.class, () -> new AniDBConnectionResponse("t00001", "555 BANNED\nflood"));
        assertTrue(banned.is(AniDBException.USER_BANNED));
        assertEquals(600, new AniDBConnectionResponse("t00001", "600 INTERNAL SERVER ERROR").code);
    }

    @Test
    void loginAndEncryptionRepliesSplitTheirLeadingDataFromTheMessage() throws Exception {
        AniDBConnectionResponse login = new AniDBConnectionResponse(null, "200 SESSION LOGIN ACCEPTED");
        assertEquals("SESSION", login.data);
        assertEquals("LOGIN ACCEPTED", login.message);

        AniDBConnectionResponse newerLogin = new AniDBConnectionResponse(null, "201 NEWSID LOGIN ACCEPTED");
        assertEquals("NEWSID", newerLogin.data);
        assertEquals("LOGIN ACCEPTED", newerLogin.message);

        AniDBConnectionResponse encryption = new AniDBConnectionResponse(null, "209 SALT ENCRYPTION ENABLED");
        assertEquals("SALT", encryption.data);
        assertEquals("ENCRYPTION ENABLED", encryption.message);
    }

    @Test
    void ordinarySingleLineAndMultilineRepliesKeepTheirLegacyShape() throws Exception {
        AniDBConnectionResponse singleLine = new AniDBConnectionResponse(null, "203 LOGGED OUT");
        assertEquals("LOGGED OUT", singleLine.message);
        assertNull(singleLine.data);
        assertEquals("203 LOGGED OUT [null]", singleLine.toString());

        AniDBConnectionResponse multiline = new AniDBConnectionResponse(null, "210 ADDED\n1234");
        assertEquals("ADDED", multiline.message);
        assertEquals("1234", multiline.data);
    }

    @Test
    void malformedTruncatedAndServerFailureRepliesMapToAniDBExceptions() {
        for (String malformedReply : new String[] {"abc response", "", "2", "220", "200 LOGIN"}) {
            AniDBException malformed =
                    assertThrows(AniDBException.class, () -> new AniDBConnectionResponse(null, malformedReply));
            assertTrue(malformed.is(AniDBException.ANIDB_SERVER_ERROR), malformedReply);
            assertEquals("Unexpected response", malformed.getMessage());
        }
        assertExceptionCode("504 BANNED", AniDBException.CLIENT_BANNED);

        AniDBException serverFailure =
                assertThrows(AniDBException.class, () -> new AniDBConnectionResponse(null, "601 OUT OF SERVICE"));
        assertTrue(serverFailure.is(AniDBException.ANIDB_SERVER_ERROR));
        assertEquals("601 OUT OF SERVICE", serverFailure.getMessage());

        assertThrows(SocketTimeoutException.class, () -> new AniDBConnectionResponse(null, "602 SERVER BUSY"));
    }

    @Test
    void protocolErrorCodesMapToTheirEstablishedClientCategories() {
        AniDBException banned =
                assertThrows(AniDBException.class, () -> new AniDBConnectionResponse(null, "555 BANNED\nreason"));
        // A ban must not share a category with access denied: the CLI exits 5 for one and 4 for the other.
        assertTrue(banned.is(AniDBException.USER_BANNED));
        assertFalse(banned.is(AniDBException.CLIENT_USER));
        assertEquals("Banned: reason", banned.getMessage());

        AniDBException unknownBanReason =
                assertThrows(AniDBException.class, () -> new AniDBConnectionResponse(null, "555 BANNED"));
        assertEquals("Banned: Unknown", unknownBanReason.getMessage());

        assertExceptionCode("502 ACCESS DENIED", AniDBException.CLIENT_USER);
        assertExceptionCode("503 CLIENT VERSION OUTDATED", AniDBException.CLIENT_OUTDATED);
        assertExceptionCode("504 CLIENT BANNED", AniDBException.CLIENT_BANNED);
        assertExceptionCode("505 ILLEGAL INPUT", AniDBException.ILLEGAL_INPUT);
    }

    @Test
    void exceptionDefaultsAndConnectionSettingsExposeTheirConfiguredValues() {
        assertEquals(
                "This version of WebAOM is no longer supported! Check WIKI.",
                AniDBException.defaultMsg(AniDBException.CLIENT_BANNED));
        assertEquals(
                "A new version of WebAOM is out. Check WIKI!",
                AniDBException.defaultMsg(AniDBException.CLIENT_OUTDATED));
        assertEquals(
                "AniDB is out of service! Try again next year.",
                AniDBException.defaultMsg(AniDBException.ANIDB_OUT_OF_SERVICE));
        assertEquals("Internal Server Error @ AniDB!", AniDBException.defaultMsg(AniDBException.ANIDB_SERVER_ERROR));
        assertEquals(
                "Decryption failed. The connection timed out (most likely).",
                AniDBException.defaultMsg(AniDBException.ENCRYPTION));
        assertEquals("Unknown Error.", AniDBException.defaultMsg(AniDBException.CLIENT_SYSTEM));

        AniDBConnectionSettings settings = new AniDBConnectionSettings("host", 9000, 1234, 20, 4000, 3, true);
        assertEquals("host", settings.host);
        assertEquals(9000, settings.remotePort);
        assertEquals(1234, settings.localPort);
        assertEquals(20_000, settings.timeoutMillis);
        assertEquals(4000, settings.packetDelay);
        assertEquals(3, settings.maxTimeouts);
        assertTrue(settings.natEnabled);
        settings.packetDelay = 4500;
        assertEquals(4500, settings.packetDelay);
    }

    @Test
    void requestsAreAtLeastFourSecondsApartAndLongerDelaysAreKept() {
        assertEquals(4000, new AniDBConnectionSettings("host", 9000, 0, 20, 1000, 3, false).packetDelay);
        assertEquals(4000, new AniDBConnectionSettings("host", 9000, 0, 20, 0, 3, false).packetDelay);
        assertEquals(6000, new AniDBConnectionSettings("host", 9000, 0, 20, 6000, 3, false).packetDelay);
    }

    private static void assertExceptionCode(String rawResponse, int expectedCode) {
        AniDBException exception =
                assertThrows(AniDBException.class, () -> new AniDBConnectionResponse(null, rawResponse));
        assertTrue(exception.is(expectedCode));
    }
}
