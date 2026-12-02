package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.BundleCheckProgress;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader.BundleSource;

/**
 * The Create check's bar follows the payload bytes verified, not the bytes read: outline pages are read again for the pages of
 * later outlines, which read 355 MB for a 34 MB bundle and held the bar at 100 % for most of a 38 s check.
 */
class BundleProgressSourceTest {
	private static final Map<String, byte[]> FILES = Map.of("a.rtfh", new byte[100], "b.rtfh", new byte[50]);

	@Test
	void aFileReadAgainCountsOnceTowardTheVerifiedBytes() throws IOException {
		var progress = new Progress();
		var source = source(progress);
		drain(source.open("a.rtfh"));
		assertEquals(100, progress.verified);
		drain(source.open("a.rtfh"));
		assertEquals(100, progress.verified, "reading a again verifies nothing new");
		try (InputStream b = source.open("b.rtfh")) {
			assertEquals(25, b.read(new byte[25], 0, 25));
		}
		assertEquals(125, progress.verified);
		drain(source.open("b.rtfh"));
		assertEquals(150, progress.verified, "the rest of b counts once a stream gets past where the last one stopped");
		assertEquals(100 + 100 + 25 + 50, progress.read, "every byte read is still counted for the log");
	}

	@Test
	void skipMarkAndResetFollowTheStreamPosition() throws IOException {
		var progress = new Progress();
		var source = source(progress);
		try (InputStream a = source.open("a.rtfh")) {
			assertEquals(40, a.skip(40));
			assertEquals(40, progress.verified, "skipped bytes are verified by the reader that skips them");
			a.mark(100);
			a.read(new byte[30], 0, 30);
			assertEquals(70, progress.verified);
			a.reset();
			a.read(new byte[30], 0, 30);
			assertEquals(70, progress.verified, "after a reset the same bytes do not count again");
			assertEquals(0, a.read());
			assertEquals(71, progress.verified, "single-byte reads count");
			drain(a);
		}
		assertEquals(100, progress.verified);
		assertEquals(40 + 30 + 30 + 1 + 29, progress.read);
	}

	@Test
	void aCancelledCheckStopsOpeningAndReading() throws IOException {
		var progress = new Progress();
		var source = source(progress);
		InputStream a = source.open("a.rtfh");
		progress.cancelled = true;
		assertThrows(CancellationException.class, () -> a.read(new byte[10], 0, 10));
		assertThrows(CancellationException.class, () -> source.open("b.rtfh"));
		assertEquals(0, progress.verified);
	}

	private static void drain(InputStream input) throws IOException {
		try (input) {
			byte[] buffer = new byte[16];
			while (input.read(buffer, 0, buffer.length) >= 0) {
				// read to the end
			}
		}
	}

	private static final class Progress implements BundleCheckProgress {
		long verified;
		long read;
		boolean cancelled;

		@Override
		public void bytes(long verified) {
			this.verified = verified;
		}

		@Override
		public void bytesRead(long read) {
			this.read = read;
		}

		@Override
		public boolean cancelled() {
			return this.cancelled;
		}
	}

	private static WorldFluvialRepositoryLoader.ProgressSource source(Progress progress) {
		BundleSource files = name -> new ByteArrayInputStream(FILES.get(name));
		return new WorldFluvialRepositoryLoader.ProgressSource(files, progress);
	}
}
