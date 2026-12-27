package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.IslandDomainFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.CanonicalLandmassResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.GeodesicOwnership;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.IslandDomainResolver;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.artifact.WorldFluvialManifestSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicOwnershipCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/**
 * Writes current canonical transport for reader fixtures. The decoded payload and sampled-input provenance are retained.
 */
public record CanonicalRepositoryFiles(Path storeRoot, HydrologyArtifactStore store, FluvialRepository.Identity identity,
	StoredFormFiles.Written written, WorldFluvialManifest.V3 manifest, HydrologyDomainDescriptor descriptor,
	Map<String, CanonicalLandmassFile.Prepared> metadata) {

	public record Geometry(HydrologyDomainDescriptor descriptor, GeodesicOwnership ownership) { }

	public static Geometry resolve(RealIslandFixture fixture) {
		int anchor = -1;
		for (int n = 0; n < fixture.land.length; n++) {
			if (fixture.land[n] != 0 && (anchor < 0 || fixture.base[n] > fixture.base[anchor])) anchor = n;
		}
		if (anchor < 0) throw new AssertionError("The reader fixture has no land");
		return resolve(fixture.preset, RealIslandFixture.SEED, fixture.originX + anchor % fixture.width * fixture.spacing,
			fixture.originZ + anchor / fixture.width * fixture.spacing, TerrainSurfaceSampler.heightmap(fixture.heightmap));
	}

	public static Geometry resolve(Preset preset, HolderGetter<Noise> noises, long seed, BlockPos point) {
		GeneratorContext context = GeneratorContext.makeUncached(preset, noises, (int) seed, 3, 0, 2, null);
		try {
			return resolve(preset, seed, point.getX(), point.getZ(), TerrainSurfaceSampler.heightmap(context.generator.getHeightmap()));
		} finally {
			context.close();
		}
	}

	private static Geometry resolve(Preset preset, long seed, int x, int z, TerrainSurfaceSampler sampler) {
		var scope = new CanonicalLandmassResolver().scope(IslandDomainResolver.Request.create(seed, IslandDomainFingerprint.from(preset), x, z, sampler));
		var descriptor = scope.resolveContaining(x, z)
			.orElseThrow(() -> new AssertionError("The fixture's canonical identity point is not owned land"));
		return new Geometry(descriptor, scope.ownershipForDescriptor(descriptor));
	}

	public static List<ArtifactKey> writeGeometry(HydrologyArtifactStore store, Geometry geometry) throws IOException {
		var descriptor = geometry.descriptor();
		ArtifactKey key = geometry.ownership().key();
		store.write(key, geometry.ownership(), new GeodesicOwnershipCodec(key, descriptor.seed(), descriptor.presetFingerprint()), CompressionCodec.DEFLATE);
		return List.of(key);
	}

	public static CanonicalRepositoryFiles rekey(HydrologyArtifactStore source, WorldFluvialManifest.V3 original, FluvialRepository.Identity identity,
		Geometry geometry, Path targetRoot, int nodeBudget) throws IOException {
		return rekey(source, original, identity, identity.inputFingerprint(), geometry, targetRoot, nodeBudget, false);
	}

	/** Republishes a verified archival payload whose stored header predates the current writer. */
	public static CanonicalRepositoryFiles rekeyHistorical(HydrologyArtifactStore source, WorldFluvialManifest.V3 original, FluvialRepository.Identity identity,
		ArtifactFingerprint archivedTerrain, Geometry geometry, Path targetRoot, int nodeBudget) throws IOException {
		return rekey(source, original, identity, archivedTerrain, geometry, targetRoot, nodeBudget, true);
	}

	private static CanonicalRepositoryFiles rekey(HydrologyArtifactStore source, WorldFluvialManifest.V3 original, FluvialRepository.Identity identity,
		ArtifactFingerprint sourceTerrain, Geometry geometry, Path targetRoot, int nodeBudget, boolean upgradeStoredFormat) throws IOException {
		var descriptor = geometry.descriptor();
		if (original.islandCount() != 1 || original.worldSeed() != identity.seed() || descriptor.seed() != identity.seed()) {
			throw new AssertionError("A reader fixture must keep its one island and seed");
		}
		if (Files.exists(targetRoot)) throw new IOException("Use a fresh temporary canonical transport directory");
		var island = original.island(0);
		var oldHeader = RasterContainer.peekHeader(source.directory().resolve(island.rasterKey().fileName()), island.rasterKey(), FluvialRepository.LIMITS);
		var terrain = oldHeader.prodAlgorithmVersion() < StoredFormFiles.RIVER_KINDS_PROD_ALGORITHM_VERSION ? sourceTerrain : identity.inputFingerprint();
		if (!original.inputFingerprint().equals(terrain)) throw new AssertionError("The terrain inputs of the fixture changed");
		var stored = StoredFormFiles.read(source, FluvialRepository.LIMITS, island.rasterKey(), island.vectorsKey());
		if (!oldHeader.storedFormHash().equals(island.storedFormHash())) throw new AssertionError("The original manifest does not name the decoded payload");
		var writable = upgradeStoredFormat ? stored.withCurrentVersion() : stored;
		var expectedHash = writable == stored ? island.storedFormHash() : ArtifactFingerprint.parse(ContentHash.of(writable));
		var destination = new HydrologyArtifactStore(targetRoot, FluvialRepository.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE);
		String id = descriptor.id().value();
		var written = StoredFormFiles.write(destination, identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(), id,
			identity.unitsPerNormalized(), oldHeader.inputContentHash(), writable);
		if (!written.storedFormHash().equals(expectedHash)) throw new AssertionError("Canonical transport changed the stored-form payload");
		var updated = new WorldFluvialManifest.IslandEntryV3(0, id, written.raster().fingerprint(), written.vectors().fingerprint(), written.storedFormHash(),
			island.originX(), island.originZ(), island.width(), island.height(), island.spacing(), island.ownedMinX(), island.ownedMinZ(), island.ownedMaxX(), island.ownedMaxZ(),
			island.enclosed(), island.riverContinents());
		var manifest = WorldFluvialManifest.V3.create(identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(),
			new WorldFluvialManifest.IslandEntryV3[] { updated });
		destination.write(manifest.key(), manifest, new WorldFluvialManifestSerializer.V3(manifest.key(), identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint()));
		var newHeader = RasterContainer.peekHeader(destination.directory().resolve(written.raster().fileName()), written.raster(), FluvialRepository.LIMITS);
		if (!oldHeader.inputContentHash().equals(newHeader.inputContentHash())) throw new AssertionError("D9 transport adaptation changed sampled-input provenance");
		return new CanonicalRepositoryFiles(targetRoot, destination, identity, written, manifest, descriptor,
			Map.of(id, new CanonicalLandmassFile.Prepared(descriptor, nodeBudget, writeGeometry(destination, geometry))));
	}
}
