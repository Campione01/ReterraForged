package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.CleanupMode;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SolvedLandmasses.Land;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezePolicy;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlacement;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FreezeTestChunk;

class BoundedOverlayResidencyTest {
	@Test
	void cancellingATileConsumerStillReleasesThePagesAfterTheBatchesSettle() {
		TestContexts.bootstrapMinecraft();
		var retained = new AtomicInteger();
		var overlay = new FluvialOverlay() {
			@Override
			public ReadLease retain(float minX, float minZ, float maxX, float maxZ) {
				retained.incrementAndGet();
				return retained::decrementAndGet;
			}

			@Override public boolean owns(float x, float z) { return false; }
			@Override public void mark(Cell cell, float x, float z) { }
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
		};
		var preset = TestContexts.preset();
		var context = GeneratorContext.makeUncached(preset, TestContexts.noise(preset), 0, 1, 0, 1, overlay);
		var batches = new ArrayDeque<Runnable>();
		try {
			context.generator.setExecutor(batches::add);
			var abandoned = context.generator.generate(0, 0);
			assertEquals(1, retained.get());
			assertTrue(abandoned.cancel(false));
			assertEquals(1, retained.get(), "the running tile inputs must stay pinned");
			for (Runnable batch; (batch = batches.poll()) != null;) batch.run();
			assertEquals(0, retained.get(), "the last batch must release the lease even when the consumer cancelled");
			assertTrue(abandoned.isCancelled());
		} finally {
			context.close();
		}
	}

