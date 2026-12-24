package raccoonman.reterraforged.world.worldgen.hydrology;

import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;

/** Code-only 5b and 5e controls. Each request carries the same effective overrides into its identity and solve. */
public final class ErosionOverrides {
	public static final ErosionOverrides PRODUCTION = new ErosionOverrides(Map.of());

	private static final Set<String> SETTINGS = Set.of(
		"stepSchedule", "sediment", "alluviumMax", "coverRatio", "transportCoefficient", "depositionLength",
		"sedimentTolerance", "lakeFillDepth", "lakeDeltaLength", "lakeFillShare", "lakeKeepDepth", "lakeKeepDepthShare",
		"lakeKeepMargin", "seaDepositShare", "seaShoalDepth", "seaShoalNodes", "seaShoalSlope", "hillslopeRhoMax",
		"hillslopeCliffSlope", "hillslopeZoneMargin", "captureBudget", "capturesPerStep", "captureCandidates", "captureMinDrop",
		"captureMaxCut", "captureMaxLength", "captureVictimArea", "captureHeadArea", "captureFromStep", "stepReport", "captureReach"
	);

	private final Map<String, String> values;

	private ErosionOverrides(Map<String, String> values) {
		this.values = values;
	}

	/** Use the frozen builder's types and defaults. Production values have no entry in the canonical map. */
	public static ErosionOverrides of(Map<String, String> settings) {
		if (settings.isEmpty()) return PRODUCTION;
		var builder = ErosionParameters.builder();
		var defaults = builder.build().asMap();
		settings.forEach((name, value) -> {
			if (!SETTINGS.contains(name)) throw new IllegalArgumentException("Not a 5b or 5e setting: " + name);
			String text = value.strip();
			if (defaults.get(name) instanceof Boolean && !text.equalsIgnoreCase("true") && !text.equalsIgnoreCase("false")) {
				throw new IllegalArgumentException("Expected true or false for " + name);
			}
			builder.set(name, text);
		});
		var normalized = builder.build().asMap();
		Map<String, String> changed = new TreeMap<>();
		for (String name : settings.keySet()) {
			Object value = normalized.get(name);
			if (!value.equals(defaults.get(name))) changed.put(name, value.toString());
		}
		return changed.isEmpty() ? PRODUCTION : new ErosionOverrides(Collections.unmodifiableMap(changed));
	}

	public Map<String, String> values() {
		return this.values;
	}

	public ErosionParameters.Builder apply(ErosionParameters.Builder builder) {
		this.values.forEach(builder::set);
		return builder;
	}
}
