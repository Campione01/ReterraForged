package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyParallelism;
import raccoonman.reterraforged.world.worldgen.hydrology.scheduler.HydrologyScheduler;

import static org.junit.jupiter.api.Assertions.*;

/** A write in two steps against the write in one step: the same file, the same failures and nothing visible in between. */
class EarlyWriteTest {
	private static final ArtifactKey KEY = new ArtifactKey(ArtifactKind.DOMAIN, 1, ArtifactFingerprint.hashUtf8("early write"));
	@TempDir Path temp;

	private static class Bytes implements ArtifactSerializer<byte[]> {
		@Override public byte[] serialize(byte[] value) throws IOException {
			return value;
		}

		@Override public byte[] deserialize(byte[] payload) throws IOException {
			return payload;
		}
	}

	private HydrologyArtifactStore store(String name) throws IOException {
		return HydrologyArtifactStore.at(this.temp.resolve(name), ArtifactLimits.TEST, HydrologyArtifactCodecs.production(),
			CompressionCodec.DEFLATE, HydrologyArtifactStore.Mode.PREVIEW);
	}

	private static List<String> files(HydrologyArtifactStore store) throws IOException {
		try (var listed = Files.list(store.directory())) {
			return listed.map(path -> path.getFileName().toString()).sorted().toList();
		}
	}

	private static byte[] payload(int seed) {
		byte[] payload = new byte[300_000];
		new Random(seed).nextBytes(payload);
		Arrays.fill(payload, 100_000, 200_000, (byte) 7);
		return payload;
	}

	@Test
	void theFileIsTheSameAndAppearsOnlyWhenTheWriteIsFinished() throws Exception {
		var plain = this.store("plain");
		plain.write(KEY, payload(1), new Bytes(), CompressionCodec.DEFLATE);
		byte[] expected = Files.readAllBytes(plain.directory().resolve(KEY.fileName()));
		try (var scheduler = HydrologyScheduler.production(2)) {
			var encoded = new CountDownLatch(1);
			// One worker that is done before the owner asks, and none at all.
			HydrologyParallelism eager = new HydrologyParallelism() {
				@Override public int workers() { return 2; }
				@Override public void forEach(int from, int to, BooleanSupplier cancelled, RangeTask task) { scheduler.forEach(from, to, cancelled, task); }
				@Override public boolean tryStart(Runnable leaf) {
					return scheduler.tryStart(() -> {
						leaf.run();
						encoded.countDown();
					});
				}
			};
			for (var workers : List.of(eager, HydrologyParallelism.direct())) {
				var store = this.store(workers == eager ? "eager" : "alone");
				try (var write = store.writeEarly(workers, KEY, payload(1), new Bytes(), CompressionCodec.DEFLATE)) {
					if (workers == eager) encoded.await();
					assertFalse(files(store).contains(KEY.fileName()));
					assertEquals(workers == eager ? 1 : 0, files(store).size());
					write.finish();
					assertEquals(List.of(KEY.fileName()), files(store));
					assertThrows(IllegalStateException.class, write::finish);
				}
				assertArrayEquals(expected, Files.readAllBytes(store.directory().resolve(KEY.fileName())));
			}
		}
	}

	@Test
	void anEncodingThatGivesWayIsDoneByTheOwner() throws Exception {
		var plain = this.store("whole");
		plain.write(KEY, payload(1), new Bytes(), CompressionCodec.DEFLATE);
		try (var scheduler = HydrologyScheduler.production(2)) {
			var left = new CountDownLatch(1);
			var polls = new AtomicInteger();
			HydrologyParallelism leaving = new HydrologyParallelism() {
				@Override public int workers() { return 2; }
				@Override public void forEach(int from, int to, BooleanSupplier cancelled, RangeTask task) { scheduler.forEach(from, to, cancelled, task); }
				@Override public boolean mayGoOn() { return polls.incrementAndGet() < 3; }
				@Override public boolean tryStart(Runnable leaf) {
					return scheduler.tryStart(() -> {
						leaf.run();
						left.countDown();
					});
				}
			};
			var writers = Collections.synchronizedList(new ArrayList<Thread>());
			var recording = new Bytes() {
				@Override public byte[] serialize(byte[] value) {
					writers.add(Thread.currentThread());
					return value;
				}
			};
			var store = this.store("left");
			Path file = store.directory().resolve(KEY.fileName());
			try (var write = store.writeEarly(leaving, KEY, payload(1), recording, CompressionCodec.DEFLATE)) {
				left.await();
				write.settle();
				assertEquals(3, polls.get(), "the worker stopped at the first refusal");
				assertEquals(1, writers.size());
				assertNotSame(Thread.currentThread(), writers.getFirst());
				assertFalse(Files.exists(file));
				write.finish();
				assertEquals(3, polls.get(), "the owner is never asked to leave");
				assertSame(Thread.currentThread(), writers.get(1));
			}
			assertArrayEquals(Files.readAllBytes(plain.directory().resolve(KEY.fileName())), Files.readAllBytes(file));
			assertEquals(List.of(KEY.fileName()), files(store));

			// Settled before any worker began it, and then not finished.
			var untouched = this.store("settled");
			try (var write = untouched.writeEarly(HydrologyParallelism.direct(), KEY, payload(1), recording, CompressionCodec.DEFLATE)) {
				write.settle();
				assertEquals(List.of(), files(untouched));
			}
			assertEquals(List.of(), files(untouched));
		}
	}

	@Test
	void anUnfinishedOrFailedWriteLeavesTheStoreAsItWas() throws Exception {
		try (var scheduler = HydrologyScheduler.production(2)) {
			for (HydrologyParallelism workers : List.of(scheduler, HydrologyParallelism.direct())) {
				var store = this.store("failed-" + workers.workers());
				store.write(KEY, payload(1), new Bytes(), CompressionCodec.DEFLATE);
				byte[] before = Files.readAllBytes(store.directory().resolve(KEY.fileName()));

				store.writeEarly(workers, KEY, payload(2), new Bytes(), CompressionCodec.DEFLATE).close();
				assertUnchanged(store, before);

				var refused = new IOException("the value cannot be written");
				try (var write = store.writeEarly(workers, KEY, payload(2), new Bytes() {
					@Override public byte[] serialize(byte[] value) throws IOException {
						throw refused;
					}
				}, CompressionCodec.DEFLATE)) {
					assertSame(refused, assertThrows(IOException.class, write::finish));
				}
				assertUnchanged(store, before);

				var lossy = new Bytes() {
					@Override public byte[] deserialize(byte[] payload) {
						return Arrays.copyOf(payload, payload.length - 1);
					}
				};
				String single = assertThrows(IOException.class, () -> store.write(KEY, payload(2), lossy, CompressionCodec.DEFLATE)).getMessage();
				try (var write = store.writeEarly(workers, KEY, payload(2), lossy, CompressionCodec.DEFLATE)) {
					assertEquals(single, assertThrows(IOException.class, write::finish).getMessage());
				}
				assertUnchanged(store, before);
			}
		}
	}

	private static void assertUnchanged(HydrologyArtifactStore store, byte[] before) throws IOException {
		assertEquals(List.of(KEY.fileName()), files(store));
		assertArrayEquals(before, Files.readAllBytes(store.directory().resolve(KEY.fileName())));
	}
}
