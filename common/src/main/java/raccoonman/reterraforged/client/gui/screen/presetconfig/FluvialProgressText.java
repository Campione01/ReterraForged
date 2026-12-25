package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.Locale;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;

/** The three detail lines under the progress bar, built from one snapshot so both previews print the same numbers. */
record FluvialProgressText(Component island, Component stage, Component time) {

	static FluvialProgressText of(FluvialProgressSnapshot progress) {
		int count = Math.max(1, progress.islandCount());
		Component island = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_ISLAND, Math.min(progress.islandIndex() + 1, count), count);
		Component stage = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_STAGE,
			Component.translatable(RTFTranslationKeys.fluvialStage(progress.stage())), percent(progress.stageProgress()), percent(progress.totalProgress()));
		Component remaining = progress.estimatedRemainingMillis() == FluvialProgressSnapshot.ETA_ESTIMATING
			? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_ESTIMATING)
			: Component.literal(duration(progress.estimatedRemainingMillis()));
		Component time = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_TIME, duration(progress.elapsedMillis()), remaining);
		return new FluvialProgressText(island, stage, time);
	}

	static int percent(double fraction) {
		if (fraction <= 0.0D) return 0;
		return Math.max(1, (int) Math.floor(fraction * 100.0D));
	}

	static String duration(long millis) {
		long seconds = Math.max(0L, millis) / 1000L;
		return seconds >= 3600L ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600L, seconds / 60L % 60L, seconds % 60L) : String.format(Locale.ROOT, "%d:%02d", seconds / 60L, seconds % 60L);
	}
}
