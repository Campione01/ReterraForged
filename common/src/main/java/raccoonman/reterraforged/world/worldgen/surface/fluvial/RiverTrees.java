package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.configurations.FeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.trunkplacers.DarkOakTrunkPlacer;
import net.minecraft.world.level.levelgen.feature.trunkplacers.GiantTrunkPlacer;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import raccoonman.reterraforged.server.RTFMinecraftServer;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.feature.ConeCover;
import raccoonman.reterraforged.world.worldgen.feature.chance.ChanceFeature;
import raccoonman.reterraforged.world.worldgen.feature.template.TemplateFeature;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverTable;
import raccoonman.reterraforged.world.worldgen.noise.NoiseUtil;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.RiverPlants.Patch;

final class RiverTrees {
	private static final int TREES = 2, ATTEMPTS = 4, SALT = 719;

	private RiverTrees() {}

	static void place(Patch p) {
		// A stride coprime to 12 * 12 visits each interior column once without favouring the upstream corner.
		int start = Math.floorMod(NoiseUtil.hash2D(p.seed + SALT, p.x0, p.z0), 144);
		Biome last = null;
		List<FeatureConfiguration> choices = List.of();
		int attempts = 0;
		for (int i = 0; i < 144 && p.trees < TREES && attempts < ATTEMPTS; i++) {
			int index = (start + i * 53) % 144;
			int x = p.x0 + 2 + index % 12, z = p.z0 + 2 + index / 12;
			Cell cell = p.cell(x, z);
			if (cell != null && RiverDeposit.oldBed(cell.fluvialReach)) {
				if (!fringe(p, cell, x, z)) continue;
			} else if (!site(cell)) continue;
			if (p.water(x, z) != WaterSurfaceResolver.NO_WATER) continue;
			if (ConeCover.bare(cell)) continue;
			int y = p.floor(x, z) + 1;
			if (!p.earth(p.state(x, y - 1, z)) || !p.clear(x, y, z)) continue;
			Biome biome = p.biome(x, z).value();
			if (last != biome) {
				last = biome;
				choices = trees(biome);
			}
			if (choices.isEmpty() || !room(p, x, y, z)) continue;
			attempts++;
			RandomSource random = RandomSource.create(NoiseUtil.hash2D(p.seed + SALT, x, z));
			FeatureConfiguration choice = choices.get(random.nextInt(choices.size()));
			RiverTreesShape shape = new RiverTreesShape(p, new BlockPos(x, y, z));
			if (choice instanceof TreeConfiguration tree) {
				shape.grow(tree, random);
			} else if (choice instanceof TemplateFeature.Config<?> tree && p.level.getServer() instanceof RTFMinecraftServer server) {
				var name = tree.templates().get(random.nextInt(tree.templates().size()));
				Mirror[] mirrors = Mirror.values();
				shape.copy(server.getFeatureTemplateManager().load(name), mirrors[random.nextInt(mirrors.length)], Rotation.getRandom(random));
			}
			if (shape.place()) p.trees++;
		}
	}

	static boolean fringe(Patch p, Cell c, int x, int z) {
		if (!c.fluvialPlants() || c.biome == BiomeType.DESERT || c.fluvialRill != null || c.fluvialMouthWater()
				|| !p.group(x, z) || (c.fluvialReach & RiverDeposit.LOW) != 0
				|| (NoiseUtil.hash2D(p.seed + 461, x, z) & 15) != 0) return false;
		// The tree loop already keeps two blocks inside the writable chunk.
		return outside(p.cell(x - 1, z)) || outside(p.cell(x + 1, z)) || outside(p.cell(x, z - 1)) || outside(p.cell(x, z + 1));
	}

	private static boolean outside(Cell c) {
		return c != null && !RiverDeposit.oldBed(c.fluvialReach) && !FluvialLandform.holdsWater(c.fluvialLandform);
	}

	private static boolean site(Cell c) {
		if (c == null || !c.fluvialPlants() || c.fluvialClass == 0 || c.fluvialMouthWater() || (c.fluvialReach & RiverDeposit.DESERT) != 0 || (c.fluvialReach & RiverDeposit.DRY) != 0
			|| c.fluvialLandform == FluvialLandform.SEA || FluvialLandform.holdsWater(c.fluvialLandform)) return false;
		return !RiverPlants.bare(c) && ((c.fluvialReach & RiverDeposit.WOODED) != 0
			|| ColumnClass.place(c.fluvialClass) == ColumnClass.PLACE_ROOT_SPUR || RiverDeposit.cause(c.fluvialReach) == RiverTable.CAUSE_ROOTS);
	}

	private static boolean room(Patch p, int x, int y, int z) {
		for (int dz = -2; dz <= 2; dz++) {
			for (int dx = -2; dx <= 2; dx++) {
				var state = p.state(x + dx, y + 1, z + dz);
				if (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)) return false;
			}
		}
		return true;
	}

	private static List<FeatureConfiguration> trees(Biome biome) {
		var steps = biome.getGenerationSettings().features();
		int step = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
		if (step >= steps.size()) return List.of();
		var trees = new ArrayList<FeatureConfiguration>();
		for (var placed : steps.get(step)) collect(placed.value(), trees);
		return trees;
	}

	private static void collect(PlacedFeature placed, List<FeatureConfiguration> trees) {
		placed.getFeatures().forEachOrdered(feature -> {
			FeatureConfiguration config = feature.config();
			if (config instanceof ChanceFeature.Config chance) {
				// RTF's chance selector does not expose its children through getFeatures().
				for (var entry : chance.entries()) collect(entry.feature().value(), trees);
			} else if (config instanceof TreeConfiguration tree) {
				if (!(tree.trunkPlacer instanceof GiantTrunkPlacer || tree.trunkPlacer instanceof DarkOakTrunkPlacer)
					&& !trees.contains(tree)) trees.add(tree);
			} else if (config instanceof TemplateFeature.Config<?> tree && tree.placement().plantsTrunk()
				&& !tree.templates().isEmpty() && !trees.contains(tree)) {
				trees.add(tree);
			}
		});
	}
}
