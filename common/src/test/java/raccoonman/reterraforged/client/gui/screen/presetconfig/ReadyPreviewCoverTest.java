package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.ReadyPreviewBase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTypes;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class ReadyPreviewCoverTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void oneWaterKindShowsDifferentBedsAndTheLandClimateCanOverrideThem() {
		var probe = new ReadyPreviewSource.Probe();
		var temperate = colors(probe, true, false);
		assertTrue(temperate.containsAll(Set.of(color(Blocks.SAND), color(Blocks.MUD), color(Blocks.GRAVEL))));
		var desert = colors(probe, true, true);
		assertTrue(desert.contains(color(Blocks.SAND)));
		assertFalse(desert.contains(color(Blocks.GRAVEL)));
		assertFalse(desert.contains(color(Blocks.MUD)));
		assertEquals(Set.of(0xffa09c90), colors(probe, false, false));
		assertNull(probe.pixel.surface(), "a reused pixel must forget the other landmass's surface");
	}

	@Test
	void aPointIsReadByTheBarRuleOfTheShownWorld() {
		for (int rules : new int[] {WorldRules.RIVER_FACE_COVER, WorldRules.BAR_FRONT}) {
			var preset = TestContexts.withRules(TestContexts.preset(), rules);
			var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
			var identity = new PreviewProjection.Identity("river", 1, "river");
			try (var reader = new FluvialReader(river(true))) {
				var overlay = new RealisticFluvialOverlay(List.of(new RealisticFluvialOverlay.Island(reader, 0, 0, 240, 48)), terrain.levels.worldHeight);
				var base = new ReadyPreviewBase(terrain, overlay, () -> true);
				try (var facts = new ReadyPreviewFacts(overlay.islands(), identity, () -> true, terrain, base, i -> null)) {
					var probe = new ReadyPreviewSource.Probe();
					assertTrue(facts.coarse(RenderMode.FLUVIAL_LANDFORM, true, 8, 16, probe, new ReadyPreviewLayers.Point()));
					assertEquals(rules >= WorldRules.BAR_FRONT, probe.pixel.barFront);
					var pixel = new PreviewProjection.Pixel();
					assertTrue(facts.sample(new PreviewProjection.Request(PreviewProjection.Status.READY, identity), 8, 16, pixel));
					assertEquals(rules >= WorldRules.BAR_FRONT, pixel.barFront);
				}
			}
		}
	}

	private static int color(Block block) {
		int rgb = block.defaultBlockState().getMapColor(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).col;
		return 0xff000000 | Integer.reverseBytes(rgb) >>> 8;
	}

	private static Set<Integer> colors(ReadyPreviewSource.Probe probe, boolean surface, boolean desert) {
		var preset = TestContexts.preset();
		preset.biomes().enabled = false;
		preset.climate().temperature.min = preset.climate().temperature.max = desert ? 1.0F : 0.65F;
		preset.climate().moisture.min = preset.climate().moisture.max = desert ? 0.0F : 0.5F;
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var identity = new PreviewProjection.Identity("river", 1, "river");
		var colors = new HashSet<Integer>();
		try (var reader = new FluvialReader(river(surface))) {
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 240, 48);
			var overlay = new RealisticFluvialOverlay(List.of(island), terrain.levels.worldHeight);
			var base = new ReadyPreviewBase(terrain, overlay, () -> true);
			try (var facts = new ReadyPreviewFacts(overlay.islands(), identity, () -> true, terrain, base, i -> null)) {
				var point = new ReadyPreviewLayers.Point();
				for (int x = 8; x < 232; x += 2) {
					for (int z = 12; z <= 20; z += 4) {
						assertTrue(facts.coarse(RenderMode.FLUVIAL_LANDFORM, true, x, z, probe, point));
						assertEquals(Round6Contracts.WetKind.RIVER, probe.pixel.facts().wet);
						assertEquals(Round6Contracts.Material.BED_GRAVEL, probe.pixel.legend());
						colors.add(point.color);
					}
				}
				assertEquals(0, base.nativeTileGenerations());
			}
		}
		return colors;
	}

	private static StoredForm river(boolean surface) {
		var read = new ReadParameters();
		read.riverTable = true;
		read.riverSurface = surface;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 16, 16, 4, 63, read);
		int nx = Math.ceilDiv(240, ChannelVectors.INDEX_CELL) + 1, nz = Math.ceilDiv(48, ChannelVectors.INDEX_CELL) + 1;
		int[] cells = new int[nx * nz + 1];
		Arrays.setAll(cells, i -> i);
		var lines = ChannelVectors.of(new int[]{0, 2}, new float[]{0, 240}, new float[]{16, 16}, new float[]{80, 80},
			new float[]{4, 4}, new float[]{16, 16}, new int[]{1}, new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN},
			new float[0], new int[0], 0, 0, nx, nz, cells, new int[nx * nz]);
		int rows = RiverTable.rowStarts(lines.start, lines.x, lines.z)[1];
		byte[][] columns = new byte[RiverTable.Column.ISLAND2_AT.ordinal()][rows];
		int[] grains = {ColumnClass.GRAIN_FINE_SAND, ColumnClass.GRAIN_MUD, ColumnClass.GRAIN_COARSE_GRAVEL};
		for (int i = 0; i < rows; i++) {
			columns[RiverTable.Column.GRAIN.ordinal()][i] = (byte) grains[i % grains.length];
			columns[RiverTable.Column.REACH.ordinal()][i] = ColumnClass.PLACE_BED;
		}
		var vectors = RiverTable.attach(lines, columns, new int[]{0}, new byte[]{RiverTypes.MEANDERING}, new byte[]{0});
		byte[] flags = new byte[StoredForm.EDGE * StoredForm.EDGE];
		Arrays.fill(flags, (byte) StoredForm.OWNED);
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		return new StoredForm(header, new StoredForm.Tile[]{tile}, vectors);
	}
}
