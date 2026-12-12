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

package epox.webaom;

import static org.junit.jupiter.api.Assertions.*;

import epox.swing.FlatLafTheme;
import org.junit.jupiter.api.Test;

class OptionsTest {

    @Test
    void optionsEquals_nullVsEmpty_doesNotThrow() {
        Options left = new Options();
        Options right = new Options();

        left.setString(Options.STR_THEME_LIGHT, null);
        right.setString(Options.STR_THEME_LIGHT, "");

        assertDoesNotThrow(() -> left.equals(right));
        assertTrue(left.equals(right));
        assertTrue(right.equals(left));
    }

    @Test
    void migrateThemeOptions_oldLightTheme_assignsDefaultDark() {
        Options options = new Options();
        options.setString(Options.STR_THEME_LIGHT, "light");
        options.setString(Options.STR_THEME_DARK, "");

        options.migrateThemeOptions();

        assertEquals("light", options.getString(Options.STR_THEME_LIGHT));
        assertEquals(FlatLafTheme.getDefaultDarkTheme().getOptionValue(), options.getString(Options.STR_THEME_DARK));
    }

    @Test
    void migrateThemeOptions_oldDarkTheme_movesToDarkSlot() {
        Options options = new Options();
        options.setString(Options.STR_THEME_LIGHT, "catppuccin_mocha");
        options.setString(Options.STR_THEME_DARK, "");

        options.migrateThemeOptions();

        assertEquals("catppuccin_mocha", options.getString(Options.STR_THEME_DARK));
        assertEquals(FlatLafTheme.getDefaultLightTheme().getOptionValue(), options.getString(Options.STR_THEME_LIGHT));
    }

    @Test
    void migrateThemeOptions_alreadyMigrated_doesNotChange() {
        Options options = new Options();
        options.setString(Options.STR_THEME_LIGHT, "intellij");
        options.setString(Options.STR_THEME_DARK, "darcula");

        options.migrateThemeOptions();

        assertEquals("intellij", options.getString(Options.STR_THEME_LIGHT));
        assertEquals("darcula", options.getString(Options.STR_THEME_DARK));
    }

    @Test
    void migrateThemeOptions_noThemeStored_setsDefaults() {
        Options options = new Options();
        options.setString(Options.STR_THEME_LIGHT, "");
        options.setString(Options.STR_THEME_DARK, "");

        options.migrateThemeOptions();

        assertEquals(FlatLafTheme.getDefaultLightTheme().getOptionValue(), options.getString(Options.STR_THEME_LIGHT));
        assertEquals(FlatLafTheme.getDefaultDarkTheme().getOptionValue(), options.getString(Options.STR_THEME_DARK));
    }

    @Test
    void migrateThemeOptions_unrecognizedTheme_treatedAsLight() {
        Options options = new Options();
        options.setString(Options.STR_THEME_LIGHT, "unknown_theme");
        options.setString(Options.STR_THEME_DARK, "");

        options.migrateThemeOptions();

        // Unrecognized theme stays in light slot
        assertEquals("unknown_theme", options.getString(Options.STR_THEME_LIGHT));
        assertEquals(FlatLafTheme.getDefaultDarkTheme().getOptionValue(), options.getString(Options.STR_THEME_DARK));
    }

    @Test
    void roundTrip_encodeDecode_preservesDualThemes() {
        Options original = new Options();
        original.setString(Options.STR_THEME_LIGHT, "catppuccin_latte");
        original.setString(Options.STR_THEME_DARK, "catppuccin_mocha");

        String encoded = original.encodeAllOptions();
        Options decoded = new Options();
        assertTrue(decoded.decodeAllOptions(encoded));

        assertEquals("catppuccin_latte", decoded.getString(Options.STR_THEME_LIGHT));
        assertEquals("catppuccin_mocha", decoded.getString(Options.STR_THEME_DARK));
    }

    @Test
    void roundTrip_valueContainingTheSectionSeparator_leavesLaterOptionsInPlace() {
        Options original = new Options();
        original.setString(Options.STR_STORAGE, "shelf\u00022");
        original.setString(Options.STR_RENAME_RULES, "DO ADD '%ann'");
        original.setString(Options.STR_THEME_DARK, "catppuccin_mocha");

        Options decoded = new Options();
        assertTrue(decoded.decodeAllOptions(original.encodeAllOptions()));

        assertEquals("shelf2", decoded.getString(Options.STR_STORAGE));
        assertEquals("DO ADD '%ann'", decoded.getString(Options.STR_RENAME_RULES));
        assertEquals("catppuccin_mocha", decoded.getString(Options.STR_THEME_DARK));
    }

    @Test
    void roundTrip_valueSpelledNull_isKeptApartFromAnEmptyValue() {
        Options original = new Options();
        original.setString(Options.STR_OTHER_INFO, "null");
        original.setString(Options.STR_STORAGE, "");
        original.setString(Options.STR_SOURCE_FOLDER, "\u0003null");

        Options decoded = new Options();
        assertTrue(decoded.decodeAllOptions(original.encodeAllOptions()));

        assertEquals("null", decoded.getString(Options.STR_OTHER_INFO));
        assertEquals("", decoded.getString(Options.STR_STORAGE));
        assertEquals("\u0003null", decoded.getString(Options.STR_SOURCE_FOLDER));
    }

