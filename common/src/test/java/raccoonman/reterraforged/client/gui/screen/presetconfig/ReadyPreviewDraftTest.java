package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;

/**
 * The READY layer a pane shows before RTF's tile of its frame: awaited from the request on, shown at most once and only for the
 * request on hand, replaced by the frame; and its map pixels, which leave the ground the result does not own to the tile.
 */
class ReadyPreviewDraftTest {
	private static final int SIZE = 10;
	private static final int OUTLINE = 0xFF40FFFF;

	@Test
	void aReadyViewIsAwaitedFromItsRequestUntilItsFrameIsShown() {
		var draft = new ReadyPreviewDraft("test");
		assertFalse(draft.waiting(), "nothing is awaited before a request");
		draft.request(1, true);
		assertTrue(draft.waiting(), "the pane says it is refining as soon as the frame of a READY view is asked for");
		assertTrue(draft.accepts(1), "the request's draft may go on display");
		assertFalse(draft.showing());
		draft.show(1);
		assertTrue(draft.showing(), "the draft stands in for the frame");
		assertFalse(draft.accepts(1), "a request shows one draft");
		assertTrue(draft.waiting(), "the draft is not the frame");
		assertTrue(draft.framed(1), "the frame learns that the draft was on display, and keeps its READY copy");
		assertFalse(draft.waiting(), "the frame ends the wait");
		assertFalse(draft.showing(), "and takes the draft's place");
	}

	@Test
	void aViewThatDrawsNoReadyResultHasNoDraftAndNoWait() {
		var draft = new ReadyPreviewDraft("test");
		draft.request(1, false);
		assertFalse(draft.waiting());
		assertFalse(draft.accepts(1));
		assertFalse(draft.framed(1));
	}

	@Test
	void onlyTheLatestRequestShowsItsDraftOrEndsTheWait() {
		var draft = new ReadyPreviewDraft("test");
		draft.request(1, true);
		draft.show(1);
		draft.request(2, true);
		assertFalse(draft.showing(), "the older draft no longer stands for the view");
		assertFalse(draft.accepts(1), "nor may it go on display again");
		assertTrue(draft.accepts(2));
		assertFalse(draft.framed(1), "a frame of the older request did not follow a draft of the newer one");
		assertTrue(draft.waiting(), "and leaves the newer request awaited");
		draft.request(3, false);
		assertFalse(draft.waiting(), "a later view without a READY result awaits nothing");
		assertFalse(draft.accepts(2));
	}

	@Test
	void aFrameThatArrivesFirstLeavesNoRoomForItsDraft() {
		var draft = new ReadyPreviewDraft("test");
		draft.request(1, true);
		assertFalse(draft.framed(1), "no draft was shown");
		assertFalse(draft.accepts(1), "a draft that comes after its frame stays off the screen");
		assertFalse(draft.waiting());
	}

	@Test
	void aFailedFrameEndsTheWait() {
		var draft = new ReadyPreviewDraft("test");
		draft.request(1, true);
		draft.show(1);
		draft.failed(2);
		assertTrue(draft.waiting(), "another request's failure changes nothing");
		draft.failed(1);
		assertFalse(draft.waiting(), "the pane stops saying it is refining");
		assertFalse(draft.showing());
		assertFalse(draft.accepts(1));
	}

	@Test
	void theMapDraftLeavesGroundTheResultDoesNotOwnToTheTile() {
		int[] colors = new int[SIZE * SIZE];
		boolean[] owned = new boolean[SIZE * SIZE];
		float[] water = new float[SIZE * SIZE];
		// Inside the edge, columns 3 to 6 are owned and 2 and 7 are not; column 4 carries a READY colour, (5, 5) is under water, and
		// columns 3 and 6 are the outline.
		for (int z = 0; z < SIZE; z++) {
			for (int x = 3; x <= 6; x++) owned[z * SIZE + x] = true;
			colors[z * SIZE + 4] = 0xFF123456;
		}
		water[5 * SIZE + 5] = 1.0F;
		var marks = new RealisticMarks(SIZE, water, owned);
		int[] none = new int[SIZE * SIZE];
		java.util.Arrays.fill(none, Round6Contracts.NO_Y);
		var facts = new ReadyPreviewFacts.Grid(RenderMode.FLUVIAL_LANDFORM, SIZE, new PreviewProjection.Identity("hash", 1L, "hash"), colors,
			none, none, new float[SIZE * SIZE], new int[SIZE * SIZE]);
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				int pixel = ReadyPreviewDraft.mapPixel(x, z, SIZE, facts, marks, OUTLINE);
				int bare = ReadyPreviewDraft.mapPixel(x, z, SIZE, null, null, OUTLINE);
				String at = " at " + x + ", " + z;
				if (x < 2 || z < 2 || x >= SIZE - 2 || z >= SIZE - 2) {
					assertEquals(0xFF000000, pixel, "the frame's black edge" + at);
					assertEquals(0xFF000000, bare, "with or without READY data" + at);
					continue;
				}
				assertEquals(ReadyPreviewDraft.NONE, bare, "without READY data the tile draws everything" + at);
				int expected;
				if (marks.outline(x, z)) expected = OUTLINE;
				else if (x == 4) expected = 0xFF123456;
				else if (x == 5 && z == 5) expected = RenderMode.waterColor();
				else if (owned[z * SIZE + x]) expected = ReadyPreviewDraft.LAND;
				else expected = ReadyPreviewDraft.NONE;
				assertEquals(expected, pixel, "READY colour, then owned ground and water, the outline over both, and nothing unowned" + at);
			}
		}
		assertEquals(ReadyPreviewDraft.LAND, ReadyPreviewDraft.mapPixel(4, 3, SIZE, null, marks, OUTLINE),
			"a view without READY colours shows the owned ground");
		assertEquals(ReadyPreviewDraft.NONE, ReadyPreviewDraft.mapPixel(2, 3, SIZE, facts, marks, OUTLINE), "and leaves the rest to the tile");
	}
}
