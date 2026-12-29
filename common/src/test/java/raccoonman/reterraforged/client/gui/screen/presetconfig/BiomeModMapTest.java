package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;
import raccoonman.reterraforged.world.worldgen.cell.terrain.TerrainType;

/** The map of the biome mods: colours, borders, names, the view's button and its legend. The numbers are those of the page's design. */
class BiomeModMapTest {
	private static final MapViews.Offer ALL = new MapViews.Offer(true, true, true), NO_MODS = new MapViews.Offer(false, true, true);
	private static final Levels LEVELS = new Levels(256, 63);
	private static final SixBiomeMods OVERVIEW = SixBiomeMods.all();
	/** In the order of the page's list. */
	private static final List<BiomeOverview.Mod> MODS = List.of(mod("natures_spirit"), mod("biomeswevegone"), mod("regions_unexplored"),
		mod("minecraft"), mod("youkaishomecoming"), mod("samurai_dynasty"));
	private static final BiomeModMap.Source SOURCE = new BiomeModMap.Source(OVERVIEW, new BiomeModColors(MODS));
	private static final ResourceKey<Biome> GREEN_0 = MODS.get(0).biomes().get(0);
	private static final ResourceKey<Biome> GREEN_1 = MODS.get(0).biomes().get(1);
	private static final ResourceKey<Biome> OCHRE_0 = MODS.get(1).biomes().get(0);

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void theFirstSevenModsHaveTheColoursOfTheDesign() {
		var mods = SixBiomeMods.with(25).mods();
		var colors = new BiomeModColors(mods);
		var expected = List.of("429C62", "E0982E", "B24236", "74509C", "DE86B4", "E8E082", "78C6AE");
		assertEquals(expected, mods.stream().limit(expected.size()).map(mod -> "%06X".formatted(colors.mod(mod.id()) & 0xFFFFFF)).toList());

		Set<Integer> all = new HashSet<>();
		mods.forEach(mod -> all.add(colors.mod(mod.id())));
		assertEquals(mods.size(), all.size(), "no two mods share a colour");
		for (var mod : mods.subList(expected.size(), mods.size())) {
			int color = colors.mod(mod.id());
			float hue = 360.0F * Color.RGBtoHSB(color >> 16 & 0xFF, color >> 8 & 0xFF, color & 0xFF, null)[0];
			assertTrue(hue < 184.0F || hue > 246.0F, mod.id() + " looks like water: " + hue);
		}
	}

	@Test
	void theBiomesOfAModHaveSixShadesAndTurnTheirHueAfterThem() {
		var biomes = MODS.get(1).biomes();
		assertEquals(List.of("DAAF6F", "BE7F21", "996312", "DAA353", "AC6F15", "D39439", "DAB86F"),
			biomes.subList(0, 7).stream().map(biome -> alone(land(0.0F), biome)).toList());
		assertEquals("DAA66F", alone(land(0.0F), biomes.get(12)));
	}

	@Test
	void theHeightShowsHalfAsStrongAsInTheOtherViews() {
		assertEquals("78BA8F", alone(land(0.0F), GREEN_0));
		assertEquals("80C799", alone(land(0.5F), GREEN_0));
	}

	@Test
	void waterAndBeachesLookAsInTheViewOfBiomeTypes() {
		Cell belowWater = land(0.0F);
		belowWater.height = LEVELS.water - 0.01F;
		for (Cell cell : List.of(cell(TerrainType.DEEP_OCEAN), cell(TerrainType.SHALLOW_OCEAN), cell(TerrainType.BEACH), belowWater)) {
			assertEquals(rgb(RenderMode.BIOME_TYPE.getColor(cell, LEVELS)), alone(cell, GREEN_0), cell.terrain.getName());
		}
		assertEquals(rgb(RenderMode.waterColor()), alone(cell(TerrainType.RIVER), Biomes.RIVER), "a river above the sea");
		assertEquals(rgb(RenderMode.BIOME_TYPE.getColor(cell(TerrainType.BEACH), LEVELS)), alone(cell(TerrainType.COAST), Biomes.BEACH), "a beach on the coast");
	}

	@Test
	void aBorderIsOnePixelWideAndDarkerBetweenMods() {
		Cell land = land(0.0F);
		Cell sea = cell(TerrainType.SHALLOW_OCEAN);
		Cell[][] cells = { { land, land, land }, { land, land, sea }, { land, land, land } };
		List<List<ResourceKey<Biome>>> biomes = List.of(
			List.of(GREEN_0, GREEN_1, OCHRE_0),
			List.of(GREEN_0, GREEN_1, Biomes.OCEAN),
			List.of(OCHRE_0, OCHRE_0, OCHRE_0));
		BiomeMap map = map(cells, biomes);
		assertEquals(List.of("659C78", "29653E", "DAAF6F"), row(map, 0), "beside another biome, another mod, and above the sea");
		assertEquals(List.of("5E9170", "29653E", rgb(RenderMode.BIOME_TYPE.getColor(sea, LEVELS))), row(map, 1), "above another mod");
		assertEquals(List.of("DAAF6F", "DAAF6F", "DAAF6F"), row(map, 2), "the far side of a border stays as it is");
	}

