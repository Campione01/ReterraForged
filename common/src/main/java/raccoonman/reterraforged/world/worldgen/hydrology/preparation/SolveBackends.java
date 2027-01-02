package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadFactory;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import net.minecraft.world.level.block.Blocks;
import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialInputFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactKey;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactLimits;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ChunkedVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendDecision;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendType;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.fast.FastPreparation;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveEpochInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BaseOverridePage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChangeSet;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelStarts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CraterReserve;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ClimateRunoffControls;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.CourseRules;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochDrainage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EpochEnvelope;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.EvolutionEngine;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierBasins;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.NativeStrata;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverPieces;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RunoffProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolverColumns;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage;
import raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule;

final class SolveBackends {
	/**
	 * Production's peak heap estimate per lattice node. The 5b/5e estimate was 352 bytes including forcing B.
	 * The 5c/5d heap probes added 15.14 bytes per node. Reserve 18 for these revisions, including probe granularity.
	 */
	static final int BYTES_PER_NODE = 365;
	/** The same for the single-pass solver, which counts its columns. */
	static final int FAST_BYTES_PER_NODE = FastPreparation.BYTES_PER_NODE;
	// Every node column that exists before the graph, the slope of the base level and own copies of the three driver columns.
	private static final int COLUMNS_PER_NODE = SolverColumns.INPUT + SolverColumns.SETTLED + SolverColumns.EPOCHS + 4 * Float.BYTES;
	// The layers, bits and lake arrays that the conditioning opens.
	private static final int LAYERS_PER_NODE = 8;
	private static final long LAYERS = 64L << 20;

	private SolveBackends() {
	}

	/** Whether a full solve states what its epochs can hold from its own counts, once it knows them. See {@link EpochEnvelope}. */
	static boolean countsEpochs(boolean fast) { return !fast && EvolutionEngine.regularSelected(); }

	/**
	 * Heap bytes for the arrays of a solve of which only the lattice is known, without the graph and the rill planner. A solve that
	 * counts its epochs needs no more than this until its graph is bound, and then asks step by step for what it counts. Any other
	 * solve gets its share per node for the whole computation, which is also enough for the start of a small landmass.
	 */
	static long coarseBytes(long nodes, boolean fast) {
		long whole = nodes * (fast ? FAST_BYTES_PER_NODE : BYTES_PER_NODE);
		return countsEpochs(fast) ? Math.min(whole, LAYERS + nodes * (COLUMNS_PER_NODE + LAYERS_PER_NODE)) : whole;
	}

	/** The part of {@link #coarseBytes} that is free again when the rills are planned. Nothing is where the share per node is an estimate. */
	static long freeForRills(long nodes, boolean fast) {
		// The measured table has a separate grant throughout rill planning.
		if (fast) return nodes * (FAST_BYTES_PER_NODE - FastPreparation.KEPT_BYTES_PER_NODE);
		return countsEpochs(false) ? coarseBytes(nodes, false) : 0L;
	}

	static Backend cpu(int workers) {
		var type = workers == 1 ? HydrologyBackendType.CPU_REFERENCE : HydrologyBackendType.CPU_PARALLEL;
		return new Backend(new HydrologyBackendDecision(type, type, false, "frozen v2 CPU solver"), HydrologySolver::solve);
	}

	/** Production's forcing; for fixtures that solve a sampled lattice directly. */
	static HydrologyInput input(PreparationLattice lattice, LatticeSampler.Sampled sampled, FluvialErosionSettings settings,
		int seed, int workers, SolveControl control, ThreadFactory threads) {
		return input(lattice, sampled, settings, ErosionForcing.PRODUCTION, seed, workers, control, threads);
	}

	/** A fixture input with the request's forcing and no block base. */
	static HydrologyInput input(PreparationLattice lattice, LatticeSampler.Sampled sampled, FluvialErosionSettings settings, ErosionForcing forcing,
		int seed, int workers, SolveControl control, ThreadFactory threads) {
		return input(lattice, sampled, settings, forcing, ErosionOverrides.PRODUCTION, seed, workers, control, threads);
	}

	static HydrologyInput input(PreparationLattice lattice, LatticeSampler.Sampled sampled, FluvialErosionSettings settings, ErosionForcing forcing,
		ErosionOverrides overrides, int seed, int workers, SolveControl control, ThreadFactory threads) {
		var effective = EffectiveFluvialSettings.resolve(settings).effective();
		if (effective.runoffProfile() != RunoffProfile.LEGACY) {
			throw new IllegalArgumentException("Climate runoff requires the native preparation context");
		}
		return input(lattice, sampled, effective, forcing, overrides, seed, workers, control, threads, false);
	}

