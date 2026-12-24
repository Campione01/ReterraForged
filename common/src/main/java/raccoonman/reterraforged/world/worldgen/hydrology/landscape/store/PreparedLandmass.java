package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import java.util.Objects;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyDomainDescriptor;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * A landmass as its computation hands it to the store: the adapter between the preparation's result (its canonical id, the lattice
 * it used, the solved stored form with its vectors in memory) and {@link LandmassStore#commit}. The stage that computes landmasses
 * while the game runs maps its own value onto this one; the store depends on nothing else of it.
 * <p>
 * The lattice is the stored form's header; the box of owned blocks is not passed in but taken from the stored form's flags as they
 * read back from the disk, so an entry never says more than its files do.
 *
 * @param details what the files of a stored form do not say about the landmass
 * @param stored the solved stored form, of the stored-form version this build writes
 * @param storedFormHash the solver's content hash of {@code stored}; the read-back of the written files is compared with it
 * @param inputContentHash the hash of the sampled input the solve started from, kept in the raster header as provenance
 * @param rills the explicitly authored plan, including an empty plan for a landmass with no accepted courses
 * @param profile the computation profile of the solved stored form
 */
public record PreparedLandmass(Details details, StoredForm stored, ArtifactFingerprint storedFormHash, ArtifactFingerprint inputContentHash,
	@Nullable RillPlan rills, ComputationProfile profile) {
	public PreparedLandmass(Details details, StoredForm stored, ArtifactFingerprint storedFormHash, ArtifactFingerprint inputContentHash) {
		this(details, stored, storedFormHash, inputContentHash, null, ComputationProfile.STANDARD);
	}

	public PreparedLandmass(Details details, StoredForm stored, ArtifactFingerprint storedFormHash, ArtifactFingerprint inputContentHash,
		@Nullable RillPlan rills) {
		this(details, stored, storedFormHash, inputContentHash, rills, ComputationProfile.STANDARD);
	}

	public PreparedLandmass(Details details, StoredForm stored, ArtifactFingerprint storedFormHash, ArtifactFingerprint inputContentHash,
		ComputationProfile profile) {
		this(details, stored, storedFormHash, inputContentHash, null, profile);
	}

	public PreparedLandmass {
		Objects.requireNonNull(details);
		Objects.requireNonNull(stored);
		Objects.requireNonNull(storedFormHash);
		Objects.requireNonNull(inputContentHash);
		if (profile == null || !profile.supported()) throw new IllegalArgumentException("Unsupported computation profile");
	}

	/**
	 * What only the producer of a landmass knows, and what {@link LandmassStore#adopt} therefore needs again when it finds the files
	 * of a landmass without their entry: none of it is in a raster header.
	 *
	 * @param domainId the canonical id of the landmass: 32 lower-case hex digits, the same from every cell of it
	 * @param nodeBudget the node budget the lattice was planned with
	 * @param enclosed whether the lattice encloses the whole landmass
	 * @param riverContinents the RTF continents of its land (RealisticFluvialOverlay.continentKey), strictly ascending
	 * @param coarseLand its coarse land, from which a later session finds the landmass of a block without resolving again
	 */
	public record Details(String domainId, int nodeBudget, boolean enclosed, long[] riverContinents, CoarseLand coarseLand,
		@Nullable HydrologyDomainDescriptor descriptor) {
		public Details(String domainId, int nodeBudget, boolean enclosed, long[] riverContinents, CoarseLand coarseLand) {
			this(domainId, nodeBudget, enclosed, riverContinents, coarseLand, null);
		}

		public Details {
			if (!LandmassEntry.isDomainId(domainId) || nodeBudget < 1 || riverContinents == null || coarseLand == null) {
				throw new IllegalArgumentException("Landmass details are incomplete");
			}
			LandmassEntry.requireDescriptor(domainId, coarseLand, descriptor);
			riverContinents = riverContinents.clone();
		}

		@Override
		public long[] riverContinents() {
			return this.riverContinents.clone();
		}
	}

	/**
	 * A landmass that cannot be computed. Only a refusal of the world (the same on every machine and in every session) is stored,
	 * as an entry that leaves the landmass to RTF's own rivers for good; a refusal of the machine or the session (not enough heap,
	 * the terrain-type table) is never stored, and {@link LandmassStore#commitRefusal} rejects it.
	 *
	 * @param kind the refusal's name, upper case with digits and underscores, such as NO_COASTAL_BASIN
	 * @param machine whether the refusal depends on the machine or the session rather than on the world
	 * @param detail one line for the log and the diagnostics
	 */
	public record Refusal(String kind, boolean machine, String detail) {
		public Refusal {
			Objects.requireNonNull(kind);
			detail = detail == null ? "" : detail.length() > LandmassEntry.MAXIMUM_REFUSAL_DETAIL_LENGTH
				? detail.substring(0, LandmassEntry.MAXIMUM_REFUSAL_DETAIL_LENGTH) : detail;
		}
	}
}
