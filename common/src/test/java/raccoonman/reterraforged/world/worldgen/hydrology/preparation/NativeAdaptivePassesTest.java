package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Site;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Lattice;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class NativeAdaptivePassesTest {
	@Test
	void clippedDirectionMasksKeepEveryD8TieAtSingletonsSidesAndWorldLimits() {
		int[][] intervals = {{Integer.MIN_VALUE, Integer.MIN_VALUE}, {Integer.MIN_VALUE + 1, Integer.MIN_VALUE + 4},
			{-7, -2}, {-1, 0}, {0, 0}, {Integer.MAX_VALUE - 4, Integer.MAX_VALUE - 1},
			{Integer.MAX_VALUE - 1, Integer.MAX_VALUE - 1}};
		for (int[] xs : intervals) for (int[] zs : intervals) {
			var box = new Bounds(xs[0], zs[0], xs[1] + 1, zs[1] + 1);
			for (long row = Math.max(Integer.MIN_VALUE, (long) box.z0() - 1); row <= box.z1(); row++) {
				int z = (int) row;
				for (long col = Math.max(Integer.MIN_VALUE, (long) box.x0() - 1); col <= box.x1(); col++) {
					int x = (int) col;
					int mask = NativeAdaptivePasses.directions(x, xs[0], xs[1], NativeAdaptivePasses.WEST, NativeAdaptivePasses.EAST)
						& NativeAdaptivePasses.directions(z, zs[0], zs[1], NativeAdaptivePasses.NORTH, NativeAdaptivePasses.SOUTH);
					for (int dir = 0; dir < 8; dir++) {
						if (!box.contains(x + Lattice.DX[dir], z + Lattice.DZ[dir])) continue;
						assertEquals(dir, Integer.numberOfTrailingZeros(mask));
						mask &= mask - 1;
					}
					assertEquals(0, mask);
				}
			}
		}
	}

	@Test
	void oneWorkerReusesOnlyTheScratchNeededForItsLocalFloods() throws ReflectiveOperationException {
		var worker = new NativeAdaptivePasses(NativeAdaptivePasses.NO_CHECKPOINT);
		var queue = NativeAdaptivePasses.class.getDeclaredField("queue");
		var passes = NativeAdaptivePasses.class.getDeclaredField("passes");
		queue.setAccessible(true);
		passes.setAccessible(true);
		var site = new Site(0, 0, new Sample(-0f, 1.25), Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY);
		var big = new Bounds(0, 0, 4, 4);
		var small = new Bounds(0, 0, 4, 1);
		float[] ramp = {-0f, 2f, 3f, 4f};
		var straight = worker.projected(small, site, 4, ramp);
		assertEquals(Float.floatToRawIntBits(-0f), Float.floatToRawIntBits(straight.at(small, 0, 0)));
		assertNull(queue.get(worker));
		assertNull(passes.get(worker));
		float[] ridge = {-0f, 4, 1, 0, 0, 4, 0, 1, 1, 4, 1, 0, 0, 4, 0, 0};
		var first = worker.projected(big, site, 16, ridge);
		assertEquals(4f, first.at(big, 3, 0));
		Object retainedQueue = queue.get(worker), retainedPasses = passes.get(worker);
		assertEquals(16, ((int[]) retainedQueue).length);
		assertEquals(16, ((float[]) retainedPasses).length);
		var next = worker.projected(small, site, 4, new float[]{-0f, 9f, 0f, 1f});
		assertEquals(9f, next.at(small, 3, 0));
		assertSame(retainedQueue, queue.get(worker));
		assertSame(retainedPasses, passes.get(worker));
		assertEquals(4f, first.at(big, 3, 0));
	}

	@Test
	void perimeterAndRepresentativeMatchIndependentExactFloodBitForBit() {
		verify(5, 1, new float[]{-0f, 0f, -0f, 1f, -1f});
		verify(1, 5, new float[]{0f, -0f, 0f, -0f, -0f});
		verify(3, 3, new float[]{Float.NaN, 2f, 2f, 1f, Float.NaN, 2f, 3f, 2f, 1f});
		verify(4, 2, new float[]{1f, Float.NaN, Float.NaN, 2f, 1f, Float.NaN, Float.NaN, 2f});
		verify(3, 2, new float[]{Float.NaN, Float.NaN, Float.NaN, Float.NaN, 1f, Float.NaN});

		var random = new Random(42);
		float[] levels = {-3f, -0f, 0f, 0f, 1f, 1f, 1.25f, 2f, 7f, Float.NaN};
		for (int trial = 0; trial < 96; trial++) {
			int width = 2 + random.nextInt(10), depth = 2 + random.nextInt(10);
			float[] height = new float[width * depth];
			for (int i = 0; i < height.length; i++) {
				height[i] = trial % 4 == 0 ? Math.abs(i % width - width / 2) + Math.abs(i / width - depth / 2)
					: levels[random.nextInt(levels.length)];
			}
			height[height.length - 1] = 7f;
			verify(width, depth, height);
		}
	}

	private static void verify(int width, int depth, float[] height) {
		var support = new Bounds(-27, -111, -27 + width, -111 + depth);
		int owned = 0, lowest = -1, last = -1;
		double sum = 0.0;
		for (int i = 0; i < height.length; i++) {
			if (Float.isNaN(height[i])) continue;
			if (lowest < 0 || height[lowest] > height[i]) lowest = i;
			owned++;
			last = i;
			sum += runoff(i);
		}
		var coverage = new NativeAdaptiveCoverage(support, SolveControl.NONE, (x, z) ->
			Float.isNaN(height[(z - support.z0()) * width + x - support.x0()]) ? Kind.SEA : Kind.OWNED);
		var passes = new NativeAdaptivePasses(Math.max(width, depth), coverage, SolveControl.NONE);
		for (boolean fixed : new boolean[]{false, true}) {
			int root = fixed ? last : lowest;
			int rootX = support.x0() + root % width, rootZ = support.z0() + root / width;
			Site representative = fixed ? new Site(rootX, rootZ, new Sample(height[root], runoff(root)),
				Kind.OWNED, Round6Contracts.Terminal.NONE, Round6Contracts.NO_KEY) : null;
			var proof = passes.prove(support, owned, (x, z) -> {
				int at = (z - support.z0()) * width + x - support.x0();
				return new Sample(height[at], runoff(at));
			}, representative);
			float[] expected = reference(height, width, depth, root);
			if (expected == null) {
				assertNull(proof);
				continue;
			}
			assertNotNull(proof);
			assertEquals(rootX, proof.x());
			assertEquals(rootZ, proof.z());
			assertEquals(Float.floatToRawIntBits(height[root]), Float.floatToRawIntBits(proof.sample().elevation()));
			assertEquals(Double.doubleToRawLongBits(sum / owned), Double.doubleToRawLongBits(proof.sample().runoff()));
			boolean raised = false;
			for (int z = 0; z < depth; z++) {
				for (int x = 0; x < width; x++) {
					if (x != 0 && x != width - 1 && z != 0 && z != depth - 1) continue;
					int i = z * width + x;
					raised |= expected[i] > height[i];
					assertEquals(Float.floatToRawIntBits(expected[i]),
						Float.floatToRawIntBits(proof.at(support, support.x0() + x, support.z0() + z)));
				}
			}
			assertEquals(raised, proof.raisedBoundary());
		}
	}

	private static double runoff(int i) {
		return i % 7 == 0 ? 1e12 : 1.0 / (i + 1.0);
	}

	/** Relax the whole D8 graph until neither a monotone witness nor a lower minimax pass can propagate. */
	private static float[] reference(float[] height, int width, int depth, int root) {
		float[] pass = new float[height.length];
		Arrays.fill(pass, Float.POSITIVE_INFINITY);
		boolean[] monotone = new boolean[height.length];
		pass[root] = height[root];
		monotone[root] = true;
		boolean changed;
		do {
			changed = false;
			for (int i = 0; i < height.length; i++) {
				if (!Float.isFinite(pass[i])) continue;
				int x = i % width, z = i / width;
				for (int row = Math.max(0, z - 1); row <= Math.min(depth - 1, z + 1); row++) {
					for (int col = Math.max(0, x - 1); col <= Math.min(width - 1, x + 1); col++) {
						int j = row * width + col;
						if (Float.isNaN(height[j])) continue;
						float candidate = Math.max(pass[i], height[j]);
						if (Float.compare(candidate, pass[j]) < 0) {
							pass[j] = candidate;
							changed = true;
						}
						if (monotone[i] && !monotone[j] && height[j] >= height[i]) {
							monotone[j] = true;
							changed = true;
						}
					}
				}
			}
		} while (changed);
		boolean allMonotone = true;
		for (int i = 0; i < height.length; i++) {
			if (Float.isNaN(height[i])) pass[i] = Float.NaN;
			else if (!Float.isFinite(pass[i])) return null;
			else if (!monotone[i]) allMonotone = false;
		}
		// The native monotone flood preserves each original signed zero when every cell is reached.
		return allMonotone ? height : pass;
	}
}
