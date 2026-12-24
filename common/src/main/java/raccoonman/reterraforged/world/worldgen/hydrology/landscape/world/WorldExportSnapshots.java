package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassCommitReceipt;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;

/** Capture a world-bound immutable READY selection before packaging a preset datapack. */
public final class WorldExportSnapshots {
	private static final String IMPORT_PROOF = "imported_bundle";

	private WorldExportSnapshots() {}

	public static WorldExportSnapshot capture(LandmassStore store, ExportSelection selection) throws IOException {
		var seal = store.world().seal();
		if (seal == null) throw new HydrologyDatapackExport.Refusal(ExportFailure.SNAPSHOT_INVALID, "The world has no committed transport seal");
		int producer = store.world().prodAlgorithmVersion();
		if (producer != StoredFormFiles.PROD_ALGORITHM_VERSION) {
			throw new HydrologyDatapackExport.Refusal(ExportFailure.OLDER_WORLD, "The world was begun by producer " + producer
				+ "; this build exports worlds of producer " + StoredFormFiles.PROD_ALGORITHM_VERSION);
		}
		var fastMode = store.settings().fastMode();
		var selected = new HashSet<>(selection.canonicalIds());
		var captured = receiptIds(store);
		var codecs = HydrologyArtifactCodecs.production();
		var base = readBase(store, seal.bindingDigest());
		var members = new ArrayList<>(base.manifest().islands());
		var canonical = new LinkedHashMap<>(base.canonical().prepared());
		var geometry = new LinkedHashMap<>(base.canonical().geometry());
		var receipts = new LinkedHashMap<String, LandmassCommitReceipt>();
		for (String id : captured) {
			if (!selection.allReady() && !selected.contains(id)) continue;
			var receipt = LandmassCommitReceipt.read(store.directory(), id, store.world().identityKey());
			if (receipt == null) throw invalid("Captured landmass receipt is missing: " + id);
			if (receipt.status() == LandmassEntry.Status.READY) {
				receipts.put(id, receipt);
				selected.remove(id);
			}
		}
		for (var member : members) selected.remove(member.domainId());
		if (!selected.isEmpty()) {
			throw new HydrologyDatapackExport.Refusal(ExportFailure.UNKNOWN_OR_UNREADY_ISLAND,
				"Selection contains an island without committed READY facts: " + selected.stream().sorted().findFirst().orElseThrow());
		}
		int baseCount = members.size();
		if ((long) baseCount + receipts.size() > WorldFluvialManifestV4.MAXIMUM_ISLANDS) {
			throw new HydrologyDatapackExport.Refusal(ExportResult.Limit.ISLANDS, (long) baseCount + receipts.size(), WorldFluvialManifestV4.MAXIMUM_ISLANDS);
		}
		long references = canonical.values().stream().mapToLong(domain -> domain.geometryKeys().size()).sum();
		for (var receipt : receipts.values()) references += receipt.geometry().size();
		if (references > CanonicalLandmassFile.MAXIMUM_V4_GEOMETRY_REFERENCES) {
			throw new HydrologyDatapackExport.Refusal(ExportResult.Limit.GEOMETRY_REFERENCES, references,
				CanonicalLandmassFile.MAXIMUM_V4_GEOMETRY_REFERENCES);
		}
		var artifacts = HydrologyArtifactStore.at(store.directory(), LandmassStore.LIMITS, codecs, CompressionCodec.NONE, HydrologyArtifactStore.Mode.WORLD);
		for (var receipt : receipts.values()) {
			var entry = store.readForExport(receipt.domainId());
			if (entry == null) throw invalid("Captured landmass cannot be read from the world store: " + receipt.domainId());
			receipt.requireEntry(entry);
			var descriptor = entry.descriptor();
			if (descriptor == null) throw invalid("Committed READY landmass is missing canonical metadata: " + entry.domainId());
			var keys = new ArrayList<ArtifactKey>();
			for (var ref : receipt.geometry()) {
				var existing = geometry.putIfAbsent(ref.key(), ref);
				if (existing != null && !existing.equals(ref)) throw invalid("Conflicting committed geometry proof for " + ref.key().fileName());
				WorldFluvialBundleVerifier.requireEnvelope(ref, artifacts.verifyRequired(ref.key(), null));
				keys.add(ref.key());
			}
			var stored = entry.storedForm();
			members.add(new WorldFluvialManifestV4.Island(entry.domainId(), entry.lattice(), entry.ownedBox(), entry.enclosed(),
				java.util.Arrays.stream(entry.riverContinents()).boxed().toList(), entry.nodeBudget(), stored.storedFormHash(),
				WorldFluvialBundleExporter.proof(artifacts, stored.raster()), WorldFluvialBundleExporter.proof(artifacts, stored.vectors()),
				entry.rills() == null ? null : WorldFluvialBundleExporter.proof(artifacts, entry.rills())));
			if (canonical.putIfAbsent(entry.domainId(), new CanonicalLandmassFile.Prepared(descriptor, entry.nodeBudget(), keys, entry.profile())) != null) {
				throw invalid("A READY receipt duplicates an imported island: " + entry.domainId());
			}
		}
		return new WorldExportSnapshot(seal.identity(), baseCount, members, canonical, artifacts, fastMode, geometry);
	}