    @Test
    void decode_configWrittenByEarlierVersions_readsNullAsAnEmptyValue() {
        Options original = new Options();
        original.setString(Options.STR_STORAGE, "shelf");
        String encoded = original.encodeAllOptions();
        String earlierFormat = encoded.replace(
                Options.SECTION_SEPARATOR + "shelf" + Options.SECTION_SEPARATOR,
                Options.SECTION_SEPARATOR + "null" + Options.SECTION_SEPARATOR);

        Options decoded = new Options();
        assertTrue(decoded.decodeAllOptions(earlierFormat));

        assertEquals("", decoded.getString(Options.STR_STORAGE));
    }

    @Test
    void decode_configWrittenByEarlierVersions_keepsAValueThatStartsWithTheEscapeAsWritten() {
        Options original = new Options();
        original.setString(Options.STR_STORAGE, "shelf");
        original.setString(Options.STR_THEME_DARK, "catppuccin_mocha");
        // Earlier versions wrote every value as it was, and nothing after the last one.
        String earlierFormat = legacyEncoding(original)
                .replace(
                        Options.SECTION_SEPARATOR + "shelf" + Options.SECTION_SEPARATOR,
                        Options.SECTION_SEPARATOR + "\u0003shelf" + Options.SECTION_SEPARATOR);

        Options decoded = new Options();
        assertTrue(decoded.decodeAllOptions(earlierFormat));

        assertEquals("\u0003shelf", decoded.getString(Options.STR_STORAGE));
        assertEquals("catppuccin_mocha", decoded.getString(Options.STR_THEME_DARK));
    }

    @Test
    void decode_configWrittenByEarlierVersions_keepsALastValueThatIsTheEscapeAlone() {
        Options original = new Options();
        original.setString(Options.STR_STORAGE, "shelf");
        original.setString(Options.STR_THEME_DARK, "mocha");
        String earlierFormat = legacyEncoding(original)
                .replace(
                        Options.SECTION_SEPARATOR + "shelf" + Options.SECTION_SEPARATOR,
                        Options.SECTION_SEPARATOR + "\u0003shelf" + Options.SECTION_SEPARATOR)
                .replace(
                        Options.SECTION_SEPARATOR + "mocha" + Options.SECTION_SEPARATOR,
                        Options.SECTION_SEPARATOR + "\u0003" + Options.SECTION_SEPARATOR);

        Options decoded = new Options();
        assertTrue(decoded.decodeAllOptions(earlierFormat));

        assertEquals("\u0003shelf", decoded.getString(Options.STR_STORAGE));
        assertEquals("\u0003", decoded.getString(Options.STR_THEME_DARK));
    }

    @Test
    void encode_escapesOnlyValuesThatWouldReadBackDifferently() {
        Options original = new Options();
        original.setString(Options.STR_STORAGE, "\u0003shelf");
        original.setString(Options.STR_OTHER_INFO, "null");
        original.setString(Options.STR_SOURCE_FOLDER, "\u0003null");
        original.setString(Options.STR_LOG_HEADER, "\u0003\u0003x");

        String[] tokens = original.encodeAllOptions().split(Options.SECTION_SEPARATOR);
        Options decoded = new Options();
        assertTrue(decoded.decodeAllOptions(original.encodeAllOptions()));

        // Written as it is, a value reads the same in 2.6.0, which knows no escape.
        assertEquals("\u0003shelf", tokens[3 + Options.STR_STORAGE]);
        assertEquals("\u0003shelf", decoded.getString(Options.STR_STORAGE));
        assertEquals("null", decoded.getString(Options.STR_OTHER_INFO));
        assertEquals("\u0003null", decoded.getString(Options.STR_SOURCE_FOLDER));
        assertEquals("\u0003\u0003x", decoded.getString(Options.STR_LOG_HEADER));
    }

    @Test
    void encode_endsWithValuesEarlierVersionsRead() {
        Options original = new Options();
        original.setString(Options.STR_THEME_DARK, "catppuccin_mocha");

        String encoded = original.encodeAllOptions();
        String[] tokens = encoded.split(Options.SECTION_SEPARATOR);

        // Sections: version, booleans, integers, then the strings; earlier versions read exactly that many.
        assertEquals("catppuccin_mocha", tokens[3 + Options.STR_THEME_DARK]);
    }

    /** The configuration as versions before the escape wrote it: no value escaped, nothing after the last one. */
    private static String legacyEncoding(Options options) {
        String encoded = options.encodeAllOptions();
        String[] tokens = encoded.split(Options.SECTION_SEPARATOR, -1);
        StringBuilder legacy = new StringBuilder();
        for (int index = 0; index < 3 + Options.STRING_OPTIONS_COUNT; index++) {
            legacy.append(tokens[index]).append(Options.SECTION_SEPARATOR);
        }
        return legacy.toString();
    }

    @Test
    void decode_oldConfigWithOnlyOneThemeSlot_migratesCorrectly() {
        // Simulate old config: 20 string slots (no STR_THEME_DARK)
        Options old = new Options();
        old.setString(Options.STR_THEME_LIGHT, "darcula");
        String encoded = old.encodeAllOptions();

        // The old encoded data has 21 slots now (since STRING_OPTIONS_COUNT=21),
        // but if dark slot is empty the migration should fire
        Options loaded = new Options();
        assertTrue(loaded.decodeAllOptions(encoded));
        assertEquals("darcula", loaded.getString(Options.STR_THEME_DARK));
        assertEquals(FlatLafTheme.getDefaultLightTheme().getOptionValue(), loaded.getString(Options.STR_THEME_LIGHT));
    }
}
