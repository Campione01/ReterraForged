package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealIslandFixture;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockSample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;

/**
 * The carver shield on the real island: every chunk around its water, built from the tile heights with its water placed, then cut
 * by carver-shaped spheres through a carving mask that holds the shield. With the shield no water is lost or leaks and no kept
 * surface changes, while the walls away from the water are cut as without it; without the shield the same spheres break the water.
 * The shield is the same from cached tiles and from the uncached path, and it leaves cells the reader does not own open. Which dry
 * surfaces it keeps is worked out here from the reader directly, by position: read far above every level, the nearest channel's
 * bank zone (BANK), a floodplain, or a column within the lake shore reach of water.
 */
class RealIslandCarverShieldTest {
	static final int HEIGHT = 256;
	static BlockState stone;
	static MappedRegistry<Biome> biomes;
	static BiomeManager manager;

	@BeforeAll
	static void setUp() {
		RealIslandFixture.get();
		stone = Blocks.STONE.defaultBlockState();
		var vanilla = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		biomes = new MappedRegistry<>(Registries.BIOME, Lifecycle.stable());
		Holder<Biome> plains = biomes.register(Biomes.PLAINS, vanilla.getOrThrow(Biomes.PLAINS).value(), RegistrationInfo.BUILT_IN);
		biomes.freeze();
		manager = new BiomeManager((x, y, z) -> plains, 0L);
	}

	static final class World {
		final Map<Long, ProtoChunk> chunks = new HashMap<>();
		final Map<Long, WaterPlan> plans = new HashMap<>();
		final Map<Long, FluvialCarverShield> shields = new HashMap<>();
		final Map<Long, byte[]> landforms = new HashMap<>();
		final Map<Long, int[]> grounds = new HashMap<>();
		final Map<Long, boolean[]> kept = new HashMap<>();

		byte landform(long key, int x, int z) {
			return this.landforms.get(key)[WaterPlan.column(x, z)];
		}

		boolean kept(long key, int x, int z) {
			return this.kept.get(key)[WaterPlan.column(x, z)];
		}
	}