	@Test
	void aPlaceIsNamedByItsBiomeAndItsMod() {
		Cell land = land(0.0F);
		var oldGrowth = ResourceKey.create(Registries.BIOME, ResourceLocation.fromNamespaceAndPath("minecraft", "old_growth_taiga"));
		BiomeMap map = map(new Cell[][] { { land, cell(TerrainType.DEEP_OCEAN) }, { land, land } },
			List.of(List.of(GREEN_0, Biomes.DEEP_OCEAN), List.of(oldGrowth, OCHRE_0)));
		var name = (TranslatableContents) map.biomeName(0, 1).getContents();
		assertEquals("biome.minecraft.old_growth_taiga", name.getKey());
		assertEquals("Old Growth Taiga", name.getFallback());
		assertEquals(SixBiomeMods.NATURES_SPIRIT, SOURCE.modName(map, 0, 0));
		assertEquals(SixBiomeMods.MINECRAFT, SOURCE.modName(map, 1, 0), "also at sea");
		assertEquals(SixBiomeMods.BIOMES_WEVE_GONE, SOURCE.modName(map, 1, 1));
	}

	/** Where a mod takes the game's river or beach out of the world. */
	@Test
	void aPlaceWithoutABiomeKeepsTheColourOfItsGroundAndHasNoNames() {
		Cell river = cell(TerrainType.RIVER), coast = cell(TerrainType.COAST);
		BiomeMap map = map(new Cell[][] { { river, coast }, { coast, river } }, List.of(Arrays.asList(null, null), Arrays.asList(null, null)));
		assertEquals(rgb(RenderMode.waterColor()), rgb(map.color(0, 0)));
		assertEquals(rgb(RenderMode.BIOME_TYPE.getColor(cell(TerrainType.BEACH), LEVELS)), rgb(map.color(1, 0)));
		assertEquals("", map.biomeName(0, 0).getString());
		assertEquals("", SOURCE.modName(map, 0, 0));
	}

	@Test
	void theViewIsThereOnlyWhileThePageOffersIt() {
		MapViews.Offer[] offered = { ALL };
		CycleButton<RenderMode> button = MapViews.button(() -> offered[0], MapViews.first(true), (cycle, value) -> { });
		assertEquals(RenderMode.BIOME_MOD, button.getValue());
		assertEquals(Set.of(RenderMode.values()), everyView(button));
		assertEquals(RenderMode.BIOME_MOD, button.getValue(), "once around");

		offered[0] = NO_MODS;
		MapViews.offerChanged(button, NO_MODS);
		assertEquals(RenderMode.BIOME_TYPE, button.getValue());
		assertEquals(EnumSet.complementOf(EnumSet.of(RenderMode.BIOME_MOD)), everyView(button));

		button.setValue(RenderMode.TEMPERATURE);
		offered[0] = ALL;
		MapViews.offerChanged(button, ALL);
		assertEquals(RenderMode.TEMPERATURE, button.getValue());
		next(button);
		assertEquals(RenderMode.MOISTURE, button.getValue(), "goes on from the view it shows");
		assertEquals(RenderMode.BIOME_TYPE, MapViews.first(false));
	}

	/** Without computed rivers their views would show the heights, and Quick Hydrology has no sediment. */
	@Test
	void aViewWithoutFactsIsNotOffered() {
		MapViews.Offer quick = new MapViews.Offer(false, true, false), flat = new MapViews.Offer(false, false, true);
		assertEquals(EnumSet.complementOf(EnumSet.of(RenderMode.BIOME_MOD, RenderMode.FLUVIAL_DEPOSIT)), EnumSet.copyOf(quick.views()));
		assertTrue(flat.views().stream().noneMatch(RenderMode::fluvialFacts));
		assertTrue(flat.has(RenderMode.HYPSOMETRIC));

		MapViews.Offer[] offered = { NO_MODS };
		CycleButton<RenderMode> button = MapViews.button(() -> offered[0], RenderMode.FLUVIAL_DEPOSIT, (cycle, value) -> { });
		offered[0] = quick;
		MapViews.offerChanged(button, quick);
		assertEquals(RenderMode.BIOME_TYPE, button.getValue(), "the full mode was left");

		button.setValue(RenderMode.FLUVIAL_FLOW);
		MapViews.offerChanged(button, quick);
		next(button);
		assertEquals(RenderMode.BIOME_TYPE, button.getValue(), "after the last view the first");
		button.setValue(RenderMode.FLUVIAL_FLOW);
		offered[0] = flat;
		MapViews.offerChanged(button, flat);
		assertEquals(RenderMode.BIOME_TYPE, button.getValue(), "computed rivers were left");
		assertEquals(Set.copyOf(flat.views()), everyView(button));
	}

