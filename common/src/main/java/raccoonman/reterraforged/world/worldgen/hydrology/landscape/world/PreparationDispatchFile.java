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
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.BudgetRefusal;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.DeferredIsland;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason;

/** Small, optional v4 companion to a sealed READY bundle. Its binding digest names the unchanged core snapshot. */
final class PreparationDispatchFile {
	static final String FILE_NAME = "preparation_dispatch.bin";
	private static final int MAGIC = 0x52544644;
	private static final int VERSION = 2;
	private static final int VERSION_WITH_REFUSALS = 3;
	// The same as version 3 with a kind byte after each refusal; written only when a refusal is an uncertified neighbor.
	private static final int VERSION_WITH_REFUSAL_KINDS = 4;
	private static final int DOMAIN_ID_BYTES = 32;
	private static final int ROW_BYTES = DOMAIN_ID_BYTES + 3 * Integer.BYTES;
	private static final int BASE_BYTES = 3 * Integer.BYTES + 6 * Byte.BYTES + 2 * ArtifactFingerprint.BYTE_LENGTH;
	private static final int REFUSAL_BYTES = DOMAIN_ID_BYTES + 2 * Integer.BYTES;
	static final int MAXIMUM_BYTES = BASE_BYTES + FluvialPreparationDispatch.MAXIMUM_DEFERRED_ISLANDS * ROW_BYTES
		+ Byte.BYTES + FluvialPreparationDispatch.MAXIMUM_BUDGET_REFUSALS * (REFUSAL_BYTES + Byte.BYTES);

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
		boolean hasRefusals = !dispatch.budgetRefusals().isEmpty();
		boolean kinds = dispatch.budgetRefusals().stream().anyMatch(FluvialPreparationDispatch.BudgetRefusal::uncertified);
		output.writeInt(kinds ? VERSION_WITH_REFUSAL_KINDS : hasRefusals ? VERSION_WITH_REFUSALS : VERSION);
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
		output.writeBoolean(dispatch.neighborDiscoveryComplete());
		output.writeByte(dispatch.deferredIslands().size());
		for (var island : dispatch.deferredIslands()) {
			output.write(island.domainId().getBytes(StandardCharsets.US_ASCII));
			output.writeInt(island.anchorX());
			output.writeInt(island.anchorZ());
			output.writeInt(island.quality().nodeBudget());
		}
		if (hasRefusals) {
			output.writeByte(dispatch.budgetRefusals().size());
			for (var refusal : dispatch.budgetRefusals()) {
				output.write(refusal.domainId().getBytes(StandardCharsets.US_ASCII));
				output.writeInt(refusal.anchorX());
				output.writeInt(refusal.anchorZ());
				if (kinds) output.writeByte(refusal.uncertified() ? 1 : 0);
			}
		}
		output.write(ArtifactFingerprint.hash(bytes.toByteArray()).bytes());
		return bytes.toByteArray();
	}

	static Checked read(InputStream source, Identity expected) throws IOException {
		byte[] bytes = source.readNBytes(MAXIMUM_BYTES + 1);
		if (bytes.length < BASE_BYTES || bytes.length > MAXIMUM_BYTES) {
			throw new IOException("Preparation dispatch length is invalid");
		}
		int payloadLength = bytes.length - ArtifactFingerprint.BYTE_LENGTH;
		byte[] digest = ArtifactFingerprint.hash(Arrays.copyOf(bytes, payloadLength)).bytes();
		if (!Arrays.equals(digest, 0, digest.length, bytes, payloadLength, bytes.length)) {
			throw new IOException("Preparation dispatch checksum differs");
		}
		var input = new DataInputStream(new ByteArrayInputStream(bytes, 0, payloadLength));
		if (input.readInt() != MAGIC) throw new IOException("Preparation dispatch format is invalid");
		int version = input.readInt();
		if (version != VERSION && version != VERSION_WITH_REFUSALS && version != VERSION_WITH_REFUSAL_KINDS) throw new IOException("Preparation dispatch format is invalid");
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
		int complete = input.readUnsignedByte();
		if (complete > 1) throw new IOException("Preparation discovery flag is invalid");
		int count = input.readUnsignedByte();
		if (count > FluvialPreparationDispatch.MAXIMUM_DEFERRED_ISLANDS || input.available() < count * ROW_BYTES
			|| version == VERSION && input.available() != count * ROW_BYTES) {
			throw new IOException("Preparation dispatch count differs from its length");
		}
		try {
			var deferred = new ArrayList<DeferredIsland>(count);
			for (int i = 0; i < count; i++) {
				String id = new String(input.readNBytes(DOMAIN_ID_BYTES), StandardCharsets.US_ASCII);
				int x = input.readInt(), z = input.readInt(), budget = input.readInt();
				var quality = Arrays.stream(FluvialQuality.values()).filter(value -> value.nodeBudget() == budget).findFirst()
					.orElseThrow(() -> new IOException("Preparation dispatch has an invalid creation quality"));
				deferred.add(new DeferredIsland(id, x, z, quality));
			}
			var refusals = version == VERSION ? List.<BudgetRefusal>of() : readRefusals(input, version == VERSION_WITH_REFUSAL_KINDS);
			var dispatch = new FluvialPreparationDispatch(requested, verified, seconds, stop, deferred, complete == 1, refusals);
			check(dispatch, expected);
			return new Checked(dispatch, bytes);
		} catch (IllegalArgumentException invalid) {
			throw new IOException("Preparation dispatch is invalid", invalid);
		}
	}

	private static List<BudgetRefusal> readRefusals(DataInputStream input, boolean kinds) throws IOException {
		int count = input.readUnsignedByte();
		int rowBytes = kinds ? REFUSAL_BYTES + Byte.BYTES : REFUSAL_BYTES;
		if (count < 1 || count > FluvialPreparationDispatch.MAXIMUM_BUDGET_REFUSALS || input.available() != count * rowBytes) {
			throw new IOException("Preparation refusal count differs from its length");
		}
		var refusals = new ArrayList<BudgetRefusal>(count);
		for (int i = 0; i < count; i++) {
			var id = new String(input.readNBytes(DOMAIN_ID_BYTES), StandardCharsets.US_ASCII);
			int x = input.readInt(), z = input.readInt();
			int kind = kinds ? input.readUnsignedByte() : 0;
			if (kind > 1) throw new IOException("Preparation refusal kind is invalid");
			refusals.add(new BudgetRefusal(id, x, z, kind == 1));
		}
		return refusals;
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
				|| !canonicalAnchor(island.domainId(), island.anchorX(), island.anchorZ(), expected)) {
				throw new IOException("Preparation dispatch has an invalid deferred identity or profile: " + island.domainId());
			}
		}
		for (var refusal : dispatch.budgetRefusals()) {
			if (expected.readyIds().contains(refusal.domainId())
				|| !canonicalAnchor(refusal.domainId(), refusal.anchorX(), refusal.anchorZ(), expected)) {
				throw new IOException("Preparation dispatch has an invalid budget refusal: " + refusal.domainId());
			}
		}
	}

	private static boolean canonicalAnchor(String id, int x, int z, Identity expected) {
		if (Math.abs((long) x) > HydrologyLimits.WORLD_LIMIT || Math.abs((long) z) > HydrologyLimits.WORLD_LIMIT) return false;
		for (var kind : LandmassKind.values()) {
			if (x % kind.spacing() == 0 && z % kind.spacing() == 0
				&& HydrologyDomainId.create(expected.seed(), expected.domain(), x, z, kind.identityVersion()).value().equals(id)) {
				return true;
			}
		}
		return false;
	}
}
