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
import raccoonman.reterraforged.network.hydrology.HydrologyTelemetryPayloads.IdleSettingsV2;

class IdleSettingsCodecTest {
	private static final int BYTES = 29;
	private static final int ENABLED = 16;
	private static final int TARGET = 17;
	private static final int DUTY = 21;
	private static final int NEIGHBOURS = 25;
	private static final IdleSettingsV2 MINIMUM = new IdleSettingsV2(17, 21, true, 1, 0, 0);

	@Test
	void preservesTheOptionalV2WireLayoutAndBounds() {
		assertEquals("2", HydrologyTelemetryPayloads.PROTOCOL_VERSION);
		assertEquals("reterraforged:hydrology/idle_settings_v2", IdleSettingsV2.TYPE.id().toString());
		assertEquals(IdleSettingsV2.TYPE, MINIMUM.type());

		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			IdleSettingsV2.CODEC.encode(buf, MINIMUM);
			assertEquals(BYTES, buf.readableBytes());
			assertEquals(17L, buf.getLong(0));
			assertEquals(21L, buf.getLong(8));
			assertEquals(1, (int) buf.getUnsignedByte(ENABLED));
			assertEquals(1, buf.getInt(TARGET));
			assertEquals(0, buf.getInt(DUTY));
			assertEquals(0, buf.getInt(NEIGHBOURS));
			assertEquals(MINIMUM, IdleSettingsV2.CODEC.decode(buf));
			assertFalse(buf.isReadable());

			buf.clear();
			IdleSettingsV2 maximum = new IdleSettingsV2(Long.MAX_VALUE, Long.MAX_VALUE, false, 40, 100, 4);
			IdleSettingsV2.CODEC.encode(buf, maximum);
			assertEquals(BYTES, buf.readableBytes());
			assertEquals(maximum, IdleSettingsV2.CODEC.decode(buf));
			assertFalse(buf.isReadable());
		} finally {
			buf.release();
		}
	}

	@Test
	void rejectsOutOfBoundsValuesAndMalformedFlags() {
		assertRejected(buf -> buf.setLong(0, 0));
		assertRejected(buf -> buf.setLong(8, -1));
		assertRejected(buf -> buf.setByte(ENABLED, 2));
		assertRejected(buf -> buf.setInt(TARGET, 0));
		assertRejected(buf -> buf.setInt(TARGET, 41));
		assertRejected(buf -> buf.setInt(DUTY, -1));
		assertRejected(buf -> buf.setInt(DUTY, 101));
		assertRejected(buf -> buf.setInt(NEIGHBOURS, -1));
		assertRejected(buf -> buf.setInt(NEIGHBOURS, 5));
	}

	@Test
	void rejectsShortAndLongRequests() {
		assertRejected(buf -> buf.writerIndex(BYTES - 1));
		assertRejected(buf -> buf.writeByte(0));
	}

	private static void assertRejected(Consumer<RegistryFriendlyByteBuf> mutate) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			IdleSettingsV2.CODEC.encode(buf, MINIMUM);
			mutate.accept(buf);
			assertThrows(DecoderException.class, () -> IdleSettingsV2.CODEC.decode(buf));
		} finally {
			buf.release();
		}
	}
}
