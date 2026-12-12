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

/*
 * Created on 03.08.05
 *
 * @version 	02 (1.09,1.05)
 * @author 		epoximator
 */
package epox.util;

import epox.webaom.Options;
import java.io.Serializable;
import java.util.List;
import java.util.StringTokenizer;

/**
 * Represents a source-to-destination mapping rule with an enabled/disabled state.
 * Used for character replacement rules in file renaming.
 */
public class ReplacementRule implements Serializable {
    private static final long serialVersionUID = 1L;

    /** The source pattern to match */
    private String source;
    /** The destination string to replace the source with */
    private String destination;
    /** Whether this mapping rule is enabled */
    private boolean enabled;

    public ReplacementRule(String sourcePattern, String destinationPattern, boolean isEnabled) {
        this.source = sourcePattern;
        this.destination = destinationPattern;
        this.enabled = isEnabled;
    }

    public String getSource() {
        return source;
    }

    public void setSource(String source) {
        this.source = source;
    }

    public String getDestination() {
        return destination;
    }

    public void setDestination(String destination) {
        this.destination = destination;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    /**
     * Parses a source-destination pair from encoded strings.
     * Lines starting with '#' indicate a disabled rule.
     */
    public static ReplacementRule parse(String sourceString, String destinationString) {
        boolean isDisabled = sourceString.startsWith("#");
        if (isDisabled) {
            sourceString = sourceString.substring(1);
        }
        if (destinationString.equals("\\0")) {
            destinationString = "";
        }
        return new ReplacementRule(sourceString, destinationString, !isDisabled);
    }

    /**
     * Encodes a list of DSData rules into a single delimited string.
     */
    public static String encode(List<ReplacementRule> rulesList) {
        StringBuilder encodedResult = new StringBuilder();
        for (ReplacementRule currentRule : rulesList) {
            if (!currentRule.source.isEmpty()) {
                encodedResult.append(currentRule).append(Options.FIELD_SEPARATOR);
            }
        }
        return encodedResult.toString();
    }

    /**
     * Decodes an encoded string into a list of DSData rules. A trailing source without a destination, as left by a
     * truncated settings file, is skipped.
     */
    public static void decode(List<ReplacementRule> rulesList, String encodedString) {
        rulesList.clear();
        StringTokenizer tokenizer = new StringTokenizer(encodedString, Options.FIELD_SEPARATOR);
        while (tokenizer.hasMoreTokens()) {
            String source = tokenizer.nextToken();
            if (!tokenizer.hasMoreTokens()) {
                break;
            }
            rulesList.add(parse(source, tokenizer.nextToken()));
        }
    }

    @Override
    public String toString() {
        String destValue = destination;
        if (destValue.isEmpty()) {
            destValue = "\\0";
        }
        if (enabled) {
            return source + Options.FIELD_SEPARATOR + destValue;
        }
        return "#" + source + Options.FIELD_SEPARATOR + destValue;
    }

    /**
     * Checks if the source pattern is empty.
     */
    public boolean hasEmptySource() {
        return source.isEmpty();
    }
}
