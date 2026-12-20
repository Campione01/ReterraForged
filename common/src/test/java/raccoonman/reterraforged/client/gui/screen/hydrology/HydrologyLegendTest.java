package raccoonman.reterraforged.client.gui.screen.hydrology;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyLegend.Entry;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyLegend.Item;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyLegend.Presence;
import raccoonman.reterraforged.client.gui.screen.hydrology.HydrologyLayout.Rect;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.State;

/** The map key: the six usual entries always, the rarer ones while present, flowing into the rows that fit, drawn with the map's own texels. */
class HydrologyLegendTest {
	private static final List<State> USUAL = List.of(State.READY, State.QUICK_HYDROLOGY, State.UNCOMPUTED, State.REFUSED);

	private static HydrologySnapshot.Activity activity(int running, int queued, int damaged) {
		return activity(running, queued, damaged, 0);
	}

	private static HydrologySnapshot.Activity activity(int running, int queued, int damaged, int islets) {
		return new HydrologySnapshot.Activity(false, false, running, queued, 0, 0, 0, 0, 10, 5, 0, damaged, islets);
	}

	private static HydrologyMapTile tile(int sample, HydrologyMapTile.Owner... owners) {
		byte[] samples = new byte[HydrologyLimits.TILE_SIDE * HydrologyLimits.TILE_SIDE];
		Arrays.fill(samples, (byte) HydrologyMapTile.SEA);
		samples[7] = (byte) sample;
		return new HydrologyMapTile(new HydrologyMapTile.Key(0, 0), 1, true, samples, List.of(owners));
	}

	private static List<String> names(List<Entry> entries) {
		return entries.stream().map(entry -> entry.item() == Item.STATE ? entry.state().name() : entry.item().name()).toList();
	}

	@Test
	void everyStateAndGroundHasAnEntryInReadingOrder() {
		List<Entry> entries = HydrologyLegend.entries();
		assertEquals(HydrologySnapshot.State.values().length + 4, entries.size());
		assertEquals(List.of("READY", "QUICK_HYDROLOGY", "COMPUTING", "QUEUED", "UNCOMPUTED", "REFUSED", "RTF_RIVERS", "DAMAGED", "TEMPORARILY_UNAVAILABLE",
			"LAND", "SEA", "RIVER", "UNKNOWN"), names(entries));
		Set<State> states = EnumSet.noneOf(State.class);
		entries.stream().filter(entry -> entry.item() == Item.STATE).forEach(entry -> states.add(entry.state()));
		assertEquals(EnumSet.allOf(State.class), states);
	}

	@Test
	void anEmptyMapShowsTheSixUsualEntriesOnly() {
		assertEquals(List.of("READY", "QUICK_HYDROLOGY", "UNCOMPUTED", "REFUSED", "SEA", "RIVER"), names(HydrologyLegend.shown(Presence.NONE::shows)));
		for (Entry entry : HydrologyLegend.entries()) {
			boolean usual = entry.item() == Item.SEA || entry.item() == Item.RIVER || entry.item() == Item.STATE && USUAL.contains(entry.state());
			assertEquals(!usual, entry.optional(), entry.toString());
		}
	}

	@Test
	void theServersCountsBringInTheirStates() {
		Presence presence = Presence.of(activity(2, 1, 1), List.of(), false);
		List<String> shown = names(HydrologyLegend.shown(presence::shows));
		assertEquals(List.of("READY", "QUICK_HYDROLOGY", "COMPUTING", "QUEUED", "UNCOMPUTED", "REFUSED", "DAMAGED", "SEA", "RIVER"), shown);
		assertEquals(names(HydrologyLegend.shown(Presence.NONE::shows)), names(HydrologyLegend.shown(Presence.of(activity(0, 0, 0), List.of(), false)::shows)),
			"zero counts add nothing");
		assertEquals(names(HydrologyLegend.shown(Presence.NONE::shows)), names(HydrologyLegend.shown(Presence.of(null, List.of(), false)::shows)));
		// Seen live: three islets, each smaller than a map sample, brought in an entry for a texture no tile in view showed.
		assertEquals(names(HydrologyLegend.shown(Presence.NONE::shows)), names(HydrologyLegend.shown(Presence.of(activity(0, 0, 0, 3), List.of(), false)::shows)),
			"the islets' count adds no entry");
		Presence islet = Presence.of(activity(0, 0, 0, 3), List.of(tile(HydrologyMapTile.FIRST_OWNER,
			new HydrologyMapTile.Owner(raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook.READY_LANDMASS_ID, State.RTF_RIVERS))), false);
		assertEquals(List.of("READY", "QUICK_HYDROLOGY", "UNCOMPUTED", "REFUSED", "RTF_RIVERS", "SEA", "RIVER"), names(HydrologyLegend.shown(islet::shows)),
			"an islet on a tile in view brings in its entry, beside the refusals");
	}

