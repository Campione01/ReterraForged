package raccoonman.reterraforged.world.worldgen.surface;

import java.util.function.IntBinaryOperator;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import raccoonman.reterraforged.world.worldgen.cell.terrain.volcano.VolcanoField.Vent;

// Follows surface/VolcanoCalderaBuilder.java at fc15ee3b86, MIT, FreeTerraForged Contributors.
/** Sections of the winding pipe and its lower chamber. The pipe can only open at the pool floor. */
final class MagmaConduit {
	private final int x0, z0, side;
	private final short[] ceiling;
	private final short[] lining;
	private final Section[] sections;
	final int bottom;

	private record Section(double x, double z, double core, double rock) {
		double distanceSquared(int dx, int dz) {
			return (this.x - dx) * (this.x - dx) + (this.z - dz) * (this.z - dz);
		}
	}

	MagmaConduit(CalderaPool pool, Vent vent, int bottom, int mouth, IntBinaryOperator bed) {
		this.bottom = bottom;
		int height = mouth - bottom;
		this.sections = new Section[height + 1];
		double phase = (vent.seed() & 65535) * (2.0 * Math.PI / 65536.0);
		double neck = Math.clamp(vent.rim() * 0.10, 1.5, 11);
		double chamber = Math.clamp(vent.rim() * 0.34, 2, 42);
		double drift = Math.min(Math.min(vent.rim() * 0.12, 18), height * 0.10);
		int reach = 0;
		for (int i = 1; i <= height; i++) {
			int dy = height - i;
			double d = (double) dy / height;
			double bend = drift * smooth(d * 3.5);
			double x = bend * (0.64 * StrictMath.sin(phase + dy * 0.023) + 0.36 * StrictMath.cos(dy * 0.061));
			double z = bend * (0.60 * StrictMath.cos(phase + dy * 0.031) + 0.40 * StrictMath.sin(dy * 0.017));
			double throat = neck * (0.85 + 0.14 * StrictMath.sin(dy * 0.06 - phase) + 0.22 * smooth(1 - d * 5));
			double bulb = smooth((d - 0.58) / 0.26) * smooth((1.0 - d) / 0.14);
			double radius = throat + (chamber - throat) * bulb;
			this.sections[i] = new Section(x, z, radius * radius, (radius + 1.8) * (radius + 1.8));
			reach = Math.max(reach, (int) Math.ceil(Math.max(Math.abs(x), Math.abs(z)) + radius + 1.8));
		}
		this.x0 = pool.mouthX - reach;
		this.z0 = pool.mouthZ - reach;
		this.side = reach * 2 + 1;
		this.ceiling = new short[this.side * this.side];
		this.lining = new short[this.ceiling.length];
		for (int z = this.z0; z < this.z0 + this.side; z++) {
			for (int x = this.x0; x < this.x0 + this.side; x++) {
				int i = column(x, z);
				int low = mouth + 2;
				for (int dz = -2; dz <= 2; dz++) {
					for (int dx = -2; dx <= 2; dx++) {
						int top = pool.depth(x + dx, z + dz) > 0 ? pool.level : bed.applyAsInt(x + dx, z + dz);
						low = Math.min(low, top);
					}
				}
				this.ceiling[i] = (short) (low - 2);
				int depth = pool.depth(x, z);
				this.lining[i] = (short) Math.min(mouth + 1, depth > 0 ? pool.level - depth : bed.applyAsInt(x, z));
			}
		}
	}

	private static double smooth(double x) {
		double t = Math.clamp(x, 0, 1);
		return t * t * (3 - 2 * t);
	}

	int column(int x, int z) {
		int dx = x - this.x0;
		int dz = z - this.z0;
		return dx < 0 || dz < 0 || dx >= this.side || dz >= this.side ? -1 : dx + dz * this.side;
	}

	int top(int column) {
		return this.lining[column];
	}

	boolean intersects(BoundingBox box, int mouthX, int mouthZ) {
		int low = Math.max(this.bottom, box.minY());
		if (low > box.maxY() || low > this.bottom + this.sections.length) return false;
		int east = Math.min(box.maxX(), this.x0 + this.side - 1);
		int south = Math.min(box.maxZ(), this.z0 + this.side - 1);
		for (int z = Math.max(box.minZ(), this.z0); z <= south; z++) {
			for (int x = Math.max(box.minX(), this.x0); x <= east; x++) {
				int high = Math.min(top(column(x, z)), box.maxY());
				// The mantle test includes the core and both end caps.
				for (int y = low; y <= high; y++) {
					if (mantle(x - mouthX, y, z - mouthZ)) return true;
				}
			}
		}
		return false;
	}

	boolean molten(int column, int dx, int y, int dz) {
		if (y == this.bottom || y > this.ceiling[column]) return false;
		Section slice = this.sections[y - this.bottom];
		return slice.distanceSquared(dx, dz) <= slice.core;
	}

	// Include adjacent sections to close the ends and the vertical steps where the chamber flares.
	boolean mantle(int dx, int y, int dz) {
		int i = y - this.bottom;
		for (int k = Math.max(1, i - 1); k <= Math.min(i + 1, this.sections.length - 1); k++) {
			Section slice = this.sections[k];
			if (slice.distanceSquared(dx, dz) <= slice.rock) return true;
		}
		return false;
	}
}
