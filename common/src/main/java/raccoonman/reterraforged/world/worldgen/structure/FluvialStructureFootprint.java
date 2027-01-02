package raccoonman.reterraforged.world.worldgen.structure;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.CellPopulator;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

public final class FluvialStructureFootprint {
	private FluvialStructureFootprint() {}

	static boolean checksWater(Structure structure) {
		return structure instanceof JigsawStructure jigsaw && jigsaw.terrainAdaptation() != TerrainAdjustment.NONE;
	}

	static boolean checksIce(Structure structure) {
		return structure.step() == GenerationStep.Decoration.SURFACE_STRUCTURES;
	}

	public static boolean overlapsWater(StructureStart start, @Nullable FluvialOverlay overlay) {
		return overlaps(start, overlay, false);
	}

	public static boolean overlaps(StructureStart start, @Nullable FluvialOverlay overlay, boolean glaciers) {
		return overlaps(start, overlay, glaciers, null);
	}

	/** Test the full piece, roads included. Only conditional lake tips need terrain, always before filtering. */
	public static boolean overlaps(StructureStart start, @Nullable FluvialOverlay overlay, boolean glaciers,
			@Nullable CellPopulator incoming) {
		if (overlay == null || !start.isValid()) return false;
		boolean water = checksWater(start.getStructure());
		boolean ice = glaciers && checksIce(start.getStructure());
		if (!water && !ice) return false;
		Cell sample = water ? new Cell() : null;
		Object scratch = water ? overlay.newScratch() : null;
		for (StructurePiece piece : start.getPieces()) {
			if (overlaps(overlay, piece.getBoundingBox(), sample, scratch, ice, incoming)) return true;
		}
		return false;
	}

	static boolean overlaps(FluvialOverlay overlay, BoundingBox box, @Nullable Cell sample, @Nullable Object scratch,
			boolean ice, @Nullable CellPopulator incoming) {
		try (var lease = overlay.retain(box.minX(), box.minZ(), box.maxX(), box.maxZ())) {
			return overlay.intersects(box.minX(), box.minZ(), box.maxX(), box.maxZ()) && overlapsPiece(overlay, box, sample, scratch, ice, incoming);
		}
	}

	private static boolean overlapsPiece(FluvialOverlay overlay, BoundingBox box, @Nullable Cell sample, @Nullable Object scratch,
			boolean ice, @Nullable CellPopulator incoming) {
		for (int z = box.minZ(); z <= box.maxZ(); z++) {
			for (int x = box.minX(); x <= box.maxX(); x++) {
				// A surface road can cross the ice even when its jigsaw never adjusts the terrain.
				if (ice && overlay.glacier(x, z) != 0) return true;
				if (sample != null && overlay.owns(x, z) && overlay.wetsFootprint(sample.reset(), x, z, scratch, incoming)) return true;
			}
		}
		return false;
	}
}
