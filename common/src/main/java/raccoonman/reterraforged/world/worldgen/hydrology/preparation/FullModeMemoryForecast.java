package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Plan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.HeapRegions;

/** Start advice for one frozen request. The excess limit is measured above
 * the unavoidable initial grant. Only a complete proof of all remaining phases
 * on the live reservation can publish a guarantee. */
@FunctionalInterface
public interface FullModeMemoryForecast {
	/** Expected peak bytes for a queued exploration solve, before the scheduler gives it a slot. */
	static long ahead(LandmassPreparation preparation, Plan plan, GeneratorContext terrain, int workers, HeapRegions regions) {
		return MODEL.estimate(preparation.memoryInput(plan, workers, Placement.from(terrain), regions)).bytes();
	}

	/** One filtered view, before applying the sediment view count. Tile bytes include the brush. */
	record Placement(NativeAdaptivePlacementBase.Layout layout, long tileBytes, long coastalBytes, boolean erosionBrush) {
		static Placement from(GeneratorContext context) {
			var layout = NativeAdaptivePlacementBase.serverLayout(context);
			long tiles = NativeAdaptivePlacementBase.tileWorkspaceBytes(context, layout);
			return new Placement(layout, tiles, NativeAdaptivePlacementBase.coastalWorkspaceBytes(context),
				!context.preset.filters().erosion.isPhacelle() && context.preset.filters().erosion.dropletsPerChunk > 0);
		}
	}

	/** workers sizes solver rows. parallelism is the number that can run simultaneously. regions are those of the heap that the solve will run in. */
	record Input(Plan plan, long columns, int workers, int parallelism, Origin origin, EffectiveFluvialSettings.Tuple settings,
		ErosionForcing forcing, ErosionOverrides overrides, boolean rills, long rillWorkspace, Placement placement, HeapRegions regions) {
		PreparationLattice lattice() { return this.plan.coverageLattice(); }
		LandmassPreparation.QualityRule quality() { return this.plan.rule(); }
	}

	/**
	 * @param bytes the largest request that is expected
	 * @param maximumExcessBytes how much of it comes on top of the initial grant
	 * @param routingBytes what the first routing of the whole landmass asks for, by then with everything the solve holds. Background work has
	 *        to have room for that before it begins
	 */
	record Peak(long bytes, long maximumExcessBytes, long routingBytes) {
		/** Without a request of its own for the first routing. */
		Peak(long bytes, long maximumExcessBytes) { this(bytes, maximumExcessBytes, bytes); }
	}

	Peak estimate(Input input);

	FullModeMemoryForecast MODEL = input -> FullModeWorkspace.estimate(input).peak();
}
