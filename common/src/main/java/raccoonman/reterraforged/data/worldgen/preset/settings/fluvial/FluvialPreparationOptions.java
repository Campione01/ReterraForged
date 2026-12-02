package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import com.mojang.serialization.Codec;

/** Options for an editor Prepare request. */
public record FluvialPreparationOptions(int timeBudgetSeconds) {
	public static final int TIME_BUDGET_SECONDS_MIN = 0;
	public static final int TIME_BUDGET_SECONDS_MAX = Integer.MAX_VALUE;
	public static final int DEFAULT_TIME_BUDGET_SECONDS = 0;
	public static final FluvialPreparationOptions DEFAULT = new FluvialPreparationOptions(DEFAULT_TIME_BUDGET_SECONDS);

	public static final Codec<FluvialPreparationOptions> CODEC = FluvialSettingCodecs.strictMap(
		FluvialSettingCodecs.intRange(TIME_BUDGET_SECONDS_MIN, TIME_BUDGET_SECONDS_MAX)
			.optionalFieldOf("timeBudgetSeconds", DEFAULT_TIME_BUDGET_SECONDS)
			.xmap(FluvialPreparationOptions::new, FluvialPreparationOptions::timeBudgetSeconds)
	);
}
