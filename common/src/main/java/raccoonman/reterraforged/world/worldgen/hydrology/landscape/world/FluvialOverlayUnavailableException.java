package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import java.io.Serializable;
import java.util.Objects;

import org.jetbrains.annotations.Nullable;

/** A {@link FluvialOverlaySource} cannot deliver the landscape of a level; the reason says why. */
public class FluvialOverlayUnavailableException extends Exception {
	private static final long serialVersionUID = 1L;

	public enum Reason {
		/** No loader for REALISTIC landscapes is installed in this process. */
		NOT_INSTALLED,
		/** The world has no precomputed landscape for this level. */
		MISSING,
		/** The stored landscape cannot be read or fails its integrity checks. */
		CORRUPT,
		/** The stored landscape belongs to another world, seed or preset. */
		BOUND_ELSEWHERE,
		/** The stored landscape, or a part of it, has a version this build cannot read. */
		UNSUPPORTED_VERSION,
		/** This session's free heap cannot admit a read of the landscape, also after the shared collection; nothing is damaged. */
		NOT_ENOUGH_MEMORY
	}

	/** How a version in a validated binding header compares with this build. */
	public enum VersionDirection { NEWER, OLDER }

	/** Which part of a landscape's binding differs from the current world. */
	public sealed interface BindingMismatch extends Serializable {
		record Seed(long preparedSeed, long worldSeed) implements BindingMismatch {
		}

		enum Field implements BindingMismatch {
			DIMENSION,
			PRESET,
			SETTINGS
		}
	}

	/** A file in the store that says something about the landscape and holds none of its land, but keeps it closed by its damage. */
	public record DamagedMark(String fileName, Damage damage) implements Serializable {
		public enum Damage {
			UNREADABLE,
			WRONG_LENGTH,
			INVALID_CONTENT
		}

		public DamagedMark {
			Objects.requireNonNull(fileName);
			Objects.requireNonNull(damage);
		}
	}

	private final Reason reason;
	private final @Nullable BindingMismatch bindingMismatch;
	private final @Nullable VersionDirection versionDirection;
	private final @Nullable DamagedMark damagedMark;

	public FluvialOverlayUnavailableException(Reason reason, String detail) {
		this(reason, detail, null, null);
	}

	public FluvialOverlayUnavailableException(Reason reason, String detail, Throwable cause) {
		super(reason + ": " + detail, cause);
		this.reason = reason;
		this.bindingMismatch = reason == Reason.BOUND_ELSEWHERE && cause instanceof FluvialOverlayUnavailableException unavailable
			? unavailable.bindingMismatch() : null;
		this.versionDirection = reason == Reason.UNSUPPORTED_VERSION && cause instanceof FluvialOverlayUnavailableException unavailable
			? unavailable.versionDirection() : null;
		this.damagedMark = reason == Reason.CORRUPT && cause instanceof FluvialOverlayUnavailableException unavailable
			? unavailable.damagedMark() : null;
	}

	private FluvialOverlayUnavailableException(Reason reason, String detail, @Nullable BindingMismatch bindingMismatch,
		@Nullable VersionDirection versionDirection) {
		super(reason + ": " + detail);
		this.reason = reason;
		this.bindingMismatch = bindingMismatch;
		this.versionDirection = versionDirection;
		this.damagedMark = null;
	}

	private FluvialOverlayUnavailableException(String detail, DamagedMark mark, Throwable cause) {
		super(Reason.CORRUPT + ": " + detail, cause);
		this.reason = Reason.CORRUPT;
		this.bindingMismatch = null;
		this.versionDirection = null;
		this.damagedMark = mark;
	}

	public static FluvialOverlayUnavailableException boundElsewhere(String detail, BindingMismatch bindingMismatch) {
		return new FluvialOverlayUnavailableException(Reason.BOUND_ELSEWHERE, detail, Objects.requireNonNull(bindingMismatch), null);
	}

	public static FluvialOverlayUnavailableException unsupportedVersion(String detail, VersionDirection direction) {
		return new FluvialOverlayUnavailableException(Reason.UNSUPPORTED_VERSION, detail, null, Objects.requireNonNull(direction));
	}

	/** Reason {@link Reason#CORRUPT}, where nothing but this mark is damaged. */
	public static FluvialOverlayUnavailableException damagedMark(String detail, DamagedMark mark, Throwable cause) {
		return new FluvialOverlayUnavailableException(detail, Objects.requireNonNull(mark), cause);
	}

	public Reason reason() {
		return this.reason;
	}

	public @Nullable BindingMismatch bindingMismatch() {
		return this.bindingMismatch;
	}

	public @Nullable VersionDirection versionDirection() {
		return this.versionDirection;
	}

	/** The mark to blame, or null when it is something else that is wrong. */
	public @Nullable DamagedMark damagedMark() {
		return this.damagedMark;
	}
}
