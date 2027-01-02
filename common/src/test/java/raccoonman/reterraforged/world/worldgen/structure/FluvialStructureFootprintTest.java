package raccoonman.reterraforged.world.worldgen.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.util.datafix.DataFixers;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.levelgen.FlatLevelSource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.flat.FlatLevelGeneratorSettings;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructureSets;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import net.minecraft.world.level.storage.LevelStorageSource;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.LakeShoreTest;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.LakeDivideTest;

class FluvialStructureFootprintTest {
	/** A view compiled before the footprint or scratch methods existed. */
	private static final class OldView implements FluvialOverlay {
		private final FluvialOverlay owner;
		private int marks, compositions;

		OldView(FluvialReader reader) {
			var island = new RealisticFluvialOverlay.Island(reader, -32, -32, 31, 31);
			this.owner = new RealisticFluvialOverlay(List.of(island), 256);
		}

		@Override public boolean owns(float x, float z) {
			return this.owner.owns(x, z);
		}

		@Override public void mark(Cell cell, float x, float z) {
			this.marks++;
			this.owner.mark(cell, x, z);
		}

		@Override public boolean compose(Cell cell, float x, float z) {
			this.compositions++;
			return this.owner.compose(cell, x, z);
		}
	}

	@Test
	void anOldViewRejectsTheFloodedNotchAndOnlyMarksDistantRoads() {
		TestContexts.bootstrapMinecraft();
		try (var reader = new FluvialReader(LakeDivideTest.shore(63))) {
			var view = new OldView(reader);
			var cell = new Cell();
			var scratch = view.newScratch();
			assertFalse(FluvialStructureFootprint.overlaps(view, new BoundingBox(-8, 100, -12, 0, 101, -12),
				cell, scratch, false, (c, x, z) -> { throw new AssertionError("distant road read terrain"); }));
			assertEquals(9, view.marks);
			assertEquals(0, view.compositions);
			assertTrue(FluvialStructureFootprint.overlaps(view, new BoundingBox(-8, 100, 5, 0, 101, 5),
				cell, scratch, false, (c, x, z) -> c.height = (x == 0 ? 100F : 101F) / 256));
			assertEquals(FluvialLandform.LAKE, cell.fluvialLandform);
			assertEquals(100F / 256, cell.fluvialWaterLevel);
		}
	}

	@Test
	void anOldViewDecidesTheTipOnIncomingGround() {
		TestContexts.bootstrapMinecraft();
		try (var reader = new FluvialReader(LakeDivideTest.shore(63))) {
			var view = new OldView(reader);
			var cell = new Cell();
			var tip = new BoundingBox(0, 100, 5, 0, 101, 5);
			for (float height : new float[]{100.25F, 100}) {
				assertEquals(height == 100, FluvialStructureFootprint.overlaps(view, tip, cell, view.newScratch(),
					false, (c, x, z) -> c.height = height / 256));
			}
			assertEquals(2, view.compositions);
		}
	}

	@Test
	void theCertificateOfTheOlderShoreSearchHasNoWordOverTheGround() {
		TestContexts.bootstrapMinecraft();
		try (var reader = new FluvialReader(LakeShoreTest.certifiedNotch())) {
			var island = new RealisticFluvialOverlay.Island(reader, -32, -32, 31, 31);
			var lake = new RealisticFluvialOverlay(List.of(island), 256);
			var cell = new Cell();
			var scratch = lake.newScratch();
			var placed = new BlockSample();
			for (float height : new float[]{101, 99.75F}) {
				reader.sampleForPlacement(0, 5, height, placed, false, RillPlan.EMPTY);
				assertEquals(height < 100, Double.isFinite(placed.water));
				assertEquals(height < 100, FluvialStructureFootprint.overlaps(lake, new BoundingBox(-8, 100, 5, 0, 101, 5),
					cell, scratch, false, (c, x, z) -> c.height = (x == 0 ? height : 101F) / 256));
			}
		}
	}

