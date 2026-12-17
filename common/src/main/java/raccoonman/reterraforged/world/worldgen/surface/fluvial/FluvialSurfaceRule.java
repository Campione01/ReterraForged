package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.function.Function;
import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.SurfaceRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMaterialV2;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;

/** Dresses exact material spans and keeps the dimension's rock on exposed hard bands. */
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
	@Nullable
	private final Function<BlockPos, Holder<Biome>> biomes;
	@Nullable
	private final ChunkAccess chunk;
	private final Cell cell = new Cell();
	private final int[] cardinal = new int[4];
	private final BlockPos.MutableBlockPos above = new BlockPos.MutableBlockPos();
	@Nullable
	private PointMaterialV2.Detail exact;
	private FluvialMaterialPalette palette;
	private int dryTopY;
	private boolean loaded;
	private int x;
	private int z;
	private int bottom;
	private int top;
	@Nullable
	private IntPredicate hard;

	public static SurfaceRules.SurfaceRule wrap(SurfaceRules.SurfaceRule base, GeneratorContext context, ChunkPos chunk, BlockState rock) {
		return wrap(base, context, chunk, rock, null, null);
	}

	public static SurfaceRules.SurfaceRule wrap(SurfaceRules.SurfaceRule base, GeneratorContext context, ChunkAccess chunk, BlockState rock) {
		return wrap(base, context, chunk, rock, null);
	}

	public static SurfaceRules.SurfaceRule wrap(SurfaceRules.SurfaceRule base, GeneratorContext context, ChunkAccess chunk,
			BlockState rock, @Nullable Function<BlockPos, Holder<Biome>> biomes) {
		return wrap(base, context, chunk.getPos(), rock, chunk, biomes);
	}

	private static SurfaceRules.SurfaceRule wrap(SurfaceRules.SurfaceRule base, GeneratorContext context, ChunkPos pos,
			BlockState rock, @Nullable ChunkAccess chunk, @Nullable Function<BlockPos, Holder<Biome>> biomes) {
		FluvialOverlay overlay = context.fluvialOverlay();
		if (overlay == null || !overlay.intersects(pos.getMinBlockX(), pos.getMinBlockZ(), pos.getMaxBlockX(), pos.getMaxBlockZ())) {
			return base;
		}
		return new FluvialSurfaceRule(base, rock, overlay, context.levels,
			(cell, x, z) -> context.lookup.applyCell(cell, x, z, true, false), chunk, biomes);
	}

	FluvialSurfaceRule(SurfaceRules.SurfaceRule base, BlockState rock, FluvialOverlay overlay, Levels levels, ColumnReader columns) {
		this(base, rock, overlay, levels, columns, null, null);
	}

	FluvialSurfaceRule(SurfaceRules.SurfaceRule base, BlockState rock, FluvialOverlay overlay, Levels levels,
			ColumnReader columns, @Nullable ChunkAccess chunk, @Nullable Function<BlockPos, Holder<Biome>> biomes) {
		this.base = base;
		this.rock = rock;
		this.overlay = overlay;
		this.levels = levels;
		this.columns = columns;
		this.chunk = chunk;
		this.biomes = biomes;
	}

	@Override
	@Nullable
	public BlockState tryApply(int x, int y, int z) {
		BlockState material = this.base.tryApply(x, y, z);
		if (!this.loaded || this.x != x || this.z != z) {
			this.loadFace(x, z);
		}
		if (this.exact != null && (material == null || !material.is(Blocks.BEDROCK))) {
			BlockState placed = this.exactMaterial(y);
			if (placed != null) return placed;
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
		this.exact = null;
		int floor = this.floorY(x, z);
		boolean gorge = this.cell.fluvialGorgeWall;
		boolean terrace = this.cell.fluvialTerraceLevel != 0;
		var placed = this.cell.fluvialBlock;
		if (placed != null && this.chunk != null) {
			int water = placed.wet() == Round6Contracts.WetKind.SEA ? this.levels.waterY
				: WaterSurfaceResolver.surfaceY(this.cell, this.levels);
			if (!placed.faces().isEmpty()) {
				this.cardinal[0] = this.contact(x, z - 1);
				this.cardinal[1] = this.contact(x - 1, z);
				this.cardinal[2] = this.contact(x + 1, z);
				this.cardinal[3] = this.contact(x, z + 1);
			}
			this.exact = FluvialReader.materialFor(placed, this.chunk.getMinBuildHeight(), this.chunk.getMaxBuildHeight(),
				floor, water, this.cardinal);
			if (this.exact != null) {
				this.dryTopY = placed.wet() == Round6Contracts.WetKind.DRY ? floor : Round6Contracts.NO_Y;
				this.palette = FluvialMaterialPalette.TEMPERATE;
				if (this.biomes != null) {
					BlockPos surface = new BlockPos(x, floor, z);
					this.palette = FluvialMaterialPalette.at(this.biomes.apply(surface), surface);
				}
				return;
			}
		}
		if (!gorge && !terrace) {
			return;
		}
		// Keep the baseline geological face when a narrow rill opens beside it.
		int neighbour = Math.min(Math.min(this.floorY(x - 1, z), this.floorY(x + 1, z)),
			Math.min(this.floorY(x, z - 1), this.floorY(x, z + 1)));
		if (floor > neighbour) {
			this.top = floor;
			this.bottom = neighbour;
			this.hard = this.overlay.hardFaceLayers(x, z, gorge);
		}
	}

	private int contact(int x, int z) {
		if (!this.overlay.owns(x, z)) return Round6Contracts.NO_Y;
		this.columns.read(this.cell.reset(), x, z);
		return WaterSurfaceResolver.floorY(this.cell, this.levels);
	}

	@Nullable
	private BlockState exactMaterial(int y) {
		for (int i = 0; i < this.exact.faceSpanCount(); i++) {
			var face = this.exact.faceSpan(i);
			if (face.bottomY() <= y && y <= face.topY()) return this.exactBlock(face.materialCode(), y);
		}
		for (int i = 0; i < this.exact.layerCount(); i++) {
			var layer = this.exact.layer(i);
			if (layer.bottomY() <= y && y <= layer.topY()) return this.exactBlock(layer.materialCode(), y);
		}
		return null;
	}

	@Nullable
	private BlockState exactBlock(int code, int y) {
		if (y == this.dryTopY && (code == Material.ALLUVIAL_PLAIN.code || code == Material.OXBOW_WETLAND.code
				|| code == Material.TERRACE_GRAVEL.code)
				&& this.chunk != null && this.chunk.getBlockState(this.above.set(this.x, y + 1, this.z)).isAir()) {
			return null; // Keep the biome's surface on the exposed top block of the dry column.
		}
		return this.palette.block(code, this.rock);
	}

	private int floorY(int x, int z) {
		this.columns.read(this.cell.reset(), x, z);
		return this.levels.scale(this.cell.height);
	}
}
