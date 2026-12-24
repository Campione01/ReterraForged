package raccoonman.reterraforged.world.worldgen.hydrology.rill;

import java.io.IOException;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.RandomAccess;
import java.util.function.LongConsumer;

import org.jetbrains.annotations.Nullable;

/** Immutable, world-block columns of a prepared landmass's rills. */
public final class RillPlan {
	public static final int MAXIMUM_PLANNED_COLUMNS = 640_000;
	// Flip only the low word's sign bit so a signed long comparison orders signed x, then signed z.
	private static final long Z_SIGN = 0x80000000L;
	public static final RillPlan EMPTY = new RillPlan(new long[0], new int[0], true);
	private static final RillPlan EMPTY_DECORATION = new RillPlan(EMPTY.columns.coordinates, EMPTY.columns.values, false);

	/** CREEK retains the original liquid rill. A tarn creek and the pool below its waterfall follow natural freezing. */
	public enum Role { CREEK, PLUNGE, TARN_CREEK }

	/** The water grade is the pool surface at a plunge. The fluid settler supplies the sheet from above. */
	public record Column(int x, int z, int bedY, int waterY, Role role) {
		public Column(int x, int z, int bedY, int waterY) {
			this(x, z, bedY, waterY, Role.CREEK);
		}

		public Column {
			Objects.requireNonNull(role);
			long depth = (long) waterY - bedY;
			if (depth < 1 || depth > 5) throw new IllegalArgumentException("Rill water span is outside 1–5 blocks");
			if (bedY < -2032 || waterY > 2031) throw new IllegalArgumentException("Rill heights are outside the Minecraft dimension range");
		}
	}

	private final Columns columns;
	private final boolean wetColumns;
	private final boolean special;

	private RillPlan(long[] coordinates, int[] values, boolean wetColumns) {
		this.columns = new Columns(coordinates, values);
		this.wetColumns = wetColumns;
		boolean tagged = false;
		for (int value : values) {
			if (value % 3 != 0) {
				tagged = true;
				break;
			}
		}
		if (!wetColumns && tagged) throw new IllegalArgumentException("A decoration plan cannot carry river-column roles");
		this.special = tagged;
	}

	public static RillPlan of(Collection<Column> columns) {
		return ordered(columns, true);
	}

	/** Retain the original bytes of experimental decoration plans when copying a saved companion. */
	public static RillPlan legacyDecoration(Collection<Column> columns) {
		return ordered(columns, false);
	}

	private static RillPlan ordered(Collection<Column> source, boolean wet) {
		int count = source.size();
		if (count == 0) return wet ? EMPTY : EMPTY_DECORATION;
		long[] coordinates = new long[count];
		int[] values = new int[count];
		int index = 0;
		for (Column column : source) {
			coordinates[index] = key(column) ^ Z_SIGN;
			values[index++] = pack(column);
		}
		if (index != count) throw new IllegalArgumentException("Rill column count changed");
		sort(coordinates, values);
		for (index = 1; index < count; index++) {
			if (coordinates[index - 1] == coordinates[index]) throw new IllegalArgumentException("Duplicate rill column");
		}
		return new RillPlan(coordinates, values, wet);
	}

	@FunctionalInterface
	public interface ColumnReader {
		Column read(int index) throws IOException;
	}

	/** A saved plan already has canonical order. Fill its final arrays once, without sorting malformed input. */
	public static RillPlan readOrdered(int count, boolean wet, ColumnReader reader) throws IOException {
		if (count == 0) return wet ? EMPTY : EMPTY_DECORATION;
		long[] coordinates = new long[count];
		int[] values = new int[count];
		for (int index = 0; index < count; index++) {
			Column column = reader.read(index);
			coordinates[index] = key(column) ^ Z_SIGN;
			if (index != 0 && coordinates[index - 1] >= coordinates[index]) {
				throw new IllegalArgumentException("Rill artifact columns are out of order or duplicated");
			}
			values[index] = pack(column);
		}
		return new RillPlan(coordinates, values, wet);
	}

