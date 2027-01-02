package raccoonman.reterraforged.neoforge.current;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;
import raccoonman.reterraforged.world.worldgen.hydrology.current.CurrentOptions;

/**
 * The current of one chunk, sent to a player right after the chunk itself. Never sent for a chunk without a current.
 *
 * @param options what the server does with currents, the bits of {@link CurrentOptions}
 */
public record CurrentPayload(ResourceLocation dimension, int chunkX, int chunkZ, ChunkCurrent current, int options) implements CustomPacketPayload {
	static final String PROTOCOL_VERSION = "2";
	public static final Type<CurrentPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("reterraforged", "chunk_current_v2"));
	public static final StreamCodec<RegistryFriendlyByteBuf, CurrentPayload> CODEC = codec(CurrentOptions.LEGACY);
	static final Type<CurrentPayload> EXTENDED = new Type<>(ResourceLocation.fromNamespaceAndPath("reterraforged", "chunk_current_v3"));
	static final StreamCodec<RegistryFriendlyByteBuf, CurrentPayload> EXTENDED_CODEC = codec(CurrentOptions.ALL);

	private static StreamCodec<RegistryFriendlyByteBuf, CurrentPayload> codec(int allowed) {
		return StreamCodec.of(CurrentPayload::write, buffer -> read(buffer, allowed));
	}

	private static CurrentPayload read(RegistryFriendlyByteBuf buffer, int allowed) {
		ResourceLocation dimension = buffer.readResourceLocation();
		int chunkX = buffer.readInt(), chunkZ = buffer.readInt(), options = buffer.readUnsignedByte();
		if ((options & ~allowed) != 0 || buffer.readableBytes() != ChunkCurrent.BYTES) {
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
		return (this.options & ~CurrentOptions.LEGACY) == 0 ? TYPE : EXTENDED;
	}
}
