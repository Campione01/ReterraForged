package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;

/**
 * The computation's progress as text, built from one snapshot.
 *
 * @param stage empty once the computation itself is over
 * @param share the percentage of the whole computation
 * @param remaining the time left, or that it is still estimated; null once only the preview is waited for
 * @param island which of several islands is computed, to stand right behind the title; empty for a single one and before the first
 */
record FluvialProgressText(String stage, String share, @Nullable String remaining, String island) {
	/** It brings its own blank. */
	private static final String FULL_WIDTH_BRACKET = "\uFF08";

	/** @param finished whether the computation itself is over */
	static FluvialProgressText of(FluvialProgressSnapshot progress, boolean finished) {
		String stage = progress.stage() == FluvialPreparationStage.READY ? "" : Component.translatable(RTFTranslationKeys.fluvialStage(progress.stage())).getString();
		return new FluvialProgressText(stage, percent(progress.totalProgress()) + "%", finished ? null : remaining(progress), island(progress));
	}

	private static String remaining(FluvialProgressSnapshot progress) {
		if (progress.estimatedRemainingMillis() == FluvialProgressSnapshot.ETA_ESTIMATING) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_ESTIMATING).getString();
		}
		return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT, duration(Math.max(1_000L, progress.estimatedRemainingMillis()))).getString();
	}

	// The service numbers islands from one. Zero means that the first has not started.
	private static String island(FluvialProgressSnapshot progress) {
		if (progress.islandIndex() <= 0 || progress.islandCount() <= 1) return "";
		String count = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_ISLAND_COUNT, progress.islandIndex(), progress.islandCount()).getString();
		return count.startsWith(FULL_WIDTH_BRACKET) ? count : " " + count;
	}

	static int percent(double fraction) {
		return (int) Math.floor(fraction * 100.0D);
	}

	static String duration(long millis) {
		long seconds = Math.max(0L, millis) / 1000L;
		return seconds >= 3600L ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600L, seconds / 60L % 60L, seconds % 60L) : String.format(Locale.ROOT, "%d:%02d", seconds / 60L, seconds % 60L);
	}
}