	private static List<String> receiptIds(LandmassStore store) throws IOException {
		Path directory = LandmassCommitReceipt.directory(store.directory());
		// Receipt publication takes the same monitor. Release it before locking or decoding any individual entry.
		synchronized (store) {
			if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) return List.of();
			if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw invalid("The committed coverage directory is invalid");
			var ids = new ArrayList<String>();
			try (var files = Files.newDirectoryStream(directory, "*" + LandmassCommitReceipt.FILE_SUFFIX)) {
				for (Path file : files) {
					String name = file.getFileName().toString();
					String id = name.substring(0, name.length() - LandmassCommitReceipt.FILE_SUFFIX.length());
					if (!LandmassEntry.isDomainId(id)) throw invalid("Invalid domain in the committed coverage directory");
					ids.add(id);
				}
			}
			ids.sort(String::compareTo);
			return List.copyOf(ids);
		}
	}

	private static WorldFluvialBundleVerifier.VerifiedV4 readBase(LandmassStore store, ArtifactFingerprint expected) throws IOException {
		Path proof = store.root().resolve(IMPORT_PROOF);
		WorldFluvialBinding binding;
		try (var input = Files.newInputStream(proofFile(proof, WorldFluvialBinding.FILE_NAME))) {
			byte[] encoded = input.readNBytes(WorldFluvialBinding.MAXIMUM_BYTES + 1);
			if (!expected.equals(ArtifactFingerprint.hash(encoded))) throw invalid("The imported snapshot does not match its recorded binding");
			binding = WorldFluvialBinding.deserializeCurrent(encoded);
		}
		var result = WorldFluvialBundleVerifier.readV4(null, binding, name -> Files.newInputStream(proofFile(proof, name)),
			HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
		var expectedIds = store.seeded().stream().map(LandmassEntry::domainId).toList();
		var foundIds = result.manifest().islands().stream().map(WorldFluvialManifestV4.Island::domainId).toList();
		if (!expectedIds.equals(foundIds)) throw invalid("The imported snapshot differs from the committed READY set");
		for (var expectedEntry : store.seeded()) {
			var current = store.readForExport(expectedEntry.domainId());
			var prepared = result.canonical().prepared().get(expectedEntry.domainId());
			if (current == null || !expectedEntry.hash().equals(current.hash()) || !current.profile().equals(prepared.profile())) {
				throw invalid("The imported READY entry has changed: " + expectedEntry.domainId());
			}
		}
		return result;
	}

	private static Path proofFile(Path directory, String name) throws IOException {
		Path file = directory.resolve(name);
		if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
			throw invalid("The saved import proof is missing " + name);
		}
		return file;
	}

	private static HydrologyDatapackExport.Refusal invalid(String detail) {
		return new HydrologyDatapackExport.Refusal(ExportFailure.SNAPSHOT_INVALID, detail);
	}
}