	private static HydrologyInput input(PreparationLattice lattice, LatticeSampler.Sampled sampled, EffectiveFluvialSettings.Tuple settings,
		ErosionForcing forcing, ErosionOverrides overrides, int seed, int workers, SolveControl control, ThreadFactory threads,
		boolean adaptiveEpoch) {
		var round6 = round6(settings);
		var erosion = erosion(settings, forcing, overrides, seed, sampled.seaLevel(), workers, adaptiveEpoch);
		var network = PublicSettings.apply(new ChannelNetwork.Parameters(), settings.valleyWidth())
			.set("planform.migration", "1")
			.set("entrenched", "1")
			.set("oldReliefShare", "0.25");
		network.seed = seed;
		if (RiverPieces.STARTS.on() || RiverPieces.CREEKS.on()) ChannelStarts.configure(network, round6.density(), null, null);
		if (adaptiveEpoch) network.areaChannel = round6.channelAreaThreshold();
		if (adaptiveEpoch && forcing == ErosionForcing.PRODUCTION) {
			network.set("c4Hydraulics", "1");
			if (CourseRules.enabled()) network.set("naturalCourses", "1");
		}
		var read = new ReadParameters()
			.set("bendAsymmetry", "1")
			.set("lakeStrip", "2")
			.set("riserWidth", "5")
			.set("cliffBands", "1")
			.set("layerThickness", "6")
			.set("cliffSlope", "4")
			.set("talusSlope", "0.7");
		return new HydrologyInput(lattice.originX(), lattice.originZ(), lattice.spacing(), lattice.width(), lattice.height(),
			sampled.seaLevel(), sampled.baseElevation(), sampled.nodeKind(), sampled.owned(), sampled.erodibility(), sampled.rain(),
			erosion, network, read, control, threads, sampled.boundaryMode());
	}

	static Round6Contracts.Settings round6(EffectiveFluvialSettings.Tuple settings) {
		var values = settings.round6();
		return new Round6Contracts.Settings(values.landscapeAge(), values.sedimentTicks(),
			values.meanderTicks(), values.historyTicks(), values.densityTicks());
	}

	static ErosionParameters erosion(EffectiveFluvialSettings.Tuple settings, ErosionForcing forcing, ErosionOverrides overrides,
		int seed, double seaLevel, int workers, boolean adaptiveEpoch) {
		var builder = forcing.apply(PublicSettings.apply(ErosionParameters.builder(), settings.erosionStrength(), settings.valleyWidth(), settings.lakeAmount()));
		if (adaptiveEpoch) PublicSettings.applyRound6(builder.set("epochFlow", "true"), round6(settings));
		if (adaptiveEpoch && forcing == ErosionForcing.PRODUCTION && EpochDrainage.naturalReceivers()) builder.set("naturalReceivers", "true");
		// The reference route retains the fixed 5c/5d profile.
		return overrides.apply(builder)
			.set("terraces", "true")
			.set("beltPlaneMax", "4")
			.set("climatePulse", "0")
			.set("seed", Integer.toString(seed))
			.set("seaLevel", Double.toString(seaLevel))
			.set("threads", Integer.toString(workers))
			.build();
	}

	static @Nullable ArtifactFingerprint runoffPresetFingerprint(Preset preset, EffectiveFluvialSettings.Tuple settings) {
		return settings.runoffProfile() == RunoffProfile.LEGACY ? null : FluvialInputFingerprint.climateRunoff(preset);
	}

	/** The caller keeps the overlay-free terrain context open until the solve and its source close. */
	static PreparedInput input(GeneratorContext context, PreparationLattice lattice, LatticeSampler.Sampled sampled,
		EffectiveFluvialSettings.Tuple settings, RunoffProfile runoffProfile, ErosionForcing forcing, ErosionOverrides overrides, long worldSeed,
		@Nullable ArtifactFingerprint presetFingerprint, int solverSeed, int workers, SolveControl control, ThreadFactory threads,
		TerrainBlockSource.Options frames, @Nullable AdaptiveEpochFactory adaptiveEpoch) {
		return input(context, lattice, sampled, settings, runoffProfile, forcing, overrides, worldSeed, presetFingerprint,
			solverSeed, workers, control, threads, frames, adaptiveEpoch, null);
	}

