package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;

import net.minecraft.core.BlockPos;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Phase;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Row;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Snapshot;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Status;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldHeight;
import raccoonman.reterraforged.data.worldgen.preset.settings.WorldSettings;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Entry;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.HydrologyBounds;

/** A sparse horizontal search, reading every biome quart vertically. Absence here is never evidence of exclusion. */
final class AuditSweep {
	static final long LIMIT = TimeUnit.SECONDS.toNanos(120);
	private static final long UPDATE = TimeUnit.MILLISECONDS.toNanos(200);
	// A sample every two chunks, always including the spawn column. Finish each native tile before moving on.
	private static final int STRIDE = 8;
	private final LongSupplier clock;
	private final BooleanSupplier stopped;
	private final Consumer<Snapshot> publish;
	private final long started;
	private final Map<ResourceKey<Biome>, BlockPos> hits = new HashMap<>();
	private final Set<ResourceKey<Biome>> remaining = new HashSet<>();
	private List<Entry> entries;
	private int radius;
	private BlockPos origin = BlockPos.ZERO;
	private long columns, lastUpdate;
	private boolean unavailable;
	private boolean needsResult;

	AuditSweep(long started, LongSupplier clock, BooleanSupplier stopped, Consumer<Snapshot> publish) {
		this.clock = clock;
		this.stopped = stopped;
		this.publish = publish;
		this.started = this.lastUpdate = started;
	}

	void begin(BiomeAuditCatalogue catalogue) {
		this.entries = catalogue.entries();
		for (Entry entry : this.entries) if (search(entry)) this.remaining.add(entry.id());
		this.report(Phase.SEARCHING);
	}

	private static boolean search(Entry entry) {
		// A mod can leave the final answer unknown even when the preview's own draw is outside the source.
		return (entry.kind() == Kind.CANDIDATE || entry.kind() == Kind.UNKNOWN)
			&& entry.routes().stream().noneMatch(route -> route.code().equals("outside_source"));
	}

	boolean searchable() {
		return !this.remaining.isEmpty();
	}

	void unavailable() {
		this.unavailable = true;
	}

	void needsResult() {
		this.needsResult = true;
	}

	boolean done() {
		return this.stopped.getAsBoolean() || this.clock.getAsLong() - this.started >= LIMIT;
	}

	static int workers() {
		return Math.min(8, Math.min(ThreadPools.availableProcessors() / 2, Math.max(1, ThreadPools.BACKGROUND.getCorePoolSize() - 1)));
	}

	void scan(AuditTerrain terrain, WorldSettings.Properties world) {
		if (!terrain.sourceKnown()) {
			this.unavailable = true;
			return;
		}
		this.origin = terrain.origin();
		int side = terrain.tileSide();
		int bottom = QuartPos.fromBlock(-world.worldDepth), top = QuartPos.fromBlock(WorldHeight.get(world) - 1);
		int count = workers();
		var workers = new ArrayList<AuditTerrain>(count);
		var batch = new ArrayList<BlockPos>(count);
		workers.add(terrain);
		try {
			for (int i = 1; i < count; i++) workers.add(terrain.fork());
			walk(this.origin, QuartPos.toBlock(side), terrain.islands(), (tx, tz) -> {
				if (this.done() || !this.searchable()) return false;
				batch.add(new BlockPos(tx, 0, tz));
				if (batch.size() == count) {
					this.read(workers, batch, bottom, top);
					batch.clear();
				}
				return !this.done() && this.searchable();
			});
			if (!batch.isEmpty() && !this.done() && this.searchable()) this.read(workers, batch, bottom, top);
		} finally {
			// The caller owns the first context and keeps the published result pinned through this close.
			for (int i = 1; i < workers.size(); i++) workers.get(i).close();
		}
	}

	@FunctionalInterface
	interface Visit {
		boolean tile(int x, int z);
	}

