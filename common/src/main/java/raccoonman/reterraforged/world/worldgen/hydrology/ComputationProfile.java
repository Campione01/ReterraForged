package raccoonman.reterraforged.world.worldgen.hydrology;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;

/** Persisted solver provenance, independent of the reader and the world's future preference. */
public record ComputationProfile(int id, int revision) {
	public static final ComputationProfile STANDARD = new ComputationProfile(0, 0);
	/** Uses the selected runoff field and the FAST lake water balance. */
	public static final ComputationProfile FAST = new ComputationProfile(1, 3);
	public static final int WIRE_BYTES = 2 * Integer.BYTES;

	public boolean supported() {
		return this.equals(STANDARD) || this.isFast();
	}

	public boolean isFast() {
		return this.equals(FAST);
	}

	public void requireSupported(String format) throws UnsupportedArtifactVersionException {
		if (this.supported()) return;
		if (this.id != STANDARD.id && this.id != FAST.id) {
			throw new UnsupportedArtifactVersionException(format, "computation profile", this.id, FAST.id);
		}
		throw new UnsupportedArtifactVersionException(format, "computation profile " + this.id + " revision",
			this.revision, this.id == STANDARD.id ? STANDARD.revision : FAST.revision);
	}

	/** STANDARD retains the original key. FAST binds its provenance at the first divergent stage. */
	public ArtifactFingerprint bind(String stage, ArtifactFingerprint original) {
		return this.equals(STANDARD) ? original : HydrologyArtifactFingerprints.bindComputationProfile(stage, original, this.id, this.revision);
	}

	public void write(DataOutput output) throws IOException {
		output.writeInt(this.id);
		output.writeInt(this.revision);
	}

	/** A caller that scans artifacts can still identify the owning domain of an unsupported profile. */
	public static ComputationProfile read(DataInput input) throws IOException {
		return new ComputationProfile(input.readInt(), input.readInt());
	}
}
