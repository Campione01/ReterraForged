package raccoonman.reterraforged.data.worldgen.preset.settings.fluvial;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialSettingCatalog.Key;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;

/** Immutable common settings snapshot. A stored request can name options the current producer has yet to consume. */
public record EffectiveFluvialSettings(Round6Values requested, Tuple effective) {
	public static final int MAPPING_VERSION = 3;

	public EffectiveFluvialSettings {
		Objects.requireNonNull(requested, "requested");
		Objects.requireNonNull(effective, "effective");
	}

	/** Resolves the preset quality for an editor request. */
	public static EffectiveFluvialSettings resolve(FluvialErosionSettings settings) {
		Objects.requireNonNull(settings, "settings");
		return resolve(settings, settings.quality == null ? 0 : settings.quality.nodeBudget());
	}

	/** Both canonical preparation entry points consume the same Round 6 settings. */
	public static EffectiveFluvialSettings resolve(FluvialErosionSettings settings, int nodeBudget) {
		return resolve(settings, nodeBudget, FluvialSettingCatalog.ROUND6_FIELDS);
	}

	/** An integrating producer declares the fields that its actual stages consume. */
	public static EffectiveFluvialSettings resolve(FluvialErosionSettings settings, int nodeBudget, Set<Key> activeRound6Fields) {
		Objects.requireNonNull(settings, "settings");
		FluvialSettingDescriptor.validate(settings).ifPresent(error -> {
			throw new IllegalArgumentException(error);
		});
		var requested = new Round6Values(settings.landscapeAge, settings.sedimentTicks, settings.meanderTicks,
			settings.historyTicks, settings.densityTicks);
		RunoffProfile runoffProfile = switch (settings.runoffProfile) {
			case LEGACY -> RunoffProfile.LEGACY;
			case CLIMATE_REDISTRIBUTED_V1 -> RunoffProfile.CLIMATE_REDISTRIBUTED_V1;
		};
		return new EffectiveFluvialSettings(requested, new Tuple(nodeBudget, settings.erosionStrength,
			settings.valleyWidth, settings.lakeAmount, settings.evolutionSeed, requested, activeRound6Fields, runoffProfile));
	}

	/** For the layout selected by this flight, including a saved entry's exact budget. */
	public EffectiveFluvialSettings withNodeBudget(int nodeBudget) {
		Tuple current = this.effective;
		if (nodeBudget == current.nodeBudget()) {
			return this;
		}
		return new EffectiveFluvialSettings(this.requested, new Tuple(nodeBudget, current.erosionStrength(),
			current.valleyWidth(), current.lakeAmount(), current.evolutionSeed(), current.round6(), current.activeRound6Fields(),
			current.runoffProfile()));
	}

	public FluvialSettingCatalog.FieldStatus status(Key key) {
		return FluvialSettingCatalog.status(key, this.effective.activeRound6Fields());
	}

	/** Comparison of shaping and sampled-input settings. Coverage and policy are manifest dependencies. */
	public boolean sameEffectiveTuple(EffectiveFluvialSettings other) {
		return other != null && this.effective.equals(other.effective);
	}

	/** The M1 binding supplies its own wire encoding and per-entry quality/budget. */
	public WorldShaping worldShaping() {
		return new WorldShaping(MAPPING_VERSION, this.effective.erosionStrength(), this.effective.valleyWidth(),
			this.effective.lakeAmount(), this.effective.evolutionSeed(), this.effective.round6(), this.effective.activeRound6Fields(),
			this.effective.runoffProfile());
	}

	public record WorldShaping(int mappingVersion, double erosionStrength, double valleyWidth, double lakeAmount,
		int evolutionSeed, Round6Values round6, Set<Key> activeRound6Fields, RunoffProfile runoffProfile) {
		public WorldShaping(int mappingVersion, double erosionStrength, double valleyWidth, double lakeAmount,
			int evolutionSeed, Round6Values round6, Set<Key> activeRound6Fields) {
			this(mappingVersion, erosionStrength, valleyWidth, lakeAmount, evolutionSeed, round6, activeRound6Fields, RunoffProfile.LEGACY);
		}

		public WorldShaping {
			Objects.requireNonNull(runoffProfile, "runoffProfile");
			if (mappingVersion != MAPPING_VERSION) {
				throw new IllegalArgumentException("Unsupported common shaping mapping version");
			}
			activeRound6Fields = Set.copyOf(activeRound6Fields);
		}

		/** M1's r28-mapping3-v4 shaping hash input. Producer versions and budgets are bound by M1 separately. */
		public byte[] canonicalPreimage() {
			byte[] profile = this.runoffProfile == RunoffProfile.LEGACY ? null
				: this.runoffProfile.getSerializedName().getBytes(StandardCharsets.UTF_8);
			int extensionBytes = profile == null ? 0 : Integer.BYTES + profile.length;
			var bytes = ByteBuffer.allocate(7 * Integer.BYTES + 3 * Double.BYTES + extensionBytes).order(ByteOrder.BIG_ENDIAN)
				.putInt(this.mappingVersion)
				.putInt(this.round6.landscapeAge()).putInt(this.round6.sedimentTicks()).putInt(this.round6.meanderTicks())
				.putInt(this.round6.historyTicks()).putInt(this.round6.densityTicks())
				.putDouble(this.erosionStrength).putDouble(this.valleyWidth).putDouble(this.lakeAmount)
				.putInt(this.evolutionSeed);
			if (profile != null) bytes.putInt(profile.length).put(profile);
			return bytes.array();
		}
	}

