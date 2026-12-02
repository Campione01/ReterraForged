package raccoonman.reterraforged.world.worldgen.hydrology.domain;

public final class HydrologyDomainIntegrity {
	private HydrologyDomainIntegrity() {
	}

	public static long hash(
		long seed,
		String fingerprint,
		int algorithmVersion,
		int anchorX,
		int anchorZ,
		HydrologyBounds landBounds,
		HydrologyBounds samplingBounds,
		int coarseSpacing,
		int refinementSpacing,
		int oceanGuardCells,
		long[] land,
		long[] coastline,
		long[] outlets
	) {
		long hash = 0xCBF29CE484222325L;
		hash = mix(hash, seed);
		for (int i = 0; i < fingerprint.length(); i++) hash = mix(hash, fingerprint.charAt(i));
		hash = mix(hash, algorithmVersion);
		hash = mix(hash, anchorX);
		hash = mix(hash, anchorZ);
		hash = mixBounds(hash, landBounds);
		hash = mixBounds(hash, samplingBounds);
		hash = mix(hash, coarseSpacing);
		hash = mix(hash, refinementSpacing);
		hash = mix(hash, oceanGuardCells);
		for (long value : land) hash = mix(hash, value);
		for (long value : coastline) hash = mix(hash, value);
		for (long value : outlets) hash = mix(hash, value);
		return hash;
	}

	public static boolean valid(HydrologyDomainDescriptor descriptor) {
		return descriptor.contentHash() == hash(
			descriptor.seed(),
			descriptor.presetFingerprint().value(),
			descriptor.algorithmVersion(),
			descriptor.canonicalAnchorX(),
			descriptor.canonicalAnchorZ(),
			descriptor.landBounds(),
			descriptor.samplingBounds(),
			descriptor.coarseSpacing(),
			descriptor.refinementSpacing(),
			descriptor.oceanGuardCells(),
			descriptor.coarseLandMask(),
			descriptor.coastline(),
			descriptor.outletBoundary()
		);
	}

	private static long mixBounds(long hash, HydrologyBounds bounds) {
		hash = mix(hash, bounds.minX());
		hash = mix(hash, bounds.minZ());
		hash = mix(hash, bounds.maxX());
		return mix(hash, bounds.maxZ());
	}

	private static long mix(long hash, long value) {
		return (hash ^ value) * 0x100000001B3L;
	}
}