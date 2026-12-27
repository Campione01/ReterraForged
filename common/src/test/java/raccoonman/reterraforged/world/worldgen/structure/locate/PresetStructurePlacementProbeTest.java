package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationContext;
import net.minecraft.world.level.levelgen.structure.Structure.GenerationStub;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pools.DimensionPadding;
import net.minecraft.world.level.levelgen.structure.pools.StructurePoolElement;
import net.minecraft.world.level.levelgen.structure.pools.StructureTemplatePool;
import net.minecraft.world.level.levelgen.structure.templatesystem.LiquidSettings;
import raccoonman.reterraforged.test.WovenGame;
import raccoonman.reterraforged.world.worldgen.structure.FluvialStructureFootprint;
import raccoonman.reterraforged.world.worldgen.structure.PresetStructurePlacement;
import raccoonman.reterraforged.world.worldgen.structure.StructureProbe;

public class PresetStructurePlacementProbeTest {
	@Test
	void ordinarySearchDefersPiecesAndTilesToTheStart(@TempDir Path folder) throws Exception {
		WovenGame.run(folder, PresetStructurePlacementProbeTest.class, "reterraforged-common.mixins.json");
		assertEquals(1, Files.readAllLines(folder.resolve("output.txt")).stream()
			.filter(line -> line.contains("hook unavailable: mixin-MixinJigsawStructure-reterraforged$fitStructure")).count());
	}

	public static void main(String[] args) throws Exception {
		try (var world = new StructureLocateWorld(Path.of("world"), false)) {
			world.bindRandomState();
			var origin = new BlockPos(0, -40, 0);
			var element = StructurePoolElement.single("minecraft:trail_ruins/roads/road_1").apply(StructureTemplatePool.Projection.RIGID);
			for (var key : List.of(BuiltinStructures.ANCIENT_CITY, BuiltinStructures.TRIAL_CHAMBERS, BuiltinStructures.TRAIL_RUINS)) {
				world.use();
				var structure = world.structure(key).value();
				var cover = new PresetStructurePlacement.CoverCheck(biome -> true);
				var context = new GenerationContext(world.registries, world.generator, world.generator.getBiomeSource(),
					world.random, world.templates, StructureLocateWorld.SEED, new ChunkPos(origin), world.level, cover);
				var assemblies = new AtomicInteger();
				var stub = new GenerationStub(origin, builder -> {
					assemblies.incrementAndGet();
					builder.addPiece(new PoolElementStructurePiece(world.templates, element, origin, 0, Rotation.NONE,
						BoundingBox.fromCorners(origin, origin.above()), LiquidSettings.APPLY_WATERLOGGING));
				});
				int before = world.context.cache.changes();
				StructureProbe.enter();
				try {
					var probe = PresetStructurePlacement.place(structure, context, origin, DimensionPadding.ZERO, origin::getY,
						pos -> Optional.of(stub));
					assertTrue(probe.isPresent(), key.toString());
					assertEquals(0, assemblies.get(), key.toString());
					assertEquals(before, world.context.cache.changes(), key.toString());
				} finally {
					StructureProbe.exit();
				}
				var start = PresetStructurePlacement.place(structure, context, origin, DimensionPadding.ZERO, origin::getY,
					pos -> Optional.of(stub)).orElseThrow();
				assertTrue(world.context.cache.changes() > before, key.toString());
				assertEquals(1, assemblies.get(), key.toString());
				var pieces = start.getPiecesBuilder().build();
				assertEquals(1, pieces.pieces().size());
				if (key != BuiltinStructures.TRAIL_RUINS) {
					assertTrue(PresetStructurePlacement.covered(cover));
					var missing = new PresetStructurePlacement.CoverCheck(biome -> true);
					assertFalse(PresetStructurePlacement.covered(missing), "a different start did not run the hook");
					var wet = new StructureStart(structure, context.chunkPos(), 0, pieces);
					assertTrue(FluvialStructureFootprint.overlapsWater(wet, world.hydrology));
				}
				assertEquals(1, assemblies.get(), "the start keeps the checked pieces");
			}
		}
	}
}
