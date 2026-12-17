package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

import raccoonman.reterraforged.world.worldgen.hydrology.preparation.NativeAdaptivePasses.Proof;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Bounds;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Leaf;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Reason;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Refusal;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveDrainage.Sample;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveWorkingSurface;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

/** Captures terrain frame reads on the coordinator, then evaluates independent local minimax problems. */
final class NativeProofBatch {
	static final int MAX_COLUMNS = 1 << 17;

	private static final class Pending implements NativeAdaptivePasses.Value {
		private final long bytes;
		private Proof proof;
		private RuntimeException failure;

		Pending(Bounds box) { this.bytes = 224L + 4L * NativeAdaptivePasses.perimeterSize(box); }
		@Override public long estimatedBytes() { return this.bytes; }
		@Override public Proof result() {
			if (this.failure != null) throw this.failure;
			if (this.proof == null) throw new IllegalStateException("native proof was read before its worker barrier");
			return this.proof;
		}
	}

	private record Job(Leaf leaf, float[] raw, Pending pending) {
		void run(AdaptiveWorkingSurface view, NativeAdaptivePasses passes) {
			try {
				Bounds box = this.leaf.bounds();
				int width = box.x1() - box.x0();
				for (int z = box.z0(); z < box.z1(); z++) {
					int at = (z - box.z0()) * width;
					int failed = view.projectRow(box.x0(), z, this.raw, at, at + width);
					if (failed >= 0) throw missing(box.x0() + (failed - at), z);
				}
				this.pending.proof = passes.projected(box, this.leaf.site(),
					Math.toIntExact(this.leaf.coverage().owned()), this.raw);
				if (this.pending.proof == null) throw new Refusal(Reason.UNCERTIFIED_LEAF, "native proposed support is disconnected at " + box);
			} catch (RuntimeException failure) {
				this.pending.failure = failure;
			}
		}
	}

	private final AdaptiveWorkingSurface view;
	private final RowParallel rows;
	private final ArrayList<Job> jobs = new ArrayList<>();
	private record Registration(Leaf leaf, NativeAdaptivePasses.Value value) {}
	private final ArrayList<Registration> registrations = new ArrayList<>();
	private final BiConsumer<Leaf, Sample> remember;
	private int columns;

	NativeProofBatch(AdaptiveWorkingSurface view, RowParallel rows, BiConsumer<Leaf, Sample> remember) {
		this.view = view;
		this.rows = rows;
		this.remember = remember;
	}

	static float height(AdaptiveWorkingSurface view, int x, int z, float raw) {
		float height = view.elevation(x, z, raw);
		if (!Float.isFinite(height)) throw missing(x, z);
		return height;
	}

	private static Refusal missing(int x, int z) {
		return new Refusal(Reason.MISSING_SURFACE, "uncertified native working elevation at " + x + ", " + z);
	}

	NativeAdaptivePasses.Value stage(Leaf leaf, NativeAdaptiveCoverage coverage, Consumer<Bounds> prefill,
		NativeAdaptivePasses.Height terrain, SolveControl control) {
		Bounds box = leaf.bounds();
		int size = Math.toIntExact(box.area());
		if (this.columns + size > MAX_COLUMNS) this.finish();
		boolean full = leaf.coverage().owned() == size;
		if (full) prefill.accept(box);
		float[] raw = new float[size];
		int at = 0, owned = full ? size : 0;
		try {
			for (int z = box.z0(); z < box.z1(); z++) {
				control.check();
				if (full) {
					int width = box.x1() - box.x0();
					if (terrain instanceof NativeAdaptiveTerrain frames && frames.copyLoadedRow(box.x0(), z, raw, at, width)) {
						at += width;
						continue;
					}
					for (int x = box.x0(); x < box.x1(); x++, at++) raw[at] = terrain.at(x, z);
				} else {
					int run = coverage.runAt(box.x0(), z);
					for (int x = box.x0(); x < box.x1(); run++) {
						int end = Math.min(box.x1(), coverage.end(run));
						if (coverage.kind(run) == Kind.OWNED) {
							owned += end - x;
							for (; x < end; x++, at++) raw[at] = terrain.at(x, z);
						} else {
							Arrays.fill(raw, at, at + end - x, Float.NaN);
							at += end - x;
							x = end;
						}
					}
				}
			}
			if (owned == 0 || owned != leaf.coverage().owned()) {
				throw new Refusal(Reason.UNCERTIFIED_COVERAGE, "native local flood disagrees with owned area at " + box);
			}
		} catch (RuntimeException failure) {
			// A later terrain I/O or coverage failure cannot hide an earlier invalid material sample.
			int width = box.x1() - box.x0();
			for (int i = 0; i < at; i++) {
				if (!Float.isNaN(raw[i])) height(this.view, box.x0() + i % width, box.z0() + i / width, raw[i]);
			}
			throw failure;
		}
		Pending pending = new Pending(box);
		this.jobs.add(new Job(leaf, raw, pending));
		this.columns += size;
		return pending;
	}

	void finish() {
		if (this.jobs.isEmpty()) return;
		bands(this.rows, this.jobs.size(), this.columns / 256, (from, to) -> {
			var passes = new NativeAdaptivePasses(NativeAdaptivePasses.NO_CHECKPOINT);
			for (int i = from; i < to; i++) this.jobs.get(i).run(this.view, passes);
		});
		this.jobs.clear();
		this.columns = 0;
	}

	void remember(Leaf leaf, NativeAdaptivePasses.Value value) {
		if (this.remember != null) this.registrations.add(new Registration(leaf, value));
	}

	void publish() {
		this.finish();
		for (Registration registration : this.registrations) {
			if (registration.value instanceof Pending pending && pending.failure != null) break;
			this.remember.accept(registration.leaf, registration.value.result().sample());
		}
		this.registrations.clear();
	}

	/** A few contiguous bands, never one executor submission per edge. */
	static void parallel(RowParallel rows, int count, int usefulBands, IntConsumer work) {
		bands(rows, count, usefulBands, (from, to) -> {
			for (int i = from; i < to; i++) work.accept(i);
		});
	}

	private static void bands(RowParallel rows, int count, int usefulBands, RowParallel.RowTask work) {
		if (count == 0) return;
		int bands = rows == null ? 1 : Math.min(rows.threads(), Math.min(count, Math.max(1, usefulBands)));
		if (bands == 1) {
			work.run(0, count);
			return;
		}
		rows.forTasks(bands, b -> work.run((int) ((long) b * count / bands), (int) ((long) (b + 1) * count / bands)));
	}
}
