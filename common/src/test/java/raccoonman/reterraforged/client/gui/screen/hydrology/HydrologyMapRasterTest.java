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
		assertEquals(HydrologyPalette.state(HydrologySnapshot.State.REFUSED), at(pixels, 13 * S + 5, 20 * S + 5));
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
