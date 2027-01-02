package raccoonman.reterraforged.world.worldgen.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.function.IntBinaryOperator;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces.BuriedTreasurePiece;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldRules;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.SyntheticOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFeatureGuard;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField.Vent;

public class VolcanoCalderaTest {
	/** A dry, lined corner of the proved pool for the village placement test. */
	public static BlockPos dryCorner(Heightmap map) {
		return dryCorner(map, false);
	}

	private static BlockPos dryCorner(Heightmap map, boolean cover) {
		var field = map.volcanoes();
		Vent vent = field.liveNear(0, 0, 20000);
		assertNotNull(vent);
		int x = vent.x(), z = vent.z();
		var corner = new BlockPos(x + 5, 108, z + 4);
		var pool = field.calderas().plan(vent, () -> CalderaPool.prove(vent, -64, 320, 63, (a, b) -> {
			if (Math.abs(a - x) <= 4 && Math.abs(b - z) <= 4) return 96;
			return a == corner.getX() && b == corner.getZ() ? 108 : 116;
		}, cover));
		assertNotNull(pool);
		assertEquals(116, pool.spill);
		assertEquals(107, pool.level);
		assertEquals(-2, pool.depth(corner.getX(), corner.getZ()));
		return corner;
	}

	@Test
	void onlyGenerationKeepsTrunksOffTheCraterButBothLevelsProtectWater() throws Exception {
		TestContexts.bootstrapMinecraft();
		// The guard uses only the level type. The live crater and the water are looked up through the generator.
		var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
		field.setAccessible(true);
		var allocator = (sun.misc.Unsafe) field.get(null);
		var region = (WorldGenRegion) allocator.allocateInstance(WorldGenRegion.class);
		var player = (ServerLevel) allocator.allocateInstance(ServerLevel.class);
		var preset = TestContexts.withRules(TestContexts.preset().forNewWorld(), WorldRules.CRATER_FLOOR);
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		var settings = preset.terrain().stratovolcano;
		settings.enabled = true;
		settings.chance = settings.oceanicChance = settings.activeCraterChance = 1;
		var overlay = new SyntheticOverlay(SyntheticOverlay.Mode.FULL, 30000, 30000, new Levels(preset));
		var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, 2, false, overlay);
		try {
			var platform = dryCorner(context.generator.getHeightmap(), true).above(20);
			var lake = new BlockPos(30020, platform.getY(), 29960);
			for (var feature : List.of(Feature.TREE, Feature.HUGE_RED_MUSHROOM)) {
				assertTrue(FluvialFeatureGuard.refuses(region, context, feature, null, platform));
				assertFalse(FluvialFeatureGuard.refuses(player, context, feature, null, platform));
				assertTrue(FluvialFeatureGuard.refuses(region, context, feature, null, lake));
				assertTrue(FluvialFeatureGuard.refuses(player, context, feature, null, lake));
			}
		} finally {
			context.close();
		}
	}

	@Test
	void theVentCheckPrecedesBothWaterExemptions() throws Exception {
		var mixin = new ClassNode();
		try (var stream = getClass().getResourceAsStream("/raccoonman/reterraforged/mixin/MixinStructure.class")) {
			new ClassReader(stream).accept(mixin, ClassReader.SKIP_DEBUG);
		}
		var hook = mixin.methods.stream().filter(m -> m.name.equals("reterraforged$clearFluvialFootprint")).findFirst().orElseThrow();
		boolean vent = false, cover = false, overlay = false;
		for (var instruction : hook.instructions) {
			if (!(instruction instanceof MethodInsnNode call)) continue;
			if (call.name.equals("intersects") && call.owner.equals(Type.getInternalName(VolcanoCaldera.class))) vent = true;
			if (call.name.equals("covered")) cover = vent;
			if (call.name.equals("fluvialOverlay")) overlay = vent;
		}
		assertTrue(cover && overlay);
	}

	@Test
	void evenCoveredStartsUseTheirPiecesAgainstTheProvedChamber() {
		TestContexts.bootstrapMinecraft();
		var registry = VanillaRegistries.createLookup().lookupOrThrow(Registries.STRUCTURE);
		var height = LevelHeightAccessor.create(-64, 384);
		for (var mode : List.of(HydrologyMode.FLAT, HydrologyMode.REALISTIC)) {
			var preset = TestContexts.preset().forNewWorld();
			preset.rivers().hydrologyMode = mode;
			var settings = preset.terrain().stratovolcano;
			settings.chance = settings.oceanicChance = settings.activeCraterChance = 1;
			var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 2, 2, false, null);
			try {
				var map = context.generator.getHeightmap();
				var field = map.volcanoes();
				Vent vent = field.liveNear(0, 0, 20000);
				assertNotNull(vent);
				int x = vent.x(), z = vent.z();
				var pool = field.calderas().plan(vent, () -> CalderaPool.prove(vent, -64, 320, 63,
					(a, b) -> Math.abs(a - x) <= 8 && Math.abs(b - z) <= 8 ? 150 : 178));
				assertNotNull(pool);
				assertTrue(pool.conduit.molten(pool.conduit.column(x, z), 0, -20, 0));
				var centre = new BlockPos(x, -20, z);
				var where = new ChunkPos(centre);
				var left = new BuriedTreasurePiece(centre.west(90));
				var right = new BuriedTreasurePiece(centre.east(90));
				var gap = new PiecesContainer(List.of(left, right));
				var cut = new PiecesContainer(List.of(left, new BuriedTreasurePiece(centre)));
				for (var key : List.of(BuiltinStructures.TRIAL_CHAMBERS, BuiltinStructures.ANCIENT_CITY,
						BuiltinStructures.STRONGHOLD, BuiltinStructures.MINESHAFT, BuiltinStructures.BASTION_REMNANT)) {
					var type = registry.getOrThrow(key).value();
					assertTrue(VolcanoCaldera.intersects(map, height, new StructureStart(type, where, 0, cut)));
					assertFalse(VolcanoCaldera.intersects(map, height, new StructureStart(type, where, 0, gap)));
				}
			} finally {
				context.close();
			}
		}
	}

	@Test
	void maximumFootprintFindsTheOneBlockSaddleBeyondTheFirst320Blocks() {
		Vent vent = new Vent(-1427, 322, 13, 3200 * 2.5F * 1.16F * 0.052F);
		CalderaPool pool = CalderaPool.prove(vent, -64, 256, 63, (x, z) -> {
			int dx = x - vent.x(), dz = z - vent.z();
			if (dx * dx + dz * dz <= 420 * 420) return 96;
			return dz == 0 && dx > 420 ? 116 : 165;
		});
		assertNotNull(pool);
		assertEquals(116, pool.spill);
		assertEquals(107, pool.level);
		assertEquals(11, pool.depth(vent.x() + 420, vent.z()));
		assertTrue(pool.depth(vent.x() + 421, vent.z()) < 0);
	}

	@Test
	void onlyNewLiveFloorsChangeAndRefusePlantsAcrossChunks() {
		TestContexts.bootstrapMinecraft();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		int x = -33289, centre = -20076;
		for (int rules : new int[] {WorldRules.BEACH_TURF, WorldRules.STRATOVOLCANOES, WorldRules.CRATER_FLOOR}) {
			for (boolean live : new boolean[] {true, false}) {
				var preset = TestContexts.withRules(TestContexts.preset().forNewWorld(), rules);
				preset.world().properties.worldHeight = 1216;
				preset.terrain().stratovolcano.enabled = true;
				preset.terrain().stratovolcano.activeCraterChance = live ? 1 : 0;
				var context = GeneratorContext.makeCached(preset, TestContexts.noise(preset), 42, 3, 2, false, null);
				try {
					var map = context.generator.getHeightmap();
					var height = LevelHeightAccessor.create(-64, 1280);
					var cell = new Cell();
					var field = map.volcanoes();
					var vent = field == null ? null : field.liveNear(x, centre, 0);
					VolcanoCaldera.build(context, new ProtoChunk(new ChunkPos(x >> 4, centre >> 4), UpgradeData.EMPTY, height, biomes, null));
					var pool = vent == null ? null : field.calderas().plan(vent, () -> { throw new AssertionError(); });
					int z = pool == null ? centre : pool.mouthZ;
					int bare = 0, turf = 0, lava = 0;
					for (int cx = (x - 160) >> 4; cx <= (x + 160) >> 4; cx++) {
						var chunk = new ProtoChunk(new ChunkPos(cx, z >> 4), UpgradeData.EMPTY, height, biomes, null);
						var row = new BlockPos[16];
						for (int i = 0; i < row.length; i++) {
							int column = cx * 16 + i;
							map.applyTerrain(cell.reset(), column, z);
							row[i] = new BlockPos(column, context.levels.scale(cell.height), z);
							chunk.setBlockState(row[i], Blocks.GRASS_BLOCK.defaultBlockState(), false);
							chunk.setBlockState(row[i].south(), Blocks.STONE.defaultBlockState(), false);
						}
						VolcanoCaldera.build(context, chunk);
						for (var pos : row) {
							if (pool != null && (pool.depth(pos.getX(), z) != 0 || pool.depth(pos.getX(), z + 1) != 0)) {
								if (pool.depth(pos.getX(), z) > 0 && chunk.getBlockState(pos.atY(pool.level)).is(Blocks.LAVA)) lava++;
								continue;
							}
							assertTrue(chunk.getBlockState(pos.south()).is(Blocks.STONE));
							boolean changed = !chunk.getBlockState(pos).is(Blocks.GRASS_BLOCK);
							if (changed) bare++;
							else turf++;
							assertEquals(changed, FluvialFeatureGuard.refusesPlant(context, Blocks.AZALEA.defaultBlockState(), pos.above()));
							assertEquals(changed, FluvialFeatureGuard.refuses(context, Feature.TREE, null, pos.above()));
							assertFalse(FluvialFeatureGuard.refusesPlant(context, Blocks.STONE.defaultBlockState(), pos.above()));
						}
					}
					assertTrue(turf > 0);
					assertEquals(live && rules >= WorldRules.STRATOVOLCANOES, lava > 0);
					assertEquals(live && rules >= WorldRules.CRATER_FLOOR, bare > 0);
				} finally {
					context.close();
				}
			}
		}
	}

	@Test
	void theCinderBeltThinsUnevenlyAndLeavesOnlySingleTufts() {
		TestContexts.bootstrapMinecraft();
		var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		var vent = new Vent(0, 0, 13, 64);
		IntBinaryOperator ground = (x, z) -> {
			int d = Math.max(Math.abs(x), Math.abs(z));
			// The saddle stays at 140 to the west. Only the east slope climbs away from it.
			return d <= 10 ? 100 : d < 40 ? 128 : 140 + Math.max(0, x - 40);
		};
		var pool = CalderaPool.prove(vent, 0, 200, 63, ground, true);
		assertNotNull(pool);
		assertEquals(140, pool.spill);
		int earth = 0, grass = 0, shortEdge = 0, longEdge = 0;
		// Measure the entire perimeter. A single face can lie in the same broad patch.
		for (int cz = -4; cz < 4; cz++) {
			for (int cx = -4; cx < 4; cx++) {
				if (cx >= -2 && cx < 2 && cz >= -2 && cz < 2) continue;
				var chunk = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, LevelHeightAccessor.create(0, 208), biomes, null);
				var flank = new ProtoChunk(chunk.getPos(), UpgradeData.EMPTY, chunk, biomes, null);
				for (int x = cx * 16; x < cx * 16 + 16; x++) {
					for (int z = cz * 16; z < cz * 16 + 16; z++) {
						var pos = new BlockPos(x, ground.applyAsInt(x, z), z);
						chunk.setBlockState(pos, Blocks.GRASS_BLOCK.defaultBlockState(), false);
						flank.setBlockState(pos, ((x & 1) == 0 ? Blocks.GRAVEL : Blocks.COARSE_DIRT).defaultBlockState(), false);
					}
				}
				VolcanoCaldera.place(pool, chunk);
				VolcanoCaldera.place(pool, flank);
				for (int x = cx * 16; x < cx * 16 + 16; x++) {
					for (int z = cz * 16; z < cz * 16 + 16; z++) {
						var pos = new BlockPos(x, ground.applyAsInt(x, z), z);
						var top = chunk.getBlockState(pos);
						assertEquals(pool.cover.bare(x, z), !top.is(Blocks.GRASS_BLOCK));
						int d = Math.max(Math.abs(x), Math.abs(z));
						if (d >= 40) {
							assertTrue(flank.getBlockState(pos).is((x & 1) == 0 ? Blocks.GRAVEL : Blocks.COARSE_DIRT));
							assertTrue(flank.getBlockState(pos.above()).isAir());
						}
						if (d < 40) assertFalse(top.is(Blocks.GRASS_BLOCK) || top.is(Blocks.COARSE_DIRT));
						if (d < 48 && top.is(Blocks.GRASS_BLOCK)) shortEdge++;
						if (d >= 52 && !top.is(Blocks.GRASS_BLOCK)) longEdge++;
						if (top.is(Blocks.COARSE_DIRT)) earth++;
						if (chunk.getBlockState(pos.above()).is(Blocks.SHORT_GRASS)) {
							assertTrue(top.is(Blocks.COARSE_DIRT));
							grass++;
						}
					}
				}
			}
		}
		assertTrue(earth > grass && grass > 0);
		assertTrue(shortEdge > 0 && longEdge > 0);
	}

	@Test
	void aBrokenRimHasNoPool() {
		Vent vent = new Vent(0, 0, 13, 19);
		assertNull(CalderaPool.prove(vent, 0, 160, 63,
			(x, z) -> x * x + z * z <= 144 || z == 0 && x > 12 ? 101 : 130));
	}

	@Test
	void fourEmptyChunksContainTheLavaEvenAcrossTheCornerAndOverACave() {
		TestContexts.bootstrapMinecraft();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		Vent vent = new Vent(0, 0, 13, 19);
		CalderaPool pool = CalderaPool.prove(vent, 0, 160, 63, (x, z) -> x * x + z * z <= 144 ? 101 : 130);
		assertNotNull(pool);
		ProtoChunk[] chunks = new ProtoChunk[4];
		for (int i = 3; i >= 0; i--) {
			var where = new ChunkPos((i & 1) - 1, (i >> 1) - 1);
			chunks[i] = new ProtoChunk(where, UpgradeData.EMPTY, LevelHeightAccessor.create(0, 160), biomes, null);
			VolcanoCaldera.place(pool, chunks[i]);
		}
		var pos = new BlockPos.MutableBlockPos();
		assertTrue(at(chunks, pos.set(0, pool.level, 0)).is(Blocks.LAVA));
		assertTrue(at(chunks, pos.set(0, pool.floor, 0)).is(Blocks.LAVA));
		int plates = 0, fissures = 0, pipe = 0, chamber = 0;
		var neighbours = Direction.values();
		for (int z = -16; z < 16; z++) {
			for (int x = -16; x < 16; x++) {
				var chunk = chunks[index(x, z)];
				var mask = chunk.getOrCreateCarvingMask(GenerationStep.Carving.AIR);
				for (int y = 0; y < 160; y++) {
					var state = chunk.getBlockState(pos.set(x, y, z));
					assertEquals(!state.isAir(), pool.intersects(new BoundingBox(x, y, z, x, y, z)));
					if (state.isAir()) continue;
					assertTrue(mask.get(x & 15, y, z & 15));
					if (!state.is(Blocks.LAVA)) {
						if (y == pool.level && pool.depth(x, z) > 0) {
							plates++;
							if (state.is(Blocks.MAGMA_BLOCK) && at(chunks, pos.above()).isAir()) fissures++;
						}
						continue;
					}
					if (y == 60) pipe++;
					if (y == 21) chamber++;
					for (var side : neighbours) {
						if (side == Direction.UP && y == pool.level) continue;
						var near = at(chunks, pos.set(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ()));
						assertTrue(near.is(Blocks.LAVA) || near.blocksMotion(), () -> "lava can leave through " + pos);
					}
				}
			}
		}
		int wet = 0;
		for (int z = -12; z <= 12; z++) {
			for (int x = -12; x <= 12; x++) if (pool.depth(x, z) > 0) wet++;
		}
		assertTrue(plates >= .60 * wet && plates <= .75 * wet);
		assertTrue(fissures > 0);
		assertTrue(pipe > 0 && chamber > pipe);
	}

	private static int index(int x, int z) {
		return (x >> 4) + 1 + 2 * ((z >> 4) + 1);
	}

	private static BlockState at(ProtoChunk[] chunks, BlockPos pos) {
		return chunks[index(pos.getX(), pos.getZ())].getBlockState(pos);
	}
}
