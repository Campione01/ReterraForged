package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** The nearest LAND within a disk against the ring search, which stays the reference. */
class LandDiskTest {
	private static final int SPACING = 16, REACH = 768, SPREAD = 12;

	/** Land in patches of different density, so that some disks are empty, some hold a few nodes and some are nearly full. */
	private static boolean land(int gridX, int gridZ) {
		// The disk is 98 nodes wide, so most of them lie in one patch.
		int kind = Math.floorMod(Math.floorDiv(gridX, 500) * 31 + Math.floorDiv(gridZ, 500) * 17, 5);
		long mixed = it.unimi.dsi.fastutil.HashCommon.mix(HydrologyDomainDescriptor.pack(gridX, gridZ));
		return switch (kind) {
			case 0 -> Math.floorMod(mixed, 4000) == 0;
			case 1 -> Math.floorMod(mixed, 40) == 0;
			case 2 -> Math.floorMod(mixed, 3) == 0;
			default -> false;
		};
	}

	@Test
	void everyBlockOfACellHasTheAnswerOfTheRingSearchFromNoMoreSamples() {
		var random = new Random(20261225);
		int withLand = 0, empty = 0, fewer = 0;
		for (int cell = 0; cell < 240; cell++) {
			// Cells on both sides of a tile's border (512 blocks), of zero, and anywhere.
			int x = (cell % 3 == 0 ? random.nextInt(-3, 3) * 32 - random.nextInt(2) : random.nextInt(-2000, 2000)) * SPACING;
			int z = (cell % 5 == 0 ? random.nextInt(-3, 3) * 32 - random.nextInt(2) : random.nextInt(-2000, 2000)) * SPACING;
			var regions = new GeodesicLandRegions();
			var bits = regions.landBits();
			Map<Long, Boolean> stored = new HashMap<>();
			if (cell % 4 != 0) {
				// A neighbouring lookup has stored a part of the bits, or all of them.
				int share = cell % 4;
				for (int gz = z / SPACING - 60; gz <= z / SPACING + 60; gz++) for (int gx = x / SPACING - 60; gx <= x / SPACING + 60; gx++) {
					if (share != 3 && random.nextInt(3) < share) continue;
					bits.store(gx, gz, land(gx, gz));
					stored.put(HydrologyDomainDescriptor.pack(gx, gz), true);
				}
			}
			Set<Long> asked = new HashSet<>(), reference = new HashSet<>();
			var rings = NearestCoarseLand.over(SPACING, (gx, gz) -> {
				long node = HydrologyDomainDescriptor.pack(gx, gz);
				if (!stored.containsKey(node)) reference.add(node);
				return land(gx, gz);
			}, () -> false);
			var disk = bits.disk(x + 8, z + 8, SPREAD, REACH, (gx, gz) -> {
				assertTrue(asked.add(HydrologyDomainDescriptor.pack(gx, gz)), "a node is asked for once");
				return land(gx, gz);
			}, () -> {});
			boolean any = rings.nearestWithin(x + 8, z + 8, SPREAD + REACH).isPresent();
			assertEquals(any, disk.hasLand(), "cell " + x + ", " + z);
			if (any) withLand++; else empty++;
			for (int dz = 0; dz < SPACING; dz++) for (int dx = 0; dx < SPACING; dx++) {
				assertEquals(rings.nearestWithin(x + dx, z + dz, REACH), disk.nearest(x + dx, z + dz), "block " + (x + dx) + ", " + (z + dz));
			}
			assertTrue(reference.containsAll(asked), "cell " + x + ", " + z + " asked for nodes the ring search does not need");
			if (asked.size() < reference.size()) fewer++;
			if (cell % 4 == 3) assertEquals(Set.of(), asked, "all bits were stored");
		}
		assertTrue(withLand > 60 && empty > 60 && fewer > 20, withLand + " with LAND, " + empty + " empty, " + fewer + " with fewer samples");
	}

	@Test
	void equalDistancesGoToTheLeastXThenTheLeastZ() {
		var bits = new GeodesicLandRegions().landBits();
		for (int gz = -60; gz <= 60; gz++) for (int gx = -60; gx <= 60; gx++) bits.store(gx, gz, Math.abs(gx) == 1 && Math.abs(gz) == 1);
		NearestCoarseLand.GridLand known = (gx, gz) -> { throw new AssertionError("known"); };
		var disk = bits.disk(0, 0, 10, 90, known, () -> {});
		assertEquals(HydrologyDomainDescriptor.pack(-1, -1), disk.nearest(0, 0).getAsLong());
		assertEquals(HydrologyDomainDescriptor.pack(1, -1), disk.nearest(1, 0).getAsLong());
		assertThrows(IllegalArgumentException.class, () -> disk.nearest(11, 0));
		assertTrue(bits.disk(0, 0, 0, 22, known, () -> {}).nearest(0, 0).isEmpty(), "they are 22.6 blocks away");
	}

	@Test
	void theEndsOfTheWorldAndAStopInTheMiddle() {
		for (int corner : new int[] {Integer.MIN_VALUE, Integer.MAX_VALUE - 15}) {
			var asked = new AtomicInteger();
			var disk = new GeodesicLandRegions().landBits().disk(corner + 8, corner + 8, SPREAD, REACH, (gx, gz) -> {
				assertEquals((long) gx * SPACING, gx * SPACING, "a node outside the int range");
				asked.incrementAndGet();
				return false;
			}, () -> {});
			assertEquals(false, disk.hasLand());
			int all = asked.get();
			assertTrue(all > 1500 && all < 7600, "a quarter of the disk: " + all);
			assertEquals(false, disk.hasLand());
			assertEquals(all, asked.get(), "answered");
		}

		var left = new AtomicInteger(100);
		var asked = new AtomicInteger();
		var stopped = new GeodesicLandRegions().landBits().disk(8, 8, SPREAD, REACH, (gx, gz) -> { asked.incrementAndGet(); return false; }, () -> {
			if (left.decrementAndGet() < 0) throw new CancellationException("closing");
		});
		assertThrows(CancellationException.class, stopped::hasLand);
		assertTrue(asked.get() <= 100, "samples after the stop: " + asked);
		left.set(Integer.MAX_VALUE);
		assertEquals(false, stopped.hasLand(), "a stopped search leaves nothing half answered");
	}
}
