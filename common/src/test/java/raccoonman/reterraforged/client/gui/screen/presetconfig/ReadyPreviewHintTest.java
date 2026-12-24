package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Where the refining note goes: the lower right corner of a preview, above the corner keys when they are drawn, never over them. */
class ReadyPreviewHintTest {
	// A note of 37 by 11 pixels, as "Refining" is at a GUI scale of 4.
	private static final int NOTE_WIDTH = 37, NOTE_HEIGHT = 11;

	@Test
	void withoutKeysTheNoteSitsInTheLowerRightCorner() {
		var box = ReadyPreviewHint.place(6, 83, 94, 94, 83 + 94, NOTE_WIDTH, NOTE_HEIGHT);
		assertNotNull(box, "the note fits a 94 pixel preview");
		assertEquals(new ReadyPreviewHint.Box(6 + 94 - 2 - NOTE_WIDTH, 83 + 94 - 2 - NOTE_HEIGHT, 6 + 94 - 2, 83 + 94 - 2), box,
			"two pixels in from the right edge and the bottom");
	}

	@Test
	void theNoteNeverCoversTheCornerKeys() {
		// The uncomputed key of a 94 pixel preview at 1920x1080 spans almost its whole width, 13 pixels from its bottom.
		int keyTop = 83 + 94 - 2 - 11;
		var box = ReadyPreviewHint.place(6, 83, 94, 94, keyTop, NOTE_WIDTH, NOTE_HEIGHT);
		assertNotNull(box, "there is room above the key");
		assertEquals(keyTop - 2, box.bottom(), "the note sits two pixels above the key");
		assertEquals(6 + 94 - 2, box.right(), "and keeps to the right edge");
		for (int height = 20; height <= 200; height += 3) {
			for (int key = 0; key <= height; key += 5) {
				var placed = ReadyPreviewHint.place(0, 0, 120, height, height - key, NOTE_WIDTH, NOTE_HEIGHT);
				if (placed == null) continue;
				assertTrue(placed.bottom() <= height - key, "a " + height + " pixel preview with keys " + key + " high: the note ends above them");
				assertTrue(placed.top() >= 2, "and stays inside the preview");
			}
		}
	}

	@Test
	void aNoteThatDoesNotFitIsLeftOut() {
		assertNull(ReadyPreviewHint.place(0, 0, NOTE_WIDTH + 3, 94, 94, NOTE_WIDTH, NOTE_HEIGHT), "too narrow");
		assertNull(ReadyPreviewHint.place(0, 0, 94, 94, NOTE_HEIGHT + 3, NOTE_WIDTH, NOTE_HEIGHT), "the keys leave no room above them");
	}
}
