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

/**
 * AniDB connection settings. Holds configuration for UDP API communication.
 */
public class AniDBConnectionSettings {
    /**
     * The shortest gap between two requests. AniDB allows one request every 2 seconds in the short term and one
     * every 4 seconds over an extended time it leaves undefined, so only the long-term rate is safe from the first
     * request on.
     */
    public static final int MIN_PACKET_DELAY_MILLIS = 4000;

    /** The longest gap between two requests the settings offer, in seconds: where the desktop app's slider ends. */
    public static final int MAX_PACKET_DELAY_SECONDS = 10;

    /** AniDB API server hostname */
    public final String host;

    /** Remote server port */
    public final int remotePort;

    /** Local port to bind for UDP communication */
    public final int localPort;

    /** Connection timeout in milliseconds */
    public final int timeoutMillis;

    /** Maximum number of timeout retries before giving up */
    public final int maxTimeouts;

    /** Delay between packets in milliseconds */
    public int packetDelay;

    /** Whether NAT traversal check is enabled */
    public final boolean natEnabled;

    /**
     * Constructor for AniDB connection settings.
     *
     * @param host
     *            AniDB API server hostname
     * @param remotePort
     *            Remote server port
     * @param localPort
     *            Local port to bind for UDP communication
     * @param timeoutSeconds
     *            Connection timeout in seconds (will be converted to milliseconds)
     * @param packetDelay
     *            Delay between packets in milliseconds; raised to {@link #MIN_PACKET_DELAY_MILLIS} when shorter
     * @param maxTimeouts
     *            Maximum number of timeout retries
     * @param natEnabled
     *            Whether to enable NAT traversal check
     */
    public AniDBConnectionSettings(
            String host,
            int remotePort,
            int localPort,
            int timeoutSeconds,
            int packetDelay,
            int maxTimeouts,
            boolean natEnabled) {
        this.host = host;
        this.remotePort = remotePort;
        this.localPort = localPort;
        this.timeoutMillis = timeoutSeconds * 1000;
        this.packetDelay = Math.max(packetDelay, MIN_PACKET_DELAY_MILLIS);
        this.maxTimeouts = maxTimeouts;
        this.natEnabled = natEnabled;
    }
}
