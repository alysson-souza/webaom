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

import epox.swing.Log;
import epox.util.UserPass;
import epox.webaom.AppContext;
import epox.webaom.HyperlinkBuilder;
import epox.webaom.ui.JDialogLogin;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.security.MessageDigest;
import java.util.concurrent.Executor;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import javax.swing.Timer;

public class AniDBConnection implements ActionListener {
    private static final Logger LOGGER = Logger.getLogger(AniDBConnection.class.getName());
    public static final String DEFAULT_HOST = "api.anidb.net";
    public static final int DEFAULT_REMOTE_PORT = 9000;
    public static final int DEFAULT_LOCAL_PORT = 45678;
    private static final int TAG_LENGTH = 5;
    private static final int KEEP_ALIVE_INTERVAL = 3 * 1000 * 60 * 10; // 30 min
    /** Behind NAT the router forgets the port mapping after a few idle minutes, so pings go out more often. */
    private static final int NAT_KEEP_ALIVE_INTERVAL = 3 * 1000 * 60; // 3 min
    /** How long one blocking receive lasts before checking for an interrupt again. */
    private static final int RECEIVE_SLICE_MILLIS = 200;

    private static boolean shutdown = false;
    private static int remainingLoginAttempts = 2;
    private final Timer keepAliveTimer;
    private final AniDBConnectionSettings settings;
    private final Log log;
    private boolean authenticated = false;
    /** AniDB banned this session or this client: any further packet may extend the ban. */
    private volatile boolean bannedByAniDB = false;
    /** The {@link AniDBException} code and message of that ban, which every later request fails with. */
    private volatile int banCode;

    private volatile String banMessage;
    /** The last request ran out of retries without a reply, and nothing has been heard from AniDB since. */
    private volatile boolean aniDBSilent = false;

    private boolean loginPromptEnabled = true;
    protected String session = null;
    protected String currentTag = null;
    private int tagCounter = 0;
    private boolean connected = false;
    private UserPass userPass = null;
    private long timeUsed = 0;
    private long timestamp = 0;
    private int remainingAuthAttempts = 3;
    private String lastError = "Not Initialized.";
    private SecretKeySpec encryptionKey = null;
    /** No reply has been decrypted since {@link #encrypt()} set {@link #encryptionKey}. */
    private boolean firstEncryptedReply = false;

    private Cipher cipher;
    private DatagramSocket socket;
    private InetAddress serverAddress;
    private String encoding = "ascii";
    private AniDBRequestPacing requestPacing;
    private Executor keepAliveExecutor = AniDBConnection::startKeepAliveThread;
    private LongSupplier clock = System::currentTimeMillis;
    private int keepAliveInterval = KEEP_ALIVE_INTERVAL;
    private int usualKeepAliveInterval = KEEP_ALIVE_INTERVAL;
    private int natKeepAliveInterval = NAT_KEEP_ALIVE_INTERVAL;

    public AniDBConnection(Log log, AniDBConnectionSettings settings) {
        this.log = log;
        this.settings = settings;
        generateTag();
        keepAliveTimer = new Timer(KEEP_ALIVE_INTERVAL, this);
    }

    private static void startKeepAliveThread(Runnable ping) {
        Thread thread = new Thread(ping, "AniDB keep-alive");
        thread.setDaemon(true);
        thread.start();
    }

    private void generateTag() {
        tagCounter++;
        StringBuilder sb = new StringBuilder(String.valueOf(tagCounter));
        while (sb.length() < TAG_LENGTH) {
            sb.insert(0, '0');
        }
        sb.insert(0, 't');
        currentTag = sb.toString();
    }

    /**
     * Runs on the Swing timer thread, so the ping is handed to {@link #keepAliveExecutor}: it waits there for any
     * request in flight to finish, rather than blocking the user interface while it does.
     */
    @Override
    public void actionPerformed(ActionEvent event) {
        if (!settings.natEnabled) {
            return;
        }
        keepAliveExecutor.execute(this::keepAlive);
    }

    /** Replaces where keep-alive pings run, for tests that need to control it. */
    void setKeepAliveExecutor(Executor executor) {
        keepAliveExecutor = executor;
    }

