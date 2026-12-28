package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.InlandTerrainBounds;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.TerrainBatch;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegions;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.SubgridLandSearch;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

import static raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptiveTerrain.aligned;

/** Worker-local probes against a completed, immutable 16-grid field. Only the
 * coordinator commits searches and full components, in the original strip order. */
final class AlignedOwnershipSampler {
	// Borrow the candidate byte until clipLand. Zero is outside, 2 requires the
	// original projector, 3 is direct, 4..67 are owned hits with their distance.
	// A closed miss is -1. Foreign hits also carry the number of out-of-region tests.
	private static final byte DIRECT = 3, CLOSED = -1, FOREIGN = -2;
	private final Heightmap map;
	private final LandmassOwnership geometry;
	private final TerrainSurfaceSampler surface;
	private final TerrainBatch terrain;
	private final BooleanSupplier cancelled;
	private final boolean[] wet = new boolean[256];
	private final byte[] endpoints = new byte[256];
	private final GeodesicLandRegions.LandBits gridLand;
	private final SubgridLandSearch search = new SubgridLandSearch();
	private OwnershipRequestBatch requests;
	private InlandTerrainBounds.DryPaths proofs;
	private int outside;

	AlignedOwnershipSampler(Heightmap map, LandmassOwnership geometry, TerrainBatch terrain, BooleanSupplier cancelled) {
		this.map = map;
		this.geometry = geometry;
		this.gridLand = geometry.landBits();
		this.surface = new LandBlocks(map, terrain, this.gridLand);
		this.terrain = terrain;
		this.cancelled = cancelled;
	}

	static boolean alignedGrid(PreparationLattice grid) {
		int fine = CanonicalLandmassResolver.CONNECTION_SPACING;
		return grid.spacing() % fine == 0 && grid.originX() % fine == 0 && grid.originZ() % fine == 0;
	}

	void resolve(PreparationLattice grid, int[] sites, int n, byte[] candidates) {
		int width = grid.width();
		if (alignedGrid(grid)) {
			for (int i = 0; i < n; i++) {
				int site = sites[i];
				if (candidates[site] != 0) {
					if (this.geometry.label(grid.blockX(site % width), grid.blockZ(site / width)) <= 0) candidates[site] = 0;
				}
			}
			return;
		}
		Arrays.fill(this.wet, 0, n, false);
		boolean queued = false;
		// A dense tile can certify a 4x4 subrectangle at once. Sparse growth
		// strips still use each site's actual anchor, with no inferred LAND.
		int block = n == 256 ? 4 : 1;
		int diagonal = (block - 1) * 16 + block - 1;
		for (int j = 0; j < n; j += 16 * block) {
			for (int i = j; i < Math.min(n, j + 16); i += block) {
				boolean dry = block == 4 && candidates[sites[i]] != 0 && candidates[sites[i + diagonal]] != 0
					&& provesPaths(grid, sites[i], sites[i + diagonal]);
				for (int row = 0; row < block; row++) for (int col = 0; col < block; col++) {
					int lane = i + row * 16 + col;
					int site = sites[lane];
					if (candidates[site] == 0) continue;
					int x = grid.blockX(site % width), z = grid.blockZ(site / width);
					int sx = aligned(x), sz = aligned(z);
					byte label = this.geometry.label(sx, sz);
					candidates[site] = label > 0 ? DIRECT : 0;
					if (dry || (sx == x && sz == z)) continue;
					int step = CanonicalLandmassResolver.CONNECTION_SPACING;
					byte endpoint = label != 0 ? 1 : (byte) this.gridLand.peek(sx / step, sz / step);
					this.endpoints[lane] = endpoint;
					queued = true;
					// A submerged endpoint defeats both cardinal paths. The full search
					// still has to decide the nearest owned site and all equal-distance ties.
					if (endpoint == 0) {
						this.wet[lane] = true;
						continue;
					}
					if (this.requests == null) this.requests = new OwnershipRequestBatch(this.map, this.terrain);
					this.requests.path(lane, x, z, sx, sz, true, endpoint == 1);
				}
			}
		}
		if (!queued) return;
		if (this.requests != null) this.requests.resolve(this.wet, this.cancelled);
		for (int i = 0; i < n; i++) {
			if (!this.wet[i] || this.endpoints[i] == 0) continue;
			int x = grid.blockX(sites[i] % width), z = grid.blockZ(sites[i] / width);
			int sx = aligned(x), sz = aligned(z);
			if (sx == x || sz == z) continue;
			this.wet[i] = false;
			this.requests.path(i, x, z, sx, sz, false, this.endpoints[i] == 1);
		}
		if (this.requests != null) this.requests.resolve(this.wet, this.cancelled);
		for (int i = 0; i < n; i++) {
			if (this.wet[i]) {
				int site = sites[i];
				candidates[site] = search(grid.blockX(site % width), grid.blockZ(site / width));
			}
		}
	}

	private boolean provesPaths(PreparationLattice grid, int first, int last) {
		if (this.proofs == null) this.proofs = new InlandTerrainBounds.DryPaths(this.map);
		int x = grid.blockX(first % grid.width()), z = grid.blockZ(first / grid.width());
		int east = grid.blockX(last % grid.width()), south = grid.blockZ(last / grid.width());
		east = Math.max(east, aligned(east));
		south = Math.max(south, aligned(south));
		return east < Integer.MAX_VALUE && south < Integer.MAX_VALUE
			&& this.proofs.test(Math.min(x, aligned(x)), Math.min(z, aligned(z)), east + 1, south + 1);
	}

	private byte search(int x, int z) {
		this.outside = 0;
		// findDetailed finishes the whole shortest layer before the signed X,Z tie break.
		// Every site passed to the callback is already known 16-grid LAND. Outside
		// the completed region FineLandComponents.hasOwner tests exactly that bit.
		var result = this.search.findDetailed(x, z, this.surface, (sx, sz) -> {
			if (this.geometry.label(sx, sz) == 0) this.outside++;
			return true;
		}, this.cancelled);
		var hit = result.hit();
		if (hit == null) return result.completedSteps() == SubgridLandSearch.MAX_STEPS ? NodeKindBuilder.CANDIDATE : CLOSED;
		if (this.geometry.label(hit.x(), hit.z()) <= 0) return (byte) (FOREIGN - this.outside);
		// A mixed tied layer needs both its distance and external probe count.
		// Replay these rare ties instead of adding a second per-node array.
		return this.outside == 0 ? (byte) (DIRECT + hit.steps()) : NodeKindBuilder.CANDIDATE;
	}

	static byte commit(LandmassOwnership geometry, int x, int z, byte decision) {
		if (decision == 0) return 0;
		if (decision == DIRECT) return NodeKindBuilder.CANDIDATE;
		boolean owned;
		if (decision == NodeKindBuilder.CANDIDATE) {
			owned = geometry.land(x, z);
		} else {
			int steps = decision == CLOSED ? 0 : decision <= FOREIGN ? -1 : decision - DIRECT;
			owned = geometry.acceptSearch(x, z, steps, decision <= FOREIGN ? FOREIGN - decision : 0);
		}
		return owned ? NodeKindBuilder.CANDIDATE : 0;
	}
}
