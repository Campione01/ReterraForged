package raccoonman.reterraforged.world.worldgen.structure;

import java.util.List;
import java.util.function.IntBinaryOperator;

import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces.MonumentBuilding;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.HydrologySearch;
import raccoonman.reterraforged.world.worldgen.structure.locate.StructureLocate;

public final class MonumentPlacement {
	private MonumentPlacement() {}

	public interface Building {
		List<? extends StructurePiece> reterraforged$children();
	}

	public static void fit(PiecesContainer pieces, Structure.GenerationContext context) {
		if (pieces.isEmpty() || StructureLocate.asksForColumn(context.chunkGenerator()) || HydrologySearch.active()) return;
		var generator = PresetStructurePlacement.active(context.randomState());
		if (generator != null && pieces.pieces().getFirst() instanceof MonumentBuilding building) {
			int y = height(building.getBoundingBox(), context.heightAccessor().getMinBuildHeight(),
				generator.preset.world().properties.seaLevel, new PresetStructurePlacement.Ground(generator));
			move(building, ((Building) building).reterraforged$children(), y);
		}
	}

	static int height(BoundingBox box, int bottom, int sea, IntBinaryOperator floor) {
		int highest = bottom;
		int limit = Math.max(bottom, sea - 24);
		for (int z = box.minZ(); z <= box.maxZ(); z++) {
			for (int x = box.minX(); x <= box.maxX(); x++) {
				highest = Math.max(highest, floor.applyAsInt(x, z));
				if (highest >= limit) return limit;
			}
		}
		return highest;
	}

	// Vanilla recreates the entire graph at Y=39 on reload. Restore the persisted anchor before publishing it to chunk workers.
	public static void restore(PiecesContainer saved, PiecesContainer rebuilt) {
		if (saved.isEmpty() || rebuilt.isEmpty()) return;
		if (saved.pieces().getFirst() instanceof MonumentBuilding original && rebuilt.pieces().getFirst() instanceof MonumentBuilding building) {
			move(building, ((Building) building).reterraforged$children(), original.getBoundingBox().minY());
		}
	}

	static void move(StructurePiece building, List<? extends StructurePiece> children, int minY) {
		int dy = minY - building.getBoundingBox().minY();
		if (dy == 0) return;
		building.move(0, dy, 0);
		for (StructurePiece child : children) child.move(0, dy, 0);
	}

	public static int seaLevel(WorldGenLevel level, int fallback) {
		var context = PresetStructurePlacement.active(level.getLevel().getChunkSource().randomState());
		return seaLevel(context == null ? null : context.preset.world().properties, fallback);
	}

	static int seaLevel(WorldSettings.Properties properties, int fallback) {
		return properties == null ? fallback : properties.seaLevel;
	}
}