	/** Tile offsets from the spawn tile. Each edge is a sweep down the east side in its own frame. */
	static void walk(BlockPos origin, int blocks, List<HydrologyBounds> islands, Visit visit) {
		int x = Math.floorDiv(origin.getX(), blocks), z = Math.floorDiv(origin.getZ(), blocks);
		int around = Math.ceilDiv(16_000, blocks);
		var areas = new ArrayList<HydrologyBounds>();
		for (var box : islands) {
			areas.add(new HydrologyBounds(Math.floorDiv(box.minX(), blocks) - x, Math.floorDiv(box.minZ(), blocks) - z,
				Math.floorDiv(box.maxX(), blocks) - x, Math.floorDiv(box.maxZ(), blocks) - z));
		}
		if (islands.isEmpty()) areas.add(new HydrologyBounds(-around, -around, around, around));
		if (areas.stream().anyMatch(box -> box.contains(0, 0)) && !visit.tile(x, z)) return;
		var edges = new ArrayList<List<HydrologyBounds>>(4);
		int end = 0;
		for (int i = 0; i < 4; i++) {
			edges.add(areas.stream().sorted(Comparator.comparingInt(HydrologyBounds::minZ)).toList());
			for (var box : areas) end = Math.max(end, box.maxX());
			areas.replaceAll(box -> new HydrologyBounds(box.minZ(), -box.maxX(), box.maxZ(), -box.minX()));
		}
		int first = Math.max(1, 2048 / blocks);
		for (int step = first; step > 0; step /= 2) {
			for (int r = step; r <= end; r += step) {
				if (!ring(x, z, r, step, step != first, edges, visit)) return;
			}
		}
		if (!islands.isEmpty()) return;
		for (int r = around + 1; r <= 60_000_000 / blocks; r++) {
			if (!ring(x, z, r, 1, false, List.of(), visit)) return;
		}
	}

	private static boolean ring(int x, int z, int r, int step, boolean finer, List<List<HydrologyBounds>> edges, Visit visit) {
		// On an old ring the even positions were already visited at twice this spacing.
		int stride = finer && r % (2 * step) == 0 ? 2 * step : step;
		for (int side = 0; side < 4; side++) {
			int next = -r + step;
			var boxes = edges.isEmpty() ? List.of(new HydrologyBounds(r, next, r, r)) : edges.get(side);
			for (var box : boxes) {
				if (r < box.minX() || r > box.maxX()) continue;
				// Clip the sorted intervals, keeping the grid's phase even across gaps and overlaps.
				next += Math.max(0, Math.ceilDiv(box.minZ() - next, stride)) * stride;
				for (; next <= Math.min(r, box.maxZ()); next += stride) {
					int dx = switch (side) { case 0 -> r; case 1 -> -next; case 2 -> -r; default -> next; };
					int dz = switch (side) { case 0 -> next; case 1 -> r; case 2 -> -next; default -> -r; };
					if (!visit.tile(x + dx, z + dz)) return false;
				}
			}
		}
		return true;
	}

	/** Only this thread commits hits. A slow early tile has priority over every later worker. */
	private void read(List<AuditTerrain> workers, List<BlockPos> batch, int bottom, int top) {
		var tasks = new ArrayList<Runnable>(batch.size());
		var results = new ArrayList<CompletableFuture<Finds>>(batch.size());
		for (int i = 0; i < batch.size(); i++) {
			var worker = workers.get(i);
			var tile = batch.get(i);
			results.add(CompletableFuture.supplyAsync(() -> this.tile(worker, tile, bottom, top), tasks::add));
		}
		var pool = ThreadPools.BACKGROUND;
		for (int i = 1; i < tasks.size(); i++) pool.execute(tasks.get(i));
		tasks.getFirst().run();
		// We are ourselves on the editor pool. Drain still queued work here even if the pool shrank to one.
		for (int i = 1; i < tasks.size(); i++) if (pool.remove(tasks.get(i))) tasks.get(i).run();
		CompletableFuture.allOf(results.toArray(CompletableFuture[]::new)).join();
		// A deadline in the middle of the batch must not let a later tile win over an unfinished one.
		if (this.done()) return;
		for (var result : results) this.accept(result.join());
	}

