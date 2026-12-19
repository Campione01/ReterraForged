package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Objects;

import org.apache.logging.log4j.LogManager;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialPreparationOptions;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialWorldPolicy;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.CanonicalSettingsFingerprint;
import raccoonman.reterraforged.world.worldgen.noise.module.Noise;

/** Snapshot of the preset and full seed. The supplied noise lookup belongs to that snapshot. */
public final class FluvialPreparationRequest {
	private final Preset preset;
	private final HolderGetter<Noise> noises;
	private final long worldSeed;
	private final NativeStrata.Input strata;
	private final BlockPos spawnSearchCenter;
	private final ArtifactFingerprint inputFingerprint;
	private final ArtifactFingerprint settingsFingerprint;
	private final ErosionForcing forcing;
	private final ErosionOverrides overrides;
	private final EffectiveFluvialSettings effectiveSettings;
	private final FluvialPreparationOptions options;
	private final boolean spawnFirst;
	private final boolean authorRills;
	enum Origin {
		EDITOR(10), OTHER(5);

		private final int divisor;

		Origin(int divisor) { this.divisor = divisor; }

		long headroom(long maxHeap) { return Math.ceilDiv(maxHeap, this.divisor); }

		// Invert maxHeap - ceil(maxHeap / divisor) without rounding down.
		long heapFor(long occupied) { return occupied + Math.ceilDiv(occupied, this.divisor - 1); }
	}
	private final Origin origin;

	/** Core-only preparation with the editor's spawn-first dispatch policy. */
	public FluvialPreparationRequest(Preset preset, HolderGetter<Noise> noises, long worldSeed) {
		this(preset, noises, worldSeed, null, false, ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION,
			FluvialPreparationOptions.DEFAULT, true, Origin.OTHER);
	}

	/** Editor Start authors rills when the frozen preset enables them. */
	public static FluvialPreparationRequest forEditor(Preset preset, HolderGetter<Noise> noises, long worldSeed) {
		return forEditor(preset, noises, worldSeed, FluvialPreparationOptions.DEFAULT);
	}

	public static FluvialPreparationRequest forEditor(Preset preset, HolderGetter<Noise> noises, long worldSeed,
		FluvialPreparationOptions options) {
		return new FluvialPreparationRequest(preset, noises, worldSeed, null, false, ErosionForcing.PRODUCTION,
			ErosionOverrides.PRODUCTION, options, true, Origin.EDITOR);
	}

	/** Eager preparation. Pass no centre to use the snapshot's spawn type and its search centre. */
	public FluvialPreparationRequest(Preset preset, HolderGetter<Noise> noises, long worldSeed, BlockPos spawnSearchCenter) {
		this(preset, noises, worldSeed, spawnSearchCenter, FluvialPreparationOptions.DEFAULT);
	}

	/** Eager preparation with a budget for dispatching additional neighbors. */
	public FluvialPreparationRequest(Preset preset, HolderGetter<Noise> noises, long worldSeed, BlockPos spawnSearchCenter,
		FluvialPreparationOptions options) {
		this(preset, noises, worldSeed, spawnSearchCenter, false, ErosionForcing.PRODUCTION, ErosionOverrides.PRODUCTION, options, false, Origin.OTHER);
	}

	/**
	 * A control request: solved with {@code forcing} and identified by it (its settings fingerprint names any forcing other than
	 * production's). Code only: nothing a preset, a datapack, a config file, a system property or the editor holds reaches it.
	 */
	static FluvialPreparationRequest control(Preset preset, HolderGetter<Noise> noises, long worldSeed, BlockPos spawnSearchCenter, ErosionForcing forcing) {
		return control(preset, noises, worldSeed, spawnSearchCenter, forcing, ErosionOverrides.PRODUCTION);
	}

	static FluvialPreparationRequest control(Preset preset, HolderGetter<Noise> noises, long worldSeed, BlockPos spawnSearchCenter,
		ErosionForcing forcing, ErosionOverrides overrides) {
		return new FluvialPreparationRequest(preset, noises, worldSeed, spawnSearchCenter, false, forcing, overrides, FluvialPreparationOptions.DEFAULT, false, Origin.OTHER);
	}

