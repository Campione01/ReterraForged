package raccoonman.reterraforged.network.hydrology;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.BacklogKind;
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.FrameTimingV2;

class FrameTimingCodecTest {
	private static final int FRAME_BYTES = 34;
	private static final int P95_OFFSET = 8;
	private static final int P99_OFFSET = 12;
	private static final int SAMPLE_COUNT_OFFSET = 16;
	private static final int SAMPLE_AGE_OFFSET = 20;
	private static final int TARGET_OFFSET = 24;
	private static final int BACKLOG_KIND_OFFSET = 28;
	private static final int BACKLOG_VALUE_OFFSET = 29;
	private static final int PAUSED_OFFSET = 33;
	private static final FrameTimingV2 TIMING = new FrameTimingV2(7, 12_000, 13_000, 35, 250, 25_000, BacklogKind.FLAG, 1, true);

	@Test
	void preservesTheVersionAndFixedWireLayout() {
		assertEquals("2", HydrologyTelemetryPayloads.PROTOCOL_VERSION);
		assertEquals("reterraforged:hydrology/frame_timing_v2", FrameTimingV2.TYPE.id().toString());
		assertEquals(FrameTimingV2.TYPE, TIMING.type());

		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			FrameTimingV2.CODEC.encode(buf, TIMING);
			assertEquals(FRAME_BYTES, buf.readableBytes());
			assertEquals(7L, buf.getLong(0));
			assertEquals(12_000, buf.getInt(P95_OFFSET));
			assertEquals(13_000, buf.getInt(P99_OFFSET));
			assertEquals(35, buf.getInt(SAMPLE_COUNT_OFFSET));
			assertEquals(250, buf.getInt(SAMPLE_AGE_OFFSET));
			assertEquals(25_000, buf.getInt(TARGET_OFFSET));
			assertEquals(1, (int) buf.getUnsignedByte(BACKLOG_KIND_OFFSET));
			assertEquals(1, buf.getInt(BACKLOG_VALUE_OFFSET));
			assertEquals(1, (int) buf.getUnsignedByte(PAUSED_OFFSET));
			assertEquals(TIMING, FrameTimingV2.CODEC.decode(buf));
			assertFalse(buf.isReadable());
		} finally {
			buf.release();
		}
	}

	@Test
	void roundTripsTheSampleAndBacklogBoundaries() {
		assertRoundTrip(new FrameTimingV2(1, 0, 0, 0, 0, 16_700, BacklogKind.NONE, 0, false), 0);
		assertRoundTrip(new FrameTimingV2(2, 1, 1, 1, 1, 25_000, BacklogKind.FLAG, 0, false), 1);
		assertRoundTrip(new FrameTimingV2(Long.MAX_VALUE, 60_000_000, 60_000_000, 4_096, 60_000, 33_300,
			BacklogKind.COUNT, Integer.MAX_VALUE, true), 2);
	}

	@Test
	void roundsAndClampsTargets() {
		assertEquals(16_700, FrameTimingV2.defaultFrameTargetMicros(0));
		assertEquals(16_700, FrameTimingV2.defaultFrameTargetMicros(-1));
		assertEquals(16_700, FrameTimingV2.defaultFrameTargetMicros(120));
		assertEquals(25_000, FrameTimingV2.defaultFrameTargetMicros(60));
		assertEquals(25_424, FrameTimingV2.defaultFrameTargetMicros(59));
		assertEquals(33_300, FrameTimingV2.defaultFrameTargetMicros(30));
		assertEquals(16_700, new FrameTimingV2(1, 0, 0, 0, 0, 1, BacklogKind.NONE, 0, false).targetMicros());
		assertEquals(33_300, new FrameTimingV2(1, 0, 0, 0, 0, Integer.MAX_VALUE, BacklogKind.NONE, 0, false).targetMicros());
	}

	@Test
	void rejectsShortAndLongPayloads() {
		for (int length = 0; length < FRAME_BYTES; length++) {
			int truncatedLength = length;
			assertRejected(buf -> buf.writerIndex(truncatedLength));
		}
		assertRejected(buf -> buf.writeByte(0));
	}

	@Test
	void rejectsMalformedFields() {
		assertRejected(buf -> buf.setLong(0, 0));
		assertRejected(buf -> buf.setInt(P95_OFFSET, 0));
		assertRejected(buf -> buf.setInt(P99_OFFSET, TIMING.p95Micros() - 1));
		assertRejected(buf -> buf.setInt(P99_OFFSET, 60_000_001));
		assertRejected(buf -> buf.setInt(SAMPLE_COUNT_OFFSET, -1));
		assertRejected(buf -> buf.setInt(SAMPLE_COUNT_OFFSET, 0));
		assertRejected(buf -> buf.setInt(SAMPLE_COUNT_OFFSET, 4_097));
		assertRejected(buf -> buf.setInt(SAMPLE_AGE_OFFSET, -1));
		assertRejected(buf -> buf.setInt(SAMPLE_AGE_OFFSET, 60_001));
		assertRejected(buf -> buf.setInt(TARGET_OFFSET, 0));
		assertRejected(buf -> buf.setByte(BACKLOG_KIND_OFFSET, 3));
		assertRejected(buf -> buf.setByte(BACKLOG_KIND_OFFSET, 0));
		assertRejected(buf -> buf.setInt(BACKLOG_VALUE_OFFSET, -1));
		assertRejected(buf -> buf.setInt(BACKLOG_VALUE_OFFSET, 2));
		assertRejected(buf -> buf.setByte(PAUSED_OFFSET, 2));
	}

	private static void assertRoundTrip(FrameTimingV2 timing, int backlogTag) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			FrameTimingV2.CODEC.encode(buf, timing);
			assertEquals(backlogTag, (int) buf.getUnsignedByte(BACKLOG_KIND_OFFSET));
			assertEquals(timing, FrameTimingV2.CODEC.decode(buf));
			assertFalse(buf.isReadable());
		} finally {
			buf.release();
		}
	}

	private static void assertRejected(Consumer<RegistryFriendlyByteBuf> mutate) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			FrameTimingV2.CODEC.encode(buf, TIMING);
			mutate.accept(buf);
			assertThrows(DecoderException.class, () -> FrameTimingV2.CODEC.decode(buf));
		} finally {
			buf.release();
		}
	}
}
