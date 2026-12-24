package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Size;
import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.BlockFacts;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.PackedBlockFactsTest;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.Material;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.Round6Contracts.WetKind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.RowParallel;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.SolveControl;

class MaterialSegmentTest {
	@BeforeAll
	static void bootstrap() {
		FluvialTransportTestBootstrap.bootstrap();
	}

	private static LandmassPreparation.HeapAllowance account(GraphAdmissionFixture fixture, Path dir,
			TerrainScratch.DiskSpace disk) throws ReflectiveOperationException {
		var account = (LandmassPreparation.HeapAllowance) fixture.publication();
		// Supply only the scratch directory normally obtained from the terrain frames.
		var field = LandmassPreparation.HeapAllowance.class.getDeclaredField("scratch");
		field.setAccessible(true);
		field.set(account, new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("publication"), disk));
		return account;
	}

	private static NativePublicationSurvey survey(PublicationMemory account, RowParallel rows, SolveControl control) {
		return new NativePublicationSurvey(Size.blocks(1, 1), 1, null, bounds -> true, rows, control,
			account, 4096, () -> fail("unexpected renderer"), (x, z) -> fail("unexpected scalar read"));
	}

	@Test
	void eachBorrowRechecksTheRemainingGrowthAtTheFirstExtendingWrite(@TempDir Path dir) throws Exception {
		long floor = TerrainScratch.FREE_FLOOR;
		var free = new AtomicLong(floor + 12);
		var probes = new AtomicInteger();
		try (var fixture = new GraphAdmissionFixture(); var rows = new RowParallel(1)) {
			var heap = account(fixture, dir, ignored -> {
				probes.incrementAndGet();
				return free.get();
			});
			var permit = heap.materialReservation(12);
			assertNotNull(permit);
			Path file = TerrainScratchTest.attempt(dir.resolve("cache/reterraforged/hydrology-scratch"), "s");
			try (var scan = survey(heap, rows, SolveControl.NONE)) {
				int before = probes.get();
				var first = scan.materialSegment(8);
				assertNotNull(first);
				free.decrementAndGet();
				assertThrows(UncheckedIOException.class, () -> first.write(0, ByteBuffer.allocate(4)));
				assertEquals(0, Files.size(file));
				assertEquals(before + 1, probes.get());

				free.incrementAndGet();
				var retry = scan.materialSegment(8);
				retry.write(0, ByteBuffer.allocate(4));
				retry.write(4, ByteBuffer.allocate(4));
				assertEquals(before + 2, probes.get(), "one recheck per growing segment");
				assertEquals(8, Files.size(file));

				var longer = scan.materialSegment(12);
				free.set(floor + 11);
				longer.write(0, ByteBuffer.allocate(8));
				longer.read(0, ByteBuffer.allocate(8));
				assertEquals(before + 2, probes.get(), "overwriting and reading reuse the existing prefix");
				var tail = ByteBuffer.allocate(4);
				assertThrows(UncheckedIOException.class, () -> longer.write(8, tail));
				assertEquals(0, tail.position());
				assertEquals(8, Files.size(file));
				assertEquals(12, permit.chargedBytes());

				free.incrementAndGet();
				scan.materialSegment(12).write(8, tail);
				assertEquals(12, Files.size(file));
				assertEquals(before + 4, probes.get());
			}
		}
	}

	@Test
	void workersTransferTheirRangesOnceTheRoomIsSecured(@TempDir Path dir) throws Exception {
		int part = 1 << 12, parts = 200;
		long floor = TerrainScratch.FREE_FLOOR;
		var free = new AtomicLong(floor + part * parts);
		var probes = new AtomicInteger();
		var coordinator = Thread.currentThread();
		var control = new SolveControlAdapter(() -> {
			assertSame(coordinator, Thread.currentThread());
			return false;
		}, (stage, progress) -> {});
		try (var fixture = new GraphAdmissionFixture(); var rows = new RowParallel(16)) {
			var heap = account(fixture, dir, ignored -> {
				probes.incrementAndGet();
				return free.get();
			});
			assertNotNull(heap.materialReservation(part * parts));
			Path file = TerrainScratchTest.attempt(dir.resolve("cache/reterraforged/hydrology-scratch"), "s");
			try (var scan = survey(heap, rows, control)) {
				int before = probes.get();
				free.decrementAndGet();
				assertThrows(UncheckedIOException.class, () -> scan.materialSegment(part * parts).shared());
				assertEquals(0, Files.size(file));
				free.incrementAndGet();
				var segment = scan.materialSegment(part * parts);
				var shared = segment.shared();
				assertEquals(before + 2, probes.get());
				rows.forTasks(parts, i -> {
					var bytes = ByteBuffer.allocate(part);
					while (bytes.hasRemaining()) bytes.putInt(i);
					shared.write((long) i * part, bytes.flip());
				});
				assertEquals(before + 2, probes.get(), "no write asks for room again");
				assertEquals(part * parts, Files.size(file));
				rows.forTasks(parts, i -> {
					var bytes = ByteBuffer.allocate(part);
					shared.read((long) i * part, bytes);
					bytes.flip();
					while (bytes.hasRemaining()) assertEquals(i, bytes.getInt());
				});
				assertThrows(IndexOutOfBoundsException.class, () -> shared.write(part * parts, ByteBuffer.allocate(1)));
			}
		}
	}

	@Test
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void workersDescribeTheSameRowsFromTheFile(@TempDir Path dir) throws Exception {
		var columns = new ArrayList<BlockFacts.Column>();
		for (int i = 0; i < 30 * 1024 + 9; i++) {
			columns.add(new BlockFacts.Column(i % 256 - 100, i / 256 - 100, 95, 99, WetKind.RIVER, Material.BASE,
				0, -1, i % 7 == 0, i, new BlockFacts.Section(101, 95, i, 3), List.of(), true));
		}
		String property = "rtf.fluvial.publicationMetrics";
		String previous = System.setProperty(property, "true");
		try (var fixture = new GraphAdmissionFixture(); var rows = new RowParallel(16); var one = new RowParallel(1)) {
			byte[] expected;
			try (var scan = survey((PublicationMemory) fixture.publication(), one, SolveControl.NONE)) {
				expected = PackedBlockFactsTest.encoded(PackedBlockFactsTest.dressOrdered(columns, scan, scan));
			}
			var heap = account(fixture, dir, ignored -> 32L << 30);
			long baseline = fixture.reservations.reserved();
			long bytes = columns.size() * 71L;
			assertNotNull(heap.materialReservation(bytes));
			try (var scan = survey(heap, rows, SolveControl.NONE)) {
				assertArrayEquals(expected, PackedBlockFactsTest.encoded(PackedBlockFactsTest.dressOrdered(columns, scan, scan)));
				var io = JsonParser.parseString(scan.metrics()).getAsJsonObject().getAsJsonObject("materialIo");
				assertEquals(31, io.get("loads").getAsLong());
				assertEquals(bytes, io.get("read").getAsLong());
			}
			assertEquals(baseline, fixture.reservations.reserved());
		} finally {
			if (previous == null) System.clearProperty(property);
			else System.setProperty(property, previous);
		}
	}

	@ParameterizedTest
	@ValueSource(booleans = {false, true})
	@ResourceLock(Resources.SYSTEM_PROPERTIES)
	void cancellationDuringSegmentIoReleasesTheSurveyThenTheIsland(boolean read, @TempDir Path dir) throws Exception {
		// Four read groups of river sections span two write pages. No row requests terrain.
		var columns = new ArrayList<BlockFacts.Column>();
		for (int i = 0; i < 4096; i++) {
			columns.add(new BlockFacts.Column(i % 64, i / 64, 95, 99, WetKind.RIVER, Material.BASE,
				0, -1, false, 2, new BlockFacts.Section(101, 95, 0, 3), List.of(), true));
		}
		long bytes = columns.size() * 71L;
		var fixture = new GraphAdmissionFixture();
		Path file;
		String property = "rtf.fluvial.publicationMetrics";
		String previous = System.setProperty(property, "true");
		try (fixture; var rows = new RowParallel(1)) {
			var heap = account(fixture, dir, ignored -> 32L << 30);
			long baseline = fixture.reservations.reserved();
			var permit = heap.materialReservation(bytes + 1);
			assertNotNull(permit);
			file = TerrainScratchTest.attempt(dir.resolve("cache/reterraforged/hydrology-scratch"), "s");
			var calls = new AtomicInteger();
			int stop = read ? 4 : 2; // second read or second write
			var control = new SolveControlAdapter(() -> calls.incrementAndGet() == stop, (stage, progress) -> {});
			var scan = survey(heap, rows, control);
			var failure = assertThrows(CancellationException.class, () -> {
				try (scan) {
					PackedBlockFactsTest.dressOrdered(columns, scan, scan);
				}
			});
			assertEquals(0, failure.getSuppressed().length);
			assertEquals(stop, calls.get());
			assertEquals(read ? bytes : 1L << 18, Files.size(file));
			if (read) {
				var io = JsonParser.parseString(scan.metrics()).getAsJsonObject().getAsJsonObject("materialIo");
				assertEquals(1, io.get("loads").getAsLong());
				assertEquals(1024L * 71, io.get("read").getAsLong());
			}
			assertEquals(baseline, fixture.reservations.reserved(), "attempt retired its columns and cache");
			assertSame(permit, heap.materialReservation(bytes), "the island still owns the retry reservation");
		} finally {
			if (previous == null) System.clearProperty(property);
			else System.setProperty(property, previous);
		}
		assertFalse(Files.exists(file), "the owner cleaned up without another open");
		assertEquals(0, fixture.reservations.reserved());
	}
}
