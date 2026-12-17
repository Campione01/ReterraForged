package raccoonman.reterraforged.server.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;

import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.RequestKey;
import raccoonman.reterraforged.network.hydrology.HydrologyControlRequest.SetPaused;
import raccoonman.reterraforged.network.hydrology.HydrologyMapTile;
import raccoonman.reterraforged.network.hydrology.HydrologyRiverTile;
import raccoonman.reterraforged.network.hydrology.HydrologySnapshot;
import raccoonman.reterraforged.network.hydrology.HydrologyStatusRequest;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate;
import raccoonman.reterraforged.network.hydrology.HydrologyUpdate.Result;
import raccoonman.reterraforged.server.hydrology.HydrologyService.Border;
import raccoonman.reterraforged.server.hydrology.HydrologyService.Peer;
import raccoonman.reterraforged.server.hydrology.ManualPregenerationController.Outcome;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassWorldSettings;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.ExploredLandscape;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.CoarseLandBitmap;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.IdleGenerationGate;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassSource;

final class HydrologyControlContractTest {
	private static final HydrologyMapTile.Key TILE = new HydrologyMapTile.Key(0, 0);

	@Test
	void lanRequiresARealLocalOwnerOrAnExplicitOperator() {
		assertTrue(HydrologyPermissions.canControlIntegrated(true, true, false, false));
		assertFalse(HydrologyPermissions.canControlIntegrated(true, false, false, true));
		assertFalse(HydrologyPermissions.canControlIntegrated(false, false, false, true));
		assertFalse(HydrologyPermissions.canControlIntegrated(false, false, true, false));
		assertTrue(HydrologyPermissions.canControlIntegrated(false, false, true, true));
	}

	@Test
	void flatOperatorsSeeCommandsAndAreToldHydrologyIsUnavailable() throws Exception {
		TestContexts.bootstrapMinecraft();
		HydrologyFlatClassLoadProbe.checkCommands();
	}