	/** The chunks as the surface stage leaves them: stone to the floor, the sea below its level, the planned water placed. */
	static World build(RealIslandFixture f, Set<Long> wanted) {
		World world = new World();
		GeneratorContext context = f.context();
		try {
			for (long key : wanted) {
				ChunkPos pos = new ChunkPos(key);
				ProtoChunk chunk = new ProtoChunk(pos, UpgradeData.EMPTY, LevelHeightAccessor.create(0, HEIGHT), biomes, null);
				BlockPos.MutableBlockPos block = new BlockPos.MutableBlockPos();
				Cell cell = new Cell();
				byte[] landforms = new byte[WaterPlan.COLUMNS];
				boolean[] kept = new boolean[WaterPlan.COLUMNS];
				BlockSample high = new BlockSample();
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					int x = pos.getMinBlockX() + column % 16, z = pos.getMinBlockZ() + column / 16;
					context.lookup.applyCell(cell.reset(), x, z, true, false);
					landforms[column] = cell.fluvialLandform;
					f.reader.sample(x, z, 1.0e6, high);
					// Keep this oracle independent of the overlay's translation table.
					kept[column] = high.owned && (high.landform == BlockSample.BANK || high.landform == BlockSample.FLOODPLAIN
						|| high.landform == BlockSample.DEPOSIT || high.distanceToWater < new ReadParameters().lakeShoreReach);
					int floor = f.levels.scale(cell.height);
					for (int y = 0; y < Math.max(floor + 1, f.levels.waterLevel); y++) {
						chunk.setBlockState(block.set(x, y, z), y <= floor ? stone : Blocks.WATER.defaultBlockState(), false);
					}
				}
				world.chunks.put(key, chunk);
				world.landforms.put(key, landforms);
				world.kept.put(key, kept);
				world.plans.put(key, FluvialWaterPlacement.plan(context, pos.getMinBlockX(), pos.getMinBlockZ()));
			}
			for (ProtoChunk chunk : world.chunks.values()) {
				FluvialWaterPlacement.place(chunk, manager, context, stone);
			}
			for (Map.Entry<Long, ProtoChunk> entry : world.chunks.entrySet()) {
				int[] ground = new int[WaterPlan.COLUMNS];
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					ground[column] = top(entry.getValue(), entry.getValue().getPos().getMinBlockX() + column % 16, entry.getValue().getPos().getMinBlockZ() + column / 16);
				}
				world.grounds.put(entry.getKey(), ground);
				world.shields.put(entry.getKey(), FluvialCarverShield.forChunk(entry.getValue(), context));
			}
		} finally {
			context.close();
		}
		return world;
	}

	static int top(ProtoChunk chunk, int x, int z) {
		return chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
	}

	/** Carver-shaped spheres (local x, y, z, radius) around the tops of random columns, drawn before anything is cut. */
	static Map<Long, List<int[]>> spheres(World world) {
		Map<Long, List<int[]>> spheres = new HashMap<>();
		for (Map.Entry<Long, ProtoChunk> entry : world.chunks.entrySet()) {
			ProtoChunk chunk = entry.getValue();
			WaterPlan plan = world.plans.get(entry.getKey());
			Random random = new Random(entry.getKey());
			List<int[]> list = new ArrayList<>();
			for (int i = 0; i < 24; i++) {
				int cx = random.nextInt(16), cz = random.nextInt(16);
				int column = WaterPlan.column(cx, cz);
				int surface = plan.hasWater(column) ? plan.waterTop(column) : top(chunk, chunk.getPos().getMinBlockX() + cx, chunk.getPos().getMinBlockZ() + cz);
				list.add(new int[] { cx, surface - random.nextInt(7), cz, 2 + random.nextInt(3) });
			}
			spheres.put(entry.getKey(), list);
		}
		return spheres;
	}

	/** Cuts the spheres as a carver does, through the chunk's carving mask; returns the blocks cut, by [open wall above the sea band, other]. */
	static int[] carve(World world, Map<Long, List<int[]>> spheres, boolean shielded, int seaTop) {
		int[] cut = new int[2];
		BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
		BlockState air = Blocks.CAVE_AIR.defaultBlockState();
		for (Map.Entry<Long, ProtoChunk> entry : world.chunks.entrySet()) {
			ProtoChunk chunk = entry.getValue();
			int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
			CarvingMask mask = new CarvingMask(HEIGHT, 0);
			FluvialCarverShield shield = world.shields.get(entry.getKey());
			if (shielded && shield != null) {
				mask.setAdditionalMask(FluvialCarverShield.compose((x, y, z) -> false, shield));
			}
			for (int[] sphere : spheres.get(entry.getKey())) {
				int cx = sphere[0], cy = sphere[1], cz = sphere[2], r = sphere[3];
				for (int x = Math.max(0, cx - r); x <= Math.min(15, cx + r); x++) {
					for (int z = Math.max(0, cz - r); z <= Math.min(15, cz + r); z++) {
						for (int y = Math.max(1, cy - r); y <= Math.min(HEIGHT - 1, cy + r); y++) {
							int dx = x - cx, dy = y - cy, dz = z - cz;
							if (dx * dx + dy * dy + dz * dz > r * r || mask.get(x, y, z)) {
								continue;
							}
							mask.set(x, y, z);
							if (!chunk.getBlockState(pos.set(minX + x, y, minZ + z)).isAir()) {
								chunk.setBlockState(pos, air, false);
								boolean wall = world.landform(entry.getKey(), x, z) == FluvialLandform.WALL && world.grounds.get(entry.getKey())[WaterPlan.column(x, z)] > seaTop
								&& !world.kept(entry.getKey(), x, z);
								cut[wall ? 0 : 1]++;
							}
						}
					}
				}
			}
		}
		return cut;
	}

	/** Water blocks of the plan that are gone, and leaking water blocks at or above sea level. */
	static int[] damage(World world, RealIslandFixture f, List<String> problems) {
		int lost = 0, leaks = 0;
		for (Map.Entry<Long, ProtoChunk> entry : world.chunks.entrySet()) {
			ProtoChunk chunk = entry.getValue();
			WaterPlan plan = world.plans.get(entry.getKey());
			for (int column = 0; column < WaterPlan.COLUMNS; column++) {
				int x = plan.minBlockX() + column % 16, z = plan.minBlockZ() + column / 16;
				for (int y = f.levels.waterLevel; y < HEIGHT; y++) {
					BlockState state = chunk.getBlockState(new BlockPos(x, y, z));
					if (plan.hasWater(column) && y > plan.bed(column) && y <= plan.waterTop(column) && !state.is(Blocks.WATER) && !state.is(stone.getBlock())) {
						lost++;
					}
					if (state.is(Blocks.WATER)) {
						leaks += FluvialWaterPlacementTest.countLeaks(world.chunks, world.plans, x, y, z, problems);
					}
				}
			}
		}
		return new int[] { lost, leaks };
	}

	@Test
	void carversStayOutOfTheRealLandformsAndStillCutTheWalls() {
		RealIslandFixture f = RealIslandFixture.get();
		BlockSample sample = new BlockSample();
		Set<Long> wanted = new LinkedHashSet<>();
		for (int z = f.box[1]; z <= f.box[3]; z += 4) {
			for (int x = f.box[0]; x <= f.box[2]; x += 4) {
				f.reader.sample(x, z, 200.0, sample);
				if (sample.owned && (sample.landform == BlockSample.CHANNEL || sample.landform == BlockSample.LAKE)) {
					for (int dz = -1; dz <= 1; dz++) {
						for (int dx = -1; dx <= 1; dx++) {
							wanted.add(ChunkPos.asLong((x >> 4) + dx, (z >> 4) + dz));
						}
					}
				}
			}
		}
		// Chunks across the edge of ownership along the island's middle row, so unowned columns meet owned ones.
		int edges = 0;
		for (int cx = (f.box[0] - 1024) >> 4, cz = ((f.box[1] + f.box[3]) / 2) >> 4; cx <= (f.box[2] + 1024) >> 4; cx++) {
			int owned = 0;
			for (int i = 0; i < 256; i += 7) {
				f.reader.sample((cx << 4) + i % 16, (cz << 4) + i / 16, 200.0, sample);
				owned += sample.owned ? 1 : 0;
			}
			if (owned > 0 && owned < 37 && wanted.add(ChunkPos.asLong(cx, cz))) {
				edges++;
			}
		}
		assertTrue(edges > 0, "no chunk on the edge of ownership");
		World shielded = build(f, wanted);
		World bare = build(f, wanted);

		// The reader decides ownership; the landform is the cell's, as the chunk was built from it.
		int[] closedBy = new int[4];
		int unowned = 0, openWalls = 0, keptWalls = 0, groundChecked = 0;
		List<String> problems = new ArrayList<>();
		GeneratorContext uncached = f.context();
		int compared = 0;
		try {
			for (Map.Entry<Long, ProtoChunk> entry : shielded.chunks.entrySet()) {
				ProtoChunk chunk = entry.getValue();
				int minX = chunk.getPos().getMinBlockX(), minZ = chunk.getPos().getMinBlockZ();
				FluvialCarverShield shield = shielded.shields.get(entry.getKey());
				FluvialCarverShield fromUncached = FluvialCarverShield.plan(uncached, minX, minZ, (x, z) -> top(chunk, minX + x, minZ + z), uncached.fluvialOverlay()::owns,
					FluvialCarverShield.surfaces(uncached.fluvialOverlay()));
				assertEquals(shield != null, fromUncached.closesAnything(), "chunk " + chunk.getPos());
				if (shield != null) {
					assertEquals(shield, fromUncached, () -> "cached tiles and the uncached path, chunk " + chunk.getPos() + ": " + differences(shield, fromUncached));
					compared++;
				}
				WaterPlan plan = shielded.plans.get(entry.getKey());
				for (int column = 0; column < WaterPlan.COLUMNS; column++) {
					int x = minX + column % 16, z = minZ + column / 16;
					f.reader.sample(x, z, 200.0, sample);
					byte landform = shielded.landform(entry.getKey(), column % 16, column / 16);
					int bottom = shield == null ? FluvialCarverShield.OPEN : shield.bottom(column);
					int ground = top(chunk, x, z);
					String where = x + "," + z + " (landform " + landform + ", owned " + sample.owned + ")";
					if (!sample.owned) {
						unowned++;
						if (bottom != FluvialCarverShield.OPEN) {
							problems.add("closed outside ownership at " + where);
						}
					} else if (plan.hasWater(column)) {
						closedBy[0]++;
						if (bottom > plan.bed(column) - FluvialCarverShield.MARGIN) {
							problems.add("wetted column open above " + (plan.bed(column) - FluvialCarverShield.MARGIN) + " at " + where);
						}
					} else if (plan.hasSeal(column)) {
						closedBy[1]++;
						if (bottom > plan.sealBottom(column) - 1 - FluvialCarverShield.MARGIN) {
							problems.add("column beside water open above its neighbour's bed margin at " + where);
						}
					} else {
						boolean surface = shielded.kept(entry.getKey(), column % 16, column / 16);
						boolean kept = ground > f.levels.waterY ? surface : ground == f.levels.waterY;
						int expected = kept ? ground - FluvialCarverShield.MARGIN : FluvialCarverShield.OPEN;
						if (kept) {
							closedBy[ground > f.levels.waterY ? 2 : 3]++;
						} else {
							openWalls += landform == FluvialLandform.WALL ? 1 : 0;
						}
						if (kept && ground > f.levels.waterY && landform == FluvialLandform.WALL) {
							keptWalls++;
						}
						if (bottom != expected) {
							problems.add("dry column closed from " + bottom + ", expected " + expected + ", ground " + ground + " at " + where);
						}
						if (highestSolid(chunk, x, z) != ground) {
							problems.add("the heightmap's ground " + ground + " is not the top solid block " + highestSolid(chunk, x, z) + " at " + where);
						}
						groundChecked++;
					}
				}
			}
		} finally {
			uncached.close();
		}
		assertTrue(problems.isEmpty(), problems.size() + " problems, first: " + problems.subList(0, Math.min(10, problems.size())));

		Map<Long, List<int[]>> spheres = spheres(shielded);
		int[] cutShielded = carve(shielded, spheres, true, f.levels.waterY);
		int[] cutBare = carve(bare, spheres, false, f.levels.waterY);
		List<String> shieldedProblems = new ArrayList<>();
		int[] damageShielded = damage(shielded, f, shieldedProblems);
		int[] damageBare = damage(bare, f, new ArrayList<>());
		System.out.printf("[carvers] real island: %d chunks, %d shields compared tile vs uncached; columns closed as wetted %d, beside water %d, floodplain/bank surface %d, owned ground at the sea's top block %d (ground checked %d); open walls %d, walls kept within reach of water %d, unowned %d (edge chunks %d)%n",
			shielded.chunks.size(), compared, closedBy[0], closedBy[1], closedBy[2], closedBy[3], groundChecked, openWalls, keptWalls, unowned, edges);
		System.out.printf("[carvers] spheres with the shield: cut %d blocks of walls above the sea band, %d others; water lost %d, leaks %d. Without: cut %d such wall blocks, %d others; water lost %d, leaks %d%n",
			cutShielded[0], cutShielded[1], damageShielded[0], damageShielded[1], cutBare[0], cutBare[1], damageBare[0], damageBare[1]);
		assertTrue(compared > 0 && closedBy[0] > 0 && closedBy[1] > 0 && closedBy[2] > 0 && closedBy[3] > 0 && openWalls > 0 && unowned > 0, "the island misses a kind of column");
		assertEquals(0, damageShielded[0], "water lost with the shield");
		assertEquals(0, damageShielded[1], "leaks with the shield, first: " + shieldedProblems.subList(0, Math.min(10, shieldedProblems.size())));
		assertTrue(damageBare[0] > 0 && damageBare[1] > 0, "the spheres do not reach the water, so the check proves nothing");
		assertEquals(cutBare[0], cutShielded[0], "the walls the shield leaves open above the sea band are cut as without the shield");
	}

	static String differences(FluvialCarverShield a, FluvialCarverShield b) {
		StringBuilder text = new StringBuilder();
		for (int column = 0; column < WaterPlan.COLUMNS; column++) {
			if (a.bottom(column) != b.bottom(column)) {
				text.append(column % 16).append(',').append(column / 16).append(": ").append(a.bottom(column)).append(" vs ").append(b.bottom(column)).append("; ");
			}
		}
		return text.toString();
	}

	static int highestSolid(ProtoChunk chunk, int x, int z) {
		for (int y = HEIGHT - 1; y >= 0; y--) {
			BlockState state = chunk.getBlockState(new BlockPos(x, y, z));
			if (!state.isAir() && state.getFluidState().isEmpty()) {
				return y;
			}
		}
		return -1;
	}
}