	@Test
	void modsThatArriveBringTheirMapUnlessThePlayerHasAnotherView() {
		MapViews.Offer[] offered = { NO_MODS };
		CycleButton<RenderMode> untouched = MapViews.button(() -> offered[0], MapViews.first(false), (cycle, value) -> { });
		CycleButton<RenderMode> chosen = MapViews.button(() -> offered[0], RenderMode.TEMPERATURE, (cycle, value) -> { });
		offered[0] = ALL;
		MapViews.modsArrived(untouched, ALL);
		MapViews.modsArrived(chosen, ALL);
		assertEquals(RenderMode.BIOME_MOD, untouched.getValue());
		assertEquals(RenderMode.TEMPERATURE, chosen.getValue());
		assertEquals(Set.of(RenderMode.values()), everyView(chosen));

		chosen.setValue(RenderMode.FLUVIAL_FLOW);
		offered[0] = new MapViews.Offer(true, false, false);
		MapViews.modsArrived(chosen, offered[0]);
		assertEquals(RenderMode.BIOME_MOD, chosen.getValue(), "the rivers went while the mods were read");
	}

	@Test
	void theLineBelowTheMapNamesTheBiomeAndItsModAndTellsWhatIsCut() {
		int small = EditorLayout.of(480, 270).sideWidth(), large = EditorLayout.of(640, 400).sideWidth();
		assertTrue(cuts("Old Growth Spruce Taiga", small));
		assertFalse(cuts("Maple Forest", large));
		assertFalse(cuts("\u79cb\u5b63\u67ab\u6811\u6797", large));
	}

	private static boolean cuts(String biome, int room) {
		var place = new PreviewCanvas.Place(-1204, 3380, "hills", biome, SixBiomeMods.REGIONS_UNEXPLORED);
		var line = PreviewInfo.place(RenderMode.BIOME_MOD, place, room, GameFontWidth.INSTANCE);
		if (!line.beside().isEmpty()) assertEquals(List.of(biome, SixBiomeMods.REGIONS_UNEXPLORED), line.beside(), "both names in full beside the pointer");
		return !line.beside().isEmpty();
	}

	private static Set<RenderMode> everyView(CycleButton<RenderMode> button) {
		RenderMode first = button.getValue();
		Set<RenderMode> seen = new HashSet<>();
		do {
			seen.add(button.getValue());
			next(button);
		} while (button.getValue() != first && seen.size() <= RenderMode.values().length);
		return seen;
	}

	private static void next(CycleButton<RenderMode> button) {
		button.mouseScrolled(0.0D, 0.0D, 0.0D, -1.0D);
	}

	private static String alone(Cell cell, ResourceKey<Biome> biome) {
		return rgb(map(new Cell[][] { { cell } }, List.of(List.of(biome))).color(0, 0));
	}

	private static BiomeMap map(Cell[][] cells, List<List<ResourceKey<Biome>>> biomes) {
		int[] asked = { 0 };
		// The map asks for the biome of each cell once, row by row.
		BiomeOverview.Placement placement = cell -> {
			int at = asked[0]++;
			return biomes.get(at / cells.length).get(at % cells.length);
		};
		return BiomeModMap.of((x, z) -> cells[z][x], cells.length, LEVELS, placement, SOURCE);
	}

	private static List<String> row(BiomeMap map, int z) {
		return IntStream.range(0, 3).mapToObj(x -> rgb(map.color(x, z))).toList();
	}

	private static String rgb(int abgr) {
		return "%02X%02X%02X".formatted(abgr & 0xFF, abgr >> 8 & 0xFF, abgr >> 16 & 0xFF);
	}

	/** @param elevation from the water, 0, to the top of the world, 1 */
	private static Cell land(float elevation) {
		Cell cell = cell(TerrainType.HILLS);
		cell.height = LEVELS.water + elevation * (1.0F - LEVELS.water);
		return cell;
	}

	private static Cell cell(Terrain terrain) {
		Cell cell = new Cell();
		cell.terrain = terrain;
		cell.height = LEVELS.water;
		return cell;
	}

	private static BiomeOverview.Mod mod(String id) {
		return OVERVIEW.mods().stream().filter(mod -> mod.id().equals(id)).findFirst().orElseThrow();
	}
}