	@Test
	void guestReceivesAggregateStatusAndCannotReachPersistenceOrMap() {
		var world = new FakeWorld();
		var updates = new ArrayList<HydrologyUpdate>();
		Peer guest = peer(() -> false, updates);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, Runnable::run, () -> 20)) {
			service.status(guest, request(HydrologyStatusRequest.Action.OPEN));
			service.control(guest, new HydrologyControlRequest(1, service.sessionId(), new SetPaused(true)));
			service.control(guest, new HydrologyControlRequest(2, service.sessionId(),
				new HydrologyControlRequest.SetFastMode(HydrologySnapshot.FastMode.FAST)));
			assertEquals(Result.DENIED, ((HydrologyUpdate.ControlResult) updates.get(3).body()).code());
			assertEquals(0, world.saves);
			assertEquals(0, world.tiles);
			assertEquals(0, world.rivers);
			var snapshot = (HydrologySnapshot) updates.get(1).body();
			assertNull(snapshot.settings());
			assertTrue(snapshot.entries().isEmpty());
			assertTrue(snapshot.tileStates().isEmpty());
			assertEquals(Result.DENIED, ((HydrologyUpdate.ControlResult) updates.get(2).body()).code());
		}
	}

	@Test
	void rechecksQueuedMutationWhenOperatorPermissionIsRevoked() {
		var world = new FakeWorld();
		var worker = new ArrayDeque<Runnable>();
		var updates = new ArrayList<HydrologyUpdate>();
		var operator = new AtomicBoolean(true);
		Peer peer = peer(operator::get, updates);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, worker::addLast, () -> 20)) {
			service.control(peer, new HydrologyControlRequest(1, service.sessionId(), new SetPaused(true)));
			service.control(peer, new HydrologyControlRequest(2, service.sessionId(), new SetPaused(false)));
			assertEquals(0, world.saves);
			operator.set(false);
			worker.removeFirst().run();
			assertEquals(1, world.saves);
			assertTrue(world.paused);
			assertTrue(worker.isEmpty());
			assertEquals(List.of(Result.DENIED, Result.DENIED), updates.stream()
				.map(update -> ((HydrologyUpdate.ControlResult) update.body()).code()).toList());
		}
	}

	@Test
	void detailedProjectionIsDiscardedAfterPermissionChangesOrViewCloses() {
		var world = new FakeWorld();
		var worker = new ArrayDeque<Runnable>();
		var updates = new ArrayList<HydrologyUpdate>();
		var operator = new AtomicBoolean(true);
		Peer peer = peer(operator::get, updates);
		try (var service = new HydrologyService(world, Runnable::run, worker::addLast, Runnable::run, () -> 20)) {
			service.status(peer, request(HydrologyStatusRequest.Action.OPEN));
			operator.set(false);
			worker.removeFirst().run();
			assertEquals(1, updates.size());
			service.tick();
			worker.removeFirst().run();
			assertEquals(2, updates.size());
			assertNull(((HydrologySnapshot) updates.get(1).body()).settings());
			operator.set(true);
			service.status(peer, request(HydrologyStatusRequest.Action.REFRESH));
			service.status(peer, request(HydrologyStatusRequest.Action.CLOSE));
			worker.removeFirst().run();
			assertEquals(2, updates.size());
		}
	}

	@Test
	void statusRefreshesBeforeGeometryAndStaleSessionControlsAreRefused() {
		var world = new FakeWorld();
		var updates = new ArrayList<HydrologyUpdate>();
		var clock = new AtomicLong(20);
		Peer peer = peer(() -> true, updates);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, Runnable::run, clock::get)) {
			service.status(peer, request(HydrologyStatusRequest.Action.OPEN));
			assertEquals(1, world.tiles);
			assertEquals(1, world.rivers);
			world.riverDetail = HydrologyRiverTile.Detail.AVAILABLE;
			clock.addAndGet(1_000_000_000L);
			service.tick();
			assertEquals(2, world.tiles);
			assertEquals(2, updates.stream().filter(update -> update.body() instanceof HydrologySnapshot).count());
			assertEquals(List.of(HydrologyRiverTile.Detail.PARTIAL, HydrologyRiverTile.Detail.AVAILABLE),
				updates.stream().map(HydrologyUpdate::body).filter(HydrologyRiverTile.class::isInstance)
					.map(HydrologyRiverTile.class::cast).map(HydrologyRiverTile::detail).toList());
			clock.addAndGet(4_000_000_000L);
			service.tick();
			assertEquals(3, world.tiles);
			assertEquals(1, updates.stream().filter(update -> update.body() instanceof HydrologyMapTile).count());
			service.control(peer, new HydrologyControlRequest(2, service.sessionId() + 1, new SetPaused(true)));
			assertEquals(0, world.saves);
			assertEquals(Result.UNAVAILABLE, ((HydrologyUpdate.ControlResult) updates.getLast().body()).code());
		}
	}

	// A client takes the reply to a control as the point after which snapshots show it. A projection that read the world before the
	// control was applied must not arrive after the reply.
	@Test
	void aProjectionThatStartedBeforeAControlWasAnsweredIsNotDeliveredAfterTheReply() {
		var world = new FakeWorld();
		var updates = new ArrayList<HydrologyUpdate>();
		var clock = new AtomicLong(20);
		Peer peer = peer(() -> true, updates);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, Runnable::run, clock::get)) {
			world.afterRead = () -> {
				world.afterRead = null;
				service.control(peer, new HydrologyControlRequest(1, service.sessionId(), new SetPaused(true)));
			};
			service.status(peer, request(HydrologyStatusRequest.Action.OPEN));
			int reply = indexOfControlResult(updates);
			assertTrue(reply >= 0, "the control was answered");
			assertTrue(updates.subList(reply, updates.size()).stream().noneMatch(update -> update.body() instanceof HydrologySnapshot),
				"the snapshot read before the write does not follow its reply");
			service.tick();
			var after = updates.subList(reply, updates.size()).stream().map(HydrologyUpdate::body).filter(HydrologySnapshot.class::isInstance)
				.map(HydrologySnapshot.class::cast).toList();
			assertEquals(1, after.size(), "the view is projected again at once");
			assertTrue(after.getFirst().activity().paused(), "and shows the change");
		}
	}

	// Only the peer that gets a reply holds on to it, so a write by one admin must not delay what the others see. The writer repeats a
	// value the world already has in every round, which is the case that kept every projection from being delivered.
	@Test
	void anotherAdminRepeatingTheSameSettingDoesNotStarveTheOtherViews() {
		var world = new FakeWorld();
		var watched = new ArrayList<HydrologyUpdate>();
		var written = new ArrayList<HydrologyUpdate>();
		var clock = new AtomicLong(20);
		Peer watcher = peer(() -> true, watched);
		Peer writer = peer(() -> true, written);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, Runnable::run, clock::get)) {
			service.status(watcher, request(HydrologyStatusRequest.Action.OPEN));
			service.status(writer, request(HydrologyStatusRequest.Action.OPEN));
			for (int round = 1; round <= 8; round++) {
				long before = snapshots(watched).size();
				writeDuringTheNextRead(world, service, writer, round);
				clock.addAndGet(1_000_000_000L);
				service.tick();
				assertEquals(before + 1, snapshots(watched).size(), "the other view is projected in round " + round);
			}
		}
	}

	// The replying peer keeps writing, so its own projections keep being overtaken. After a bounded number of rounds its next write is
	// followed by a snapshot before anything else is applied, and no snapshot that was read before its first write follows that reply.
	@Test
	void aPeerThatKeepsWritingStillGetsASnapshotAfterAWrite() {
		var world = new FakeWorld();
		var written = new ArrayList<HydrologyUpdate>();
		var clock = new AtomicLong(20);
		Peer writer = peer(() -> true, written);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, Runnable::run, clock::get)) {
			service.status(writer, request(HydrologyStatusRequest.Action.OPEN));
			world.riverDetail = HydrologyRiverTile.Detail.AVAILABLE;
			int rounds = 0;
			for (int window = 1; window <= 3; window++) {
				int seen = snapshots(written).size();
				for (int round = 0; round < 3; round++) {
					writeDuringTheNextRead(world, service, writer, ++rounds);
					clock.addAndGet(1_000_000_000L);
					service.tick();
				}
				assertTrue(snapshots(written).size() > seen, "a snapshot reached the writer in rounds " + (rounds - 2) + " to " + rounds);
				if (window == 1) {
					assertTrue(riverDetails(written).contains(HydrologyRiverTile.Detail.AVAILABLE), "the river network reached the writer in the first window");
				}
			}
			int reply = indexOfControlResult(written);
			assertTrue(reply >= 0);
			assertEquals(List.of(HydrologyRiverTile.Detail.PARTIAL, HydrologyRiverTile.Detail.AVAILABLE), riverDetails(written),
				"the river network the writer got first is replaced once");
			assertTrue(snapshots(written.subList(reply, written.size())).stream().anyMatch(snapshot -> !snapshot.tileStates().isEmpty()),
				"tile states follow a write too");
			assertTrue(written.subList(reply, written.size()).stream().map(HydrologyUpdate::body).filter(HydrologySnapshot.class::isInstance)
				.map(HydrologySnapshot.class::cast).allMatch(snapshot -> snapshot.activity().paused()),
				"nothing read before the write follows its reply");
			assertTrue(snapshots(written).stream().skip(1).anyMatch(snapshot -> snapshot.activity().paused()));
		}
	}

	// The map the client holds for a view is gone when it asks for another one. If it asks for the first again before the second was
	// projected, the server must send the first again, not take it as already sent.
	@Test
	void aMapThatLeftTheViewAndCameBackBeforeTheOtherWasProjectedIsSentAgain() {
		var world = new FakeWorld();
		var updates = new ArrayList<HydrologyUpdate>();
		var queued = new ArrayDeque<Runnable>();
		var clock = new AtomicLong(20);
		Peer peer = peer(() -> true, updates);
		var other = new HydrologyMapTile.Key(1, 0);
		try (var service = new HydrologyService(world, Runnable::run, queued::addLast, Runnable::run, clock::get)) {
			service.status(peer, request(HydrologyStatusRequest.Action.OPEN));
			queued.removeFirst().run();
			assertEquals(1, tilesOf(updates, TILE).size(), "the first view got its tile");
			service.status(peer, view(HydrologyStatusRequest.Action.REFRESH, other));
			assertEquals(1, queued.size(), "the projection of the second view waits");
			service.status(peer, view(HydrologyStatusRequest.Action.REFRESH, TILE));
			queued.removeFirst().run();
			clock.addAndGet(1_000_000_000L);
			service.tick();
			queued.removeFirst().run();
			assertEquals(2, tilesOf(updates, TILE).size(), "the tile the client dropped is sent again");
		}
	}

	private static HydrologyStatusRequest view(HydrologyStatusRequest.Action action, HydrologyMapTile.Key tile) {
		return new HydrologyStatusRequest(1, action, null, List.of(tile), true);
	}

	private static List<HydrologyMapTile> tilesOf(List<HydrologyUpdate> updates, HydrologyMapTile.Key key) {
		return updates.stream().map(HydrologyUpdate::body).filter(HydrologyMapTile.class::isInstance).map(HydrologyMapTile.class::cast)
			.filter(tile -> tile.key().equals(key)).toList();
	}

	private static List<HydrologyRiverTile.Detail> riverDetails(List<HydrologyUpdate> updates) {
		return updates.stream().map(HydrologyUpdate::body).filter(HydrologyRiverTile.class::isInstance).map(HydrologyRiverTile.class::cast)
			.map(HydrologyRiverTile::detail).toList();
	}

	// A refused or failed control changed nothing, so nothing that was read around it is out of date.
	@Test
	void aControlThatChangedNothingDoesNotDropTheProjection() {
		var world = new FakeWorld();
		var updates = new ArrayList<HydrologyUpdate>();
		Peer peer = peer(() -> true, updates);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, Runnable::run, () -> 20)) {
			world.failSave = true;
			world.afterRead = () -> {
				world.afterRead = null;
				service.control(peer, new HydrologyControlRequest(1, service.sessionId(), new SetPaused(true)));
			};
			service.status(peer, request(HydrologyStatusRequest.Action.OPEN));
			assertEquals(Result.PERSISTENCE_FAILED, ((HydrologyUpdate.ControlResult) updates.get(indexOfControlResult(updates)).body()).code());
			assertEquals(1, snapshots(updates).size(), "the projection is delivered");
		}
	}

	private static void writeDuringTheNextRead(FakeWorld world, HydrologyService service, Peer writer, int id) {
		var armed = new AtomicBoolean(true);
		world.afterRead = () -> {
			if (armed.getAndSet(false)) {
				service.control(writer, new HydrologyControlRequest(id, service.sessionId(), new SetPaused(true)));
			}
		};
	}

	private static List<HydrologySnapshot> snapshots(List<HydrologyUpdate> updates) {
		return updates.stream().map(HydrologyUpdate::body).filter(HydrologySnapshot.class::isInstance).map(HydrologySnapshot.class::cast).toList();
	}

	private static int indexOfControlResult(List<HydrologyUpdate> updates) {
		for (int i = 0; i < updates.size(); i++) {
			if (updates.get(i).body() instanceof HydrologyUpdate.ControlResult) return i;
		}
		return -1;
	}

	@Test
	void aFailedSaveRepliesWithFailureAndLaterControlsCanRun() {
		var world = new FakeWorld();
		var updates = new ArrayList<HydrologyUpdate>();
		Peer peer = peer(() -> true, updates);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, Runnable::run, () -> 20)) {
			world.failSave = true;
			service.control(peer, new HydrologyControlRequest(1, service.sessionId(), new SetPaused(true)));
			assertEquals(Result.PERSISTENCE_FAILED, ((HydrologyUpdate.ControlResult) updates.getLast().body()).code());
			assertFalse(world.paused);
			world.failSave = false;
			service.control(peer, new HydrologyControlRequest(2, service.sessionId(), new SetPaused(true)));
			assertTrue(world.paused);
			assertEquals(Result.APPLIED, ((HydrologyUpdate.ControlResult) updates.getLast().body()).code());
		}
	}

	@Test
	void idleSettingsUseControlAuthorityAndSession(@TempDir Path save) throws Exception {
		StoreLandmasses.createEmptyStore(save);
		var updates = new ArrayList<HydrologyUpdate>();
		Peer guest = peer(() -> false, updates);
		Peer operator = peer(() -> true, updates);
		Path settingsFile = LandmassStore.directory(save).resolve(LandmassWorldSettings.FILE_NAME);
		String original = Files.readString(settingsFile);
		try (var landscape = openLandscape(save);
			var service = new HydrologyService(new FakeWorld(), Runnable::run, Runnable::run, Runnable::run, () -> 20)) {
			long session = service.sessionId();
			HydrologyService.IdleSettingsWriter saveSettings = request -> WorldHydrology.applyIdleSettings(landscape, request, new UUID(0, 1));
			service.idleSettings(guest, new IdleSettingsV2(1, session, false, 28, 10, 0), saveSettings);
			assertIdleReply(updates.getLast(), session, 1, Result.DENIED);

			service.idleSettings(operator, new IdleSettingsV2(2, session + 1, false, 28, 10, 0), saveSettings);
			assertIdleReply(updates.getLast(), session, 2, Result.UNAVAILABLE);

			service.close();
			service.idleSettings(operator, new IdleSettingsV2(3, session, false, 28, 10, 0), saveSettings);
			assertIdleReply(updates.getLast(), 0, 3, Result.UNAVAILABLE);
			assertTrue(landscape.store().settings().idleGenerationEnabled());
			assertEquals(original, Files.readString(settingsFile));
		}
	}

	@Test
	void idleSettingsApplyAtTheNextCheckpointAndSurviveReopen(@TempDir Path save) throws Exception {
		StoreLandmasses.createEmptyStore(save);
		var updates = new ArrayList<HydrologyUpdate>();
		Peer operator = peer(() -> true, updates);
		LandmassWorldSettings expected;
		try (var landscape = openLandscape(save);
			var service = new HydrologyService(new FakeWorld(), Runnable::run, Runnable::run, Runnable::run, () -> 20)) {
			var current = landscape.store().settings().withStartAheadBlocks(1536);
			landscape.saveSettings(current);
			expected = current.withIdleGeneration(false, 28, 10, 0);
			var overlay = landscape.overlay();
			long now = System.nanoTime();
			for (int tick = 1; tick <= 40; tick++) {
				overlay.completedIdleTick(tick, now - (40 - tick) * 15_000_000L, 8_000_000L, 50_000_000L, 1);
			}
			assertEquals(IdleGenerationGate.Reason.ELIGIBLE, overlay.idleDecision().reason());

			long session = service.sessionId();
			HydrologyService.IdleSettingsWriter saveSettings = request -> WorldHydrology.applyIdleSettings(landscape, request, new UUID(0, 2));
			service.idleSettings(operator, new IdleSettingsV2(4, session, false, 28, 10, 0), saveSettings);
			assertIdleReply(updates.getLast(), session, 4, Result.APPLIED);
			assertEquals(expected, landscape.store().settings());
			assertEquals(IdleGenerationGate.Reason.DISABLED, overlay.idleDecision().reason());
			assertEquals(0, overlay.idleDecision().workers());
			assertTrue(Files.readAllLines(LandmassStore.directory(save).resolve(LandmassWorldSettings.FILE_NAME))
				.containsAll(List.of("idleGenerationEnabled=false", "idleTargetMspt=28", "idleCpuDutyPercent=10", "idleNeighbourCount=0")));

			service.idleSettings(operator, new IdleSettingsV2(5, session, false, 28, 10, 0), saveSettings);
			assertIdleReply(updates.getLast(), session, 5, Result.APPLIED);
		}
		try (var reopened = openLandscape(save)) {
			assertEquals(expected, reopened.store().settings());
			assertEquals(IdleGenerationGate.Reason.DISABLED, reopened.overlay().idleDecision().reason());
		}
	}

	@Test
	void idleSettingsReportWriteFailureAndShareTheV1Queue() {
		var world = new FakeWorld();
		var worker = new ArrayDeque<Runnable>();
		var updates = new ArrayList<HydrologyUpdate>();
		var allowed = new AtomicBoolean(true);
		Peer operator = peer(allowed::get, updates);
		try (var service = new HydrologyService(world, Runnable::run, Runnable::run, worker::addLast, () -> 20)) {
			long session = service.sessionId();
			service.idleSettings(operator, new IdleSettingsV2(1, session, true, 35, 25, 2), request -> {
				throw new IOException("fixture idle settings save failure");
			});
			worker.removeFirst().run();
			assertIdleReply(updates.getLast(), session, 1, Result.PERSISTENCE_FAILED);

			service.control(operator, new HydrologyControlRequest(2, session, new SetPaused(true)));
			for (int id = 3; id <= 35; id++) {
				service.idleSettings(operator, new IdleSettingsV2(id, session, false, 35, 25, 2), request -> {
					throw new AssertionError("Revoked operators cannot write idle settings");
				});
			}
			assertIdleReply(updates.getLast(), session, 35, Result.CAPACITY);
			allowed.set(false);
			worker.removeFirst().run();
			assertEquals(1, world.saves);
			assertTrue(worker.isEmpty());
			for (int id = 3; id <= 34; id++) {
				assertIdleReply(updates.get(id), session, id, Result.DENIED);
			}
		}
	}

	private static void assertIdleReply(HydrologyUpdate update, long session, long request, Result result) {
		assertEquals(session, update.sessionId());
		assertEquals(0, update.viewId());
		assertEquals(new HydrologyUpdate.ControlResult(request, result, new RequestKey(0, 0, 0), 0), update.body());
	}

	private static ExploredLandscape openLandscape(Path path) throws IOException, FluvialOverlayUnavailableException {
		var store = LandmassStore.open(path, StoreLandmasses.identity(), ignored -> {});
		var source = new LandmassSource() {
			@Override public List<Plan> locate(int gridX, int gridZ) { throw new AssertionError("No landmass should be located"); }
			@Override public Outcome compute(Plan plan, Work work) { throw new AssertionError("No landmass should be computed"); }
		};
		return new ExploredLandscape(store, source, new CoarseLandBitmap((x, z) -> false), StoreLandmasses.UNITS,
			FluvialQuality.BALANCED, 4, ignored -> {}, ignored -> {});
	}

	private static Peer peer(BooleanSupplier operator, List<HydrologyUpdate> updates) {
		return new Peer(new Object(), () -> true, operator, () -> new Border(-100, -100, 100, 100), updates::add);
	}

	private static HydrologyStatusRequest request(HydrologyStatusRequest.Action action) {
		return new HydrologyStatusRequest(1, action, null, action == HydrologyStatusRequest.Action.CLOSE ? List.of() : List.of(TILE),
			action != HydrologyStatusRequest.Action.CLOSE);
	}

	private static final class FakeWorld implements HydrologyService.World {
		int saves, tiles, rivers;
		boolean paused, failSave;
		Runnable afterRead;
		HydrologyRiverTile.Detail riverDetail = HydrologyRiverTile.Detail.PARTIAL;

		@Override
		public void advanceIndex() {
		}

		@Override
		public HydrologySnapshot snapshot(boolean detailed, String after, int limit, List<HydrologyMapTile.States> states) {
			var activity = new HydrologySnapshot.Activity(this.paused, false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
			var settings = new HydrologySnapshot.Settings(2048, 0, 0, 2, 4, 8, 1,
				HydrologySnapshot.Quality.PRESET, HydrologySnapshot.Quality.BALANCED, 12 << 20);
			var snapshot = new HydrologySnapshot(activity, detailed ? settings : null, List.of(), null, true, List.of(), states);
			if (this.afterRead != null) this.afterRead.run();
			return snapshot;
		}

		@Override
		public HydrologyMapTile tile(HydrologyMapTile.Key key) {
			this.tiles++;
			return new HydrologyMapTile(key, 1, false, new byte[4096], List.of());
		}

		@Override
		public HydrologyMapTile.States states(HydrologyMapTile tile) {
			return new HydrologyMapTile.States(tile.key(), tile.geometryRevision(), List.of());
		}

		@Override
		public HydrologyRiverTile rivers(HydrologyMapTile.Key key) {
			this.rivers++;
			return new HydrologyRiverTile(key, this.riverDetail, List.of());
		}

		@Override
		public Outcome apply(HydrologyControlRequest.Control control, Border border, Consumer<Outcome> terminal) throws IOException {
			if (this.failSave) {
				throw new IOException("fixture save failure");
			}
			this.saves++;
			this.paused = ((SetPaused) control).paused();
			return new Outcome(Result.APPLIED, null, 1);
		}

		@Override
		public boolean hasPregenerationWork() {
			return false;
		}

		@Override
		public void advancePregeneration(BooleanSupplier mayContinue) {
			throw new AssertionError("Nothing was queued");
		}
	}
}
