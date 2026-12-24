package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/**
 * Which landmass a new REALISTIC world with a searched spawn computes first and spawns on. Today's landmass (the search centre's
 * own, or the one at {@link PreparationDomains#anchor}) when it holds at least {@link #MIN_NODES} 16-grid nodes; otherwise the first
 * landmass of that size met on the anchor's walk (256-block grid, rings 0 to {@link #RINGS} around the centre's grid node, the LAND
 * nodes of a ring nearest the centre first, ties in scan order); otherwise the largest landmass met, today's included and kept on
 * a tie; with neither, none.
 * A landmass's size is the 4-connected run of 16-grid nodes its canonical owner id holds from the node nearest the point it
 * was met at, counted up to {@link #MIN_NODES}. The preparation and the spawn's replay both call {@link #choose}; nothing else knows
 * the threshold.
 */
final class SpawnLandmassRule {
	/** 1 km2 of 16-block nodes (256 m2 each), rounded up. */
	static final int MIN_NODES = 3_907;
	static final int RINGS = 64;
	private static final int GRID = CanonicalLandmassResolver.CONNECTION_SPACING, COARSE = CanonicalLandmassResolver.COARSE_SPACING;

	/** A landmass and the LAND point it was met at. */
	record Choice(int x, int z, String id) {}

	@FunctionalInterface
	private interface Visit {
		/** True to stop the walk. */
		boolean land(int x, int z);
	}

	private SpawnLandmassRule() {}

	/**
	 * @param today today's first landmass for this centre and the point it was resolved at, or null when there is none
	 * @param owners canonical owners of raw LAND: an id, {@link SpawnIsland.Owners#NONE} for land without one, null when it cannot be told
	 * @return the landmass, or null when neither today nor the walk has one
	 */
	static @Nullable Choice choose(int centerX, int centerZ, @Nullable Choice today, TerrainSurfaceSampler sampler, SpawnIsland.Owners owners,
		BooleanSupplier cancelled) {
		// Today's landmass is measured once, at today's point, and stays the largest unless another is strictly larger.
		int todayNodes = today == null ? -1 : size(today, owners, MIN_NODES, cancelled);
		if (todayNodes >= MIN_NODES) return today;
		Set<String> met = new HashSet<>();
		if (today != null) met.add(today.id());
		Choice[] found = { null, today };
		int[] largest = { todayNodes };
		walk(centerX, centerZ, sampler, cancelled, (x, z) -> {
			String id = owners.ofLand(x, z);
			if (id == null || id.equals(SpawnIsland.Owners.NONE) || !met.add(id)) return false;
			var choice = new Choice(x, z, id);
			int nodes = size(choice, owners, MIN_NODES, cancelled);
			if (nodes >= MIN_NODES) {
				found[0] = choice;
				return true;
			}
			if (nodes > largest[0]) {
				largest[0] = nodes;
				found[1] = choice;
			}
			return false;
		});
		return found[0] != null ? found[0] : found[1];
	}

	/**
	 * Where a landmass chosen by {@link #choose} for this centre was met: the centre when it is LAND of that landmass, else the first
	 * walk node that is; null when neither is. For the landmass {@link #choose} returned, this is the point it returned with.
	 */
	static @Nullable Choice pointOf(String id, int centerX, int centerZ, TerrainSurfaceSampler sampler, SpawnIsland.Owners owners, BooleanSupplier cancelled) {
		var sample = new TerrainSurfaceSampler.Sample();
		sampler.sample(centerX, centerZ, sample);
		if (sample.land() && id.equals(owners.ofLand(centerX, centerZ))) return new Choice(centerX, centerZ, id);
		Choice[] found = new Choice[1];
		walk(centerX, centerZ, sampler, cancelled, (x, z) -> {
			if (!id.equals(owners.ofLand(x, z))) return false;
			found[0] = new Choice(x, z, id);
			return true;
		});
		return found[0];
	}

	// The anchor's rings: its first LAND node is PreparationDomains.anchor's.
	private static void walk(int centerX, int centerZ, TerrainSurfaceSampler sampler, BooleanSupplier cancelled, Visit visit) {
		int ox = Math.floorDiv(centerX, COARSE), oz = Math.floorDiv(centerZ, COARSE);
		var sample = new TerrainSurfaceSampler.Sample();
		for (int ring = 0; ring <= RINGS; ring++) {
			LatticeSampler.checkCancelled(cancelled);
			List<long[]> land = new ArrayList<>();
			for (int dz = -ring; dz <= ring; dz++) {
				boolean edge = Math.abs(dz) == ring;
				for (int dx = -ring; dx <= ring; dx += edge ? 1 : 2 * ring) {
					int x = Math.multiplyExact(ox + dx, COARSE), z = Math.multiplyExact(oz + dz, COARSE);
					sampler.sample(x, z, sample);
					if (!sample.land()) continue;
					long ddx = (long) x - centerX, ddz = (long) z - centerZ;
					land.add(new long[] { ddx * ddx + ddz * ddz, x, z });
				}
			}
			land.sort((a, b) -> Long.compare(a[0], b[0]));
			for (long[] point : land) {
				if (visit.land((int) point[1], (int) point[2])) return;
			}
		}
	}

	/**
	 * The 16-grid nodes 4-connected to the choice's point that its landmass owns, counted up to the bound. A 16-grid node is LAND
	 * exactly where it lies in a canonical region, so both the resolver and a world's source answer {@link SpawnIsland.Owners#NONE}
	 * for every other node and the terrain is not sampled again.
	 */
	static int size(Choice choice, SpawnIsland.Owners owners, int bound, BooleanSupplier cancelled) {
		// The owned node nearest the point within two nodes (a centre need not lie on the grid); none: the landmass has no run there.
		int ci = Math.floorDiv(choice.x() + GRID / 2, GRID), cj = Math.floorDiv(choice.z() + GRID / 2, GRID);
		int si = 0, sj = 0;
		long best = Long.MAX_VALUE;
		for (int dj = -2; dj <= 2; dj++) {
			for (int di = -2; di <= 2; di++) {
				long ex = (long) (ci + di) * GRID - choice.x(), ez = (long) (cj + dj) * GRID - choice.z();
				long d = ex * ex + ez * ez;
				if (d < best && choice.id().equals(owners.ofLand((ci + di) * GRID, (cj + dj) * GRID))) {
					best = d;
					si = ci + di;
					sj = cj + dj;
				}
			}
		}
		if (best == Long.MAX_VALUE) return 0;
		Set<Long> seen = new HashSet<>();
		ArrayDeque<int[]> queue = new ArrayDeque<>();
		seen.add(pack(si, sj));
		queue.add(new int[] { si, sj });
		while (!queue.isEmpty() && seen.size() < bound) {
			LatticeSampler.checkCancelled(cancelled);
			int[] node = queue.poll();
			int[][] around = { { node[0] + 1, node[1] }, { node[0] - 1, node[1] }, { node[0], node[1] + 1 }, { node[0], node[1] - 1 } };
			for (int[] next : around) {
				if (seen.contains(pack(next[0], next[1])) || !choice.id().equals(owners.ofLand(next[0] * GRID, next[1] * GRID))) continue;
				seen.add(pack(next[0], next[1]));
				queue.add(next);
				if (seen.size() >= bound) break;
			}
		}
		return seen.size();
	}

	private static long pack(int i, int j) {
		return ((long) i << 32) | (j & 0xFFFFFFFFL);
	}
}
