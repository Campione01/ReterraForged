package raccoonman.reterraforged.world.worldgen.structure;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

public final class FluvialStructureFootprint {
	private FluvialStructureFootprint() {}

	/**
	 * Tests each final piece's inclusive horizontal footprint, including terrain-matching roads.
	 * Read only the overlay's geometry so the answer is independent of the terrain tile cache.
	 */
	public static boolean overlapsWater(StructureStart start, @Nullable FluvialOverlay overlay) {
		if (overlay == null || !start.isValid() || !(start.getStructure() instanceof JigsawStructure jigsaw)
				|| jigsaw.terrainAdaptation() == TerrainAdjustment.NONE) {
			return false;
		}
		Cell sample = new Cell();
		Object scratch = overlay.newScratch();
		for (StructurePiece piece : start.getPieces()) {
			BoundingBox box = piece.getBoundingBox();
			try (var lease = overlay.retain(box.minX(), box.minZ(), box.maxX(), box.maxZ())) {
				if (overlay.intersects(box.minX(), box.minZ(), box.maxX(), box.maxZ()) && overlapsPiece(overlay, box, sample, scratch)) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean overlapsPiece(FluvialOverlay overlay, BoundingBox box, Cell sample, Object scratch) {
		for (int z = box.minZ(); z <= box.maxZ(); z++) {
			for (int x = box.minX(); x <= box.maxX(); x++) {
				if (overlay.owns(x, z)) {
					// Channel and lake marks follow the water geometry, independently of the base height.
					overlay.mark(sample.reset(), x, z, scratch);
					if (FluvialLandform.holdsWater(sample.fluvialLandform)) {
						return true;
					}
				}
			}
		}
		return false;
	}
}
