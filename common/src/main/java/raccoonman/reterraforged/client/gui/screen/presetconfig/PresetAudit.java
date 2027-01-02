package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewCoordinator.ReadyFacts;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialResult;
import raccoonman.reterraforged.concurrent.ThreadPools;
import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.registries.RTFRegistries;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeAuditCatalogue;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PreviewProjection;

/** One screen's audit. Only the current run's immutable snapshots reach the page, including after a reload or restart. */
final class PresetAudit {
	enum Status { FOUND, UNSEEN, TIMED_OUT, OTHER_DIMENSION, UNKNOWN, EXCLUDED }
	enum Phase { IDLE, READING, SEARCHING, STOPPED, FINISHED, FAILED }

	/** Hit coordinates and horizontal distance in blocks. An unconfirmed lead never becomes a jump target. */
	record Row(BiomeAuditCatalogue.Entry entry, Status status, @Nullable BlockPos hit, double distance) {}

	record Snapshot(Phase phase, int radius, long columns, long elapsedMillis, List<Row> rows, boolean needsResult, boolean timedOut) {
		static final Snapshot IDLE = new Snapshot(Phase.IDLE, 0, 0, 0, List.of());

		Snapshot(Phase phase, int radius, long columns, long elapsedMillis, List<Row> rows) {
			this(phase, radius, columns, elapsedMillis, rows, false, false);
		}

		Snapshot {
			rows = List.copyOf(rows);
		}

		Snapshot timeout() {
			var timed = this.rows.stream().map(row -> row.status() == Status.UNSEEN
				? new Row(row.entry(), Status.TIMED_OUT, null, Double.NaN) : row).toList();
			return new Snapshot(Phase.FINISHED, this.radius, this.columns, TimeUnit.NANOSECONDS.toMillis(AuditSweep.LIMIT), timed, false, true);
		}

		Snapshot with(Phase phase) {
			return new Snapshot(phase, this.radius, this.columns, this.elapsedMillis, this.rows, this.needsResult, this.timedOut);
		}
	}

	private final WeakReference<PresetConfigScreen> screen;
	private final Executor client;
	private final Supplier<Screen> displayed;
	private CompletableFuture<Void> tail = CompletableFuture.completedFuture(null);
	@Nullable
	private Run current;

	PresetAudit(PresetConfigScreen screen) {
		this(screen, Minecraft.getInstance(), () -> Minecraft.getInstance().screen);
	}

	PresetAudit(PresetConfigScreen screen, Executor client, Supplier<Screen> displayed) {
		this.screen = new WeakReference<>(screen);
		this.client = client;
		this.displayed = displayed;
	}

	/** The panel invalidates on edits. A registry change, seed change or another READY generation can arrive independently. */
	Snapshot snapshot() {
		Run run = this.current;
		if (run == null) return Snapshot.IDLE;
		var editor = this.screen.get();
		if (editor == null || !run.matches(editor.getSettings().worldgenLoadContext(), editor.seed(), editor.fluvialCoordinator().readyFacts())) {
			this.invalidate();
			return Snapshot.IDLE;
		}
		return run.snapshot(System.nanoTime());
	}

	/** Completes after all tile readers have closed, including those of a cancelled predecessor. */
	CompletableFuture<Void> start() {
		if (this.snapshot().phase() != Phase.IDLE) return this.tail;
		var editor = this.screen.get();
		if (editor == null) return this.tail;
		var registries = editor.getSettings().worldgenLoadContext();
		var coordinator = editor.fluvialCoordinator();
		var run = new Run(registries, editor.seed(), coordinator.readyFacts(), System.nanoTime());
		var page = run.pageCheck(this.client, this.displayed);
		this.current = run;
		Preset preset = editor.editedPreset().copy();
		BiomeOverviewLoader loader = editor.biomeOverview();
		var overview = loader.overview(registries);
		var biomes = loader.biomes(registries);
		// One sweep at a time, even if the player restarts during the last tile. No worker blocks waiting for a registry.
		var inputs = CompletableFuture.anyOf(CompletableFuture.allOf(overview, biomes), run.cancelled);
		this.tail = CompletableFuture.allOf(this.tail, inputs).thenRunAsync(() -> {
			if (run.snapshot(System.nanoTime()).phase() == Phase.READING) run.read(preset, coordinator, overview.join(), biomes.join(), page);
		}, ThreadPools.BACKGROUND).exceptionally(failure -> {
			run.failed(failure);
			return null;
		});
		return this.tail;
	}

	void stop() {
		if (this.current != null) this.current.stop();
	}

	CompletableFuture<Void> restart() {
		this.invalidate();
		return this.start();
	}

	void invalidate() {
		this.stop();
		this.current = null;
	}

	/** Tab-separated text. The caller chooses a destination. */
	String exportText() {
		return text(this.snapshot());
	}

