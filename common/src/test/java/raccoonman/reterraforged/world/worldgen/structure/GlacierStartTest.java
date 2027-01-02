package raccoonman.reterraforged.world.worldgen.structure;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.data.worldgen.Pools;
import net.minecraft.world.level.levelgen.VerticalAnchor;
import net.minecraft.world.level.levelgen.heightproviders.ConstantHeight;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TerrainAdjustment;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.JigsawStructure;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;

class GlacierStartTest {
	private static FluvialOverlay iceAt(BlockPos at) {
		return new FluvialOverlay() {
			@Override public boolean owns(float x, float z) { return true; }
			@Override public void mark(Cell cell, float x, float z) {}
			@Override public boolean compose(Cell cell, float x, float z) { return false; }
			@Override public long glacier(int x, int z) { return x == at.getX() && z == at.getZ() ? 1 : 0; }
		};
	}

	@Test void aJigsawPieceIsProtectedEvenWithoutAnyWaterOrBiomeMatch(@TempDir Path root) throws Exception {
		var village = FluvialStructureFootprintTest.villageFixture(root);
		var start = village.start();
		var ice = iceAt(village.roadCorner());
		assertTrue(FluvialStructureFootprint.overlaps(start, ice, true));

		// Keep the same real road and house boxes in a village without a beard.
		var pool = VanillaRegistries.createLookup().lookupOrThrow(Registries.TEMPLATE_POOL).getOrThrow(Pools.EMPTY);
		var town = new JigsawStructure(new Structure.StructureSettings(start.getStructure().biomes()), pool, 1,
			ConstantHeight.of(VerticalAnchor.absolute(village.firstFreeY())), false);
		assertEquals(TerrainAdjustment.NONE, town.terrainAdaptation());
		var modded = new StructureStart(town, start.getChunkPos(), 0, new PiecesContainer(start.getPieces()));
		assertTrue(FluvialStructureFootprint.overlaps(modded, ice, true));
		assertFalse(FluvialStructureFootprint.overlaps(modded, ice, false));
		assertFalse(FluvialStructureFootprint.overlaps(modded, iceAt(village.gap()), true));
		var river = new FluvialStructureFootprintTest.PointOverlay(village.roadCorner(), FluvialLandform.CHANNEL);
		assertFalse(FluvialStructureFootprint.overlaps(modded, river, true));
		assertTrue(FluvialStructureFootprint.overlaps(start, river, true));
	}
}
