package raccoonman.reterraforged.server.hydrology;

import java.io.IOException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.border.WorldBorder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.Control;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot.Quality;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import org.jetbrains.annotations.Nullable;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.RuntimeStatusV2;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyWorkers;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;
import raccoonman.reterraforged.server.hydrology.HydrologyService.Border;
import raccoonman.reterraforged.server.hydrology.HydrologyService.Peer;
import raccoonman.reterraforged.server.hydrology.ManualPregenerationController.Outcome;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.PregenerationRequests;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LazyFluvialOverlay;

/** Connects the service to the lifetime of a REALISTIC exploration session. */
public final class WorldHydrology implements HydrologyService.World, AutoCloseable {
	private static final Logger LOGGER = LogManager.getLogger("ReTerraForged");

	private final MinecraftServer server;
	private final ExploredLandscape landscape;
	private final LazyFluvialOverlay overlay;
	private final HydrologyViewIndex index;
	private final ManualPregenerationController pregeneration;
	private final ExecutorService viewWorker;
	private final ExecutorService mutationWorker;
	private final HydrologyService service;
	private long commandId;

	public WorldHydrology(MinecraftServer server, ExploredLandscape landscape) {
		this.server = server;
		this.landscape = landscape;
		this.overlay = landscape.overlay();
		this.index = new HydrologyViewIndex(landscape.store(), this.overlay);
		this.pregeneration = new ManualPregenerationController(new ManualPregenerationController.Store() {
			@Override
			public PregenerationRequests load() {
				var requests = landscape.store().pregenerationRequests();
				overlay.installManualRequests(requests);
				return requests;
			}

			@Override
			public void save(PregenerationRequests requests) throws IOException {
				landscape.store().savePregenerationRequests(requests);
				overlay.installManualRequests(requests);
			}
		}, this::scan, System::nanoTime);
		// A player can reach requested land before the first tick of the controls worker.
		this.pregeneration.ensureLoaded();
		this.viewWorker = worker("RTF-Hydrology-View");
		this.mutationWorker = worker("RTF-Hydrology-Controls");
		this.service = new HydrologyService(this, server::execute, this.viewWorker, this.mutationWorker, System::nanoTime);
	}

	public void tick() {
		this.service.tick();
	}

	public void status(ServerPlayer player, HydrologyStatusRequest request, Consumer<HydrologyUpdate> send) {
		this.service.status(this.peer(player.createCommandSourceStack(), send), request);
	}

	public void control(ServerPlayer player, HydrologyControlRequest request, Consumer<HydrologyUpdate> send) {
		this.service.control(this.peer(player.createCommandSourceStack(), send), request);
	}

	public void idleSettings(ServerPlayer player, IdleSettingsV2 request, Consumer<HydrologyUpdate> send) {
		UUID actor = player.getUUID();
		this.service.idleSettings(this.peer(player.createCommandSourceStack(), send), request,
			settings -> applyIdleSettings(this.landscape, settings, actor));
	}

	static void applyIdleSettings(ExploredLandscape landscape, IdleSettingsV2 request, UUID actor) throws IOException {
		LandmassWorldSettings current = landscape.store().settings();
		LandmassWorldSettings changed = current.withIdleGeneration(request.enabled(), request.targetMspt(), request.cpuDutyPercent(), request.neighbourCount());
		landscape.saveSettings(changed);
		LOGGER.info("REALISTIC idle settings applied by {} (session {}, request {}) enabled={} targetMspt={} cpuDutyPercent={} neighbourCount={}",
			actor, request.sessionId(), request.requestId(), request.enabled(), request.targetMspt(), request.cpuDutyPercent(), request.neighbourCount());
	}

