package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.List;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import raccoonman.reterraforged.world.worldgen.hydrology.domain.TerrainSurfaceSampler;

/** The searched spawn's landmass on synthetic land: rectangles of 16-grid nodes, each owned by one id. */
class SpawnLandmassRuleTest {
	private static final int CX = 8, CZ = 8;
	private static final BlockPos CENTER = new BlockPos(CX, 0, CZ);

	/** Land over nodes i0..i1 x j0..j1 (blocks i * 16, j * 16), owned by the id. */
	record Rect(String id, int i0, int j0, int i1, int j1) {
		boolean contains(int x, int z) {
			return x >= this.i0 * 16 && x <= this.i1 * 16 && z >= this.j0 * 16 && z <= this.j1 * 16;
		}
	}

	record World(List<Rect> land) {
		TerrainSurfaceSampler sampler() {
			return (x, z, out) -> {
				if (this.owner(x, z) != null) out.set(1.0F, 1.0F, 0.0F, 0.0F, 0, 0);
				else out.set(0.0F, 0.0F, 0.5F, 0.5F, 0, 0);
			};
		}

		SpawnIsland.Owners owners() {
			return (x, z) -> {
				String id = this.owner(x, z);
				return id == null ? SpawnIsland.Owners.NONE : id;
			};
		}

		String owner(int x, int z) {
			for (Rect rect : this.land) if (rect.contains(x, z)) return rect.id();
			return null;
		}

		SpawnLandmassRule.Choice choose(SpawnLandmassRule.Choice today) {
			return SpawnLandmassRule.choose(CX, CZ, today, this.sampler(), this.owners(), () -> false);
		}

		SpawnLandmassRule.Choice pointOf(String id) {
			return SpawnLandmassRule.pointOf(id, CX, CZ, this.sampler(), this.owners(), () -> false);
		}
	}

	private static final SpawnLandmassRule.Choice TODAY_A = new SpawnLandmassRule.Choice(CX, CZ, "A");
	// 65 x 65 = 4,225 nodes, met first at its ring-4 node (1024, 0).
	private static final Rect BIG_B = new Rect("B", 64, -32, 128, 32);
	// A larger landmass further out, on ring 8.
	private static final Rect BIG_C = new Rect("C", -200, -40, -128, 40);

	@Test
	void aLandmassOfAtLeastOneSquareKilometreIsKeptAtItsOwnPoint() {
		var world = new World(List.of(new Rect("A", -40, -40, 40, 40), BIG_B));
		assertSame(TODAY_A, world.choose(TODAY_A));
		assertEquals(TODAY_A, world.pointOf("A"));
	}

	@Test
	void aSmallerLandmassGivesWayToTheFirstLargeOneOnTheAnchorsRings() {
		var world = new World(List.of(new Rect("A", -4, -4, 4, 4), BIG_B, BIG_C));
		var chosen = world.choose(TODAY_A);
		assertEquals(new SpawnLandmassRule.Choice(1024, 0, "B"), chosen);
		// The store read finds each landmass where the rule met it.
		assertEquals(chosen, world.pointOf("B"));
		assertEquals(TODAY_A, world.pointOf("A"));
	}

	@Test
	void theThresholdIsOneSquareKilometreOfNodes() {
		// 62 x 63 = 3,906 nodes: below 1 km2.
		var below = new World(List.of(new Rect("A", -30, -31, 31, 31), BIG_B));
		assertEquals("B", below.choose(TODAY_A).id());
		// One node more: 3,907 nodes, 1,000,192 m2.
		var at = new World(List.of(new Rect("A", -30, -31, 31, 31), new Rect("A", 32, 0, 32, 0), BIG_B));
		assertSame(TODAY_A, at.choose(TODAY_A));
	}

	@Test
	void withoutALargeLandmassTheLargestMetIsChosen() {
		var world = new World(List.of(new Rect("A", -4, -4, 4, 4), new Rect("B", 64, -10, 83, 9), new Rect("C", -150, -11, -128, 11)));
		assertEquals(new SpawnLandmassRule.Choice(-2048, 0, "C"), world.choose(TODAY_A));
		assertEquals(new SpawnLandmassRule.Choice(-2048, 0, "C"), world.pointOf("C"));
	}

	@Test
	void todaysLandmassStaysOnATie() {
		var world = new World(List.of(new Rect("A", -9, -9, 10, 10), new Rect("B", 64, -10, 83, 9)));
		assertSame(TODAY_A, world.choose(TODAY_A));
	}

	@Test
	void withoutTodaysLandmassTheWalkAloneDecides() {
		var world = new World(List.of(BIG_B, BIG_C));
		assertEquals(new SpawnLandmassRule.Choice(1024, 0, "B"), world.choose(null));
		assertNull(new World(List.of()).choose(null));
	}

	@Test
	void theSpawnReplaysTheRule() {
		// 58 x 60 = 3,480 nodes (0.89 km2): moved.
		var world = new World(List.of(new Rect("A", -29, -30, 28, 29), BIG_B));
		var island = new SpawnIsland(world.sampler(), CENTER, world::owners, null);
		assertEquals("B", island.islandId());
		assertEquals(new BlockPos(1024, 0, 0), island.anchor());
	}

	@Test
	void aSeededWorldSpawnsOnItsFirstSeededLandmass() {
		var world = new World(List.of(new Rect("A", -29, -30, 28, 29), BIG_B));
		var island = new SpawnIsland(world.sampler(), CENTER, world::owners, "A");
		assertEquals("A", island.islandId());
		assertEquals(CENTER, island.anchor());
		var far = new SpawnIsland(world.sampler(), CENTER, world::owners, "C");
		// A seeded landmass the rings never meet: the preparation's choice is replayed.
		assertEquals("B", far.islandId());
	}
}
