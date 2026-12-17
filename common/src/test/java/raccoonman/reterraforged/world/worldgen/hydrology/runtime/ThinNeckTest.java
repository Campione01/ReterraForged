package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.SyntheticLandmasses.Land;

/**
 * One physical landmass with a neck the coarse grid cannot see: two squares of land, x and z -48..48 and x 208..304, z -48..48,
 * joined by a bridge one block wide at z = 8, x 49..207. Its coarse land is the two nodes (0,0) and (256,0).
 * <p>
 * The first tests run today's resolver through the provisional start rule on that terrain. The last ones are at the level of
 * the overlay, with hand-made islands shaped as two ways of preparing the two halves would shape them: each landmass flooding
 * the whole land through the bridge (what today's lattice flood does when the resolver names two landmasses), and each landmass
 * clipped to the land nearer to its own coarse node.
 */
class ThinNeckTest {
	final List<LazyFluvialOverlay> overlays = new ArrayList<>();

	@AfterEach
	void close() {
		this.overlays.forEach(LazyFluvialOverlay::close);
	}

	static boolean land(int x, int z) {
		boolean west = x >= -48 && x <= 48 && z >= -48 && z <= 48;
		boolean east = x >= 208 && x <= 304 && z >= -48 && z <= 48;
		return west || east || z == 8 && x >= 49 && x <= 207;
	}

	// RTF's continent cell is one for the whole land, or changes at x = 128, in the middle of the bridge.
	static TerrainSurfaceSampler sampler(boolean twoContinentCells) {
		return (x, z, sample) -> sample.set(land(x, z) ? 1.0F : 0.0F, land(x, z) ? 0.5F : 0.1F, 0.5F, 0.25F, twoContinentCells && x >= 128 ? 1 : 0, 0);
	}

	static ProvisionalStartRule rule(boolean twoContinentCells) {
		return new ProvisionalStartRule(sampler(twoContinentCells), 1L, new IslandDomainFingerprint("0".repeat(64)));
	}

	// The lattice's land flood at spacing 8: 8-neighbour steps over land nodes from one node.
	static Set<Long> latticeFlood(int startX, int startZ) {
		Set<Long> seen = new HashSet<>();
		ArrayDeque<int[]> queue = new ArrayDeque<>();
		seen.add(CoarseMask.pack(startX, startZ));
		queue.add(new int[] { startX, startZ });
		while (!queue.isEmpty()) {
			int[] node = queue.removeFirst();
			for (int dz = -8; dz <= 8; dz += 8) {
				for (int dx = -8; dx <= 8; dx += 8) {
					int x = node[0] + dx, z = node[1] + dz;
					if (land(x, z) && seen.add(CoarseMask.pack(x, z))) {
						queue.add(new int[] { x, z });
					}
				}
			}
		}
		return seen;
	}

	@Test
	void theLatticeFloodCrossesTheBridgeFromEitherSide() {
		Set<Long> fromWest = latticeFlood(0, 0), fromEast = latticeFlood(256, 0);
		assertEquals(357, fromWest.size());
		assertEquals(fromWest, fromEast);
		assertTrue(fromWest.contains(CoarseMask.pack(128, 8)));
	}

	@Test
	void todaysResolverNamesOneLandmassOrTwoByRtfsContinentCellsAndEitherWayAlikeFromBothSides() {
		// One continent cell: the resolver joins coarse neighbours of one cell without looking between them.
		ProvisionalStartRule same = rule(false);
		List<LandmassSource.Plan> one = same.locate(0, 0);
		ProvisionalLandmassSourceTest.assertSamePlans(one, same.locate(1, 0), "asked from the east square");
		assertEquals(1, one.size());
		assertEquals(2, one.get(0).coarseLand().size());
		assertEquals(CoarseMask.pack(0, 0), one.get(0).start());
		assertNull(one.get(0).refusal());

		// Two continent cells: the resolver looks for land between the nodes down to 16 blocks, does not see the bridge and
		// names two landmasses, the same two from either side. The lattice flood of each will cross the bridge.
		ProvisionalStartRule split = rule(true);
		List<LandmassSource.Plan> two = split.locate(1, 0);
		ProvisionalLandmassSourceTest.assertSamePlans(two, split.locate(0, 0), "asked from the west square");
		assertEquals(2, two.size());
		assertEquals(CoarseMask.pack(0, 0), two.get(0).start());
		assertEquals(CoarseMask.pack(1, 0), two.get(1).start());
		assertEquals(1, two.get(0).coarseLand().size());
		assertEquals(1, two.get(1).coarseLand().size());
		assertNull(two.get(0).refusal());
		assertNull(two.get(1).refusal());
		assertEquals(0L, split.overlapNodes.sum());
		assertEquals(0L, split.escapedNodes.sum());
		assertTrue(split.variants.isEmpty());
	}

