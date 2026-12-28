package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashSet;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.BlockCollisions;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import sun.misc.Unsafe;

class CollisionReachTest {
	private static final ChunkPos MISSING = new ChunkPos(1, 0);

	@BeforeAll static void bootstrap() { TestContexts.bootstrapMinecraft(); }

	private static final class Columns extends ServerLevel {
		Set<ChunkPos> asked;
		Columns() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }
		@Override public BlockGetter getChunkForCollisions(int x, int z) {
			asked.add(new ChunkPos(x, z));
			return null;
		}
		@Override public boolean noCollision(Entity entity, AABB box) {
			return !new BlockCollisions<>(this, null, box, false, (pos, shape) -> shape).hasNext();
		}
	}

	private static final class Flyer extends ServerPlayer {
		Flyer() { super(null, null, null, null); }
		@Override public boolean isFallFlying() { return false; }
		@Override public boolean isSleeping() { return false; }
		@Override public boolean isSwimming() { return false; }
		@Override public boolean isAutoSpinAttack() { return false; }
		@Override public boolean isShiftKeyDown() { return false; }
		@Override public boolean isSpectator() { return false; }
		@Override public void setPose(Pose pose) {}
		void pose() { updatePlayerPose(); }
	}

	private static boolean held(double from, double to) {
		var hits = new HashSet<ChunkPos>();
		var body = new AABB(from - 0.3, 250, 0.2, from + 0.3, 251.8, 0.8);
		EdgeSweep.collect(body, to - from, 0, MISSING::equals, hits);
		return hits.contains(MISSING);
	}

	@Test void halfABlockFromTheBorderIsAlreadyInsideTheSearch() { assertTrue(held(14, 15.5)); }

	@Test void twoBlocksFromTheBorderIsFree() { assertFalse(held(13, 14)); }

	@Test void theHeldPlayersPoseCannotReadTheMissingChunk() throws Exception {
		var field = Unsafe.class.getDeclaredField("theUnsafe");
		field.setAccessible(true);
		var allocator = (Unsafe) field.get(null);
		var level = (Columns) allocator.allocateInstance(Columns.class);
		level.asked = new HashSet<>();
		var player = (Flyer) allocator.allocateInstance(Flyer.class);
		var world = Entity.class.getDeclaredField("level");
		world.setAccessible(true);
		world.set(player, level);
		var position = Entity.class.getDeclaredField("position");
		position.setAccessible(true);
		position.set(player, new Vec3(held(14, 15.5) ? 14 : 15.5, 250, 0.5));
		player.pose();
		assertEquals(Set.of(new ChunkPos(0, -1), new ChunkPos(0, 0)), level.asked);
		position.set(player, new Vec3(15.5, 250, 0.5));
		player.pose();
		assertTrue(level.asked.contains(MISSING));
	}

	@Test void theTwoEdgesRoundLikeBlockCollisions() {
		assertEquals(-1, EdgeSweep.first(1));
		assertEquals(0, EdgeSweep.first(1.0000002));
		assertEquals(1, EdgeSweep.last(15));
		assertEquals(0, EdgeSweep.last(14.9999998));
		assertEquals(-2, EdgeSweep.first(-15));
		assertEquals(0, EdgeSweep.last(-1));
	}

	@Test void frostWalkerProbesTheEastNeighbourWhileWalkingSouth() {
		var hits = new HashSet<ChunkPos>();
		EdgeSweep.frost(13.5, 8.5, 0, 1, 4, c -> true, hits);
		assertEquals(Set.of(new ChunkPos(0, 0), MISSING), hits);
	}

	@Test void frostWalkerUsesTheBlockCentresOfTheDestinationDisk() {
		var hits = new HashSet<ChunkPos>();
		EdgeSweep.frost(11, 8.5, 1.5, 0, 4, MISSING::equals, hits);
		assertTrue(hits.isEmpty());
		EdgeSweep.frost(11, 8.5, 1.6, 0, 4, MISSING::equals, hits);
		assertTrue(hits.contains(MISSING));
	}
}