	static String text(Snapshot view) {
		StringBuilder text = new StringBuilder("phase\tradius\tcolumns\telapsed_ms\n");
		text.append(view.phase()).append('\t').append(view.radius()).append('\t').append(view.columns()).append('\t').append(view.elapsedMillis());
		text.append("\nbiome\tprovider\tstatus\tx\ty\tz\tdistance\tevidence\tdimensions\n");
		for (Row row : view.rows()) {
			var entry = row.entry();
			text.append(entry.id().location()).append('\t').append(entry.provider()).append('\t').append(row.status()).append('\t');
			BlockPos hit = row.hit();
			if (hit == null) text.append("\t\t\t");
			else text.append(hit.getX()).append('\t').append(hit.getY()).append('\t').append(hit.getZ()).append('\t').append(Math.round(row.distance()));
			text.append('\t').append(entry.reason()).append('\t').append(entry.dimensions()).append('\n');
		}
		return text.toString();
	}

	static final class Run {
		// Stopped results stay on the page without retaining a previous registry or its published land.
		private final WeakReference<RegistryAccess> registries;
		private final long seed;
		private final WeakReference<FluvialResult> result;
		@Nullable
		private final PreviewProjection.Identity identity;
		private final CompletableFuture<Void> cancelled = new CompletableFuture<>();
		private final long started;
		private volatile boolean stopped;
		private volatile Snapshot snapshot = Snapshot.IDLE.with(Phase.READING);

		Run(RegistryAccess registries, long seed, @Nullable ReadyFacts ready, long started) {
			this.started = started;
			this.registries = new WeakReference<>(registries);
			this.seed = seed;
			this.result = new WeakReference<>(ready == null ? null : ready.result());
			this.identity = ready == null ? null : ready.identity();
		}

		boolean matches(RegistryAccess registries, long seed, @Nullable ReadyFacts ready) {
			return this.registries.refersTo(registries) && this.seed == seed && (ready == null ? this.identity == null
				: this.result.refersTo(ready.result()) && ready.identity().equals(this.identity));
		}

		/** Screen changes belong to the client thread. All tile readers share one outstanding check. */
		private Runnable pageCheck(Executor client, Supplier<Screen> displayed) {
			var page = new WeakReference<>(displayed.get());
			var queued = new AtomicBoolean();
			Runnable check = () -> {
				if (page.get() == null || !page.refersTo(displayed.get())) this.stop();
				queued.set(false);
			};
			return () -> {
				if (!queued.get() && queued.compareAndSet(false, true)) client.execute(check);
			};
		}

		void read(Preset preset, FluvialPreviewCoordinator coordinator, @Nullable BiomeOverview overview, @Nullable PreviewBiomes biomes, Runnable checkPage) {
			var registries = this.registries.get();
			var ready = coordinator.readyFacts();
			if (registries == null || !this.matches(registries, this.seed, ready)) throw new CancellationException();
			var sweep = new AuditSweep(this.started, System::nanoTime, () -> this.stopped, this::publish);
			var catalogue = BiomeAuditCatalogue.read(registries, preset, overview);
			if (this.stopped) return;
			sweep.begin(catalogue);
			try {
				boolean realistic = preset.rivers().hydrologyMode == HydrologyMode.REALISTIC;
				if (realistic && ready == null) sweep.needsResult();
				else if (biomes == null) sweep.unavailable();
				if (!sweep.searchable() || biomes == null || realistic && ready == null || sweep.done()) {
					sweep.finish();
					return;
				}
				Consumer<FluvialOverlay> scan = overlay -> {
					if (realistic && !AuditTerrain.published(overlay)) {
						sweep.needsResult();
						return;
					}
					var noises = preset.buildPatch(registries).lookupOrThrow(RTFRegistries.NOISE);
					try (var terrain = AuditTerrain.open(preset, noises, registries, this.seed, biomes, overlay, () -> {
						checkPage.run();
						return sweep.done() || ready != null && !coordinator.isReady(ready);
					})) {
						sweep.scan(terrain, preset.world().properties);
					}
				};
				if (ready == null) scan.accept(null);
				else coordinator.readForAudit(ready, () -> biomes.lakeLand(preset), scan);
			} catch (CancellationException | CompletionException cancelled) {
				if (!sweep.done() || cancelled instanceof CompletionException && !(cancelled.getCause() instanceof CancellationException)) throw cancelled;
			}
			sweep.finish();
		}

		/** Queue time and reading the packs count too. A final tile can unwind after the page has its answer. */
		Snapshot snapshot(long now) {
			var view = this.snapshot;
			if (now - this.started < AuditSweep.LIMIT || view.phase() != Phase.READING && view.phase() != Phase.SEARCHING) return view;
			synchronized (this) {
				Phase phase = this.snapshot.phase();
				if (phase == Phase.READING || phase == Phase.SEARCHING) {
					this.stopped = true;
					this.snapshot = this.snapshot.timeout();
					this.cancelled.complete(null);
				}
				return this.snapshot;
			}
		}

		synchronized void publish(Snapshot value) {
			if (!this.stopped) this.snapshot = value;
		}

		synchronized void stop() {
			this.stopped = true;
			this.cancelled.complete(null);
			Phase phase = this.snapshot.phase();
			if (phase == Phase.SEARCHING || phase == Phase.READING) this.snapshot = this.snapshot.with(Phase.STOPPED);
		}

		private synchronized void failed(Throwable failure) {
			if (this.stopped) return;
			while (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
			if (failure instanceof CancellationException) {
				this.stop();
				return;
			}
			this.snapshot = this.snapshot.with(Phase.FAILED);
			RTFCommon.LOGGER.error("Could not check the biomes of the edited preset", failure);
		}
	}
}