	// The two landmasses as islands. Flooded through the bridge, each owns the whole land and its ring; clipped, each owns the
	// land and ring nearer to its own coarse node (a tie at x = 128 goes to the smaller start, the west one).
	static SyntheticLandmasses world(boolean clipped) {
		SyntheticLandmasses world = new SyntheticLandmasses();
		world.add(new Land(1, SyntheticLandmasses.nodes(0, 0), -112, -112, clipped ? 128 : 368, 112, 2.0));
		world.add(new Land(1, SyntheticLandmasses.nodes(1, 0), clipped ? 129 : -112, -112, 368, 112, -3.0));
		return world;
	}

	long[] owners(SyntheticLandmasses world, LazyFluvialOverlay overlay, long seed, int threads) throws Exception {
		List<Land> lands = world.lands;
		List<RealisticFluvialOverlay.Island> islands = List.of(lands.get(0).island(), lands.get(1).island());
		int minX = -150, minZ = -150, columns = 560, rows = 61, step = 5;
		long[] owners = new long[columns * rows];
		int[] order = new int[owners.length];
		for (int i = 0; i < order.length; i++) {
			order[i] = i;
		}
		Random random = new Random(seed);
		for (int i = order.length - 1; i > 0 && seed != 0L; i--) {
			int j = random.nextInt(i + 1);
			int swap = order[i];
			order[i] = order[j];
			order[j] = swap;
		}
		AtomicInteger next = new AtomicInteger();
		AtomicReference<Throwable> failed = new AtomicReference<>();
		List<Thread> started = new ArrayList<>();
		for (int t = 0; t < threads; t++) {
			Thread thread = new Thread(() -> {
				try {
					for (int at = next.getAndIncrement(); at < order.length; at = next.getAndIncrement()) {
						int x = minX + order[at] % columns, z = minZ + order[at] / columns * step;
						long owner = overlay.ownerStart(x, z);
						long expected = LazyFluvialOverlayTest.expectedOwner(lands, islands, x, z);
						if (owner != expected) {
							throw new AssertionError("block " + x + "," + z + " belongs to " + expected + " but the overlay says " + owner);
						}
						double height = LazyFluvialOverlayTest.composed(overlay, x, z, 100.0);
						if (height != (owner == LazyFluvialOverlay.NO_OWNER ? 100.0 : owner == lands.get(0).start ? 102.0 : 97.0)) {
							throw new AssertionError("block " + x + "," + z + " owner " + owner + " composed to " + height);
						}
						owners[order[at]] = owner;
					}
				} catch (Throwable failure) {
					failed.compareAndSet(null, failure);
				}
			});
			started.add(thread);
			thread.start();
		}
		for (Thread thread : started) {
			TestDeadlines.join(thread, 60, TimeUnit.SECONDS);
			assertFalse(thread.isAlive());
		}
		if (failed.get() != null) {
			throw new AssertionError(failed.get());
		}
		return owners;
	}

	@Test
	void whicheverWayTheHalvesArePreparedEveryOrderGivesTheEagerAnswer() throws Exception {
		for (boolean clipped : new boolean[] { false, true }) {
			long[] eager = null;
			for (int run = 0; run < 5; run++) {
				SyntheticLandmasses world = world(clipped);
				Land west = world.lands.get(0), east = world.lands.get(1);
				LazyFluvialOverlay overlay = world.overlay(LocalSeaRules.PROVISIONAL, 1);
				this.overlays.add(overlay);
				if (run == 0) {
					overlay.resolve(-400, -400, 700, 400);
				} else if (run == 1) {
					assertTrue(overlay.owns(0, 0));
				} else if (run == 2) {
					assertTrue(overlay.owns(300, 0));
				}
				long[] owners = this.owners(world, overlay, run < 3 ? 0L : run, run < 3 ? 1 : 8);
				// Either node is within the trigger of every block here, so the first touch computed both, once each.
				assertEquals(1, west.computes.get());
				assertEquals(1, east.computes.get());
				assertEquals(west.start, overlay.ownerStart(100, 8), "the bridge west of its middle");
				assertEquals(west.start, overlay.ownerStart(128, 8), "the middle of the bridge is as near to either node");
				assertEquals(east.start, overlay.ownerStart(300, 0));
				if (clipped) {
					assertEquals(0L, overlay.stats().contestedBlocks(), "clipped halves share no block");
					// The islands' nodes are 16 blocks apart: the west half ends with the node at 128, so with block 135.
					assertEquals(west.start, overlay.ownerStart(135, 8));
					assertEquals(east.start, overlay.ownerStart(136, 8));
				} else {
					assertTrue(overlay.stats().contestedBlocks() > 0L, "both islands own the whole land");
					assertEquals(east.start, overlay.ownerStart(129, 8));
					assertEquals(east.start, overlay.ownerStart(129, 100));
					assertEquals(west.start, overlay.ownerStart(127, -100));
				}
				if (run == 0) {
					eager = owners;
					long westOwned = Arrays.stream(owners).filter(owner -> owner == west.start).count(), eastOwned = Arrays.stream(owners).filter(owner -> owner == east.start).count();
					assertTrue(westOwned > 5000 && eastOwned > 5000, "west " + westOwned + " east " + eastOwned);
				} else if (!Arrays.equals(eager, owners)) {
					fail((clipped ? "clipped" : "flooded") + " halves, run " + run + ": an owner differs from the eager run");
				}
			}
		}
	}
}
