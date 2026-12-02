package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;

/**
 * {@code coarse_land.bin} of an editor bundle: the coarse land of every island its manifest names, so that the seeded entries of a
 * world record it as explored entries do. It belongs to exactly one manifest: it names the manifest's key, and the binding
 * authenticates the manifest. A bundle without it (made before it existed) seeds its entries without coarse land.
 * <p>
 * Big-endian: magic, version, the manifest key's fingerprint, the island count, per island in manifest order its id (32 ASCII hex
 * digits) and its coarse land | SHA-256 of everything before.
 */
public final class CoarseLandFile {
	public static final String FILE_NAME = "coarse_land.bin";
	public static final int VERSION = 1;
	/** Five islands of the largest coarse land an entry holds. */
	public static final int MAXIMUM_BYTES = 5 * (CoarseLand.MAXIMUM_NODES / 8 + 64) + 1024;
	private static final int MAGIC = 0x46574c43;

	private CoarseLandFile() {
	}

	/** @param coarseLand the coarse land of each island of the manifest, by id; every island has one */
	public static byte[] serialize(WorldFluvialManifest.V3 manifest, Map<String, CoarseLand> coarseLand) {
		if (coarseLand.size() != manifest.islandCount()) {
			throw new IllegalArgumentException("The coarse land of a bundle covers every island of its manifest");
		}
		ByteArrayOutputStream buffer = new ByteArrayOutputStream();
		try (DataOutputStream output = new DataOutputStream(buffer)) {
			output.writeInt(MAGIC);
			output.writeInt(VERSION);
			output.write(manifest.key().fingerprint().bytes());
			output.writeByte(manifest.islandCount());
			for (WorldFluvialManifest.IslandEntryV3 island : manifest.islands()) {
				CoarseLand land = coarseLand.get(island.domainId());
				if (land == null) {
					throw new IllegalArgumentException("Island " + island.domainId() + " has no coarse land");
				}
				output.write(island.domainId().getBytes(StandardCharsets.US_ASCII));
				land.write(output);
			}
			output.write(ArtifactFingerprint.hash(buffer.toByteArray()).bytes());
		} catch (IOException impossible) {
			throw new IllegalStateException(impossible);
		}
		return buffer.toByteArray();
	}

	/**
	 * The coarse land of each island of {@code manifest}, in manifest order.
	 *
	 * @throws IOException the file is damaged, of another version, or belongs to another manifest
	 */
	public static Map<String, CoarseLand> parse(byte[] encoded, WorldFluvialManifest.V3 manifest) throws IOException {
		int body = encoded.length - ArtifactFingerprint.BYTE_LENGTH;
		if (encoded.length > MAXIMUM_BYTES || body < 2 * Integer.BYTES
			|| !Arrays.equals(encoded, body, encoded.length, ArtifactFingerprint.hash(Arrays.copyOf(encoded, body)).bytes(), 0, ArtifactFingerprint.BYTE_LENGTH)) {
			throw new IOException("the coarse land file is damaged (length or checksum)");
		}
		try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(encoded, 0, body))) {
			if (input.readInt() != MAGIC) {
				throw new IOException("it is not a coarse land file");
			}
			int version = input.readInt();
			if (version != VERSION) {
				throw new IOException("the coarse land file has version " + version + " (this build reads " + VERSION + ")");
			}
			byte[] manifestKey = new byte[ArtifactFingerprint.BYTE_LENGTH];
			input.readFully(manifestKey);
			ArtifactKey expected = manifest.key();
			if (!ArtifactFingerprint.ofBytes(manifestKey).equals(expected.fingerprint())) {
				throw new IOException("the coarse land file belongs to another manifest than " + expected.fileName());
			}
			WorldFluvialManifest.IslandEntryV3[] islands = manifest.islands();
			if (input.readUnsignedByte() != islands.length) {
				throw new IOException("the coarse land file does not cover the manifest's islands");
			}
			Map<String, CoarseLand> found = new LinkedHashMap<>();
			for (WorldFluvialManifest.IslandEntryV3 island : islands) {
				byte[] id = new byte[LandmassEntry.DOMAIN_ID_LENGTH];
				input.readFully(id);
				if (!new String(id, StandardCharsets.US_ASCII).equals(island.domainId())) {
					throw new IOException("the coarse land file names another island than " + island.domainId());
				}
				found.put(island.domainId(), CoarseLand.read(input));
			}
			if (input.read() != -1) {
				throw new IOException("the coarse land file contains trailing data");
			}
			return found;
		} catch (EOFException truncated) {
			throw new IOException("the coarse land file is truncated", truncated);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("the coarse land file is damaged: " + invalid.getMessage(), invalid);
		}
	}
}