	static PreparedInput input(GeneratorContext context, PreparationLattice lattice, LatticeSampler.Sampled sampled,
		EffectiveFluvialSettings.Tuple settings, RunoffProfile runoffProfile, ErosionForcing forcing, ErosionOverrides overrides, long worldSeed,
		@Nullable ArtifactFingerprint presetFingerprint, int solverSeed, int workers, SolveControl control, ThreadFactory threads,
		TerrainBlockSource.Options frames, @Nullable AdaptiveEpochFactory adaptiveEpoch, @Nullable ClimateRunoffControls sampledClimate) {
		return input(context, lattice, sampled, settings, runoffProfile, forcing, overrides, worldSeed, presetFingerprint,
			solverSeed, workers, control, threads, frames, adaptiveEpoch, sampledClimate,
			FluvialPreparationRequest.freezeStrata(context.preset, worldSeed));
	}

	static PreparedInput input(GeneratorContext context, PreparationLattice lattice, LatticeSampler.Sampled sampled,
		EffectiveFluvialSettings.Tuple settings, RunoffProfile runoffProfile, ErosionForcing forcing, ErosionOverrides overrides, long worldSeed,
		@Nullable ArtifactFingerprint presetFingerprint, int solverSeed, int workers, SolveControl control, ThreadFactory threads,
		TerrainBlockSource.Options frames, @Nullable AdaptiveEpochFactory adaptiveEpoch, @Nullable ClimateRunoffControls sampledClimate,
		NativeStrata.Input strata) {
		if (strata.seed() != worldSeed) throw new IllegalArgumentException("Strata snapshot belongs to another world");
		if (context.fluvialOverlay() != null) throw new IllegalArgumentException("Preparation requires an overlay-free terrain context");
		Objects.requireNonNull(control, "preparation solve control");
		var shared = SharedRowBatches.factory(control, threads);
		var census = adaptiveEpoch instanceof NativeAdaptivePreparation && control instanceof SolveControlAdapter.Controlled live
			&& live.reportNativeProgress() ? new NativeCensusProgress(shared, control, lattice) : null;
		if (census != null) shared = census;
		var input = input(lattice, sampled, settings, forcing, overrides, solverSeed, workers, control, shared, adaptiveEpoch != null);
		waterMarks(input.read, context.preset);
		if (adaptiveEpoch != null) adaptiveEpoch.admit(input);
		var heightmap = context.generator.getHeightmap();
		// A scheduled solve recomputes the support on each coarser lattice.
		var craters = input.erosion.stepSchedule.isEmpty()
			? RegionalCraterReserve.nearby(heightmap, input.originX, input.originZ, input.width, input.height,
				input.spacing, CraterReserve.support(input.spacing))
			: RegionalCraterReserve.of(heightmap);
		if (craters != null) input = input.withCraters(craters);
		if (RiverPieces.STARTS.on() || RiverPieces.CREEKS.on()) {
			ChannelStarts.configure(input.network, round6(settings).density(), new HeadClimate(heightmap),
				raccoonman.reterraforged.world.worldgen.surface.rule.StrataRule.isOn(context.preset) ? strata : null);
		}
		if (runoffProfile != RunoffProfile.LEGACY) {
			if (presetFingerprint == null) throw new IllegalArgumentException("Climate runoff requires the runoff preset fingerprint");
			input = input.withClimateRunoff(sampledClimate != null ? sampledClimate
				: FluvialDriverSampler.climateRunoff(heightmap, lattice, worldSeed, presetFingerprint, input.control));
		}
		if (RiverPieces.TYPES.on()) input = input.withPaleRock(paleRock(context, strata));
		if (RiverPieces.LAKES.on() && CourseRules.enabled()) input = input.withWornGround(new WornTiles(context));
		if (adaptiveEpoch instanceof NativeAdaptivePreparation nativeInput) {
			frames = nativeInput.frames(lattice, sampled, frames);
		}
		var source = new TerrainBlockSource(heightmap, lattice, sampled, workers, input.control, shared, frames);
		try {
			input = input.withBlockBase(new TerraceDrainage.BlockBase(lattice.originX(), lattice.originZ(), source));
			if (adaptiveEpoch != null) {
				if (census != null) census.begin();
				input = Objects.requireNonNull(adaptiveEpoch.prepare(input), "adaptive epoch input");
				if (census != null) census.finish();
				input = bindNativeHillslopes(input);
				if (input.adaptiveEpoch != null) input = input.withAdaptiveEpoch(input.adaptiveEpoch.withStrata(strata));
				// The fingerprint and the stored copy of the sampled lattice are complete, and rills read it after the solve.
				if (adaptiveEpoch instanceof NativeAdaptivePreparation) input = input.lendingDrivers();
			}
			if (input.read.glaciers) GlacierTerrain.bind(input, heightmap, context.preset.glaciers(), worldSeed);
			return new PreparedInput(input, source);
		} catch (RuntimeException | Error failure) {
			try {
				source.close();
			} catch (RuntimeException | Error closeFailure) {
				failure.addSuppressed(closeFailure);
			}
			throw failure;
		}
	}

