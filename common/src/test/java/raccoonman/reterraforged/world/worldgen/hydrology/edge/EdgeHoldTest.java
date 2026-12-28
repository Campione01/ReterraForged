package raccoonman.reterraforged.world.worldgen.hydrology.edge;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;

class EdgeHoldTest {
	@ParameterizedTest
	@CsvSource({"walk,0.6,0.2", "flight,0.6,3.9", "elytra,0.6,28", "fall,0.6,0.8", "spectator,0.6,16"})
	void onlyANewlyEnteredProvedChunkCanHold(String mode, double width, double speed) {
		var body = new AABB(15.9 - width, 90, 2, 15.9, 90.6, 2 + width);
		var hits = new HashSet<ChunkPos>();
		var next = new ChunkPos(1, 0);
		EdgeSweep.collect(body, speed, 0, chunk -> false, hits);
		assertTrue(hits.isEmpty(), mode);
		EdgeSweep.collect(body, 0, 2, next::equals, hits);
		EdgeSweep.collect(body, -speed, 0, next::equals, hits);
		assertTrue(hits.isEmpty(), mode);
		EdgeSweep.collect(body, speed, 0, next::equals, hits);
		assertEquals(Set.of(next), hits, mode);
	}

	@Test void aDiagonalStepChecksTheCollisionRectangleIncludingItsNegativeCorners() {
		var body = new AABB(1, 0, 1, 2, 2, 2);
		var hits = new HashSet<ChunkPos>();
		EdgeSweep.collect(body, -34, -34, pos -> true, hits);
		assertTrue(hits.contains(new ChunkPos(-1, -1)));
		assertTrue(hits.contains(new ChunkPos(-3, -3)));
		assertTrue(hits.contains(new ChunkPos(0, -2)));
		assertTrue(hits.contains(new ChunkPos(-2, 0)));
		assertFalse(hits.contains(new ChunkPos(-4, 0)));
		assertFalse(hits.contains(new ChunkPos(0, -4)));
	}

	@Test void oneCorrectionUntilAllTicketsLeaveEvenWhenTheBlockingFlightChanges() {
		var tickets = new HashSet<ChunkPos>();
		var first = new ChunkPos(-1, 4);
		var second = new ChunkPos(0, 4);
		try (var hold = new EdgeHold(p -> assertTrue(tickets.add(p)), p -> assertTrue(tickets.remove(p)), tickets::contains)) {
			hold.replace(Set.of(first));
			assertTrue(hold.correct());
			hold.replace(Set.of(first, second));
			assertEquals(2, tickets.size());
			assertTrue(hold.retain(second::equals));
			assertFalse(hold.correct());
			assertEquals(Set.of(second), tickets);
			assertFalse(hold.retain(p -> false));
			assertTrue(tickets.isEmpty());
			hold.replace(Set.of(first));
		}
		assertTrue(tickets.isEmpty());
	}

	@Test void aTicketKeepsOnlyItsProvenChunkUntilFull() {
		var pos = new ChunkPos(-1, 5);
		var next = new ChunkPos(-2, 5);
		var tickets = new HashSet<ChunkPos>();
		var pending = new HashSet<>(Set.of(pos, next));
		try (var hold = new EdgeHold(tickets::add, tickets::remove, pending::contains)) {
			assertFalse(hold.needs(pos, p -> false));
			assertTrue(hold.needs(pos, pos::equals));
			hold.replace(Set.of(pos));
			assertTrue(hold.correct());
			assertTrue(hold.poll(true, p -> false, p -> fail()), "the river finished, ordinary generation continues");
			assertTrue(hold.needs(pos, p -> false), "another step asks for the same chunk");
			assertFalse(hold.needs(next, p -> false), "no proof for the next chunk");
			assertFalse(hold.correct());
			assertEquals(Set.of(pos), tickets);
			pending.remove(pos);
			assertFalse(hold.poll(true, p -> true, p -> fail()), "FULL wins even over a stale river mark");
			assertTrue(tickets.isEmpty());
		}
	}

	@Test void unticketedSpectatorNeedsTheLiveProofThroughout() {
		var pos = new ChunkPos(1, -1);
		try (var hold = new EdgeHold(p -> fail("ticket added"), p -> fail("ticket removed"), null)) {
			hold.replace(Set.of(pos));
			assertTrue(hold.poll(false, pos::equals, p -> fail()));
			assertFalse(hold.needs(pos, p -> false));
			assertFalse(hold.poll(false, p -> false, p -> fail()));
		}
	}

	@Test void completingTheAdvertisedChunkAnnouncesTheRemainingEdgeOnce() {
		var first = new ChunkPos(1, 0);
		var other = new ChunkPos(0, 1);
		var notices = new ArrayList<ChunkPos>();
		try (var hold = new EdgeHold(p -> {}, p -> {}, other::equals)) {
			hold.replace(new LinkedHashSet<>(List.of(first, other)));
			assertTrue(hold.poll(true, p -> false, notices::add));
			assertTrue(hold.poll(true, p -> false, notices::add));
			assertEquals(List.of(other), notices);
		}
	}

	@Test void changingTheRightToLoadEndsTheOldHold() {
		var tickets = new HashSet<ChunkPos>();
		var pos = new ChunkPos(1, 0);
		try (var creative = new EdgeHold(tickets::add, tickets::remove, p -> true)) {
			creative.replace(Set.of(pos));
			assertTrue(tickets.contains(pos));
			assertFalse(creative.poll(false, p -> true, p -> fail()));
		}
		assertTrue(tickets.isEmpty());
		try (var spectator = new EdgeHold(p -> fail(), p -> fail(), null)) {
			spectator.replace(Set.of(pos));
			assertFalse(spectator.poll(true, p -> true, p -> fail()));
		}
	}
}
