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

/** Request pacing shared with whoever else may send to AniDB, so that together they keep to its rate limit. */
public interface AniDBRequestPacing {
    /** The earliest time, in epoch milliseconds, at which the next request may be sent; 0 for no limit. */
    long nextPermittedSendMillis();

    /** Records that a request was just sent and the next one may not go out before the given time. */
    void recordSend(long nextPermittedSendMillis);
}
