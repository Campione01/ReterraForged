package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.WorldFilters;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.generation.TileCost;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockCompositionAssembly.Lease;

/** Per-island evidence. Only the coordinator owns the order, caches and files.
 * A worker writes just the measurement attached to its assigned page. */
final class UnitPriceTrace implements AutoCloseable {
	static final String OPTION = "rtf.fluvial.tilePrice";
	private static final String PART = "publication-tile-price";
	private static final String ID = "seed\tisland\tpreset\talgorithm";
	private final Lease lease;
	private final String identity, kernel;
	private final int side, apron;
	private final BufferedWriter tiles, views, union;
	private final Map<Position, Lifetime> history = new HashMap<>();
	private final Map<Key, Group> groups = new LinkedHashMap<>();
	private int nextView, nextImage, resident, eventId, attempt = 1;
	private String current = "START", restart = "NONE";
	private long charged, live;

	static boolean enabled(String option) {
		return "original".equals(option) || "fast".equals(option);
	}

	static UnitPriceTrace open(Lease lease, String identity, NativeAdaptivePlacementBase.Layout layout, int workers) {
		String option = System.getProperty(OPTION);
		return enabled(option) ? new UnitPriceTrace(lease, identity, layout, workers, option, Path.of(".")) : null;
	}

	UnitPriceTrace(Lease lease, String identity, NativeAdaptivePlacementBase.Layout layout, int workers,
			String kernel, Path folder) {
		this.lease = lease;
		this.identity = identity;
		this.kernel = kernel;
		this.side = layout.blocks().size();
		this.apron = layout.blocks().border();
		this.charge((320L << 10) + (64L << 10) * (1 + workers));
		this.tiles = openFile(folder, "tiles", ID + "\tid\tview\tattempt\tversion\tstage\treason\tpath\tkernel\tproduct"
			+ "\ttileX\ttileZ\tside\tapron\tinputType\tinputHash\tmarkHash\tplanHash\theightHash\toutputHash"
			+ "\tpreviousId\tfirstKeyId\tvisit\tpreviousState\trollback\tevent\tresidentBefore\tsamePositionHeld\toldVersionsHeld"
			+ "\trequested\tused\treads\tdependencies\tconsumers\tretired\tterrainNs\tdropNs\totherNs\tcpuNs\theightPrefixNs\ttraceNs");
		this.views = openFile(folder, "views", ID + "\tview\tattempt\tversion\tevent\ttype\tdetail\trequests\trefusals\torderHash");
		this.union = openFile(folder, "union", ID + "\tfirstKeyId\ttileX\ttileZ\tside\tapron\tproduct\tinputHash\tmarkHash"
			+ "\tstages\tconsumers\tcalls\tcpuNs\trepeatNs");
	}

