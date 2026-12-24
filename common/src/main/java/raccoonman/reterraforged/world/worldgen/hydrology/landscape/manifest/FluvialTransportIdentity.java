package raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RequiredArtifactException;

/** The effective inputs that must agree before a world adopts an imported landscape. */
public record FluvialTransportIdentity(long seed, String dimension, ArtifactFingerprint preset,
	ArtifactFingerprint terrain, ArtifactFingerprint shaping, ArtifactFingerprint noiseRegistry,
	int unitsPerNormalized, double seaLevel, FluvialWorldPolicy policy) {
	private static final int MAXIMUM_DIMENSION_BYTES = 256;
	private static final Pattern DIMENSION_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");
	static final int MAXIMUM_BYTES = Long.BYTES + Short.BYTES + MAXIMUM_DIMENSION_BYTES
		+ 4 * ArtifactFingerprint.BYTE_LENGTH + Integer.BYTES + Double.BYTES + Byte.BYTES;

	public FluvialTransportIdentity {
		if (dimension == null || dimension.length() > MAXIMUM_DIMENSION_BYTES || !DIMENSION_ID.matcher(dimension).matches()
			|| preset == null || terrain == null || shaping == null || noiseRegistry == null
			|| unitsPerNormalized < 1 || !Double.isFinite(seaLevel) || policy == null) {
			throw new IllegalArgumentException("World fluvial transport identity is invalid");
		}
	}

	/** The same inputs with another settings identity. */
	public FluvialTransportIdentity withShaping(ArtifactFingerprint shaping) {
		return new FluvialTransportIdentity(this.seed, this.dimension, this.preset, this.terrain, shaping, this.noiseRegistry,
			this.unitsPerNormalized, this.seaLevel, this.policy);
	}

	public void write(DataOutputStream output) throws IOException {
		output.writeLong(this.seed);
		output.writeShort(this.dimension.length());
		output.write(this.dimension.getBytes(StandardCharsets.US_ASCII));
		output.write(this.preset.bytes());
		output.write(this.terrain.bytes());
		output.write(this.shaping.bytes());
		output.write(this.noiseRegistry.bytes());
		output.writeInt(this.unitsPerNormalized);
		output.writeDouble(this.seaLevel);
		output.writeByte(this.policy.storedId());
	}

	public static FluvialTransportIdentity read(DataInputStream input) throws IOException {
		long seed = input.readLong();
		int length = input.readUnsignedShort();
		if (length < 1 || length > MAXIMUM_DIMENSION_BYTES) {
			throw new RequiredArtifactException("World fluvial dimension identifier length is invalid");
		}
		byte[] dimension = new byte[length];
		input.readFully(dimension);
		try {
			return new FluvialTransportIdentity(seed, new String(dimension, StandardCharsets.US_ASCII), readHash(input),
				readHash(input), readHash(input), readHash(input), input.readInt(), input.readDouble(),
				FluvialWorldPolicy.fromStoredId(input.readUnsignedByte()));
		} catch (IllegalArgumentException invalid) {
			throw new RequiredArtifactException("World fluvial transport identity is invalid", invalid);
		}
	}

	public static ArtifactFingerprint readHash(DataInputStream input) throws IOException {
		byte[] bytes = new byte[ArtifactFingerprint.BYTE_LENGTH];
		input.readFully(bytes);
		return ArtifactFingerprint.ofBytes(bytes);
	}
}
