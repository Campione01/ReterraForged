package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileFilterWitness.field;

import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomePatches;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialTile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileFilterWitness;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay.Island;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverBandTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TileWork;

class LazyFluvialTileTest {
	private static final int X = 4, Z = 6; // core 128..159, 192..223

	enum Coast { ONE, TWO, REFUSED }

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private static LazyFluvialOverlay landscape(Coast coast) {
		var world = new SyntheticLandmasses();
		var first = world.add(new Land(1, SyntheticLandmasses.nodes(0, 1), 0, 0, 144, 400, 0));
		if (coast != Coast.ONE) world.add(new Land(2, SyntheticLandmasses.nodes(1, 1), 148, 0, 400, 400, 3));
		var keeper = new LandmassKeeper() {
			@Override public Kept recall(LandmassSource.Plan plan) {
				if (plan.start() == first.start) {
					var river = RiverBandTest.table(RiverBandTest.straight(16));
					river.header.read.softWaters = false;
					var island = new Island(new FluvialReader(river), 0, 0, coast == Coast.ONE ? 400 : 144, 400);
					return new Kept(island, null, false, true, 0, null, 0);
				}
				if (coast == Coast.REFUSED) return new Kept(null, new LandmassSource.Refused("TOO_LARGE", "coast"), false, true, 0, null, 0);
				return new Kept(world.landOf(plan.start()).island(), null, false, true, 0, null, 0);
			}

			@Override public Kept keep(LandmassSource.Plan plan, int budget, LandmassSource.Computed computed, int workers) {
				throw new AssertionError("expected recall");
			}

			@Override public Kept refuse(LandmassSource.Plan plan, int budget, LandmassSource.Refused refusal) {
				throw new AssertionError("expected recall");
			}
		};
		return world.overlay(LocalSeaRules.PROVISIONAL, Exploration.inMemory(1).withKeeper(keeper));
	}