	static void waterMarks(ReadParameters read, Preset preset) {
		read.waterfalls = preset.waterfallsEnabled();
		read.tallFalls = preset.tallFallsEnabled();
		read.glaciers = preset.glaciersEnabled();
	}

	/** The question for pale rock in the rock that this world generates, null for a world without layers. */
	private static HydrologyInput.@Nullable PaleRock paleRock(GeneratorContext context, NativeStrata.Input strata) {
		if (!StrataRule.isOn(context.preset)) return null;
		var beds = context.rockBeds();
		if (beds != null) {
			return (x, z, surfaceY, topY) -> {
				int shift = beds.shift(x, z), pale = 0;
				for (int down = 0; down < HydrologyInput.PaleRock.BLOCKS; down++) {
					var stone = beds.at(shift + topY - down);
					if (stone.is(Blocks.DIORITE) || stone.is(Blocks.CALCITE)) pale |= 1 << down;
				}
				return pale;
			};
		}
		var piles = new NativeStrata(strata);
		return (x, z, surfaceY, topY) -> {
			var column = piles.column(x, z, surfaceY);
			int pale = 0;
			for (int down = 0; down < HydrologyInput.PaleRock.BLOCKS; down++) {
				String stone = column.blockId(topY - down);
				if (stone.equals("minecraft:diorite") || stone.equals("minecraft:calcite")) pale |= 1 << down;
			}
			return pale;
		};
	}

	/** Carry the exact census spans into the placement reader and the final stored form. */
	private static HydrologyInput bindNativeHillslopes(HydrologyInput input) {
		var epoch = input.adaptiveEpoch;
		if (epoch == null || !(epoch.domain().source() instanceof NativeAdaptiveDrainage source)) return input;
		var hillslopes = source.censusMetrics().exactOwnership;
		if (hillslopes.isEmpty()) return input;
		AdaptiveEpochInput.ExactFinish finish = (form, state, control) -> {
			var initial = hillslopes.withColumns(form.blockFacts().columns());
			if (epoch.exactFinish() == null) return initial;
			var exact = epoch.exactFinish().compile(form.withBlockFacts(initial), state, control);
			return hillslopes.withColumns(exact.columns());
		};
		return input.withAdaptiveEpoch(new AdaptiveEpochInput(epoch.domainKey(), epoch.domain(), epoch.surface(),
			epoch.corridors(), epoch.channelArea(), finish).withCoverage(epoch.coverage()));
	}

	/** Binds the prepared lattice to the caller's exact native domain. */
	@FunctionalInterface
	interface AdaptiveEpochFactory {
		default void admit(HydrologyInput input) {}

		HydrologyInput prepare(HydrologyInput input);
	}

	record PreparedInput(HydrologyInput input, TerrainBlockSource source) implements AutoCloseable {
		/** The same preparation for a landmass that knows whose the sea around it is. Close only the returned one. */
		PreparedInput withSeaOwner(HydrologyInput.SeaOwner owner) { return new PreparedInput(this.input.withSeaOwner(owner), this.source); }

		/**
		 * Opt-in WP19/20 side stream. Called by the owner after successful publication
		 * (including Q4 and rills), before closing the prepared input. ChunkedVectors
		 * makes exactly one CompactFactsCodec.prepare call with the original runs.
		 */
		ArtifactFingerprint writeChunked(FileChannel file, ArtifactKey raster, HydrologyResult result,
				ChangeSet.Identity identity, List<BaseOverridePage> bases, ArtifactLimits limits,
				HydrologyParallelism workers, BooleanSupplier cancelled) throws IOException {
			var epoch = this.input.adaptiveEpoch;
			if (epoch == null || !(epoch.domain().source() instanceof NativeAdaptiveDrainage nativeSource)
					|| result.empty || result.excludedNodes != 0) {
				throw new IllegalStateException("No accepted native publication for compact coverage");
			}
			var form = result.stored.withCurrentVersion();
			var census = nativeSource.censusFor(form.adaptiveFacts().coverage());
			return ChunkedVectors.write(file, epoch.domainKey(), raster, form, identity, bases, census, limits, workers, cancelled);
		}

		@Override public void close() {
			var epoch = this.input.adaptiveEpoch;
			if (epoch != null && epoch.domain().source() instanceof NativeAdaptiveDrainage nativeSource) {
				nativeSource.publishedSupport(null);
			}
			GlacierBasins.release(this.input);
			this.source.close();
		}
	}

	record Backend(HydrologyBackendDecision decision, Function<HydrologyInput, HydrologyResult> solve) {
	}
}
