package raccoonman.reterraforged.world.worldgen.hydrology.domain;

import java.util.BitSet;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.IntToLongFunction;
import java.util.function.LongConsumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

/** Complete raw 256-grid LAND observations over a region's outward-aligned bounding box plus 768 blocks. */
public final class CoarseLandObservations {
	public static final int SPACING = CanonicalLandmassResolver.COARSE_SPACING;
	private static final int RADIUS = FineLandComponents.ATTACHMENT_RADIUS;
	private static final int MIN_GRID = Math.ceilDiv(Integer.MIN_VALUE, SPACING), MAX_GRID = Math.floorDiv(Integer.MAX_VALUE, SPACING);
	private static final int MAX_SIDE = Math.ceilDiv(CanonicalLandmassResolver.Limits.PRODUCTION.maxExtentBlocks() + 2 * RADIUS, SPACING) + 3;
	/** Rows one part of a shared capture covers. */
	private static final int PART_ROWS = 4;
	private final int minX, minZ, width, height;
	private final long[] words;
	private final int landCount;

	private CoarseLandObservations(int minX, int minZ, int width, int height, long[] words) {
		this.minX = minX; this.minZ = minZ; this.width = width; this.height = height; this.words = words;
		int count = 0;
		for (long word : words) count += Long.bitCount(word);
		this.landCount = count;
	}

	/** Coordinates are packed-grid coordinates, not blocks. Bits are row-major, least-significant bit first. */
	public int minX() { return this.minX; }
	public int minZ() { return this.minZ; }
	public int width() { return this.width; }
	public int height() { return this.height; }
	public int wordCount() { return this.words.length; }
	public long word(int index) { return this.words[index]; }
	public int landCount() { return this.landCount; }
	public long retainedBytes() { return bytes(this.words.length); }

	/** -1 is outside this complete observation window; inside, 0 is SEA and 1 is LAND. */
	public int sample(int gridX, int gridZ) {
		long x = (long) gridX - this.minX, z = (long) gridZ - this.minZ;
		if (x < 0 || z < 0 || x >= this.width || z >= this.height) return -1;
		int index = (int) z * this.width + (int) x;
		return (this.words[index >>> 6] & (1L << (index & 63))) == 0 ? 0 : 1;
	}

	public static CoarseLandObservations capture(HydrologyBounds regionBounds, TerrainSurfaceSampler sampler,
		BooleanSupplier cancelled, LongConsumer requireBytes) {
		Objects.requireNonNull(sampler); Objects.requireNonNull(cancelled); Objects.requireNonNull(requireBytes);
		Window window = window(regionBounds);
		int count = validate(window.minX, window.minZ, window.width, window.height);
		requireBytes.accept(bytes(count));
		long[] words = new long[count];
		var sample = new TerrainSurfaceSampler.Sample();
		for (int z = 0; z < window.height; z++) {
			check(cancelled);
			for (int x = 0; x < window.width; x++) {
				int index = z * window.width + x;
				if ((index & 1023) == 0) check(cancelled);
				sampler.sample((window.minX + x) * SPACING, (window.minZ + z) * SPACING, sample);
				if (sample.land()) words[index >>> 6] |= 1L << (index & 63);
			}
		}
		check(cancelled);
		return new CoarseLandObservations(window.minX, window.minZ, window.width, window.height, words);
	}

	/**
	 * As above, with a pool's help. A supplier gives one part's reader of LAND at 256-grid coordinates: {@code own} is asked on the calling
	 * thread, {@code helper} on any thread; both read the same terrain.
	 */
	static CoarseLandObservations capture(HydrologyBounds regionBounds, @Nullable Executor pool, Supplier<NearestCoarseLand.GridLand> own,
		Supplier<NearestCoarseLand.GridLand> helper, BooleanSupplier cancelled, LongConsumer requireBytes) {
		Window window = window(regionBounds);
		int count = validate(window.minX, window.minZ, window.width, window.height);
		requireBytes.accept(bytes(count));
		long[] words = new long[count];
		var parts = SharedParts.evaluate(pool, Math.ceilDiv(window.height, PART_ROWS), part -> {
			check(cancelled);
			return rows(window, part, own.get());
		}, part -> rows(window, part, helper.get()));
		for (int part = 0, first = 0; part < parts.count(); part++, first += PART_ROWS * window.width) {
			var land = parts.get(part);
			for (int bit = land.nextSetBit(0); bit >= 0; bit = land.nextSetBit(bit + 1)) words[first + bit >>> 6] |= 1L << (first + bit & 63);
		}
		check(cancelled);
		return new CoarseLandObservations(window.minX, window.minZ, window.width, window.height, words);
	}

