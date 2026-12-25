package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.SurfaceRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;

/** Keeps the dimension's rock on exposed hard bands of gorge walls and terrace risers. */
public final class FluvialSurfaceRule implements SurfaceRules.SurfaceRule {
	@FunctionalInterface
	interface ColumnReader {
		void read(Cell cell, int x, int z);
	}

	private final SurfaceRules.SurfaceRule base;
	private final BlockState rock;
	private final FluvialOverlay overlay;
	private final Levels levels;
	private final ColumnReader columns;
	private final Cell cell = new Cell();
	private boolean loaded;
	private int x;
	private int z;
	private int bottom;
	private int top;
	@Nullable
	private IntPredicate hard;

	public static SurfaceRules.SurfaceRule wrap(SurfaceRules.SurfaceRule base, GeneratorContext context, ChunkPos chunk, BlockState rock) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !overlay.intersects(chunk.getMinBlockX(), chunk.getMinBlockZ(), chunk.getMaxBlockX(), chunk.getMaxBlockZ())) {
			return base;
		}
		return new FluvialSurfaceRule(base, rock, overlay, context.levels, (cell, x, z) -> context.lookup.applyCell(cell, x, z, true, false));
	}

	FluvialSurfaceRule(SurfaceRules.SurfaceRule base, BlockState rock, FluvialOverlay overlay, Levels levels, ColumnReader columns) {
		this.base = base;
		this.rock = rock;
		this.overlay = overlay;
		this.levels = levels;
		this.columns = columns;
	}

	@Override
	@Nullable
	public BlockState tryApply(int x, int y, int z) {
		BlockState material = this.base.tryApply(x, y, z);
		if (!this.loaded || this.x != x || this.z != z) {
			this.loadFace(x, z);
		}
		if (this.hard != null && y > this.bottom && y <= this.top && this.hard.test(y)
				&& (material == null || !material.is(Blocks.BEDROCK))) {
			return this.rock;
		}
		return material;
	}

	private void loadFace(int x, int z) {
		this.x = x;
		this.z = z;
		this.loaded = true;
		this.hard = null;
		int floor = this.floorY(x, z);
		boolean gorge = this.cell.fluvialGorgeWall;
		if (!gorge && this.cell.fluvialTerraceLevel == 0) {
			return;
		}
		// The column and its neighbours use the same composed heights as floor placement.
		int neighbour = Math.min(Math.min(this.floorY(x - 1, z), this.floorY(x + 1, z)),
			Math.min(this.floorY(x, z - 1), this.floorY(x, z + 1)));
		if (floor > neighbour) {
			this.top = floor;
			this.bottom = neighbour;
			this.hard = this.overlay.hardFaceLayers(x, z, gorge);
		}
	}

	private int floorY(int x, int z) {
		this.columns.read(this.cell.reset(), x, z);
		return WaterSurfaceResolver.floorY(this.cell, this.levels);
	}
}
