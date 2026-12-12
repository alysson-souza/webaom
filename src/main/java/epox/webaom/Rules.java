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

import epox.util.ReplacementRule;
import epox.util.StringUtilities;
import epox.webaom.data.AttributeMap;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.StringTokenizer;
import java.util.regex.PatternSyntaxException;

public class Rules {
    public static final int M_NOREN = 0;
    public static final int M_RULES = 1;
    public static final int M_ANIDB = 2;
    public static final int M_FALLB = 3;
    public static final String TRUNC = "TRUNCATE<";

    /** Maximum filename length in bytes (filesystem limit). */
    public static final int MAX_FILENAME_BYTES = 255;
    /** Safe filename length with margin for UTF-8 multi-byte chars. */
    public static final int SAFE_FILENAME_LENGTH = 200;

    /** Parsed trailing weight metadata for a rule section. */
    public record WeightClause(int startIndex, float weight, int maxLength) {}

    /** Characters to replace in filenames (illegal filesystem characters) */
    private final List<ReplacementRule> illegalCharReplacements;

    private String renameRulesScript;
    private String moveRulesScript;
    private AttributeMap tagValueMap = null;

    public Rules() {
        illegalCharReplacements = new ArrayList<>();
        illegalCharReplacements.add(new ReplacementRule("`", "'", true));
        illegalCharReplacements.add(new ReplacementRule("\"", "", true));
        illegalCharReplacements.add(new ReplacementRule("<", "", true));
        illegalCharReplacements.add(new ReplacementRule(">", "", true));
        illegalCharReplacements.add(new ReplacementRule("|", "", true));
        illegalCharReplacements.add(new ReplacementRule("/", "", true));
        illegalCharReplacements.add(new ReplacementRule(":", "", true));
        illegalCharReplacements.add(new ReplacementRule("\\", "", true));
        illegalCharReplacements.add(new ReplacementRule("?", "", true));
        illegalCharReplacements.add(new ReplacementRule("*", "", true));

        renameRulesScript = """
            #Uncomment to enable:
            #DO SET 'TRUNCATE<200,%ann (%yea) - %enr - %epn [%src-%res][%aud][%dub][%vid]-%grp>'
            """;
        moveRulesScript = "#MOVE";
    }

    private static void printError(String message) {
        if (AppContext.gui != null) {
            AppContext.gui.println(HyperlinkBuilder.formatAsError(message));
        } else {
            System.err.println(message);
        }
    }

    public List<ReplacementRule> getIllegalCharReplacements() {
        return illegalCharReplacements;
    }

    private static boolean matchesPattern(String text, String pattern) {
        if (text == null) {
            return false;
        }
        try {
            return text.matches(pattern);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("Invalid regular expression: " + e.getDescription(), e);
        }
    }