    /** Replaces the clock the keep-alive measures idle time with, for tests. */
    void setClock(LongSupplier clock) {
        this.clock = clock;
    }

    /** Returns how long the keep-alive waits after a request before it checks whether to ping. */
    int keepAliveDelayMillis() {
        return keepAliveTimer.getInitialDelay();
    }

    /** Shortens the usual and the NAT keep-alive intervals, for tests that watch the timer fire. */
    void setKeepAliveIntervals(int usualMillis, int natMillis) {
        usualKeepAliveInterval = usualMillis;
        natKeepAliveInterval = natMillis;
        setKeepAliveInterval(usualMillis);
    }

    /**
     * Sets the idle time after which a keep-alive ping goes out. Both timer delays are set, because each request
     * restarts the timer, which then waits its initial delay. A timer already waiting, as it is once the AUTH reply
     * that detects NAT has arrived, starts its wait again with the new delay.
     */
    private void setKeepAliveInterval(int intervalMillis) {
        keepAliveInterval = intervalMillis;
        keepAliveTimer.setInitialDelay(intervalMillis);
        keepAliveTimer.setDelay(intervalMillis);
        if (keepAliveTimer.isRunning()) {
            keepAliveTimer.restart();
        }
    }

    private synchronized void keepAlive() {
        try {
            long now = clock.getAsLong();
            if ((now - timestamp) >= keepAliveInterval) {
                ping();
            }
        } catch (SocketTimeoutException ex) {
            debug("! No response from server.");
            keepAliveTimer.start();
        } catch (Exception ex) {
            ex.printStackTrace();
        }
    }

    // PASSW
    public void set(String username, String password, String apiKey) {
        userPass = new UserPass(username, password, apiKey);
    }

    /**
     * Shares this connection's request pacing with other senders, such as another process that held the AniDB
     * session lock before: requests wait for the time it allows, and each send records when the next may go out.
     */
    public void setRequestPacing(AniDBRequestPacing pacing) {
        requestPacing = pacing;
    }

    /** Controls whether authentication failures may open the Swing login dialog. */
    public void setLoginPromptEnabled(boolean enabled) {
        loginPromptEnabled = enabled;
    }

    private static void decrementLoginAttempts() {
        remainingLoginAttempts--;
    }

    public static void setShutdown(boolean value) {
        shutdown = value;
    }

    public static boolean isShutdown() {
        return shutdown;
    }

    // DEBUG
    protected void error(String message) {
        debug(message);
        lastError = message;
        if (log == null) {
            return;
        }
        log.println(HyperlinkBuilder.formatAsError(message));
        log.status1(message);
    }

    protected void debug(String message) {
        LOGGER.fine(message);
    }

    public String getLastError() {
        return lastError;
    }

    // BASIC COMMANDS
    public boolean isLoggedIn() {
        return authenticated;
    }

    public synchronized int ping() throws IOException, AniDBException {
        refuseAfterBan();
        generateTag();
        try {
            sendRaw("PING tag=" + currentTag, true);
        } catch (AniDBException ex) {
            noteBan(ex);
            throw ex;
        }
        aniDBSilent = false;
        return (int) timeUsed;
    }

    /** Remembers a ban, after which no further packet is sent on this session. */
    private void noteBan(AniDBException ex) {
        if (ex.is(AniDBException.USER_BANNED) || ex.is(AniDBException.CLIENT_BANNED)) {
            banCode = ex.is(AniDBException.USER_BANNED) ? AniDBException.USER_BANNED : AniDBException.CLIENT_BANNED;
            banMessage = ex.getMessage();
            bannedByAniDB = true;
            authenticated = false;
        }
    }

    /**
     * Fails, sending nothing, once AniDB has banned this connection: another packet may extend the ban, whichever
     * request it is. A keep-alive ping can hear of the ban while no request is running, so a queued one must not
     * go out after it.
     */
    private void refuseAfterBan() throws AniDBException {
        if (bannedByAniDB) {
            throw new AniDBException(banCode, banMessage);
        }
    }