	private static BitSet rows(Window window, int part, NearestCoarseLand.GridLand land) {
		var bits = new BitSet();
		for (int z = part * PART_ROWS, at = 0; z < Math.min(window.height, (part + 1) * PART_ROWS); z++) {
			for (int x = 0; x < window.width; x++, at++) if (land.land(window.minX + x, window.minZ + z)) bits.set(at);
		}
		return bits;
	}

	public static CoarseLandObservations restore(int minX, int minZ, int width, int height, long[] words) {
		Objects.requireNonNull(words);
		if (words.length != validate(minX, minZ, width, height)) throw new IllegalArgumentException("Wrong coarse observation word count");
		return restore(minX, minZ, width, height, i -> words[i], ignored -> {});
	}

	/** Reports the standalone observation payload before reading each word exactly once into private storage. */
	public static CoarseLandObservations restore(int minX, int minZ, int width, int height, IntToLongFunction wordAt, LongConsumer requireBytes) {
		Objects.requireNonNull(wordAt); Objects.requireNonNull(requireBytes);
		int count = validate(minX, minZ, width, height);
		requireBytes.accept(bytes(count));
		long[] words = new long[count];
		for (int i = 0; i < count; i++) words[i] = wordAt.applyAsLong(i);
		int remainder = width * height & 63;
		if (remainder != 0 && words[count - 1] >>> remainder != 0) throw new IllegalArgumentException("Nonzero coarse observation tail bits");
		return new CoarseLandObservations(minX, minZ, width, height, words);
	}

	void requireCoverage(HydrologyBounds bounds) {
		Window expected = window(bounds);
		if (this.minX != expected.minX || this.minZ != expected.minZ || this.width != expected.width || this.height != expected.height) {
			throw new IllegalArgumentException("Coarse observations do not cover the exact region-plus-768 window");
		}
	}

	private static int validate(int minX, int minZ, int width, int height) {
		if (width < 1 || height < 1 || width > MAX_SIDE || height > MAX_SIDE || minX < MIN_GRID || minZ < MIN_GRID
			|| (long) minX + width - 1 > MAX_GRID || (long) minZ + height - 1 > MAX_GRID) {
			throw new IllegalArgumentException("Invalid coarse observation geometry");
		}
		return Math.toIntExact(Math.ceilDiv((long) width * height, Long.SIZE));
	}

	private static Window window(HydrologyBounds bounds) {
		Objects.requireNonNull(bounds);
		long minX = Math.max(MIN_GRID, Math.floorDiv((long) bounds.minX() - RADIUS, SPACING));
		long minZ = Math.max(MIN_GRID, Math.floorDiv((long) bounds.minZ() - RADIUS, SPACING));
		long maxX = Math.min(MAX_GRID, Math.ceilDiv((long) bounds.maxX() + RADIUS, SPACING));
		long maxZ = Math.min(MAX_GRID, Math.ceilDiv((long) bounds.maxZ() + RADIUS, SPACING));
		return new Window((int) minX, (int) minZ, Math.toIntExact(maxX - minX + 1), Math.toIntExact(maxZ - minZ + 1));
	}
	private static long bytes(int words) { return 96L + 8L * words; }
	private static void check(BooleanSupplier cancelled) {
		if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new CancellationException("Coarse observations cancelled");
	}
	private record Window(int minX, int minZ, int width, int height) {}
}
