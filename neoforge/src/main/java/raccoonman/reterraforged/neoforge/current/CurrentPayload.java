package raccoonman.reterraforged.neoforge.current;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

/**
 * The current of one chunk, sent to a player right after the chunk itself. Never sent for a chunk without a current.
 *
 * @param options what the server does with currents, the bits of {@link NeoForgeCurrents}
 */
public record CurrentPayload(ResourceLocation dimension, int chunkX, int chunkZ, ChunkCurrent current, int options) implements CustomPacketPayload {
	static final String PROTOCOL_VERSION = "2";
	public static final Type<CurrentPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("reterraforged", "chunk_current_v2"));
	public static final StreamCodec<RegistryFriendlyByteBuf, CurrentPayload> CODEC = StreamCodec.of(CurrentPayload::write, CurrentPayload::read);

	private static CurrentPayload read(RegistryFriendlyByteBuf buffer) {
		ResourceLocation dimension = buffer.readResourceLocation();
		int chunkX = buffer.readInt(), chunkZ = buffer.readInt(), options = buffer.readUnsignedByte();
		if ((options & ~NeoForgeCurrents.ALL) != 0 || buffer.readableBytes() != ChunkCurrent.BYTES) {
			throw new DecoderException("Invalid chunk current payload");
		}
		byte[] encoded = new byte[ChunkCurrent.BYTES];
		buffer.readBytes(encoded);
		ChunkCurrent current = ChunkCurrent.decode(encoded);
		if (current.isEmpty()) {
			throw new DecoderException("Invalid chunk current");
		}
		return new CurrentPayload(dimension, chunkX, chunkZ, current, options);
	}

	private static void write(RegistryFriendlyByteBuf buffer, CurrentPayload payload) {
		buffer.writeResourceLocation(payload.dimension);
		buffer.writeInt(payload.chunkX);
		buffer.writeInt(payload.chunkZ);
		buffer.writeByte(payload.options);
		buffer.writeBytes(payload.current.encode());
	}

	@Override
	public Type<CurrentPayload> type() {
		return TYPE;
	}
}