	private static long key(Column column) {
		return (long) column.x << 32 | Integer.toUnsignedLong(column.z);
	}

	// At most 4064 bed heights, five depths and three roles. The full range fits an unsigned short.
	static int pack(Column column) {
		int role = switch (column.role) {
			case CREEK -> 0;
			case PLUNGE -> 1;
			case TARN_CREEK -> 2;
		};
		return ((column.bedY + 2032) * 5 + column.waterY - column.bedY - 1) * 3 + role;
	}

	static Column unpack(long key, int packed) {
		int bed = packed / 15 - 2032;
		Role role = switch (packed % 3) {
			case 0 -> Role.CREEK;
			case 1 -> Role.PLUNGE;
			default -> Role.TARN_CREEK;
		};
		return new Column((int) (key >> 32), (int) key, bed, bed + packed / 3 % 5 + 1, role);
	}

	private static long arrayBytes(int count, int width) {
		return Math.addExact(32L, Math.addExact(Math.multiplyExact((long) count, width), 15L) & ~15L);
	}

	/** The shared empty singleton adds no per-plan arrays. */
	public static long bytes(int count) {
		if (count < 0) throw new IllegalArgumentException("Negative rill column count");
		return count == 0 ? 0 : Math.addExact(arrayBytes(count, Long.BYTES), arrayBytes(count, Integer.BYTES));
	}

	public long bytes() {
		return this.columns.bytes();
	}

	/** A new solve retains only the two exact arrays and the RillPlan and Columns shells. */
	public static long aprioriResultBytes() {
		return actualResultBytes(MAXIMUM_PLANNED_COLUMNS);
	}

	/** Use the immutable plan's size only once the planner has returned. */
	public static long actualResultBytes(int columns) {
		checkPlannedColumns(columns);
		return retainedBytes(columns);
	}

	/** Includes both shells for any decoded plan. The reader checks its own format limit. */
	public static long retainedBytes(int columns) {
		return columns == 0 ? 0 : Math.addExact(48L + 64L, bytes(columns));
	}

	private static void checkPlannedColumns(int columns) {
		if (columns < 0 || columns > MAXIMUM_PLANNED_COLUMNS) throw new IllegalArgumentException("Invalid fitted rill count");
	}

	/** Peak array grant across all possible new solves. The last partial capacity can cost more than a full one. */
	public static long aprioriBuilderBytes() {
		return Math.max(actualBuilderBytes(MAXIMUM_PLANNED_COLUMNS), actualBuilderBytes(MAXIMUM_PLANNED_COLUMNS - 1));
	}

	/** Exact peak grant for this final distinct count. Overwrites never grow the builder. */
	public static long actualBuilderBytes(int columns) {
		checkPlannedColumns(columns);
		if (columns == 0) return 0;
		long peak = 0, coordinates = 0, packed = 0;
		int capacity = 0;
		while (capacity < columns) {
			capacity = Builder.nextCapacity(capacity);
			// The directory is dropped first, then coordinates and values are copied one at a time.
			long next = arrayBytes(capacity, Long.BYTES);
			peak = Math.max(peak, Math.addExact(Math.addExact(coordinates, packed), next));
			coordinates = next;
			next = arrayBytes(capacity, Short.BYTES);
			peak = Math.max(peak, Math.addExact(Math.addExact(coordinates, packed), next));
			packed = next;
			long directory = arrayBytes(Builder.indexCapacity(capacity), Integer.BYTES);
			peak = Math.max(peak, Math.addExact(Math.addExact(coordinates, packed), directory));
		}
		if (capacity != columns) {
			long trimmed = arrayBytes(columns, Long.BYTES);
			peak = Math.max(peak, Math.addExact(Math.addExact(coordinates, packed), trimmed));
		}
		return Math.max(peak, Math.addExact(bytes(columns), packed));
	}

	private static final class Columns extends AbstractList<Column> implements RandomAccess {
		private final long[] coordinates;
		private final int[] values;

