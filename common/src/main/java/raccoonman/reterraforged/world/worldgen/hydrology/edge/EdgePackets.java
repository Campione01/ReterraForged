package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import java.util.function.BiConsumer;
import java.util.function.Predicate;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

/** Optional play channels. A proposal can echo an offer, never supply a destination or a ticket. */
public final class EdgePackets {
	public enum Kind { AHEAD, HOLD, CLEAR }

	public record Boundary(ResourceLocation dimension, int root, long sequence, ChunkPos chunk, Kind kind) implements CustomPacketPayload {
		public static final Type<Boundary> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("reterraforged", "river_edge"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Boundary> CODEC = StreamCodec.of((buf, edge) -> {
			buf.writeResourceLocation(edge.dimension);
			buf.writeVarInt(edge.root);
			buf.writeVarLong(edge.sequence);
			buf.writeLong(edge.chunk.toLong());
			buf.writeEnum(edge.kind);
		}, buf -> new Boundary(buf.readResourceLocation(), buf.readVarInt(), buf.readVarLong(), new ChunkPos(buf.readLong()), buf.readEnum(Kind.class)));

		@Override public Type<Boundary> type() { return TYPE; }

		public boolean matches(ResourceLocation world, int entity) {
			return root == entity && dimension.equals(world);
		}

		boolean accepts(Proposal reply) {
			return kind == Kind.AHEAD && sequence == reply.sequence && root == reply.root;
		}
	}

	public record Proposal(int root, long sequence) implements CustomPacketPayload {
		public static final Type<Proposal> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("reterraforged", "river_step"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Proposal> CODEC = StreamCodec.of((buf, step) -> {
			buf.writeVarInt(step.root);
			buf.writeVarLong(step.sequence);
		}, buf -> new Proposal(buf.readVarInt(), buf.readVarLong()));

		@Override public Type<Proposal> type() { return TYPE; }
	}

	private static volatile Predicate<ServerPlayer> supports = player -> false;
	private static volatile BiConsumer<ServerPlayer, Boundary> send = (player, edge) -> {};

	private EdgePackets() {}

	public static void bind(Predicate<ServerPlayer> available, BiConsumer<ServerPlayer, Boundary> sender) {
		send = sender;
		supports = available;
	}

	static boolean supported(ServerPlayer player) { return supports.test(player); }

	static void send(ServerPlayer player, Boundary boundary) { send.accept(player, boundary); }
}
