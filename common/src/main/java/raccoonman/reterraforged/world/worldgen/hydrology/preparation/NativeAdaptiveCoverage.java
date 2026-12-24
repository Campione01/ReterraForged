package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.Arrays;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeCensusMetrics.Phase;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Coverage;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreparationFingerprints;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;

/** Exact native row runs with an owned drainage projection for unattached land. */
public final class NativeAdaptiveCoverage {
	private static final int SHIFT = 16, CHUNK = 1 << SHIFT, CHUNK_MASK = CHUNK - 1;
	private static final int MAX_RUNS = 1 << 24;
	private static final int ENCODING_COLUMNS = 1 << 20;
	// Native axes are at most 2^19 columns. The sign bit is free above the legacy endpoint and kind.
	private static final int UNATTACHED = Integer.MIN_VALUE;
	private static final int KIND_MASK = 3, TYPE_MASK = UNATTACHED | KIND_MASK;
	private static final Kind[] KINDS = Kind.values();

	private static int encode(int endOffset, int type) { return endOffset << 2 | type; }

	private static int endOffset(int entry) { return (entry & ~UNATTACHED) >>> 2; }

	@FunctionalInterface
	interface ColumnKind {
		Kind at(int x, int z);

		default void finish() {}
	}

	@FunctionalInterface
	interface Bands { ColumnKind sample(int fromZ, int toZ); }

	interface EncodedBand {
		void encode(int z, RowRuns row);
		void accept(int z, int x0, int x1, Kind kind);
		void finish();
	}

	@FunctionalInterface
	interface EncodedBands { EncodedBand sample(int fromZ, int toZ); }

	/** Worker-private maximal runs with relative right endpoints, in the persisted bit layout. */
	static final class RowRuns {
		private final int width;
		private int[] entries;
		private int count;

		RowRuns(int width) {
			this.width = width;
			this.entries = new int[Math.min(width, 16)];
		}

		void add(int endOffset, Kind kind) {
			this.add(endOffset, kind.ordinal());
		}

		void addUnattached(int endOffset) {
			this.add(endOffset, UNATTACHED | Kind.OWNED.ordinal());
		}

		private void add(int endOffset, int type) {
			int value = encode(endOffset, type);
			if (this.count > 0 && (this.entries[this.count - 1] & TYPE_MASK) == type) {
				this.entries[this.count - 1] = value;
				return;
			}
			if (this.count == this.entries.length) this.entries = Arrays.copyOf(this.entries, Math.min(this.width, 2 * this.count));
			this.entries[this.count++] = value;
		}
	}

	static long encodingWorkspace(int width, int depth) {
		int rows = Math.min(depth, Math.max(1, ENCODING_COLUMNS / width));
		// A growing row can briefly hold its previous and next buffers at once.
		return (8L * width + 96L) * rows;
	}

	private final Bounds bounds;
	private final SolveControl control;
	private final int[] rows;
	private final int[][] runs;
	private final int runLimit;
	private final Coverage total;
	private int count;
	private int unattachedRunCount;

	static long estimatedBytes(Bounds bounds) {
		long capacity = Math.min(bounds.area(), MAX_RUNS);
		return 4L * (1L + bounds.z1() - bounds.z0()) + 4L * capacity + 32L * Math.ceilDiv(capacity, CHUNK);
	}

	long unusedCapacityBytes() { return unusedCapacityBytes(this.runLimit, this.count); }

	/** What of {@link #estimatedBytes} a coverage gives back that needs one of {@code share} runs that it could have. */
	static long expectedUnusedBytes(Bounds bounds, int share) {
		long limit = Math.min(bounds.area(), MAX_RUNS);
		return unusedCapacityBytes(limit, Math.ceilDiv(limit, share));
	}

	private static long unusedCapacityBytes(long limit, long count) {
		// The row index and references survive. Only the unallocated tail of the run storage is spare.
		return (limit - Math.min(limit, Math.ceilDiv(count, CHUNK) * CHUNK)) * Integer.BYTES;
	}

	NativeAdaptiveCoverage(Bounds bounds, SolveControl control, ColumnKind source) {
		this(bounds, control, bounds.z1() - bounds.z0(), (fromZ, toZ) -> source);
	}

	NativeAdaptiveCoverage(Bounds bounds, SolveControl control, int bandRows, Bands bands) {
		this(bounds, control, bandRows, bands, null, null, null);
	}

	NativeAdaptiveCoverage(Bounds bounds, SolveControl control, int bandRows, RowParallel parallel,
		NativeCensusMetrics metrics, EncodedBands bands) {
		this(bounds, control, bandRows, null, parallel, metrics, bands);
	}

