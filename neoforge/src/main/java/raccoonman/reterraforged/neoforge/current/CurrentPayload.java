package raccoonman.reterraforged.neoforge.current;

import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import raccoonman.reterraforged.world.worldgen.hydrology.current.ChunkCurrent;

/** One bounded server-to-client message sent only for chunks the player actually watches. */
public record CurrentPayload(ResourceLocation dimension, int x, int z, ChunkCurrent current, boolean boats, boolean visuals, boolean navigableWaterfalls)
    implements CustomPacketPayload {
    public static final Type<CurrentPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("reterraforged", "chunk_current_v2"));
    public static final StreamCodec<RegistryFriendlyByteBuf, CurrentPayload> CODEC = StreamCodec.of(CurrentPayload::write, CurrentPayload::read);

    private static CurrentPayload read(RegistryFriendlyByteBuf buf) {
        ResourceLocation dimension = buf.readResourceLocation();
        int x = buf.readInt(), z = buf.readInt();
        int flags = buf.readUnsignedByte();
        if ((flags & ~7) != 0 || buf.readableBytes() != ChunkCurrent.BYTES) throw new DecoderException("Invalid chunk current payload");
        byte[] encoded = new byte[ChunkCurrent.BYTES];
        buf.readBytes(encoded);
        ChunkCurrent current = ChunkCurrent.decode(encoded);
        if (current.isEmpty()) throw new DecoderException("Invalid chunk current data");
        return new CurrentPayload(dimension, x, z, current, (flags & 1) != 0, (flags & 2) != 0, (flags & 4) != 0);
    }

    private static void write(RegistryFriendlyByteBuf buf, CurrentPayload payload) {
        buf.writeResourceLocation(payload.dimension);
        buf.writeInt(payload.x);
        buf.writeInt(payload.z);
        buf.writeByte((payload.boats ? 1 : 0) | (payload.visuals ? 2 : 0) | (payload.navigableWaterfalls ? 4 : 0));
        buf.writeBytes(payload.current.encode());
    }

    @Override public Type<CurrentPayload> type() { return TYPE; }
}
