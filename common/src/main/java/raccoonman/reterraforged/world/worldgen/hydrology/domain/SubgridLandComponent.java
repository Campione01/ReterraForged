package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

import org.jetbrains.annotations.Nullable;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.IncompleteReason;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.Limits;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver.UnattachedWitness;

/**
 * D7 fallback after an unfinished 64-step no-hit. A reachable owner disproves isolation; it is never assigned here. A closure
 * that exceeds a limit, or closes as a raw islet of at least {@link FineLandComponents#AREA_THRESHOLD} blocks with no 16-grid
 * LAND, refuses; the raw land it reached is remembered as refused so no later lookup repeats the closure (review B B1).
 */
final class SubgridLandComponent {
	private static final int FINE = CanonicalLandmassResolver.CONNECTION_SPACING;
	// FIFO and this fixed west, east, north, south order choose the first owner on a tied distance layer.
	private static final int[][] STEPS = {{-1, 0}, {1, 0}, {0, -1}, {0, 1}};

	static @Nullable UnattachedWitness close(int x, int z, boolean nearestIsLand, TerrainSurfaceSampler terrain, SubgridLandSearch.OwnedSite owned,
		BooleanSupplier cancelled, Limits limits, LongConsumer preflight, RefusedLand refused) {
		preflight.accept(32L << 10);
		var seen = new LongOpenHashSet();
		var land = new LongArrayList();
		var sample = new TerrainSurfaceSampler.Sample();
		long start = HydrologyDomainDescriptor.pack(x, z);
		seen.add(start);
		land.add(start);
		int minX = x, minZ = z, maxX = x, maxZ = z;
		boolean aligned = false;
		for (int head = 0; head < land.size(); head++) {
			if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Raw LAND closure cancelled");
			long point = land.getLong(head);
			int bx = HydrologyDomainDescriptor.unpackX(point), bz = HydrologyDomainDescriptor.unpackZ(point);
			if (bx % FINE == 0 && bz % FINE == 0) {
				aligned = true;
				if (owned.owned(bx, bz)) return new UnattachedWitness(bx, bz, nearestIsLand);
			}
			for (int[] step : STEPS) {
				long px = (long) bx + step[0], pz = (long) bz + step[1];
				if (px < Integer.MIN_VALUE || px > Integer.MAX_VALUE || pz < Integer.MIN_VALUE || pz > Integer.MAX_VALUE) continue;
				int nx = (int) px, nz = (int) pz;
				long next = HydrologyDomainDescriptor.pack(nx, nz);
				if (seen.contains(next)) continue;
				if (seen.size() >= limits.maxClassifiedNodes()) throw refuse(refused, limits, IncompleteReason.CLASSIFIED_NODES, land, x, z);
				if ((seen.size() & 255) == 0) preflight.accept(96L * (seen.size() + 256L));
				seen.add(next);
				terrain.sample(nx, nz, sample);
				if (!sample.land()) continue;
				minX = Math.min(minX, nx); minZ = Math.min(minZ, nz);
				maxX = Math.max(maxX, nx); maxZ = Math.max(maxZ, nz);
				if ((long) maxX - minX > limits.maxExtentBlocks() || (long) maxZ - minZ > limits.maxExtentBlocks()) {
					throw refuse(refused, limits, IncompleteReason.EXTENT, land, x, z);
				}
				land.add(next);
			}
		}
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Raw LAND closure cancelled");
		if (!aligned && land.size() >= FineLandComponents.AREA_THRESHOLD) throw refuse(refused, limits, IncompleteReason.RAW_ISLET_WITHOUT_FIXED_ANCHOR, land, x, z);
		return null;
	}

	private static FineDiscoveryLimitException refuse(RefusedLand refused, Limits limits, IncompleteReason reason, LongArrayList land, int x, int z) {
		refused.add(RefusedLand.Patch.of(RefusedLand.Grid.RAW, limits, reason, land.toLongArray()));
		return new FineDiscoveryLimitException(reason, limits, x, z);
	}
}