	@Test
	void aRoadFollowsTheGroundWhereItAdvancesAndWhereItHoldsTheLakeBack() {
		TestContexts.bootstrapMinecraft();
		try (var reader = new FluvialReader(LakeShoreTest.movingShore())) {
			var island = new RealisticFluvialOverlay.Island(reader, 0, 0, 1151, 1151);
			var lake = new RealisticFluvialOverlay(List.of(island), 256);
			var cell = new Cell();
			var scratch = lake.newScratch();
			var placed = new BlockSample();
			int advanced = 0, retreated = 0, unasked = 0;
			for (int z = 552; z <= 588; z++) {
				for (int x = 192; x < 448; x++) {
					// The lattice alone would end the lake at 569.
					float ground = (float) (105.375 + 0.1 * (z - 569 - 5 * Math.sin(x / 17.0)));
					reader.sampleForPlacement(x, z, ground, placed, false, RillPlan.EMPTY);
					boolean wet = placed.landform == BlockSample.LAKE;
					boolean[] asked = {false};
					boolean veto = FluvialStructureFootprint.overlaps(lake, new BoundingBox(x, 100, z, x, 101, z),
						cell, scratch, false, (c, bx, bz) -> {
							asked[0] = true;
							c.height = ground / 256;
						});
					assertEquals(wet, veto, x + "," + z);
					if (wet && z > 571) advanced++;
					if (!wet && z < 567) retreated++;
					if (!asked[0]) unasked++;
				}
			}
			assertTrue(advanced > 50 && retreated > 50 && unasked > 50, advanced + " / " + retreated + " / " + unasked);
		}
	}

	@Test
	void aRoadMayEndOnTheHighDivideButNotOnTheLakeAtEqualHeight() {
		TestContexts.bootstrapMinecraft();
		try (var reader = new FluvialReader(LakeDivideTest.shore(63))) {
			var island = new RealisticFluvialOverlay.Island(reader, -32, -32, 31, 31);
			var lake = new RealisticFluvialOverlay(List.of(island), 256);
			var road = new BoundingBox(-8, 100, 4, 0, 101, 5);
			Cell sample = new Cell();
			var scratch = lake.newScratch();
			assertFalse(FluvialStructureFootprint.overlaps(lake, road, sample, scratch, false, (c, x, z) -> c.height = 101F / 256));
			var tip = new BoundingBox(-8, 100, 5, 0, 101, 5);
			for (float height : new float[]{100, 100.25F}) {
				var reads = new java.util.ArrayList<BlockPos>();
				boolean wet = FluvialStructureFootprint.overlaps(lake, tip, sample, scratch, false, (cell, x, z) -> {
					assertTrue(x >= -1, "a road clear of the shore never asks for terrain, but did at " + x);
					reads.add(new BlockPos((int) x, 0, (int) z));
					cell.height = (x == 0 ? height : 101F) / 256;
				});
				assertEquals(height == 100, wet);
				assertTrue(reads.contains(new BlockPos(0, 0, 5)));
			}
		}
	}

