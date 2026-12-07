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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.desktop.QuitResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class WebAOMQuitTest {
    private final List<String> steps = new ArrayList<>();

    @Test
    void quittingFromTheMenuSavesAndClosesAsTheCloseButtonDoes() {
        ApplicationCloser closer = closer(() -> steps.add("save and close"));
        RecordingResponse response = new RecordingResponse();

        closer.quitHandler().handleQuitRequestWith(null, response);

        assertEquals(List.of("save and close", "stop appearance monitor"), steps);
        assertEquals(List.of("perform"), response.answers);
    }

    @Test
    void cancellingAtTheSavePromptCancelsTheQuitAndKeepsFollowingTheSystemAppearance() {
        ApplicationCloser closer = closer(() -> !steps.add("cancelled at the save prompt"));
        RecordingResponse response = new RecordingResponse();

        closer.quitHandler().handleQuitRequestWith(null, response);

        assertEquals(List.of("cancelled at the save prompt"), steps);
        assertEquals(List.of("cancel"), response.answers);
    }

    @Test
    void aShutdownThatFailsStillAnswersTheQuitRequestAndLetsTheUserTryAgain() {
        boolean[] fail = {true};
        ApplicationCloser closer = closer(() -> {
            if (fail[0]) {
                throw new IllegalStateException("the options could not be read");
            }
            return steps.add("save and close");
        });
        RecordingResponse first = new RecordingResponse();

        assertThrows(IllegalStateException.class, () -> closer.quitHandler().handleQuitRequestWith(null, first));
        assertEquals(List.of("cancel"), first.answers);

        fail[0] = false;
        assertTrue(closer.close());
        assertEquals(List.of("save and close", "stop appearance monitor"), steps);
    }

    @Test
    void aQuitAskedWhileTheSavePromptIsOpenIsCancelledAndThePromptDecides() {
        RecordingResponse nested = new RecordingResponse();
        ApplicationCloser[] closer = new ApplicationCloser[1];
        closer[0] = closer(() -> {
            steps.add("save prompt open");
            closer[0].quitHandler().handleQuitRequestWith(null, nested);
            return steps.add("saved");
        });

        assertTrue(closer[0].close());

        assertEquals(List.of("cancel"), nested.answers);
        assertEquals(List.of("save prompt open", "saved", "stop appearance monitor"), steps);
    }

    @Test
    void closingAgainAfterTheApplicationClosedDoesNotSaveOrPromptAgain() {
        ApplicationCloser closer = closer(() -> steps.add("save and close"));
        RecordingResponse response = new RecordingResponse();
        closer.quitHandler().handleQuitRequestWith(null, response);

        // With apple.eawt.quitStrategy=CLOSE_ALL_WINDOWS, performQuit() closes the window afterwards.
        assertTrue(closer.close());

        assertEquals(List.of("save and close", "stop appearance monitor"), steps);
    }

    @Test
    void cancellingAtTheCloseButtonsSavePromptLeavesTheWindowOpenAndLaterClosesWork() {
        boolean[] cancel = {true};
        ApplicationCloser closer = closer(() -> !cancel[0] && steps.add("save and close"));

        assertFalse(closer.close());
        cancel[0] = false;
        assertTrue(closer.close());

        assertEquals(List.of("save and close", "stop appearance monitor"), steps);
    }

    private ApplicationCloser closer(BooleanSupplier shutdown) {
        return new ApplicationCloser(shutdown, () -> steps.add("stop appearance monitor"));
    }

    private static final class RecordingResponse implements QuitResponse {
        private final List<String> answers = new ArrayList<>();

        @Override
        public void performQuit() {
            answers.add("perform");
        }

        @Override
        public void cancelQuit() {
            answers.add("cancel");
        }
    }
}