	private static GeneratorContext context(FluvialOverlay overlay) {
		var preset = TestContexts.preset().forNewWorld();
		preset.biomes().enabled = true;
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 1, 2, false, overlay);
		context.generator.setExecutor(Runnable::run);
		return context;
	}

	// The same owner through a foreign lazy wrapper, without tile selections.
	private static FluvialOverlay points(LazyFluvialOverlay overlay) {
		return (FluvialOverlay) Proxy.newProxyInstance(FluvialOverlay.class.getClassLoader(),
			new Class<?>[]{FluvialOverlay.class, FluvialOverlay.Lazy.class}, (proxy, method, args) -> method.invoke(overlay, args));
	}

	private static Tile pack(Tile tile) throws Exception {
		var of = Class.forName(Tile.class.getPackageName() + ".PackedTile").getDeclaredMethod("of", Tile.class);
		of.setAccessible(true);
		return (Tile) of.invoke(null, tile);
	}

	private static BiomePatches banks(GeneratorContext context) {
		try (var scope = HydrologySearch.open(context.generator.getFluvialOverlay(), false)) {
			return context.generator.locateBanks(X, Z);
		}
	}

	@ParameterizedTest
	@EnumSource(Coast.class)
	void packedRowsSitesSnowAndSearchMatchPointLookups(Coast coast) throws Exception {
		try (var overlay = landscape(coast)) {
			var old = context(points(overlay));
			var current = context(overlay);
			try {
				var left = old.generator.generate(X, Z).join();
				var right = current.generator.generate(X, Z).join();
				assertTrue(overlay.owns(140, 200));
				assertEquals(coast != Coast.REFUSED, overlay.owns(157, 200));
				if (coast != Coast.ONE) assertFalse(overlay.owns(145, 200), "sea between islands");
				assertEquals(TileFilterWitness.composed(left), TileFilterWitness.composed(right));
				var expected = banks(old);
				var actual = banks(current);
				try (Tile a = pack(left); Tile b = pack(right)) {
					var rows = (byte[][]) field(a, "rows");
					for (int i = 0; i < rows.length; i++) assertArrayEquals(rows[i], ((byte[][]) field(b, "rows"))[i]);
					var snow = Tile.class.getDeclaredField("snowCaps");
					snow.setAccessible(true);
					assertNotNull(snow.get(a));
					assertNotNull(snow.get(b));
					int margin = a.getBlockSize().border() >> 2;
					for (int z = 0; z < 8; z++) {
						for (int x = 0; x < 8; x++) {
							int site = a.getChunkReader(x >> 2, z >> 2).site(x * 4, z * 4);
							assertNotEquals(-1, site);
							assertEquals(site, b.getChunkReader(x >> 2, z >> 2).site(x * 4, z * 4));
							assertEquals(a.smallSummit(x, z), b.smallSummit(x, z));
							if ((x & 3) == 0 && (z & 3) == 0)
								assertEquals(expected.chunk(margin + x, margin + z), actual.chunk(margin + x, margin + z));
						}
					}
				}
			} finally {
				current.close();
				old.close();
			}
		}
	}

	@Test
	void sharedReaderTablesCountOnceAndEachPlacementLaneAddsItsOwnShore() throws ReflectiveOperationException {
		var river = RiverBandTest.table(RiverBandTest.straight(16));
		river.header.read.riffleFronts = true;
		river.header.read.softWaters = true;
		try (var reader = new FluvialReader(river); var lane = reader.placementLane()) {
			var arrays = new IdentityHashMap<Object, Long>();
			var continents = new long[0];
			LazyFluvialOverlay.readerArrays(arrays, new Island(reader, 0, 0, 400, 400, continents));
			assertEquals(reader.derivedBytes(), arrays.get(field(reader, "derived")));
			long initial = arrays.values().stream().mapToLong(Long::longValue).sum();
			LazyFluvialOverlay.readerArrays(arrays, new Island(lane, 0, 0, 400, 400, continents));
			long own = lane.derivedBytes() - reader.derivedBytes();
			assertTrue(own > 0);
			assertEquals(initial + own, arrays.values().stream().mapToLong(Long::longValue).sum());
		}
	}

	@Test
	void retirementDropsIdleTilesAndRefusesLateFills() throws ReflectiveOperationException {
		try (var lazy = landscape(Coast.ONE)) {
			var active = lazy.forTile(1);
			var fill = active.forFill();
			var old = (TileWork.Pool) field(field(active, "work"), "pool");
			lazy.forTile(1).finish();
			active.forFill().finish();
			assertTrue(old.idleBytes() > 0);
			lazy.release();
			assertEquals(0, old.idleBytes());
			assertNotNull(fill.newScratch());
			fill.finish();
			active.finish();
			assertEquals(0, old.idleBytes());
		}
	}

	@Test
	void cancelledAndRejectedTilesReturnStorageOnlyAfterAcceptedFillsSettle() throws ReflectiveOperationException {
		try (var lazy = landscape(Coast.ONE)) {
			var context = context(lazy);
			try {
				var pool = (TileWork.Pool) ((AtomicReference<?>) field(lazy, "tilePool")).get();
				var pending = new ArrayDeque<Runnable>();
				context.generator.setExecutor(task -> {
					if (!pending.isEmpty()) throw new RejectedExecutionException();
					pending.add(task);
				});
				assertThrows(RejectedExecutionException.class, () -> context.generator.generate(X, Z));
				assertEquals(0, pool.idleBytes());
				pending.remove().run();
				long returned = pool.idleBytes();
				assertTrue(returned > 0);
				context.generator.setExecutor(pending::add);
				var cancelled = context.generator.generate(X, Z);
				assertTrue(cancelled.cancel(false));
				assertTrue(pool.idleBytes() < returned);
				while (!pending.isEmpty()) pending.remove().run();
				assertTrue(pool.idleBytes() >= returned);
				long resident = lazy.readerMemory().residentBytes();
				long idle = pool.idleBytes();
				lazy.release();
				assertEquals(resident - idle, lazy.readerMemory().residentBytes());
			} finally {
				context.close();
			}
		}
	}

	@Test
	void generationReadsTheMarkedProjectionFromTheOwnerTable() {
		try (var lazy = landscape(Coast.ONE)) {
			var read = new AtomicBoolean();
			var watched = (FluvialOverlay) Proxy.newProxyInstance(FluvialOverlay.class.getClassLoader(),
				new Class<?>[]{FluvialOverlay.class, FluvialOverlay.Lazy.class, FluvialTile.Source.class}, (proxy, method, args) -> {
					var result = method.invoke(lazy, args);
					return method.getName().equals("forTile") ? watch((FluvialTile) result, read) : result;
				});
			var context = context(watched);
			try (var tile = context.generator.generate(X, Z).join()) {
				assertTrue(read.get(), "the lazy generator must read a filled channel row");
			} finally {
				context.close();
			}
		}
	}

	private static FluvialTile watch(FluvialTile tile, AtomicBoolean read) {
		return (FluvialTile) Proxy.newProxyInstance(FluvialTile.class.getClassLoader(), new Class<?>[]{FluvialTile.class},
			(proxy, method, args) -> {
				if (!(method.getName().equals("compose") || method.getName().equals("composeWithShores"))
						|| args.length != 4 || (float) args[1] != 140 || (float) args[2] != 200) return method.invoke(tile, args);
				Object selected = field(tile, "selected");
				int index = (int) field(selected, "selectedColumn");
				Object channels = field(field(selected, "tileOwners"), "channels");
				int chunk = index >> 8, slot = index & 255;
				assertEquals(5, ((short[]) field(channels, "flags"))[index] & 5, "known chord");
				assertTrue(((int[][]) field(channels, "segments"))[chunk][slot] > 0);
				// A fresh projection onto the straight channel would return the original parameter.
				double[] samples = ((double[][]) field(channels, "samples"))[chunk];
				assertNotEquals(0.75, samples[3 * slot]);
				samples[3 * slot] = 0.75;
				var result = method.invoke(tile, args);
				assertEquals(0.75, (double) field(args[3], "waterParameter"));
				read.set(true);
				return result;
			});
	}
}