    private static boolean containsIgnoreCase(String text, String searchTerm) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(searchTerm.toLowerCase(Locale.ROOT));
    }

    private static String applyReplacements(String text, List<ReplacementRule> replacements) {
        for (ReplacementRule replacement : replacements) {
            if (replacement.isEnabled()) {
                text = text.replace(replacement.getSource(), replacement.getDestination());
            }
        }
        return text;
    }

    /**
     * Checks if a filename exceeds the filesystem byte limit.
     *
     * @param filename the filename to check (without path)
     * @return true if the filename is too long for the filesystem
     */
    public static boolean isFilenameTooLong(String filename) {
        return filename.getBytes(StandardCharsets.UTF_8).length > MAX_FILENAME_BYTES;
    }

    /**
     * Gets the byte length of a filename in UTF-8 encoding.
     *
     * @param filename the filename to measure
     * @return the byte length
     */
    public static int getFilenameByteLength(String filename) {
        return filename.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Smart-truncates a filename to fit within the specified byte limit,
     * preserving the file extension and adding an ellipsis indicator.
     *
     * @param filename the filename to truncate
     * @param maxBytes the maximum byte length (typically 255)
     * @return the truncated filename
     */
    public static String smartTruncateFilename(String filename, int maxBytes) {
        if (!isFilenameTooLong(filename)) {
            return filename;
        }

        int dotIndex = filename.lastIndexOf('.');
        String baseName;
        String extension;
        // Handle dotfiles (.hidden) and ensure there's actual content after the dot
        if (dotIndex > 0 && dotIndex < filename.length() - 1) {
            baseName = filename.substring(0, dotIndex);
            extension = filename.substring(dotIndex);
        } else {
            baseName = filename;
            extension = "";
        }

        String ellipsis = "...";
        int ellipsisBytes = ellipsis.getBytes(StandardCharsets.UTF_8).length;
        int extensionBytes = extension.getBytes(StandardCharsets.UTF_8).length;
        int availableBytes = maxBytes - extensionBytes - ellipsisBytes;

        // If extension is too long, truncate it to a reasonable size
        if (availableBytes < 20) {
            int maxExtBytes = Math.min(extensionBytes, 10);
            extension = truncateToBytes(extension, maxExtBytes);
            extensionBytes = extension.getBytes(StandardCharsets.UTF_8).length;
            availableBytes = maxBytes - extensionBytes - ellipsisBytes;
        }

        String truncatedBase = truncateToBytes(baseName, availableBytes);
        return truncatedBase + ellipsis + extension;
    }

    /**
     * Smart-truncates a filename while preserving a multi-part suffix such as {@code .en.forced.srt}.
     *
     * @param baseName the filename portion before the suffix
     * @param suffix the complete suffix to preserve
     * @param maxBytes the maximum byte length
     * @return the filename fitted to the byte limit
     */
    public static String smartTruncateFilenamePreservingSuffix(String baseName, String suffix, int maxBytes) {
        String filename = baseName + suffix;
        if (filename.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return filename;
        }

        String ellipsis = "...";
        int suffixBytes = suffix.getBytes(StandardCharsets.UTF_8).length;
        int availableBytes = maxBytes - suffixBytes - ellipsis.getBytes(StandardCharsets.UTF_8).length;
        if (availableBytes <= 0) {
            return smartTruncateFilename(filename, maxBytes);
        }
        return truncateToBytes(baseName, availableBytes) + ellipsis + suffix;
    }

    /**
     * Upper-cases a rule line one character at a time, for matching its keywords.
     *
     * <p>{@link String#toUpperCase()} can lengthen text ({@code ß} becomes {@code SS}) and depends on
     * the default locale, so offsets found in its result would not fit the original line.
     *
     * @param ruleText a rule line or operation
     * @return the upper-cased text, with every character at the same offset as in {@code ruleText}
     */
    public static String upperCaseKeepingOffsets(String ruleText) {
        char[] characters = ruleText.toCharArray();
        for (int index = 0; index < characters.length; index++) {
            characters[index] = Character.toUpperCase(characters[index]);
        }
        return new String(characters);
    }

    /**
     * Finds the {@code " DO "} separator that ends a conditional rule's condition list.
     *
     * <p>Occurrences inside parentheses are ignored so that condition values and regular
     * expressions may themselves contain the word "do".
     *
     * @param upperInput the rule line, upper-cased by {@link #upperCaseKeepingOffsets}
     * @param fromIndex the offset at which the condition list starts
     * @return the index of the separator, or -1 when the line has no {@code DO}
     */
    public static int indexOfConditionSeparator(String upperInput, int fromIndex) {
        int depth = 0;
        for (int index = fromIndex; index <= upperInput.length() - 4; index++) {
            char character = upperInput.charAt(index);
            if (character == '(') {
                depth++;
            } else if (character == ')') {
                if (depth > 0) {
                    depth--;
                }
            } else if (depth == 0 && upperInput.startsWith(" DO ", index)) {
                return index;
            }
        }
        // Unbalanced parentheses leave the scan stuck inside a group; fall back to the first
        // separator so malformed conditions are still split, and reported, as they always were.
        return upperInput.indexOf(" DO ", fromIndex);
    }

    /**
     * Parses an optional trailing {@code WEIGHT number:number} clause outside quoted rule text.
     *
     * @param input a rule operation or section
     * @return the parsed clause, or {@code null} when no clause is present
     * @throws IllegalArgumentException when a clause is present but malformed
     */
    public static WeightClause parseWeightClause(String input) {
        int weightIndex = findWeightClause(input);
        if (weightIndex < 0) {
            return null;
        }
        String value = input.substring(weightIndex + " WEIGHT ".length()).trim();
        int colonIndex = value.indexOf(':');
        if (colonIndex <= 0 || colonIndex == value.length() - 1) {
            throw new IllegalArgumentException("expected weight:maxLength");
        }
        try {
            float weight = Float.parseFloat(value.substring(0, colonIndex));
            int maxLength = Integer.parseInt(value.substring(colonIndex + 1));
            return new WeightClause(weightIndex, weight, maxLength);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("expected weight:maxLength", exception);
        }
    }

    /**
     * Removes a trailing {@code // comment} from a rule operation.
     *
     * <p>A comment starts at a {@code //} outside quoted rule text that follows whitespace or a closing quote, so
     * {@code FAIL // Skip Naruto files} reads as {@code FAIL} while a {@code //} inside a quoted or unquoted path is
     * kept.
     *
     * @param operation the text after {@code DO}
     * @return the operation without its comment and the whitespace before it, or unchanged when it has none
     */
    public static String stripTrailingComment(String operation) {
        boolean quoted = false;
        for (int index = 0; index < operation.length() - 1; index++) {
            char character = operation.charAt(index);
            if (character == '\'') {
                quoted = !quoted;
                continue;
            }
            if (!quoted && character == '/' && operation.charAt(index + 1) == '/' && index > 0) {
                char previous = operation.charAt(index - 1);
                if (Character.isWhitespace(previous) || previous == '\'') {
                    return operation.substring(0, index).stripTrailing();
                }
            }
        }
        return operation;
    }

    static int findWeightClause(String input) {
        boolean quoted = false;
        int markerLength = " WEIGHT ".length();
        for (int index = 0; index <= input.length() - markerLength; index++) {
            if (input.charAt(index) == '\'') {
                quoted = !quoted;
                continue;
            }
            if (!quoted && input.regionMatches(true, index, " WEIGHT ", 0, markerLength)) {
                return index;
            }
        }
        return -1;
    }

    /**
     * Truncates a string to fit within the specified byte limit in UTF-8,
     * ensuring we don't cut in the middle of a multi-byte character.
     */
    private static String truncateToBytes(String str, int maxBytes) {
        if (str.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return str;
        }

        // Binary search for the right length
        int low = 0;
        int high = str.length();
        while (low < high) {
            int mid = (low + high + 1) / 2;
            if (str.substring(0, mid).getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
                low = mid;
            } else {
                high = mid - 1;
            }
        }
        return str.substring(0, low);
    }

    private static String applyTruncation(String text) {
        try {
            String suffix;
            int truncateStart = text.indexOf(TRUNC);
            int closeIndex;
            int commaIndex;
            int maxBytes;
            while (truncateStart >= 0) {
                closeIndex = text.indexOf('>', truncateStart);
                if (closeIndex < truncateStart) {
                    break;
                }
                commaIndex = text.indexOf(',', truncateStart);
                if (commaIndex < truncateStart || commaIndex > closeIndex) {
                    break;
                }
                maxBytes = StringUtilities.i(text.substring(truncateStart + TRUNC.length(), commaIndex));
                if (maxBytes <= 0 || maxBytes > 10000) {
                    break;
                }
                suffix = text.substring(commaIndex + 1, closeIndex);
                String prefix = text.substring(0, truncateStart);
                String tail = text.substring(closeIndex + 1);
                int prefixBytes = prefix.getBytes(StandardCharsets.UTF_8).length;
                int availableForSuffix = maxBytes - prefixBytes;
                if (availableForSuffix > 0) {
                    suffix = truncateToBytes(suffix, availableForSuffix);
                } else {
                    suffix = "";
                }
                text = prefix + suffix + tail;
                truncateStart = text.indexOf(TRUNC);
            }
        } catch (NumberFormatException e) {
            printError("Truncation error: " + e.getMessage());
        }
        return text;
    }

    public String getMoveRules() {
        return moveRulesScript;
    }

    public void setMoveRules(String rules) {
        moveRulesScript = replaceOldTags(rules);
    }

    public String getRenameRules() {
        return renameRulesScript;
    }

    public void setRenameRules(String rules) {
        renameRulesScript = replaceOldTags(rules);
    }

    private static String replaceOldTags(String script) {
        if (script == null) {
            return null;
        }
        script = script.replace("%year", "%yea");
        script = script.replace("%type", "%typ");
        script = script.replace("%qual", "%qua");
        script = script.replace("%ed2k", "%ed2");
        return script;
    }

    public void loadFromOptions(Options options) {
        setRenameRules(options.getString(Options.STR_RENAME_RULES));
        setMoveRules(options.getString(Options.STR_MOVE_RULES));
        ReplacementRule.decode(illegalCharReplacements, options.getString(Options.STR_REPLACE_RULES));
    }

    public void saveToOptions(Options options) {
        options.setString(Options.STR_RENAME_RULES, renameRulesScript);
        options.setString(Options.STR_MOVE_RULES, moveRulesScript);
        options.setString(Options.STR_REPLACE_RULES, ReplacementRule.encode(illegalCharReplacements));
    }

    public File apply(Job job) {
        if (job == null || job.anidbFile == null) {
            return null;
        }

        String path = job.currentFile.getParent();
        String name = job.currentFile.getName();

        if (job.anidbFile.getAnime() != null) {
            tagValueMap = job.genMap();
            String renameResult;
            String moveResult;
            try {
                renameResult = processRulesScript(job, renameRulesScript, "rename");
                moveResult = processRulesScript(job, moveRulesScript, "move");
            } finally {
                tagValueMap = null;
            }

            if (moveResult != null) {
                String movePath = finalizeFilename(job, moveResult, true);
                if (movePath.startsWith("." + File.separator)) {
                    path += movePath.substring(1);
                } else {
                    path = movePath;
                }
            }
            if (renameResult != null) {
                name = finalizeFilename(job, renameResult, false) + "." + job.getExtension();
            }
        } else {
            return null;
        }

        String abs = path + File.separator + name;
        abs = abs.replace(File.separator + File.separator, File.separator);

        if (path.startsWith("\\\\")) {
            abs = "\\" + abs;
        }

        File f = new File(abs);

        if (AppContext.gui != null) {
            AppContext.gui.println("% New file: " + HyperlinkBuilder.formatAsName(f));
        }
        return f;
    }

    private String processRulesScript(Job job, String script, String kind) {
        if (script == null || script.isBlank()) {
            return null;
        }
        List<Section> sections = buildSections(script, job, kind);
        if (sections.isEmpty()) {
            return null;
        }
        StringBuilder result = new StringBuilder();
        sections.forEach(result::append);
        return result.toString();
    }

    private List<Section> buildSections(String script, Job job, String kind) {
        List<Section> sections = new ArrayList<>();
        boolean previousConditionPassed = true;
        String[] lines = script.split("\\R");
        for (int index = 0; index < lines.length; index++) {
            String token = lines[index].trim();
            String upperToken = upperCaseKeepingOffsets(token);
            try {
                String operation;
                if (upperToken.startsWith("DO ")) {
                    operation = token.substring(3);
                } else if (upperToken.startsWith("IF ")
                        || upperToken.startsWith("ELSE IF ") && !previousConditionPassed) {
                    int start = upperToken.startsWith("IF ") ? 3 : 8;
                    int separator = indexOfConditionSeparator(upperToken, start);
                    if (separator < 0) {
                        throw new IllegalArgumentException("Conditional rule is missing DO.");
                    }
                    previousConditionPassed = evaluateConditions(token.substring(start, separator), job);
                    if (!previousConditionPassed) {
                        continue;
                    }
                    operation = token.substring(separator + 4);
                } else if (upperToken.startsWith("ELSE DO ") && !previousConditionPassed) {
                    operation = token.substring(8);
                } else {
                    continue;
                }
                if (handleOperation(sections, operation)) {
                    break;
                }
            } catch (IllegalArgumentException exception) {
                throw new IllegalArgumentException(
                        "Invalid " + kind + " rule on line " + (index + 1) + " for " + job.currentFile.getName() + ": "
                                + exception.getMessage(),
                        exception);
            }
        }
        return sections;
    }

    private boolean handleOperation(List<Section> sections, String operation) {
        operation = stripTrailingComment(operation.trim());
        String upperOp = upperCaseKeepingOffsets(operation);
        if (upperOp.startsWith("ADD ")) {
            sections.add(new Section(operation.substring(4)));
            return false;
        }
        if (upperOp.startsWith("SET ")) {
            sections.clear();
            sections.add(new Section(operation.substring(4)));
            return false;
        }
        if (upperOp.equals("FAIL")) {
            sections.clear();
            return true;
        }
        if (upperOp.equals("FINISH")) {
            return true;
        }
        if (upperOp.startsWith("FINISH ")) {
            sections.add(new Section(operation.substring(7)));
            return true;
        }
        if (upperOp.startsWith("RETURN ")) {
            sections.clear();
            sections.add(new Section(operation.substring(7)));
            return true;
        }
        if (upperOp.startsWith("ASSUME ")) {
            try {
                if (upperOp.startsWith("ASSUME SPECIAL ")) {
                    AppContext.assumedSpecialCount =
                            StringUtilities.i(upperOp.substring(15).trim());
                } else {
                    AppContext.assumedEpisodeCount =
                            StringUtilities.i(upperOp.substring(7).trim());
                }
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("Invalid ASSUME value in " + operation, e);
            }
            return false;
        }
        if (upperOp.startsWith(TRUNC)) {
            int closeIndex = upperOp.indexOf('>');
            int commaIndex = upperOp.indexOf(',');
            if (closeIndex > 0 && commaIndex > 0 && commaIndex < closeIndex) {
                // Only the keyword is case-insensitive; the text being truncated keeps its case.
                sections.add(new Section(TRUNC + operation.substring(TRUNC.length(), closeIndex + 1)));
            } else {
                throw new IllegalArgumentException("Invalid rule element: " + operation);
            }
            return false;
        }
        sections.clear();
        throw new IllegalArgumentException("Unsupported operation after DO: " + operation);
    }

    private boolean evaluateConditions(String conditionString, Job job) {
        StringTokenizer tokenizer = new StringTokenizer(conditionString, ";");
        if (tokenizer.countTokens() < 1) {
            return false;
        }
        while (tokenizer.hasMoreTokens()) {
            String group = tokenizer.nextToken().trim();
            if (!group.isEmpty() && !evaluateConditionGroup(group, job)) {
                return false;
            }
        }
        return true;
    }

    private int findClosingParenthesis(String text, int startPosition) {
        int nestingLevel = 0;
        char currentChar;
        for (int index = startPosition; index < text.length(); index++) {
            currentChar = text.charAt(index);
            if (currentChar == '(') {
                nestingLevel++;
            } else if (currentChar == ')') {
                if (nestingLevel == 0) {
                    return index;
                }
                nestingLevel--;
            }
        }
        return -1;
    }

    private boolean evaluateConditionGroup(String conditionExpr, Job job) {
        char conditionType = Character.toUpperCase(conditionExpr.charAt(0));
        int openParenIndex = conditionExpr.indexOf('(') + 1;
        int closeParenIndex = findClosingParenthesis(conditionExpr, openParenIndex);
        if (openParenIndex < 1 || closeParenIndex < 0) {
            throw new IllegalArgumentException("Missing ( or ): " + conditionExpr);
        }

        StringTokenizer tokenizer = new StringTokenizer(conditionExpr.substring(openParenIndex, closeParenIndex), ",");
        while (tokenizer.hasMoreTokens()) {
            String testValue = tokenizer.nextToken().trim();
            if (testValue.isEmpty()) {
                continue;
            }
            boolean negated = testValue.startsWith("!");
            if (negated) {
                testValue = testValue.substring(1);
            }
            if (negated ^ evaluateSingleCondition(conditionType, testValue, job)) {
                return true;
            }
        }
        return false;
    }

    private boolean evaluateSingleCondition(char conditionType, String testValue, Job job) {
        switch (Character.toUpperCase(conditionType)) {
            case 'A': { // Anime name or ID
                try {
                    return job.anidbFile.getAnimeId() == Integer.parseInt(testValue.trim());
                } catch (NumberFormatException e) {
                    return matchesPattern(job.anidbFile.getAnime().romajiTitle, testValue)
                            || matchesPattern(job.anidbFile.getAnime().kanjiTitle, testValue)
                            || matchesPattern(job.anidbFile.getAnime().englishTitle, testValue);
                }
            }
            case 'E': // Episode
                return job.anidbFile.getEpisode() != null
                        && (matchesPattern(job.anidbFile.getEpisode().num, testValue)
                                || matchesPattern(job.anidbFile.getEpisode().eng, testValue));
            case 'C': // Codec
                return testValue.equalsIgnoreCase(job.anidbFile.getVideoCodec())
                        || containsIgnoreCase(job.anidbFile.getAudioCodec(), testValue);
            case 'Q': // Quality
                return testValue.equalsIgnoreCase(job.anidbFile.getQuality());
            case 'R': // Rip source
                return testValue.equalsIgnoreCase(job.anidbFile.getRipSource());
            case 'T': // Type
                return testValue.equalsIgnoreCase(job.anidbFile.getAnime().type);
            case 'G': { // Group name or ID
                if (job.anidbFile.getGroupId() == 0) {
                    return testValue.equalsIgnoreCase("unknown");
                }
                try {
                    return job.anidbFile.getGroupId() == Integer.parseInt(testValue.trim());
                } catch (NumberFormatException e) {
                    /* Expected when testValue is a group name */
                }
                return job.anidbFile.getGroup() != null
                        && (testValue.equalsIgnoreCase(job.anidbFile.getGroup().name)
                                || testValue.equalsIgnoreCase(job.anidbFile.getGroup().shortName));
            }
            case 'Y': // Year
                return job.anidbFile.inYear(testValue);
            case 'D': // Dub language
                return containsIgnoreCase(job.anidbFile.getDubLanguage(), testValue);
            case 'S': // Sub language
                return containsIgnoreCase(job.anidbFile.getSubLanguage(), testValue);
            case 'X': // Episode count
                return testValue.equals("" + job.anidbFile.getAnime().episodeCount);
            case 'P': // Path
                return matchesPattern(job.currentFile.getAbsolutePath(), testValue);
            case 'N': // Genre/category
                return containsIgnoreCase(job.anidbFile.getAnime().categories, testValue);
            case 'I': { // Is tag defined
                String tagValue = tagValueMap.get(testValue);
                return tagValue != null && !tagValue.isEmpty();
            }
            case 'U': { // Tags are unequal
                String[] comparison = testValue.split(":", 2);
                if (comparison.length == 2) {
                    return tagValueMap.containsKey(comparison[0])
                            && tagValueMap.containsKey(comparison[1])
                            && !tagValueMap.get(comparison[0]).equals(tagValueMap.get(comparison[1]));
                }
                printError("Invalid data in test: U(" + testValue + ")");
                return false;
            }
            case 'L': { // Tags are equal (Like)
                String[] comparison = testValue.split(":", 2);
                if (comparison.length == 2) {
                    return tagValueMap.containsKey(comparison[0])
                            && tagValueMap.containsKey(comparison[1])
                            && tagValueMap.get(comparison[0]).equals(tagValueMap.get(comparison[1]));
                }
                printError("Invalid data in test: L(" + testValue + ")");
                return false;
            }
            case 'Z': { // Tag matches regex
                String[] comparison = testValue.split(":", 2);
                if (comparison.length == 2) {
                    return tagValueMap.containsKey(comparison[0])
                            && matchesPattern(tagValueMap.get(comparison[0]), comparison[1]);
                }
                printError("Invalid data in test: Z(" + testValue + ")");
                return false;
            }

            default:
                return false;
        }
    }

    private String finalizeFilename(Job job, String filename, boolean allowDriveLetter) {
        // Separators typed in the rule survive the replacements below, which only clean tag values. '/' separates
        // directories on every platform; the only colon a path may keep is a drive letter's.
        filename = filename.replace('/', '\1').replace(File.separatorChar, '\1');
        if (allowDriveLetter
                && filename.length() > 1
                && Character.isLetter(filename.charAt(0))
                && filename.charAt(1) == ':') {
            filename = filename.charAt(0) + "\2" + filename.substring(2);
        }
        filename = applyTruncation(job.convert(filename));
        filename = applyReplacements(filename, illegalCharReplacements);
        filename = filename.replace('\1', File.separatorChar).replace('\2', ':');
        if (filename.endsWith("_")) {
            filename = filename.substring(0, filename.length() - 1);
            filename = filename.replace(' ', '_');
        }
        return filename;
    }
}

/**
 * Represents a section of a parsed rename/move rule with optional weight and max length.
 */
class Section {
    String content;
    float weight = 1.0f;
    int maxLength = 255;

    Section(String input) {
        Rules.WeightClause weightClause;
        try {
            weightClause = Rules.parseWeightClause(input);
        } catch (IllegalArgumentException exception) {
            // Older versions ignored malformed trailing WEIGHT clauses; keep legacy scripts renaming.
            weightClause = null;
            input = input.substring(0, Rules.findWeightClause(input));
        }
        if (weightClause != null) {
            content = input.substring(0, weightClause.startIndex());
            weight = weightClause.weight();
            maxLength = weightClause.maxLength();
        } else {
            content = input;
        }
        int quoteStart = content.indexOf('\'');
        int quoteEnd = content.lastIndexOf('\'');
        if (quoteStart >= 0 && quoteEnd > quoteStart) {
            content = content.substring(quoteStart + 1, quoteEnd);
        }
        int commentIndex = content.indexOf("//");
        if (commentIndex > 0) {
            content = content.substring(0, commentIndex);
        }
    }

    public String toString() {
        return content;
    }
}