	private NativeAdaptiveCoverage(Bounds bounds, SolveControl control, int bandRows, Bands scalar, RowParallel parallel,
		NativeCensusMetrics metrics, EncodedBands bands) {
		this.bounds = bounds;
		this.control = control;
		this.runLimit = (int) Math.min(bounds.area(), MAX_RUNS);
		this.rows = new int[bounds.z1() - bounds.z0() + 1];
		this.runs = new int[Math.ceilDiv(this.runLimit, CHUNK)][];
		long[] counts = new long[KINDS.length];
		for (int from = bounds.z0(); from < bounds.z1();) {
			control.check();
			int to = from + Math.min(bandRows - Math.floorMod(from, bandRows), bounds.z1() - from);
			if (bands == null) {
				ColumnKind source = scalar.sample(from, to);
				for (int z = from; z < to; z++) this.appendRow(z, source, counts);
				source.finish();
			} else {
				EncodedBand band = bands.sample(from, to);
				this.encodeBand(from, to, band, parallel, metrics, counts);
				metrics.measure(Phase.REMEMBER, band::finish);
			}
			from = to;
		}
		this.rows[this.rows.length - 1] = this.count;
		this.total = counts(counts);
		if (metrics != null) metrics.exactOwnership = this.withUnattachedRuns(BlockFacts.EMPTY);
	}

	private void encodeBand(int from, int to, EncodedBand band, RowParallel parallel, NativeCensusMetrics metrics, long[] counts) {
		int width = this.bounds.x1() - this.bounds.x0();
		int batch = Math.max(1, ENCODING_COLUMNS / width);
		for (int first = from; first < to;) {
			int z0 = first;
			RowRuns[] result = new RowRuns[Math.min(to - first, batch)];
			metrics.measure(Phase.ENCODE_ROWS, () -> parallel.forTasks(result.length, i -> {
				var row = new RowRuns(width);
				band.encode(z0 + i, row);
				result[i] = row;
			}));
			metrics.measure(Phase.MERGE_AND_PINS, () -> {
				for (int i = 0; i < result.length; i++) {
					this.control.check();
					int z = z0 + i, left = this.bounds.x0();
					this.rows[z - this.bounds.z0()] = this.count;
					RowRuns row = result[i];
					for (int j = 0; j < row.count; j++) {
						int entry = row.entries[j], end = this.bounds.x0() + endOffset(entry);
						Kind kind = KINDS[entry & KIND_MASK];
						band.accept(z, left, end, kind);
						this.addEntry(entry);
						counts[kind.ordinal()] += end - left;
						left = end;
					}
					metrics.encodedRows++;
					metrics.rowRuns += row.count;
				}
			});
			first += result.length;
		}
	}

	private void appendRow(int z, ColumnKind source, long[] counts) {
		this.control.check();
		this.rows[z - this.bounds.z0()] = this.count;
		int start = this.bounds.x0();
		Kind previous = source.at(start, z);
		for (int x = start + 1; x < this.bounds.x1(); x++) {
			if (((x - this.bounds.x0()) & 0xfff) == 0) this.control.check();
			Kind kind = source.at(x, z);
			if (kind == previous) continue;
			this.addEntry(encode(x - this.bounds.x0(), previous.ordinal()));
			counts[previous.ordinal()] += x - start;
			start = x;
			previous = kind;
		}
		this.addEntry(encode(this.bounds.x1() - this.bounds.x0(), previous.ordinal()));
		counts[previous.ordinal()] += this.bounds.x1() - start;
	}

	private void addEntry(int entry) {
		if (this.count == this.runLimit) {
			throw new Refusal(Reason.NODE_LIMIT, "native exact coverage exceeds " + this.runLimit + " row runs");
		}
		int chunk = this.count >>> SHIFT;
		int at = this.count & CHUNK_MASK;
		if (at == 0) this.runs[chunk] = new int[Math.min(CHUNK, this.runLimit - this.count)];
		this.runs[chunk][at] = entry;
		this.count++;
		if ((entry & UNATTACHED) != 0) this.unattachedRunCount++;
	}

	private int entry(int run) { return this.runs[run >>> SHIFT][run & CHUNK_MASK]; }

	String fingerprint() {
		return PreparationFingerprints.digest("native-owned-runs/v1", output -> {
			output.writeInt(this.bounds.x0());
			output.writeInt(this.bounds.z0());
			output.writeInt(this.bounds.x1());
			output.writeInt(this.bounds.z1());
			output.writeInt(this.count);
			for (int row : this.rows) output.writeInt(row);
			for (int i = 0; i < this.count; i++) {
				if ((i & 4095) == 0) this.control.check();
				output.writeInt(this.entry(i));
			}
		});
	}

	int end(int run) { return this.bounds.x0() + endOffset(this.entry(run)); }

	Kind kind(int run) { return KINDS[this.entry(run) & KIND_MASK]; }

