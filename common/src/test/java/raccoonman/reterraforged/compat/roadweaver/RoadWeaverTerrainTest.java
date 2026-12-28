package raccoonman.reterraforged.compat.roadweaver;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.compat.roadweaver.RoadWeaverTerrain.DRY;
import static raccoonman.reterraforged.compat.roadweaver.RoadWeaverTerrain.LAKE;
import static raccoonman.reterraforged.compat.roadweaver.RoadWeaverTerrain.NO_WATER;
import static raccoonman.reterraforged.compat.roadweaver.RoadWeaverTerrain.RIVER;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.RandomState;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBandTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SideSteps;
import sun.misc.Unsafe;

class RoadWeaverTerrainTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static final class World extends ServerLevel {
		Chunks chunks;
		private World() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }
		@Override public ServerChunkCache getChunkSource() { return chunks; }
	}

	private static final class Chunks extends ServerChunkCache {
		RandomState state;
		private Chunks() { super(null, null, null, null, null, null, 0, 0, false, null, null, null); }
		@Override public RandomState randomState() { return state; }
	}

	@Test
	void levelWithoutRtfTerrainReturnsNull() throws Exception {
		var field = Unsafe.class.getDeclaredField("theUnsafe");
		field.setAccessible(true);
		var allocator = (Unsafe) field.get(null);
		var world = (World) allocator.allocateInstance(World.class);
		world.chunks = (Chunks) allocator.allocateInstance(Chunks.class);
		world.chunks.state = (RandomState) allocator.allocateInstance(RandomState.class);
		assertNull(RoadWeaverTerrain.sample(world, -3, 11, 3, 2, 4));
	}

	private static GeneratorContext open(Land land) {
		var preset = TestContexts.preset();
		land.units = preset.world().properties.terrainScaler();
		return GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, land);
	}

	private static RoadWeaverTerrain.Grid sample(GeneratorContext context) {
		return RoadWeaverTerrain.sample(context, null, -3, 11, 3, 2, 4);
	}

	@Test
	void snowProtectsTheBankHeightWhileTheWorldRulesChooseItsCover() {
		var form = RiverBandTest.straight(16);
		form.header.read.valleySides = true;
		try (var reader = new FluvialReader(form)) {
			int[] previous = null;
			for (int rules : new int[] {WorldRules.EXTRA_AIR, WorldRules.RIVER_FACE_COVER}) {
				var preset = TestContexts.withRules(TestContexts.preset(), rules);
				var river = new Banks(reader, preset.world().properties.terrainScaler());
				var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 3, 2, false, river);
				try {
					var grid = RoadWeaverTerrain.sample(context, null, 0, -1, 1, 3, 1);
					assertArrayEquals(new byte[] {DRY, RIVER, DRY}, grid.kind());
					assertArrayEquals(new int[] {NO_WATER, 90, NO_WATER}, grid.waterY());
					assertEquals(100, grid.floorY()[0]);
					assertEquals(88, grid.floorY()[1]);
					assertTrue(grid.floorY()[2] > 90 && grid.floorY()[2] <= 94);
					if (previous != null) assertArrayEquals(previous, grid.floorY());
					previous = grid.floorY();
					// Check the face mark before the patch is reduced to its floor height.
					var bank = new RoadWeaverTerrain.BankPatch().read(context.generator.getHeightmap(), river,
						context.generator.marksShores(), false, 0, -1);
					assertNotNull(bank);
					assertEquals(grid.floorY()[0], context.levels.scale(bank.height));
					boolean dressed = rules == WorldRules.RIVER_FACE_COVER;
					assertEquals(dressed, (bank.fluvialFlags & Cell.BLUFF) != 0);
					assertEquals(dressed ? ColumnClass.PLACE_SCAR : ColumnClass.PLACE_NONE, ColumnClass.place(bank.fluvialClass));
				} finally {
					context.close();
				}
			}
		}
	}

	/** A one-block channel between a frozen bank and a bank that retreats into dry ledges. */
	private record Banks(FluvialReader reader, int units) implements FluvialOverlay {
		@Override public boolean owns(float x, float z) { return true; }
		@Override public Object newScratch() { return new BlockSample(); }
		@Override public void mark(Cell cell, float x, float z) {
			if (z == 0) FluvialMarks.channel(cell, 1);
			else FluvialMarks.dry(cell, FluvialLandform.BANK);
		}
		@Override public boolean compose(Cell cell, float x, float z) {
			return compose(cell, x, z, newScratch());
		}
		@Override public boolean compose(Cell cell, float x, float z, Object scratch) {
			cell.height = (z == 0 ? 88.5F : 100.5F) / units;
			if (z == 0) {
				cell.fluvialWaterLevel = 90.5F / units;
			} else {
				cell.biome = z < 0 ? BiomeType.TUNDRA : BiomeType.GRASSLAND;
				var sample = (BlockSample) scratch;
				sample.owned = true;
				sample.landform = BlockSample.BANK;
				sample.water = Double.NaN;
				sample.relict = -1;
				sample.distanceToWater = Math.abs(z);
				SideSteps.bluff(reader, (int) x, (int) z, null, sample, cell);
			}
			return true;
		}
	}

	@Test
	void failedDecisionReleasesTheLease() {
		var land = new Land();
		land.failure = new IllegalStateException("Land decision failed");
		var context = open(land);
		try {
			assertSame(land.failure, assertThrows(IllegalStateException.class, () -> sample(context)));
			assertTrue(land.readers.isEmpty());
		} finally {
			context.close();
		}
	}

	@Test
	void overlappingReadersWaitForTheDecisionAndReturnIndependentRows() throws Exception {
		var land = new Land();
		var context = open(land);
		try (var workers = Executors.newFixedThreadPool(2)) {
			var first = workers.submit(() -> sample(context));
			var second = workers.submit(() -> sample(context));
			try {
				assertTrue(land.waiting.await(10, SECONDS), "Both readers must enter intersects");
				assertEquals(2, land.readers.size());
				assertFalse(first.isDone());
				assertFalse(second.isDone());
			} finally {
				land.decided.countDown();
			}
			var a = first.get(10, SECONDS);
			var b = second.get(10, SECONDS);
			assertTrue(land.readers.isEmpty());
			assertArrayEquals(new int[] {76, 80, 84, 96, 100, 104}, a.floorY());
			assertArrayEquals(new int[] {NO_WATER, 83, 87, NO_WATER, 103, NO_WATER}, a.waterY());
			assertArrayEquals(new byte[] {DRY, RIVER, LAKE, DRY, RIVER, DRY}, a.kind());
			assertNull(a.biomes());
			assertNull(b.biomes());
			assertArrayEquals(a.floorY(), b.floorY());
			assertArrayEquals(a.waterY(), b.waterY());
			assertArrayEquals(a.kind(), b.kind());
			assertNotSame(a.floorY(), b.floorY());
			assertNotSame(a.waterY(), b.waterY());
			assertNotSame(a.kind(), b.kind());
		} finally {
			context.close();
		}
	}

	private static final class Land implements FluvialOverlay, FluvialOverlay.Lazy {
		final Set<Thread> readers = ConcurrentHashMap.newKeySet();
		final CountDownLatch waiting = new CountDownLatch(2);
		final CountDownLatch decided = new CountDownLatch(1);
		IllegalStateException failure;
		int units;

		private static void bounds(float minX, float minZ, float maxX, float maxZ) {
			assertEquals(-3F, minX);
			assertEquals(11F, minZ);
			assertEquals(5F, maxX);
			assertEquals(15F, maxZ);
		}

		@Override
		public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
			bounds(minX, minZ, maxX, maxZ);
			var reader = Thread.currentThread();
			assertTrue(readers.add(reader));
			return () -> assertTrue(readers.remove(reader));
		}

		@Override
		public boolean intersects(float minX, float minZ, float maxX, float maxZ) {
			bounds(minX, minZ, maxX, maxZ);
			assertTrue(readers.contains(Thread.currentThread()));
			if (failure != null) throw failure;
			waiting.countDown();
			try {
				assertTrue(decided.await(20, SECONDS), "The decision was never released");
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new AssertionError(e);
			}
			return true;
		}

		@Override public boolean ready(int minX, int minZ, int maxX, int maxZ) { return decided.getCount() == 0; }
		@Override public void request(int minX, int minZ, int maxX, int maxZ, Priority priority) {
			throw new AssertionError("A terrain read must wait for the tile decision");
		}

		@Override
		public boolean owns(float x, float z) {
			assertEquals(0, decided.getCount());
			return true;
		}

		@Override
		public void mark(Cell cell, float x, float z) {
			if (x == 1) FluvialMarks.channel(cell, 12);
			else if (x == 5 && z == 11) FluvialMarks.lake(cell);
		}

		@Override
		public boolean compose(Cell cell, float x, float z) {
			assertTrue(readers.contains(Thread.currentThread()));
			// Distinct X and Z slopes expose transposed grids. Half blocks avoid rounding at integer boundaries.
			float floor = 24.5F + x + 5 * z;
			cell.height = floor / units;
			if (FluvialLandform.holdsWater(cell.fluvialLandform)) cell.fluvialWaterLevel = (floor + 3) / units;
			return true;
		}
	}
}