    @SuppressWarnings("java:S5542") // ECB mode required by AniDB protocol
    public synchronized int encrypt() throws IOException, AniDBException {
        if (userPass == null) {
            throw new AniDBException(AniDBException.CLIENT_USER, "No AniDB login is set.");
        }
        if (userPass.apiKey == null || userPass.apiKey.isEmpty()) {
            return ping();
        }
        AniDBConnectionResponse response = sendWithSession("ENCRYPT", "user=" + userPass.username + "&type=1", true);
        if (response != null && response.code == AniDBConnectionResponse.ENCRYPTION_ENABLED) {
            try {
                MessageDigest digest = MessageDigest.getInstance("MD5");
                digest.update(userPass.apiKey.getBytes());
                digest.update(response.data.getBytes());
                byte[] keyBytes = digest.digest();
                encryptionKey = new SecretKeySpec(keyBytes, "AES");
                cipher = Cipher.getInstance("AES/ECB/PKCS5Padding");
                firstEncryptedReply = true;
                return (int) timeUsed;
            } catch (Exception ex) {
                LOGGER.warning("Encryption setup failed: " + ex.getMessage());
                encryptionKey = null;
                cipher = null;
            }
        } else if (response != null && response.code == AniDBConnectionResponse.API_PASSWORD_NOT_DEFINED) {
            throw new AniDBException(AniDBException.ENCRYPTION, "AniPass not defined. Check your profile settings.");
        } else if (response != null && response.code == AniDBConnectionResponse.NO_SUCH_USER) {
            throw new AniDBException(AniDBException.ENCRYPTION, "No such user. Check username.");
        }
        return -1;
    }

    private boolean showLoginDialog() throws AniDBException {
        if (!loginPromptEnabled) {
            throw new AniDBException(AniDBException.CLIENT_USER, "AniDB authentication failed.");
        }
        if (remainingLoginAttempts <= 0) {
            throw new AniDBException(AniDBException.CLIENT_USER, "Access Denied! No more login attempts allowed.");
        }
        decrementLoginAttempts();
        error("Logins left: " + remainingLoginAttempts);
        userPass = (new JDialogLogin()).getPass();
        return userPass != null;
    }

    public boolean login() throws AniDBException {
        if (userPass == null && !showLoginDialog()) {
            error("User Abort");
            return false;
        }
        if (remainingAuthAttempts <= 0) {
            throw new AniDBException(AniDBException.CLIENT_BUG, "Invalid session.");
        }
        String versionParams = "&protover=3&client=webaom&clientver=119&nat=1&comp=1&enc=utf8";
        AniDBConnectionResponse response =
                send("AUTH", "user=" + userPass.username + "&pass=" + userPass.password + versionParams, true);
        remainingAuthAttempts--;
        return handleLoginResponse(response);
    }

    private boolean handleLoginResponse(AniDBConnectionResponse response) throws AniDBException {
        switch (response.code) {
            case AniDBConnectionResponse.LOGIN_ACCEPTED_NEW_VER:
                AppContext.dialog("Note", AniDBException.defaultMsg(AniDBException.CLIENT_OUTDATED));
            // fall through
            case AniDBConnectionResponse.LOGIN_ACCEPTED:
                handleSuccessfulLogin(response);
                return true;
            case AniDBConnectionResponse.LOGIN_FAILED:
                error("Login Failed");
                return retryLoginIfAllowed();
            case AniDBConnectionResponse.INTERNAL_SERVER_ERROR:
                // AniDB failed, not the login: report it as the server error it is, so it can be tried again later.
                throw new AniDBException(AniDBException.ANIDB_SERVER_ERROR, response.code + " " + response.message);
            default:
                error(response.message);
        }
        return false;
    }

    private void handleSuccessfulLogin(AniDBConnectionResponse response) {
        session = response.data;
        if (response.data.length() > 5) {
            session = response.data.substring(0, 5);
            handleNatDetection(response);
        } else {
            session = response.data;
        }
        authenticated = true;
        bannedByAniDB = false;
        remainingAuthAttempts = 2;
    }

    private void handleNatDetection(AniDBConnectionResponse response) {
        if (!settings.natEnabled) {
            return;
        }
        try {
            int port = Integer.parseInt(response.data.substring(1 + response.data.lastIndexOf(':')));
            if (port != settings.localPort) {
                setKeepAliveInterval(natKeepAliveInterval);
                debug("! Nat detected.");
            } else {
                setKeepAliveInterval(usualKeepAliveInterval);
            }
        } catch (NumberFormatException ex) {
            LOGGER.warning("NAT detection failed: " + ex.getMessage());
        }
    }

