package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.UncomputedShade;
import raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/** The picture of a map tile: ground, landmass states, borders, the selection ring and rivers. */
class HydrologyMapRasterTest {
	private static final int S = HydrologyMapRaster.TEXELS_PER_SAMPLE;
	private static final String A = "a1" + "0".repeat(30);
	private static final String B = "b2" + "0".repeat(30);

	// Two landmasses side by side in samples 10..11 and 12..13 of row 20, sea elsewhere, row 0 unexplored, (5, 5) unowned land.
	private static HydrologyMapTile tile(HydrologySnapshot.State a, HydrologySnapshot.State b) {
		int side = HydrologyLimits.TILE_SIDE;
		byte[] samples = new byte[side * side];
		java.util.Arrays.fill(samples, (byte) HydrologyMapTile.SEA);
		for (int x = 0; x < side; x++) samples[x] = (byte) HydrologyMapTile.UNKNOWN;
		samples[5 * side + 5] = (byte) HydrologyMapTile.LAND_UNKNOWN_OWNER;
		samples[20 * side + 10] = samples[20 * side + 11] = (byte) HydrologyMapTile.FIRST_OWNER;
		samples[20 * side + 12] = samples[20 * side + 13] = (byte) (HydrologyMapTile.FIRST_OWNER + 1);
		return new HydrologyMapTile(new HydrologyMapTile.Key(0, 0), 1, true, samples,
			List.of(new HydrologyMapTile.Owner(A, a), new HydrologyMapTile.Owner(B, b)));
	}

	private static int at(int[] pixels, int x, int z) {
		return pixels[z * HydrologyMapRaster.SIZE + x];
	}

	@Test
	void groundAndStatesHaveTheirColours() {
		int[] pixels = HydrologyMapRaster.paint(tile(HydrologySnapshot.State.READY, HydrologySnapshot.State.REFUSED), null, null);
		assertEquals(HydrologyPalette.SEA, at(pixels, 40 * S + 3, 40 * S + 3));
		assertEquals(HydrologyPalette.UNKNOWN_DOT, at(pixels, 0, 0), "unexplored ground carries its dots");
		assertEquals(HydrologyPalette.UNKNOWN, at(pixels, 1, 1));
		assertEquals(HydrologyPalette.LAND_UNKNOWN_OWNER, at(pixels, 5 * S + 5, 5 * S + 5));
		assertEquals(HydrologyPalette.state(HydrologySnapshot.State.READY), at(pixels, 10 * S + 5, 20 * S + 5));
		assertEquals(HydrologyPalette.state(HydrologySnapshot.State.REFUSED), at(pixels, 13 * S + 6, 20 * S + 5));
		assertEquals(HydrologyPalette.stateMark(HydrologySnapshot.State.REFUSED), at(pixels, 13 * S + 4, 20 * S + 4), "a refusal carries its hatch on the map");
	}

	@Test
	void theMapUsesTheDesignsQuietColours() {
		assertEquals(0xFF56A35E, HydrologyPalette.state(HydrologySnapshot.State.READY));
		assertEquals(0xFF348594, HydrologyPalette.state(HydrologySnapshot.State.QUICK_HYDROLOGY));
		assertEquals(0xFFE6B345, HydrologyPalette.state(HydrologySnapshot.State.COMPUTING));
		assertEquals(0xFF629EE0, HydrologyPalette.state(HydrologySnapshot.State.QUEUED));
		assertEquals(0xFFAA9976, HydrologyPalette.state(HydrologySnapshot.State.UNCOMPUTED));
		assertEquals(0xFFB85442, HydrologyPalette.state(HydrologySnapshot.State.REFUSED));
		assertEquals(0xFFB562C7, HydrologyPalette.state(HydrologySnapshot.State.DAMAGED));
		assertEquals(0xFF787E87, HydrologyPalette.state(HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE));
		assertEquals(0xFF5E574A, HydrologyPalette.LAND_UNKNOWN_OWNER);
		assertEquals(0xFF1C2F45, HydrologyPalette.SEA);
		assertEquals(0xFF121417, HydrologyPalette.UNKNOWN);
		assertEquals(0xFF23272E, HydrologyPalette.UNKNOWN_DOT);
	}

