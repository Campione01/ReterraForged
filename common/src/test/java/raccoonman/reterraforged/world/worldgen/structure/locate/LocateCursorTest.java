package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadType;

class LocateCursorTest {
	@Test
	void resumesTheWarmPrefixAndItsEnumerationAfterABudgetCut() {
		var rule = new RandomSpreadStructurePlacement(32, 8, RandomSpreadType.LINEAR, 101);
		var group = new LocateCursor.Placement(rule, List.of());
		var prepared = new LocateCursor.Plan(List.of(), List.of(group), 42, new BlockPos(-1, 63, 0), 3);
		var actual = new LocateCursor.Plan(List.of(), List.of(group), 42, new BlockPos(-17, 65, 38), 3);
		var crossed = new LocateCursor.Plan(List.of(), List.of(group), 42, new BlockPos(0, 63, 0), 3);
		assertTrue(prepared.sameCandidates(actual));
		assertFalse(prepared.sameCandidates(crossed));
		var prefetch = new LocateCursor(prepared);
		List<LocateCursor.Candidate> warm = new ArrayList<>();
		for (int i = 0; i < 11; i++) warm.add(prefetch.next(ring -> List.of()));
		var cursor = new LocateCursor(actual, prefetch.checkpoint());
		var canonical = new LocateCursor(actual);
		var order = new LocateCursor.CandidateOrder();
		order.useWarm(List.copyOf(warm));
		int next = 0;
		// The upgrade tick ends part way through replay. The next slice still uses the cached order.
		for (; next < 5; next++) assertEquals(canonical.next(ring -> List.of()), order.get(next));
		assertTrue(order.hasWarmAt(next));
		for (; order.hasWarmAt(next); next++) assertEquals(canonical.next(ring -> List.of()), order.get(next));
		assertEquals(11, next);
		order.add(cursor.next(ring -> List.of()));
		assertEquals(canonical.next(ring -> List.of()), order.get(next));
	}

	@Test
	void enumeratesSpreadInVanillaPerimeterOrder() {
		var placement = new RandomSpreadStructurePlacement(32, 8, RandomSpreadType.LINEAR, 101);
		var plan = new LocateCursor.Plan(List.of(), List.of(new LocateCursor.Placement(placement, List.of())), 42, BlockPos.ZERO, 1);
		var cursor = new LocateCursor(plan);
		for (Vec3i offset : List.of(Vec3i.ZERO,
				new Vec3i(-1, 0, -1), new Vec3i(-1, 0, 0), new Vec3i(-1, 0, 1),
				new Vec3i(0, 0, -1), new Vec3i(0, 0, 1),
				new Vec3i(1, 0, -1), new Vec3i(1, 0, 0), new Vec3i(1, 0, 1))) {
			assertEquals(placement.getPotentialStructureChunk(42, offset.getX() * 32, offset.getZ() * 32),
				cursor.next(ring -> List.of()).chunk());
		}
		assertTrue(cursor.finished());
	}

	@Test
	void usesFirstWithinPlacementAndNearestBetweenPlacementsOfWinningRing() {
		var structure = ResourceKey.create(Registries.STRUCTURE, ResourceLocation.withDefaultNamespace("monument"));
		var first = new StructureLocateService.Target(structure, new ChunkPos(18, 0), new BlockPos(288, 0, 0));
		var later = new StructureLocateService.Target(structure, new ChunkPos(1, 0), new BlockPos(16, 0, 0));
		var otherPlacement = new StructureLocateService.Target(structure, new ChunkPos(4, 0), new BlockPos(64, 0, 0));
		var rule = new RandomSpreadStructurePlacement(32, 8, RandomSpreadType.LINEAR, 101);
		var group = new LocateCursor.Placement(rule, List.of());
		var plan = new LocateCursor.Plan(List.of(), List.of(group, group), 42, BlockPos.ZERO, 2);
		var selection = new LocateCursor.Selection(BlockPos.ZERO);

		var candidate = new LocateCursor.Candidate(group, first.chunk(), 1, 0);
		assertTrue(selection.enter(candidate));
		selection.hit(candidate, first);
		assertFalse(candidate.completesSpreadSearch(plan));
		var laterCandidate = new LocateCursor.Candidate(group, later.chunk(), 1, 0);
		assertTrue(selection.enter(laterCandidate));
		assertFalse(selection.needs(laterCandidate));
		var other = new LocateCursor.Candidate(group, otherPlacement.chunk(), 1, 1);
		assertTrue(selection.enter(other));
		selection.hit(other, otherPlacement);
		assertTrue(other.completesSpreadSearch(plan));
		assertFalse(new LocateCursor.Candidate(group, otherPlacement.chunk(), -1, 1).completesSpreadSearch(plan));
		assertFalse(selection.enter(new LocateCursor.Candidate(group, later.chunk(), 2, 0)));
		assertEquals(otherPlacement, selection.finish());
	}
}
