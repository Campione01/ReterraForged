package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import java.util.Set;
import java.util.function.Predicate;

import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;

/** BlockCollisions and Lithium's sweeper both visit the inclusive, one-column rim of the collision box. */
public final class EdgeSweep {
	private static final double EPSILON = 1.0E-7;

	private EdgeSweep() {}

	static int first(double min) { return SectionPos.blockToSectionCoord(Mth.floor(min - EPSILON) - 1); }
	static int last(double max) { return SectionPos.blockToSectionCoord(Mth.floor(max + EPSILON) + 1); }

	/** Once held, a shorter step need only approach the axes still outside collision reach. */
	static boolean pushing(AABB box, ChunkPos blocked, double dx, double dz) {
		if (dx == 0 && dz == 0) return true;
		int x = blocked.x - Mth.clamp(blocked.x, first(box.minX), last(box.maxX));
		int z = blocked.z - Mth.clamp(blocked.z, first(box.minZ), last(box.maxZ));
		if (x == 0 && z == 0) {
			x = blocked.x - SectionPos.blockToSectionCoord((box.minX + box.maxX) * 0.5);
			z = blocked.z - SectionPos.blockToSectionCoord((box.minZ + box.maxZ) * 0.5);
		}
		return (x != 0 || z != 0) && (x == 0 || x * dx > 0) && (z == 0 || z * dz > 0);
	}

	public static void collect(AABB box, double dx, double dz, Predicate<ChunkPos> needed, Set<ChunkPos> hits) {
		if (dx == 0 && dz == 0) return;
		// Collision visits expandTowards, including the corners of a diagonal step. Leave retreat and sliding free.
		int x0 = first(box.minX + Math.min(0, dx)), x1 = last(box.maxX + Math.max(0, dx));
		int z0 = first(box.minZ + Math.min(0, dz)), z1 = last(box.maxZ + Math.max(0, dz));
		int homeX = SectionPos.blockToSectionCoord((box.minX + box.maxX) * 0.5);
		int homeZ = SectionPos.blockToSectionCoord((box.minZ + box.maxZ) * 0.5);
		for (int x = dx < 0 ? x1 : x0; x >= x0 && x <= x1; x += dx < 0 ? -1 : 1) {
			for (int z = dz < 0 ? z1 : z0; z >= z0 && z <= z1; z += dz < 0 ? -1 : 1) {
				if ((x - homeX) * dx > 0 || (z - homeZ) * dz > 0) add(new ChunkPos(x, z), needed, hits);
			}
		}
	}

	// ReplaceDisk tests the centres of the blocks inside its radius before it reads their states.
	static void frost(double x, double z, double dx, double dz, int radius, Predicate<ChunkPos> needed, Set<ChunkPos> hits) {
		double toX = x + dx, toZ = z + dz;
		int bx = Mth.floor(toX), bz = Mth.floor(toZ);
		if (bx == Mth.floor(x) && bz == Mth.floor(z)) return;
		for (int cx = (bx - radius) >> 4; cx <= (bx + radius) >> 4; cx++) {
			for (int cz = (bz - radius) >> 4; cz <= (bz + radius) >> 4; cz++) {
				int i = Mth.clamp(bx, cx << 4, (cx << 4) + 15);
				int j = Mth.clamp(bz, cz << 4, (cz << 4) + 15);
				double a = i + 0.5 - toX, b = j + 0.5 - toZ;
				if (a * a + b * b >= radius * radius) continue;
				add(new ChunkPos(cx, cz), needed, hits);
			}
		}
	}

	private static void add(ChunkPos pos, Predicate<ChunkPos> needed, Set<ChunkPos> hits) {
		if (!hits.contains(pos) && needed.test(pos)) hits.add(pos);
	}
}
