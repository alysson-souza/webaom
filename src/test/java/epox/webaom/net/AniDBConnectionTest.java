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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import epox.swing.Log;
import java.awt.event.ActionEvent;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AniDBConnectionTest {
    private boolean previousShutdown;

    @BeforeEach
    void setUp() {
        previousShutdown = AniDBConnection.isShutdown();
        AniDBConnection.setShutdown(false);
    }

    @AfterEach
    void tearDown() {
        AniDBConnection.setShutdown(previousShutdown);
    }

    @Test
    void initializesTagStateAndExposesShutdownFlag() {
        TestConnection connection = connection(settings(false));

        assertEquals("t00001", connection.currentTag);
        assertFalse(connection.isLoggedIn());
        assertEquals("Not Initialized.", connection.getLastError());

        AniDBConnection.setShutdown(true);
        assertTrue(AniDBConnection.isShutdown());
    }

    @Test
    void rejectsNullCommandsAsClientBugs() {
        TestConnection connection = connection(settings(false));

        AniDBException operationError = assertThrows(AniDBException.class, () -> connection.send(null, null, true));
        AniDBException rawCommandError = assertThrows(AniDBException.class, () -> connection.send(null, true));

        assertTrue(operationError.is(AniDBException.CLIENT_BUG));
        assertTrue(rawCommandError.is(AniDBException.CLIENT_BUG));
    }

    @Test
    void appendsTagsAndFormatsStringCommandResponses() throws Exception {
        TestConnection connection = connection(settings(false));
        connection.respond(response("220 FILE\npayload"));

        String result = connection.send("FILE size=100", true);

        assertEquals("220 FILE\npayload", result);
        assertEquals("FILE size=100&tag=t00002", connection.commands.getFirst());
        assertTrue(connection.waitFlags.getFirst());
    }

    @Test
    void retriesTimeoutsWithANewTagAndIncreasedPacketDelay() throws Exception {
        AniDBConnectionSettings settings = settings(false);
        TestConnection connection = connection(settings);
        connection.fail(new SocketTimeoutException("first timeout"));
        connection.respond(response("220 FILE\ndata"));

        AniDBConnectionResponse result = connection.send("FILE", "size=100", true);

        assertEquals(220, result.code);
        assertEquals(4100, settings.packetDelay);
        assertEquals(2, connection.commands.size());
        assertNotEquals(connection.tagFromCommand(0), connection.tagFromCommand(1));
        assertTrue(connection.log.lines.getFirst().contains("Operation Failed: TIMEOUT"));
    }

    @Test
    void retriesIoFailuresWithoutChangingPacketDelay() throws Exception {
        AniDBConnectionSettings settings = settings(false);
        TestConnection connection = connection(settings);
        connection.fail(new IOException("socket closed"));
        connection.respond(response("220 FILE\ndata"));

        assertEquals(220, connection.send("FILE", null, true).code);
        assertEquals(4000, settings.packetDelay);
        assertTrue(connection.getLastError().contains("IOEXCEPT: socket closed"));
    }

    @Test
    void exhaustedRetriesAndShutdownReportDistinctFailures() {
        AniDBConnectionSettings oneAttempt = new AniDBConnectionSettings("localhost", 9000, 0, 1, 0, 1, false);
        TestConnection unreachable = connection(oneAttempt);
        unreachable.fail(new SocketTimeoutException("timeout"));

        AniDBException unreachableError =
                assertThrows(AniDBException.class, () -> unreachable.send("FILE", null, true));
        assertTrue(unreachableError.is(AniDBException.ANIDB_UNREACHABLE));

        AniDBConnection.setShutdown(true);
        AniDBException shutdownError = assertThrows(AniDBException.class, () -> unreachable.send("FILE", null, true));
        assertTrue(shutdownError.is(AniDBException.CLIENT_SYSTEM));
        assertEquals("Connection shutdown", shutdownError.getMessage());
    }

    @Test
    void invalidSessionTriggersLoginAndRetriesWithTheNewSession() throws Exception {
        TestConnection connection = connection(settings(false));
        connection.set("user", "password", null);
        connection.respond(response("501 LOGIN FIRST"));
        connection.respond(response("200 abcde LOGIN ACCEPTED"));
        connection.respond(response("220 FILE\ndata"));

        AniDBConnectionResponse result = connection.send("FILE", "size=100", true);

        assertEquals(220, result.code);
        assertEquals("abcde", connection.session);
        assertTrue(connection.isLoggedIn());
        assertTrue(connection.commands.get(1).startsWith("AUTH user=user&pass=password&protover=3"));
        assertTrue(connection.commands.get(2).contains("size=100&s=abcde&tag="));
    }

    @Test
    void aSecondSessionRejectionStopsTheBatchInsteadOfFailingOneFile() throws Exception {
        TestConnection connection = connection(settings(false));
        connection.set("user", "password", null);
        connection.respond(response("506 INVALID SESSION"));
        connection.respond(response("200 abcde LOGIN ACCEPTED"));
        connection.respond(response("501 LOGIN FIRST"));

        AniDBException failure = assertThrows(AniDBException.class, () -> connection.send("FILE", "fid=1", true));

        assertTrue(failure.is(AniDBException.ANIDB_SERVER_ERROR));
        assertFalse(connection.isLoggedIn());
        assertEquals(3, connection.commands.size());
    }

    @Test
    void acceptedLoginStoresOnlyTheFiveCharacterSessionPrefix() throws Exception {
        TestConnection connection = connection(settings(true));
        connection.set("user", "password", null);
        connection.respond(response("200 abcde:4567 LOGIN ACCEPTED"));

        assertTrue(connection.login());

        assertEquals("abcde", connection.session);
        assertTrue(connection.isLoggedIn());
        assertTrue(connection.commands.getFirst().contains("protover=3&client=webaom&clientver=119"));
    }

    @Test
    void logoutSendsNothingOnceAniDBHasBannedTheSession() throws Exception {
        TestConnection connection = loggedInConnection();
        connection.fail(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));
        assertThrows(AniDBException.class, () -> connection.send("MYLISTADD", "fid=1", true));
        int sent = connection.commands.size();

        assertTrue(connection.logout());

        assertEquals(sent, connection.commands.size(), connection.commands.toString());
        assertFalse(connection.isLoggedIn());
    }

    @Test
    void logoutSendsNothingOnceAniDBHasBannedTheSessionInReplyToAKeepAlivePing() throws Exception {
        TestConnection connection = loggedInConnection();
        connection.fail(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));
        assertThrows(AniDBException.class, connection::ping);
        int sent = connection.commands.size();

        assertTrue(connection.logout());

        assertEquals(sent, connection.commands.size(), connection.commands.toString());
    }

    @Test
    void noRequestIsSentOnceEncryptionSetupWasAnsweredWithABan() throws Exception {
        TestConnection connection = connection(settings(false));
        connection.set("user", "password", "api-key");
        connection.fail(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));
        assertThrows(AniDBException.class, connection::encrypt);
        int sent = connection.commands.size();

        AniDBException refused = assertThrows(AniDBException.class, connection::ping);

        assertTrue(refused.is(AniDBException.USER_BANNED), refused.getMessage());
        assertEquals(sent, connection.commands.size(), connection.commands.toString());
    }

    @Test
    void noRequestIsSentOnceAKeepAlivePingWasAnsweredWithABan() throws Exception {
        TestConnection connection = loggedInConnection();
        connection.fail(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));
        assertThrows(AniDBException.class, connection::ping);
        int sent = connection.commands.size();

        AniDBException refused = assertThrows(AniDBException.class, () -> connection.send("FILE", "fid=1", true));

        assertTrue(refused.is(AniDBException.USER_BANNED), refused.getMessage());
        assertTrue(refused.getMessage().contains("flooding"), refused.getMessage());
        assertEquals(sent, connection.commands.size(), connection.commands.toString());
        assertThrows(AniDBException.class, connection::ping);
        assertEquals(sent, connection.commands.size(), connection.commands.toString());
    }

    @Test
    void logoutWaitsForTheRequestInFlightAndSendsNothingWhenItEndsInABan() throws Exception {
        TestConnection connection = loggedInConnection();
        CountDownLatch requestSent = new CountDownLatch(1);
        CountDownLatch releaseReply = new CountDownLatch(1);
        connection.holdNextReply(requestSent, releaseReply);
        connection.fail(new AniDBException(AniDBException.USER_BANNED, "Banned: flooding"));
        connection.respond(response("203 LOGGED OUT"));
        ExecutorService network = Executors.newSingleThreadExecutor();
        ExecutorService shutdown = Executors.newSingleThreadExecutor();
        try {
            Future<AniDBConnectionResponse> request = network.submit(() -> connection.send("MYLISTADD", "fid=1", true));
            assertTrue(requestSent.await(2, TimeUnit.SECONDS));
            int sent = connection.commands.size();

            Future<Boolean> logout = shutdown.submit(connection::logout);
            Thread.sleep(300);
            releaseReply.countDown();

            assertThrows(java.util.concurrent.ExecutionException.class, () -> request.get(2, TimeUnit.SECONDS));
            assertTrue(logout.get(2, TimeUnit.SECONDS));
            assertEquals(sent, connection.commands.size(), connection.commands.toString());
        } finally {
            releaseReply.countDown();
            network.shutdownNow();
            shutdown.shutdownNow();
        }
    }

    @Test
    void logoutSendsNothingOnceAniDBHasStoppedReplying() throws Exception {
        TestConnection connection = loggedInConnection();
        for (int attempt = 0; attempt < 3; attempt++) {
            connection.fail(new SocketTimeoutException("timeout"));
        }
        AniDBException unreachable =
                assertThrows(AniDBException.class, () -> connection.send("MYLISTADD", "fid=1", true));
        assertTrue(unreachable.is(AniDBException.ANIDB_UNREACHABLE));
        int sent = connection.commands.size();

        assertTrue(connection.logout());

        assertEquals(sent, connection.commands.size(), connection.commands.toString());
    }

    @Test
    void logoutIsSentAgainOnceAniDBAnswersAKeepAlivePingAfterAnEarlierSilence() throws Exception {
        TestConnection connection = loggedInConnection();
        for (int attempt = 0; attempt < 3; attempt++) {
            connection.fail(new SocketTimeoutException("timeout"));
        }
        assertThrows(AniDBException.class, () -> connection.send("MYLISTADD", "fid=1", true));
        connection.respond(response("300 PONG"));
        connection.ping();
        connection.respond(response("203 LOGGED OUT"));

        assertTrue(connection.logout());

        assertTrue(connection.commands.getLast().startsWith("LOGOUT"), connection.commands.toString());
    }

    @Test
    void logoutIsSentAgainOnceAniDBRepliesAfterAnEarlierSilence() throws Exception {
        TestConnection connection = loggedInConnection();
        for (int attempt = 0; attempt < 3; attempt++) {
            connection.fail(new SocketTimeoutException("timeout"));
        }
        assertThrows(AniDBException.class, () -> connection.send("MYLISTADD", "fid=1", true));
        connection.respond(response("300 PONG"));
        connection.send("PING", null, true);
        connection.respond(response("203 LOGGED OUT"));

        assertTrue(connection.logout());

        assertTrue(connection.commands.getLast().startsWith("LOGOUT"), connection.commands.toString());
    }

    @Test
    void serverErrorInReplyToLoginIsReportedAsAServerErrorNotAsRejectedCredentials() throws Exception {
        TestConnection connection = connection(settings(false));
        connection.set("user", "password", null);
        connection.setLoginPromptEnabled(false);
        connection.respond(response("600 INTERNAL SERVER ERROR"));

        AniDBException exception = assertThrows(AniDBException.class, connection::login);

        assertTrue(exception.is(AniDBException.ANIDB_SERVER_ERROR), exception.getMessage());
        assertFalse(connection.isLoggedIn());
    }

    @Test
    void rejectedLoginHonorsTheDisabledPromptBoundary() throws Exception {
        TestConnection connection = connection(settings(false));
        connection.set("user", "wrong", null);
        connection.setLoginPromptEnabled(false);
        connection.respond(response("500 LOGIN FAILED"));

        AniDBException exception = assertThrows(AniDBException.class, connection::login);

        assertTrue(exception.is(AniDBException.CLIENT_USER));
        assertEquals("AniDB authentication failed.", exception.getMessage());
        assertEquals("Login Failed", connection.getLastError());
    }

    @Test
    void encryptionSetupHandlesMissingKeysSaltAniDbRejectionsAndAMissingLogin() throws Exception {
        TestConnection noKey = connection(settings(false));
        noKey.set("user", "password", null);
        noKey.respond(response("300 PONG"));
        assertEquals(0, noKey.encrypt());
        assertEquals("PING tag=t00002", noKey.commands.getFirst());

        TestConnection encrypted = connection(settings(false));
        encrypted.set("user", "password", "api-key");
        encrypted.respond(response("209 salt ENCRYPTION ENABLED"));
        assertEquals(0, encrypted.encrypt());
        assertTrue(encrypted.commands.getFirst().startsWith("ENCRYPT user=user&type=1&tag="));

        TestConnection undefined = connection(settings(false));
        undefined.set("user", "password", "api-key");
        undefined.respond(response("309 API PASSWORD NOT DEFINED"));
        AniDBException undefinedError = assertThrows(AniDBException.class, undefined::encrypt);
        assertTrue(undefinedError.is(AniDBException.ENCRYPTION));

        TestConnection unknownUser = connection(settings(false));
        unknownUser.set("user", "password", "api-key");
        unknownUser.respond(response("394 NO SUCH USER"));
        assertEquals(
                "No such user. Check username.",
                assertThrows(AniDBException.class, unknownUser::encrypt).getMessage());

        TestConnection unset = connection(settings(false));
        AniDBException unsetError = assertThrows(AniDBException.class, unset::encrypt);
        assertTrue(unsetError.is(AniDBException.CLIENT_USER));
        assertEquals("No AniDB login is set.", unsetError.getMessage());
        assertTrue(unset.commands.isEmpty());
    }

    @Test
    void normalAndShutdownLogoutPathsClearAuthentication() throws Exception {
        TestConnection normal = loggedInConnection();
        normal.respond(response("203 LOGGED OUT"));

        assertTrue(normal.logout());
        assertFalse(normal.isLoggedIn());
        assertTrue(normal.commands.getLast().startsWith("LOGOUT s=abcde&tag="));

        TestConnection shutdown = loggedInConnection();
        AniDBConnection.setShutdown(true);
        assertTrue(shutdown.logout());
        assertFalse(shutdown.isLoggedIn());
        assertEquals("LOGOUT s=abcde", shutdown.commands.getLast());
        assertFalse(shutdown.waitFlags.getLast());
    }

    @Test
    void keepAliveActionOnlyPingsWhenNatIsEnabled() throws Exception {
        TestConnection disabled = connection(settings(false));
        disabled.setKeepAliveExecutor(Runnable::run);
        disabled.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "timer"));
        assertTrue(disabled.commands.isEmpty());

        TestConnection enabled = connection(settings(true));
        enabled.setKeepAliveExecutor(Runnable::run);
        enabled.respond(response("300 PONG"));
        enabled.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "timer"));
        assertTrue(enabled.commands.getFirst().startsWith("PING"));

        TestConnection timeout = connection(settings(true));
        timeout.setKeepAliveExecutor(Runnable::run);
        timeout.fail(new SocketTimeoutException("timeout"));
        timeout.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "timer"));
        timeout.disconnect();
        assertEquals(1, timeout.commands.size());
    }

    @Test
    void detectedNatPingsAfterThreeIdleMinutesAndWaitsThatLongAfterEachRequest() throws Exception {
        TestConnection connection = connection(settings(true));
        connection.setKeepAliveExecutor(Runnable::run);
        connection.setClock(() -> Duration.ofMinutes(4).toMillis());
        connection.set("user", "password", null);
        connection.respond(response("200 abcde 192.0.2.1:4567 LOGIN ACCEPTED"));
        assertTrue(connection.login());
        connection.respond(response("300 PONG"));

        connection.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "timer"));

        assertEquals(Duration.ofMinutes(3).toMillis(), connection.keepAliveDelayMillis());
        assertTrue(connection.commands.getLast().startsWith("PING"), connection.commands.toString());
        connection.disconnect();
    }

    @Test
    void withoutDetectedNatTheKeepAliveWaitsThirtyIdleMinutes() throws Exception {
        TestConnection connection = connection(settings(true));
        connection.setKeepAliveExecutor(Runnable::run);
        connection.setClock(() -> Duration.ofMinutes(4).toMillis());

        connection.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "timer"));

        assertEquals(Duration.ofMinutes(30).toMillis(), connection.keepAliveDelayMillis());
        assertTrue(connection.commands.isEmpty());
    }

    @Test
    void keepAlivePingWaitsForTheRequestInFlightInsteadOfInterleavingWithIt() throws Exception {
        TestConnection connection = connection(settings(true));
        CountDownLatch requestSent = new CountDownLatch(1);
        CountDownLatch releaseReply = new CountDownLatch(1);
        connection.holdNextReply(requestSent, releaseReply);
        connection.respond(response("220 FILE\ndata"));
        connection.respond(response("300 PONG"));
        ExecutorService network = Executors.newSingleThreadExecutor();
        ExecutorService keepAlive = Executors.newSingleThreadExecutor();
        connection.setKeepAliveExecutor(keepAlive);
        try {
            Future<AniDBConnectionResponse> request = network.submit(() -> connection.send("FILE", "size=1", true));
            assertTrue(requestSent.await(2, TimeUnit.SECONDS));

            connection.actionPerformed(new ActionEvent(this, ActionEvent.ACTION_PERFORMED, "timer"));
            Thread.sleep(300);
            assertEquals(1, connection.commands.size(), "the ping must not be sent while a reply is awaited");

            releaseReply.countDown();
            assertEquals(220, request.get(2, TimeUnit.SECONDS).code);
            keepAlive.shutdown();
            assertTrue(keepAlive.awaitTermination(2, TimeUnit.SECONDS));
            assertEquals(2, connection.commands.size());
            assertTrue(connection.commands.get(1).startsWith("PING tag="));
        } finally {
            releaseReply.countDown();
            network.shutdownNow();
            keepAlive.shutdownNow();
            connection.disconnect();
        }
    }

    @Test
    void connectAndDisconnectUseOnlyTheConfiguredLocalSocket() {
        AniDBConnection connection = new AniDBConnection(null, socketSettings(0, 9));

        assertTrue(connection.connect());
        connection.disconnect();
        assertFalse(connection.isLoggedIn());
    }

    @Test
    void connectReportsAnOccupiedLocalPort() throws Exception {
        try (DatagramSocket occupied = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            AniDBConnection connection = new AniDBConnection(null, socketSettings(occupied.getLocalPort(), 9));

            assertFalse(connection.connect());
            assertTrue(connection.getLastError().startsWith("SocketException:"));
            connection.disconnect();
        }
    }

    @Test
    void loopbackTransportDecodesCompressedUtf8AndSkipsEmptyWrongAndMissingTagReplies() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout((int) Duration.ofSeconds(2).toMillis());
            DebugConnection connection = new DebugConnection(socketSettings(0, server.getLocalPort()));
            assertTrue(connection.connect());
            ExecutorService executor = Executors.newSingleThreadExecutor();
            Future<?> serverTask = executor.submit(() -> serveEmptyWrongAndMissingTagsThenCompressedUtf8(server));
            try {
                AniDBConnectionResponse result = connection.send("FILE", "user=u&pass=secret&enc=utf8", true);

                assertEquals(220, result.code);
                assertEquals("café", result.data);
                assertTrue(connection.debugMessages.stream().anyMatch(message -> message.contains("pass=xxxxx")));
                assertTrue(connection.debugMessages.stream().noneMatch(message -> message.contains("pass=secret")));
                serverTask.get(3, TimeUnit.SECONDS);
            } finally {
                connection.disconnect();
                server.close();
                executor.shutdownNow();
                assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void interruptStopsTheWaitForAReplyPromptlyWithoutRetrying() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout((int) Duration.ofSeconds(5).toMillis());
            AniDBConnection connection = new AniDBConnection(
                    null, new AniDBConnectionSettings("127.0.0.1", server.getLocalPort(), 0, 20, 0, 3, false));
            assertTrue(connection.connect());
            AtomicReference<Exception> failure = new AtomicReference<>();
            AtomicBoolean stillInterrupted = new AtomicBoolean();
            Thread worker = new Thread(() -> {
                try {
                    connection.send("FILE", "size=1", true);
                } catch (Exception exception) {
                    failure.set(exception);
                }
                stillInterrupted.set(Thread.currentThread().isInterrupted());
            });
            try {
                worker.start();
                server.receive(new DatagramPacket(new byte[4096], 4096));

                worker.interrupt();
                worker.join(Duration.ofSeconds(2).toMillis());

                assertFalse(worker.isAlive());
                AniDBException exception = assertInstanceOf(AniDBException.class, failure.get());
                assertTrue(exception.is(AniDBException.CLIENT_SYSTEM));
                assertTrue(stillInterrupted.get());
                server.setSoTimeout(300);
                assertThrows(
                        SocketTimeoutException.class,
                        () -> server.receive(new DatagramPacket(new byte[4096], 4096)),
                        "an interrupted request must not be sent again");
            } finally {
                connection.disconnect();
                worker.join(Duration.ofSeconds(25).toMillis());
            }
        }
    }

    @Test
    void waitsUntilTheSessionLockAllowsARequestAndRecordsWhenTheNextMayGo() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout((int) Duration.ofSeconds(5).toMillis());
            AniDBConnection connection = new AniDBConnection(null, socketSettings(0, server.getLocalPort()));
            long permitted = System.currentTimeMillis() + 700;
            RecordingPacing pacing = new RecordingPacing(permitted);
            connection.setRequestPacing(pacing);
            assertTrue(connection.connect());
            ExecutorService executor = Executors.newSingleThreadExecutor();
            Future<Long> received = executor.submit(() -> replyOnce(server));
            try {
                assertEquals(220, connection.send("FILE", "size=1", true).code);

                assertTrue(received.get(5, TimeUnit.SECONDS) >= permitted);
                assertTrue(pacing.recorded >= permitted + 4_000);
            } finally {
                connection.disconnect();
                executor.shutdownNow();
            }
        }
    }

    @Test
    void detectedNatPingsAfterTheShortIntervalEvenWhenNoRequestFollowsTheLogin() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout((int) Duration.ofSeconds(5).toMillis());
            AniDBConnection connection = new AniDBConnection(
                    null, new AniDBConnectionSettings("127.0.0.1", server.getLocalPort(), 0, 2, 0, 1, true));
            // Scaled down: 300 ms stands for the 3 NAT minutes, 30 seconds for the usual 30 minutes.
            connection.setKeepAliveIntervals((int) Duration.ofSeconds(30).toMillis(), 300);
            CountDownLatch keepAliveCheck = new CountDownLatch(1);
            connection.setKeepAliveExecutor(ping -> keepAliveCheck.countDown());
            connection.set("user", "password", null);
            assertTrue(connection.connect());
            ExecutorService executor = Executors.newSingleThreadExecutor();
            Future<Long> received = executor.submit(() -> replyOnce(server, "200 abcde 192.0.2.1:4567 LOGIN ACCEPTED"));
            try {
                assertTrue(connection.login());
                received.get(5, TimeUnit.SECONDS);

                assertTrue(
                        keepAliveCheck.await(5, TimeUnit.SECONDS),
                        "the timer started by the AUTH reply must use the NAT interval");
            } finally {
                connection.disconnect();
                executor.shutdownNow();
            }
        }
    }

    @Test
    void firstReplyThatTheApiKeyCannotDecryptPointsAtTheApiKey() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout((int) Duration.ofSeconds(5).toMillis());
            AniDBConnection connection = new AniDBConnection(null, socketSettings(0, server.getLocalPort()));
            connection.set("user", "password", "old-api-key");
            assertTrue(connection.connect());
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<Long> salt = executor.submit(() -> replyOnce(server, "209 salt ENCRYPTION ENABLED"));
                assertTrue(connection.encrypt() >= 0);
                salt.get(5, TimeUnit.SECONDS);
                // AniDB encrypts with the key it holds; any reply the old key cannot decrypt fails the same way.
                Future<Long> pong = executor.submit(() -> replyOnce(server, "300 PONG"));

                AniDBException exception = assertThrows(AniDBException.class, connection::ping);
                pong.get(5, TimeUnit.SECONDS);

                assertTrue(exception.is(AniDBException.API_KEY_MISMATCH));
                assertTrue(exception.getMessage().contains("API key"), exception.getMessage());
            } finally {
                connection.disconnect();
                executor.shutdownNow();
            }
        }
    }

    @Test
    void replyThatCannotBeDecryptedAfterTheApiKeyWorkedIsNotBlamedOnTheKey() throws Exception {
        try (DatagramSocket server = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout((int) Duration.ofSeconds(5).toMillis());
            AniDBConnection connection = new AniDBConnection(null, socketSettings(0, server.getLocalPort()));
            connection.set("user", "password", "api-key");
            assertTrue(connection.connect());
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<Long> salt = executor.submit(() -> replyOnce(server, "209 salt ENCRYPTION ENABLED"));
                assertTrue(connection.encrypt() >= 0);
                salt.get(5, TimeUnit.SECONDS);
                Future<Long> encryptedPong = executor.submit(() -> replyOnce(server, "300 PONG", "api-key", "salt"));
                connection.ping();
                encryptedPong.get(5, TimeUnit.SECONDS);
                // A reply damaged on the way, after the key has been shown to work.
                Future<Long> damaged = executor.submit(() -> replyOnce(server, "300 PONG"));

                AniDBException exception = assertThrows(AniDBException.class, connection::ping);
                damaged.get(5, TimeUnit.SECONDS);

                assertTrue(exception.is(AniDBException.ENCRYPTION));
                assertFalse(exception.getMessage().contains("API key"), exception.getMessage());
            } finally {
                connection.disconnect();
                executor.shutdownNow();
            }
        }
    }

    /** Replies as AniDB does once encryption is on: AES with the MD5 of the API key and the salt, both ways. */
    private static long replyOnce(DatagramSocket server, String reply, String apiKey, String salt) throws Exception {
        java.security.MessageDigest digest = java.security.MessageDigest.getInstance("MD5");
        digest.update(apiKey.getBytes(StandardCharsets.UTF_8));
        digest.update(salt.getBytes(StandardCharsets.UTF_8));
        javax.crypto.spec.SecretKeySpec key = new javax.crypto.spec.SecretKeySpec(digest.digest(), "AES");
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding");
        byte[] requestBuffer = new byte[4096];
        DatagramPacket request = new DatagramPacket(requestBuffer, requestBuffer.length);
        server.receive(request);
        long receivedAt = System.currentTimeMillis();
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, key);
        String command =
                new String(cipher.doFinal(request.getData(), 0, request.getLength()), StandardCharsets.US_ASCII);
        int tagIndex = command.indexOf("tag=");
        String tag = command.substring(tagIndex + 4, tagIndex + 10);
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, key);
        send(server, request, cipher.doFinal((tag + " " + reply).getBytes(StandardCharsets.UTF_8)));
        return receivedAt;
    }

    private static long replyOnce(DatagramSocket server) throws IOException {
        return replyOnce(server, "220 FILE\nok\n");
    }

    private static long replyOnce(DatagramSocket server, String reply) throws IOException {
        byte[] requestBuffer = new byte[4096];
        DatagramPacket request = new DatagramPacket(requestBuffer, requestBuffer.length);
        server.receive(request);
        long receivedAt = System.currentTimeMillis();
        String command = new String(request.getData(), 0, request.getLength(), StandardCharsets.US_ASCII);
        int tagIndex = command.indexOf("tag=");
        String tag = command.substring(tagIndex + 4, tagIndex + 10);
        send(server, request, (tag + " " + reply).getBytes(StandardCharsets.UTF_8));
        return receivedAt;
    }

    private static final class RecordingPacing implements AniDBRequestPacing {
        private final long permitted;
        private volatile long recorded;

        RecordingPacing(long permitted) {
            this.permitted = permitted;
        }

        @Override
        public long nextPermittedSendMillis() {
            return permitted;
        }

        @Override
        public void recordSend(long nextPermittedSendMillis) {
            recorded = nextPermittedSendMillis;
        }
    }

    private TestConnection loggedInConnection() throws Exception {
        TestConnection connection = connection(settings(false));
        connection.set("user", "password", null);
        connection.respond(response("200 abcde LOGIN ACCEPTED"));
        assertTrue(connection.login());
        return connection;
    }

    private static TestConnection connection(AniDBConnectionSettings settings) {
        return new TestConnection(new RecordingLog(), settings);
    }

    private static AniDBConnectionSettings settings(boolean natEnabled) {
        return new AniDBConnectionSettings("localhost", 9000, 0, 1, 4000, 3, natEnabled);
    }

    private static AniDBConnectionSettings socketSettings(int localPort, int remotePort) {
        return new AniDBConnectionSettings("127.0.0.1", remotePort, localPort, 2, 0, 1, false);
    }

    private static AniDBConnectionResponse response(String raw) throws Exception {
        return new AniDBConnectionResponse(null, raw);
    }

    private static void serveEmptyWrongAndMissingTagsThenCompressedUtf8(DatagramSocket server) {
        try {
            byte[] requestBuffer = new byte[4096];
            DatagramPacket request = new DatagramPacket(requestBuffer, requestBuffer.length);
            server.receive(request);
            String command = new String(request.getData(), 0, request.getLength(), StandardCharsets.US_ASCII);
            int tagIndex = command.indexOf("tag=");
            String tag = command.substring(tagIndex + 4, tagIndex + 10);

            send(server, request, new byte[0]);
            send(server, request, "t99999 220 FILE\nignored\n".getBytes(StandardCharsets.UTF_8));
            send(server, request, "220 FILE\nuntagged\n".getBytes(StandardCharsets.UTF_8));
            send(server, request, compress(tag + " 220 FILE\ncafé\n"));
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        }
    }

    private static byte[] compress(String response) {
        byte[] input = response.getBytes(StandardCharsets.UTF_8);
        Deflater compressor = new Deflater();
        try {
            compressor.setInput(input);
            compressor.finish();
            byte[] compressed = new byte[1024];
            int compressedLength = compressor.deflate(compressed);
            byte[] packet = new byte[compressedLength + 2];
            System.arraycopy(compressed, 0, packet, 2, compressedLength);
            return packet;
        } finally {
            compressor.end();
        }
    }

    private static void send(DatagramSocket server, DatagramPacket request, byte[] data) throws IOException {
        server.send(new DatagramPacket(data, data.length, request.getAddress(), request.getPort()));
    }

    private record Failure(Exception exception) {}

    private static final class TestConnection extends AniDBConnection {
        private final RecordingLog log;
        private final Deque<Object> results = new ArrayDeque<>();
        private final List<String> commands = Collections.synchronizedList(new ArrayList<>());
        private final List<Boolean> waitFlags = Collections.synchronizedList(new ArrayList<>());
        private CountDownLatch heldRequestSent;
        private CountDownLatch heldReplyRelease;

        TestConnection(RecordingLog log, AniDBConnectionSettings settings) {
            super(log, settings);
            this.log = log;
        }

        void respond(AniDBConnectionResponse response) {
            results.addLast(response);
        }

        void fail(Exception exception) {
            results.addLast(new Failure(exception));
        }

        /** Makes the next request wait for its reply until {@code release} opens, signalling {@code sent} once sent. */
        void holdNextReply(CountDownLatch sent, CountDownLatch release) {
            heldRequestSent = sent;
            heldReplyRelease = release;
        }

        String tagFromCommand(int index) {
            String command = commands.get(index);
            return command.substring(command.indexOf("tag=") + 4);
        }

        @Override
        AniDBConnectionResponse sendRaw(String command, boolean wait) throws IOException, AniDBException {
            commands.add(command);
            waitFlags.add(wait);
            CountDownLatch release = heldReplyRelease;
            if (release != null) {
                heldReplyRelease = null;
                heldRequestSent.countDown();
                try {
                    release.await();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new AniDBException(AniDBException.CLIENT_SYSTEM, ex.getMessage());
                }
            }
            if (results.isEmpty()) {
                return null;
            }
            Object result = results.removeFirst();
            if (result instanceof Failure failure) {
                if (failure.exception() instanceof IOException ioException) {
                    throw ioException;
                }
                if (failure.exception() instanceof AniDBException aniDBException) {
                    throw aniDBException;
                }
                throw new AssertionError(failure.exception());
            }
            return (AniDBConnectionResponse) result;
        }
    }

    private static final class DebugConnection extends AniDBConnection {
        private final List<String> debugMessages = new ArrayList<>();

        DebugConnection(AniDBConnectionSettings settings) {
            super(null, settings);
        }

        @Override
        protected void debug(String message) {
            debugMessages.add(message);
        }
    }

    private static final class RecordingLog implements Log {
        private final List<String> lines = new ArrayList<>();

        @Override
        public void println(Object message) {
            lines.add(String.valueOf(message));
        }

        @Override
        public void status0(String message) {}

        @Override
        public void status1(String message) {
            lines.add(message);
        }
    }
}
