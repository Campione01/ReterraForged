package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.test.TestDeadlines;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore.Step;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException.VersionDirection;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;

class LandmassFastProfileTest {
	@TempDir Path root;
	private static PreparedLandmass standard;
	private static PreparedLandmass fast;

	@BeforeAll
	static void solve() {
		standard = StoreLandmasses.solveCurrent(0, 0);
		// Reuse the exact content to isolate key changes caused by computation provenance alone.
		fast = new PreparedLandmass(standard.details(), standard.stored(), standard.storedFormHash(), standard.inputContentHash(),
			ComputationProfile.FAST);
	}

	@Test
	void keysAndHeadersBindFastEvenForEqualSolverBytes() throws Exception {
		var legacy = this.create("standard").commit(standard).entry();
		var store = this.create("fast");
		var profiled = store.commit(fast).entry();
		assertEquals(legacy.storedForm().storedFormHash(), profiled.storedForm().storedFormHash());
		assertNotEquals(legacy.storedForm().raster(), profiled.storedForm().raster());
		assertNotEquals(legacy.storedForm().vectors(), profiled.storedForm().vectors());
		assertEquals(ComputationProfile.FAST, profiled.profile());
		assertEquals(ComputationProfile.FAST, RasterContainer.peekHeader(
			store.directory().resolve(profiled.storedForm().raster().fileName()), profiled.storedForm().raster(), LandmassStore.LIMITS).profile());
		assertEquals(LandmassEntry.VERSION, ByteBuffer.wrap(legacy.serialize()).getInt(Integer.BYTES));
		assertEquals(LandmassEntry.PROFILE_VERSION, ByteBuffer.wrap(profiled.serialize()).getInt(Integer.BYTES));
		System.out.println("PASS FAST profile changes both artifact keys for identical solved content");
	}

	@Test
	void concurrentProfilesOpenTheFirstVerifiedWinner() throws Exception {
		var store = this.create("race");
		var otherSession = this.open("race");
		var start = new CountDownLatch(1);
		try (var tasks = Executors.newFixedThreadPool(2)) {
			var a = tasks.submit(() -> {
				start.await();
				return store.commit(standard);
			});
			var b = tasks.submit(() -> {
				start.await();
				return otherSession.commit(fast);
			});
			start.countDown();
			var left = TestDeadlines.get(a, 30, TimeUnit.SECONDS);
			var right = TestDeadlines.get(b, 30, TimeUnit.SECONDS);
			assertNotEquals(left.entryWritten(), right.entryWritten());
			assertEquals(left.entry(), right.entry());
			assertEquals(left.entry(), this.open("race").lookup(fast.details().domainId()).entry());
		}
		System.out.println("PASS concurrent STANDARD and FAST publications return the same verified winner");
	}

	@Test
	void interruptedPublicationRestoresTheExactEntryAfterASettingChange() throws Exception {
		var clean = this.create("clean");
		var expected = clean.commit(fast).entry();
		for (Step interruption : List.of(Step.VERIFIED, Step.ENTRY_STAGED, Step.ENTRY_RENAMED)) {
			String name = interruption.name();
			var crashed = this.create(name);
			crashed.saveSettings(crashed.settings().withFastMode(LandmassWorldSettings.FastMode.FAST));
			crashed.probe((step, id) -> {
				if (step == interruption) throw new InterruptedCommit();
			});
			assertThrows(InterruptedCommit.class, () -> crashed.commit(fast));
			crashed.saveSettings(crashed.settings().withFastMode(LandmassWorldSettings.FastMode.STANDARD));
			var recovered = this.open(name);
			var entry = recovered.lookup(expected.domainId()).entry();
			assertEquals(expected, entry);
			assertEquals(LandmassWorldSettings.FastMode.STANDARD, recovered.settings().fastMode());
			assertFalse(Files.exists(PendingLandmassCommit.path(recovered.directory(), entry.domainId())));
			assertFalse(Files.exists(PendingLandmassCommit.raster(recovered.directory(), entry.domainId())));
			for (String file : List.of(entry.fileName(), entry.storedForm().raster().fileName(), entry.storedForm().vectors().fileName())) {
				assertArrayEquals(Files.readAllBytes(clean.directory().resolve(file)), Files.readAllBytes(recovered.directory().resolve(file)));
			}
			try (var opened = recovered.open(entry, 1)) {
				assertTrue(LandmassStoreTest.assertReadsAs(fast, opened.island()) > 0);
			}
		}
		System.out.println("PASS interrupted FAST publication recovers the recorded profile, bytes and reader samples");
	}

