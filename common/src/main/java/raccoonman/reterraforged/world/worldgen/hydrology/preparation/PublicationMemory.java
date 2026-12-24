package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.function.BooleanSupplier;

/** Coordinator-only scratch for one synchronous exact publication attempt. */
@FunctionalInterface
interface PublicationMemory {
	/** Reserve an increment before allocating it. A denial leaves all earlier grants in force. */
	boolean reserve(long additionalBytes);

	default boolean reserve(long additionalBytes, boolean required) {
		return reserve(additionalBytes);
	}

	default void frozenForm(raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm form) {}

	default void discardAttempt() {}

	default void q4Bytes(long bytes) {}

	default void erosion(raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters parameters, int apron) {}

	/** Room left in a protected editor lease, or ordinary per-allocation admission. */
	default long surveyLimit() { return Long.MAX_VALUE; }

	/**
	 * Whether {@link #surveyLimit()} only repeats the room at the start of a solve beside a running game. Optional grants beyond it
	 * then pass the ordinary admission of that moment. False where a lease guarantees the limit.
	 */
	default boolean surveyLimitFromStart() { return false; }

	/** Enter with just the held material. Exit without page grants before the next checkpoint. */
	default void handoff(long material, BooleanSupplier cancelled) {
		if (material == 0) release();
		else retainedPages(material);
	}

	default AdmissionCollector.Reading measure(long bytes) {
		return AdmissionCollector.shared().measure(AdmissionCollector::freeHeap, bytes, false);
	}

	/** The production lease retains the exact fixed or live shortage from the failed grant. */
	default RuntimeException refusal(long bytes) {
		return new IllegalStateException("Publication workspace denied: " + bytes);
	}

	/** Absolute primitive payload of held pages and the overlapping material arrays. */
	default void retainedPages(long bytes) {}

	/** Release all increments after workers have drained and their scratch and replay data are no longer needed. */
	default void release() {}
}