    private boolean retryLoginIfAllowed() throws AniDBException {
        if (showLoginDialog()) {
            return login();
        }
        return false;
    }

    public boolean logout() throws AniDBException {
        if (shutdown) {
            if (authenticated && session != null) { // last chance logout
                String command = "LOGOUT s=" + session;
                authenticated = false;
                try {
                    sendRaw(command, false);
                } catch (IOException ex) {
                    // don't care
                }
            }
            return true;
        }
        AniDBConnectionResponse response;
        // Holding the lock requests take, so that one still in flight, such as during a Ctrl-C, ends first and
        // what it heard from AniDB decides.
        synchronized (this) {
            if (bannedByAniDB || aniDBSilent) {
                // A ban ends the session on AniDB's side, and another packet may extend it; to a server that
                // stopped replying, LOGOUT would only sit through its own retries. AniDB drops the session after
                // 35 idle minutes.
                authenticated = false;
                return true;
            }
            response = send("LOGOUT", null, true);
        }
        if (response == null) {
            return false;
        }
        switch (response.code) {
            case AniDBConnectionResponse.LOGGED_OUT,
                    AniDBConnectionResponse.NOT_LOGGED_IN,
                    AniDBConnectionResponse.INVALID_SESSION,
                    AniDBConnectionResponse.LOGIN_FIRST:
                authenticated = false;
                encoding = "ascii";
                return true;
            default:
                error(response.message);
        }
        return false;
    }

    // CORE
    public boolean connect() {
        try {
            socket = new DatagramSocket(settings.localPort);
            socket.setSoTimeout(settings.timeoutMillis);
            serverAddress = InetAddress.getByName(settings.host);
            serverAddress.getHostAddress();
            connected = true;
            return true;
        } catch (SocketException ex) {
            LOGGER.warning("SocketException: " + ex.getMessage());
            error("SocketException: " + ex.getMessage());
        } catch (UnknownHostException ex) {
            error("Unknown Host: " + settings.host);
        }
        return false;
    }

    public void disconnect() {
        keepAliveTimer.stop();
        DatagramSocket activeSocket = socket;
        socket = null;
        serverAddress = null;
        connected = false;
        authenticated = false;

        if (activeSocket != null) {
            try {
                activeSocket.disconnect();
            } catch (Exception ignored) {
                // ignore
            }
            activeSocket.close();
        }
    }

    public synchronized AniDBConnectionResponse send(String operation, String param, boolean wait)
            throws AniDBException {
        if (operation == null) {
            throw new AniDBException(AniDBException.CLIENT_BUG);
        }
        return sendWithRetry(operation, param, wait);
    }

    public synchronized String send(String command, boolean wait) throws AniDBException {
        if (command == null) {
            throw new AniDBException(AniDBException.CLIENT_BUG);
        }

        String[] parts = command.split(" ", 2);
        AniDBConnectionResponse response = sendWithRetry(parts[0], parts.length > 1 ? parts[1] : null, wait);
        return response.code + " " + response.message + (response.data != null ? "\n" + response.data : "");
    }

    private AniDBConnectionResponse sendWithRetry(String operation, String param, boolean wait) throws AniDBException {
        int timeoutCount = 0;
        AniDBConnectionResponse response;
        while (timeoutCount++ < settings.maxTimeouts && !shutdown) {
            try {
                response = sendWithSession(operation, param, wait);
                if (!operation.equals("LOGOUT") && sessionRejected(response)) {
                    authenticated = false;
                    session = null;
                    if (operation.equals("AUTH") || !login()) {
                        throw new AniDBException(
                                AniDBException.ANIDB_SERVER_ERROR, "Could not renew the AniDB session.");
                    }
                    response = sendWithSession(operation, param, wait);
                    if (sessionRejected(response)) {
                        authenticated = false;
                        session = null;
                        throw new AniDBException(
                                AniDBException.ANIDB_SERVER_ERROR,
                                "AniDB rejected the renewed session. Try again later.");
                    }
                }
                aniDBSilent = false;
                return response;
            } catch (SocketTimeoutException ex) {
                if (shutdown) {
                    throw new AniDBException(AniDBException.CLIENT_SYSTEM, ex.getMessage());
                }
                generateTag();
                error("Operation Failed: TIMEOUT or SERVER BUSY. Try #" + timeoutCount);
                settings.packetDelay += 100;
            } catch (IOException ex) {
                if (shutdown) {
                    throw new AniDBException(AniDBException.CLIENT_SYSTEM, ex.getMessage());
                }
                LOGGER.warning("IO Exception: " + ex.getMessage());
                error("Operation Failed: IOEXCEPT: " + ex.getMessage());
            }
        }
        if (shutdown) {
            throw new AniDBException(AniDBException.CLIENT_SYSTEM, "Connection shutdown");
        }
        aniDBSilent = true;
        throw new AniDBException(AniDBException.ANIDB_UNREACHABLE, getLastError());
    }

