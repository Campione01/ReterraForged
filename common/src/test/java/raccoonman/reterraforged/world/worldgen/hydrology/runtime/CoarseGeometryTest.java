package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.InputRules;

/** The coarse land bitmap, the per-landmass mask with its distances, and the numbers of the local sea rules. */
class CoarseGeometryTest {

	static boolean pattern(int blockX, int blockZ) {
		return Math.floorMod(blockX / 256 * 7 + blockZ / 256 * 13, 5) < 2;
	}

	@Test
	void aNodeIsTheLandTestAtItsBlockOnBothSidesOfZero() {
		CoarseLandBitmap bitmap = new CoarseLandBitmap(CoarseGeometryTest::pattern);
		assertEquals(0L, bitmap.filledPages(), "a page was sampled before anyone asked");
		int land = 0;
		for (int gz = -200; gz <= 200; gz += 3) {
			for (int gx = -200; gx <= 200; gx += 3) {
				boolean expected = pattern(gx * 256, gz * 256);
				assertEquals(expected, bitmap.land(gx, gz), "node " + gx + "," + gz);
				land += expected ? 1 : 0;
			}
		}
		assertTrue(land > 1000);
		// Nodes -200..200 lie in pages -4..3 on each axis.
		assertEquals(64L, bitmap.filledPages());
		assertEquals(pattern(-64 * 256, 63 * 256), bitmap.land(-64, 63));
		assertEquals(64L, bitmap.filledPages(), "a filled page was sampled again");
	}

	@Test
	void aPageIsSampledOnceHoweverManyThreadsAskFirst() throws Exception {
		AtomicInteger samples = new AtomicInteger();
		CoarseLandBitmap bitmap = new CoarseLandBitmap((x, z) -> {
			samples.incrementAndGet();
			return pattern(x, z);
		});
		CountDownLatch go = new CountDownLatch(1);
		List<Thread> threads = new ArrayList<>();
		AtomicInteger wrong = new AtomicInteger();
		for (int t = 0; t < 12; t++) {
			int offset = t;
			Thread thread = new Thread(() -> {
				try {
					go.await();
				} catch (InterruptedException interrupted) {
					return;
				}
				for (int k = 0; k < 4096; k++) {
					int gx = -64 + (k + offset * 331) % 64, gz = 128 + (k * 7 + offset) % 64;
					if (bitmap.land(gx, gz) != pattern(gx * 256, gz * 256)) {
						wrong.incrementAndGet();
					}
				}
			});
			threads.add(thread);
			thread.start();
		}
		go.countDown();
		for (Thread thread : threads) {
			TestDeadlines.join(thread, 20, TimeUnit.SECONDS);
		}
		assertEquals(0, wrong.get());
		assertEquals(1L, bitmap.filledPages());
		assertEquals(64 * 64, samples.get(), "the page was sampled more than once");
	}

	static long bruteSq(long[] nodes, int blockX, int blockZ) {
		long best = Long.MAX_VALUE;
		for (long node : nodes) {
			long dx = blockX - 256L * CoarseMask.unpackX(node), dz = blockZ - 256L * CoarseMask.unpackZ(node);
			best = Math.min(best, dx * dx + dz * dz);
		}
		return best;
	}

	static long[] randomNodes(Random random, int count, int spread) {
		long[] nodes = new long[count];
		for (int i = 0; i < count; i++) {
			nodes[i] = CoarseMask.pack(random.nextInt(spread) - spread / 2, random.nextInt(spread) - spread / 2);
		}
		return nodes;
	}

	@Test
	void theDistanceIsExactAndBoundedByItsLimit() {
		Random random = new Random(11);
		long checked = 0, found = 0;
		for (int round = 0; round < 40; round++) {
			long[] nodes = randomNodes(random, 1 + random.nextInt(30), 4 + random.nextInt(20));
			CoarseMask mask = CoarseMask.of(nodes);
			for (int k = 0; k < 400; k++) {
				int x = random.nextInt(9000) - 4500, z = random.nextInt(9000) - 4500;
				int limit = random.nextInt(1400);
				long exact = bruteSq(nodes, x, z);
				long expected = exact <= (long) limit * limit ? exact : Long.MAX_VALUE;
				assertEquals(expected, mask.nearestSq(x, z, limit), "block " + x + "," + z + " limit " + limit);
				checked++;
				found += expected != Long.MAX_VALUE ? 1 : 0;
			}
		}
		assertTrue(found > checked / 20 && found < checked, "the limits never decided");
	}

