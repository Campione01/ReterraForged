package raccoonman.reterraforged.world.worldgen.surface;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField.Vent;

// Follows surface/VolcanoCalderaBuilder.java at fc15ee3b86, MIT, FreeTerraForged Contributors.
/** Places just this chunk's share of the proven pool, after the surface rules and erosion. */
public final class VolcanoCaldera {
	private final ChunkAccess chunk;
	private final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
	@Nullable private CarvingMask mask;

	private VolcanoCaldera(ChunkAccess chunk) {
		this.chunk = chunk;
	}

	public static void build(@Nullable GeneratorContext context, ChunkAccess chunk) {
		if (context == null) return;
		var map = context.generator.getHeightmap();
		var field = map.volcanoes();
		if (field == null) return;
		var where = chunk.getPos();
		var vent = map.levels().craterFloor ? field.calderas().nearby(field, where.getMiddleBlockX(), where.getMiddleBlockZ())
			: field.liveNear(where.getMinBlockX() + 8, where.getMinBlockZ() + 8, 16);
		if (vent == null) return;
		CalderaPool pool = plan(map, chunk, vent);
		if (pool != null) place(pool, chunk);
	}

	/** A proposed village piece uses the same spill proof as the final start. */
	public static boolean intersects(Heightmap map, LevelHeightAccessor height, BoundingBox box) {
		var field = map.volcanoes();
		return field != null && field.anyLiveNear(box.minX(), box.minZ(), box.maxX(), box.maxZ(), vent -> {
			CalderaPool pool = plan(map, height, vent);
			return pool != null && pool.intersects(box);
		});
	}

	/** Check final piece boxes against the same spill proof used by surface placement. */
	public static boolean intersects(Heightmap map, LevelHeightAccessor height, StructureStart start) {
		var field = map.volcanoes();
		if (field == null) return false;
		var box = start.getBoundingBox();
		return field.anyLiveNear(box.minX(), box.minZ(), box.maxX(), box.maxZ(), vent -> {
			CalderaPool pool = plan(map, height, vent);
			if (pool == null) return false;
			for (var piece : start.getPieces()) {
				if (pool.intersects(piece.getBoundingBox())) return true;
			}
			return false;
		});
	}

	@Nullable
	private static CalderaPool plan(Heightmap map, LevelHeightAccessor height, Vent vent) {
		return plan(map, height.getMinBuildHeight(), height.getMaxBuildHeight(), vent);
	}

	@Nullable
	private static CalderaPool plan(Heightmap map, int bottom, int top, Vent vent) {
		return map.volcanoes().calderas().plan(vent, () -> {
			Cell cell = new Cell();
			return CalderaPool.prove(vent, bottom, top, map.levels().waterLevel, (x, z) -> {
				map.applyTerrain(cell.reset(), x, z);
				return map.levels().scale(cell.height);
			}, map.levels().craterFloor);
		});
	}

	/** Whether a plant at the given block would stand on the live floor or its fringe, including after a chunk reload. */
	public static boolean bare(GeneratorContext context, int x, int y, int z) {
		var cover = cover(context, x, y, z);
		return cover != null && cover.bare(x, z);
	}

	public static boolean floor(GeneratorContext context, int x, int y, int z) {
		var cover = cover(context, x, y, z);
		return cover != null && cover.floor(x, z);
	}

	@Nullable
	private static CraterFloor cover(GeneratorContext context, int x, int y, int z) {
		if (!context.levels.craterFloor) return null;
		var map = context.generator.getHeightmap();
		var field = map.volcanoes();
		if (field == null) return null;
		var vent = field.calderas().nearby(field, x, z);
		if (vent == null) return null;
		var world = context.preset.world().properties;
		var pool = plan(map, -world.worldDepth, WorldHeight.get(world), vent);
		return pool != null && y >= pool.floor ? pool.cover : null;
	}

	static void place(CalderaPool pool, ChunkAccess chunk) {
		var writer = new VolcanoCaldera(chunk);
		int x0 = chunk.getPos().getMinBlockX();
		int z0 = chunk.getPos().getMinBlockZ();
		for (int z = z0; z < z0 + 16; z++) {
			for (int x = x0; x < x0 + 16; x++) {
				int depth = pool.depth(x, z);
				if (depth != 0) writer.bowl(pool, x, z, depth);
				// The last dry lining block can have untouched soil above it.
				if (depth <= 0 && pool.cover != null) pool.cover.place(chunk, writer.pos, x, z);
				int column = pool.conduit.column(x, z);
				if (column >= 0) writer.pipe(pool, x, z, column);
			}
		}
	}

	private void bowl(CalderaPool pool, int x, int z, int depth) {
		int dx = x - pool.mouthX, dz = z - pool.mouthZ;
		int bed = pool.level - depth - (depth < 0 ? 1 : 0);
		double glass = LavaCrust.field(pool.seed + 3, dx / 6.0, dz / 6.0);
		Block rock = glass > 0.3 ? Blocks.OBSIDIAN : glass < -0.4 ? Blocks.BLACKSTONE : Blocks.BASALT;
		for (int y = pool.floor - 3; y <= bed; y++) {
			put(x, y, z, rock);
		}
		if (depth < 0) {
			int lip = pool.splashTop(dx, dz, depth, glass);
			Block crust = glass > 0 ? Blocks.BASALT : Blocks.BLACKSTONE;
			for (int y = bed; y <= lip; y++) put(x, y, z, crust);
			return;
		}
		int rise = pool.crust.rise(pool, dx, dz);
		int top = pool.level + Math.max(0, rise);
		int keel = rise < 0 ? pool.level + 1 : Math.max(bed + 1, pool.level - rise);
		for (int y = bed + 1; y <= top; y++) {
			Block block = Blocks.LAVA;
			if (y >= keel) {
				if (y == keel) block = rise == 0 || glass <= 0.15 ? Blocks.MAGMA_BLOCK : Blocks.OBSIDIAN;
				else block = y > pool.level ? Blocks.SMOOTH_BASALT : rock;
			}
			put(x, y, z, block);
		}
		// Density interpolation may bridge a narrow molten opening. Clear only inside the pool.
		int highest = this.chunk.getHeight(Types.WORLD_SURFACE_WG, x, z);
		for (int y = Math.min(highest, pool.spill - 1); y > top; y--) {
			this.chunk.setBlockState(this.pos.set(x, y, z), Blocks.AIR.defaultBlockState(), false);
		}
	}

	private void pipe(CalderaPool pool, int x, int z, int column) {
		MagmaConduit pipe = pool.conduit;
		int dx = x - pool.mouthX, dz = z - pool.mouthZ;
		int top = pipe.top(column);
		for (int y = pipe.bottom; y <= top; y++) {
			if (pipe.molten(column, dx, y, dz)) {
				put(x, y, z, Blocks.LAVA);
			} else if (pipe.mantle(dx, y, dz)) {
				put(x, y, z, Blocks.OBSIDIAN);
			}
		}
	}

	private void put(int x, int y, int z, Block block) {
		this.chunk.setBlockState(this.pos.set(x, y, z), block.defaultBlockState(), false);
		// A carver sees exactly the material already placed, even without a river overlay.
		if (this.mask == null && this.chunk instanceof ProtoChunk proto) {
			this.mask = proto.getOrCreateCarvingMask(GenerationStep.Carving.AIR);
		}
		if (this.mask != null) this.mask.set(x & 15, y, z & 15);
	}
}