	@Test
	void retiresColdLandWithoutLosingPinnedTileInputsOrRedoingSolves(@TempDir(cleanup = CleanupMode.NEVER) Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(directory);
		var store = LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> { });
		var world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1), third = world.add(2);
		try (var overlay = overlay(store, world)) {
			try (var lease = overlay.retain(first.landX, first.landZ, first.landX, first.landZ)) {
				assertTrue(overlay.intersects(first.landX, first.landZ, first.landX, first.landZ));
				var firstHandle = overlay.screenKnownLandmass(first.id);
				assertTrue(overlay.owns(second.landX, second.landZ));
				assertTrue(overlay.owns(third.landX, third.landZ));
				assertEquals(1, overlay.landmasses().size(), "the strong resident history exceeds its cap");
				for (int i = 1; i <= 4; i++) assertFalse(overlay.owns(i * 1_000_000, 0));
				assertTrue(FluvialOverlay.ready(overlay, first.landX, first.landZ, first.landX, first.landZ));
				assertSame(firstHandle, overlay.screenKnownLandmass(first.id), "a held page keeps the canonical flight identity");
				assertTrue(overlay.owns(first.landX, first.landZ));
			}
			assertFalse(overlay.owns(5_000_000, 0));
			assertFalse(FluvialOverlay.ready(overlay, first.landX, first.landZ, first.landX, first.landZ),
				"an expired page cannot be passively reported as resident");
			assertTrue(overlay.owns(first.landX, first.landZ));
			assertEquals(3, world.computes(), "page re-discovery did not repeat a compute");
		}
		try (var reopened = overlay(LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> { }), world)) {
			assertTrue(reopened.owns(first.landX, first.landZ));
			assertTrue(reopened.owns(second.landX, second.landZ));
			assertTrue(reopened.owns(third.landX, third.landZ));
			assertEquals(3, world.computes(), "cold READY entries must be recalled from the store");
		}
	}

	/** A tile outlives the land it was made from. A wrapper says then that this land is not there, and a water plan must not go past it. */
	@Test
	void theQuestionsOfAWaterPlanDoNotOpenLandThatAWrapperHoldsBack(@TempDir(cleanup = CleanupMode.NEVER) Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(directory);
		var world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1);
		int x = first.landX, z = first.landZ;
		int[] box = { x - 8, z - 8, x + 8, z + 8 };
		var later = new IllegalStateException("later");
		try (var overlay = overlay(LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> { }), world)) {
			assertTrue(overlay.owns(x, z));
			for (boolean refuses : new boolean[] { true, false }) {
				assertTrue(overlay.owns(second.landX, second.landZ));
				assertFalse(overlay.owns(5_000_000, 0));
				assertFalse(FluvialOverlay.ready(overlay, x, z, x, z), "the first land is still there");
				var wrapper = new FluvialOverlay() {
					@Override public boolean owns(float x, float z) {
						if (refuses) throw later;
						return false;
					}
					@Override public void mark(Cell cell, float x, float z) { overlay.mark(cell, x, z); }
					@Override public boolean compose(Cell cell, float x, float z) { return overlay.compose(cell, x, z); }
					@Override public FluvialOverlay searchOwner() { return overlay; }
				};
				for (boolean broad : new boolean[] { true, false }) {
					if (refuses) assertSame(later, assertThrows(IllegalStateException.class, () -> RiverLevels.highest(wrapper, x, z, box, broad)));
					else assertEquals(Double.POSITIVE_INFINITY, RiverLevels.highest(wrapper, x, z, box, broad), "nothing is known of it");
				}
				if (refuses) assertSame(later, assertThrows(IllegalStateException.class, () -> SoftWaterColumns.at(wrapper, x, z)));
				else assertFalse(SoftWaterColumns.at(wrapper, x, z));
				assertFalse(FluvialOverlay.ready(overlay, x, z, x, z), "a question has opened the land behind the wrapper, refuses " + refuses);
			}
			assertEquals(Double.NEGATIVE_INFINITY, RiverLevels.highest(overlay, x, z, box, true), "the overlay itself fetches its own land");
			assertTrue(FluvialOverlay.ready(overlay, x, z, x, z));
			assertEquals(2, world.computes());
		}
	}

	@Test
	void weatherKeepsGeneratedTaigaWaterLiquidWhenItsOwningPageIsEvicted(@TempDir(cleanup = CleanupMode.NEVER) Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(directory);
		var store = LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> { });
		var world = new SolvedLandmasses();
		Land first = world.add(0), second = world.add(1);
		ChunkPos pos = new ChunkPos(first.landX >> 4, first.landZ >> 4);
		BlockPos water = new BlockPos(pos.getBlockX(8), 280, pos.getBlockZ(8));
		int x = water.getX(), z = water.getZ();
		var biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		var taiga = biomes.getOrThrow(Biomes.TAIGA);
		var plains = biomes.getOrThrow(Biomes.PLAINS);
		var manager = new BiomeManager((qx, qy, qz) -> taiga, 0L);
		var chunk = new FreezeTestChunk(pos, plains);
		var stone = Blocks.STONE.defaultBlockState();
		var saved = new CompoundTag();
		try (var overlay = overlay(store, world)) {
			try (var lease = overlay.retain(x, z, x, z)) {
				assertTrue(overlay.owns(x, z));
				assertTrue(FluvialOverlay.ready(overlay, x, z, x, z));
				// Fix the shape and alpine elevation on the resident landmass so the weather witness is stable.
				var levels = new Levels(384, 63);
				var sample = new Cell();
				var plan = FluvialWaterPlanner.plan(levels, (bx, bz) -> {
					sample.reset();
					sample.height = 277.5F / levels.worldHeight;
					if (bz >= z) {
						sample.fluvialLandform = FluvialLandform.CHANNEL;
						sample.fluvialWaterLevel = 280.5F / levels.worldHeight;
					}
					return sample;
				}, pos.getMinBlockX(), pos.getMinBlockZ(), FluvialWaterPlacement.freezer(manager));
				FluvialWaterPlacement.apply(chunk, manager, plan, stone);
				assertSame(Blocks.WATER.defaultBlockState(), chunk.getBlockState(water));
				assertSame(stone, chunk.getBlockState(water.north()), "dry sealed bank makes it a weather-freeze edge");
				assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(chunk.reader(), water));
				FluvialFreezeProtection.write(chunk, saved);
			}
			assertTrue(overlay.owns(second.landX, second.landZ));
			assertFalse(overlay.owns(5_000_000, 0));
			assertFalse(FluvialOverlay.ready(overlay, x, z, x, z), "a real expired page must take the cold side of the old check");
			var reloaded = new FreezeTestChunk(pos, plains);
			reloaded.setBlockState(water, chunk.getBlockState(water), false);
			reloaded.setBlockState(water.north(), chunk.getBlockState(water.north()), false);
			assertTrue(taiga.value().shouldFreeze(reloaded.reader(), water), "a residency-gated weather fallback freezes this vanilla edge");
			assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(chunk.reader(), water), "residency-gated weather mutant refreezes the loaded taiga river");
			FluvialFreezeProtection.read(reloaded, saved);
			assertFalse(FluvialFreezePolicy.allowsVanillaFreeze(reloaded.reader(), water), "the same veto survives chunk unload and load");
			assertFalse(FluvialOverlay.ready(overlay, x, z, x, z), "weather must not reopen the page");
			assertEquals(2, world.computes());
		}
	}

	private static LazyFluvialOverlay overlay(LandmassStore store, SolvedLandmasses world) {
		CoarseLandBitmap bitmap = world.bitmap();
		var source = new LandmassSource() {
			@Override
			public boolean supportsCellDiscovery() {
				return true;
			}

			@Override
			public CellDiscovery discoverCell(int x, int z, int reach) {
				return new CellDiscovery(bitmap.land(x, z) ? world.locate(x, z) : List.of(), null);
			}

			@Override
			public List<Plan> locate(int x, int z) {
				return world.locate(x, z);
			}

			@Override
			public Outcome compute(Plan plan, Work work) {
				return world.compute(plan, work);
			}
		};
		return new LazyFluvialOverlay(bitmap, source, LocalSeaRules.PROVISIONAL, StoreLandmasses.UNITS,
			Exploration.stored(store, FluvialQuality.BALANCED, 4), 1, 1);
	}
}