	private static BufferedWriter openFile(Path folder, String name, String header) {
		try {
			Path file = folder.resolve("unitprice-" + name + ".tsv");
			boolean fresh = !Files.exists(file);
			var out = Files.newBufferedWriter(file, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
			if (fresh) line(out, header);
			return out;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void line(BufferedWriter out, String text) {
		try {
			out.write(text);
			out.newLine();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	// Account bounded renderer scratch, buffers, compact history and the peak of live demand masks.
	private void charge(long bytes) {
		this.live += bytes;
		if (this.live > this.charged) {
			long extra = Math.max(this.live - this.charged, 128L << 10);
			this.lease.reserveRequired(PART, extra);
			this.lease.allocated(PART, extra);
			this.charged += extra;
		}
	}

	void event(String detail) {
		if (detail.startsWith("Q4_RETRY ")) {
			this.attempt++;
			this.restart = "SOLVE_START@" + (this.eventId + 1);
		}
		this.current = detail;
		line(this.views, this.identity + "\t-\t" + this.attempt + "\t-\t" + ++this.eventId + "\tEVENT\t" + detail + "\t0\t0\t-");
	}

	View view(String name) { return new View(name); }

	private record Position(int x, int z, int side, int border, String product) {
		String fields() { return x + "\t" + z + "\t" + side + "\t" + border; }
	}
	private record Key(Position position, String input, String marks) {}
	private static final class Group {
		final int first;
		final Set<String> stages = new LinkedHashSet<>(), consumers = new LinkedHashSet<>();
		long cost, repeated;
		int calls;
		Group(int first) { this.first = first; }
	}

	private static final class Lifetime {
		final int id;
		final Key key;
		String state;
		Lifetime(int id, Key key, String path) {
			this.id = id;
			this.key = key;
			this.state = "HELD_" + path;
		}
	}

	private static String hex(MessageDigest digest) { return HexFormat.of().formatHex(digest.digest()); }

	final class View implements AutoCloseable {
		private final String name;
		private final int version = ++nextView;
		private final String openedBy = eventId + ":" + current;
		private final MessageDigest order = ArtifactFingerprint.sha256();
		private final ByteBuffer sample = ByteBuffer.allocate(24);
		private final Map<Long, Image> scalar = new HashMap<>();
		private final Set<Image> active = new LinkedHashSet<>();
		private String stage;
		private long requests, refusals;
		private boolean closed;

		View(String name) {
			this.name = this.stage = name;
			this.note("OPEN", current);
		}

		private void note(String type, String detail) {
			line(views, identity + "\t" + this.name + "\t" + attempt + "\t" + this.version + "\t" + eventId + "\t"
				+ type + "\t" + detail + "\t" + this.requests + "\t" + this.refusals + "\t" + hex(this.order));
		}

		void stage(String stage) {
			this.note("STAGE_END", this.stage);
			this.stage = stage;
		}

		WorldFilters filters(GeneratorContext context) {
			return "fast".equals(kernel) ? new ShoreFilters(context) : new WorldFilters(context);
		}

		void read(int x, int z, int operation, double value) {
			this.requests++;
			if (!Double.isFinite(value)) this.refusals++;
			this.sample.clear().putInt(x).putInt(z).putInt(operation).putInt(eventId).putLong(Double.doubleToRawLongBits(value));
			this.order.update(this.sample.array());
		}

		Image plan(NativePublicationSurvey.Page page, int width, String path) {
			var mask = ArtifactFingerprint.sha256();
			int n = 0;
			for (long bits : page.bits) {
				this.sample.putLong(0, bits);
				mask.update(this.sample.array(), 0, 8);
				n += Long.bitCount(bits);
			}
			boolean full = page.lightBits == null;
			return new Image(this, new Position(page.x, page.z, width, full ? apron : 2, full ? "FULL" : "LIGHT"),
				path, hex(mask), n);
		}

		Image startScalar(int x, int z) {
			return new Image(this, new Position(x, z, side, apron, "FULL"), "SCALAR", "FULL_CORE", side * side);
		}

		void scalar(long key, Image image) {
			image.publish();
			this.scalar.put(key, image);
		}

		void evict(long key) {
			Image image = this.scalar.remove(key);
			if (image != null) image.retire("LRU_EVICTED");
		}

		void scalarRead(int x, int z, double result) {
			if (!"FINAL".equals(this.name) && !"SHORE_BATCH".equals(this.name)) this.read(x, z, 1, result);
			if (Double.isFinite(result)) {
				long key = ((long) Math.floorDiv(x, side) << 32) | Integer.toUnsignedLong(Math.floorDiv(z, side));
				this.scalar.get(key).use(x, z);
			}
		}

		@Override public void close() {
			if (this.closed) return;
			this.closed = true;
			for (Image image : this.active) image.write("VIEW_CLOSED");
			this.active.clear();
			this.scalar.clear();
			this.note("CLOSE", this.stage);
		}
	}

	final class Image {
		private final View view;
		private final Position pos;
		private final int number = ++nextImage;
		private final int previous, held, copies, priorVersions;
		private final String stage, reason, path, plan, event, formerState;
		private final int requested;
		private final long charge;
		private final BitSet used;
		private final Set<String> consumers = new LinkedHashSet<>();
		private final Lifetime prior;
		private Lifetime life;
		private Group group;
		private String input, marks, height, output, visit;
		private long total, drop, terrain, prefix, overhead;
		private int reads, footprint;

		Image(View view, Position pos, String path, String plan, int requested) {
			this.view = view;
			this.pos = pos;
			this.stage = view.stage;
			this.reason = this.stage.equals("GENERATE") ? "MEASURE" : this.stage;
			this.path = path;
			this.plan = plan;
			this.requested = requested;
			this.event = "Q4_TRIAL".equals(view.name) ? view.openedBy : eventId + ":" + current;
			this.prior = history.get(pos);
			this.previous = this.prior == null ? 0 : this.prior.id;
			this.formerState = this.prior == null ? "NONE" : this.prior.state;
			this.held = resident;
			this.charge = 3072L + Lease.array((long) pos.side * pos.side / 8);
			charge(this.charge);
			this.used = new BitSet(pos.side * pos.side);
			int count = 0, older = 0;
			if (this.prior != null) {
				for (Image image : liveAt.getOrDefault(pos, Set.of())) {
					count++;
					if (image.view != view) older++;
				}
			}
			this.copies = count;
			this.priorVersions = older;
		}

		void full(TileCost cost) {
			this.input = cost.inputHash();
			this.marks = cost.markHash();
			this.height = cost.heightHash();
			this.output = cost.outputHash();
			this.total = cost.totalNs();
			this.prefix = cost.heightNs();
			this.terrain = cost.terrainNs();
			this.drop = cost.dropNs();
			this.overhead = cost.traceNs();
			this.footprint = (this.pos.side + 2 * this.pos.border) * (this.pos.side + 2 * this.pos.border);
		}

		void light(long start, long filled, long end, float[] raw, byte[] states, int count, float[] values, long[] lightBits) {
			this.total = this.prefix = end - start;
			this.terrain = filled - start;
			var data = ByteBuffer.allocate(8);
			var inputs = ArtifactFingerprint.sha256();
			var flags = ArtifactFingerprint.sha256();
			var result = ArtifactFingerprint.sha256();
			inputs.update(this.plan.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
			flags.update(states, 0, count);
			for (int i = 0; i < count; i++) {
				if (states[i] == 0) continue;
				this.footprint++;
				data.putInt(0, Float.floatToRawIntBits(raw[i]));
				inputs.update(data.array(), 0, 4);
			}
			for (float value : values) {
				data.putInt(0, Float.floatToRawIntBits(value));
				result.update(data.array(), 0, 4);
			}
			for (long bits : lightBits) {
				data.putLong(0, bits);
				flags.update(data.array());
			}
			this.input = hex(inputs);
			this.marks = hex(flags);
			this.height = this.output = hex(result);
			this.overhead = PublicationCounters.cpu() - end;
		}

		void publish() {
			var key = new Key(this.pos, this.input, this.marks);
			this.group = groups.get(key);
			if (this.group == null) {
				charge(2048);
				this.group = new Group(this.number);
				groups.put(key, this.group);
			}
			this.life = new Lifetime(this.number, key, this.path);
			this.visit = this.prior == null ? "FIRST" : this.group.first != this.number ? "SAME_KEY"
				: !this.prior.key.marks.equals(this.marks) ? "MARK_CHANGED" : "INPUT_CHANGED";
			history.put(this.pos, this.life);
			this.group.stages.add(this.stage);
			this.group.calls++;
			this.group.cost += this.total;
			if (this.group.first != this.number) this.group.repeated += this.total;
			liveAt.computeIfAbsent(this.pos, ignored -> new LinkedHashSet<>()).add(this);
			this.view.active.add(this);
			resident++;
		}

		void use(int x, int z) {
			this.reads++;
			this.used.set(Math.floorMod(z, this.pos.side) * this.pos.side + Math.floorMod(x, this.pos.side));
			this.consumers.add(this.view.stage);
		}

		void retire(String why) {
			if (this.view.active.remove(this)) this.write(why);
		}

		private void write(String why) {
			this.life.state = why;
			this.group.consumers.addAll(this.consumers);
			int n = this.used.cardinality();
			line(tiles, identity + "\t" + this.number + "\t" + this.view.name + "\t" + attempt + "\t" + this.view.version
				+ "\t" + this.stage + "\t" + this.reason + "\t" + this.path + "\t" + ("FULL".equals(this.pos.product) ? kernel : "local")
				+ "\t" + this.pos.product + "\t" + this.pos.fields() + "\tMARKED\t" + this.input + "\t" + this.marks
				+ "\t" + this.plan + "\t" + this.height + "\t" + this.output + "\t" + this.previous + "\t" + this.group.first
				+ "\t" + this.visit + "\t" + this.formerState + "\t" + restart + "\t" + this.event + "\t" + this.held
				+ "\t" + this.copies + "\t" + this.priorVersions + "\t" + this.requested + "\t" + n + "\t" + this.reads
				+ "\t" + (this.footprint - n) + "\t" + String.join("|", this.consumers) + "\t" + why + "\t" + this.terrain
				+ "\t" + this.drop + "\t" + (this.total - this.terrain - this.drop) + "\t" + this.total + "\t" + this.prefix
				+ "\t" + this.overhead);
			Set<Image> same = liveAt.get(this.pos);
			same.remove(this);
			if (same.isEmpty()) liveAt.remove(this.pos);
			resident--;
			live -= this.charge;
		}
	}

	private final Map<Position, Set<Image>> liveAt = new HashMap<>();

	@Override public void close() {
		try (this.tiles; this.views; this.union) {
			for (var entry : this.groups.entrySet()) {
				Key key = entry.getKey();
				Group g = entry.getValue();
				line(this.union, this.identity + "\t" + g.first + "\t" + key.position.fields() + "\t" + key.position.product
					+ "\t" + key.input + "\t" + key.marks + "\t" + String.join("|", g.stages) + "\t"
					+ String.join("|", g.consumers) + "\t" + g.calls + "\t" + g.cost + "\t" + g.repeated);
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		} finally {
			this.lease.retire(PART, this.charged);
		}
	}
}
