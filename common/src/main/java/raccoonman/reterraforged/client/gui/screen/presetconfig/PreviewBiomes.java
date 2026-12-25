package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.FixedBiomeSource;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Heightmap;
import raccoonman.reterraforged.world.worldgen.cell.heightmap.Levels;
import raccoonman.reterraforged.world.worldgen.densityfunction.CellSampler;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.terrablender.TBClimateSampler;

/**
 * The final Minecraft biomes of one preview frame, for the {@link RenderMode#GAME_BIOME} layer: the biome world generation puts on
 * each column, not the intermediate {@code BiomeType} the terrain generator picks.
 *
 * <p>A cell is resolved the way the world's own biome stage resolves a column. The climate values are read through the same
 * {@link CellSampler.Field} accessors that the density functions registered by {@code PresetNoiseRouterData} read, so the beach
 * and fake-water exceptions, the REALISTIC channel and lake climate and the island shore rules all apply exactly as they do in a
 * generated chunk. The values travel as a {@link Climate.Sampler} rather than a bare {@link Climate.TargetPoint} because that is the
 * shape the biome stage samples: the source is asked with three quart coordinates and a sampler, and the answer is the biome stored
 * for that column.
 *
 * <p>Two details of that sampler mirror the world. First, with TerraBlender loaded the state's sampler carries the mod's region
 * function (RTF puts its biome region cell there, {@code MixinRandomState} and {@code MixinClimateSampler}, and the noise chunk copies
 * it onto the sampler the biome stage uses). A frame sampler therefore carries the same cell's {@link CellSampler.Field#BIOME_REGION}
 * as its region function, so the region a column falls in is the one its own climate implies instead of TerraBlender's own region
 * noise. Without TerraBlender a sampler is no {@link TBClimateSampler} and there is nothing to carry. Second, the sampled quart Y is
 * the column's own surface: the biome a column shows is the one sampled at the block a player stands on, which for a deep ocean
 * column is below the ceiling where cave-biome compatibility takes over.
 *
 * <p>The depth is fixed at zero, the surface slice a flat map shows, which is the same convention the REALISTIC lake climate and the
 * existing biome-table tests use.
 *
 * <p>Two biome source shapes are understood: a {@link MultiNoiseBiomeSource} is asked through its own climate table, a
 * {@link FixedBiomeSource} answers with its one biome. Any other source (a wrapped or modded source without a climate table) leaves
 * every cell {@link #UNKNOWN}, and the preview keeps the intermediate {@code BiomeType} colour there instead of guessing.
 */
final class PreviewBiomes {
	/** A cell whose biome the world's biome source cannot be asked for; see {@link #of}. */
	static final short UNKNOWN = -1;
	private static final PreviewBiomes NONE = new PreviewBiomes(new String[0], new int[0], null);
	private static final List<CellSampler.Field> CLIMATE = List.of(CellSampler.Field.TEMPERATURE, CellSampler.Field.MOISTURE,
		CellSampler.Field.CONTINENT, CellSampler.Field.EROSION, CellSampler.Field.WEIRDNESS);

	private final String[] ids;
	private final int[] colors;
	// The biome of each cell of the frame, as an ordinal into ids, or UNKNOWN.
	@Nullable
	private final short[] cells;

	private PreviewBiomes(String[] ids, int[] colors, @Nullable short[] cells) {
		this.ids = ids;
		this.colors = colors;
		this.cells = cells;
	}

	/**
	 * Resolves every cell of {@code tile} through {@code source}. The tile is only read: each cell is copied into a scratch cell
	 * first, because the field accessors normalize temperatures and replace fake-water and beach climates in place.
	 *
	 * <p>The tile's cells are sampled at the world position of the frame they stand for, {@code originX + x * step} by
	 * {@code originZ + z * step}, so a source that reads its sample position answers for the column the frame shows.
	 *
	 * @param source the biome source the world is created with, or null when the preset exposes no overworld stem
	 * @param originX the world X of the frame's first cell
	 * @param originZ the world Z of the frame's first cell
	 * @param step the world span of one cell
	 */
	static PreviewBiomes of(@Nullable BiomeSource source, Heightmap heightmap, Tile tile, float originX, float originZ, float step) {
		return of(source, heightmap, tile, originX, originZ, step, () -> true);
	}

