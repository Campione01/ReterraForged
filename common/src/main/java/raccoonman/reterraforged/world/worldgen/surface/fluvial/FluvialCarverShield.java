package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.Arrays;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.CarvingMask;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.WorldLookup;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialWaterPlanner.ColumnSampler;

/**
 * Keeps the carvers out of one chunk's fluvial landforms. It is the carving mask's additional predicate: a carver skips every
 * position it answers true for, as the game skips positions near old chunks. Each column is closed from a bottom block up:
 * <ul>
 * <li>a wetted column (water as {@link WaterSurfaceResolver} reads it) from {@link #MARGIN} below its bed;</li>
 * <li>a column beside a wetted one (the read layer's bank zone) from {@link #MARGIN} below the lowest neighbouring bed, so no void
 * can open into the water from the side;</li>
 * <li>a dry column whose ground stands above the sea's top water block and whose surface the overlay keeps
 * ({@link FluvialOverlay#keepsSurface}: its nearest channel's bank zone, a floodplain or a lake shore) from {@link #MARGIN} below
 * that ground, so tunnels that the valley's lowering brought near the surface stay buried;</li>
 * <li>an owned dry column whose ground is the sea's top water block likewise, whatever its landform: there the read layer tells
 * land from its SEA by fractions of a block, which the cached and the uncached heights do not share, so the decision rests on the
 * chunk's ground and on ownership, which depends on the position alone.</li>
 * </ul>
 * Everything else stays open to the carvers: valley walls above sea level away from the water, the sea floor, and cells the
 * overlay does not own.
 *
 * The overlay part comes from the same 18 x 18 halo the water planner reads. The beds are values the overlay sets absolutely, the
 * same on the cached and the uncached path. A dry column's landform is not (the overlay's compose reads it at the cell's height,
 * which the tile filters change), so the shield never reads it: whether it keeps a dry column's surface depends on the position
 * alone, its ground on the chunk's own ground and ownership on the position. The shield is therefore the same in every cache
 * state by construction; RealIslandCacheMatrixTest holds it there.
 */
public final class FluvialCarverShield implements CarvingMask.Mask {
	/**
	 * Blocks kept closed below a column's top block. The deepest loose layer (sand, gravel) the surface stage lays on banks and beds
	 * is five blocks, so the block that carries it must stay too.
	 */
	public static final int MARGIN = 5;
	/** The bottom of a column the shield leaves open. */
	public static final int OPEN = Integer.MAX_VALUE;
	private static final int SIZE = WaterPlan.CHUNK_SIZE;
	private static final int HALO = FluvialWaterPlanner.HALO_SIZE;
	private static final int DRY = Integer.MAX_VALUE;

	private final int[] bottom;

	private FluvialCarverShield(int[] bottom) {
		this.bottom = bottom;
	}

	/** The top solid block of a column of the chunk, at local coordinates. */
	@FunctionalInterface
	public interface Ground {
		int top(int localX, int localZ);
	}

	/** Whether the overlay owns a block column (FluvialOverlay.owns). */
	@FunctionalInterface
	public interface Ownership {
		boolean owns(int blockX, int blockZ);
	}

	/** Whether the shield keeps the ground of a dry block column (FluvialOverlay.keepsSurface). */
	@FunctionalInterface
	public interface Surfaces {
		boolean keeps(int blockX, int blockZ);
	}

	/** The overlay's answer, with one scratch for the calls of one shield. */
	public static Surfaces surfaces(FluvialOverlay overlay) {
		Object scratch = overlay.newScratch();
		return (x, z) -> overlay.keepsSurface(x, z, scratch);
	}

