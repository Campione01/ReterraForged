package raccoonman.reterraforged.gate;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.terrain.Terrain;

/**
 * FNV-1a hashes of every instance field of {@link Cell}, one hash per field, over a sequence of cells. Fields are found by
 * reflection so a field added later is hashed too; the gate then requires such a field to keep its default value.
 */
final class CellHashes {
	static final long FNV_OFFSET = 0xCBF29CE484222325L;
	static final long FNV_PRIME = 0x100000001B3L;
	static final List<Field> FIELDS = cellFields();
	private static final Cell DEFAULTS = new Cell();

	final long[] hashes = new long[FIELDS.size()];
	final boolean[] allDefault = new boolean[FIELDS.size()];
	int count;

	CellHashes() {
		java.util.Arrays.fill(this.hashes, FNV_OFFSET);
		java.util.Arrays.fill(this.allDefault, true);
	}

	void add(Cell cell) {
		try {
			for (int i = 0; i < FIELDS.size(); i++) {
				Field field = FIELDS.get(i);
				long value = encode(field.get(cell));
				this.hashes[i] = mix(this.hashes[i], value);
				if (this.allDefault[i] && value != encode(field.get(DEFAULTS))) {
					this.allDefault[i] = false;
				}
			}
		} catch (IllegalAccessException e) {
			throw new IllegalStateException(e);
		}
		this.count++;
	}

	static long mix(long hash, long value) {
		for (int shift = 0; shift < 64; shift += 8) {
			hash = (hash ^ ((value >>> shift) & 0xFF)) * FNV_PRIME;
		}
		return hash;
	}

	static long encode(Object value) {
		if (value instanceof Float f) {
			return Float.floatToRawIntBits(f) & 0xFFFFFFFFL;
		}
		if (value instanceof Double d) {
			return Double.doubleToRawLongBits(d);
		}
		if (value instanceof Byte b) {
			return b & 0xFFL;
		}
		if (value instanceof Short sh) {
			return sh & 0xFFFFL;
		}
		if (value instanceof Integer i) {
			return i & 0xFFFFFFFFL;
		}
		if (value instanceof Long l) {
			return l;
		}
		if (value instanceof Boolean b) {
			return b ? 1L : 0L;
		}
		if (value == null) {
			return 0x6E756C6CL;
		}
		if (value instanceof Terrain terrain) {
			return terrain.getName().hashCode() & 0xFFFFFFFFL;
		}
		if (value instanceof Enum<?> e) {
			return e.name().hashCode() & 0xFFFFFFFFL;
		}
		throw new IllegalStateException("No gate encoding for Cell field type " + value.getClass().getName());
	}

	/**
	 * "field=hash" for every field, plus the cell count. A field that kept its default in every cell is written "~field=hash":
	 * the gate accepts it when the golden predates the field, so new Cell fields pass while REALISTIC is off and fail otherwise.
	 */
	String describe() {
		StringBuilder text = new StringBuilder("n=").append(this.count);
		for (int i = 0; i < FIELDS.size(); i++) {
			text.append(' ').append(this.allDefault[i] ? "~" : "").append(FIELDS.get(i).getName()).append('=').append(String.format("%016x", this.hashes[i]));
		}
		return text.toString();
	}

	private static List<Field> cellFields() {
		List<Field> fields = new ArrayList<>();
		for (Field field : Cell.class.getDeclaredFields()) {
			if (!Modifier.isStatic(field.getModifiers())) {
				field.setAccessible(true);
				fields.add(field);
			}
		}
		fields.sort(Comparator.comparing(Field::getName));
		return List.copyOf(fields);
	}
}
