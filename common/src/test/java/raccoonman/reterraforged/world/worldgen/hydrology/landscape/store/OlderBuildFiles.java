package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKind;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CompressionCodec;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactCodecs;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.HydrologyArtifactStore;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.VectorsArtifactSerializer;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * Decision 19 fixtures: a landmass's raster and vectors exactly as a build of another production algorithm version names and
 * heads them, and the entry or seed that build would have written for them.
 */
public final class OlderBuildFiles {
	/** The previous-form producer, paired with the current form to exercise Decision 19 on an unreadable combination. */
	public static final int UNREADABLE_OLDER_ALGORITHM = StoredFormFiles.PREVIOUS_PROD_ALGORITHM_VERSION;

	private OlderBuildFiles() {
	}

	/** The files of one stored form; the entry they need goes with them. */
	public record Written(StoredFormFiles.Written keys, StoredForm form, int algorithm, RasterContainer.VerifiedIndex index) {
		public LandmassEntry.StoredFormRef ref() {
			return new LandmassEntry.StoredFormRef(this.form.header.version, this.algorithm, this.keys.raster(), this.keys.vectors(), this.keys.storedFormHash(),
				this.index.leadBytes(), this.index.leadHash());
		}

		public LandmassEntry.Lattice lattice() {
			var h = this.form.header;
			return new LandmassEntry.Lattice((int) h.originX, (int) h.originZ, h.width, h.height, (int) h.spacing);
		}

		public LandmassEntry.OwnedBox ownedBox() {
			int[] box = RealisticFluvialOverlay.ownedBox(this.form);
			return new LandmassEntry.OwnedBox(box[0], box[1], box[2], box[3]);
		}
	}

	public static Written write(Path storeDirectory, FluvialRepository.Identity identity, String domainId, ArtifactFingerprint inputContentHash, StoredForm form,
		int algorithm) throws IOException {
		ArtifactFingerprint stored = ArtifactFingerprint.parse(ContentHash.of(form));
		var h = form.header;
		ArtifactFingerprint raster = HydrologyArtifactFingerprints.raster(identity.seed(), identity.inputFingerprint(), identity.settingsFingerprint(), domainId,
			algorithm, h.version, h.originX, h.originZ, h.spacing, h.width, h.height, stored);
		var keys = new StoredFormFiles.Written(new ArtifactKey(ArtifactKind.RASTER, RasterContainer.SEMANTIC_VERSION, raster),
			new ArtifactKey(ArtifactKind.VECTORS, VectorsArtifactSerializer.SEMANTIC_VERSION, HydrologyArtifactFingerprints.vectors(raster, stored)), stored);
		RasterContainer.Header c = StoredFormFiles.rasterHeader(domainId, identity.unitsPerNormalized(), inputContentHash, h, stored);
		var header = new RasterContainer.Header(c.storedFormVersion(), algorithm, c.domainId(), c.originX(), c.originZ(), c.spacing(), c.width(), c.height(),
			c.seaLevel(), c.readParameters(), c.unitsPerNormalized(), c.tile(), c.apronLow(), c.apronHigh(), c.tilesX(), c.tilesZ(), c.storedFormHash(),
			c.inputContentHash());
		var artifacts = HydrologyArtifactStore.at(storeDirectory, LandmassStore.LIMITS, HydrologyArtifactCodecs.production(), CompressionCodec.NONE,
			HydrologyArtifactStore.Mode.PREVIEW);
		artifacts.writeRaster(keys.raster(), header, StoredFormFiles.rasterTiles(form));
		Files.write(storeDirectory.resolve(keys.vectors().fileName()), StoredFormFiles.vectorsFile(keys, domainId, form, HydrologyArtifactCodecs.production(),
			LandmassStore.LIMITS, HydrologyParallelism.direct()));
		var index = RasterContainer.openIndex(storeDirectory.resolve(keys.raster().fileName()), keys.raster(), HydrologyArtifactCodecs.production(), LandmassStore.LIMITS);
		return new Written(keys, form, algorithm, index);
	}

	/** The explored entry of the files, written under its name. */
	public static LandmassEntry explore(Path storeDirectory, ArtifactFingerprint identityKey, String domainId, Written files, int nodeBudget,
		@Nullable CoarseLand coarseLand, boolean enclosed, long[] riverContinents, @Nullable HydrologyDomainDescriptor descriptor) throws IOException {
		LandmassEntry entry = LandmassEntry.ready(identityKey, domainId, LandmassEntry.Origin.EXPLORED, -1, nodeBudget, coarseLand, files.ref(), files.lattice(),
			files.ownedBox(), enclosed, riverContinents, descriptor);
		Files.write(storeDirectory.resolve(entry.fileName()), entry.serialize());
		return entry;
	}

	/** The manifest island an editor bundle of that build would name for the files, at this ordinal. */
	public static WorldFluvialManifest.IslandEntryV3 island(int ordinal, String domainId, Written files, boolean enclosed, long[] riverContinents) {
		var lattice = files.lattice();
		var box = files.ownedBox();
		return new WorldFluvialManifest.IslandEntryV3(ordinal, domainId, files.keys().raster().fingerprint(), files.keys().vectors().fingerprint(),
			files.keys().storedFormHash(), lattice.originX(), lattice.originZ(), lattice.width(), lattice.height(), lattice.spacing(), box.minX(), box.minZ(),
			box.maxX(), box.maxZ(), enclosed, riverContinents);
	}
}