	int runAt(int x, int z) {
		int row = z - this.bounds.z0(), offset = x - this.bounds.x0();
		int left = this.rows[row], right = this.rows[row + 1] - 1;
		while (left < right) {
			int mid = (left + right) >>> 1;
			if (endOffset(this.entry(mid)) > offset) right = mid;
			else left = mid + 1;
		}
		return left;
	}

	Kind kindAt(int x, int z) { return this.kind(this.runAt(x, z)); }

	boolean unattachedAt(int x, int z) { return (this.entry(this.runAt(x, z)) & UNATTACHED) != 0; }

	int unattachedRuns() { return this.unattachedRunCount; }

	BlockFacts withUnattachedRuns(BlockFacts facts) {
		if (this.unattachedRunCount == 0) return facts;
		return facts.withUnattachedRuns(this.unattachedRunCount, sink -> {
			for (int row = 0; row < this.rows.length - 1; row++) {
				this.control.check();
				int left = this.bounds.x0(), z = this.bounds.z0() + row;
				for (int run = this.rows[row]; run < this.rows[row + 1]; run++) {
					int entry = this.entry(run), end = this.bounds.x0() + endOffset(entry);
					if ((entry & UNATTACHED) != 0) sink.add(z, left, end);
					left = end;
				}
			}
		});
	}

	/** World coordinates, right endpoint exclusive. Unattached is a flag on OWNED,
	 * not a substitute for a missing position. Every clipped column occurs once. */
	@FunctionalInterface
	public interface ExactRun {
		void accept(int z, int left, int right, Kind kind, boolean unattached);
	}

	/** F6 consumes this stream while the native frame is held. No dense expansion,
	 * extrapolation into page padding or reconstruction from a coarse leaf. */
	public void visitRuns(Bounds clip, ExactRun sink) {
		if (!this.bounds.contains(clip.x0(), clip.z0()) || !this.bounds.contains(clip.x1() - 1, clip.z1() - 1)) {
			throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "outside native coverage: " + clip);
		}
		for (int z = clip.z0(); z < clip.z1(); z++) {
			this.control.check();
			int run = this.runAt(clip.x0(), z);
			for (int x = clip.x0(); x < clip.x1(); run++) {
				int entry = this.entry(run);
				int right = Math.min(clip.x1(), this.bounds.x0() + endOffset(entry));
				sink.accept(z, x, right, KINDS[entry & KIND_MASK], (entry & UNATTACHED) != 0);
				x = right;
			}
		}
	}

	/** Exact runs clipped to [x0,x1), with endpoints relative to x0 for comparison across frames. */
	int[] encodedRow(int x0, int x1, int z) {
		int first = this.runAt(x0, z), last = this.runAt(x1 - 1, z);
		int[] entries = new int[last - first + 1];
		for (int i = 0; i < entries.length; i++) {
			int entry = this.entry(first + i);
			int end = Math.min(x1, this.bounds.x0() + endOffset(entry));
			entries[i] = encode(end - x0, entry & TYPE_MASK);
		}
		return entries;
	}

	void fillSeaRow(int x0, int x1, int z, int[] destination, int offset) {
		int run = this.runAt(x0, z);
		for (int x = x0; x < x1; run++) {
			int end = Math.min(x1, this.end(run));
			int count = end - x;
			Arrays.fill(destination, offset, offset + count, this.kind(run) == Kind.SEA ? 0 : -1);
			x = end;
			offset += count;
		}
	}

	boolean touchesOwned(int x, int z) {
		int x0 = Math.max(this.bounds.x0(), x - 1), x1 = Math.min(this.bounds.x1() - 1, x + 1);
		int z0 = Math.max(this.bounds.z0(), z - 1), z1 = Math.min(this.bounds.z1() - 1, z + 1);
		for (int j = z0; j <= z1; j++) {
			for (int run = this.runAt(x0, j); ; run++) {
				if (this.kind(run) == Kind.OWNED) return true;
				if (this.end(run) > x1) break;
			}
		}
		return false;
	}

	Coverage coverage(Bounds support) {
		if (support.equals(this.bounds)) return this.total;
		if (!this.bounds.contains(support.x0(), support.z0()) || !this.bounds.contains(support.x1() - 1, support.z1() - 1)) {
			throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native support outside its admitted frame: " + support);
		}
		long[] counts = new long[KINDS.length];
		for (int z = support.z0(); z < support.z1(); z++) {
			this.control.check();
			int run = this.runAt(support.x0(), z);
			for (int x = support.x0(); x < support.x1(); run++) {
				int end = Math.min(support.x1(), this.end(run));
				counts[this.entry(run) & KIND_MASK] += end - x;
				x = end;
			}
		}
		return counts(counts);
	}

	private static Coverage counts(long[] counts) {
		return new Coverage(counts[Kind.OWNED.ordinal()], counts[Kind.SEA.ordinal()],
			counts[Kind.FOREIGN.ordinal()], counts[Kind.GUARD.ordinal()]);
	}
}
