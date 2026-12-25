package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.network.hydrology.HydrologyLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainId;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.LandmassKind;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;

/** Small, optional v4 companion to a sealed READY bundle. Its binding digest names the unchanged core snapshot. */
final class PreparationDispatchFile {
	static final String FILE_NAME = "preparation_dispatch.bin";
	private static final int MAGIC = 0x52544644;
	private static final int VERSION = 1;
	private static final int DOMAIN_ID_BYTES = 32;
	private static final int ROW_BYTES = DOMAIN_ID_BYTES + 3 * Integer.BYTES;
	private static final int BASE_BYTES = 3 * Integer.BYTES + 5 * Byte.BYTES + 2 * ArtifactFingerprint.BYTE_LENGTH;
	static final int MAXIMUM_BYTES = BASE_BYTES + FluvialPreparationDispatch.MAXIMUM_DEFERRED_ISLANDS * ROW_BYTES;

	record Identity(ArtifactFingerprint bindingDigest, long seed, IslandDomainFingerprint domain,
		FluvialWorldPolicy policy, List<String> readyIds, int primaryBudget) {}

	record Checked(FluvialPreparationDispatch dispatch, byte[] bytes) {}

	private PreparationDispatchFile() {}

	static Identity identity(WorldFluvialBinding binding, WorldFluvialManifestV4 manifest, Map<String, CanonicalLandmassFile.Prepared> prepared)
		throws IOException {
		var primary = manifest.islands().getFirst();
		var domain = prepared.get(primary.domainId());
		if (domain == null) throw new IOException("Preparation dispatch has no primary canonical identity");
		return new Identity(ArtifactFingerprint.hash(binding.serialize()), manifest.identity().seed(), domain.descriptor().presetFingerprint(),
			manifest.identity().policy(), manifest.islands().stream().map(WorldFluvialManifestV4.Island::domainId).toList(), primary.nodeBudget());
	}

	static byte[] encode(FluvialPreparationDispatch dispatch, Identity expected) throws IOException {
		check(dispatch, expected);
		var bytes = new ByteArrayOutputStream(BASE_BYTES + dispatch.deferredIslands().size() * ROW_BYTES);
		var output = new DataOutputStream(bytes);
		output.writeInt(MAGIC);
		output.writeInt(VERSION);
		output.write(expected.bindingDigest().bytes());
		output.writeByte(expected.policy().storedId());
		output.writeByte(dispatch.requestedCount());
		output.writeByte(dispatch.verifiedCount());
		output.writeInt(dispatch.timeBudgetSeconds());
		output.writeByte(switch (dispatch.stopReason()) {
			case COMPLETED -> 1;
			case DEFERRED_TO_EXPLORATION -> 2;
			case TIME_BUDGET_EXHAUSTED -> 3;
		});
		output.writeByte(dispatch.deferredIslands().size());
		for (var island : dispatch.deferredIslands()) {
			output.write(island.domainId().getBytes(StandardCharsets.US_ASCII));
			output.writeInt(island.anchorX());
			output.writeInt(island.anchorZ());
			output.writeInt(island.quality().nodeBudget());
		}
		output.write(ArtifactFingerprint.hash(bytes.toByteArray()).bytes());
		return bytes.toByteArray();
	}

	static Checked read(InputStream source, Identity expected) throws IOException {
		byte[] bytes = source.readNBytes(MAXIMUM_BYTES + 1);
		if (bytes.length < BASE_BYTES || bytes.length > MAXIMUM_BYTES || (bytes.length - BASE_BYTES) % ROW_BYTES != 0) {
			throw new IOException("Preparation dispatch length is invalid");
		}
		int payloadLength = bytes.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] digest = ArtifactFingerprint.hash(Arrays.copyOf(bytes, payloadLength)).bytes();
		if (!Arrays.equals(digest, 0, digest.length, bytes, payloadLength, bytes.length)) {
			throw new IOException("Preparation dispatch checksum differs");
		}
		var input = new DataInputStream(new ByteArrayInputStream(bytes, 0, payloadLength));
		if (input.readInt() != MAGIC || input.readInt() != VERSION) throw new IOException("Preparation dispatch format is invalid");
		var binding = ArtifactFingerprint.ofBytes(input.readNBytes(ArtifactFingerprint.BYTE_LENGTH));
		if (!expected.bindingDigest().equals(binding) || input.readUnsignedByte() != expected.policy().storedId()) {
			throw new IOException("Preparation dispatch belongs to another binding or policy");
		}
		int requested = input.readUnsignedByte();
		int verified = input.readUnsignedByte();
		int seconds = input.readInt();
		StopReason stop = switch (input.readUnsignedByte()) {
			case 1 -> StopReason.COMPLETED;
			case 2 -> StopReason.DEFERRED_TO_EXPLORATION;
			case 3 -> StopReason.TIME_BUDGET_EXHAUSTED;
			default -> throw new IOException("Preparation dispatch stop reason is invalid");
		};
		int count = input.readUnsignedByte();
		if (count != (bytes.length - BASE_BYTES) / ROW_BYTES) throw new IOException("Preparation dispatch count differs from its length");
		try {
			var deferred = new ArrayList<DeferredIsland>(count);
			for (int i = 0; i < count; i++) {
				String id = new String(input.readNBytes(DOMAIN_ID_BYTES), StandardCharsets.US_ASCII);
				int x = input.readInt(), z = input.readInt(), budget = input.readInt();
				var quality = Arrays.stream(FluvialQuality.values()).filter(value -> value.nodeBudget() == budget).findFirst()
					.orElseThrow(() -> new IOException("Preparation dispatch has an invalid creation quality"));
				deferred.add(new DeferredIsland(id, x, z, quality));
			}
			var dispatch = new FluvialPreparationDispatch(requested, verified, seconds, stop, deferred);
			check(dispatch, expected);
			return new Checked(dispatch, bytes);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("Preparation dispatch is invalid", invalid);
		}
	}

	private static void check(FluvialPreparationDispatch dispatch, Identity expected) throws IOException {
		if (dispatch.verifiedCount() != expected.readyIds().size()) {
			throw new IOException("Preparation dispatch differs from the verified READY count");
		}
		if (dispatch.stopReason() == StopReason.DEFERRED_TO_EXPLORATION && expected.policy() != FluvialWorldPolicy.FOLLOWS_EXPLORATION) {
			throw new IOException("Preparation dispatch requires an exploration world");
		}
		for (var island : dispatch.deferredIslands()) {
			if (expected.readyIds().contains(island.domainId()) || island.quality().nodeBudget() != expected.primaryBudget()
				|| !canonicalAnchor(island, expected)) {
				throw new IOException("Preparation dispatch has an invalid deferred identity or profile: " + island.domainId());
			}
		}
	}

	private static boolean canonicalAnchor(DeferredIsland island, Identity expected) {
		int x = island.anchorX(), z = island.anchorZ();
		if (Math.abs((long) x) > HydrologyLimits.WORLD_LIMIT || Math.abs((long) z) > HydrologyLimits.WORLD_LIMIT) return false;
		for (var kind : LandmassKind.values()) {
			if (x % kind.spacing() == 0 && z % kind.spacing() == 0
				&& HydrologyDomainId.create(expected.seed(), expected.domain(), x, z, kind.identityVersion()).value().equals(island.domainId())) {
				return true;
			}
		}
		return false;
	}
}
