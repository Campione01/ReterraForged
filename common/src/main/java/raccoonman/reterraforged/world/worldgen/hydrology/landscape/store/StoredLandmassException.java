package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.UnsupportedArtifactVersionException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;

/**
 * One landmass of a world cannot be delivered; the world and its other landmasses are unaffected. (What fails a whole world is a
 * FluvialOverlayUnavailableException.) The landmass keeps this answer: it is never recomputed over files that are already there,
 * because a recomputation by another build could differ from the terrain generated from them. Older storage formats may be
 * retired by decision 19. Earlier FAST computation profiles are refused without discarding their entry.
 */
public final class StoredLandmassException extends Exception {
	private static final long serialVersionUID = 1L;

	public enum Reason {
		/** A file of the landmass is missing, damaged or contradicts another. */
		CORRUPT,
		/** The files belong to another world, seed, preset or settings. */
		BOUND_ELSEWHERE,
		/** The entry, the stored form or a container has a version this build does not read. */
		UNSUPPORTED_VERSION,
		/** The store already holds this landmass in another form than the one offered or asked for. */
		CONFLICT
	}

	/** The file the failure was found in. */
	public enum Part { ENTRY, RASTER, VECTORS, RILLS }

	private final String domainId;
	private final Reason reason;
	private final Part part;
	private final @Nullable VersionDirection versionDirection;

	public StoredLandmassException(String domainId, Reason reason, Part part, String detail, @Nullable Throwable cause) {
		this(domainId, reason, part, detail, null, cause);
	}

	public StoredLandmassException(String domainId, Reason reason, Part part, String detail, @Nullable VersionDirection versionDirection,
		@Nullable Throwable cause) {
		super(reason + " (" + part + " of landmass " + domainId + "): " + detail, cause);
		this.domainId = domainId;
		this.reason = reason;
		this.part = part;
		this.versionDirection = versionDirection;
	}

	static StoredLandmassException unsupportedProfile(String domainId, Part part, UnsupportedArtifactVersionException version) {
		var direction = version.foundVersion() > version.supportedVersion() ? VersionDirection.NEWER : VersionDirection.OLDER;
		return new StoredLandmassException(domainId, Reason.UNSUPPORTED_VERSION, part, version.getMessage(), direction, version);
	}

	public String domainId() {
		return this.domainId;
	}

	public Reason reason() {
		return this.reason;
	}

	public Part part() {
		return this.part;
	}

	/** Set for UNSUPPORTED_VERSION when the file's version could be compared with this build's. */
	public @Nullable VersionDirection versionDirection() {
		return this.versionDirection;
	}

	/** What a player or a log needs, without the reason prefix. */
	public String detail() {
		String message = this.getMessage();
		return message.substring(message.indexOf("): ") + 3);
	}
}