    private static boolean sessionRejected(AniDBConnectionResponse response) {
        return response != null
                && (response.code == AniDBConnectionResponse.LOGIN_FIRST
                        || response.code == AniDBConnectionResponse.INVALID_SESSION);
    }

    private AniDBConnectionResponse sendWithSession(String operation, String param, boolean wait)
            throws IOException, AniDBException {
        refuseAfterBan();
        if (param != null) {
            if (session != null) {
                param += "&s=" + session;
            }
        } else if (session != null) {
            param = "s=" + session;
        }
        generateTag();
        if (param != null) {
            param += "&tag=" + currentTag;
        } else {
            param = "tag=" + currentTag;
        }
        try {
            return sendRaw(operation + " " + param, wait);
        } catch (AniDBException ex) {
            // Every request but PING passes here, ENCRYPT and AUTH included, so each notes a ban it is answered with.
            noteBan(ex);
            throw ex;
        }
    }

    /** Package-visible transport boundary for deterministic protocol testing. */
    AniDBConnectionResponse sendRaw(String command, boolean wait) throws IOException, AniDBException {
        if (shutdown) {
            return null;
        }

        keepAliveTimer.stop();
        if (wait) {
            try {
                long timeDelta = System.currentTimeMillis() - timestamp;
                timeDelta = (timeDelta / 100) * 100; // round down to nearest 100
                if (timeDelta < settings.packetDelay) {
                    debug("- Sleep: " + (settings.packetDelay - timeDelta));
                    Thread.sleep(settings.packetDelay - timeDelta);
                }
                AniDBRequestPacing pacing = requestPacing;
                long handoffWait = pacing == null ? 0 : pacing.nextPermittedSendMillis() - System.currentTimeMillis();
                if (handoffWait > 0) {
                    debug("- Sleep for the shared request pacing: " + handoffWait);
                    Thread.sleep(handoffWait);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AniDBException(AniDBException.CLIENT_SYSTEM, "Java: " + ex.getMessage());
            }
        }

        if (shutdown) {
            return null;
        }

        String censoredCommand = command;
        int passwordIndex = censoredCommand.indexOf("pass=");
        if (passwordIndex > 0) {
            int ampersandIndex = censoredCommand.indexOf("&", passwordIndex);
            if (ampersandIndex > 0) {
                censoredCommand = censoredCommand.substring(0, passwordIndex + 5) + "xxxxx"
                        + censoredCommand.substring(ampersandIndex);
            }
        }
        debug("> " + censoredCommand);
        byte[] outData = command.getBytes(encoding);
        int length = outData.length;

        if (encryptionKey != null) {
            try {
                cipher.init(Cipher.ENCRYPT_MODE, encryptionKey);
                outData = cipher.doFinal(outData);
                length = outData.length;
            } catch (Exception ex) {
                LOGGER.warning("Encryption failed: " + ex.getMessage());
            }
        }

        DatagramSocket activeSocket = socket;
        InetAddress activeServerAddress = serverAddress;
        if (activeSocket == null || activeSocket.isClosed() || activeServerAddress == null) {
            throw new IOException("Socket closed");
        }

        DatagramPacket outPacket = new DatagramPacket(outData, length, activeServerAddress, settings.remotePort);
        timestamp = System.currentTimeMillis();
        AniDBRequestPacing pacing = requestPacing;
        if (pacing != null) {
            pacing.recordSend(timestamp + settings.packetDelay);
        }

        activeSocket.send(outPacket);

        int encIndex = command.indexOf("&enc=");
        if (encIndex > 0) {
            encIndex += 5;
            int endIndex = command.indexOf('&', encIndex);
            if (endIndex < 0) {
                endIndex = command.length();
            }
            encoding = command.substring(encIndex, endIndex);
        }

        if (!shutdown) { // wait
            AniDBConnectionResponse response = receive(activeSocket);
            keepAliveTimer.start();
            return response;
        }
        return null;
    }

    /**
     * Waits up to the configured timeout for a datagram, as {@link DatagramSocket#receive} does, but in short slices
     * so that an interrupt (Ctrl-C on the command line) ends the wait at once. The interrupt stays set, and the
     * request is not retried: whatever AniDB does with it is left to the caller to report.
     */
    private void receiveInterruptibly(DatagramSocket activeSocket, DatagramPacket inPacket)
            throws IOException, AniDBException {
        long deadline =
                settings.timeoutMillis > 0 ? System.currentTimeMillis() + settings.timeoutMillis : Long.MAX_VALUE;
        while (true) {
            if (Thread.currentThread().isInterrupted()) {
                throw new AniDBException(AniDBException.CLIENT_SYSTEM, "Interrupted while waiting for AniDB to reply.");
            }
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) {
                throw new SocketTimeoutException("Receive timed out");
            }
            activeSocket.setSoTimeout((int) Math.min(RECEIVE_SLICE_MILLIS, remaining));
            try {
                activeSocket.receive(inPacket);
                return;
            } catch (SocketTimeoutException slice) {
                // Check for an interrupt, then keep waiting until the deadline.
            }
        }
    }

