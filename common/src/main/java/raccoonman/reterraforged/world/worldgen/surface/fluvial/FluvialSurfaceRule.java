package raccoonman.reterraforged.world.worldgen.surface.fluvial;

import java.util.function.Function;
import java.util.function.IntPredicate;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.SurfaceRules;
import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.biome.type.BiomeType;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialMarks;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ColumnClass;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.FluvialReader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.GlacierIce;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PointMaterialV2;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RiverDeposit;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SideSteps;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ValueNoise;
import raccoonman.reterraforged.world.worldgen.surface.FluvialPlanSlot;
import raccoonman.reterraforged.world.worldgen.surface.RockBeds;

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
	private final RiverPatchField patches = new RiverPatchField(true);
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
	private int glacierSoilY;
	@Nullable
	private IntPredicate hard;
	@Nullable
	private Block deposit;
	private boolean keepSnow;
	private boolean bluff;
	private boolean snowBank;
	@Nullable
	private Tile.Chunk tile;
	@Nullable
	private GeneratorContext context;
	private int seed;
	private Cell land;
	private int known, red;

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
		var rule = new FluvialSurfaceRule(base, rock, overlay, context.levels,
			(cell, x, z) -> context.lookup.applyCell(cell, x, z, true, false), chunk, biomes);
		rule.seed = (int) context.worldSeed();
		rule.context = context;
		return rule;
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
		// SurfaceSystem descends through default stone only. Follow the soil from the surveyed bed
		// one block at a time, so a rock layer or a skipped cave cannot lead us onto a lower floor.
		if (y == this.glacierSoilY && material != null && glacierSoil(material)) {
			--this.glacierSoilY;
			return this.stoneAt(x, y, z);
		}
		// Snow rests on the soil above. The yellow face below it is the sand layer of the strata.
		if (this.snowBank && material != null && material.is(Blocks.SAND)) material = this.rock;
		if (this.bluff) {
			if (y > this.top || y <= this.bottom || material != null && (material.is(Blocks.BEDROCK)
					|| material.is(Blocks.SNOW_BLOCK) || material.is(Blocks.POWDER_SNOW) || material.is(Blocks.SNOW))) return material;
			if (ColumnClass.place(this.cell.fluvialClass) == ColumnClass.PLACE_SCAR) {
				if (material == null || !material.is(Blocks.DIRT) && !material.is(Blocks.COARSE_DIRT)) return material;
				int draw = RiverPatches.soil(this.seed, x + y, z - y);
				if (draw < 83) return Blocks.COARSE_DIRT.defaultBlockState();
				if (draw < 164) return RiverCover.supported(Blocks.GRAVEL, this.chunk, this.above, x, y, z);
				// Keep one more block of the original soil at the crests of the same patch field.
				if (this.levels.bankSoilDepth && !this.snowBank && y == this.top - 1 && draw >= 224) return material;
			}
			if (y == this.top && this.deposit != null) return RiverCover.supported(this.deposit, this.chunk, this.above, x, y, z);
			return this.stoneAt(x, y, z);
		}
		if (this.deposit != null) {
			if (y > this.top || y < this.bottom) return material;
			if (material != null && material.is(Blocks.BEDROCK)) return material;
			if (this.keepSnow && material != null
					&& (material.is(Blocks.SNOW_BLOCK) || material.is(Blocks.POWDER_SNOW) || material.is(Blocks.SNOW))) {
				return material;
			}
			if (y == this.top) return RiverCover.supported(this.deposit, this.chunk, this.above, x, y, z);
			return RiverCover.under(this.deposit, this.chunk, this.above, x, y, z);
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

	private BlockState stoneAt(int x, int y, int z) {
		BlockState bed = RockBeds.stoneAt(this.context, this.above.set(x, y, z));
		return bed == null ? this.rock : bed;
	}

	private static boolean glacierSoil(BlockState state) {
		return state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.GRASS_BLOCK)
			|| state.is(Blocks.PODZOL) || state.is(Blocks.MYCELIUM) || state.is(Blocks.MUD)
			|| state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) || state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY)
			|| state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.SNOW)
			|| state.is(Blocks.ICE) || state.is(Blocks.PACKED_ICE);
	}

	private void loadFace(int x, int z) {
		this.x = x;
		this.z = z;
		this.loaded = true;
		this.hard = null;
		this.exact = null;
		this.deposit = null;
		if (this.context != null && this.context.cache != null && this.chunk != null) {
			if (this.tile == null) this.tile = this.context.cache.provideAtChunk(x >> 4, z >> 4).getChunkReader(x >> 4, z >> 4);
			this.tile.read(x, z, this.cell);
		} else {
			this.columns.read(this.cell.reset(), x, z);
		}
		this.snowBank = this.levels.riverFaceCover && this.cell.fluvialSurface() && this.cell.fluvialLandform == FluvialLandform.BANK
			&& !RiverDeposit.shore(this.cell.fluvialReach) && SideSteps.snowy(this.cell);
		this.bluff = RiverCover.bank(this.cell) == RiverCover.Bank.FACE;
		this.glacierSoilY = Integer.MIN_VALUE;
		if (this.cell.fluvialLandform == FluvialLandform.GLACIER && this.context != null && this.context.preset.glaciersEnabled()) {
			long ice = this.overlay.glacier(x, z);
			if (ice != 0 && !GlacierIce.has(ice, GlacierIce.TUNNEL)) this.glacierSoilY = GlacierIce.rock(ice);
			return;
		}
		// The ledge has one cap. The full measured drop under a riser exposes rock.
		if (this.bluff) {
			short marks = this.cell.fluvialClass;
			this.top = WaterSurfaceResolver.floorY(this.cell, this.levels);
			this.bottom = this.top - Math.max(1, ColumnClass.bluffDepth(marks));
			if ((marks & ColumnClass.LEDGE) != 0) {
				boolean turf = this.cell.biome != BiomeType.DESERT && ValueNoise.at(this.seed, x / 4.0, z / 4.0) > 0.37;
				this.deposit = turf ? Blocks.GRASS_BLOCK : Blocks.COARSE_DIRT;
			} else if (ColumnClass.place(marks) == ColumnClass.PLACE_SCREE) {
				this.deposit = Blocks.GRAVEL;
			}
			return;
		}
		if (RiverCover.applies(this.cell)) {
			boolean wet = RiverCover.wet(this.cell);
			if (!wet && RiverDeposit.highDeposit(this.cell.fluvialReach, this.cell.fluvialClass) && !CreekCover.special(this.cell)) return;
			this.keepSnow = !FluvialLandform.holdsWater(this.cell.fluvialLandform);
			this.top = WaterSurfaceResolver.floorY(this.cell, this.levels);
			this.bottom = this.top - 1;
			// The upper pool raises its side seal above the dry stone's nominal floor.
			if (!wet && ColumnClass.rapidStone(this.cell.fluvialClass) && this.chunk instanceof FluvialPlanSlot slot
					&& slot.reterraforged$waterPlan() instanceof WaterPlan plan) {
				int column = WaterPlan.column(x & 15, z & 15);
				if (plan.hasSeal(column)) this.top = Math.max(this.top, plan.sealTop(column));
			}
			this.above.set(x, this.top, z);
			boolean ownership = !wet || ColumnClass.place(this.cell.fluvialClass) == ColumnClass.PLACE_FAN;
			var local = ownership && this.biomes != null ? this.biomes.apply(this.above) : null;
			if (this.cell.biome == BiomeType.DESERT && !(wet && ColumnClass.sill(this.cell.fluvialClass))
					&& this.badlands(x, z)) this.cell.fluvialReach |= RiverDeposit.BADLANDS;
			int reach = RiverDeposit.bedReach(this.cell.fluvialReach, WetBed.cover(this.cell));
			var beds = wet && this.context != null && (reach & RiverDeposit.KARST) != 0 ? this.context.rockBeds() : null;
			this.deposit = RiverCover.paint(this.cell, this.levels, this.seed, this.above, local, beds, this.patches, wet, reach);
			return;
		}
		int floor = this.levels.scale(this.cell.height);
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

	// The terrain recipe called badlands can lie in any climate. Ask the original land biome once per desert quart.
	private boolean badlands(int x, int z) {
		if (this.context == null) return false;
		int bit = 1 << ((x & 15) / 4 + (z & 12));
		if ((this.known & bit) == 0) {
			var source = this.overlay.landTemperature();
			if (source == null) return false;
			if (this.land == null) this.land = new Cell();
			var heights = this.context.generator.getHeightmap();
			heights.applyLand(this.land.reset(), (x & ~3) + 2, (z & ~3) + 2, true);
			if (source.badlands(FluvialMarks.landClimate(this.land, heights))) this.red |= bit;
			this.known |= bit;
		}
		return (this.red & bit) != 0;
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