	/** Uses the same authoritative session, view and permissions as the detailed status update. */
	public @Nullable RuntimeStatusV2 runtimeTelemetry(HydrologyUpdate update) {
		if (!(update.body() instanceof HydrologySnapshot snapshot) || snapshot.settings() == null) return null;
		var requested = this.landscape.store().settings();
		var state = this.overlay.idleDecision();
		var reservations = HeapReservations.shared();
		var settings = new HydrologyTelemetryPayloads.IdleSettings(requested.idleGenerationEnabled(), requested.paused(),
			requested.idleTargetMspt(), requested.idleCpuDutyPercent(), requested.idleNeighbourCount(), requested.idleWorkers());
		var admission = new HydrologyTelemetryPayloads.IdleAdmission(HydrologyTelemetryPayloads.IdleReason.valueOf(state.reason().name()),
			state.workers(), state.remainingCpuNanos(), state.p95TickNanos(), this.overlay.idleSampleAgeNanos());
		var heap = new HydrologyTelemetryPayloads.HeapMetrics(reservations.reserved(), reservations.settled(), reservations.peakReserved(), reservations.live());
		int unknown = HydrologyTelemetryPayloads.UNKNOWN;
		var activity = snapshot.activity();
		var details = new HydrologyTelemetryPayloads.RuntimeDetails(
			new HydrologyTelemetryPayloads.WorkCounts(Math.max(0, activity.queued() - activity.suspended() - activity.waitingForMemory()),
				unknown, activity.running(), activity.suspended(), unknown),
			new HydrologyTelemetryPayloads.CpuMetrics(HydrologyWorkers.capacity(), unknown),
			new HydrologyTelemetryPayloads.RuntimeCounters(unknown, unknown, unknown, unknown, unknown, unknown),
			List.of(), false);
		return new RuntimeStatusV2(update.sessionId(), update.viewId(), update.sequence(), settings, admission, heap, details);
	}

	public boolean canControl(CommandSourceStack source) {
		return HydrologyPermissions.canControl(source);
	}

	public int commandStatus(CommandSourceStack source, String after) {
		this.service.inspect(this.peer(source, update -> { }), after,
			snapshot -> source.sendSuccess(() -> Component.literal(statusText(snapshot)), false),
			result -> source.sendFailure(Component.literal("Hydrology " + result)));
		return 1;
	}

	public int commandControl(CommandSourceStack source, Control control) {
		long operation = ++this.commandId;
		boolean accepted = this.service.control(this.peer(source, update -> { }), control, result -> {
			String key = result.key() == null ? "" : " x=" + result.key().x() + " z=" + result.key().z() + " radius=" + result.key().radius();
			var message = Component.literal("Hydrology " + operation + " " + result.code() + key + " affected=" + result.affected());
			switch (result.code()) {
				case DENIED, INVALID, UNAVAILABLE, CAPACITY, PERSISTENCE_FAILED, NOT_FOUND -> source.sendFailure(message);
				default -> source.sendSuccess(() -> message, false);
			}
		});
		if (accepted) {
			source.sendSuccess(() -> Component.literal("Hydrology " + operation + " ADMITTED"), false);
		}
		return accepted ? 1 : 0;
	}

	private Peer peer(CommandSourceStack source, Consumer<HydrologyUpdate> send) {
		ServerPlayer player = source.getPlayer();
		Object identity = player == null ? source : player.connection;
		return new Peer(identity, () -> player == null || this.server.getPlayerList().getPlayer(player.getUUID()) == player,
			() -> this.canControl(source), this::border, send);
	}

	private Border border() {
		WorldBorder border = this.server.overworld().getWorldBorder();
		return new Border(border.getMinX(), border.getMinZ(), border.getMaxX(), border.getMaxZ());
	}

	@Override
	public void advanceIndex() {
		this.index.advance();
	}

	@Override
	public HydrologySnapshot snapshot(boolean detailed, String after, int limit, List<HydrologyMapTile.States> states) {
		var runtime = this.overlay.screenActivity();
		var pending = this.pregeneration.pending();
		var totals = this.index.counts();
		var page = this.index.page(detailed ? after : null, detailed ? limit : 1);
		var activity = new HydrologySnapshot.Activity(runtime.paused(), runtime.idle(), runtime.running(), runtime.queued(),
			runtime.suspended(), runtime.memoryWaiting(), runtime.locating(), pending.count(),
			totals.known(), totals.ready(), totals.refused(), totals.damaged(), totals.islets(), totals.unavailable());
		var dispatch = this.overlay.preparationDispatch();
		boolean discoveryComplete = dispatch == null || dispatch.neighborDiscoveryComplete();
		if (!detailed) {
			return new HydrologySnapshot(activity, null, List.of(), null, page.complete(), List.of(), List.of(), discoveryComplete);
		}
		var stored = this.landscape.store().settings();
		FluvialQuality preset = this.overlay.exploration().presetQuality();
		FluvialQuality selected = stored.quality();
		var fastMode = HydrologySnapshot.FastMode.valueOf(stored.fastMode().name());
		boolean fast = this.overlay.effectiveFastMode(stored);
		var effective = fast ? HydrologySnapshot.FastMode.FAST : HydrologySnapshot.FastMode.STANDARD;
		var pendingFast = this.overlay.hasEarlierFastModeInFlight(fast) ? effective : null;
		var settings = new HydrologySnapshot.Settings(stored.startAheadBlocks(), stored.busyWorkers(), stored.idleWorkers(),
			runtime.busyWorkers(), runtime.idleWorkers(), runtime.blockingWorkers(), runtime.concurrency(),
			selected == null ? Quality.PRESET : Quality.valueOf(selected.name()),
			Quality.valueOf((selected == null ? preset : selected).name()), stored.nodeBudget(preset), fastMode, effective, pendingFast);
		return new HydrologySnapshot(activity, settings, page.entries(), page.nextAfter(), page.complete(), pending.rows(), states, discoveryComplete,
			preparationNeighbors(dispatch, this.index::hasWorkOrOutcome));
	}

