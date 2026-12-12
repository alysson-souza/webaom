// Copyright (C) 2005-2006 epoximator
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.
//
// This program is distributed in the hope that it will be useful,
// but WITHOUT ANY WARRANTY; without even the implied warranty of
// MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
// GNU General Public License for more details.
//
// You should have received a copy of the GNU General Public License
// along with this program; if not, write to the Free Software
// Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.

/*
 * Created on 18.des.2005 12:36:32
 * Filename: UserPass.java
 */
package epox.util;

import com.bitzi.util.Base32;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * Container for user credentials (username, password, API key) with AES encryption support.
 * Used for storing and retrieving AniDB login credentials securely.
 */
public class UserPass {
    /**
     * Prefix of a secret encrypted with the current key. It is outside the Base32 alphabet, so a secret stored
     * before 2.7.0 never carries it, and the right key is known without trying keys: AES with the wrong key can
     * still produce valid padding and return garbage instead of failing.
     */
    private static final String CURRENT_KEY_MARKER = "~";

    /** The username for authentication */
    public String username;
    /** The password for authentication */
    public String password;
    /** The optional API key for encryption */
    public String apiKey;
    /** Whether the last {@link #set} needed the key used before 2.7.0 for a stored secret. */
    private boolean decodedWithLegacyKey;
    /** Whether the last {@link #set} found a stored secret that no known key decrypts. */
    private boolean storedSecretUnreadable;

    public UserPass(String username, String password, String apiKey) {
        this.username = username;
        this.password = password;
        this.apiKey = apiKey;
    }

    /**
     * Encrypts a string if it's not null or empty.
     *
     * @param value
     *            the value to encrypt
     * @return the encrypted value, or empty string if null/empty
     */
    private static String encryptIfNotEmpty(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        return encrypt(value);
    }

    /**
     * The encryption key: a digest of values that stay put for one user on one machine. This obscures the stored
     * secrets from casual reading; anyone who knows these public facts can recover them.
     *
     * @return 16-byte MD5 hash of environment properties
     */
    private static byte[] generateEnvironmentKey() throws NoSuchAlgorithmException {
        return digestProperties("os.name", "os.arch", "user.name", "user.home");
    }

    /**
     * The key WebAOM used before 2.7.0. It also included {@code os.version} and {@code user.language}, so an OS
     * update made the stored secrets unreadable. Kept only to read secrets stored with it.
     */
    private static byte[] generateLegacyEnvironmentKey() throws NoSuchAlgorithmException {
        return digestProperties("os.name", "os.version", "os.arch", "user.name", "user.home", "user.language");
    }

    private static byte[] digestProperties(String... names) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("MD5");
        for (String name : names) {
            digest.update(System.getProperty(name, "").getBytes());
        }
        return digest.digest();
    }

    /**
     * Encrypts a plain text string using AES and encodes it as Base32, marked as encrypted with the current key.
     *
     * @param plainText
     *            the text to encrypt
     * @return the marked, Base32-encoded encrypted text, or null on error
     */
    private static String encrypt(String plainText) {
        try {
            Cipher cipher = Cipher.getInstance("AES");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(generateEnvironmentKey(), "AES"));
            return CURRENT_KEY_MARKER + Base32.encode(cipher.doFinal(plainText.getBytes()));
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * Decrypts a Base32-encoded AES-encrypted string.
     *
     * @param cipherText
     *            the Base32-encoded encrypted text
     * @param key
     *            the AES key
     * @return the decrypted plain text, or null on error
     */
    private static String decrypt(String cipherText, byte[] key) {
        try {
            Cipher cipher = Cipher.getInstance("AES");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            return new String(cipher.doFinal(Base32.decode(cipherText)));
        } catch (Exception ex) {
            return null;
        }
    }

    /**
     * Decrypts a stored secret with the key its marker names: the current key for a marked secret, the legacy key
     * for one stored before 2.7.0. An empty field is no secret.
     */
    private String decryptStored(String cipherText) {
        if (cipherText == null || cipherText.isEmpty()) {
            return null;
        }
        String plainText;
        try {
            if (cipherText.startsWith(CURRENT_KEY_MARKER)) {
                plainText = decrypt(cipherText.substring(CURRENT_KEY_MARKER.length()), generateEnvironmentKey());
            } else {
                plainText = decrypt(cipherText, generateLegacyEnvironmentKey());
                decodedWithLegacyKey |= plainText != null;
            }
        } catch (NoSuchAlgorithmException ex) {
            plainText = null;
        }
        storedSecretUnreadable |= plainText == null;
        return plainText;
    }

    /**
     * Parses and sets credentials from an encoded string (format: "user:encpass:enckey").
     *
     * @param encoded
     *            the encoded credentials string
     */
    public void set(String encoded) {
        decodedWithLegacyKey = false;
        storedSecretUnreadable = false;
        try {
            String[] parts = StringUtilities.split(encoded, ':');
            username = parts[0];
            if (parts.length >= 2) {
                password = decryptStored(parts[1]);
            } else {
                password = null;
            }
            if (parts.length >= 3) {
                apiKey = decryptStored(parts[2]);
            } else {
                apiKey = null;
            }
        } catch (Exception ex) {
            // Silently fail on parse errors
        }
    }

    /** Forgets the credentials and what the last {@link #set} found. */
    public void clear() {
        username = null;
        password = null;
        apiKey = null;
        decodedWithLegacyKey = false;
        storedSecretUnreadable = false;
    }

    /**
     * Whether the last {@link #set} read a secret stored with the key used before 2.7.0. Saving {@link #get}
     * again stores it with the current key, which an OS update does not change.
     */
    public boolean decodedWithLegacyKey() {
        return decodedWithLegacyKey && !storedSecretUnreadable;
    }

    /**
     * Whether the last {@link #set} found a stored password or API key that cannot be decrypted on this machine,
     * typically because it was saved under a different system or OS version.
     */
    public boolean hasUnreadableStoredSecret() {
        return storedSecretUnreadable;
    }

    /**
     * Returns the credentials as a string.
     *
     * @param includePassword
     *            if true, includes encrypted password and API key
     * @return the credentials string
     */
    public String get(boolean includePassword) {
        if (!includePassword) {
            return username;
        }
        return username + ":" + encryptIfNotEmpty(password) + ":" + encryptIfNotEmpty(apiKey);
    }
}
