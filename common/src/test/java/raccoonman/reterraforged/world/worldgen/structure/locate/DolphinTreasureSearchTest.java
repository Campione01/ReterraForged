package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import org.junit.jupiter.api.Test;

class DolphinTreasureSearchTest {
	@Test
	void waitingDoesNotConsumeAndTheSameFeedingClaimsOnce() {
		var origin = new BlockPos(12, 62, -5);
		var search = new DolphinTreasureSearch(new UUID(10, 20), ResourceLocation.withDefaultNamespace("overworld"), origin);
		var service = new TestService();
		assertFalse(search.ready(service));
		assertFalse(search.ready(service));
		assertEquals(1, service.requests);
		assertEquals(new StructureLocateService.Query(StructureTags.DOLPHIN_LOCATED, origin, 50, false), service.query);
		assertEquals(0, service.claims);
		var found = new BlockPos(38, 50, 71);
		service.answer = new StructureLocateService.Claim(StructureLocateService.Status.FOUND,
			new StructureLocateService.Target(BuiltinStructures.OCEAN_RUIN_COLD, new ChunkPos(found), found));
		assertTrue(search.ready(service));
		assertTrue(search.consume());
		assertTrue(search.ready(service));
		assertTrue(search.consume());
		assertEquals(1, service.claims);
		assertEquals(found, search.target());
	}

	@Test
	void reloadKeepsTheFeedingOriginAndNeverClaimsAnAlreadyConsumedTarget() {
		var origin = new BlockPos(-401, 61, 1273);
		var dimension = ResourceLocation.withDefaultNamespace("overworld");
		var search = new DolphinTreasureSearch(new UUID(10, 20), dimension, origin);
		var before = new TestService();
		assertFalse(search.ready(before));

		var reloaded = DolphinTreasureSearch.load(search.save());
		var after = new TestService();
		assertFalse(reloaded.ready(after));
		assertEquals(origin, after.query.origin());
		var position = origin.offset(64, -12, 27);
		after.answer = new StructureLocateService.Claim(StructureLocateService.Status.FOUND,
			new StructureLocateService.Target(BuiltinStructures.OCEAN_RUIN_COLD, new ChunkPos(position), position));
		assertTrue(reloaded.consume());

		var finished = DolphinTreasureSearch.load(reloaded.save());
		var unexpected = new TestService();
		assertTrue(finished.ready(unexpected));
		assertTrue(finished.consume());
		assertEquals(0, unexpected.requests);
		assertEquals(0, unexpected.claims);
		assertEquals(position, finished.target());
	}
	private static final class TestService implements StructureLocateService {
		final Request handle = new Request() { };
		Claim answer = new Claim(Status.PENDING, null);
		Query query;
		int requests;
		int claims;

		@Override public void warm(Query query, int desired) { }
		@Override public void drainCompleted() { }
		@Override public void cancel(Request request) { }

		@Override
		public Request request(Query query, Runnable notification) {
			this.query = query;
			this.requests++;
			return this.handle;
		}

		@Override
		public Claim peek(Request request) {
			assertSame(this.handle, request);
			return this.answer;
		}

		@Override
		public Claim claim(Request request, Predicate<Target> accept) {
			assertSame(this.handle, request);
			this.claims++;
			return this.answer;
		}
	}
}
