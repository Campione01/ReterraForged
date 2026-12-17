package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.function.BooleanSupplier;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput.BoundaryMode;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

final class SampledInputFingerprint {
	private SampledInputFingerprint() {
	}

	static ArtifactFingerprint of(PreparationLattice lattice, LatticeSampler.Sampled sampled, BooleanSupplier cancelled) {
		MessageDigest digest;
		try {
			digest = MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException impossible) {
			throw new IllegalStateException(impossible);
		}
		var buffer = ByteBuffer.allocate(64 * 1024);
		// Version 1 is the pinned legacy input; version 2 also specifies retained owned edges.
		int version = sampled.boundaryMode() == BoundaryMode.OWNED_DIVIDE ? 2 : 1;
		buffer.putInt(version).putInt(lattice.originX()).putInt(lattice.originZ()).putInt(lattice.spacing()).putInt(lattice.width())
			.putInt(lattice.height()).putInt(sampled.unitsPerNormalized()).putFloat(sampled.seaLevel());
		int nodes = lattice.nodes();
		for (int i = 0; i < nodes; i++) {
			if (buffer.remaining() < 14) flush(digest, buffer, cancelled);
			buffer.putInt(Float.floatToRawIntBits(sampled.baseElevation()[i])).put(sampled.nodeKind()[i]).put(sampled.owned()[i])
				.putInt(Float.floatToRawIntBits(sampled.erodibility()[i])).putInt(Float.floatToRawIntBits(sampled.rain()[i]));
		}
		flush(digest, buffer, cancelled);
		return ArtifactFingerprint.ofBytes(digest.digest());
	}

	/** Binds the controls and weights actually used by the successful solve before publishing its products. */
	static ArtifactFingerprint bindRunoff(ArtifactFingerprint original, RunoffProfile profile, HydrologyResult solved) {
		if (profile == RunoffProfile.LEGACY) return original;
		if (!(solved.statistics.get("climateRunoff") instanceof ClimateRunoffControls.Receipt receipt)
			|| receipt.profile() != profile) {
			throw new IllegalStateException("Prepared fluvial result is missing the selected runoff provenance");
		}
		return ArtifactFingerprint.parse(receipt.bindSampledInput(original.value()));
	}

	private static void flush(MessageDigest digest, ByteBuffer buffer, BooleanSupplier cancelled) {
		LatticeSampler.checkCancelled(cancelled);
		digest.update(buffer.array(), 0, buffer.position());
		buffer.clear();
	}
}
