package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Map;
import java.util.concurrent.CancellationException;

import it.unimi.dsi.fastutil.HashCommon;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicLandRegion;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.SubgridLandSearch;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;

/**
 * One worker's copy of the owner scope's search for LAND columns the observed band could not settle. It reads LAND from the band
 * and, outside it, from the terrain, and it knows owners only from labels that were complete before the phase. Whatever could
 * start a flood, meet a refusal or pass the search limit stays unsettled for the coordinator.
 */
final class CensusFringeSearch implements TerrainSurfaceSampler {
	static final byte UNSETTLED = -1, LOCAL = 1, FOREIGN = 2;
	private static final int FINE = GeodesicLandRegion.FINE_SPACING, SLOTS = 1 << 13;
	/** The search's two arrays, the remembered columns and headers. */
	static final long BYTES = 128L * 1024;

	private final HydrologyDomainDescriptor descriptor;
	private final CanonicalLandmassResolver.Scope scope;
	private final GeodesicOwnership primary;
	private final TerrainSurfaceSampler terrain;
	private final SubgridLandSearch search = new SubgridLandSearch();
	private final long[] keys = new long[SLOTS];
	/** 0 empty, 1 not LAND, 2 LAND. */
	private final byte[] known = new byte[SLOTS];
	private Map<GeodesicLandRegion, GeodesicOwnership> completed = Map.of();
	private Bounds band;
	private NativeCensusTile.Field field;
	private boolean unknownOwner;
	/** Since the last collect. */
	private long projections, ownerLookups, closedMisses;

	CensusFringeSearch(HydrologyDomainDescriptor descriptor, CanonicalLandmassResolver.Scope scope, GeodesicOwnership primary,
			TerrainSurfaceSampler terrain) {
		this.descriptor = descriptor;
		this.scope = scope;
		this.primary = primary;
		this.terrain = terrain;
	}

	/** The completed ownerships are keyed by region identity and stay unchanged for the phase. */
	void begin(Bounds band, NativeCensusTile.Field field, Map<GeodesicLandRegion, GeodesicOwnership> completed) {
		this.band = band;
		this.field = field;
		this.completed = completed;
	}

	/** The owner scope's answer for one LAND column off the 16-grid. Nothing is counted for an unsettled one. */
	byte settle(int x, int z) {
		int sx = NativeAdaptiveTerrain.aligned(x), sz = NativeAdaptiveTerrain.aligned(z);
		if (sx == x && sz == z) return UNSETTLED;
		try {
			if (this.land(sx, sz) && (this.path(x, z, sx, sz, true) || this.path(x, z, sx, sz, false))) return this.settled(sx, sz, 0);
			this.unknownOwner = false;
			var found = this.search.findDetailed(x, z, this, (bx, bz) -> {
				this.unknownOwner |= this.owner(bx, bz) == null;
				return true;
			}, () -> false);
			if (this.unknownOwner) return UNSETTLED;
			var hit = found.hit();
			if (hit != null) return this.settled(hit.x(), hit.z(), found.ownershipChecks());
			if (found.completedSteps() == SubgridLandSearch.MAX_STEPS) return UNSETTLED;
			this.projections++;
			this.ownerLookups += found.ownershipChecks();
			this.closedMisses++;
			return FOREIGN;
		} catch (CancellationException cancelled) {
			throw cancelled;
		} catch (RuntimeException unread) {
			// The coordinator repeats the column in row order and reports what it meets there.
			return UNSETTLED;
		}
	}

	private byte settled(int x, int z, int checks) {
		var owner = this.owner(x, z);
		if (owner == null) return UNSETTLED;
		boolean local = owner.id().equals(this.descriptor.id());
		if (local && owner.contentHash() != this.descriptor.contentHash()) return UNSETTLED;
		this.projections++;
		this.ownerLookups += checks + 1L;
		return local ? LOCAL : FOREIGN;
	}

	private HydrologyDomainDescriptor owner(int x, int z) {
		var owner = this.primary.ownerAtFine(x / FINE, z / FINE);
		if (owner != null) return owner;
		var region = this.scope.cachedRegionAt(x, z);
		var labels = region == null ? null : this.completed.get(region);
		return labels == null ? null : labels.ownerAtFine(x / FINE, z / FINE);
	}

	/** The scope's cardinal witness: every column strictly between a LAND column and its LAND representative is LAND. */
	private boolean path(int x, int z, int sx, int sz, boolean xFirst) {
		int dx = Integer.compare(sx, x), dz = Integer.compare(sz, z);
		while (true) {
			if (x != sx && (xFirst || z == sz)) x += dx;
			else z += dz;
			if (x == sx && z == sz) return true;
			if (!this.land(x, z)) return false;
		}
	}

	private boolean land(int x, int z) {
		if (this.band.contains(x, z)) return this.field.land(x, z);
		long key = HydrologyDomainDescriptor.pack(x, z);
		int slot = (int) HashCommon.mix(key) & SLOTS - 1;
		if (this.known[slot] != 0 && this.keys[slot] == key) return this.known[slot] == 2;
		var sample = new Sample();
		this.terrain.sample(x, z, sample);
		this.keys[slot] = key;
		this.known[slot] = (byte) (sample.land() ? 2 : 1);
		return sample.land();
	}

	/** For the search, which asks for LAND only. */
	@Override public void sample(int x, int z, Sample output) {
		float land = this.land(x, z) ? 1 : 0;
		output.set(land, land, .5F, .5F, 0, 0);
	}

	void collect(NativeCensusMetrics metrics) {
		metrics.fullProjections += this.projections;
		metrics.fullOwnerLookups += this.ownerLookups;
		metrics.closedMisses += this.closedMisses;
		this.projections = this.ownerLookups = this.closedMisses = 0;
		this.completed = Map.of();
		this.field = null;
	}
}
