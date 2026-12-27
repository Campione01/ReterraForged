package raccoonman.reterraforged.client.gui.screen.presetconfig;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationResult;

/** What a READY result has to say about the islands it does not hold. */
final class FluvialNotices {
	private FluvialNotices() {
	}

	/** One island has its own sentence; several are counted. */
	static Component tooLargeNotice(int islands) {
		return islands == 1 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_TOO_LARGE_ISLAND)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_TOO_LARGE_ISLANDS, islands);
	}

	/** One island has its own sentence; several are counted. */
	static Component uncertifiedNotice(int islands) {
		return islands == 1 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLAND)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_ISLANDS, islands);
	}

	/** One island has its own sentence; several are counted. */
	static Component uncertifiedKeptNotice(int islands) {
		return islands == 1 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_KEPT_ISLAND)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_UNCERTIFIED_KEPT_ISLANDS, islands);
	}

	/** The islands a READY result skipped and left to RTF's own terrain or rivers, one sentence for each reason; null when it skipped none. */
	@Nullable
	static Component skippedNotice(@Nullable FluvialResult result) {
		var uncertified = uncertifiedCounts(result);
		return skippedNotice(tooLargeIslands(result), uncertified.quickHydrology(), uncertified.keepingRtfRivers());
	}

	@Nullable
	private static Component skippedNotice(int tooLarge, int quick, int kept) {
		return joinedNotices(joinedNotices(tooLarge == 0 ? null : tooLargeNotice(tooLarge), quick == 0 ? null : uncertifiedNotice(quick)),
			kept == 0 ? null : uncertifiedKeptNotice(kept));
	}

	/**
	 * Everything a READY result has to say about the islands it left out: the ones it skipped, then the ones its time limit or its
	 * spawn-first policy deferred, then a neighbour search that stopped at its limit. Each shows whenever it applies; null when none does.
	 */
	@Nullable
	static Component summaryNotice(@Nullable FluvialResult result) {
		var uncertified = uncertifiedCounts(result);
		return summaryNotice(tooLargeIslands(result), uncertified.quickHydrology(), uncertified.keepingRtfRivers(), dispatch(result));
	}

	@Nullable
	static Component summaryNotice(int tooLarge, int quick, int kept, @Nullable FluvialPreparationDispatch dispatch) {
		Component skipped = skippedNotice(tooLarge, quick, kept);
		return joinedNotices(joinedNotices(skipped, deferredNotice(dispatch)), searchStoppedNotice(dispatch));
	}

	/**
	 * The islands a Start left out, from its creation receipt: an exploration world's spawn island is ready and its neighbours are
	 * computed in the world; a fixed set's time limit stops after some, and the rest keep RTF rivers. Null when it left none.
	 */
	@Nullable
	static Component deferredNotice(@Nullable FluvialPreparationDispatch dispatch) {
		if (dispatch == null || dispatch.deferredIslands().isEmpty()) {
			return null;
		}
		int deferred = dispatch.deferredIslands().size();
		return switch (dispatch.stopReason()) {
			case DEFERRED_TO_EXPLORATION -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DEFERRED_SPAWN_FIRST, deferred);
			case TIME_BUDGET_EXHAUSTED -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DEFERRED_TIME_BUDGET, dispatch.verifiedCount(), deferred);
			case COMPLETED -> null;
		};
	}

	/** A Start whose neighbour search stopped at a limit says so: only the islands it found are included. Null otherwise. */
	@Nullable
	static Component searchStoppedNotice(@Nullable FluvialPreparationDispatch dispatch) {
		return dispatch == null || dispatch.neighborDiscoveryComplete() ? null : Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_SEARCH_STOPPED);
	}

	/** Two notices as one strip text, joined as the language joins sentences; either may be missing. */
	@Nullable
	static Component joinedNotices(@Nullable Component first, @Nullable Component second) {
		if (first == null) return second;
		if (second == null) return first;
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_NOTICES, first, second);
	}

	/** The creation receipt of an editor Start, or null for a result without one. */
	@Nullable
	static FluvialPreparationDispatch dispatch(@Nullable FluvialResult result) {
		return result instanceof RealisticPreparation.ServiceResult service ? service.prepared().dispatch() : null;
	}

	/** Islands whose full-mode river network could not be certified: how many end up with Quick Hydrology, and how many keep RTF rivers. */
	record UncertifiedCounts(int quickHydrology, int keepingRtfRivers) {
	}

	/** From the result and the settings it was prepared with, never from the editor's current ones. */
	static UncertifiedCounts uncertifiedCounts(@Nullable FluvialResult result) {
		if (!(result instanceof RealisticPreparation.ServiceResult service)) {
			return new UncertifiedCounts(0, 0);
		}
		var identity = service.identity();
		return uncertifiedCounts(service.prepared(), identity.policy(), identity.fastMode());
	}

	/**
	 * An exploration world computes a skipped neighbour with Quick Hydrology when it reaches it. A fixed set never explores: Start has
	 * already computed a neighbour that full mode refused with Quick Hydrology, which a result not asked for Quick Hydrology shows as
	 * a member of that profile, and a skip that is left had neither, so it keeps RTF rivers.
	 */
	static UncertifiedCounts uncertifiedCounts(FluvialPreparationResult prepared, FluvialWorldPolicy policy, boolean requestedFast) {
		int skipped = (int) prepared.skippedCandidates().stream()
			.filter(skip -> skip.reason() == FluvialPreparationResult.SkipReason.ADAPTIVE_SUPPORT_UNCERTIFIED).count();
		if (policy != FluvialWorldPolicy.PRECOMPUTED_SET_ONLY) {
			return new UncertifiedCounts(skipped, 0);
		}
		int fallbacks = requestedFast ? 0 : (int) prepared.canonicalLandmasses().values().stream().filter(landmass -> landmass.profile().isFast()).count();
		return new UncertifiedCounts(fallbacks, skipped);
	}

	static int tooLargeIslands(@Nullable FluvialResult result) {
		return result instanceof RealisticPreparation.ServiceResult service ? service.prepared().tooLargeIslands().size() : 0;
	}
}
