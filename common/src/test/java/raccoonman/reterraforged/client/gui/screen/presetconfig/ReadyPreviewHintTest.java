package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Where the note of a coarse view goes: the upper left corner of a map, below a notice and never over the keys at its bottom. */
class ReadyPreviewHintTest {
	private static final int NOTE_WIDTH = 37, NOTE_HEIGHT = 13;

	@Test
	void theNoteSitsInTheUpperLeftCornerBelowANotice() {
		assertEquals(new StepAside.Box(9, 86, 9 + NOTE_WIDTH, 86 + NOTE_HEIGHT), ReadyPreviewHint.place(6, 83, 94, 83 + 94, NOTE_WIDTH, NOTE_HEIGHT));
		assertEquals(new StepAside.Box(9, 102, 9 + NOTE_WIDTH, 102 + NOTE_HEIGHT), ReadyPreviewHint.place(6, 99, 94, 83 + 94, NOTE_WIDTH, NOTE_HEIGHT));
	}

	@Test
	void theNoteNeverReachesTheKeys() {
		for (int height = 20; height <= 200; height += 3) {
			for (int key = 0; key <= height; key += 5) {
				var placed = ReadyPreviewHint.place(0, 0, 120, height - key, NOTE_WIDTH, NOTE_HEIGHT);
				if (placed == null) assertTrue(height - key < NOTE_HEIGHT + 2 * PreviewKeys.MARGIN, "left out only without room");
				else assertTrue(placed.bottom() < height - key, "a " + height + " pixel map with keys " + key + " high: the note ends above them");
			}
		}
		assertNull(ReadyPreviewHint.place(0, 0, NOTE_WIDTH + 5, 94, NOTE_WIDTH, NOTE_HEIGHT), "too narrow");
	}
}
