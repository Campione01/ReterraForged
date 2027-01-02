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
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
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
	void theFinalCoarseFlowColourFollowsTheGeometryWhenItHasTheGround() {
		var preset = TestContexts.preset();
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var identity = new PreviewProjection.Identity("coast", 1, "coast");
		var form = river(true);
		// The nearest stored node says land. The lattice at this block is under the sea.
		try (var reader = new FluvialReader(form)) {
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 240, 48);
			var overlay = new RealisticFluvialOverlay(List.of(island), terrain.levels.worldHeight);
			var base = new ReadyPreviewBase(terrain, overlay, () -> true);
			try (var facts = new ReadyPreviewFacts(overlay.islands(), identity, () -> true, terrain, base, i -> null)) {
				var view = new ReadyPreviewBase.Viewport(96, 43, 1, 4, 4);
				for (boolean geometry : new boolean[]{false, true}) {
					var job = new ReadyPreviewJob(RenderMode.FLUVIAL_FLOW, geometry, view, identity, Runnable::run, 1, 0, 0, () -> true);
					job.begin(facts, new Object());
					assertTrue(job.beyondTileCap());
					assertTrue(job.latest().complete());
					var grid = job.latest().grid();
					assertEquals(geometry ? RenderMode.FLOW_SEA : RenderMode.FLOW_LAND, grid.color(0, 0, 0));
					if (geometry) assertTrue(grid.solid(0, 0) < grid.fluid(0, 0));
				}
				assertEquals(0, base.nativeTileGenerations());
			}
		}
	}

	@Test
	void theLastDryBlockKeepsItsLandAndTheFirstDebrisBlockBelongsToTheIce() {
		var preset = TestContexts.withRules(TestContexts.preset(), WorldRules.GLACIERS);
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var identity = new PreviewProjection.Identity("ice", 1, "ice");
		int x = 96, z = 43;
		long debris = 150 | 151L << 16 | 170L << 32 | (long) GlacierIce.GRAVEL << 48 | (long) GlacierIce.DEBRIS << 56;
		long key = (long) z << 32 | (x ^ Integer.MIN_VALUE) & 0xffffffffL;
		var ice = GlacierIce.decode(new long[]{1, key, 1L << 32 | 3, debris});
		var form = river(true);
		// The river fixture uses an uncorrected ocean base at this edge. Give the ice a dry bench.
		Arrays.fill(form.tiles[0].dz, (short) (128 / StoredForm.DZ_QUANTUM));
		form.header.read.glaciers = true;
		try (var reader = new FluvialReader(new StoredForm(form.header, form.tiles, form.vectors.withGlaciers(ice)))) {
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 240, 48);
			var overlay = new RealisticFluvialOverlay(List.of(island), terrain.levels.worldHeight);
			var base = new ReadyPreviewBase(terrain, overlay, () -> true);
			try (var facts = new ReadyPreviewFacts(overlay.islands(), identity, () -> true, terrain, base, i -> null)) {
				var probe = new ReadyPreviewSource.Probe();
				var point = new ReadyPreviewLayers.Point();
				assertTrue(facts.coarse(RenderMode.FLUVIAL_LANDFORM, true, x, z, probe, point));
				assertEquals(Round6Contracts.WetKind.DRY, probe.coarse.wet());
				assertEquals(debris, probe.coarse.glacier());
				assertEquals(170, point.solid);
				assertEquals(color(Blocks.GRAVEL), point.color);
				assertTrue(facts.coarse(RenderMode.FLUVIAL_LANDFORM, true, x - 1, z, probe, point));
				assertEquals(0, probe.coarse.glacier());
				base.at(x, z);
				assertTrue(facts.exact(RenderMode.FLUVIAL_LANDFORM, x, z, probe, point));
				assertEquals(170, point.solid);
				assertEquals(color(Blocks.GRAVEL), point.color);
				assertEquals(debris, probe.pixel.glacier());
				assertTrue(facts.exact(RenderMode.FLUVIAL_LANDFORM, x - 1, z, probe, point));
				assertEquals(0, probe.pixel.glacier());
			}
		}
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

	@Test
	void theSeaThirtyBlocksEastCanColourTheDrawingButOnlyTheActualMouthReadsAsOne() {
		var preset = TestContexts.preset();
		var terrain = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 42, 3, 0, 2, null);
		var id = new PreviewProjection.Identity("mouth", 1, "mouth");
		var form = river(true, true);
		try (var reader = new FluvialReader(form)) {
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 48, 240);
			var overlay = new RealisticFluvialOverlay(List.of(island), terrain.levels.worldHeight);
			var base = new ReadyPreviewBase(terrain, overlay, () -> true);
			try (var facts = new ReadyPreviewFacts(overlay.islands(), id, () -> true, terrain, base, i -> null)) {
				for (int zoom : new int[]{81, 99}) {
					int step = PreviewScale.sampleScale(zoom);
					var view = new ReadyPreviewBase.Viewport(16, 96, step, 6, 6);
					var job = new ReadyPreviewJob(RenderMode.FLUVIAL_FLOW, false, view, id, Runnable::run, 1, 0, 0, () -> true);
					job.begin(facts, new Object());
					var grid = job.latest().grid();
					assertTrue(ReadyPreviewFacts.channel(grid.reading(0, 0)), "river at zoom " + zoom);
					if (zoom == 81) {
						assertEquals(30, step);
						assertEquals(RenderMode.FLOW_SEA, grid.reading(1, 0));
						assertEquals(RenderMode.FLOW_OUTLET, grid.color(0, 0, 0));
						assertEquals(RenderMode.FLOW_OUTLET, grid.reading(0, 4), "inside the terminal plume");
					} else {
						assertEquals(3, step);
						assertEquals(RenderMode.FLOW_LAND, grid.reading(1, 0));
					}
				}
			}
		}
	}

	private static StoredForm river(boolean surface) {
		return river(surface, false);
	}

	private static StoredForm river(boolean surface, boolean coast) {
		var read = new ReadParameters();
		read.riverTable = true;
		read.riverSurface = surface;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, 16, coast ? 4 : 16, coast ? 16 : 4, 63, read);
		int nx = Math.ceilDiv(coast ? 48 : 240, ChannelVectors.INDEX_CELL) + 1, nz = Math.ceilDiv(coast ? 240 : 48, ChannelVectors.INDEX_CELL) + 1;
		int[] cells = new int[nx * nz + 1];
		Arrays.setAll(cells, i -> i);
		float[] along = {0, 240}, across = {16, 16};
		float level = coast ? 63 : 80, width = coast ? 4 : 16;
		var lines = ChannelVectors.of(new int[]{0, 2}, coast ? across : along, coast ? along : across, new float[]{level, level},
			new float[]{4, 4}, new float[]{width, width}, new int[]{1}, new int[]{-1}, new byte[]{ChannelVectors.END_OCEAN},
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
		if (coast) {
			for (int z = 0; z < header.height; z++) flags[(z + StoredForm.APRON_LO) * StoredForm.EDGE + 3 + StoredForm.APRON_LO] |= StoredForm.OCEAN;
		}
		var tile = new StoredForm.Tile(0, 0, new short[flags.length], null, flags, null);
		return new StoredForm(header, new StoredForm.Tile[]{tile}, vectors);
	}
}
