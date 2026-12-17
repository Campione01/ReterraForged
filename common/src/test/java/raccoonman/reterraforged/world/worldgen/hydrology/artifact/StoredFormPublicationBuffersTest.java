package raccoonman.reterraforged.world.worldgen.hydrology.artifact;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.ByteBuffer;
import java.util.List;

import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.AdaptiveFacts;

class StoredFormPublicationBuffersTest {
	@Test
	void adaptiveFactsReturnOneOwnedCanonicalBuffer() {
		int columns = 16_384;
		ByteBuffer reference = ByteBuffer.allocate(16 + 36 * columns);
		reference.putInt(1).putInt(columns).putInt(0).putInt(0);
		for (int x = 0; x < columns; x++) {
			reference.putInt(x).putInt(0).putDouble(1.0).putDouble(-0.0).putDouble(2.0).putInt(0);
		}
		var facts = AdaptiveFacts.decode(reference.array());
		byte[] previous = facts.encode();
		previous[0] ^= 1;
		ThreadMXBean threads = allocationCounter();
		long before = threads.getCurrentThreadAllocatedBytes();
		byte[] encoded = facts.encode();
		long allocated = threads.getCurrentThreadAllocatedBytes() - before;
		assertNotSame(previous, encoded);
		assertArrayEquals(reference.array(), encoded);
		assertSinglePayloadAllocation(encoded.length, allocated);
	}

	@Test
	void vectorsReturnOneOwnedCanonicalBuffer() throws IOException {
		var arrays = List.of(new VectorsArtifactSerializer.NamedArray("orders", new int[] {4, -1}),
			new VectorsArtifactSerializer.NamedArray("adaptiveFacts", new byte[1024 * 1024]));
		var vectors = new VectorsArtifactSerializer.Vectors("c".repeat(32), ArtifactFingerprint.hashUtf8("stored"), arrays);
		var serializer = new VectorsArtifactSerializer();
		var reference = new ByteArrayOutputStream();
		serializer.writeTo(vectors, reference);
		byte[] previous = serializer.serialize(vectors);
		previous[0] ^= 1;
		ThreadMXBean threads = allocationCounter();
		long before = threads.getCurrentThreadAllocatedBytes();
		byte[] encoded = serializer.serialize(vectors);
		long allocated = threads.getCurrentThreadAllocatedBytes() - before;
		assertNotSame(previous, encoded);
		assertArrayEquals(reference.toByteArray(), encoded);
		assertSinglePayloadAllocation(encoded.length, allocated);
	}

	private static ThreadMXBean allocationCounter() {
		var threads = ManagementFactory.getPlatformMXBean(ThreadMXBean.class);
		assumeTrue(threads != null && threads.isThreadAllocatedMemorySupported() && threads.isThreadAllocatedMemoryEnabled(),
			"requires per-thread allocation counts");
		return threads;
	}

	private static void assertSinglePayloadAllocation(int length, long allocated) {
		// Allow stream headers, iterators and counters, but never a second payload-sized array.
		assertTrue(allocated >= length && allocated < length + 64 * 1024L,
			() -> "allocated " + allocated + " bytes for a " + length + "-byte payload");
	}
}