	@Test
	void aSingleWetColumnUnderARealVillageRoadRejectsTheStart(@TempDir Path root) throws Exception {
		VillageFixture fixture = villageFixture(root);
		StructureStart start = fixture.start();
		BlockPos corner = fixture.roadCorner();
		assertTrue(start.isValid());
		assertEquals(TerrainAdjustment.BEARD_THIN, start.getStructure().terrainAdaptation());
		assertTrue(horizontalDistance(corner, fixture.anchor()) > 8, "village has no separate road footprint to exercise");
		System.out.printf("[structures] seed=%d candidate=%s start=%s road=%s pieces=%d%n",
			fixture.seed(), start.getChunkPos(), fixture.anchor(), corner, start.getPieces().size());

		assertFalse(FluvialStructureFootprint.overlapsWater(start, null));
		assertFalse(FluvialStructureFootprint.overlapsWater(start, new PointOverlay(corner, FluvialLandform.BANK)));
		assertFalse(FluvialStructureFootprint.overlapsWater(start, new PointOverlay(corner, FluvialLandform.SEA)));
		for (byte water : new byte[] {FluvialLandform.CHANNEL, FluvialLandform.LAKE}) {
			PointOverlay overlay = new PointOverlay(corner, water);
			assertTrue(FluvialStructureFootprint.overlapsWater(start, overlay), "wet road corner " + corner);
			assertEquals(overlay.retains, overlay.releases, "the early exit must release its overlay lease");
		}
		var gapOverlay = new PointOverlay(fixture.gap(), FluvialLandform.CHANNEL);
		assertFalse(FluvialStructureFootprint.overlapsWater(start, gapOverlay), "water between pieces may pass through the village");
		assertEquals(0, gapOverlay.reads, "the outer start box must not be scanned");
		var pieces = new PiecesContainer(start.getPieces());
		assertEquals(TerrainAdjustment.BURY, fixture.stronghold().terrainAdaptation());
		assertTrue(fixture.bastion() instanceof JigsawStructure);
		assertEquals(TerrainAdjustment.NONE, fixture.bastion().terrainAdaptation());
		var skipped = new PointOverlay(corner, FluvialLandform.CHANNEL);
		assertFalse(FluvialStructureFootprint.overlapsWater(new StructureStart(fixture.stronghold(), start.getChunkPos(), 0, pieces), skipped));
		assertFalse(FluvialStructureFootprint.overlapsWater(new StructureStart(fixture.bastion(), start.getChunkPos(), 0, pieces), skipped));
		assertFalse(FluvialStructureFootprint.overlapsWater(StructureStart.INVALID_START, skipped));
		assertEquals(0, skipped.retains, "ineligible starts must not query the overlay");
	}

	record VillageFixture(long seed, StructureStart start, BlockPos anchor, BlockPos roadCorner, BlockPos gap, int firstFreeY,
			Structure stronghold, Structure bastion) {}

	static VillageFixture villageFixture(Path root) throws Exception {
		TestContexts.bootstrapMinecraft();
		var packs = ServerPacksSource.createVanillaTrustedRepository();
		packs.reload();
		packs.setSelected(List.of("vanilla"));
		try (var resources = new MultiPackResourceManager(PackType.SERVER_DATA, packs.openAllSelected());
				var storage = LevelStorageSource.createDefault(root).createAccess("village-footprint")) {
			var layers = RegistryLayer.createRegistryAccess();
			var worldgen = RegistryDataLoader.load(resources, layers.getAccessForLoading(RegistryLayer.WORLDGEN), RegistryDataLoader.WORLDGEN_REGISTRIES);
			var registries = layers.replaceFrom(RegistryLayer.WORLDGEN, worldgen).getAccessForLoading(RegistryLayer.DIMENSIONS);
			var structures = registries.registryOrThrow(Registries.STRUCTURE);
			var generator = new FlatLevelSource(FlatLevelGeneratorSettings.getDefault(registries.lookupOrThrow(Registries.BIOME),
				registries.lookupOrThrow(Registries.STRUCTURE_SET), registries.lookupOrThrow(Registries.PLACED_FEATURE)));
			var templates = new StructureTemplateManager(resources, storage, DataFixers.getDataFixer(), BuiltInRegistries.BLOCK.asLookup());
			long seed = 0L;
			var village = structures.getOrThrow(BuiltinStructures.VILLAGE_PLAINS);
			var villageSet = registries.registryOrThrow(Registries.STRUCTURE_SET).getOrThrow(BuiltinStructureSets.VILLAGES);
			var placement = (RandomSpreadStructurePlacement) villageSet.placement();
			ChunkPos candidate = placement.getPotentialStructureChunk(seed, 0, 0);
			assertEquals(new ChunkPos(15, 2), candidate);
			var height = LevelHeightAccessor.create(-64, 384);
			var settings = registries.lookupOrThrow(Registries.NOISE_SETTINGS).getOrThrow(NoiseGeneratorSettings.OVERWORLD).value();
			var random = RandomState.create(settings, registries.lookupOrThrow(Registries.NOISE), seed);
			Predicate<Holder<Biome>> plains = biome -> biome.is(Biomes.PLAINS);
			var stub = village.findValidGenerationPoint(new Structure.GenerationContext(registries, generator, generator.getBiomeSource(),
				random, templates, seed, candidate, height, plains)).orElseThrow();
			var start = village.generate(registries, generator, generator.getBiomeSource(), random, templates, seed, candidate, 0, height, plains);
			// The stock village's most distant terrain-matching piece corner, well beyond CellTest's 8-block clearance.
			var corner = start.getPieces().stream().filter(piece -> piece instanceof PoolElementStructurePiece pool
				&& pool.getElement().getProjection() == StructureTemplatePool.Projection.TERRAIN_MATCHING)
				.map(piece -> piece.getBoundingBox()).flatMap(box -> corners(box).stream())
				.max((a, b) -> Integer.compare(horizontalDistance(a, stub.position()), horizontalDistance(b, stub.position()))).orElseThrow();
			int surface = generator.getFirstFreeHeight(corner.getX(), corner.getZ(), Heightmap.Types.WORLD_SURFACE_WG, height, random);
			return new VillageFixture(seed, start, stub.position(), corner, horizontalGap(start), surface,
				structures.getOrThrow(BuiltinStructures.STRONGHOLD), structures.getOrThrow(BuiltinStructures.BASTION_REMNANT));
		}
	}

