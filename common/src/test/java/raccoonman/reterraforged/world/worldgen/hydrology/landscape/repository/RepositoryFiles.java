package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import java.io.IOException;
import java.nio.file.Path;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;

/**
 * A real island's solved stored form written as a world would receive it: raster and vectors through StoredFormFiles, a v3
 * manifest with the island's owned box and river continents, all with the identity of the fixture's preset and seed.
 */
public final class RepositoryFiles {
	public static final String DOMAIN = "00112233445566778899aabbccddeeff";

	public final Path storeRoot;
	public final HydrologyArtifactStore store;
	public final FluvialRepository.Identity identity;
	public final StoredFormFiles.Written written;
	public final WorldFluvialManifest.V3 manifest;

	private RepositoryFiles(Path storeRoot, HydrologyArtifactStore store, FluvialRepository.Identity identity, StoredFormFiles.Written written,
		WorldFluvialManifest.V3 manifest) {
		this.storeRoot = storeRoot;
		this.store = store;
		this.identity = identity;
		this.written = written;
		this.manifest = manifest;
	}

	public static RepositoryFiles write(RealIslandFixture f, Path storeRoot) throws IOException {
		return write(f, storeRoot, f.result.stored);
	}

	/** The fixture's island with another stored form of the same lattice (a test of what a reader refuses). */
	public static RepositoryFiles write(RealIslandFixture f, Path storeRoot, raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm stored) throws IOException {
		FluvialRepository.Identity identity = FluvialRepository.Identity.of(f.preset, RealIslandFixture.SEED);
		HydrologyArtifactStore store = new HydrologyArtifactStore(storeRoot, FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		StoredFormFiles.Written written = StoredFormFiles.write(store, RealIslandFixture.SEED, identity.inputFingerprint(), identity.settingsFingerprint(), DOMAIN,
			identity.unitsPerNormalized(), ArtifactFingerprint.hashUtf8("real island fixture " + f.islandX + "," + f.islandZ), stored.withCurrentVersion());
		WorldFluvialManifest.IslandEntryV3 island = new WorldFluvialManifest.IslandEntryV3(0, DOMAIN, written.raster().fingerprint(),
			written.vectors().fingerprint(), written.storedFormHash(), f.originX, f.originZ, f.width, f.height, f.spacing, f.box[0], f.box[1], f.box[2], f.box[3],
			true, f.riverContinents);
		WorldFluvialManifest.V3 manifest = WorldFluvialManifest.V3.create(RealIslandFixture.SEED, identity.inputFingerprint(), identity.settingsFingerprint(),
			new WorldFluvialManifest.IslandEntryV3[] { island });
		store.write(manifest.key(), manifest, new WorldFluvialManifestSerializer.V3(manifest.key(), RealIslandFixture.SEED, identity.inputFingerprint(),
			identity.settingsFingerprint()));
		return new RepositoryFiles(storeRoot, store, identity, written, manifest);
	}

	public Path raster() {
		return this.store.directory().resolve(this.written.raster().fileName());
	}

	public Path vectors() {
		return this.store.directory().resolve(this.written.vectors().fileName());
	}

	public Path manifestFile() {
		return this.store.directory().resolve(this.manifest.key().fileName());
	}
}
