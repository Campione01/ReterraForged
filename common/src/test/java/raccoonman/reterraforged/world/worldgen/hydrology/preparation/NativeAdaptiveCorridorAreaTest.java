package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class NativeAdaptiveCorridorAreaTest {
	@Test
	void nativeRowCountsMatchSortedColumnsAtEveryStationAndNeighbouringDouble() {
		for (int origin : new int[]{-193, Integer.MIN_VALUE + 99, Integer.MAX_VALUE - 105}) {
			var parent = new Bounds(origin, origin + 5, origin + 17, origin + 18);
			int ax = parent.x0() + 7, az = parent.z0() + 6;
			for (int dx : new int[]{-19, -3, 0, 5, 19}) {
				for (int dz : new int[]{-23, -2, 0, 2, 13}) {
					if (dx != 0 || dz != 0) verify(parent, ax, az, ax + dx, az + dz);
				}
			}
		}
	}

	private static void verify(Bounds parent, double ax, double az, double bx, double bz) {
		double dx = bx - ax, dz = bz - az, length2 = dx * dx + dz * dz;
		double[] original = new double[Math.toIntExact(parent.area())];
		var stations = new TreeSet<Double>();
		stations.add(Math.nextUp(0.0));
		stations.add(Math.nextDown(1.0));
		int at = 0;
		for (int z = parent.z0(); z < parent.z1(); z++) {
			for (int x = parent.x0(); x < parent.x1(); x++) {
				double t = Math.clamp(((x - ax) * dx + (z - az) * dz) / length2, 0.0, 1.0);
				original[at++] = t;
				if (t > 0.0 && t < 1.0) {
					stations.add(Math.nextDown(t));
					stations.add(t);
					stations.add(Math.nextUp(t));
				}
			}
		}
		Arrays.sort(original);
		int before = 0;
		for (double station : stations) {
			while (before < original.length && original[before] < station) before++;
			assertEquals(before, NativeAdaptiveCorridorSupport.countBefore(parent, ax, az, bx, bz, station, SolveControl.NONE));
		}
	}
}
