package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTypes;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/** The kinds of the rivers of one small landmass as both modes store it. */
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@org.junit.jupiter.api.extension.ExtendWith(raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverLine.class)
class RiverKindSolveTest {
	/** Rivers of both modes this near to each other are the same place. */
	private static final double SAME_PLACE_BLOCKS = 40;

	@Test
	void bothModesAndAnyNumberOfWorkersGiveARiverTheSameKinds() {
		TestContexts.bootstrapMinecraft();
		String property = "rtf.fluvial." + RiverPieces.TYPES.key();
		var plain = compute(ComputationProfile.FAST, 16);
		String given = System.setProperty(property, "true");
		StoredForm quick, full;
		try {
			quick = sameForAnyWorkers(ComputationProfile.FAST);
			full = sameForAnyWorkers(ComputationProfile.STANDARD);
		} finally {
			if (given == null) System.clearProperty(property);
			else System.setProperty(property, given);
		}
		assertNull(plain.stored.vectors.table);
		sameCourses(plain.stored.vectors, quick.vectors);
		sameCourses(quick.vectors, plain.stored.vectors);

		var kinds = new BitSet();
		int shared = 0, same = 0;
		var a = quick.vectors;
		var b = full.vectors;
		for (int p = 0; p < a.x.length; p++) {
			int near = -1;
			double least = SAME_PLACE_BLOCKS * SAME_PLACE_BLOCKS;
			for (int q = 0; q < b.x.length; q++) {
				double dx = a.x[p] - b.x[q], dz = a.z[p] - b.z[q], distance = dx * dx + dz * dz;
				if (distance >= least) continue;
				least = distance;
				near = q;
			}
			if (near < 0) continue;
			int kind = typeAt(a, p);
			kinds.set(kind);
			shared++;
			if (kind == typeAt(b, near)) same++;
		}
		assertTrue(shared > 50, "only " + shared + " places are shared");
		assertTrue(same >= 0.75 * shared, same + " of " + shared + " places have the same kind");
		assertTrue(kinds.cardinality() > 1 && kinds.get(RiverTypes.MOUTH) && !kinds.get(RiverTypes.NONE), kinds.toString());
	}

	// RiverSteps inserts lips and feet and grades the water between fixed contacts. Check every vertex against
	// its own stream in the other thinning, with the two 0.2-block chord margins. Both ends retain their levels.
	private static void sameCourses(ChannelVectors a, ChannelVectors b) {
		assertEquals(a.streamCount, b.streamCount);
		assertArrayEquals(a.receiving, b.receiving);
		for (int s = 0; s < a.streamCount; s++) {
			int first = a.start[s], last = a.start[s + 1] - 1;
			assertEquals(a.water[first], b.water[b.start[s]]);
			assertEquals(a.water[last], b.water[b.start[s + 1] - 1]);
			for (int p = first; p <= last; p++) {
				double distance = Double.POSITIVE_INFINITY;
				for (int q = b.start[s]; q + 1 < b.start[s + 1]; q++) {
					distance = Math.min(distance, java.awt.geom.Line2D.ptSegDist(
						b.x[q], b.z[q], b.x[q + 1], b.z[q + 1], a.x[p], a.z[p]));
				}
				assertTrue(distance <= 0.4, "stream " + s + " vertex " + p + " moved " + distance);
				if (p > first) assertTrue(a.water[p] <= a.water[p - 1], "uphill water at " + p);
			}
		}
	}

	private static StoredForm sameForAnyWorkers(ComputationProfile profile) {
		var one = compute(profile, 1);
		var many = compute(profile, 16);
		assertArrayEquals(one.stored.vectors.x, many.stored.vectors.x);
		assertArrayEquals(one.stored.vectors.z, many.stored.vectors.z);
		assertArrayEquals(one.stored.vectors.water, many.stored.vectors.water);
		assertEquals(one.stored.vectors.table, many.stored.vectors.table);
		assertEquals(one.contentHash, many.contentHash);
		return one.stored;
	}

	private static raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult compute(ComputationProfile profile, int workers) {
		var preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		// Extend the upstream valley by 800 blocks. The delta fixture alone barely fits the mouth and one minimum reach.
		float block = 1.5F / preset.world().properties.worldHeight;
		CanonicalWorldFixture.Surface valley = (x, z, cell, water) -> {
			int extra = x >= -1600 && x < -800 ? -800 - x : 0;
			boolean land = RiverDeltaSolveTest.bay(x + extra, z, cell, water);
			if (land && extra > 0) cell.height += (float) (0.15 * extra * block);
			return land;
		};
		var preparation = CanonicalWorldFixture.preparation(preset, 42L, () -> 2L << 30, valley, new AtomicInteger());
		var work = PreparationWork.fixed(workers, Thread.NORM_PRIORITY - 1, () -> false);
		var resolved = assertInstanceOf(LandmassPreparation.Resolved.class, preparation.resolve(new BlockPos(0, 64, 0), work));
		var plan = assertInstanceOf(LandmassPreparation.Plan.class,
			preparation.plan(resolved.descriptor(), new LandmassPreparation.Named(FluvialQuality.DRAFT), profile));
		return assertInstanceOf(LandmassPreparation.Computed.class, preparation.compute(plan, work)).coreResult();
	}

	private static int typeAt(ChannelVectors vectors, int vertex) {
		int river = vectors.streamOf(vertex);
		double along = 0;
		for (int q = vectors.start[river] + 1; q <= vertex; q++) along += Math.hypot(vectors.x[q] - vectors.x[q - 1], vectors.z[q] - vectors.z[q - 1]);
		int row = vectors.table.start[river] + (int) Math.round(along / 4);
		var types = vectors.table.types;
		return types.type()[types.pieceAt(Math.min(row, vectors.table.start[river + 1] - 1))] & ~RiverTypes.GORGE & 0xff;
	}
}
