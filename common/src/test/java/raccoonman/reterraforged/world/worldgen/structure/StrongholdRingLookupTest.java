package raccoonman.reterraforged.world.worldgen.structure;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.DensityFunction;
import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.SpawnIsland;

/**
 * The lookup a REALISTIC world's stronghold rings are placed from: inside a ring search it gives the cells of REALISTIC off (no
 * overlay, no tile), outside it gives the world's own cells with the overlay; the boundary holds per thread and through the cell
 * the density functions keep per thread; and only the strongholds' searches in a REALISTIC world are wrapped.
 */
@ExtendWith(TestDeadlines.class)
@Timeout(value = TestDeadlines.WATCHDOG_MULTIPLIER * 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class StrongholdRingLookupTest {
	static RealIslandFixture fixture;
	static GeneratorContext withOverlay, off;

	@BeforeAll
	static void setUp() {
		TestContexts.bootstrapMinecraft();
		fixture = RealIslandFixture.get();
		withOverlay = fixture.context();
		off = GeneratorContext.makeCached(fixture.preset, fixture.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, null);
	}

	static List<String> differences(Cell a, Cell b) throws IllegalAccessException {
		List<String> differ = new ArrayList<>();
		for (Field field : Cell.class.getDeclaredFields()) {
			if (Modifier.isStatic(field.getModifiers())) {
				continue;
			}
			field.setAccessible(true);
			Object x = field.get(a), y = field.get(b);
			boolean same = x instanceof Float f && y instanceof Float g ? Float.floatToRawIntBits(f) == Float.floatToRawIntBits(g) : java.util.Objects.equals(x, y);
			if (!same) {
				differ.add(field.getName());
			}
		}
		return differ;
	}

	static Cell cell(raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup lookup, int x, int z) {
		Cell cell = new Cell();
		lookup.applyCell(cell, x, z, false, true);
		return cell;
	}

	static <T> T inRingSearch(StrongholdRingLookup lookup, Supplier<T> search) {
		return StrongholdRingLookup.forRings(lookup, true, search).get();
	}

	@Test
	void aRingSearchReadsTheCellsOfRealisticOffAndEverythingElseTheWorldsCellsWithTheOverlay() throws Exception {
		StrongholdRingLookup lookup = new StrongholdRingLookup(withOverlay);
		int[] box = fixture.box;
		int changedByTheOverlay = 0, points = 0;
		for (int z = box[1]; z <= box[3]; z += Math.max(1, (box[3] - box[1]) / 24)) {
			for (int x = box[0]; x <= box[2]; x += Math.max(1, (box[2] - box[0]) / 24)) {
				points++;
				int px = x, pz = z;
				Cell outside = cell(lookup, x, z), world = cell(withOverlay.lookup, x, z);
				assertEquals(List.of(), differences(outside, world), "outside a ring search at " + x + ", " + z);
				Cell inside = inRingSearch(lookup, () -> cell(lookup, px, pz)), plain = cell(off.lookup, x, z);
				assertEquals(List.of(), differences(inside, plain), "inside a ring search at " + x + ", " + z);
				changedByTheOverlay += differences(world, plain).isEmpty() ? 0 : 1;
			}
		}
		assertTrue(changedByTheOverlay > points / 10, "the overlay changed only " + changedByTheOverlay + " of " + points + " cells: nothing tested");
	}

	@Test
	void theCellTheDensityFunctionsKeepPerThreadNeverCrossesTheBoundary() {
		StrongholdRingLookup lookup = new StrongholdRingLookup(withOverlay);
		int[] point = heightChangedByTheOverlay();
		CellSampler height = new CellSampler(() -> lookup, CellSampler.Field.HEIGHT);
		DensityFunction.SinglePointContext at = new DensityFunction.SinglePointContext(point[0], 64, point[1]);
		double world = height.compute(at);
		double own = inRingSearch(lookup, () -> height.compute(at));
		double again = height.compute(at);
		assertEquals(cell(off.lookup, point[0], point[1]).height, own, 0.0, "the ring search read the cell the thread kept from before");
		assertEquals(world, again, 0.0, "after the ring search the thread kept its cell");
		assertNotEquals(world, own);
	}

	@Test
	void theBoundaryHoldsPerThread() throws Exception {
		StrongholdRingLookup lookup = new StrongholdRingLookup(withOverlay);
		int[] point = heightChangedByTheOverlay();
		CountDownLatch inside = new CountDownLatch(1), release = new CountDownLatch(1);
		AtomicReference<Float> searched = new AtomicReference<>();
		Thread ring = new Thread(() -> searched.set(inRingSearch(lookup, () -> {
			inside.countDown();
			try {
				TestDeadlines.await(release, 60, TimeUnit.SECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			assertTrue(StrongholdRingLookup.placing());
			return cell(lookup, point[0], point[1]).height;
		})), "ring-search");
		ring.start();
		assertTrue(TestDeadlines.await(inside, 60, TimeUnit.SECONDS));
		assertFalse(StrongholdRingLookup.placing(), "a ring search on another thread scoped this one");
		assertEquals(cell(withOverlay.lookup, point[0], point[1]).height, cell(lookup, point[0], point[1]).height, 0.0F, "this thread lost the overlay");
		release.countDown();
		TestDeadlines.join(ring, 60, TimeUnit.SECONDS);
		assertEquals(cell(off.lookup, point[0], point[1]).height, searched.get(), 0.0F);
	}

	@Test
	void onlyTheStrongholdsSearchesOfARealisticWorldAreWrappedAndTheScopeEndsWithTheSearch() {
		Supplier<String> search = () -> "found";
		StrongholdRingLookup lookup = new StrongholdRingLookup(withOverlay);
		assertSame(search, StrongholdRingLookup.forRings(off.lookup, true, search), "REALISTIC off");
		assertSame(search, StrongholdRingLookup.forRings(null, true, search), "a level without RTF's context");
		assertSame(search, StrongholdRingLookup.forRings(lookup, false, search), "another ring structure");
		Supplier<String> wrapped = StrongholdRingLookup.forRings(lookup, true, search);
		assertNotSame(search, wrapped);
		assertFalse(StrongholdRingLookup.placing());
		assertEquals("found", StrongholdRingLookup.forRings(lookup, true, () -> StrongholdRingLookup.placing() ? "found" : "outside").get());
		assertFalse(StrongholdRingLookup.placing(), "the scope outlived the search");
		assertThrows(IllegalStateException.class, () -> StrongholdRingLookup.forRings(lookup, true, () -> {
			throw new IllegalStateException("a failed search");
		}).get());
		assertFalse(StrongholdRingLookup.placing(), "the scope outlived a failed search");
	}

	@Test
	void nestedRingSearchesUseOnlyTheirOwnLookupAndRestoreTheCallerOnFailure() {
		StrongholdRingLookup outer = new StrongholdRingLookup(withOverlay);
		StrongholdRingLookup inner = new StrongholdRingLookup(withOverlay);
		int[] point = heightChangedByTheOverlay();
		DensityFunction.SinglePointContext at = new DensityFunction.SinglePointContext(point[0], 64, point[1]);
		CellSampler outerHeight = new CellSampler(() -> outer, CellSampler.Field.HEIGHT);
		CellSampler innerHeight = new CellSampler(() -> inner, CellSampler.Field.HEIGHT);
		double world = cell(withOverlay.lookup, point[0], point[1]).height;
		double terrain = cell(off.lookup, point[0], point[1]).height;
		IllegalStateException fault = new IllegalStateException("the nested search failed");
		assertEquals(world, outerHeight.compute(at), 0.0);
		inRingSearch(outer, () -> {
			assertEquals(terrain, outerHeight.compute(at), 0.0);
			assertEquals(world, innerHeight.compute(at), 0.0);
			assertSame(fault, assertThrows(IllegalStateException.class, () -> inRingSearch(inner, () -> {
				assertEquals(terrain, innerHeight.compute(at), 0.0);
				assertEquals(world, outerHeight.compute(at), 0.0);
				throw fault;
			})));
			assertEquals(terrain, outerHeight.compute(at), 0.0);
			return null;
		});
		assertEquals(world, outerHeight.compute(at), 0.0);
		assertFalse(StrongholdRingLookup.placing());
	}

	@Test
	void spawnSearchScopesItsWorldLookupAndCanRetryAfterFailure() {
		GeneratorContext spawnContext = fixture.context();
		StrongholdRingLookup other = new StrongholdRingLookup(withOverlay);
		try {
			spawnContext.lookup = new StrongholdRingLookup(spawnContext);
			SpawnIsland spawn = SpawnIsland.of(spawnContext, RealIslandFixture.SEED, BlockPos.ZERO);
			int[] point = heightChangedByTheOverlay();
			float world = cell(withOverlay.lookup, point[0], point[1]).height;
			float terrain = cell(off.lookup, point[0], point[1]).height;
			Runnable assertSpawnScope = () -> {
				assertEquals(terrain, cell(spawnContext.lookup, point[0], point[1]).height, 0.0F);
				assertEquals(world, cell(other, point[0], point[1]).height, 0.0F);
			};
			IllegalStateException fault = new IllegalStateException("spawn search failed");
			assertSame(fault, assertThrows(IllegalStateException.class, () -> spawn.search(() -> {
				assertSpawnScope.run();
				throw fault;
			})));
			assertEquals(world, cell(spawnContext.lookup, point[0], point[1]).height, 0.0F);
			assertFalse(StrongholdRingLookup.placing());
			spawn.search(assertSpawnScope);
			assertFalse(StrongholdRingLookup.placing());
		} finally {
			spawnContext.close();
		}
	}

	// A block of the island whose height the overlay changes.
	private static int[] heightChangedByTheOverlay() {
		int[] box = fixture.box;
		for (int z = box[1]; z <= box[3]; z += 4) {
			for (int x = box[0]; x <= box[2]; x += 4) {
				int qx = x & ~3, qz = z & ~3;
				if (cell(withOverlay.lookup, qx, qz).height != cell(off.lookup, qx, qz).height) {
					return new int[] { qx, qz };
				}
			}
		}
		throw new AssertionError("the overlay changes no height");
	}
}
