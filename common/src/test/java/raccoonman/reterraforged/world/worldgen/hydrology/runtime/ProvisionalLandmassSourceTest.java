package raccoonman.reterraforged.world.worldgen.hydrology.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.data.worldgen.preset.settings.HydrologyMode;
import raccoonman.reterraforged.data.worldgen.preset.settings.Preset;
import raccoonman.reterraforged.data.worldgen.preset.settings.SpawnType;
import raccoonman.reterraforged.data.worldgen.preset.settings.fluvial.FluvialQuality;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.FluvialRepository;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository.RealisticFluvialOverlay;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassEntry;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.LandmassStore;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException.Kind;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * The provisional "point to landmass" on real terrain: the default preset at seed 0, around the islet at -3584, 7936 west of
 * the default island and the landmass south-east of it. Only the islet is computed (47,089 lattice nodes); the large
 * landmasses are located, which runs the resolver and nothing else. The islet also goes through the world's store once: computed
 * by today's preparation, committed, and recalled by a second session.
 */
class ProvisionalLandmassSourceTest {
	@TempDir
	Path work;

	static Preset preset() {
		TestContexts.bootstrapMinecraft();
		Preset preset = TestContexts.preset();
		preset.rivers().hydrologyMode = HydrologyMode.REALISTIC;
		preset.fluvialErosion().quality = FluvialQuality.DRAFT;
		return preset;
	}

	// A computation removes its scratch store when it ends, also when it was told to stop: the stored form is in memory by then.
	static void assertNoScratch(Path work) throws IOException {
		if (!Files.isDirectory(work)) {
			return;
		}
		try (Stream<Path> left = Files.list(work)) {
			List<String> names = left.map(path -> path.getFileName().toString()).filter(name -> name.startsWith("landmass-")).toList();
			assertTrue(names.isEmpty(), "scratch stores left behind: " + names);
		}
	}

	static void assertSamePlans(List<LandmassSource.Plan> expected, List<LandmassSource.Plan> actual, String asked) {
		assertEquals(expected.size(), actual.size(), asked);
		for (int i = 0; i < expected.size(); i++) {
			LandmassSource.Plan a = expected.get(i), b = actual.get(i);
			assertEquals(a.start(), b.start(), asked + ": start of landmass " + i);
			assertEquals(a.id(), b.id(), asked + ": id of landmass " + i);
			assertEquals(a.coarseLand().size(), b.coarseLand().size(), asked + ": coarse land of landmass " + i);
			for (int n = 0; n < a.coarseLand().size(); n++) {
				assertEquals(a.coarseLand().node(n), b.coarseLand().node(n), asked + ": node " + n + " of landmass " + i);
			}
			assertEquals(a.refusal(), b.refusal(), asked);
		}
	}