	/** The unchanged legacy preparation oracle; never used by the editor or world exploration. Keeps the forcing of the request. */
	public static FluvialPreparationRequest legacyReference(Preset preset, HolderGetter<Noise> noises, long worldSeed, BlockPos spawnSearchCenter,
		ErosionForcing forcing) {
		return legacyReference(preset, noises, worldSeed, spawnSearchCenter, forcing, ErosionOverrides.PRODUCTION);
	}

	static FluvialPreparationRequest legacyReference(Preset preset, HolderGetter<Noise> noises, long worldSeed, BlockPos spawnSearchCenter,
		ErosionForcing forcing, ErosionOverrides overrides) {
		return new FluvialPreparationRequest(preset, noises, worldSeed, spawnSearchCenter, true, forcing, overrides, FluvialPreparationOptions.DEFAULT, false, Origin.OTHER);
	}

	private FluvialPreparationRequest(Preset preset, HolderGetter<Noise> noises, long worldSeed, BlockPos spawnSearchCenter, boolean legacyReference,
		ErosionForcing forcing, ErosionOverrides overrides, FluvialPreparationOptions options, boolean spawnFirstPolicy, Origin origin) {
		this.preset = Objects.requireNonNull(preset).copy();
		this.noises = Objects.requireNonNull(noises);
		this.worldSeed = worldSeed;
		// SolveBackends requires a seed-matched input even without an adaptive epoch. The
		// non-adaptive reader and the no-uplift control never consult the block registry.
		this.strata = legacyReference || forcing != ErosionForcing.PRODUCTION
			? NativeStrata.Input.defaults(worldSeed, NativeStrata.DEFAULT_SCALE) : freezeStrata(this.preset, worldSeed);
		this.spawnSearchCenter = spawnSearchCenter == null ? null : spawnSearchCenter.immutable();
		this.forcing = Objects.requireNonNull(forcing);
		this.overrides = Objects.requireNonNull(overrides);
		this.options = Objects.requireNonNull(options);
		this.origin = origin;
		this.authorRills = origin == Origin.EDITOR && this.preset.rivers().rillsEnabled;
		if (this.options.timeBudgetSeconds() < FluvialPreparationOptions.TIME_BUDGET_SECONDS_MIN) {
			throw new IllegalArgumentException("Preparation time budget is negative");
		}
		var settings = this.preset.fluvialErosion();
		this.spawnFirst = spawnFirstPolicy && settings.worldPolicy == FluvialWorldPolicy.FOLLOWS_EXPLORATION;
		this.effectiveSettings = EffectiveFluvialSettings.resolve(settings);
		this.inputFingerprint = FluvialInputFingerprint.from(this.preset, this.strata);
		this.settingsFingerprint = legacyReference ? FluvialInputFingerprint.settings(this.preset.fluvialErosion(), forcing, overrides)
			: CanonicalSettingsFingerprint.of(this.preset.fluvialErosion(), forcing, overrides);
	}

	public Preset preset() { return this.preset.copy(); }
	public long worldSeed() { return this.worldSeed; }
	public NativeStrata.Input strata() { return this.strata; }

	/** Use the same ordered registry holders as StrataRule, never a sorted set or a worker-time lookup. */
	static NativeStrata.Input freezeStrata(Preset preset, long seed) {
		return FluvialInputFingerprint.strata(preset, seed, message -> LogManager.getLogger("ReTerraForged").warn(message));
	}

	void requireCurrentInputs() {
		if (this.forcing == ErosionForcing.PRODUCTION && (!this.inputFingerprint.equals(FluvialInputFingerprint.from(this.preset))
			|| !this.settingsFingerprint.equals(CanonicalSettingsFingerprint.of(this.preset.fluvialErosion(), this.forcing, this.overrides)))) {
			throw new IllegalStateException("Native strata changed after snapshot. Start a new preparation with the current tags.");
		}
	}

	public ArtifactFingerprint inputFingerprint() { return this.inputFingerprint; }
	public ArtifactFingerprint settingsFingerprint() { return this.settingsFingerprint; }
	public EffectiveFluvialSettings effectiveSettings() { return this.effectiveSettings; }
	public FluvialPreparationOptions options() { return this.options; }
	Origin origin() { return this.origin; }
	boolean authorRills() { return this.authorRills; }
	boolean spawnFirst() { return this.spawnFirst; }
	ErosionForcing forcing() { return this.forcing; }
	ErosionOverrides overrides() { return this.overrides; }
	HolderGetter<Noise> noises() { return this.noises; }
	BlockPos spawnSearchCenter() { return this.spawnSearchCenter; }
}
