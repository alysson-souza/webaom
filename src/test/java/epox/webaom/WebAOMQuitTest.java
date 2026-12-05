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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.desktop.QuitHandler;
import java.awt.desktop.QuitResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class WebAOMQuitTest {

    @Test
    void quittingFromTheMenuSavesAndClosesAsTheCloseButtonDoes() {
        List<String> steps = new ArrayList<>();
        RecordingResponse response = new RecordingResponse();
        QuitHandler handler = WebAOM.quitHandler(() -> WebAOM.closeApplication(
                () -> steps.add("save and close") || true, () -> steps.add("stop appearance monitor")));

        handler.handleQuitRequestWith(null, response);

        assertEquals(List.of("save and close", "stop appearance monitor"), steps);
        assertTrue(response.performed);
        assertFalse(response.cancelled);
    }

    @Test
    void cancellingAtTheSavePromptCancelsTheQuitAndKeepsFollowingTheSystemAppearance() {
        List<String> steps = new ArrayList<>();
        RecordingResponse response = new RecordingResponse();
        QuitHandler handler = WebAOM.quitHandler(() -> WebAOM.closeApplication(
                () -> !steps.add("cancelled at the save prompt"), () -> steps.add("stop appearance monitor")));

        handler.handleQuitRequestWith(null, response);

        assertEquals(List.of("cancelled at the save prompt"), steps);
        assertTrue(response.cancelled);
        assertFalse(response.performed);
    }

    private static final class RecordingResponse implements QuitResponse {
        private boolean performed;
        private boolean cancelled;

        @Override
        public void performQuit() {
            performed = true;
        }

        @Override
        public void cancelQuit() {
            cancelled = true;
        }
    }
}
