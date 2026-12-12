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

package epox.webaom.cli;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/** Runs every rule example in README.md through the same validation as {@code rules check}. */
class ReadmeRuleExamplesTest {
    private static final Path README = Path.of("README.md");
    private static final String RULES_HEADING = "### File renaming rules";
    private static final String FENCE = "```";

    /** One example: the README line that introduced it, and its rule lines. */
    private record Example(String label, String section, List<String> lines) {}

    @TestFactory
    Stream<DynamicTest> everyReadmeRuleExamplePassesRulesCheck() throws IOException {
        List<Example> examples = readExamples();
        assertFalse(examples.isEmpty(), "README.md has no rule examples under '" + RULES_HEADING + "'");

        return examples.stream()
                .map(example -> DynamicTest.dynamicTest(example.label(), () -> {
                    String rules = String.join(System.lineSeparator(), example.lines());
                    RuleDocument document = assertDoesNotThrow(
                            () -> RuleDocument.parse("[" + example.section() + "]\n" + rules + "\n"),
                            "rules check rejects the README example '" + example.label() + "'");

                    String parsed = example.section().equals("move") ? document.moveRules() : document.renameRules();
                    assertEquals(rules, parsed);
                }));
    }

    private static List<Example> readExamples() throws IOException {
        List<String> readme = Files.readAllLines(README, StandardCharsets.UTF_8);
        int start = readme.indexOf(RULES_HEADING);
        assertFalse(start < 0, "README.md has no '" + RULES_HEADING + "' section");

        List<Example> examples = new ArrayList<>();
        String label = RULES_HEADING;
        for (int index = start + 1; index < readme.size(); index++) {
            String line = readme.get(index);
            if (line.startsWith("## ") || line.startsWith("### ")) {
                break;
            }
            // Only unlabelled fences hold rules; shell or other examples carry a language tag.
            if (line.equals(FENCE)) {
                List<String> rules = new ArrayList<>();
                for (index++; index < readme.size() && !readme.get(index).equals(FENCE); index++) {
                    rules.add(readme.get(index).trim());
                }
                String section = label.toLowerCase().contains("move") ? "move" : "rename";
                examples.add(new Example(label, section, rules));
            } else if (!line.isBlank()) {
                label = line;
            }
        }
        return examples;
    }
}
