package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import java.math.BigDecimal;
import java.math.RoundingMode;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;

/** Localized explanations of known refusals, independent of their diagnostic text. */
public final class FluvialMessages {
	private FluvialMessages() {
	}

	/** Whether the failure is a refusal with a reason the player can act on, rather than an error. */
	public static boolean refused(@Nullable Throwable failure) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof FluvialOverlayUnavailableException) return true;
		}
		return FluvialPreparationRefusedException.find(failure) != null;
	}

	public static Component fullModeTooLarge() {
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_FULL_MODE_TOO_LARGE);
	}

	public static Component describe(@Nullable Throwable failure, String fallback) {
		for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
			if (cause instanceof FluvialOverlayUnavailableException unavailable) {
				return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_UNREADABLE, Component.translatable(RTFTranslationKeys.enumValue(unavailable.reason())));
			}
		}
		var refusal = FluvialPreparationRefusedException.find(failure);
		if (refusal == null) {
			return Component.literal(failure == null || failure.getMessage() == null ? fallback : failure.getMessage());
		}
		return switch (refusal.kind()) {
			case MODE_OFF -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_OFF);
			case FULL_MODE_TOO_LARGE -> fullModeTooLarge();
			case NO_LAND_NEAR_SPAWN -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_NO_LAND);
			case NO_COASTAL_BASIN -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_NO_BASIN);
			case LAND_EXCLUDED -> Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_EXCLUDED);
			case NOT_ENOUGH_MEMORY -> {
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