	@Test
	void everyNodeOfAClusterNamesTheSameLandmassesAndTheIsletComputesAlikeTwice() throws Exception {
		Preset preset = preset();
		// A selected spawn far from the islet: the preparation would refuse the islet for it, the adapter must not.
		preset.world().properties.spawnType = SpawnType.USER_SELECTED;
		preset.world().properties.spawnX = 2304;
		preset.world().properties.spawnZ = 1536;
		ProvisionalLandmassSource source = new ProvisionalLandmassSource(preset, TestContexts.noise(preset), 0L, this.work);
		try {
			assertTrue(source.bitmap().land(-14, 31), "the islet is gone: the default preset's terrain changed");
			// The islet, a node of the large landmass west of it, and a second islet 9,000 blocks north-west: one cluster.
			List<LandmassSource.Plan> fromIslet = source.locate(-14, 31);
			assertSamePlans(fromIslet, source.locate(-20, 25), "asked from the large landmass");
			assertSamePlans(fromIslet, source.locate(-33, -5), "asked from the far islet");
			assertEquals(0L, source.escapedNodes(), "the resolver joined land from outside the cluster");
			LandmassSource.Plan islet = null;
			long before = Long.MIN_VALUE;
			int nodes = 0;
			for (LandmassSource.Plan plan : fromIslet) {
				assertTrue(plan.start() > before, "the landmasses are not in ascending start order");
				before = plan.start();
				assertEquals(plan.start(), plan.coarseLand().node(0), "a landmass's start is not its smallest coarse land node");
				assertTrue(source.bitmap().land(CoarseMask.unpackX(plan.start()), CoarseMask.unpackZ(plan.start())));
				nodes += plan.coarseLand().size();
				if (plan.coarseLand().contains(-14, 31)) {
					assertNull(islet, "two landmasses hold the islet's node");
					islet = plan;
				}
			}
			System.out.printf("[lazy] cluster of the islet: %d landmasses, %d coarse nodes, resolver runs %d, nodes resolved again from a later start %d%n",
				fromIslet.size(), nodes, source.resolves(), source.overlapNodes());
			assertTrue(fromIslet.size() >= 3 && nodes > 1000, "the cluster lost the large landmass");
			assertEquals(1, islet.coarseLand().size());
			assertNull(islet.refusal());
			assertEquals(-3584, islet.startBlockX());
			assertEquals(7936, islet.startBlockZ());

			System.gc();
			int budget = FluvialQuality.DRAFT.nodeBudget();
			List<String> stages = new ArrayList<>();
			LandmassSource.Work watched = new LandmassSource.Work() {
				@Override
				public int nodeBudget() {
					return budget;
				}

				@Override
				public int workers() {
					return 2;
				}

				@Override
				public boolean cancelled() {
					return false;
				}

				@Override
				public void progress(String stage, double fraction) {
					assertTrue(fraction >= 0.0 && fraction <= 1.0, stage + " " + fraction);
					if (stages.isEmpty() || !stages.get(stages.size() - 1).equals(stage)) {
						stages.add(stage);
					}
				}
			};
			LandmassSource.Computed first = assertInstanceOf(LandmassSource.Computed.class, source.compute(islet, watched));
			LandmassSource.Computed second = assertInstanceOf(LandmassSource.Computed.class, source.compute(islet, LandmassSource.Work.of(budget, 2)));
			assertEquals(first.storedFormHash(), second.storedFormHash(), "the same landmass computed twice gave two stored forms");
			assertTrue(stages.contains("SAMPLING") && stages.contains("READY"), "the preparation's progress did not come through: " + stages);
			assertTrue(first.enclosed());
			RealisticFluvialOverlay.Island island = LandmassKeeper.inMemory().keep(islet, budget, first, 1).island();
			StoredForm.Header header = island.reader().header();
			assertTrue(island.reader().owned(-3584, 7936), "the islet's own start is not owned");
			assertTrue(island.riverContinents().length >= 1);
			assertTrue(header.originX <= -3584 - 768 && header.originX + (header.width - 1) * header.spacing >= -3584 + 768, "the lattice does not enclose the islet");
			System.out.printf("[lazy] islet at -3584,7936: spacing %.0f, lattice %d x %d, stored form %s%n", header.spacing, header.width, header.height,
				first.storedFormHash().value());
			// The identity does not move with the exploration quality: only the lattice does.
			LandmassSource.Computed finer = assertInstanceOf(LandmassSource.Computed.class,
				source.compute(islet, LandmassSource.Work.of(FluvialQuality.BALANCED.nodeBudget(), 2)));
			assertSamePlans(fromIslet, source.locate(-14, 31), "asked again after a computation at another quality");
			assertEquals(header.spacing, finer.stored().header.spacing, 0.0, "an islet this small has the finest lattice at every quality");
			// A computation told to stop ends as stopped, through the preparation's own signal, not as a failure of the machine.
			LandmassSource.Work stopped = new LandmassSource.Work() {
				@Override
				public int nodeBudget() {
					return budget;
				}

				@Override
				public int workers() {
					return 2;
				}

				@Override
				public boolean cancelled() {
					return true;
				}

				@Override
				public void progress(String stage, double fraction) {
				}
			};
			LandmassSource.Plan theIslet = islet;
			assertThrows(CancellationException.class, () -> source.compute(theIslet, stopped));
			assertNoScratch(this.work);
		} finally {
			source.close();
		}
	}

	@Test
	void aComputedIsletIsKeptByTheWorldsStoreAndRecalledFromItInTheNextSession() throws Exception {
		Preset preset = preset();
		int budget = FluvialQuality.DRAFT.nodeBudget();
		Path world = this.work.resolve("world");
		FluvialRepository.Identity identity = FluvialRepository.Identity.of(preset, 0L);
		LandmassStore.create(world, identity, budget).finish();
		List<String> warnings = new ArrayList<>();
		String hash;
		LandmassSource.Plan islet;
		boolean[] owned = new boolean[41 * 41];
		ProvisionalLandmassSource source = new ProvisionalLandmassSource(preset, TestContexts.noise(preset), 0L, this.work.resolve("scratch"));
		try {
			islet = source.locate(-14, 31).stream().filter(plan -> plan.coarseLand().contains(-14, 31)).findFirst().orElseThrow();
			LandmassStore store = LandmassStore.open(world, identity, warnings::add);
			StoredLandmassKeeper keeper = new StoredLandmassKeeper(store, 8);
			assertNull(keeper.recall(islet), "an empty store knows the islet");
			LandmassSource.Computed computed = assertInstanceOf(LandmassSource.Computed.class, source.compute(islet, LandmassSource.Work.of(budget, 2)));
			assertNoScratch(this.work.resolve("scratch"));
			LandmassKeeper.Kept kept = keeper.keep(islet, budget, computed, 2);
			assertFalse(kept.recalled());
			assertEquals(budget, kept.nodeBudget());
			assertTrue(kept.bytes() > 0L);
			hash = kept.storedFormHash();
			assertEquals(computed.storedFormHash().value(), hash);
			LandmassStore.Lookup found = store.lookup(islet.id());
			assertEquals(LandmassStore.State.COMMITTED, found.state());
			LandmassEntry entry = found.entry();
			assertEquals(budget, entry.nodeBudget());
			assertEquals(LandmassEntry.Origin.EXPLORED, entry.origin());
			assertEquals(1, entry.coarseLand().count());
			assertTrue(entry.coarseLand().contains(-14, 31));
			for (int j = 0; j < 41; j++) {
				for (int i = 0; i < 41; i++) {
					owned[j * 41 + i] = kept.island().reader().owned(-3584 - 400 + i * 20, 7936 - 400 + j * 20);
				}
			}
			assertTrue(owned[20 * 41 + 20], "the islet's own start is not owned");
		} finally {
			source.close();
		}
		// The next session: the store alone gives the islet back, with the same answers.
		StoredLandmassKeeper keeper = new StoredLandmassKeeper(LandmassStore.open(world, identity, warnings::add), 8);
		LandmassKeeper.Kept recalled = keeper.recall(islet);
		assertTrue(recalled.recalled());
		assertEquals(hash, recalled.storedFormHash());
		assertEquals(budget, recalled.nodeBudget());
		assertEquals(1L, keeper.opened());
		for (int j = 0; j < 41; j++) {
			for (int i = 0; i < 41; i++) {
				assertEquals(owned[j * 41 + i], recalled.island().reader().owned(-3584 - 400 + i * 20, 7936 - 400 + j * 20), "block " + i + "," + j);
			}
		}
		assertTrue(warnings.isEmpty(), warnings.toString());
	}

