package raccoonman.reterraforged.world.worldgen.structure;

import java.util.List;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces.MonumentBuilding;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;

public final class MonumentPlacement {
	private MonumentPlacement() {}

	public interface Building {
		List<? extends StructurePiece> reterraforged$children();
	}

	public static void fit(PiecesContainer pieces, Structure.GenerationContext context) {
		if (pieces.isEmpty() || PresetStructurePlacement.active(context.randomState()) == null) return;
		if (pieces.pieces().getFirst() instanceof MonumentBuilding building) {
			int highest = PresetStructurePlacement.sample(building.getBoundingBox(), 4, PresetStructurePlacement.floor(context)).high();
			move(building, ((Building) building).reterraforged$children(), Math.max(context.heightAccessor().getMinBuildHeight(), highest));
		}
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
