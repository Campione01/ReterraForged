package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.List;
import java.util.Locale;
import java.util.function.ToIntFunction;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;

/**
 * The computation's progress as text, built from one snapshot so both previews print the same numbers: the island, the stage and
 * the times, long for the hover text and short for the panel, and which of the four stage groups the stage belongs to.
 */
record FluvialProgressText(Component island, Component stage, Component stageAlone, Component overall, Component time,
	Component stagePosition, String percent, String elapsed, Component remaining, boolean countdown, int group, String compactIsland) {
	static final int GROUPS = 4;
	/**
	 * Where the gauge marks the stage groups. The preparation weighs its stages by the measured sampling speed and the worker count,
	 * and its snapshots carry no group bounds, so the marks are even quarters.
	 */
	static final double[] GROUP_MARKS = {0.25D, 0.50D, 0.75D};

	static FluvialProgressText of(FluvialProgressSnapshot progress) {
		return of(progress, progress.stage() == FluvialPreparationStage.READY);
	}

	static FluvialProgressText of(FluvialProgressSnapshot progress, boolean publishing) {
		// The service numbers islands from one. Zero means that the first has not started.
		int index = progress.islandIndex();
		int count = progress.islandCount();
		Component island = index == 0 ? Component.empty() : Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_ISLAND, index, count);
		String compactIsland = index > 0 && count > 1 ? " " + index + "/" + count : "";
		boolean serviceReady = progress.stage() == FluvialPreparationStage.READY && publishing;
		Component stageName = Component.translatable(serviceReady ? RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_PUBLISHING
			: RTFTranslationKeys.fluvialStage(progress.stage()));
		int stagePercent = percent(progress.stageProgress());
		int totalPercent = percent(progress.totalProgress());
		Component overall = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_OVERALL, totalPercent);
		Component stage = serviceReady ? overall : Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_STAGE, stageName, stagePercent, totalPercent);
		Component stageAlone = serviceReady ? stageName : Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_STAGE_ALONE, stageName, stagePercent);
		boolean estimating = progress.estimatedRemainingMillis() == FluvialProgressSnapshot.ETA_ESTIMATING;
		Component remaining = publishing ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_PUBLISHING) : estimating
			? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_ESTIMATING)
			: Component.literal(duration(Math.max(1_000L, progress.estimatedRemainingMillis())));
		String elapsed = duration(progress.elapsedMillis());
		Component time = publishing ? Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_ELAPSED).append(" ").append(elapsed)
			: Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PROGRESS_TIME, elapsed, remaining);
		int group = group(progress.stage());
		Component position = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PANEL_STAGE_POSITION, group + 1, GROUPS);
		return new FluvialProgressText(island, stage, stageAlone, overall, time, position, totalPercent + "%", elapsed, remaining,
			!estimating && !publishing, group, compactIsland);
	}

	/**
	 * The stage line, or on a preview too narrow for it the stage and the overall percentage as two lines, so that wrapping never
	 * leaves the overall part hanging under the stage or splits a stage's name from its percentage.
	 */
	List<Component> stageLines(int width, ToIntFunction<Component> textWidth) {
		return textWidth.applyAsInt(this.stage) <= width ? List.of(this.stage) : List.of(this.stageAlone, this.overall);
	}

	/** The four groups the panel lists: sampling, drainage and erosion, the river network, packing and checking. */
	static int group(FluvialPreparationStage stage) {
		return switch (stage) {
			case IDLE, ANCHOR, DOMAIN, LATTICE, SAMPLING, CENSUS, EXCLUSION -> 0;
			case CONDITIONING, EVOLUTION -> 1;
			case NETWORK, STORED_FORM, RECALCULATING -> 2;
			case SERIALIZING, VERIFYING, MANIFEST, READY -> 3;
		};
	}

	static int percent(double fraction) {
		return (int) Math.floor(fraction * 100.0D);
	}

	static String duration(long millis) {
		long seconds = Math.max(0L, millis) / 1000L;
		return seconds >= 3600L ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600L, seconds / 60L % 60L, seconds % 60L) : String.format(Locale.ROOT, "%d:%02d", seconds / 60L, seconds % 60L);
	}
}