	/**
	 * As {@link #of(BiomeSource, Heightmap, Tile, float, float, float)}, but aborting with a {@link CancellationException} once
	 * {@code current} turns false, so a superseded preview frame does not resolve a whole tile of biomes to no end.
	 */
	static PreviewBiomes of(@Nullable BiomeSource source, Heightmap heightmap, Tile tile, float originX, float originZ, float step,
		BooleanSupplier current) {
		if (source == null || !(source instanceof MultiNoiseBiomeSource || source instanceof FixedBiomeSource)) {
			return NONE;
		}
		int size = tile.getBlockSize().size();
		short[] cells = new short[size * size];
		Arrays.fill(cells, UNKNOWN);
		Map<String, Integer> ordinals = new HashMap<>();
		List<String> ids = new ArrayList<>();
		List<Integer> colors = new ArrayList<>();
		Cell scratch = new Cell();
		FrameClimate climate = new FrameClimate();
		for (int z = 0; z < size; z++) {
			checkCurrent(current);
			int blockZ = Mth.floor(originZ + z * step);
			for (int x = 0; x < size; x++) {
				Cell cell = tile.lookup(x, z);
				scratch.copyFrom(cell);
				Holder<Biome> biome = biomeAt(source, climate, scratch, heightmap, Mth.floor(originX + x * step), blockZ);
				if (biome == null) {
					continue;
				}
				String id = biome.unwrapKey().map(key -> key.location().toString()).orElse(null);
				if (id == null) {
					continue;
				}
				Integer ordinal = ordinals.get(id);
				if (ordinal == null) {
					ordinal = ids.size();
					ordinals.put(id, ordinal);
					ids.add(id);
					colors.add(grassColor(biome.value()));
				}
				cells[z * size + x] = (short) (int) ordinal;
			}
		}
		checkCurrent(current);
		if (ids.isEmpty()) {
			return NONE;
		}
		return new PreviewBiomes(ids.toArray(String[]::new), colors.stream().mapToInt(Integer::intValue).toArray(), cells);
	}

	/** Resolves a frame whose cells stand for consecutive blocks. */
	static PreviewBiomes of(@Nullable BiomeSource source, Heightmap heightmap, Tile tile) {
		return of(source, heightmap, tile, 0.0F, 0.0F, 1.0F);
	}

	/** As {@link #of(BiomeSource, Heightmap, Tile)}, aborting once {@code current} turns false. */
	static PreviewBiomes of(@Nullable BiomeSource source, Heightmap heightmap, Tile tile, BooleanSupplier current) {
		return of(source, heightmap, tile, 0.0F, 0.0F, 1.0F, current);
	}

	private static void checkCurrent(BooleanSupplier current) {
		if (!current.getAsBoolean()) {
			throw new CancellationException("Preview generation superseded");
		}
	}

	@Nullable
	private static Holder<Biome> biomeAt(BiomeSource source, FrameClimate climate, Cell cell, Heightmap heightmap, int blockX, int blockZ) {
		if (source instanceof MultiNoiseBiomeSource multiNoise) {
			return climate.biomeAt(multiNoise, cell, heightmap, QuartPos.fromBlock(blockX), QuartPos.fromBlock(blockZ));
		}
		if (source instanceof FixedBiomeSource) {
			return fixedBiome(source);
		}
		return null;
	}

	// A fixed source places one biome; its possible biomes are exactly that one, whatever accessor the source keeps it behind.
	@Nullable
	private static Holder<Biome> fixedBiome(BiomeSource source) {
		Set<Holder<Biome>> possible = source.possibleBiomes();
		return possible.size() == 1 ? possible.iterator().next() : null;
	}

	/**
	 * The quart Y a column's biome is sampled at: the quart holding the block the column's surface reaches. The biome a column
	 * shows is the one sampled at that block, so an ocean column is sampled where its floor is, and cave-biome compatibility
	 * (which starts below a fixed block ceiling) applies to it exactly as it does in the world.
	 */
	static int surfaceQuartY(Cell cell, Levels levels) {
		int y = Math.min(levels.worldHeight - 1, Math.max(0, levels.scale(cell.height)));
		return QuartPos.fromBlock(y);
	}

	/** The sampler a frame answers its biomes through, holding {@code cell}'s climate; the cell is read, not retained. */
	static Climate.Sampler sampler(Cell cell, Heightmap heightmap) {
		FrameClimate climate = new FrameClimate();
		climate.read(cell, heightmap);
		return climate.sampler;
	}

