package raccoonman.reterraforged.world.worldgen.surface;

import static raccoonman.reterraforged.world.worldgen.surface.StrataBiomeExclusions.quart;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.SurfaceSystem;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.compat.hooks.TransformedClass;

/** One surface pass on one thread. Where the eight corners agree, the game's choice by distance cannot matter. */
public final class CornerBiomes extends BiomeManager {
	public interface Fields {
		NoiseBiomeSource reterraforged$getNoiseBiomeSource();

		long reterraforged$getBiomeZoomSeed();
	}

	private static final int CORNERS = 6;
	private static final int CELLS = CORNERS - 1;
	private static final byte SAME = 1, MIXED = 2;
	private static final String BYE_PREGEN = "com.moepus.byepregen.mixin.surface.biome.";
	private static final String NATIVE_ZOOM = "com.ishland.c2me.opts.natives_math.mixin.MixinBiomeAccess";

	private final BiomeManager manager;
	private final int minX, minY, minZ, top;
	private final int height;
	private final Holder<Biome>[] corners;
	private final byte[] cells;

	@SuppressWarnings("unchecked")
	private CornerBiomes(BiomeManager manager, Fields fields, ChunkAccess chunk, int highestSection) {
		// Biolith reads the source directly to recognize a world generation region.
		super(fields.reterraforged$getNoiseBiomeSource(), fields.reterraforged$getBiomeZoomSeed());
		this.manager = manager;
		this.minX = chunk.getPos().getMinBlockX();
		this.minY = chunk.getMinBuildHeight();
		this.minZ = chunk.getPos().getMinBlockZ();
		this.top = SectionPos.sectionToBlockCoord(chunk.getSectionYFromSectionIndex(highestSection) + 1);
		this.height = quart(this.top - 1) - quart(this.minY) + 2;
		this.corners = (Holder<Biome>[]) new Holder<?>[CORNERS * CORNERS * this.height];
		this.cells = new byte[CELLS * CELLS * (this.height - 1)];
	}

	public static BiomeManager forChunk(BiomeManager manager, ChunkAccess chunk) {
		if (manager.getClass() != BiomeManager.class || !Compatibility.ENABLED) return manager;
		int highest = chunk.getHighestFilledSectionIndex();
		return highest < 0 ? manager : new CornerBiomes(manager, (Fields) manager, chunk, highest);
	}

	private static final class Compatibility {
		private static final boolean ENABLED = enabled();

		private static boolean enabled() {
			String change;
			try {
				if (TransformedClass.hasMixin(SurfaceSystem.class, BYE_PREGEN)) return false;
				change = TransformedClass.change(BiomeManager.class, SurfaceSystem.class, NATIVE_ZOOM::equals);
			} catch (LinkageError unreadable) {
				change = unreadable.toString();
			}
			if (change == null) return true;
			RTFCommon.LOGGER.warn("The surface asks for each block's biome, because the game's BiomeManager has been changed: {}", change);
			return false;
		}
	}

	@Override
	public Holder<Biome> getBiome(BlockPos pos) {
		int x = pos.getX(), y = pos.getY(), z = pos.getZ();
		if (x < this.minX || x >= this.minX + 16 || z < this.minZ || z >= this.minZ + 16 || y < this.minY || y >= this.top) {
			return this.manager.getBiome(pos);
		}
		int qx = quart(x) - quart(this.minX);
		int qy = quart(y) - quart(this.minY);
		int qz = quart(z) - quart(this.minZ);
		int index = (qx * CELLS + qz) * (this.height - 1) + qy;
		byte state = this.cells[index];
		if (state == 0) {
			var first = this.corner(qx, qy, qz);
			boolean same = first == this.corner(qx, qy + 1, qz)
				&& first == this.corner(qx, qy, qz + 1) && first == this.corner(qx, qy + 1, qz + 1)
				&& first == this.corner(qx + 1, qy, qz) && first == this.corner(qx + 1, qy + 1, qz)
				&& first == this.corner(qx + 1, qy, qz + 1) && first == this.corner(qx + 1, qy + 1, qz + 1);
			this.cells[index] = state = same ? SAME : MIXED;
		}
		return state == SAME ? this.corners[(qx * CORNERS + qz) * this.height + qy] : this.manager.getBiome(pos);
	}

	@Override
	public Holder<Biome> getNoiseBiomeAtQuart(int x, int y, int z) {
		int qx = x - quart(this.minX), qy = y - quart(this.minY), qz = z - quart(this.minZ);
		if ((qx | qy | qz) < 0 || qx >= CORNERS || qy >= this.height || qz >= CORNERS) {
			return this.manager.getNoiseBiomeAtQuart(x, y, z);
		}
		return this.corner(qx, qy, qz);
	}

	private Holder<Biome> corner(int x, int y, int z) {
		int index = (x * CORNERS + z) * this.height + y;
		Holder<Biome> biome = this.corners[index];
		if (biome == null) {
			this.corners[index] = biome = this.manager.getNoiseBiomeAtQuart(quart(this.minX) + x, quart(this.minY) + y, quart(this.minZ) + z);
		}
		return biome;
	}

	@Override
	public BiomeManager withDifferentSource(NoiseBiomeSource source) {
		return this.manager.withDifferentSource(source);
	}

	@Override
	public Holder<Biome> getNoiseBiomeAtPosition(double x, double y, double z) {
		return this.manager.getNoiseBiomeAtPosition(x, y, z);
	}

	@Override
	public Holder<Biome> getNoiseBiomeAtPosition(BlockPos pos) {
		return this.manager.getNoiseBiomeAtPosition(pos);
	}
}
