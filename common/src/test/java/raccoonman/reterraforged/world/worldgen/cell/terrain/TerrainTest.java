package raccoonman.reterraforged.world.worldgen.cell.terrain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.world.worldgen.hydrology.v2.Drivers;

/** What every terrain says of itself: its category's answers but for a few of its own. */
class TerrainTest {
	private static final Set<String> VOLCANOES = Set.of("volcano", "volcano_pipe");
	private static final Set<String> MOUNTAINS = Set.of("mountains_1", "mountains_2", "mountains_3", "mountain_chain", "volcano", "volcano_pipe",
		"island_mountains");

	private record Answers(float erosionModifier, boolean flat, boolean river, boolean shallowOcean, boolean deepOcean, boolean coast,
			boolean submerged, boolean overground, boolean overridesRiver, boolean overridesCoast, boolean lake, boolean wetland, boolean mountain,
			boolean volcano) {
		static Answers of(ITerrain t) {
			return new Answers(t.erosionModifier(), t.isFlat(), t.isRiver(), t.isShallowOcean(), t.isDeepOcean(), t.isCoast(), t.isSubmerged(),
				t.isOverground(), t.overridesRiver(), t.overridesCoast(), t.isLake(), t.isWetland(), t.isMountain(), t.isVolcano());
		}

		Answers with(float erosionModifier, boolean flat, boolean overridesRiver, boolean mountain, boolean volcano) {
			return new Answers(erosionModifier, flat, this.river, this.shallowOcean, this.deepOcean, this.coast, this.submerged, this.overground,
				overridesRiver, volcano, this.lake, this.wetland, mountain, volcano);
		}
	}

	private static List<Terrain> shipped() {
		var terrains = new ArrayList<Terrain>();
		TerrainType.forEach(terrain -> { if (TerrainType.ISLAND_MOUNTAINS.getId() >= terrain.getId()) terrains.add(terrain); });
		return terrains;
	}

	@Test
	void aShippedTerrainAnswersAsItsCategoryButForItsOwnAnswers() {
		int own = 0;
		for (Terrain terrain : shipped()) {
			String name = terrain.getName();
			var category = Answers.of(terrain.getCategory());
			var expected = category.with(name.equals("badlands") ? 0.3F : 1.0F, category.flat, category.overridesRiver || name.equals("wetland")
				|| MOUNTAINS.contains(name), MOUNTAINS.contains(name), VOLCANOES.contains(name));
			assertEquals(expected, Answers.of(terrain), name);
			assertSame(terrain.getCategory(), terrain.getDelegate(), name);
			if (!expected.equals(category)) own++;
		}
		assertEquals(MOUNTAINS.size() + 2, own, "badlands, the wetland and the mountains");
	}

	/** Nothing here makes a world first: with a landform left out its mixtures would otherwise come in another order. */
	@Test
	void theMixturesHoldTheNumbersOfTheErosionTableBeforeAnyWorldAsksForThem() {
		var names = new ArrayList<String>();
		TerrainType.forEach(terrain -> {
			assertEquals(names.size(), terrain.getId());
			names.add(terrain.getName());
		});
		assertTrue(Drivers.terrainTableMatches(names.toArray(String[]::new)), names.toString());
		assertSame(TerrainType.get("steppe-hills"), TerrainType.registerComposite(TerrainType.HILLS, TerrainType.STEPPE));
	}

	@Test
	void aTerrainMadeLaterAnswersAsItsParent() {
		for (Terrain parent : shipped()) {
			var later = new Terrain(0, "later", parent);
			assertEquals(Answers.of(parent), Answers.of(later), parent.getName());
			assertEquals(Answers.of(parent), Answers.of(later.withId(1000)), parent.getName());
			assertEquals(Answers.of(parent), Answers.of(parent.withId(1000)), parent.getName());
			assertEquals(1000, later.withId(1000).getId());
		}
	}

	@Test
	void aMixTakesTheWeakerErosionAndTheRestOfTheDominantTerrain() {
		int weak = 0, flat = 0;
		for (Terrain a : shipped()) {
			for (Terrain b : shipped()) {
				if (a == b) continue;
				var dominant = a.getCategory().ordinal() >= b.getCategory().ordinal() ? a : b;
				var mix = new CompositeTerrain(1000, a, b);
				var rest = Answers.of(dominant);
				var expected = rest.with(Math.min(a.erosionModifier(), b.erosionModifier()), a.isFlat() && b.isFlat(), rest.overridesRiver, rest.mountain,
					rest.volcano);
				assertEquals(expected, Answers.of(mix), mix.getName());
				assertSame(dominant, mix.getDelegate(), mix.getName());
				var ofMix = new CompositeTerrain(1001, mix, TerrainType.BADLANDS);
				assertEquals(0.3F, ofMix.erosionModifier(), ofMix.getName());
				if (mix.erosionModifier() != dominant.erosionModifier()) weak++;
				if (mix.isFlat() != dominant.isFlat()) flat++;
			}
		}
		assertTrue(weak > 0 && flat > 0);
	}
}