	@Test
	void pendingFastPublicationVerifiesAndRecoversItsRillCompanion() throws Exception {
		var box = this.create("rill-coordinates").commit(standard).entry().ownedBox();
		var plan = RillPlan.of(List.of(new RillPlan.Column(box.minX(), box.minZ(), 100, 101)));
		var withRills = new PreparedLandmass(fast.details(), fast.stored(), fast.storedFormHash(), fast.inputContentHash(),
			plan, ComputationProfile.FAST);
		var clean = this.create("fast-with-rills");
		var expected = clean.commit(withRills).entry();
		byte[] companion = Files.readAllBytes(clean.directory().resolve(expected.rills().fileName()));

		for (String name : List.of("rills-recover", "rills-missing")) {
			var crashed = this.create(name);
			crashed.probe((step, id) -> {
				if (step == Step.VERIFIED) throw new InterruptedCommit();
			});
			assertThrows(InterruptedCommit.class, () -> crashed.commit(withRills));
			var pending = PendingLandmassCommit.path(crashed.directory(), expected.domainId());
			var stagedCompanion = crashed.directory().resolve(expected.rills().fileName());
			assertTrue(Files.exists(pending));
			assertArrayEquals(companion, Files.readAllBytes(stagedCompanion));
			if (name.equals("rills-missing")) {
				Files.move(stagedCompanion, this.root.resolve("displaced-fast-companion"));
				var unavailable = assertThrows(FluvialOverlayUnavailableException.class, () -> this.open(name));
				assertEquals(StoredLandmassException.Part.RILLS,
					assertInstanceOf(StoredLandmassException.class, unavailable.getCause()).part());
				assertFalse(Files.exists(crashed.directory().resolve(expected.fileName())));
				assertTrue(Files.exists(pending));
			} else {
				var reopened = this.open(name);
				var entry = reopened.lookup(expected.domainId()).entry();
				assertEquals(expected, entry);
				assertEquals(ComputationProfile.FAST, entry.profile());
				assertFalse(Files.exists(pending));
				try (var opened = reopened.open(entry, 1)) {
					assertEquals(plan, opened.island().rills());
				}
			}
		}
	}

	@Test
	void evictionAndRestartKeepFastAndRejectUnknownProfileWithoutRepair() throws Exception {
		var store = this.create("eviction");
		var committed = store.commit(fast).entry();
		String id = committed.domainId();
		store.saveSettings(store.settings().withFastMode(LandmassWorldSettings.FastMode.STANDARD));
		for (int index = 1; index <= 64; index++) {
			String other = StoreLandmasses.domainId(index);
			store.commitRefusal(other, fast.details().nodeBudget(), fast.details().coarseLand(),
				new PreparedLandmass.Refusal("NO_COASTAL_BASIN", false, "eviction fixture"));
		}
		for (var view : List.of(store, this.open("eviction"))) {
			var recalled = view.lookup(id).entry();
			assertEquals(committed, recalled);
			try (var opened = view.open(recalled, 1)) {
				assertTrue(LandmassStoreTest.assertReadsAs(fast, opened.island()) > 0);
			}
		}
		Path entryPath = store.directory().resolve(committed.fileName());
		byte[] unsupported = committed.serialize();
		ByteBuffer.wrap(unsupported).putInt(3 * Integer.BYTES, ComputationProfile.FAST.revision() + 1);
		FineOnlyStoreTest.rehash(unsupported);
		Files.write(entryPath, unsupported);
		var restarted = this.open("eviction");
		var failure = restarted.lookup(id).failure();
		assertEquals(StoredLandmassException.Reason.UNSUPPORTED_VERSION, failure.reason());
		assertThrows(StoredLandmassException.class, () -> restarted.prepareRecompute(id, failure));
		assertThrows(StoredLandmassException.class, () -> restarted.commit(standard));
		assertArrayEquals(unsupported, Files.readAllBytes(entryPath));
		System.out.println("PASS eviction and restart retain FAST, unsupported profile revision is protected from repair");
	}

	@Test
	void rejectsOlderFastRevisionsWithoutRemovingCommittedFiles() throws Exception {
		String name = "older-fast-profile";
		var store = this.create(name);
		var committed = store.commit(fast).entry();
		String id = committed.domainId();
		Path entryPath = store.directory().resolve(committed.fileName());
		Path rasterPath = store.directory().resolve(committed.storedForm().raster().fileName());
		Path vectorPath = store.directory().resolve(committed.storedForm().vectors().fileName());
		for (int revision : new int[] {ComputationProfile.FAST.revision() - 2, ComputationProfile.FAST.revision() - 1}) {
			byte[] earlier = committed.serialize();
			ByteBuffer.wrap(earlier).putInt(3 * Integer.BYTES, revision);
			FineOnlyStoreTest.rehash(earlier);
			Files.write(entryPath, earlier);
			var reopened = this.open(name);
			var failure = reopened.lookup(id).failure();
			assertEquals(StoredLandmassException.Reason.UNSUPPORTED_VERSION, failure.reason());
			assertEquals(VersionDirection.OLDER, failure.versionDirection());
			assertThrows(StoredLandmassException.class, () -> reopened.prepareRecompute(id, failure));
			assertThrows(StoredLandmassException.class, () -> reopened.commit(fast));
			assertArrayEquals(earlier, Files.readAllBytes(entryPath));
			assertTrue(Files.isRegularFile(rasterPath));
			assertTrue(Files.isRegularFile(vectorPath));
		}
	}

	private LandmassStore create(String name) throws Exception {
		StoreLandmasses.createEmptyStore(this.root.resolve(name));
		return this.open(name);
	}

	private LandmassStore open(String name) throws Exception {
		return LandmassStore.open(this.root.resolve(name), StoreLandmasses.identity(), message -> {});
	}

	private static final class InterruptedCommit extends RuntimeException {}
}