	private Finds tile(AuditTerrain terrain, BlockPos tile, int bottom, int top) {
		var found = new Finds();
		int side = terrain.tileSide(), stride = Math.min(STRIDE, side);
		int left = tile.getX() * side, north = tile.getZ() * side;
		if (QuartPos.toBlock(left) >= 30_000_000 || QuartPos.toBlock(left + side) <= -30_000_000
				|| QuartPos.toBlock(north) >= 30_000_000 || QuartPos.toBlock(north + side) <= -30_000_000) return found;
		if (this.done() || !terrain.authoritative(left, north)) return found;
		int x = QuartPos.fromBlock(this.origin.getX()), z = QuartPos.fromBlock(this.origin.getZ());
		if (x >= left && x < left + side && z >= north && z < north + side) found.visit(terrain, x, z, bottom, top);
		for (int qz = north + stride / 2; qz < north + side; qz += stride) {
			for (int qx = left + stride / 2; qx < left + side; qx += stride) {
				if (this.done() || found.hits.size() == this.remaining.size()) return found;
				if (qx != x || qz != z) found.visit(terrain, qx, qz, bottom, top);
			}
		}
		return found;
	}

	void column(int x, int z, int surface, int bottom, int top, boolean settled, IntFunction<ResourceKey<Biome>> sample) {
		if (!settled) return;
		var found = new Finds();
		found.column(x, z, surface, bottom, top, sample);
		this.accept(found);
	}

	private void accept(Finds found) {
		found.hits.forEach((id, hit) -> {
			if (this.remaining.remove(id)) this.hits.put(id, hit);
		});
		this.columns += found.columns;
		this.radius = Math.max(this.radius, found.radius);
		long now = this.clock.getAsLong();
		if (now - this.lastUpdate >= UPDATE) {
			this.lastUpdate = now;
			this.report(Phase.SEARCHING);
		}
	}

	private final class Finds {
		private final Map<ResourceKey<Biome>, BlockPos> hits = new HashMap<>();
		private int columns, radius;

		void visit(AuditTerrain terrain, int x, int z, int bottom, int top) {
			if (Math.abs(QuartPos.toBlock(x)) >= 30_000_000 || Math.abs(QuartPos.toBlock(z)) >= 30_000_000) return;
			int surface = QuartPos.fromBlock(terrain.surfaceY(x, z));
			this.column(x, z, Math.clamp(surface, bottom, top), bottom, top, y -> terrain.biome(x, y, z));
		}

		void column(int x, int z, int surface, int bottom, int top, IntFunction<ResourceKey<Biome>> sample) {
			int blockX = QuartPos.toBlock(x), blockZ = QuartPos.toBlock(z);
			for (int offset = 0; surface - offset >= bottom || surface + offset <= top; offset++) {
				if (done()) return;
				if (surface - offset >= bottom) this.at(blockX, surface - offset, blockZ, sample);
				if (offset > 0 && surface + offset <= top) this.at(blockX, surface + offset, blockZ, sample);
			}
			this.columns++;
			this.radius = Math.max(this.radius, Math.max(Math.abs(origin.getX() - blockX), Math.abs(origin.getZ() - blockZ)));
		}

		private void at(int x, int y, int z, IntFunction<ResourceKey<Biome>> sample) {
			var id = sample.apply(y);
			if (id != null && remaining.contains(id) && !this.hits.containsKey(id) && !done()) {
				this.hits.put(id, new BlockPos(x, QuartPos.toBlock(y), z));
			}
		}
	}

	void finish() {
		if (!this.stopped.getAsBoolean()) this.report(Phase.FINISHED);
	}

	private void report(Phase phase) {
		long elapsed = this.clock.getAsLong() - this.started;
		var rows = this.entries.stream().map(this::row).toList();
		var view = new Snapshot(phase, this.radius, this.columns, TimeUnit.NANOSECONDS.toMillis(elapsed), rows, this.needsResult, false);
		this.publish.accept(phase == Phase.FINISHED && elapsed >= LIMIT && this.searchable() && !this.needsResult ? view.timeout() : view);
	}

	private Row row(Entry entry) {
		BlockPos hit = this.hits.get(entry.id());
		if (hit != null) {
			double distance = Math.hypot(this.origin.getX() - hit.getX(), this.origin.getZ() - hit.getZ());
			return new Row(entry, Status.FOUND, hit, distance);
		}
		Status status = switch (entry.kind()) {
			case EXCLUDED -> Status.EXCLUDED;
			case OTHER_DIMENSION -> Status.OTHER_DIMENSION;
			case UNKNOWN -> Status.UNKNOWN;
			case CANDIDATE -> this.unavailable ? Status.UNKNOWN : Status.UNSEEN;
		};
		return new Row(entry, status, null, Double.NaN);
	}
}