	// The texels of a 4 x 4 block that a state draws in its mark colour.
	private static List<String> marks(HydrologySnapshot.State state) {
		List<String> marks = new ArrayList<>();
		for (int tz = 0; tz < 4; tz++) {
			for (int tx = 0; tx < 4; tx++) {
				int texel = HydrologyMapRaster.stateTexel(state, tx, tz);
				if (texel != HydrologyPalette.state(state)) marks.add(tx + "," + tz);
			}
		}
		return marks;
	}

	@Test
	void refusedDamagedAndUnavailableLandCarryTexturesBesideTheirHues() {
		HydrologySnapshot.State refused = HydrologySnapshot.State.REFUSED;
		assertEquals(List.of("0,0", "1,1", "2,2", "3,3"), marks(refused), "a refusal hatches against the uncomputed grain");
		assertEquals(0xFF8C3C2E, HydrologyMapRaster.stateTexel(refused, 5, 1));
		assertEquals(0xFF8C3C2E, HydrologyMapRaster.stateTexel(refused, -3, 1), "the hatch runs on across negative texels");
		assertEquals(HydrologyPalette.state(refused), HydrologyMapRaster.stateTexel(refused, 1, 3));
		HydrologySnapshot.State damaged = HydrologySnapshot.State.DAMAGED;
		assertEquals(List.of("0,0"), marks(damaged), "damage is a grid of bright dots");
		assertEquals(0xFFE0A4F0, HydrologyMapRaster.stateTexel(damaged, 8, 4));
		assertEquals(HydrologyPalette.state(damaged), HydrologyMapRaster.stateTexel(damaged, 8, 5));
		HydrologySnapshot.State unavailable = HydrologySnapshot.State.TEMPORARILY_UNAVAILABLE;
		assertEquals(List.of("0,0", "1,0", "2,0", "3,0", "0,2", "1,2", "2,2", "3,2"), marks(unavailable), "unavailable land is ruled across");
		assertEquals(0xFF666B73, HydrologyMapRaster.stateTexel(unavailable, 3, 6));
		assertEquals(HydrologyPalette.state(unavailable), HydrologyMapRaster.stateTexel(unavailable, 3, 7));
		// The uncomputed hatch runs the other way: its line through (0, 0) also crosses (3, 1), which the refusal leaves plain.
		int hatch = HydrologyMapRaster.stateTexel(HydrologySnapshot.State.UNCOMPUTED, 0, 0);
		assertEquals(hatch, HydrologyMapRaster.stateTexel(HydrologySnapshot.State.UNCOMPUTED, 3, 1));
		assertEquals(HydrologyPalette.state(refused), HydrologyMapRaster.stateTexel(refused, 3, 1));
		for (HydrologySnapshot.State solid : List.of(HydrologySnapshot.State.READY, HydrologySnapshot.State.QUICK_HYDROLOGY, HydrologySnapshot.State.COMPUTING,
			HydrologySnapshot.State.QUEUED)) {
			assertEquals(List.of(), marks(solid), solid + " is flat");
		}
		assertNotEquals(marks(refused), marks(damaged));
		assertNotEquals(marks(refused), marks(unavailable));
	}

	@Test
	void landThatIsNotComputedKeepsTheEditorsMark() {
		int[] pixels = HydrologyMapRaster.paint(tile(HydrologySnapshot.State.UNCOMPUTED, HydrologySnapshot.State.READY), null, null);
		int base = HydrologyPalette.state(HydrologySnapshot.State.UNCOMPUTED);
		for (int x = 10 * S + 2; x < 10 * S + 10; x++) {
			assertEquals(UncomputedShade.apply(base, x, 20 * S + 4), at(pixels, x, 20 * S + 4), "hatched like the editor");
		}
		assertEquals(UncomputedShade.apply(base, 1, 2), HydrologyMapRaster.stateTexel(HydrologySnapshot.State.UNCOMPUTED, 1, 2), "the legend shares the rule");
		assertNotEquals(base, UncomputedShade.apply(base, 0, 0));
	}

