package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.EffectiveFluvialSettings;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionForcing;
import raccoonman.reterraforged.world.worldgen.hydrology.ErosionOverrides;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRequest.Origin;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.LandmassPreparation.Plan;

/** Start advice for one frozen request. The excess limit is measured above
 * the unavoidable initial grant. Only a complete proof of all remaining phases
 * on the live reservation can publish a guarantee. */
@FunctionalInterface
interface FullModeMemoryForecast {
	/** One filtered view, before applying the sediment view count. Tile bytes include the brush. */
	record Placement(NativeAdaptivePlacementBase.Layout layout, long tileBytes, long coastalBytes, boolean erosionBrush) {
		static Placement from(GeneratorContext context) {
			var layout = NativeAdaptivePlacementBase.serverLayout(context);
			long tiles = NativeAdaptivePlacementBase.tileWorkspaceBytes(context, layout);
			return new Placement(layout, tiles, NativeAdaptivePlacementBase.workspaceBytes(context, layout) - tiles,
				context.preset.filters().erosion.dropletsPerChunk > 0);
		}
	}

	/** workers sizes solver rows. parallelism is the number that can run simultaneously. */
	record Input(Plan plan, long columns, int workers, int parallelism, Origin origin, EffectiveFluvialSettings.Tuple settings,
		ErosionForcing forcing, ErosionOverrides overrides, boolean rills, long rillWorkspace, Placement placement) {
		PreparationLattice lattice() { return this.plan.coverageLattice(); }
		LandmassPreparation.QualityRule quality() { return this.plan.rule(); }
	}

	record Peak(long bytes, long maximumExcessBytes) {}

	Peak estimate(Input input);

	FullModeMemoryForecast MODEL = input -> FullModeWorkspace.estimate(input).peak();
}
