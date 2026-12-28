package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import org.junit.jupiter.api.Test;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Boundary;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.edge.EdgePackets.Proposal;

class EdgePacketsTest {
	private static final ResourceLocation WORLD = ResourceLocation.withDefaultNamespace("overworld");
	private static final ChunkPos CHUNK = new ChunkPos(-1, 3);
	private static final Boundary OFFER = new Boundary(WORLD, 37, 501, CHUNK, Kind.AHEAD);

	@Test void onlyTheCurrentOfferForThisWorldAndRootCanBeConfirmed() {
		var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			Boundary.CODEC.encode(buf, OFFER);
			Proposal.CODEC.encode(buf, new Proposal(37, 501));
			var offer = Boundary.CODEC.decode(buf);
			assertEquals(OFFER, offer);
			var reply = Proposal.CODEC.decode(buf);
			assertTrue(offer.accepts(reply));
			assertEquals(0, buf.readableBytes());
			assertFalse(offer.accepts(new Proposal(37, 500)));
			assertFalse(offer.accepts(new Proposal(38, 501)));
			assertFalse(offer.matches(ResourceLocation.withDefaultNamespace("the_nether"), 37));
			assertFalse(new Boundary(WORLD, 37, 501, CHUNK, Kind.CLEAR).accepts(reply));
		} finally {
			buf.release();
		}
	}

	@Test void predictionStopsBeforeCrossingAndDoesNotOscillateWhenAccelerationRestarts() {
		var box = new AABB(0.1, 4, 49, 0.7, 6, 49.6);
		var forward = new Vec3(-0.5, -1, 0);
		assertTrue(ClientEdge.crosses(OFFER, WORLD, 37, box, forward));
		assertFalse(ClientEdge.crosses(OFFER, WORLD, 38, box, forward));
		assertFalse(ClientEdge.crosses(new Boundary(WORLD, 37, 502, CHUNK, Kind.CLEAR), WORLD, 37, box, forward));
		var from = new AABB(7, 4, 55, 8, 6, 56);
		assertTrue(EdgeSweep.pushing(from, CHUNK, -0.01, 0));
		assertTrue(EdgeSweep.pushing(from, CHUNK, 0, 0));
		assertFalse(EdgeSweep.pushing(from, CHUNK, 0, 1));
		assertFalse(EdgeSweep.pushing(from, CHUNK, 1, 0));
		assertFalse(EdgeSweep.pushing(from, new ChunkPos(-1, 4), 0, 1));
	}

	@Test void aShorterEastboundPacketStillPressesIntoBothRowsOfTheRim() {
		var box = new AABB(10.45, 4, 0.2, 11.05, 6, 0.8);
		var diagonal = new ChunkPos(1, -1);
		var hits = new HashSet<ChunkPos>();
		EdgeSweep.collect(box, 3.9, 0, diagonal::equals, hits);
		assertTrue(hits.isEmpty());
		EdgeSweep.collect(box, 4, 0, diagonal::equals, hits);
		assertTrue(hits.contains(diagonal));
		assertTrue(EdgeSweep.pushing(box, diagonal, 3.9, 0));
		assertFalse(EdgeSweep.pushing(box, diagonal, -0.01, 0));
		assertFalse(EdgeSweep.pushing(box, diagonal, 0, -0.01));
	}
}