	private static List<BlockPos> corners(BoundingBox box) {
		return List.of(new BlockPos(box.minX(), 0, box.minZ()), new BlockPos(box.minX(), 0, box.maxZ()),
			new BlockPos(box.maxX(), 0, box.minZ()), new BlockPos(box.maxX(), 0, box.maxZ()));
	}

	private static int horizontalDistance(BlockPos a, BlockPos b) {
		return Math.max(Math.abs(a.getX() - b.getX()), Math.abs(a.getZ() - b.getZ()));
	}

	private static BlockPos horizontalGap(StructureStart start) {
		BoundingBox whole = start.getBoundingBox();
		for (int z = whole.minZ() + 12; z <= whole.maxZ() - 12; z++) {
			for (int x = whole.minX() + 12; x <= whole.maxX() - 12; x++) {
				BlockPos at = new BlockPos(x, 0, z);
				if (start.getPieces().stream().noneMatch(piece -> contains(piece.getBoundingBox(), at))) {
					return at;
				}
			}
		}
		throw new AssertionError("The village has no gap between its pieces");
	}

	private static boolean contains(BoundingBox box, BlockPos at) {
		return box.minX() <= at.getX() && at.getX() <= box.maxX() && box.minZ() <= at.getZ() && at.getZ() <= box.maxZ();
	}

	/** Owns only one column, with a compatible rectangle preflight and one reusable scratch per start. */
	static final class PointOverlay implements FluvialOverlay {
		private final BlockPos at;
		private final byte landform;
		private final Object scratch = new Object();
		private int retains;
		private int releases;
		private int reads;

		PointOverlay(BlockPos at, byte landform) {
			this.at = at;
			this.landform = landform;
		}

		@Override
		public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
			this.retains++;
			return () -> this.releases++;
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
			assertEquals(this.releases + 1, this.retains, "rectangle preflight must hold its lease");
			return minX <= this.at.getX() && this.at.getX() <= maxX && minZ <= this.at.getZ() && this.at.getZ() <= maxZ;
		}

		@Override
		public boolean owns(float x, float z) {
			this.reads++;
			return x == this.at.getX() && z == this.at.getZ();
		}

		@Override
		public Object newScratch() {
			return this.scratch;
		}

		@Override
		public void mark(Cell cell, float x, float z, Object scratch) {
			assertTrue(scratch == this.scratch);
			assertEquals(this.releases + 1, this.retains, "point read must hold its lease");
			assertTrue(x == this.at.getX() && z == this.at.getZ());
			cell.fluvialLandform = this.landform;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			throw new AssertionError("the structure scan must reuse its scratch");
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			throw new AssertionError("the structure scan only needs the overlay's mark");
		}
	}
}
