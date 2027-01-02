package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.MapColor;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.populator.VolcanoPopulator;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverCoast;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;

/** One preview worker's scratch. A point has the land climate but no live biome holder, neighbouring slopes or supporting blocks. */
public final class RiverCoverPreview {
	private final Cell cell = new Cell();
	private final BlockPos.MutableBlockPos floor = new BlockPos.MutableBlockPos();
	@Nullable
	private Block top;

	/** Map colour of the cover at the sampled block, or null where the landform legend stands. */
	@Nullable
	public MapColor color(GeneratorContext terrain, RealisticFluvialOverlay.Island island, BlockSample sample, int x, int y, int z) {
		this.top = null;
		var reader = island.reader();
		if (!sample.owned || !reader.header().read.riverSurface) return null;
		var cell = this.cell.reset();
		var levels = terrain.levels;
		byte mark = RealisticFluvialOverlay.landform(sample);
		cell.fluvialFlags = reader.header().read.riverPlants ? Cell.RIVER_SURFACE | Cell.RIVER_PLANTS : Cell.RIVER_SURFACE;
		cell.fluvialLandform = mark;
		var plan = island.rills();
		var rill = sample.placedRill(plan, x, z);
		long layers = RiverDeposit.layers(reader, sample, x, z, cell.fluvialPlants() && rill == null, levels.riverFaceCover);
		int deposit = (int) layers;
		WetBed.apply(cell, layers, mark == FluvialLandform.CHANNEL && rill == null);
		cell.fluvialGorgeWall = Double.isNaN(sample.water) && sample.entrenched >= 0 && sample.sideCut > 0.0;
		if (rill != null) {
			FluvialMarks.rill(cell, rill, WaterSurfaceResolver.encodedWater(rill.waterY(), levels.worldHeight, reader.header().read.gradedFills));
			if (plan.usesSteps() && rill.isWet() && rill.role() != RillPlan.Role.PLUNGE) cell.fluvialLandform = FluvialLandform.CREEK;
			y = rill.bedY();
		} else {
			cell.fluvialBlock = sample.exactColumn;
			if (mark != FluvialLandform.SEA) cell.fluvialClass = RiverDeposit.cover(sample.columnClass, deposit);
			if (FluvialLandform.holdsWater(mark)) {
				WaterSurfaceResolver.publishWater(cell, sample.water, levels.worldHeight, reader.header().read.gradedFills, reader.header().seaLevel);
			}
			if (mark == FluvialLandform.SEA || mark == FluvialLandform.CHANNEL || mark == FluvialLandform.DELTA) {
				int zone = RiverCoast.zone(reader, x, z);
				cell.fluvialReach = RiverCoast.reach(cell.fluvialReach, zone, mark != FluvialLandform.DELTA);
				if (mark != FluvialLandform.DELTA && (zone & RiverCoast.WIDE_WATER) != 0) cell.fluvialFlags |= Cell.MOUTH_WATER;
			}
		}
		if (!RiverCover.applies(cell)) return null;
		climate(terrain.generator.getHeightmap(), cell, sample, x, z);
		cell.height = WaterSurfaceResolver.encodedFloor((float) (sample.height / levels.worldHeight), y, levels.worldHeight);
		var beds = (RiverDeposit.bedReach(cell.fluvialReach, WetBed.cover(cell)) & RiverDeposit.KARST) == 0 ? null : terrain.rockBeds();
		this.floor.set(x, y, z);
		this.top = RiverCover.top(cell, levels, (int) terrain.worldSeed(), this.floor, null, beds);
		return this.top == null ? null : this.top.defaultBlockState().getMapColor(EmptyBlockGetter.INSTANCE, this.floor);
	}

	/** The block whose colour {@link #color} gave last; null where it gave none. */
	@Nullable
	public Block top() {
		return this.top;
	}

	// Tiles take their climate before filtering. A point read skips the lake interior and delta donor searches.
	private static void climate(Heightmap heights, Cell cell, BlockSample sample, int x, int z) {
		heights.applyTerrainForFilters(cell, x, z);
		switch (cell.fluvialLandform) {
			case FluvialLandform.CHANNEL -> {
				if (sample.landform == BlockSample.DELTA_ARM) FluvialMarks.deltaArm(cell, (float) sample.channelWidth);
				else FluvialMarks.channel(cell, (float) sample.channelWidth);
			}
			case FluvialLandform.LAKE -> FluvialMarks.lake(cell, false, cell.fluvialWaterLevel);
			case FluvialLandform.DELTA -> FluvialMarks.delta(cell);
		}
		if (cell.fluvialMouthWater()) FluvialMarks.mouthWater(cell);
		VolcanoPopulator.modifyVolcanoType(cell, heights.levels());
		heights.applyClimate(cell, x, z, true);
	}
}
