package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactCompressionRegistry;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.FluvialTransportIdentity;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifestV4;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLand;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationService;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CoarseLandFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings.FastMode;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;

public final class WorldFluvialBundleExporter {
	private WorldFluvialBundleExporter() {
	}

	public static WorldFluvialBinding export(Path dataPackRoot, HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest) throws IOException {
		return export(dataPackRoot, store, manifest, HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW);
	}

	public static WorldFluvialBinding export(Path dataPackRoot, HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		ArtifactCompressionRegistry codecs, ArtifactLimits limits) throws IOException {
		return export(dataPackRoot, store, manifest, codecs, limits, null, null);
	}

	/**
	 * The bundle with the coarse land of every island of the manifest ({@link CoarseLandFile}), which a world's seeded entries then
	 * record.
	 */
	public static WorldFluvialBinding export(Path dataPackRoot, HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		Map<String, CoarseLand> coarseLand) throws IOException {
		return export(dataPackRoot, store, manifest, HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW, Objects.requireNonNull(coarseLand), null);
	}

	/** Production export: each canonical identity carries its prepared budget and complete persisted ownership. */
	public static WorldFluvialBinding exportCanonical(Path dataPackRoot, HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		Map<String, CanonicalLandmassFile.Prepared> prepared) throws IOException {
		return exportCanonical(dataPackRoot, store, manifest, prepared, null);
	}

	public static WorldFluvialBinding exportCanonical(Path dataPackRoot, HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		Map<String, CanonicalLandmassFile.Prepared> prepared, @Nullable FluvialPreparationDispatch dispatch) throws IOException {
		if (Files.isRegularFile(dataPackRoot.resolve("pack.mcmeta"), LinkOption.NOFOLLOW_LINKS)) {
			var staged = FluvialTransportIdentities.staged(dataPackRoot, manifest.worldSeed(), WorldFluvialBinding.DIMENSION_ID);
			var preset = IslandDomainFingerprint.from(staged.preset());
			for (var domain : prepared.values()) {
				if (!domain.descriptor().presetFingerprint().equals(preset)) {
					throw new IOException("Staged preset does not own the prepared domain " + domain.descriptor().id());
				}
			}
			return exportPreparedV4(dataPackRoot, store, manifest, prepared, staged.identity(), dispatch);
		}
		// Bare prepared-artifact fixtures have no preset or registry resources to carry a world identity.
		return export(dataPackRoot, store, manifest, HydrologyArtifactCodecs.production(), ArtifactLimits.PREVIEW, null, Map.copyOf(prepared));
	}

	static FluvialPreparationRequest spawnRequest(FluvialOverlayRequest request) {
		var preset = request.preset();
		// Fixed-set editor preparation would also compute the neighbours selected for an export.
		if (preset.fluvialErosion().worldPolicy == FluvialWorldPolicy.PRECOMPUTED_SET_ONLY) {
			var settings = preset.fluvialErosion().copy();
			settings.maximumComputedIslands = 1;
			preset = preset.withFluvialErosion(settings);
		}
		return FluvialPreparationRequest.forEditor(preset, request.noises(), request.seed());
	}

