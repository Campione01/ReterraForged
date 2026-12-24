package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.ComputationProfile;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.RasterContainer;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.StoredFormFiles;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.StoreLandmasses;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.AdmissionCollector;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.HeapReservations;
import raccoonman.reterraforged.world.worldgen.hydrology.rill.RillPlan;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ChannelVectors;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ContentHash;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.ReadParameters;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

class KeeperPublicationTest {
	private static final int NODES = StoredForm.EDGE * StoredForm.EDGE;

	private static long array(long bytes) {
		return 32 + ((bytes + 15) & ~15L);
	}

	// One mask byte, dz and flags per tile. The raw and worst-case DEFLATE arrays
	// overlap the 8 KiB transfer array, two tile records and codec state.
	static long batchBytes(int slots) {
		long raw = 1 + 3L * NODES;
		long slot = 64 + 96 + 512 + array(8192) + array(raw) + array(raw + raw / 128 + 1024);
		return 128 + array(18) + array(8L * slots) + slots * slot;
	}

	static LandmassSource.Computed island(int slots) {
		return computed(form(slots, 1), null);
	}

	private static LandmassSource.Computed computed(StoredForm form, RillPlan rills) {
		return new LandmassSource.Computed(form, ArtifactFingerprint.parse(ContentHash.of(form)), ArtifactFingerprint.hashUtf8("input"),
			true, new long[0], LandmassSource.Timing.NONE, List.of(), rills, ComputationProfile.STANDARD);
	}

	private static StoredForm form(int slots, int spacing) {
		int width = slots * StoredForm.TILE;
		var header = new StoredForm.Header(StoredForm.VERSION, 0, 0, spacing, width, 1, StoreLandmasses.SEA, new ReadParameters());
		var tiles = new StoredForm.Tile[slots];
		for (int x = 0; x < slots; x++) {
			var flags = new byte[NODES];
			flags[StoredForm.APRON_LO * (StoredForm.EDGE + 1)] = StoredForm.OWNED;
			tiles[x] = new StoredForm.Tile(x, 0, new short[NODES], null, flags, null);
		}
		int cells = Math.ceilDiv((width - 1) * spacing, ChannelVectors.INDEX_CELL) + 1;
		var f = new float[0];
		var i = new int[0];
		var vectors = ChannelVectors.of(new int[1], f, f, f, f, f, i, i, new byte[0], f, i, 0, 0, cells, 1, new int[cells + 1], i);
		return new StoredForm(header, tiles, vectors);
	}

	private static long namedArrays(StoredForm form) {
		// start, eleven empty columns, four index scalars and the spatial prefix.
		return array(4) + 11 * array(0) + 2 * array(8) + 2 * array(4) + array(4L * form.vectors.cellStart.length);
	}

	@Test
	void intersectingPublicationsCannotSpendTheSameHeap(@TempDir Path directory) throws Exception {
		TestContexts.bootstrapMinecraft();
		StoreLandmasses.createEmptyStore(directory);
		var store = LandmassStore.open(directory, StoreLandmasses.identity(), ignored -> {});
		var collector = new AdmissionCollector(() -> 0L, () -> {});
		var account = new HeapReservations(collector);
		long budget = batchBytes(32) + batchBytes(24) - 1;
		var keeper = new StoredLandmassKeeper(store, 1, collector, () -> budget);
		var first = island(32);
		var second = island(24);
		try (var held = keeper.reserveReadback(account, first, () -> {})) {
			assertEquals(batchBytes(32), held.bytes());
			var shortage = assertThrows(HeapReservations.Shortage.class, () -> keeper.reserveReadback(account, second, () -> {}));
			assertTrue(shortage.othersInTheWay());
			assertEquals(batchBytes(24), shortage.required());
			assertEquals(batchBytes(32), shortage.heldByOthers());
			assertEquals(1, account.live());
		}
		try (var admitted = keeper.reserveReadback(account, second, () -> {})) {
			assertEquals(batchBytes(24), admitted.bytes());
			assertEquals(batchBytes(24), account.reserved());
		}
		assertEquals(0, account.live());
		assertEquals(0, account.reserved());
	}

	@Test
	void shorterBatchCanStraddleTheLargestBatchBoundary() {
		var form = form(56, 1);
		Arrays.fill(form.tiles, 0, 24, null);
		Arrays.fill(form.tiles, 48, 56, null);
		assertEquals(batchBytes(24), StoredLandmassKeeper.publicationBytes(computed(form, null)));
	}

	@Test
	void finalHashOverlapsEveryTileAndTheOpenIndex() {
		var form = form(96, 96);
		long tiles = array(8L * 96) + 96 * (128 + array(2L * NODES) + array(NODES));
		long hash = array(4L * form.vectors.cellStart.length);
		long index = RasterContainer.actualRetainedIndexBytes(form);
		assertEquals(index + namedArrays(form) + tiles + hash, StoredLandmassKeeper.publicationBytes(computed(form, null)));
	}

	@Test
	void captureConversionAndMaterializedVectorCopiesUseDifferentPeaks() {
		var base = form(1, 1);
		int rows = 100_000;
		var step = new int[rows];
		var node = new int[rows];
		var area = new float[rows];
		Arrays.fill(step, 1);
		Arrays.fill(area, 1f);
		var captures = StoredForm.CaptureTable.fromColumns(base.header.width, step, node, node, node, node, area, node, node);
		var form = new StoredForm(base.header, base.tiles, base.vectors, captures);
		long table = 8 * array(4L * rows);
		var vectors = StoredFormFiles.actualPublicationBytes(form, LandmassStore.LIMITS);
		assertEquals(namedArrays(base) + 2 * table + 192 + 80, vectors.decode());
		// A file contains only one table. Its backing can double while growing
		// and its final trimmed result has to fit beside it.
		long payload = 8L * Integer.BYTES * rows;
		long copies = array(2 * (payload + 88)) + array(payload + 88);
		assertTrue(vectors.write() >= copies + 2 * array(65536));
		assertTrue(vectors.write() < 4 * payload);
		assertEquals(vectors.write(), StoredLandmassKeeper.publicationBytes(computed(form, null)));
	}

	@Test
	void adaptiveDecodeKeepsNamedArraysAndRestoredRunsBesideThePagePair() {
		int runs = 1024;
		var form = form(1, runs).withBlockFacts(BlockFacts.EMPTY.withUnattachedRuns(runs, sink -> {
			for (int z = 0; z < runs; z++) sink.add(z, 0, 1);
		}));
		long logical = 32 + 12L * runs;
		long decoded = 80 + 64 + 112 + array(8) + array(12L * runs);
		long pages = array(logical + 1) + array(logical + 65536) + array(65536) + array(8192);
		long envelope = array(88) + 2 * array(1) + 6 * array(32) + 2 * array(65536);
		long expected = namedArrays(form) + decoded + pages + envelope;
		assertEquals(expected, StoredFormFiles.actualPublicationBytes(form, LandmassStore.LIMITS).decode());
	}

	@Test
	void roleBearingRillFrameAndItsHeaderOverlapTheVerifiedIndex() throws IOException {
		var form = form(1, 1);
		int count = 480_000;
		var plan = RillPlan.readOrdered(count, true, i -> new RillPlan.Column(i, 0, 1, 2, RillPlan.Role.PLUNGE));
		long frame = array(88 + 76 + 17L * count) + array(88) + 2 * array(32) + 864;
		assertEquals(RasterContainer.actualRetainedIndexBytes(form) + frame, StoredLandmassKeeper.publicationBytes(computed(form, plan)));
	}
}