	@Test
	void neighboursAreParted() {
		int[] pixels = HydrologyMapRaster.paint(tile(HydrologySnapshot.State.READY, HydrologySnapshot.State.READY), null, null);
		int ready = HydrologyPalette.state(HydrologySnapshot.State.READY);
		assertEquals(HydrologyMapRaster.darker(ready), at(pixels, 12 * S - 1, 20 * S + 5), "A's last texel column before B");
		assertEquals(HydrologyMapRaster.darker(ready), at(pixels, 12 * S, 20 * S + 5), "B's first texel column after A");
		assertEquals(ready, at(pixels, 11 * S - 1, 20 * S + 5), "no line inside one landmass");
		assertEquals(ready, at(pixels, 10 * S, 20 * S + 5), "nor against the sea");
	}

	@Test
	void theSelectionIsRingedOnItsOuterEdgeOnly() {
		int[] pixels = HydrologyMapRaster.paint(tile(HydrologySnapshot.State.READY, HydrologySnapshot.State.QUEUED), null, A);
		for (int i = 0; i < HydrologyMapRaster.SELECTION_EDGE; i++) {
			assertEquals(HydrologyPalette.SELECTED_EDGE, at(pixels, 10 * S + i, 20 * S + 5));
			assertEquals(HydrologyPalette.SELECTED_EDGE, at(pixels, 12 * S - 1 - i, 20 * S + 5));
			assertEquals(HydrologyPalette.SELECTED_EDGE, at(pixels, 10 * S + 5, 20 * S + i));
		}
		assertEquals(HydrologyPalette.state(HydrologySnapshot.State.READY), at(pixels, 11 * S, 20 * S + 5), "inside stays its colour");
		assertEquals(HydrologyMapRaster.darker(HydrologyPalette.state(HydrologySnapshot.State.QUEUED)), at(pixels, 12 * S, 20 * S + 5), "B is not ringed");
	}

	// One sample of A at the east end of row 20 in tile (0, 0), and its run on at the west end of the same row in tile (1, 0),
	// where the owners are listed in another order. The ring goes round the whole landmass, not along the seam.
	@Test
	void theSelectionRingRunsOnAcrossATileSeam() {
		int side = HydrologyLimits.TILE_SIDE;
		HydrologySnapshot.State ready = HydrologySnapshot.State.READY;
		byte[] west = new byte[side * side], east = new byte[side * side], other = new byte[side * side];
		java.util.Arrays.fill(west, (byte) HydrologyMapTile.SEA);
		java.util.Arrays.fill(east, (byte) HydrologyMapTile.SEA);
		java.util.Arrays.fill(other, (byte) HydrologyMapTile.SEA);
		west[20 * side + side - 1] = (byte) HydrologyMapTile.FIRST_OWNER;
		east[20 * side] = (byte) (HydrologyMapTile.FIRST_OWNER + 1);
		other[20 * side] = (byte) HydrologyMapTile.FIRST_OWNER;
		List<HydrologyMapTile.Owner> owners = List.of(new HydrologyMapTile.Owner(B, ready), new HydrologyMapTile.Owner(A, ready));
		HydrologyMapTile left = new HydrologyMapTile(new HydrologyMapTile.Key(0, 0), 1, true, west, List.of(new HydrologyMapTile.Owner(A, ready)));
		HydrologyMapTile right = new HydrologyMapTile(new HydrologyMapTile.Key(1, 0), 1, true, east, owners);
		HydrologyMapTile rightOfB = new HydrologyMapTile(new HydrologyMapTile.Key(1, 0), 1, true, other, owners);
		int seam = HydrologyMapRaster.SIZE - 1, row = 20 * S + 5, flat = HydrologyPalette.state(ready);

		int[] alone = HydrologyMapRaster.paint(left, null, A);
		int[] joined = HydrologyMapRaster.paint(left, null, A, new HydrologyMapRaster.Around(null, right, null, null));
		int[] beside = HydrologyMapRaster.paint(left, null, A, new HydrologyMapRaster.Around(null, rightOfB, null, null));
		int[] eastSide = HydrologyMapRaster.paint(right, null, A, new HydrologyMapRaster.Around(left, null, null, null));
		for (int i = 0; i < HydrologyMapRaster.SELECTION_EDGE; i++) {
			assertEquals(HydrologyPalette.SELECTED_EDGE, at(alone, seam - i, row), "with nothing loaded beyond, the ring closes at the seam");
			assertEquals(flat, at(joined, seam - i, row), "no ring along the seam inside the landmass");
			assertEquals(flat, at(eastSide, i, row), "on either side of it");
			assertEquals(HydrologyPalette.SELECTED_EDGE, at(beside, seam - i, row), "another landmass across the seam still parts them");
			assertEquals(HydrologyPalette.SELECTED_EDGE, at(joined, (side - 1) * S + i, row), "the outer edge keeps its ring");
			assertEquals(HydrologyPalette.SELECTED_EDGE, at(joined, seam - 5, 20 * S + i), "and so do its top and bottom");
			assertEquals(HydrologyPalette.SELECTED_EDGE, at(eastSide, S - 1 - i, row), "as on the east tile");
		}
	}