		Columns(long[] coordinates, int[] values) {
			this.coordinates = coordinates;
			this.values = values;
		}

		long bytes() {
			return RillPlan.bytes(this.size());
		}

		@Override public int size() { return this.coordinates.length; }
		@Override public Column get(int index) { return unpack(this.coordinates[index] ^ Z_SIGN, this.values[index]); }
	}

	private static void sort(long[] coordinates, int[] values) {
		int length = coordinates.length;
		int sorted = 1;
		while (sorted < length && coordinates[sorted - 1] <= coordinates[sorted]) sorted++;
		if (sorted == length) return;
		// In-place paired heapsort needs no permutation or merge workspace.
		for (int i = length / 2 - 1; i >= 0; i--) sift(coordinates, values, i, length);
		for (int i = length - 1; i > 0; i--) {
			long coordinate = coordinates[i];
			int value = values[i];
			coordinates[i] = coordinates[0];
			values[i] = values[0];
			coordinates[0] = coordinate;
			values[0] = value;
			sift(coordinates, values, 0, i);
		}
	}

	private static void sift(long[] coordinates, int[] values, int root, int end) {
		long coordinate = coordinates[root];
		int value = values[root];
		while (root < end / 2) {
			int child = root * 2 + 1;
			if (child + 1 < end && coordinates[child] < coordinates[child + 1]) child++;
			if (coordinate >= coordinates[child]) break;
			coordinates[root] = coordinates[child];
			values[root] = values[child];
			root = child;
		}
		coordinates[root] = coordinate;
		values[root] = value;
	}

	/** Only newly surveyed columns use this bound. Saved plans have their own, larger format limit. */
	static final class Builder implements AutoCloseable {
		private static final int LIMIT = MAXIMUM_PLANNED_COLUMNS;
		private final LongConsumer resize;
		private long[] coordinates;
		private short[] values;
		private int[] slots;
		private int count;
		private boolean closed;

		Builder(LongConsumer resize) {
			this.resize = Objects.requireNonNull(resize);
		}

		long bytes() {
			long bytes = this.coordinates == null ? 0 : arrayBytes(this.coordinates.length, Long.BYTES);
			if (this.values != null) bytes = Math.addExact(bytes, arrayBytes(this.values.length, Short.BYTES));
			if (this.slots != null) bytes = Math.addExact(bytes, arrayBytes(this.slots.length, Integer.BYTES));
			return bytes;
		}

		boolean containsKey(long key) {
			this.requireOpen();
			return this.slots != null && this.slots[this.slot(key ^ Z_SIGN)] != 0;
		}

		void put(long key, Column column) {
			this.requireOpen();
			if (key != key(column)) throw new IllegalArgumentException("Rill column and coordinate do not match");
			long coordinate = key ^ Z_SIGN;
			if (this.slots != null) {
				int previous = this.slots[this.slot(coordinate)];
				if (previous != 0) {
					this.values[previous - 1] = (short) pack(column);
					return;
				}
			}
			if (this.count == LIMIT) throw new IllegalStateException("More rill columns than surveyed sites");
			if (this.coordinates == null || this.count == this.coordinates.length) this.grow();
			this.coordinates[this.count] = coordinate;
			this.values[this.count] = (short) pack(column);
			this.slots[this.slot(coordinate)] = ++this.count;
		}

		int size() { return this.count; }

		/** Whether a column added after the first {@code from} ones lies in the block rectangle, bounds included. */
		boolean plannedSince(int from, int minX, int maxX, int minZ, int maxZ) {
			for (int i = from; i < this.count; i++) {
				long key = this.coordinates[i] ^ Z_SIGN;
				int x = (int) (key >> 32), z = (int) key;
				if (x >= minX && x <= maxX && z >= minZ && z <= maxZ) return true;
			}
			return false;
		}

		private int slot(long coordinate) {
			long mixed = coordinate * 0x9E3779B97F4A7C15L;
			mixed ^= mixed >>> 32;
			int mask = this.slots.length - 1;
			int slot = (int) (mixed ^ mixed >>> 16) & mask;
			while (this.slots[slot] != 0 && this.coordinates[this.slots[slot] - 1] != coordinate) slot = (slot + 1) & mask;
			return slot;
		}