	@Test
	void theTilesInViewBringInWhatTheyHold() {
		Presence land = Presence.of(null, List.of(tile(HydrologyMapTile.LAND_UNKNOWN_OWNER)), false);
		assertTrue(names(HydrologyLegend.shown(land::shows)).contains("LAND"));
		assertFalse(names(HydrologyLegend.shown(land::shows)).contains("UNKNOWN"));
		Presence unexplored = Presence.of(null, List.of(tile(HydrologyMapTile.UNKNOWN)), false);
		assertTrue(names(HydrologyLegend.shown(unexplored::shows)).contains("UNKNOWN"));
		Presence missing = Presence.of(null, List.of(), true);
		assertTrue(names(HydrologyLegend.shown(missing::shows)).contains("UNKNOWN"), "a tile not yet arrived shows as unexplored");
		Presence owned = Presence.of(null, List.of(tile(HydrologyMapTile.FIRST_OWNER, new HydrologyMapTile.Owner(raccoonman.reterraforged.network.hydrology.FixtureHydrologyScreenHook.READY_LANDMASS_ID, State.TEMPORARILY_UNAVAILABLE))), false);
		assertTrue(names(HydrologyLegend.shown(owned::shows)).contains("TEMPORARILY_UNAVAILABLE"));
		assertEquals(names(HydrologyLegend.shown(owned::shows)), names(HydrologyLegend.shown(owned.withCounts(activity(0, 0, 0))::shows)));
	}

	@Test
	void itemsFlowOntoTheNextRowOnlyWhenTheyDoNotFit() {
		List<Entry> entries = HydrologyLegend.entries();
		// Every label 30 px: an item is 7 + 3 + 30 = 40 px with 8 px after it.
		List<int[]> places = HydrologyLegend.flow(entries, label -> 30, 100);
		assertArrayEquals(new int[] { 0, 0 }, places.get(0));
		assertArrayEquals(new int[] { 48, 0 }, places.get(1), "two 40 px items share a 100 px row");
		assertArrayEquals(new int[] { 0, 1 }, places.get(2), "a third item of 40 px would end at 136");
		assertEquals(0, HydrologyLegend.flow(entries, label -> 30, 10_000).getLast()[1], "one row when there is room");
		assertEquals(entries.size() - 1, HydrologyLegend.flow(entries, label -> 300, 50).getLast()[1], "an item wider than the area still gets its own row");
	}

	@Test
	void theCaptionTakesARowOfItsOwnOnlyWhenTheLastIsFull() {
		List<Entry> two = HydrologyLegend.entries().subList(0, 2);
		// 40 + 8 + 40 = 88, then 8 and a 30 px caption: 126.
		assertEquals(1, HydrologyLegend.rows(two, label -> 30, 126));
		assertEquals(2, HydrologyLegend.rows(two, label -> 30, 125));
	}

	@Test
	void aShortLegendDropsTheRarerEntriesFromTheEndAndKeepsTheUsualSix() {
		Presence all = new Presence(EnumSet.allOf(State.class), true, true);
		// Labels of 60 px: an item is 70 px, so four share the 368 px inside the margins and twelve need three rows and a caption.
		Rect twoRows = new Rect(0, 0, 380, 30);
		List<Entry> fitting = HydrologyLegend.fitting(all::shows, label -> 60, twoRows);
		assertTrue(HydrologyLegend.rows(fitting, label -> 60, 368) <= 2, "the entries fit two rows");
		assertEquals(List.of("READY", "QUICK_HYDROLOGY", "COMPUTING", "UNCOMPUTED", "REFUSED", "SEA", "RIVER"), names(fitting),
			"the rarer entries gave way from the end, the usual six stayed, the order held");
		Rect oneRowOfSwatches = new Rect(0, 0, 168, 16);
		assertEquals(List.of(), HydrologyLegend.fitting(all::shows, label -> 60, oneRowOfSwatches), "a 16 px legend draws swatches only");
		Rect roomy = new Rect(0, 0, 380, 50);
		assertEquals(13, HydrologyLegend.fitting(all::shows, label -> 60, roomy).size(), "four rows hold all thirteen");
	}

	@Test
	void theTooltipListsAllThirteenWithTheTexturesExplained() {
		assertEquals(14, HydrologyLegend.tooltip().size(), "a title and thirteen lines");
		for (Entry entry : HydrologyLegend.entries()) {
			String key = HydrologyLegend.explanation(entry).getContents() instanceof TranslatableContents contents ? contents.getKey() : "";
			String expected = switch (entry.item()) {
				case UNKNOWN -> RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_UNKNOWN;
				case STATE -> switch (entry.state()) {
					case REFUSED -> RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_REFUSED;
					case QUICK_HYDROLOGY -> RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_QUICK;
					case RTF_RIVERS -> RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_RTF_RIVERS;
					case UNCOMPUTED -> RTFTranslationKeys.GUI_HYDROLOGY_LEGEND_TOOLTIP_UNCOMPUTED;
					default -> ((TranslatableContents) entry.label().getContents()).getKey();
				};
				default -> ((TranslatableContents) entry.label().getContents()).getKey();
			};
			assertEquals(expected, key, entry.toString());
		}
	}

	@Test
	void swatchesUseTheMapsTexels() {
		for (Entry entry : HydrologyLegend.entries()) {
			switch (entry.item()) {
				case STATE -> {
					for (int dz = 0; dz < HydrologyLegend.SWATCH; dz++) {
						for (int dx = 0; dx < HydrologyLegend.SWATCH; dx++) {
							assertEquals(HydrologyMapRaster.stateTexel(entry.state(), dx, dz), HydrologyLegend.texel(entry, dx, dz), entry + " at " + dx + "," + dz);
						}
					}
				}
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