	/**
	 * The shield of a chunk at the carver stage, or null when it closes nothing: then the caller leaves the carving mask alone.
	 * Returns at once, before any lookup, without an overlay (REALISTIC off) or when the overlay owns nothing near the chunk's halo.
	 */
	public static FluvialCarverShield forChunk(ChunkAccess chunk, GeneratorContext context) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null) {
			return null;
		}
		ChunkPos pos = chunk.getPos();
		int minX = pos.getMinBlockX();
		int minZ = pos.getMinBlockZ();
		if (!overlay.intersects(minX - 1, minZ - 1, minX + SIZE, minZ + SIZE)) {
			return null;
		}
		FluvialCarverShield shield = plan(context, minX, minZ, (x, z) -> chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, minX + x, minZ + z), overlay::owns,
			surfaces(overlay));
		if (context.preset.glaciersEnabled()) {
			for (int i = 0; i < shield.bottom.length; ++i) {
				long ice = overlay.glacier(minX + i % SIZE, minZ + i / SIZE);
				if (ice != 0) shield.bottom[i] = Math.min(shield.bottom[i], GlacierIce.rock(ice) - MARGIN);
			}
		}
		return shield.closesAnything() ? shield : null;
	}

	/** The shield of the chunk at (minBlockX, minBlockZ), from cached tiles where present and the uncached path elsewhere. */
	public static FluvialCarverShield plan(GeneratorContext context, int minBlockX, int minBlockZ, Ground ground, Ownership ownership, Surfaces surfaces) {
		WorldLookup lookup = context.lookup;
		Cell scratch = new Cell();
		return plan(context.levels, (x, z) -> {
			lookup.applyCell(scratch.reset(), x, z, false, false);
			return scratch;
		}, minBlockX, minBlockZ, ground, ownership, surfaces);
	}

	/**
	 * Reads each cell of the chunk's 18 x 18 halo once, the ground of each dry column, whether the overlay keeps its surface where
	 * that ground stands above the sea's top water block, and ownership where it is that block.
	 */
	public static FluvialCarverShield plan(Levels levels, ColumnSampler sampler, int minBlockX, int minBlockZ, Ground ground, Ownership ownership,
		Surfaces surfaces) {
		int[] bed = new int[HALO * HALO];
		for (int z = -1; z <= SIZE; z++) {
			for (int x = -1; x <= SIZE; x++) {
				Cell cell = sampler.sample(minBlockX + x, minBlockZ + z);
				bed[halo(x, z)] = WaterSurfaceResolver.surfaceY(cell, levels) != WaterSurfaceResolver.NO_WATER ? WaterSurfaceResolver.floorY(cell, levels) : DRY;
			}
		}
		int[] bottom = new int[SIZE * SIZE];
		for (int z = 0; z < SIZE; z++) {
			for (int x = 0; x < SIZE; x++) {
				int own = bed[halo(x, z)];
				int lowest = Math.min(Math.min(bed[halo(x - 1, z)], bed[halo(x + 1, z)]), Math.min(bed[halo(x, z - 1)], bed[halo(x, z + 1)]));
				int column = WaterPlan.column(x, z);
				int closed = OPEN;
				if (own != DRY) {
					closed = own - MARGIN;
				}
				if (lowest != DRY) {
					closed = Math.min(closed, lowest - MARGIN);
				}
				if (own == DRY) {
					int top = ground.top(x, z);
					boolean keep = top > levels.waterY ? surfaces.keeps(minBlockX + x, minBlockZ + z) : top == levels.waterY && ownership.owns(minBlockX + x, minBlockZ + z);
					if (keep) {
						closed = Math.min(closed, top - MARGIN);
					}
				}
				bottom[column] = closed;
			}
		}
		return new FluvialCarverShield(bottom);
	}

	/** The carving mask's additional predicate with the shield: true where the game's own predicate or the shield is true. */
	public static CarvingMask.Mask compose(CarvingMask.Mask game, CarvingMask.Mask shield) {
		return (x, y, z) -> game.test(x, y, z) || shield.test(x, y, z);
	}

	@Override
	public boolean test(int x, int y, int z) {
		return y >= this.bottom[(x & 15) | (z & 15) << 4];
	}

	/** The lowest closed block of a column (indexed as {@link WaterPlan#column}), or {@link #OPEN}. */
	public int bottom(int column) {
		return this.bottom[column];
	}

	public boolean closesAnything() {
		for (int value : this.bottom) {
			if (value != OPEN) {
				return true;
			}
		}
		return false;
	}

	private static int halo(int x, int z) {
		return (x + 1) + (z + 1) * HALO;
	}

	@Override
	public boolean equals(Object other) {
		return other instanceof FluvialCarverShield shield && Arrays.equals(shield.bottom, this.bottom);
	}

	@Override
	public int hashCode() {
		return Arrays.hashCode(this.bottom);
	}

	@Override
	public String toString() {
		return "FluvialCarverShield" + Arrays.toString(this.bottom);
	}
}
