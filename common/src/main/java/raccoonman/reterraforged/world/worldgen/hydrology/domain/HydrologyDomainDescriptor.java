package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.Arrays;
import java.util.Optional;

import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

public record HydrologyDomainDescriptor(
	HydrologyDomainId id,
	long seed,
	IslandDomainFingerprint presetFingerprint,
	int algorithmVersion,
	int canonicalAnchorX,
	int canonicalAnchorZ,
	HydrologyBounds landBounds,
	HydrologyBounds samplingBounds,
	int coarseSpacing,
	int refinementSpacing,
	int oceanGuardCells,
	long[] coarseLandMask,
	long[] coastline,
	long[] outletBoundary,
	long contentHash
) {
	public HydrologyDomainDescriptor {
		if (coarseSpacing <= 0 || refinementSpacing <= 0 || coarseSpacing % refinementSpacing != 0) {
			throw new IllegalArgumentException("Domain sampling spacings must be positive and divisible");
		}
		if (oceanGuardCells < 2) {
			throw new IllegalArgumentException("A hydrology domain requires at least two ocean guard cells");
		}
		coarseLandMask = sortedCopy(coarseLandMask);
		coastline = sortedCopy(coastline);
		outletBoundary = sortedCopy(outletBoundary);
	}

	@Override
	public long[] coarseLandMask() {
		return this.coarseLandMask.clone();
	}

	@Override
	public long[] coastline() {
		return this.coastline.clone();
	}

	@Override
	public long[] outletBoundary() {
		return this.outletBoundary.clone();
	}

	/** For FINE_ONLY, coarseLandMask is the complete 16-grid identity mask; the existing serialized field is retained. */
	public Optional<LandmassKind> canonicalKind() {
		return LandmassKind.fromIdentity(this.algorithmVersion, this.coarseSpacing);
	}

	public boolean containsCoarseLand(int blockX, int blockZ) {
		int gridX = Math.floorDiv(blockX, this.coarseSpacing);
		int gridZ = Math.floorDiv(blockZ, this.coarseSpacing);
		long packed = pack(gridX, gridZ);
		return Arrays.binarySearch(this.coarseLandMask, packed) >= 0;
	}

	public static long pack(int x, int z) {
		return ((long) x << 32) | Integer.toUnsignedLong(z);
	}

	public static int unpackX(long packed) {
		return (int) (packed >> 32);
	}

	public static int unpackZ(long packed) {
		return (int) packed;
	}

	private static long[] sortedCopy(long[] values) {
		long[] copy = values == null ? new long[0] : values.clone();
		Arrays.sort(copy);
		return copy;
	}
}