	@Test
	void riversAreDrawnOverTheGroundByKindAndOrder() {
		HydrologyMapTile tile = tile(HydrologySnapshot.State.READY, HydrologySnapshot.State.READY);
		int blocks = HydrologyMapRaster.BLOCKS_PER_TEXEL;
		HydrologyRiverTile river = new HydrologyRiverTile(tile.key(), HydrologyRiverTile.Detail.AVAILABLE, List.of(
			new HydrologyRiverTile.Segment(100 * blocks, 300 * blocks, 140 * blocks, 300 * blocks, 3, HydrologyRiverTile.RiverKind.ACTIVE),
			new HydrologyRiverTile.Segment(100 * blocks, 500 * blocks, 100 * blocks, 540 * blocks, 0, HydrologyRiverTile.RiverKind.OXBOW)));
		int[] pixels = HydrologyMapRaster.paint(tile, river, null);
		int active = HydrologyPalette.river(HydrologyRiverTile.RiverKind.ACTIVE);
		for (int x = 100; x <= 140; x++) {
			assertEquals(active, at(pixels, x, 299), "a main stem is three texels wide");
			assertEquals(active, at(pixels, x, 300));
			assertEquals(active, at(pixels, x, 301));
		}
		assertEquals(HydrologyPalette.SEA, at(pixels, 120, 303));
		for (int z = 500; z <= 540; z++) {
			assertEquals(HydrologyPalette.river(HydrologyRiverTile.RiverKind.OXBOW), at(pixels, 100, z));
		}
		assertEquals(HydrologyPalette.SEA, at(pixels, 101, 520), "a branch of order 0 is one texel wide");
	}

	@Test
	void theFixtureTilePaintsWithoutLeavingAnyTexelUnset() {
		RecordingHook hook = new RecordingHook();
		HydrologyScreenModel model = new HydrologyScreenModel(hook.availability());
		new HydrologyViewSession(hook, 1, model, new HydrologyControls(() -> 1), () -> 0, () -> {}).start(HydrologyViewSessionTest.TILE);
		int[] pixels = HydrologyMapRaster.paint(model.tile(FixtureHydrologyScreenHook.MAP_TILE_KEY), model.river(FixtureHydrologyScreenHook.MAP_TILE_KEY),
			FixtureHydrologyScreenHook.READY_LANDMASS_ID);
		List<Integer> unset = new ArrayList<>();
		for (int i = 0; i < pixels.length && unset.size() < 5; i++) {
			if (pixels[i] >>> 24 != 0xFF) unset.add(i);
		}
		assertEquals(List.of(), unset, "every texel is opaque");
	}

	@Test
	void texelsReachTheTextureInItsByteOrder() {
		assertEquals(0xFF332211, HydrologyMapRaster.abgr(0xFF112233), "red and blue swap");
		assertEquals(0x80FF0000, HydrologyMapRaster.abgr(0x800000FF));
	}
}