		private static int nextCapacity(int count) {
			return count == 0 ? 16 : Math.min(LIMIT, Math.addExact(count, count < 131072 ? count : count / 8));
		}

		private static int indexCapacity(int capacity) {
			int index = 32;
			while (capacity > Math.multiplyExact(index / 8, 5)) index = Math.multiplyExact(index, 2);
			return index;
		}

		private void grow() {
			// Drop the index first. Copy one array at a time, charging old and new until the copy returns.
			int next = nextCapacity(this.count);
			if (this.slots != null) {
				this.slots = null;
				this.resize.accept(this.bytes());
			}
			this.reserve(next, Long.BYTES);
			this.coordinates = this.coordinates == null ? new long[next] : Arrays.copyOf(this.coordinates, next);
			this.resize.accept(this.bytes());
			this.reserve(next, Short.BYTES);
			this.values = this.values == null ? new short[next] : Arrays.copyOf(this.values, next);
			this.resize.accept(this.bytes());
			int index = indexCapacity(next);
			this.reserve(index, Integer.BYTES);
			this.slots = new int[index];
			for (int i = 0; i < this.count; i++) this.slots[this.slot(this.coordinates[i])] = i + 1;
		}

		private void reserve(int count, int width) {
			this.resize.accept(Math.addExact(this.bytes(), arrayBytes(count, width)));
		}

		/** Transfer the exact result capacity to the caller. Closing after handoff leaves that grant intact. */
		RillPlan finish() {
			this.requireOpen();
			if (this.count == 0) {
				this.closed = true;
				return EMPTY;
			}
			this.slots = null;
			this.resize.accept(this.bytes());
			if (this.coordinates.length != this.count) {
				this.reserve(this.count, Long.BYTES);
				this.coordinates = Arrays.copyOf(this.coordinates, this.count);
				this.resize.accept(this.bytes());
			}
			this.reserve(this.count, Integer.BYTES);
			int[] packed = new int[this.count];
			for (int i = 0; i < packed.length; i++) packed[i] = Short.toUnsignedInt(this.values[i]);
			this.values = null;
			this.resize.accept(RillPlan.bytes(this.count));
			sort(this.coordinates, packed);
			var result = new RillPlan(this.coordinates, packed, true);
			this.coordinates = null;
			this.closed = true;
			return result;
		}

		private void requireOpen() {
			if (this.closed) throw new IllegalStateException("Rill plan builder is closed");
		}

		@Override
		public void close() {
			if (this.closed) return;
			this.closed = true;
			this.coordinates = null;
			this.values = null;
			this.slots = null;
			this.resize.accept(0);
		}
	}

	/** Only plans fitted for the river column pipeline author wet overlay columns. */
	public boolean isRiverColumnPlan() {
		return this.wetColumns;
	}

	public boolean hasSpecialRoles() {
		return this.special;
	}

	/** Ordered by x, then z, in signed world coordinates. */
	public List<Column> columns() {
		return this.columns.isEmpty() ? List.of() : this.columns;
	}

	public boolean isEmpty() {
		return this.columns.isEmpty();
	}

	public @Nullable Column at(int x, int z) {
		long coordinate = (long) x << 32 | Integer.toUnsignedLong(z ^ Integer.MIN_VALUE);
		int index = Arrays.binarySearch(this.columns.coordinates, coordinate);
		return index < 0 ? null : this.columns.get(index);
	}

	@Override
	public boolean equals(Object other) {
		return other == this || other instanceof RillPlan plan && this.wetColumns == plan.wetColumns
			&& Arrays.equals(this.columns.coordinates, plan.columns.coordinates) && Arrays.equals(this.columns.values, plan.columns.values);
	}

	@Override
	public int hashCode() {
		return 31 * this.columns.hashCode() + Boolean.hashCode(this.wetColumns);
	}
}
