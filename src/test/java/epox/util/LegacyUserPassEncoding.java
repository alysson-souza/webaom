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

package epox.util;

import com.bitzi.util.Base32;
import java.security.MessageDigest;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/** Encodes credentials the way WebAOM 2.6.0 and earlier stored them, with the key that included the OS version. */
public final class LegacyUserPassEncoding {
    private LegacyUserPassEncoding() {}

    public static String encode(String username, String password, String apiKey) throws Exception {
        return username + ":" + encrypt(password) + ":" + (apiKey == null ? "" : encrypt(apiKey));
    }

    private static String encrypt(String plainText) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        for (String property :
                new String[] {"os.name", "os.version", "os.arch", "user.name", "user.home", "user.language"}) {
            digest.update(System.getProperty(property, "").getBytes());
        }
        Cipher cipher = Cipher.getInstance("AES");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(digest.digest(), "AES"));
        return Base32.encode(cipher.doFinal(plainText.getBytes()));
    }
}