	@Test
	void landThatResolvesDifferentlyFromTwoStartsIsOneLandmass() {
		Preset preset = preset();
		ProvisionalLandmassSource source = new ProvisionalLandmassSource(preset, TestContexts.noise(preset), 0L, this.work);
		try {
			// The north tip (12288, 9984) and the body (11008, 13824) of the landmass south-east of the default island. At 3881f0b
			// today's resolver reaches the tip from the body's side only when it starts at the tip.
			assertTrue(source.bitmap().land(48, 39) && source.bitmap().land(43, 54), "the landmass is gone: the default preset's terrain changed");
			List<LandmassSource.Plan> fromTip = source.locate(48, 39);
			assertSamePlans(fromTip, source.locate(43, 54), "asked from the body");
			long holders = fromTip.stream().filter(plan -> plan.coarseLand().contains(48, 39)).count();
			assertEquals(1L, holders, "the tip belongs to " + holders + " landmasses");
			LandmassSource.Plan landmass = fromTip.stream().filter(plan -> plan.coarseLand().contains(48, 39)).findFirst().orElseThrow();
			assertTrue(landmass.coarseLand().contains(43, 54), "the tip and the body are two landmasses");
			assertEquals(landmass.coarseLand().node(0), landmass.start());
			for (ProvisionalLandmassSource.Variants variants : source.variants()) {
				assertTrue(variants.starts() > 1 && variants.unionNodes() >= variants.ownNodes());
				System.out.printf("[lazy] landmass %d,%d is the union of %d starts: its own start resolves %d coarse nodes, the union has %d%n",
					CoarseMask.unpackX(variants.start()) * 256, CoarseMask.unpackZ(variants.start()) * 256, variants.starts(), variants.ownNodes(), variants.unionNodes());
			}
			System.out.printf("[lazy] south-east landmass: %d coarse nodes, start %d,%d, nodes resolved again from a later start %d%n", landmass.coarseLand().size(),
				landmass.startBlockX(), landmass.startBlockZ(), source.overlapNodes());
			assertEquals(0L, source.escapedNodes());
		} finally {
			source.close();
		}
	}

	@Test
	void heapAndTheSessionsTerrainTableAreNotRefusalsOfTheWorld() {
		assertFalse(ProvisionalLandmassSource.ofTheWorld(Kind.NOT_ENOUGH_MEMORY));
		assertFalse(ProvisionalLandmassSource.ofTheWorld(Kind.UNSUPPORTED_TERRAIN_TYPES));
		assertFalse(ProvisionalLandmassSource.ofTheWorld(Kind.ADAPTIVE_SUPPORT_UNCERTIFIED));
		for (Kind kind : new Kind[] { Kind.NO_COASTAL_BASIN, Kind.LAND_EXCLUDED, Kind.TOO_MANY_RIVER_MAPS, Kind.OCEAN_GUARD_BAND_UNPROVED, Kind.ISLAND_NOT_ENCLOSED }) {
			assertTrue(ProvisionalLandmassSource.ofTheWorld(kind), kind.name());
		}
		// A refusal about the spawn cannot come from a landmass asked for on its own; it is never kept as the landmass's fate.
		for (Kind kind : new Kind[] { Kind.MODE_OFF, Kind.NO_LAND_NEAR_SPAWN, Kind.SPAWN_NOT_ON_LAND, Kind.SPAWN_NOT_ON_ISLAND }) {
			assertFalse(ProvisionalLandmassSource.ofTheWorld(kind), kind.name());
		}
	}
}