	/** Creation rows give way to normal status once the index has real work or an outcome for that ID. */
	public static List<HydrologySnapshot.PreparationNeighbor> preparationNeighbors(
		@Nullable raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch dispatch,
		java.util.function.Predicate<String> superseded) {
		if (dispatch == null) return List.of();
		boolean exploration = dispatch.stopReason()
			== raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationDispatch.StopReason.DEFERRED_TO_EXPLORATION;
		var rows = new java.util.ArrayList<HydrologySnapshot.PreparationNeighbor>();
		for (var island : dispatch.deferredIslands()) {
			if (superseded.test(island.domainId())) continue;
			rows.add(new HydrologySnapshot.PreparationNeighbor(island.domainId(), new HydrologySnapshot.Point(island.anchorX(), island.anchorZ()),
				exploration ? HydrologySnapshot.NeighborState.DEFERRED : HydrologySnapshot.NeighborState.REFUSED,
				exploration ? HydrologySnapshot.NeighborReason.EXPLORATION : HydrologySnapshot.NeighborReason.TIME_BUDGET));
		}
		for (var refusal : dispatch.budgetRefusals()) {
			if (superseded.test(refusal.domainId())) continue;
			rows.add(new HydrologySnapshot.PreparationNeighbor(refusal.domainId(), new HydrologySnapshot.Point(refusal.anchorX(), refusal.anchorZ()),
				HydrologySnapshot.NeighborState.REFUSED, refusal.uncertified() ? HydrologySnapshot.NeighborReason.ADAPTIVE_SUPPORT_UNCERTIFIED
					: HydrologySnapshot.NeighborReason.NODE_BUDGET));
		}
		return List.copyOf(rows);
	}

	@Override
	public HydrologyMapTile tile(HydrologyMapTile.Key key) {
		return this.index.tile(key, true);
	}

	@Override
	public HydrologyMapTile.States states(HydrologyMapTile tile) {
		return this.index.states(tile);
	}

	@Override
	public HydrologyRiverTile rivers(HydrologyMapTile.Key key) {
		return this.index.rivers(key);
	}

	@Override
	public Outcome apply(Control control, Border border, Consumer<Outcome> terminal) throws IOException {
		switch (control) {
			case HydrologyControlRequest.Cancel cancel -> {
				return this.pregeneration.cancel(cancel.key());
			}
			case HydrologyControlRequest.Pregenerate pregenerate -> {
				return this.request(pregenerate.key(), pregenerate.mode(), border, terminal);
			}
			case HydrologyControlRequest.PregenerateLandmass byId -> {
				HydrologySnapshot.Point point = this.index.ownedPoint(byId.id());
				return point == null ? new Outcome(Result.NOT_FOUND, null, 0) : this.request(new RequestKey(point.x(), point.z(), 0), byId.mode(), border, terminal);
			}
			default -> {
				LandmassWorldSettings current = this.landscape.store().settings();
				LandmassWorldSettings changed = changeSettings(control, current);
				if (changed == null) {
					return new Outcome(Result.INVALID, null, 0);
				}
				if (!changed.equals(current)) {
					this.landscape.saveSettings(changed);
				}
				return new Outcome(Result.APPLIED, null, 1);
			}
		}
	}

