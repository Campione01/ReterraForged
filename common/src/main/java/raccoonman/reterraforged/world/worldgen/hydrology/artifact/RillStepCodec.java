package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.MessageDigest;

import org.jetbrains.annotations.Nullable;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactStreams.BoundedInput;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry.OwnedBox;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan.Column;

/** Signed steps from the previous column in canonical order, starting at (0, 0, 0). */
final class RillStepCodec implements RillPlan.ColumnReader {
	// A coordinate can cross the entire signed int range. The bed step shares its low five bits with the role and depth.
	private static final int COORDINATE_BYTES = 5;
	private static final int GRADE_BYTES = 3;
	private static final int MAXIMUM_STEP = 2 * COORDINATE_BYTES + GRADE_BYTES;
	private final BoundedInput payload;
	private final ByteBuffer page;
	private final MessageDigest hash;
	private final @Nullable OwnedBox bounds;
	private int x, z, bed;

	private RillStepCodec(BoundedInput payload, ByteBuffer page, MessageDigest hash, @Nullable OwnedBox bounds) {
		this.payload = payload;
		this.page = page;
		this.hash = hash;
		this.bounds = bounds;
	}

	static boolean fits(int count, int bytes) {
		return count > 0 && bytes >= 3 * count && bytes <= MAXIMUM_STEP * count;
	}

	static int bodyBytes(RillPlan plan) {
		int bytes = 0;
		int x = 0, z = 0, bed = 0;
		for (int i = 0; i < plan.columns().size(); i++) {
			Column column = plan.columns().get(i);
			bytes += width(delta(column.x(), x)) + width(delta(column.z(), z)) + width(grade(column, bed));
			x = column.x();
			z = column.z();
			bed = column.bedY();
		}
		return bytes;
	}

	static int write(ByteBuffer output, RillPlan plan, int index) {
		Column previous = index == 0 ? null : plan.columns().get(index - 1);
		int x = previous == null ? 0 : previous.x();
		int z = previous == null ? 0 : previous.z();
		int bed = previous == null ? 0 : previous.bedY();
		while (index < plan.columns().size()) {
			Column column = plan.columns().get(index);
			long dx = delta(column.x(), x), dz = delta(column.z(), z), grade = grade(column, bed);
			if (output.remaining() < MAXIMUM_STEP && output.remaining() < width(dx) + width(dz) + width(grade)) break;
			put(output, dx);
			put(output, dz);
			put(output, grade);
			x = column.x();
			z = column.z();
			bed = column.bedY();
			index++;
		}
		return index;
	}

	private static long grade(Column column, int bed) {
		return delta(column.bedY(), bed) << 5 | column.stepTag();
	}

	private static long delta(int current, int previous) {
		long step = (long) current - previous;
		return (step << 1) ^ (step >> 63);
	}

	private static int width(long value) {
		return (Long.SIZE - Long.numberOfLeadingZeros(value | 1L) + 6) / 7;
	}

	private static void put(ByteBuffer output, long value) {
		while (value >= 128) {
			output.put((byte) (value | 128));
			value >>>= 7;
		}
		output.put((byte) value);
	}

	static RillPlan read(BoundedInput payload, ByteBuffer page, MessageDigest hash, int count, @Nullable OwnedBox bounds) throws IOException {
		var steps = new RillStepCodec(payload, page, hash, bounds);
		RillPlan plan = RillPlan.readOrdered(count, true, true, steps);
		if (page.hasRemaining() || payload.remaining() != 0) throw new RequiredArtifactException("Trailing rill steps");
		return plan;
	}

	@Override
	public Column read(int index) throws IOException {
		this.x = advance(this.x, this.next(COORDINATE_BYTES));
		this.z = advance(this.z, this.next(COORDINATE_BYTES));
		if (this.bounds != null && (this.x < this.bounds.minX() || this.x > this.bounds.maxX()
			|| this.z < this.bounds.minZ() || this.z > this.bounds.maxZ())) {
			throw new RequiredArtifactException("Rill step " + index + " at (" + this.x + ", " + this.z + ") is outside the landmass owned box");
		}
		long grade = this.next(GRADE_BYTES);
		this.bed = advance(this.bed, grade >>> 5);
		return Column.fromStep(this.x, this.z, this.bed, (int) (grade & 31));
	}

	private static int advance(int previous, long encoded) throws RequiredArtifactException {
		long coordinate = previous + ((encoded >>> 1) ^ -(encoded & 1));
		if (coordinate != (int) coordinate) throw new RequiredArtifactException("Rill step overflows a coordinate");
		return (int) coordinate;
	}

	private long next(int limit) throws IOException {
		long value = 0;
		for (int i = 0; i < limit; i++) {
			if (!this.page.hasRemaining()) {
				int length = Math.min(this.page.capacity(), this.payload.remaining());
				if (length == 0) throw new RequiredArtifactException("Truncated rill step");
				RillPlanArtifact.readPage(this.payload, this.page, length, this.hash);
			}
			int part = Byte.toUnsignedInt(this.page.get());
			value |= (long) (part & 127) << (7 * i);
			if (part < 128) {
				if (i > 0 && part == 0) throw new RequiredArtifactException("Noncanonical rill step");
				return value;
			}
		}
		throw new RequiredArtifactException("Overlong rill step");
	}
}