	/**
	 * One frame's climate, answered as the world's biome stage answers it: six density functions reading the cell under the sample
	 * position, the cell's biome region on the sampler when TerraBlender provides one, and the surface slice as depth.
	 */
	private static final class FrameClimate {
		private final float[] values = new float[CellSampler.Field.values().length];
		private final Climate.Sampler sampler;

		private FrameClimate() {
			DensityFunction depth = DensityFunctions.constant(0.0D);
			this.sampler = new Climate.Sampler(new CellValue(this, CellSampler.Field.TEMPERATURE),
				new CellValue(this, CellSampler.Field.MOISTURE),
				new CellValue(this, CellSampler.Field.CONTINENT),
				new CellValue(this, CellSampler.Field.EROSION),
				depth,
				new CellValue(this, CellSampler.Field.WEIRDNESS),
				List.of());
			// With TerraBlender present every Climate.Sampler carries the region function RTF fills from the cell's biome region
			// (MixinRandomState, MixinClimateSampler), so a frame's sampler carries the same cell's region; the sampler type is
			// final and only the TerraBlender mixin adds the interface, which is why the test is on Object.
			if ((Object) this.sampler instanceof TBClimateSampler tb) {
				tb.setUniqueness(new CellValue(this, CellSampler.Field.BIOME_REGION));
			}
		}

		@Nullable
		Holder<Biome> biomeAt(MultiNoiseBiomeSource source, Cell cell, Heightmap heightmap, int quartX, int quartZ) {
			this.read(cell, heightmap);
			return source.getNoiseBiome(quartX, surfaceQuartY(cell, heightmap.levels()), quartZ, this.sampler);
		}

		// Every sampled field, the region included; the accessors normalize and replace climate values on the cell they are given.
		private void read(Cell cell, Heightmap heightmap) {
			for (CellSampler.Field field : CLIMATE) {
				this.values[field.ordinal()] = field.read(cell, heightmap);
			}
			this.values[CellSampler.Field.BIOME_REGION.ordinal()] = CellSampler.Field.BIOME_REGION.read(cell, heightmap);
		}
	}

	/** One sampled field of a frame's climate, read by the sampler a frame resolves its biomes through. */
	private record CellValue(FrameClimate climate, CellSampler.Field field) implements DensityFunction.SimpleFunction {

		@Override
		public double compute(FunctionContext ctx) {
			return this.climate.values[this.field.ordinal()];
		}

		@Override
		public double minValue() {
			return 0.0D;
		}

		@Override
		public double maxValue() {
			return 1.0D;
		}

		// A frame's climate is built per frame and never serialized; only the world's routers travel through datapacks.
		@Override
		public KeyDispatchDataCodec<? extends DensityFunction> codec() {
			throw new UnsupportedOperationException("A preview frame's climate is not a serialized density function");
		}
	}

	// The grass colour is what a player reads as "this biome" on the ground; Biome.getGrassColor already applies the biome's
	// modifier and override. The ABGR packing matches RenderMode and NativeImage.setPixelRGBA.
	private static int grassColor(Biome biome) {
		int argb = biome.getGrassColor(0.0D, 0.0D);
		int red = (argb >> 16) & 0xFF;
		int green = (argb >> 8) & 0xFF;
		int blue = argb & 0xFF;
		return red + (green << 8) + (blue << 16) + (255 << 24);
	}

	/**
	 * The pixel of one frame cell in this layer: the biome's own colour on land, the shared water colour below sea level, and the
	 * intermediate {@code BiomeType} colour where the biome is unknown.
	 */
	static int color(@Nullable PreviewBiomes biomes, Cell cell, Levels levels, int index) {
		if (biomes == null || !biomes.known(index)) {
			return RenderMode.GAME_BIOME.getColor(cell, levels);
		}
		if (cell.height < levels.water) {
			return RenderMode.waterColor();
		}
		return biomes.color(index);
	}

	/** The biome id at a cell of the frame, or null where it is unknown. */
	@Nullable
	String idAt(int index) {
		return this.known(index) ? this.ids[this.cells[index]] : null;
	}

	/** The number of distinct biomes the frame reaches, for the tests. */
	int count() {
		return this.ids.length;
	}

	private boolean known(int index) {
		return this.cells != null && index >= 0 && index < this.cells.length && this.cells[index] >= 0;
	}

	private int color(int index) {
		return this.colors[this.cells[index]];
	}
}