	private static LandmassWorldSettings changeSettings(Control control, LandmassWorldSettings current) {
		return switch (control) {
			case HydrologyControlRequest.SetPaused pause -> current.withPaused(pause.paused());
			case HydrologyControlRequest.SetStartAhead distance -> current.withStartAheadBlocks(distance.blocks());
			case HydrologyControlRequest.SetWorkers workers -> {
				int cpu = Runtime.getRuntime().availableProcessors();
				yield workers.busy() <= cpu && workers.idle() <= cpu ? current.withWorkers(workers.busy(), workers.idle()) : null;
			}
			case HydrologyControlRequest.SetQuality quality -> current.withQuality(quality.quality() == Quality.PRESET
				? null : FluvialQuality.valueOf(quality.quality().name()));
			case HydrologyControlRequest.SetFastMode mode -> current.withFastMode(LandmassWorldSettings.FastMode.valueOf(mode.fastMode().name()));
			default -> null;
		};
	}

	private Outcome request(RequestKey key, HydrologySnapshot.FastMode mode, Border border, Consumer<Outcome> terminal) {
		return border.contains(key) ? this.pregeneration.enqueue(key, mode, terminal) : new Outcome(Result.INVALID, key, 0);
	}

	@Override
	public boolean hasPregenerationWork() {
		return this.pregeneration.pending().count() > 0;
	}

	@Override
	public void advancePregeneration(BooleanSupplier mayContinue) {
		this.pregeneration.tick(this.landscape.store().settings().paused(), mayContinue);
	}

	private ManualPregenerationController.Scan scan(RequestKey key) {
		LazyFluvialOverlay.ManualScan scan = this.overlay.manualScan(key);
		return new ManualPregenerationController.Scan() {
			@Override
			public boolean advance(int maxCells, BooleanSupplier mayContinue) {
				return scan.advance(maxCells, mayContinue);
			}

			@Override
			public List<ManualPregenerationController.Target> targets() {
				return scan.targets().stream().map(landmass -> new ManualPregenerationController.Target(
					() -> WorldHydrology.this.overlay.screenStatus(landmass),
					() -> WorldHydrology.this.overlay.offerManual(landmass, key),
					() -> WorldHydrology.this.overlay.withdrawManual(landmass))).toList();
			}
		};
	}

	@Override
	public void close() {
		this.service.close();
		this.viewWorker.execute(this.index::close);
		this.viewWorker.shutdown();
		this.mutationWorker.shutdown();
		try {
			if (!this.mutationWorker.awaitTermination(5, TimeUnit.SECONDS)) {
				this.mutationWorker.shutdownNow();
				LOGGER.warn("The hydrology control worker did not drain before the world closed");
			}
		} catch (InterruptedException interrupted) {
			this.mutationWorker.shutdownNow();
			Thread.currentThread().interrupt();
		}
	}

	private static ExecutorService worker(String name) {
		return Executors.newSingleThreadExecutor(work -> {
			Thread thread = new Thread(work, name);
			thread.setDaemon(true);
			thread.setPriority(Thread.NORM_PRIORITY - 1);
			return thread;
		});
	}

	private static String statusText(HydrologySnapshot snapshot) {
		var activity = snapshot.activity();
		var settings = snapshot.settings();
		var result = new StringBuilder("Hydrology")
			.append(" paused=").append(activity.paused()).append(" idle=").append(activity.idle())
			.append(" computing=").append(activity.running()).append(" queued=").append(activity.queued())
			.append(" manual=").append(activity.manualPending()).append(" ready=").append(activity.ready())
			.append(" refused=").append(activity.refused()).append(" damaged=").append(activity.damaged())
			.append(" indexComplete=").append(snapshot.indexComplete());
		if (settings != null) {
			result.append(" startAhead=").append(settings.startAheadBlocks()).append(" busy=").append(settings.busyWorkers())
				.append("/").append(settings.effectiveBusyWorkers()).append(" idleWorkers=").append(settings.idleWorkers())
				.append("/").append(settings.effectiveIdleWorkers()).append(" quality=").append(settings.qualityMode())
				.append("/").append(settings.effectiveQuality()).append(" budget=").append(settings.nodeBudget());
			for (var row : snapshot.entries()) {
				result.append('\n').append(row.id()).append(' ').append(row.state()).append(' ').append(row.queueState())
					.append(" progress=").append(row.progressPermille()).append(" reason=").append(row.reason());
			}
			for (var request : snapshot.pending()) {
				result.append('\n').append("pregenerate ").append(request.key().x()).append(' ').append(request.key().z())
					.append(' ').append(request.key().radius()).append(' ').append(request.state()).append(' ').append(request.reason());
			}
			if (snapshot.nextAfter() != null) {
				result.append('\n').append("nextAfter=").append(snapshot.nextAfter());
			}
		}
		return result.toString();
	}
}
