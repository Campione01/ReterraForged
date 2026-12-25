package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.manifest.WorldFluvialManifest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.CanonicalLandmassFile;

/** A verified preview result. No context, tile, or solver arrays are kept in it. */
public record FluvialPreparationResult(Path storeDirectory, WorldFluvialManifest.V3 manifest, List<IslandReport> islands,
	long elapsedMillis, List<SkippedCandidate> skippedCandidates, Map<String, CanonicalLandmassFile.Prepared> canonicalLandmasses,
	Map<String, LandmassPreparation.GeodesicCost> resolutionGeodesicCosts, @Nullable FluvialPreparationDispatch dispatch) {
	public FluvialPreparationResult {
		Objects.requireNonNull(storeDirectory);
		Objects.requireNonNull(manifest);
		islands = List.copyOf(islands);
		skippedCandidates = List.copyOf(skippedCandidates);
		canonicalLandmasses = Map.copyOf(canonicalLandmasses);
		resolutionGeodesicCosts = Map.copyOf(resolutionGeodesicCosts);
		if (dispatch != null) {
			if (dispatch.verifiedCount() != manifest.islandCount() || dispatch.verifiedCount() != islands.size()) {
				throw new IllegalArgumentException("Preparation dispatch differs from verified coverage");
			}
			var verified = manifest.islands();
			for (var deferred : dispatch.deferredIslands()) {
				for (var entry : verified) {
					if (entry.domainId().equals(deferred.domainId())) {
						throw new IllegalArgumentException("Deferred landmass already in verified coverage: " + deferred.domainId());
					}
				}
			}
		}
	}

	public FluvialPreparationResult(Path storeDirectory, WorldFluvialManifest.V3 manifest, List<IslandReport> islands,
		long elapsedMillis, List<SkippedCandidate> skippedCandidates, Map<String, CanonicalLandmassFile.Prepared> canonicalLandmasses,
		Map<String, LandmassPreparation.GeodesicCost> resolutionGeodesicCosts) {
		this(storeDirectory, manifest, islands, elapsedMillis, skippedCandidates, canonicalLandmasses, resolutionGeodesicCosts, null);
	}

	public FluvialPreparationResult(Path storeDirectory, WorldFluvialManifest.V3 manifest, List<IslandReport> islands,
		long elapsedMillis, List<SkippedCandidate> skippedCandidates, Map<String, CanonicalLandmassFile.Prepared> canonicalLandmasses) {
		this(storeDirectory, manifest, islands, elapsedMillis, skippedCandidates, canonicalLandmasses, Map.of());
	}

	public FluvialPreparationResult(Path storeDirectory, WorldFluvialManifest.V3 manifest, List<IslandReport> islands,
		long elapsedMillis, List<SkippedCandidate> skippedCandidates) {
		this(storeDirectory, manifest, islands, elapsedMillis, skippedCandidates, Map.of());
	}

	public FluvialPreparationResult(Path storeDirectory, WorldFluvialManifest.V3 manifest, List<IslandReport> islands, long elapsedMillis) {
		this(storeDirectory, manifest, islands, elapsedMillis, List.of(), Map.of());
	}

	public Path storeRoot() { return this.storeDirectory.toAbsolutePath().getParent(); }
	public ArtifactKey manifestKey() { return this.manifest.key(); }
	public long worldSeed() { return this.manifest.worldSeed(); }
	public ArtifactFingerprint inputFingerprint() { return this.manifest.inputFingerprint(); }
	public ArtifactFingerprint settingsFingerprint() { return this.manifest.settingsFingerprint(); }

	/** Prepared islands plus the known skips from this run, not a census of all nearby land. */
	public int consideredIslandCount() { return this.islands.size() + this.skippedCandidates.size(); }

	/** Islands beyond the fixed identity limits that were skipped: like the world, they keep RTF's own terrain. */
	public List<SkippedCandidate> tooLargeIslands() { return tooLarge(this.skippedCandidates); }

	static List<SkippedCandidate> tooLarge(List<SkippedCandidate> skipped) {
		return skipped.stream().filter(skip -> skip.reason() == SkipReason.TOO_LARGE).toList();
	}

	public enum SkipReason {
		NO_LAND_NEAR_CENTER, DOMAIN_NOT_ENCLOSED, OCEAN_GUARD_BAND_UNPROVED, NEEDS_CUT_LATTICE, DISCOVERY_FAILED,
		REQUEST_LIMIT, NO_COASTAL_BASIN, NO_OWNED_LAND,
		/** Land beyond the fixed identity limits: it keeps RTF's own terrain, in the editor and in the world. */
		TOO_LARGE
	}

	/** Block coordinates of the snapped land anchor, or of the searched centre when no anchor was found. */
	public record SkippedCandidate(int x, int z, @Nullable String domainId, SkipReason reason, String detail) {
		public SkippedCandidate {
			Objects.requireNonNull(reason);
			Objects.requireNonNull(detail);
		}
	}
}
