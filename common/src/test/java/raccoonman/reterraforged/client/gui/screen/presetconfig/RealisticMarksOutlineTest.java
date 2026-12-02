package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

class RealisticMarksOutlineTest {
	@Test
	void aFrameInsideAnIslandHasNoOutline() {
		boolean[] owned = new boolean[9];
		Arrays.fill(owned, true);
		var marks = new RealisticMarks(3, new boolean[9], owned);
		for (int z = 0; z < 3; z++) {
			for (int x = 0; x < 3; x++) {
				assertFalse(marks.outline(x, z), "frame edge is not an island edge");
			}
		}
		assertFalse(new RealisticMarks(1, new boolean[1], new boolean[] {true}).outline(0, 0));
	}

	@Test
	void anInFrameUnownedNeighbourCanOutlineAnEdgePixel() {
		var marks = new RealisticMarks(3, new boolean[9], new boolean[] {
			true, false, true,
			true, true, true,
			true, true, true
		});
		assertTrue(marks.outline(0, 0));
		assertTrue(marks.outline(2, 0));
		assertTrue(marks.outline(1, 1));
		assertFalse(marks.outline(1, 0), "unowned pixels are not outlines");
		assertFalse(marks.outline(0, 2));
	}
}
