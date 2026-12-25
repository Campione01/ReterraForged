package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;

/** The map key: every state and kind of ground, flowing into as few rows as fit, drawn with the map's own colours. */
class HydrologyLegendTest {
	@Test
	void everyStateAndGroundHasAnEntry() {
		List<HydrologyLegend.Entry> entries = HydrologyLegend.entries();
		assertEquals(HydrologySnapshot.State.values().length + 4, entries.size());
		for (int i = 0; i < HydrologySnapshot.State.values().length; i++) {
			assertEquals(HydrologySnapshot.State.values()[i], entries.get(i).state());
		}
	}

	@Test
	void itemsFlowOntoTheNextRowOnlyWhenTheyDoNotFit() {
		List<HydrologyLegend.Entry> entries = HydrologyLegend.entries();
		// Every label 30 px: an item is 7 + 3 + 30 = 40 px with 9 px after it.
		List<int[]> places = HydrologyLegend.flow(entries, label -> 30, 100);
		assertArrayEquals(new int[] { 0, 0 }, places.get(0));
		assertArrayEquals(new int[] { 49, 0 }, places.get(1), "two 40 px items share a 100 px row");
		assertArrayEquals(new int[] { 0, 1 }, places.get(2), "a third item of 40 px would end at 138");
		assertEquals(entries.size() / 2 - 1 + entries.size() % 2, places.getLast()[1]);
		List<int[]> wide = HydrologyLegend.flow(entries, label -> 30, 10_000);
		assertEquals(0, wide.getLast()[1], "one row when there is room");
		List<int[]> narrow = HydrologyLegend.flow(entries, label -> 300, 50);
		assertEquals(entries.size() - 1, narrow.getLast()[1], "an item wider than the area still gets its own row");
	}

	@Test
	void swatchesUseTheMapsColours() {
		for (HydrologyLegend.Entry entry : HydrologyLegend.entries()) {
			switch (entry.item()) {
				case STATE -> assertEquals(HydrologyMapRaster.stateTexel(entry.state(), 3, 4), HydrologyLegend.texel(entry, 3, 4));
				case LAND -> assertEquals(HydrologyPalette.LAND_UNKNOWN_OWNER, HydrologyLegend.texel(entry, 3, 4));
				case SEA -> assertEquals(HydrologyPalette.SEA, HydrologyLegend.texel(entry, 3, 4));
				case UNKNOWN -> {
					assertEquals(HydrologyPalette.UNKNOWN_DOT, HydrologyLegend.texel(entry, 2, 4));
					assertEquals(HydrologyPalette.UNKNOWN, HydrologyLegend.texel(entry, 3, 4));
				}
				case RIVER -> {
					assertEquals(HydrologyPalette.river(HydrologyRiverTile.RiverKind.ACTIVE), HydrologyLegend.texel(entry, 3, 3));
					assertEquals(HydrologyPalette.SEA, HydrologyLegend.texel(entry, 3, 0));
				}
			}
		}
	}
}