	@Test
	void aFieldAnswersAsTheDistanceDoesForEveryBlock() {
		Random random = new Random(5);
		for (int radius : new int[] { 0, 100, 255, 256, 400, 512, 768, 1000 }) {
			long[] nodes = randomNodes(random, 12, 10);
			CoarseMask mask = CoarseMask.of(nodes);
			CoarseMask.Field field = mask.field(radius);
			long inside = 0, outside = 0;
			for (int z = -3200; z <= 3200; z += 17) {
				for (int x = -3200; x <= 3200; x += 13) {
					boolean expected = bruteSq(nodes, x, z) <= (long) radius * radius;
					if (field.within(x, z) != expected) {
						fail("radius " + radius + " block " + x + "," + z + " expected " + expected);
					}
					inside += expected ? 1 : 0;
					outside += expected ? 0 : 1;
				}
			}
			// The node itself and the blocks at exactly the radius along an axis.
			int nodeX = CoarseMask.unpackX(nodes[0]) * 256, nodeZ = CoarseMask.unpackZ(nodes[0]) * 256;
			assertTrue(field.within(nodeX, nodeZ));
			assertEquals(bruteSq(nodes, nodeX + radius, nodeZ) <= (long) radius * radius, field.within(nodeX + radius, nodeZ));
			assertEquals(bruteSq(nodes, nodeX, nodeZ - radius - 1) <= (long) radius * radius, field.within(nodeX, nodeZ - radius - 1));
			assertTrue(outside > 0 && (inside > 0 || radius == 0), "radius " + radius + " decided nothing");
		}
	}

	@Test
	void theMaskKeepsTheResolversPackingAndOrder() {
		for (int[] node : new int[][] { { 0, 0 }, { -1, 5 }, { 7, -3 }, { -200, -117 }, { 100000, -100000 } }) {
			assertEquals(HydrologyDomainDescriptor.pack(node[0], node[1]), CoarseMask.pack(node[0], node[1]));
			assertEquals(node[0], CoarseMask.unpackX(CoarseMask.pack(node[0], node[1])));
			assertEquals(node[1], CoarseMask.unpackZ(CoarseMask.pack(node[0], node[1])));
		}
		CoarseMask mask = CoarseMask.of(new long[] { CoarseMask.pack(3, 1), CoarseMask.pack(-2, 9), CoarseMask.pack(3, 1), CoarseMask.pack(-2, -4) });
		assertEquals(3, mask.size(), "a duplicate node was kept");
		for (int i = 1; i < mask.size(); i++) {
			assertTrue(mask.node(i - 1) < mask.node(i));
		}
		assertTrue(mask.contains(-2, -4) && mask.contains(3, 1) && !mask.contains(3, 2) && !mask.contains(-3, 9));
		assertEquals(-2, mask.minX());
		assertEquals(3, mask.maxX());
		assertEquals(-4, mask.minZ());
		assertEquals(9, mask.maxZ());
	}

	@Test
	void theRingRuleIsTodaysRingAtSpacings8And12() {
		assertEquals(InputRules.OWN_RING, LocalSeaRules.ringNodes(8));
		assertEquals(InputRules.OWN_RING, LocalSeaRules.ringNodes(12));
		assertEquals(6, LocalSeaRules.ringNodes(16));
		assertEquals(4, LocalSeaRules.ringNodes(24));
		assertEquals(3, LocalSeaRules.ringNodes(40));
		assertEquals(2, LocalSeaRules.ringNodes(48));
		assertEquals(2, LocalSeaRules.ringNodes(96));
		for (int spacing = 8; spacing <= 96; spacing += 4) {
			int nodes = LocalSeaRules.ringNodes(spacing);
			assertTrue(nodes >= 2 && nodes <= InputRules.OWN_RING, "spacing " + spacing);
			assertTrue(nodes * spacing >= 64 && nodes * spacing <= 192, "spacing " + spacing + " gives a ring of " + nodes * spacing + " blocks");
		}
	}

	@Test
	void theNodeWindowOfACellHoldsExactlyTheNodesThatCanBeNear() {
		for (int trigger : new int[] { 0, 1, 255, 256, 257, 511, 512, 600, 768, 1024 }) {
			LocalSeaRules rules = new LocalSeaRules(trigger, trigger / 2);
			assertEquals(trigger, rules.trigger());
			for (int cell : new int[] { -3, 0, 5 }) {
				for (int node = cell - 12; node <= cell + 12; node++) {
					boolean near = false;
					for (int block = cell * 256; block < cell * 256 + 256; block++) {
						near |= Math.abs(block - node * 256) <= trigger;
					}
					boolean inWindow = node >= cell - rules.nodesBelow() && node <= cell + rules.nodesAbove();
					assertEquals(near, inWindow, "trigger " + trigger + " cell " + cell + " node " + node);
				}
			}
		}
		assertEquals(768, new LocalSeaRules(768, 512).trigger());
		assertEquals(900, new LocalSeaRules(300, 900).trigger());
		assertFalse(LocalSeaRules.PROVISIONAL.suppression() > LocalSeaRules.PROVISIONAL.trigger());
	}
}
