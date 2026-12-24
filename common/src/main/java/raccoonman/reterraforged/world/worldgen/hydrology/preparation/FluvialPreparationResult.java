package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.nio.file.Path;
import java.util.List;
import java.util.HashSet;
import java.util.ArrayList;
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
			if (!skippedCandidates.isEmpty() && dispatch.budgetRefusals().isEmpty()) {
				var used = new HashSet<String>();
				for (var entry : verified) used.add(entry.domainId());
				for (var deferred : dispatch.deferredIslands()) used.add(deferred.domainId());
				var refusals = new ArrayList<FluvialPreparationDispatch.BudgetRefusal>();
				for (var candidate : skippedCandidates) {
					boolean uncertified = candidate.reason() == SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED;
					if ((candidate.reason() == SkipReason.NEEDS_CUT_LATTICE || uncertified) && candidate.domainId() != null && used.add(candidate.domainId())) {
						refusals.add(new FluvialPreparationDispatch.BudgetRefusal(candidate.domainId(), candidate.x(), candidate.z(), uncertified));
						if (refusals.size() == FluvialPreparationDispatch.MAXIMUM_BUDGET_REFUSALS) break;
					}
				}
				if (!refusals.isEmpty()) dispatch = dispatch.withBudgetRefusals(refusals);
			}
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

	public boolean neighborDiscoveryComplete() { return this.dispatch == null || this.dispatch.neighborDiscoveryComplete(); }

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

	/** Preview request indexes store these ordinals. Append new reasons at the end. */
	public enum SkipReason {
		NO_LAND_NEAR_CENTER, DOMAIN_NOT_ENCLOSED, OCEAN_GUARD_BAND_UNPROVED, NEEDS_CUT_LATTICE, DISCOVERY_FAILED,
		REQUEST_LIMIT, NO_COASTAL_BASIN, NO_OWNED_LAND,
		/** Land beyond the fixed identity limits: it keeps RTF's own terrain, in the editor and in the world. */
		TOO_LARGE,
		/** The full-mode native column index overflowed even though the lattice fit the node budget. */
		FULL_MODE_TOO_LARGE,
		/** The solver could not certify adaptive drainage support for this neighbor. */
		ADAPTIVE_SUPPORT_UNCERTIFIED
	}

	/** Block coordinates of the snapped land anchor, or of the searched centre when no anchor was found. */
	public record SkippedCandidate(int x, int z, @Nullable String domainId, SkipReason reason, String detail) {
		public SkippedCandidate {
			Objects.requireNonNull(reason);
			Objects.requireNonNull(detail);
		}
	}
}
