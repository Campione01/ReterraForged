package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.concurrent.ThreadFactory;
import java.util.function.Function;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialErosionSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendDecision;
import raccoonman.reterraforged.world.worldgen.hydrology.backend.HydrologyBackendType;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.SharedRowBatches;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelNetwork;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ErosionParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyInput;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologyResult;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HydrologySolver;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PublicSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.TerraceDrainage;

final class SolveBackends {
	/**
	 * Production's peak heap estimate per lattice node. The 5b/5e estimate was 352 bytes including forcing B.
	 * The 5c/5d heap probes added 15.14 bytes per node. Reserve 18 for these revisions, including probe granularity.
	 */
	static final int BYTES_PER_NODE = 370;

	private SolveBackends() {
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
		return input(lattice, sampled, EffectiveFluvialSettings.resolve(settings).effective(), forcing,
			overrides, seed, workers, control, threads);
	}

	private static HydrologyInput input(PreparationLattice lattice, LatticeSampler.Sampled sampled, EffectiveFluvialSettings.Tuple settings,
		ErosionForcing forcing, ErosionOverrides overrides, int seed, int workers, SolveControl control, ThreadFactory threads) {
		var builder = forcing.apply(PublicSettings.apply(ErosionParameters.builder(), settings.erosionStrength(), settings.valleyWidth(), settings.lakeAmount()));
		// Algorithm 11 identifies the fixed 5c/5d profile in stored forms.
		var erosion = overrides.apply(builder)
			.set("terraces", "true")
			.set("beltPlaneMax", "4")
			.set("climatePulse", "0")
			.set("seed", Integer.toString(seed))
			.set("seaLevel", Double.toString(sampled.seaLevel()))
			.set("threads", Integer.toString(workers))
			.build();
		var network = PublicSettings.apply(new ChannelNetwork.Parameters(), settings.valleyWidth())
			.set("planform.migration", "1")
			.set("entrenched", "1")
			.set("oldReliefShare", "0.25");
		network.seed = seed;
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

	/** The caller keeps the overlay-free terrain context open until the solve and its source close. */
	static PreparedInput input(GeneratorContext context, PreparationLattice lattice, LatticeSampler.Sampled sampled,
		EffectiveFluvialSettings.Tuple settings, ErosionForcing forcing, ErosionOverrides overrides, int seed, int workers,
		SolveControl control, ThreadFactory threads) {
		if (context.fluvialOverlay() != null) throw new IllegalArgumentException("Preparation requires an overlay-free terrain context");
		var shared = SharedRowBatches.factory(control, threads);
		var input = input(lattice, sampled, settings, forcing, overrides, seed, workers, control, shared);
		var source = new TerrainBlockSource(context.generator.getHeightmap(), lattice, sampled, workers, input.control, shared);
		var base = new TerraceDrainage.BlockBase(lattice.originX(), lattice.originZ(), source);
		return new PreparedInput(input.withBlockBase(base), source);
	}

	record PreparedInput(HydrologyInput input, TerrainBlockSource source) implements AutoCloseable {
		@Override public void close() { this.source.close(); }
	}

	record Backend(HydrologyBackendDecision decision, Function<HydrologyInput, HydrologyResult> solve) {
	}
}
