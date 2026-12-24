package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.Random;

import org.junit.jupiter.api.Test;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** The pin of every coast contact against one search over the whole frame. */
class NativeAdaptiveSeaTest {
	private static final int SPACING = 4;

	@Test
	void everyContactFindsTheNearestPinOfItsOwnSea() {
		int contacts = 0, enclosed = 0;
		for (int seed = 0; seed < 4; seed++) {
			// The page grid starts inside the frame, and the last pages are cut on both axes.
			var frame = new Bounds(-131, -77, 172, 140);
			int width = frame.x1() - frame.x0(), height = frame.z1() - frame.z0();
			var kinds = field(new Random(seed), width, height);
			var coverage = new NativeAdaptiveCoverage(frame, SolveControl.NONE, (x, z) -> kinds[at(frame, x, z)]);
			var sea = new NativeAdaptiveSea(frame, coverage, (x, z) -> pin(frame, kinds, x, z), SolveControl.NONE, SPACING);
			int[] nearest = nearest(frame, kinds);
			for (int z = frame.z0(); z < frame.z1(); z++) {
				for (int x = frame.x0(); x < frame.x1(); x++) {
					if (kinds[at(frame, x, z)] != Kind.SEA) continue;
					boolean contact = touchesOwned(frame, kinds, x, z);
					int expected = contact ? nearest[at(frame, x, z)] : 0;
					if (sea.pinAt(x, z) != expected) assertEquals(expected, sea.pinAt(x, z), x + ", " + z + " of field " + seed);
					if (contact) contacts++;
					if (contact && expected == 0) enclosed++;
				}
			}
		}
		assertTrue(contacts > 2000 && enclosed > 20, contacts + " contacts, " + enclosed + " in a sea without a pin");
	}

	private static int at(Bounds frame, int x, int z) { return (z - frame.z0()) * (frame.x1() - frame.x0()) + x - frame.x0(); }

	private static int pin(Bounds frame, Kind[] kinds, int x, int z) {
		boolean grid = Math.floorMod(x, SPACING) == 0 && Math.floorMod(z, SPACING) == 0;
		return grid && kinds[at(frame, x, z)] == Kind.SEA ? 1 + at(frame, x, z) : 0;
	}

	/** Round islands of owned and foreign land with small pools, some of them between the pins. */
	private static Kind[] field(Random random, int width, int height) {
		var kinds = new Kind[width * height];
		java.util.Arrays.fill(kinds, Kind.SEA);
		for (int blob = 0; blob < 160; blob++) {
			var kind = blob % 5 == 0 ? Kind.FOREIGN : blob % 7 == 0 ? Kind.GUARD : blob % 3 == 0 ? Kind.SEA : Kind.OWNED;
			int x = random.nextInt(width), z = random.nextInt(height), radius = kind == Kind.SEA ? 1 + random.nextInt(3) : 3 + random.nextInt(14);
			for (int j = Math.max(0, z - radius); j < Math.min(height, z + radius); j++) {
				for (int i = Math.max(0, x - radius); i < Math.min(width, x + radius); i++) {
					if ((i - x) * (i - x) + (j - z) * (j - z) < radius * radius) kinds[j * width + i] = kind;
				}
			}
		}
		return kinds;
	}

	private static boolean touchesOwned(Bounds frame, Kind[] kinds, int x, int z) {
		for (int j = Math.max(frame.z0(), z - 1); j <= Math.min(frame.z1() - 1, z + 1); j++) {
			for (int i = Math.max(frame.x0(), x - 1); i <= Math.min(frame.x1() - 1, x + 1); i++) {
				if (kinds[at(frame, i, j)] == Kind.OWNED) return true;
			}
		}
		return false;
	}

	private static int[] nearest(Bounds frame, Kind[] kinds) {
		int width = frame.x1() - frame.x0();
		int[] pins = new int[kinds.length];
		var queue = new ArrayDeque<Integer>();
		for (int i = 0; i < kinds.length; i++) {
			pins[i] = pin(frame, kinds, frame.x0() + i % width, frame.z0() + i / width);
			if (pins[i] != 0) queue.add(i);
		}
		while (!queue.isEmpty()) {
			int from = queue.remove(), col = from % width;
			int[] next = {col > 0 ? from - 1 : -1, col < width - 1 ? from + 1 : -1, from - width, from + width};
			for (int to : next) {
				if (to < 0 || to >= kinds.length || kinds[to] != Kind.SEA || pins[to] != 0) continue;
				pins[to] = pins[from];
				queue.add(to);
			}
		}
		return pins;
	}
}
