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

package epox.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class UserPassTest {
    @Test
    void encryptedRepresentationRoundTripsAllCredentialFields() {
        UserPass credentials = new UserPass("alice", "secret", "api-key");

        String encoded = credentials.get(true);

        assertFalse(encoded.contains("secret"));
        assertFalse(encoded.contains("api-key"));
        UserPass decoded = new UserPass(null, null, null);
        decoded.set(encoded);
        assertEquals("alice", decoded.username);
        assertEquals("secret", decoded.password);
        assertEquals("api-key", decoded.apiKey);
        assertEquals("alice", decoded.get(false));
    }

    @Test
    void absentEncryptedFieldsDecodeAsNull() {
        UserPass credentials = new UserPass("alice", "", null);
        assertEquals("alice::", credentials.get(true));

        credentials.set("bob");
        assertEquals("bob", credentials.username);
        assertNull(credentials.password);
        assertNull(credentials.apiKey);
        assertFalse(credentials.hasUnreadableStoredSecret());

        credentials.set("carol::");
        assertNull(credentials.password);
        assertFalse(credentials.hasUnreadableStoredSecret());
    }

    @Test
    void credentialsSurviveAnOsVersionOrLanguageChange() {
        String previousVersion = System.getProperty("os.version");
        String previousLanguage = System.getProperty("user.language");
        String encoded;
        try {
            System.setProperty("os.version", "1.0-before-update");
            System.setProperty("user.language", "xx");
            encoded = new UserPass("alice", "secret", "api-key").get(true);
        } finally {
            System.setProperty("os.version", previousVersion);
            System.setProperty("user.language", previousLanguage);
        }

        UserPass decoded = new UserPass(null, null, null);
        decoded.set(encoded);

        assertEquals("secret", decoded.password);
        assertEquals("api-key", decoded.apiKey);
        assertFalse(decoded.decodedWithLegacyKey());
        assertFalse(decoded.hasUnreadableStoredSecret());
    }

    @Test
    void credentialsSavedWithTheLegacyKeyStillDecodeAndAskToBeSavedAgain() throws Exception {
        UserPass decoded = new UserPass(null, null, null);

        decoded.set(LegacyUserPassEncoding.encode("alice", "secret", "api-key"));

        assertEquals("secret", decoded.password);
        assertEquals("api-key", decoded.apiKey);
        assertTrue(decoded.decodedWithLegacyKey());
        assertFalse(decoded.hasUnreadableStoredSecret());
        UserPass resaved = new UserPass(null, null, null);
        resaved.set(decoded.get(true));
        assertEquals("secret", resaved.password);
        assertFalse(resaved.decodedWithLegacyKey());
    }

    @Test
    void malformedInputPreservesFieldsAssignedBeforeTheFailure() {
        UserPass credentials = new UserPass("before", "password", "key");

        credentials.set("after:not-valid-base32");

        assertEquals("after", credentials.username);
        assertNull(credentials.password);
        assertNull(credentials.apiKey);
        assertTrue(credentials.hasUnreadableStoredSecret());
        assertFalse(credentials.decodedWithLegacyKey());

        credentials.set(null);
        assertEquals("after", credentials.username);
    }
}