    private AniDBConnectionResponse receive(DatagramSocket activeSocket) throws IOException, AniDBException {
        if (shutdown) {
            return null;
        }
        if (activeSocket == null || activeSocket.isClosed()) {
            throw new IOException("Socket closed");
        }

        int bufferSize = 2048 * 2;
        byte[] buffer = new byte[bufferSize];
        DatagramPacket inPacket = new DatagramPacket(buffer, bufferSize);

        receiveInterruptibly(activeSocket, inPacket);
        timeUsed = System.currentTimeMillis() - timestamp;
        timestamp += timeUsed / 2; // test, share used time

        int length = inPacket.getLength();

        if (encryptionKey != null) {
            try {
                cipher.init(Cipher.DECRYPT_MODE, encryptionKey);
                buffer = cipher.doFinal(buffer, 0, length);
                length = buffer.length;
            } catch (Exception ex) {
                debug("! Decryption failed: " + ex.getMessage());
                encryptionKey = null;
                cipher = null;
                if (firstEncryptedReply) {
                    // AniDB encrypts with the API key set in the user's profile, so the very first reply failing
                    // means WebAOM's key is another one, such as the key before a change on AniDB.
                    throw new AniDBException(
                            AniDBException.API_KEY_MISMATCH,
                            "AniDB's reply could not be decrypted with the saved API key. It probably differs from the"
                                    + " API key in your AniDB profile: save the current one, or remove it to log in"
                                    + " without encryption.");
                }
                throw new AniDBException(AniDBException.ENCRYPTION);
            }
            firstEncryptedReply = false;
        }
        if (length > 1 && buffer[0] == 0 && buffer[1] == 0) {
            try {
                Inflater decompressor = new Inflater();
                decompressor.setInput(buffer, 2, length - 2);
                byte[] result = new byte[length * 3];
                length = decompressor.inflate(result);
                decompressor.end();
                buffer = result;
            } catch (DataFormatException ex) {
                LOGGER.warning("Decompression failed: " + ex.getMessage());
            }
        }
        try {
            byte[] rawData = new byte[length];
            System.arraycopy(buffer, 0, rawData, 0, length);
            String responseString = new String(rawData, encoding);
            if (responseString.endsWith("\n")) {
                responseString = responseString.substring(0, responseString.length() - 1);
            }
            debug("< " + responseString);
            return new AniDBConnectionResponse(currentTag, responseString);
        } catch (TagMismatchException ex) {
            debug("! Wrong tag! Should be: " + currentTag);
            return receive(activeSocket);
        }
    }
}