	/** Reuse the editor's spawn-first preparation and full verification before exploration can start. */
	static WorldFluvialRepositoryLoader.BundleSource prepareSpawn(Path scratch, FluvialOverlayRequest request, FluvialTransportIdentity identity)
		throws IOException {
		var store = new HydrologyArtifactStore(scratch, ArtifactLimits.PREVIEW, HydrologyArtifactCodecs.production(), CompressionCodec.DEFLATE);
		var service = new FluvialPreparationService(store, Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 16));
		var spawn = spawnRequest(request);
		var ready = service.prepare(spawn, () -> false, new SpawnPreparationLog());
		exportPreparedV4(scratch, store, ready.manifest(), ready.canonicalLandmasses(), identity, ready.dispatch());
		Path bundle = scratch.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		return new WorldFluvialRepositoryLoader.BundleSource() {
			@Override public InputStream open(String name) throws IOException { return Files.newInputStream(bundle.resolve(name)); }
			@Override public Set<String> names() throws IOException { return fileNames(bundle); }
		};
	}

	/** Wrap existing editor-ready facts in the exact transport identity the caller has established. */
	public static WorldFluvialBinding exportPreparedV4(Path dataPackRoot, HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		Map<String, CanonicalLandmassFile.Prepared> prepared, FluvialTransportIdentity identity) throws IOException {
		return exportPreparedV4(dataPackRoot, store, manifest, prepared, identity, null);
	}

	public static WorldFluvialBinding exportPreparedV4(Path dataPackRoot, HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		Map<String, CanonicalLandmassFile.Prepared> prepared, FluvialTransportIdentity identity, @Nullable FluvialPreparationDispatch dispatch)
		throws IOException {
		if (identity.seed() != manifest.worldSeed() || !identity.terrain().equals(manifest.inputFingerprint())
			|| !identity.shaping().equals(manifest.settingsFingerprint())) {
			throw new IOException("The prepared preview belongs to different staged terrain or hydrology settings");
		}
		var members = new ArrayList<WorldFluvialManifestV4.Island>(manifest.islandCount());
		for (var island : manifest.islands()) {
			var domain = prepared.get(island.domainId());
			if (domain == null) throw new IOException("Missing prepared domain " + island.domainId());
			var lattice = new LandmassEntry.Lattice(island.originX(), island.originZ(), island.width(), island.height(), island.spacing());
			var box = new LandmassEntry.OwnedBox(island.ownedMinX(), island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ());
			members.add(new WorldFluvialManifestV4.Island(island.domainId(), lattice, box, island.enclosed(),
				java.util.Arrays.stream(island.riverContinents()).boxed().toList(), domain.nodeBudget(), island.storedFormHash(),
				proof(store, island.rasterKey()), proof(store, island.vectorsKey()), island.rills() == null ? null : proof(store, island.rills())));
		}
		return exportV4(dataPackRoot, store, identity, WorldFluvialManifestV4.Source.EDITOR, members.size(), members, prepared, FastMode.PRESET, dispatch);
	}

	static WorldFluvialManifestV4.EnvelopeRef proof(HydrologyArtifactStore store, ArtifactKey key) throws IOException {
		return WorldFluvialManifestV4.EnvelopeRef.of(store.verifyRequired(key, null));
	}

	public static WorldFluvialBinding exportV4(Path dataPackRoot, HydrologyArtifactStore source, FluvialTransportIdentity identity,
		WorldFluvialManifestV4.Source kind, int baseCount, List<WorldFluvialManifestV4.Island> islands,
		Map<String, CanonicalLandmassFile.Prepared> prepared) throws IOException {
		return exportV4(dataPackRoot, source, identity, kind, baseCount, islands, prepared, FastMode.PRESET);
	}

	static WorldFluvialBinding exportV4(Path dataPackRoot, HydrologyArtifactStore source, FluvialTransportIdentity identity,
		WorldFluvialManifestV4.Source kind, int baseCount, List<WorldFluvialManifestV4.Island> islands,
		Map<String, CanonicalLandmassFile.Prepared> prepared, FastMode fastMode) throws IOException {
		return exportV4(dataPackRoot, source, identity, kind, baseCount, islands, prepared, fastMode, null);
	}

	private static WorldFluvialBinding exportV4(Path dataPackRoot, HydrologyArtifactStore source, FluvialTransportIdentity identity,
		WorldFluvialManifestV4.Source kind, int baseCount, List<WorldFluvialManifestV4.Island> islands,
		Map<String, CanonicalLandmassFile.Prepared> prepared, FastMode fastMode, @Nullable FluvialPreparationDispatch dispatch) throws IOException {
		return exportV4(dataPackRoot, kind, new WorldExportSnapshot(identity, baseCount, islands, prepared, source, fastMode), dispatch);
	}

	static WorldFluvialBinding exportSnapshot(Path pack, WorldExportSnapshot snapshot) throws IOException {
		return exportV4(pack, WorldFluvialManifestV4.Source.WORLD_SNAPSHOT, snapshot, null);
	}

	private static WorldFluvialBinding exportV4(Path dataPackRoot, WorldFluvialManifestV4.Source kind,
		WorldExportSnapshot ready, @Nullable FluvialPreparationDispatch dispatch) throws IOException {
		var source = ready.artifacts();
		var codecs = HydrologyArtifactCodecs.production();
		var limits = ArtifactLimits.PREVIEW;
		return publish(dataPackRoot, codecs, limits, staging -> {
			var references = new WorldFluvialBundleVerifier.GeometryReferences(ready.prepared());
			var geometry = new LinkedHashMap<ArtifactKey, WorldFluvialManifestV4.EnvelopeRef>();
			var captured = ready.capturedGeometry();
			if (!captured.isEmpty() && !captured.keySet().equals(references.keys())) {
				throw new HydrologyDatapackExport.Refusal(ExportFailure.SNAPSHOT_INVALID, "The captured geometry references differ from the READY set");
			}
			for (var key : references.keys()) {
				var actual = source.verifyRequired(key, null);
				if (captured.isEmpty()) geometry.put(key, WorldFluvialManifestV4.EnvelopeRef.of(actual));
				else {
					var expected = captured.get(key);
					WorldFluvialBundleVerifier.requireEnvelope(expected, actual);
					geometry.put(key, expected);
				}
			}
			WorldFluvialManifestV4 manifest;
			try (var output = Files.newOutputStream(staging.resolve(CanonicalLandmassFile.FILE_NAME), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
				var hash = CanonicalLandmassFile.writeV4(output, ready.identity(), ready.islands(), ready.prepared(), geometry, ready.fastMode());
				manifest = new WorldFluvialManifestV4(ready.identity(), kind, ready.baseCount(), hash, ready.islands());
			}
			var binding = WorldFluvialBinding.from(manifest);
			var metadata = HydrologyArtifactStore.at(staging, limits, codecs, CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
			metadata.write(manifest.key(), manifest, WorldFluvialManifestV4.serializer(manifest.key()));
			WorldFluvialBundleVerifier.readV4(null, binding, name -> Files.newInputStream(staging.resolve(name)), codecs, limits);
			if (dispatch != null) {
				byte[] receipt = PreparationDispatchFile.encode(dispatch, PreparationDispatchFile.identity(binding, manifest, ready.prepared()));
				Files.write(staging.resolve(PreparationDispatchFile.FILE_NAME), receipt, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			}
			var keys = new LinkedHashSet<ArtifactKey>();
			for (var island : ready.islands()) {
				keys.add(island.raster().key());
				keys.add(island.vectors().key());
				if (island.rills() != null) keys.add(island.rills().key());
			}
			keys.addAll(geometry.keySet());
			for (var key : keys) copyRequired(source, key, staging);
			return binding;
		});
	}

	private static WorldFluvialBinding export(Path dataPackRoot, HydrologyArtifactStore store, WorldFluvialManifest.V3 manifest,
		ArtifactCompressionRegistry codecs, ArtifactLimits limits, @Nullable Map<String, CoarseLand> coarseLand,
		@Nullable Map<String, CanonicalLandmassFile.Prepared> prepared) throws IOException {
		WorldFluvialBinding binding = WorldFluvialBinding.from(manifest);
		byte[] coarseLandFile = coarseLand == null ? null : CoarseLandFile.serialize(manifest, coarseLand);
		return publish(dataPackRoot, codecs, limits, staging -> {
			Set<ArtifactKey> keys = new LinkedHashSet<>(binding.artifactKeys());
			for (var island : manifest.islands()) if (island.rills() != null) keys.add(island.rills());
			if (prepared != null) {
				try (OutputStream stream = Files.newOutputStream(staging.resolve(CanonicalLandmassFile.FILE_NAME), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
					CanonicalLandmassFile.write(stream, manifest, prepared);
				}
				keys.addAll(new WorldFluvialBundleVerifier.GeometryReferences(prepared).keys());
			}
			for (ArtifactKey key : keys) copyRequired(store, key, staging);
			if (coarseLandFile != null) {
				Files.write(staging.resolve(CoarseLandFile.FILE_NAME), coarseLandFile, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			}
			return binding;
		});
	}

	@FunctionalInterface
	private interface Fill {
		WorldFluvialBinding write(Path staging) throws IOException;
	}

	private static void copyRequired(HydrologyArtifactStore store, ArtifactKey key, Path staging) throws IOException {
		try (OutputStream stream = Files.newOutputStream(staging.resolve(key.fileName()), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			store.exportRequired(key, stream);
		}
	}

	private static WorldFluvialBinding publish(Path dataPackRoot, ArtifactCompressionRegistry codecs, ArtifactLimits limits, Fill fill) throws IOException {
		Path output = dataPackRoot.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new IOException("World fluvial bundle output already exists");
		Files.createDirectories(output.getParent());
		Path staging = Files.createTempDirectory(output.getParent(), "." + output.getFileName() + ".export-");
		try {
			WorldFluvialBinding binding = fill.write(staging);
			Path bindingFile = staging.resolve(WorldFluvialBinding.FILE_NAME);
			Files.write(bindingFile, binding.serialize(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			try (InputStream input = Files.newInputStream(bindingFile)) {
				binding = WorldFluvialBinding.read(input);
			}
			WorldFluvialBundleVerifier.verifyBundle(fileNames(staging), binding, name -> Files.newInputStream(staging.resolve(name)), codecs, limits);
			if (Files.exists(output, LinkOption.NOFOLLOW_LINKS)) throw new IOException("World fluvial bundle output already exists");
			try {
				Files.move(staging, output, StandardCopyOption.ATOMIC_MOVE);
			} catch (AtomicMoveNotSupportedException exception) {
				throw new IOException("Atomic world fluvial bundle publication is not supported", exception);
			}
			return binding;
		} catch (IOException | RuntimeException failure) {
			try {
				deleteStaging(staging);
			} catch (IOException cleanupFailure) {
				failure.addSuppressed(cleanupFailure);
			}
			throw failure;
		}
	}

	private static Set<String> fileNames(Path directory) throws IOException {
		Set<String> names = new HashSet<>();
		try (var paths = Files.newDirectoryStream(directory)) {
			for (Path path : paths) {
				if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("World fluvial bundle contains a non-file entry");
				names.add(path.getFileName().toString());
			}
		}
		return names;
	}

	private static void deleteStaging(Path directory) throws IOException {
		try (var paths = Files.newDirectoryStream(directory)) {
			for (Path path : paths) Files.deleteIfExists(path);
		}
		Files.delete(directory);
	}
}
