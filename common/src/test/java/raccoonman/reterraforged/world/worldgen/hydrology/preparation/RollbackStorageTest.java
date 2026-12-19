package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.artifact.ArtifactFingerprint;

class RollbackStorageTest {
	@Test
	void recoveryPropagatesTheOriginalChannelFailure(@TempDir Path dir) throws IOException {
		var scratch = ScratchTestAdapter.scratch(dir);
		var cause = new IOException("failed floor read");
		try (var log = RollbackStorage.open(scratch, 8, (channel, data, offset) -> { throw cause; })) {
			assertNotNull(log);
			var failure = assertThrows(UncheckedIOException.class, () -> log.read(0, ByteBuffer.allocate(8)));
			assertSame(cause, failure.getCause());
		}
	}

	@Test
	void coldPagesRespectBothCombinedDiskChecksAndReturnTheFile(@TempDir Path dir) throws IOException {
		long page = 13 * 16384 + 12;
		long disk = 4 * (TerrainScratch.ISLAND_BYTES + page);
		var free = new AtomicLong(disk);
		var scratch = new TerrainScratch(dir, ArtifactFingerprint.hashUtf8("floor"), ignored -> free.get());
		try (var height = scratch.open(TerrainScratch.ISLAND_BYTES, true)) {
			assertNotNull(height);
			free.decrementAndGet();
			assertNull(RollbackStorage.open(scratch, page));
			free.incrementAndGet();
			try (var log = RollbackStorage.open(scratch, page)) {
				assertNotNull(log);
				assertNull(RollbackStorage.open(scratch, 1));
				var data = ByteBuffer.allocate((int) page);
				data.putInt(0, 0x80000000).putInt(data.limit() - 4, 0x7fc00001);
				log.write(0, data);
				var copy = ByteBuffer.allocate((int) page);
				log.read(0, copy);
				assertArrayEquals(data.array(), copy.array());
			}
		}
		free.set(TerrainScratch.FREE_FLOOR + page - 1);
		assertNull(RollbackStorage.open(scratch, page));
		free.incrementAndGet();
		try (var log = RollbackStorage.open(scratch, page)) {
			assertNotNull(log);
		}
		try (var files = Files.newDirectoryStream(dir.resolve("cache/reterraforged/hydrology-scratch"), "*.frames")) {
			assertFalse(files.iterator().hasNext());
		}
	}
}