	public record Tuple(int nodeBudget, double erosionStrength, double valleyWidth, double lakeAmount, int evolutionSeed,
		Round6Values round6, Set<Key> activeRound6Fields, RunoffProfile runoffProfile) {
		public Tuple(int nodeBudget, double erosionStrength, double valleyWidth, double lakeAmount,
			int evolutionSeed, Round6Values round6, Set<Key> activeRound6Fields) {
			this(nodeBudget, erosionStrength, valleyWidth, lakeAmount, evolutionSeed, round6, activeRound6Fields, RunoffProfile.LEGACY);
		}

		public Tuple {
			Objects.requireNonNull(runoffProfile, "runoffProfile");
			activeRound6Fields = Set.copyOf(activeRound6Fields);
			if (nodeBudget <= 0 || !FluvialSettingCatalog.ROUND6_FIELDS.containsAll(activeRound6Fields)) {
				throw new IllegalArgumentException("Invalid effective fluvial budget or active field");
			}
			round6 = round6.applied(activeRound6Fields);
		}

		/** Diagnostic budgets can differ from all named qualities. */
		public Optional<FluvialQuality> namedQuality() {
			for (FluvialQuality quality : FluvialQuality.values()) {
				if (quality.nodeBudget() == this.nodeBudget) {
					return Optional.of(quality);
				}
			}
			return Optional.empty();
		}
	}

	public record Round6Values(int landscapeAge, int sedimentTicks, int meanderTicks, int historyTicks, int densityTicks) {
		public Round6Values {
			if (landscapeAge < FluvialErosionSettings.LANDSCAPE_AGE_MIN || landscapeAge > FluvialErosionSettings.LANDSCAPE_AGE_MAX
				|| landscapeAge % FluvialErosionSettings.LANDSCAPE_AGE_STEP != 0
				|| !inRange(sedimentTicks, FluvialErosionSettings.SEDIMENT_TICKS_MIN, FluvialErosionSettings.SEDIMENT_TICKS_MAX)
				|| !inRange(meanderTicks, FluvialErosionSettings.MEANDER_TICKS_MIN, FluvialErosionSettings.MEANDER_TICKS_MAX)
				|| !inRange(historyTicks, FluvialErosionSettings.HISTORY_TICKS_MIN, FluvialErosionSettings.HISTORY_TICKS_MAX)
				|| !inRange(densityTicks, FluvialErosionSettings.DENSITY_TICKS_MIN, FluvialErosionSettings.DENSITY_TICKS_MAX)) {
				throw new IllegalArgumentException("Round 6 fluvial settings are out of range");
			}
		}

		private static boolean inRange(int value, int min, int max) {
			return value >= min && value <= max;
		}

		private Round6Values applied(Set<Key> active) {
			return new Round6Values(
				active.contains(Key.LANDSCAPE_AGE) ? this.landscapeAge : FluvialErosionSettings.DEFAULT_LANDSCAPE_AGE,
				active.contains(Key.SEDIMENT) ? this.sedimentTicks : FluvialErosionSettings.DEFAULT_SEDIMENT_TICKS,
				active.contains(Key.MEANDER_ACTIVITY) ? this.meanderTicks : FluvialErosionSettings.DEFAULT_MEANDER_TICKS,
				active.contains(Key.HISTORY) ? this.historyTicks : FluvialErosionSettings.DEFAULT_HISTORY_TICKS,
				active.contains(Key.DENSITY) ? this.densityTicks : FluvialErosionSettings.DEFAULT_DENSITY_TICKS);
		}

		public int value(Key key) {
			return switch (key) {
				case LANDSCAPE_AGE -> this.landscapeAge;
				case SEDIMENT -> this.sedimentTicks;
				case MEANDER_ACTIVITY -> this.meanderTicks;
				case HISTORY -> this.historyTicks;
				case DENSITY -> this.densityTicks;
				default -> throw new IllegalArgumentException("Not a Round 6 shaping field");
			};
		}

		public double sediment() { return this.sedimentTicks / 100.0; }
		public double meander() { return this.meanderTicks / 100.0; }
		public double history() { return this.historyTicks / 100.0; }
		public double density() { return this.densityTicks / 100.0; }
		public double channelAreaThreshold() { return 400_000.0 / this.density(); }
		public int terraceAbandonmentEpochs() { return Math.max(5, Math.ceilDiv(500, this.historyTicks)); }
		public int b85ReturnEpochs() { return this.landscapeAge * 2 / 3; }
	}
}
