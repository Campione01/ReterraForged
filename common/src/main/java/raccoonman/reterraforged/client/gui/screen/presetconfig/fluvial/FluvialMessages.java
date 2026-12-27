package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.EditorMemory;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;

/** Localized explanations of known refusals, independent of their diagnostic text. */
public final class FluvialMessages {
	private FluvialMessages() {
	}

	/** Preserve structured explanations even when a wrapper or its cause ran out of memory. */
	private static @Nullable Throwable reason(@Nullable Throwable failure) {
		FluvialPreparationRefusedException refusal = null;
		OutOfMemoryError memory = null;
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof FluvialOverlayUnavailableException) return cause;
			if (cause instanceof FluvialPreparationRefusedException typed && refusal == null) refusal = typed;
			if (cause instanceof OutOfMemoryError error) memory = error;
		}
		if (refusal != null) return refusal;
		return memory != null ? memory : failure;
	}

	public static boolean refused(@Nullable Throwable failure) {
		Throwable reason = reason(failure);
		return reason instanceof FluvialOverlayUnavailableException || reason instanceof FluvialPreparationRefusedException
			|| untypedMemory(reason);
	}

	public static boolean memoryFailure(@Nullable Throwable failure) {
		return untypedMemory(reason(failure));
	}

	static boolean previewMemory(Throwable failure) {
		Throwable reason = reason(failure);
		if (reason instanceof FluvialOverlayUnavailableException overlay) {
			return overlay.reason() == FluvialOverlayUnavailableException.Reason.NOT_ENOUGH_MEMORY;
		}
		if (reason instanceof FluvialPreparationRefusedException refusal) {
			return refusal.kind() == FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY;
		}
		return untypedMemory(reason);
	}

	/** Whether this notice of a finished result says that its preview could not be drawn, not only that it is slow. */
	public static boolean previewBroken(@Nullable Throwable notice) {
		return notice != null && !(notice instanceof FluvialPreviewCoordinator.PreviewTimeout);
	}

	public static Component previewNotice(Throwable notice) {
		return notice instanceof FluvialPreviewCoordinator.PreviewTimeout
			? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PREVIEW_PENDING) : describe(notice, "");
	}

	private static boolean untypedMemory(@Nullable Throwable reason) {
		return reason instanceof OutOfMemoryError || reason != null && !(reason instanceof FluvialOverlayUnavailableException)
			&& !(reason instanceof FluvialPreparationRefusedException) && LandmassStore.isMemoryFailure(reason);
	}

	/** Failures whose short line needs an explanation on hover: out of memory, or a verified result whose preview could not be drawn. */
	public static boolean hasDetail(@Nullable Throwable failure) {
		return memoryFailure(failure) || reason(failure) instanceof FluvialPreviewCoordinator.PreviewFailure preview && preview.verified;
	}

	public static Component fullModeTooLarge() {
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_FULL_MODE_TOO_LARGE);
	}

	public static Component describe(@Nullable Throwable failure, String fallback) {
		return describe(failure, fallback, false);
	}

	public static Component detail(Throwable failure) {
		return describe(failure, "", true);
	}

	private static Component describe(@Nullable Throwable failure, String fallback, boolean detail) {
		Throwable reason = reason(failure);
		if (reason instanceof FluvialOverlayUnavailableException unavailable) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_UNREADABLE, Component.translatable(RTFTranslationKeys.enumValue(unavailable.reason())));
		}
		if (untypedMemory(reason)) return memoryFailureText(reason, detail);
		if (reason instanceof FluvialPreviewCoordinator.PreviewTimeout) return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PREVIEW_TIMEOUT);
		if (reason instanceof FluvialPreviewCoordinator.PreviewFailure preview) {
			return Component.translatable(detail && preview.verified
				? RTFTranslationKeys.GUI_FLUVIAL_PREVIEW_FAILED_DETAIL : RTFTranslationKeys.GUI_FLUVIAL_PREVIEW_FAILED);
		}
		if (!(reason instanceof FluvialPreparationRefusedException refusal)) {
			return Component.literal(failure == null || failure.getMessage() == null ? fallback : failure.getMessage());
		}
		return switch (refusal.kind()) {
			case MODE_OFF -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OFF);
			case FULL_MODE_TOO_LARGE -> fullModeTooLarge();
			case NO_LAND_NEAR_SPAWN -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_NO_LAND);
			case NO_COASTAL_BASIN -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_NO_BASIN);
			case LAND_EXCLUDED -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EXCLUDED);
			case NOT_ENOUGH_MEMORY -> {
				if (refusal.editorMemory() != null) yield editorMemory(refusal.editorMemory(), false);
				if (refusal.forecast() != null) yield memoryForecast(refusal.forecast());
				yield refusal.memory() == null ? diagnostic(refusal, fallback) : memory(refusal.memory());
			}
			case UNSUPPORTED_TERRAIN_TYPES -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_TERRAIN_TYPES);
			case TOO_MANY_RIVER_MAPS -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_RIVER_MAPS);
			case OCEAN_GUARD_BAND_UNPROVED -> {
				var guard = refusal.guardBand();
				yield guard == null ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OCEAN_GUARD_NO_COORDINATES)
					: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OCEAN_GUARD, guard.x(), guard.z());
			}
			case ADAPTIVE_SUPPORT_UNCERTIFIED -> {
				var canonical = refusal.canonicalRefusal();
				yield Component.translatable(canonical != null && !canonical.reproducible()
					? RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_TEMPORARY_FILE_IO
					: RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ADAPTIVE_SUPPORT_UNCERTIFIED);
			}
			case ISLAND_NOT_ENCLOSED -> {
				var border = refusal.border();
				yield border == null ? diagnostic(refusal, fallback)
					: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_ISLAND_NOT_ENCLOSED, border.x(), border.z());
			}
			case SPAWN_NOT_ON_LAND -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_SPAWN_NOT_ON_LAND);
			case SPAWN_NOT_ON_ISLAND -> {
				var island = refusal.spawnIsland();
				yield island == null ? diagnostic(refusal, fallback)
					: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_SPAWN_NOT_ON_ISLAND, island.anchorX(), island.anchorZ());
			}
		};
	}

	private static Component memoryFailureText(Throwable error, boolean detail) {
		if (!(error instanceof OutOfMemoryError)) {
			return Component.translatable(detail ? RTFTranslationKeys.GUI_FLUVIAL_MEMORY_HEAP_DETAIL : RTFTranslationKeys.GUI_FLUVIAL_MEMORY_HEAP);
		}
		String message = error.getMessage() == null ? "" : error.getMessage().toLowerCase(Locale.ROOT);
		if (message.contains("direct buffer memory") || message.contains("direct memory")) {
			return Component.translatable(detail ? RTFTranslationKeys.GUI_FLUVIAL_MEMORY_DIRECT_DETAIL : RTFTranslationKeys.GUI_FLUVIAL_MEMORY_DIRECT);
		}
		if (message.contains("native thread")) {
			return Component.translatable(detail ? RTFTranslationKeys.GUI_FLUVIAL_MEMORY_THREAD_DETAIL : RTFTranslationKeys.GUI_FLUVIAL_MEMORY_THREAD);
		}
		if (message.contains("java heap space") || message.contains("gc overhead limit exceeded")) {
			return Component.translatable(detail ? RTFTranslationKeys.GUI_FLUVIAL_MEMORY_HEAP_DETAIL : RTFTranslationKeys.GUI_FLUVIAL_MEMORY_HEAP);
		}
		return Component.translatable(detail ? RTFTranslationKeys.GUI_FLUVIAL_MEMORY_OTHER_DETAIL : RTFTranslationKeys.GUI_FLUVIAL_MEMORY_OTHER);
	}

	/** What the estimate row can show for this advice, longest first: a memory shortage also has a short wording. */
	public static List<Component> estimateRow(FluvialPreparationRefusedException advice) {
		var report = advice.kind() == FluvialPreparationRefusedException.Kind.NOT_ENOUGH_MEMORY ? advice.editorMemory() : null;
		return report == null ? List.of(describe(advice, "")) : List.of(editorMemory(report, false), editorMemory(report, true));
	}

	/**
	 * One editor admission in the player's terms. The estimate row and a refused Start carry the same admission, so they show the
	 * same numbers; the advice names only changes that fit, the cheapest first.
	 */
	public static Component editorMemory(EditorMemory report, boolean brief) {
		return Component.translatable(brief ? RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_SHORT : RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY,
			allocatedGB(report.selected().displayedHeapMiB()), allocatedGB(report.heap().maxHeapBytes() >> 20), advice(report));
	}

	private static Component advice(EditorMemory report) {
		var selected = report.selected();
		List<Component> changes = new ArrayList<>();
		// Only turning Quick Hydrology on saves memory at the same quality; turning it off never needs less.
		for (var option : report.alternatives()) {
			if (option.quality() == selected.quality() && option.quick() && !selected.quick() && option.fits()) {
				changes.add(change(selected, option));
				break;
			}
		}
		var lower = highestLower(report, selected.quick());
		if (lower != null) changes.add(change(selected, lower));
		if (changes.isEmpty()) {
			// Switching the mode and lowering the quality is two changes: offered only when nothing simpler fits.
			var both = highestLower(report, !selected.quick());
			if (both != null) changes.add(change(selected, both));
		}
		if (changes.size() == 2) return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_FIT_TWO, changes.get(0), changes.get(1));
		if (changes.size() == 1) return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_FIT_ONE, changes.getFirst());
		long smallest = -1;
		for (var option : options(report)) {
			long mib = option.displayedHeapMiB();
			if (mib >= 0 && (smallest < 0 || mib < smallest)) smallest = mib;
		}
		return smallest < 0 ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_MORE)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_AT_LEAST, allocatedGB(smallest));
	}

	// The highest quality below the selected one that fits in this mode; a lower one in the same mode would only cost more detail.
	@Nullable
	private static EditorMemory.Option highestLower(EditorMemory report, boolean quick) {
		EditorMemory.Option best = null;
		for (var option : report.alternatives()) {
			if (option.quick() == quick && option.quality().ordinal() < report.selected().quality().ordinal() && option.fits()
				&& (best == null || option.quality().ordinal() > best.quality().ordinal())) {
				best = option;
			}
		}
		return best;
	}

	private static List<EditorMemory.Option> options(EditorMemory report) {
		List<EditorMemory.Option> all = new ArrayList<>(report.alternatives());
		all.add(report.selected());
		return all;
	}

	private static Component change(EditorMemory.Option selected, EditorMemory.Option option) {
		if (option.quality() == selected.quality()) return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_QUICK);
		if (option.quick() == selected.quick()) return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_QUALITY, quality(option.quality()));
		return Component.translatable(option.quick() ? RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_QUICK_QUALITY
			: RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EDITOR_MEMORY_FULL_QUALITY, quality(option.quality()));
	}

	private static Component diagnostic(FluvialPreparationRefusedException refusal, String fallback) {
		return Component.literal(refusal.getMessage() == null ? fallback : refusal.getMessage());
	}

	// Both the estimate row and Start compare total game allocations. Admission still reports free memory in MiB.
	private static Component memoryForecast(FluvialPreparationRefusedException.Forecast forecast) {
		String key = forecast.lowerBound() ? "reterraforged.gui.fluvial.refusal.memoryForecastLowerBound"
			: "reterraforged.gui.fluvial.refusal.memoryForecast";
		return Component.translatable(key, allocatedGB(forecast.requiredMiB()), allocatedGB(forecast.maximumMiB()));
	}

	// The target is already rounded up to half a GB. Never round the current allocation up to meet it.
	private static String allocatedGB(long mib) {
		return BigDecimal.valueOf(mib).divide(BigDecimal.valueOf(1024), 2, RoundingMode.DOWN).stripTrailingZeros().toPlainString();
	}

	private static Component memory(FluvialPreparationRefusedException.Memory detail) {
		if (detail.recommendedQuality() != null) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_MEMORY_LOWER, quality(detail.requestedQuality()),
				detail.requiredMiB(), detail.availableMiB(), quality(detail.recommendedQuality()));
		}
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_MEMORY, quality(detail.requestedQuality()),
			detail.requiredMiB(), detail.availableMiB());
	}

	private static Component quality(FluvialQuality quality) {
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_QUALITY_PREFIX + quality.name());
	}
}
