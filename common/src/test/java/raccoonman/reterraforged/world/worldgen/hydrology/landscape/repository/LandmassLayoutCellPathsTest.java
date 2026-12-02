package raccoonman.reterraforged.world.worldgen.hydrology.landscape.repository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import raccoonman.reterraforged.world.worldgen.GeneratorContext;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.cell.Cell;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialLandform;
import raccoonman.reterraforged.world.worldgen.cell.fluvial.FluvialOverlay;
import raccoonman.reterraforged.world.worldgen.densityfunction.tile.Tile;
import raccoonman.reterraforged.world.worldgen.hydrology.FluvialTransportIdentities;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayRequest;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialTransportTestBootstrap;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBinding;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialBundleExporter;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.WorldFluvialRepositoryLoader;
import raccoonman.reterraforged.world.worldgen.hydrology.v2.StoredForm;

/**
 * A world imported into the landmass layout generates the cells the in-memory overlay of the same island generates, bit for bit, on
 * the Tile path and on the uncached path, and owns the same blocks: the layout changes where a landscape is kept, not one cell of
 * it. The fixed-set reader over the files the bundle was exported from (the editor's preview) is compared alongside, so the world and
 * the preview are also compared with each other.
 */
class LandmassLayoutCellPathsTest {
	static final int TILE_BLOCKS = RealIslandFixture.TILE_BLOCKS;

	@TempDir
	Path temp;

	@Test
	void bothCellPathsAndOwnershipAreTheInMemoryOverlaysBitForBit() throws Exception {
		FluvialTransportTestBootstrap.bootstrap();
		RealIslandFixture fixture = RealIslandFixture.get();
		RepositoryFiles files = RepositoryFiles.write(fixture, this.temp.resolve("preview"));
		// D9 upgrades only the temporary transport identity; both reader oracles still use the same stored core payload.
		var canonical = CanonicalRepositoryFiles.rekey(files.store, files.manifest, files.identity, CanonicalRepositoryFiles.resolve(fixture),
			this.temp.resolve("canonical-preview"), fixture.preset.fluvialErosion().quality.nodeBudget());
		Path pack = this.temp.resolve("pack");
		Path world = Files.createDirectories(this.temp.resolve("world"));
		var request = new FluvialOverlayRequest(world, null, WorldFluvialBinding.DIMENSION_ID, RealIslandFixture.SEED, fixture.preset);
		WorldFluvialBundleExporter.exportPreparedV4(pack, canonical.store(), canonical.manifest(), canonical.metadata(),
			FluvialTransportIdentities.active(request));
		Path bundle = pack.resolve(WorldFluvialBinding.BUNDLE_DIRECTORY);
		WorldFluvialRepositoryLoader loader = new WorldFluvialRepositoryLoader(ignored -> name -> Files.newInputStream(bundle.resolve(name)),
			RasterTileCache.DEFAULT_CAPACITY, message -> {
			}, message -> {
			});
		FluvialOverlay landmasses = loader.load(request);
		// The reader of the fixed set, which the editor's preview still uses, over the files the bundle was exported from.
		FluvialOverlay fixedSet = FluvialRepository.open(files.storeRoot, files.manifest.key(), files.identity, RasterTileCache.DEFAULT_CAPACITY).overlay();

		long checked = 0, owned = 0;
		for (int z = fixture.box[1] - 40; z <= fixture.box[3] + 40; z++) {
			for (int x = fixture.box[0] - 40; x <= fixture.box[2] + 40; x++) {
				boolean expected = fixture.overlay.owns(x, z);
				if (landmasses.owns(x, z) != expected) {
					fail("the landmass layout owns " + !expected + " but the read layer says " + expected + " at " + x + "," + z);
				}
				owned += expected ? 1 : 0;
				checked++;
			}
		}

		List<int[]> tiles = new ArrayList<>(RealisticFluvialOverlayTest.waterTiles(fixture, 4));
		StoredForm.Header h = fixture.reader.header();
		int borderX = (int) (h.originX + StoredForm.TILE * h.spacing), borderZ = (int) (h.originZ + StoredForm.TILE * h.spacing);
		int midX = (fixture.box[0] + fixture.box[2]) / 2, midZ = (fixture.box[1] + fixture.box[3]) / 2;
		tiles.add(new int[] { Math.floorDiv(borderX, TILE_BLOCKS), Math.floorDiv(midZ, TILE_BLOCKS) });
		tiles.add(new int[] { Math.floorDiv(midX, TILE_BLOCKS), Math.floorDiv(borderZ, TILE_BLOCKS) });
		tiles.add(new int[] { Math.floorDiv(borderX, TILE_BLOCKS), Math.floorDiv(borderZ, TILE_BLOCKS) });

		GeneratorContext memory = fixture.context();
		GeneratorContext v1 = GeneratorContext.makeCached(fixture.preset, fixture.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, fixedSet);
		GeneratorContext v2 = GeneratorContext.makeCached(fixture.preset, fixture.noise, RealIslandFixture.SEED, TestContexts.TILE_SIZE, TestContexts.BATCH_COUNT, false, landmasses);
		Cell a = new Cell(), b = new Cell(), c = new Cell();
		long cells = 0, water = 0, uncached = 0, uncachedOwned = 0;
		try {
			for (int[] t : tiles) {
				try (Tile expected = memory.generator.generate(t[0], t[1]).join(); Tile old = v1.generator.generate(t[0], t[1]).join();
					Tile actual = v2.generator.generate(t[0], t[1]).join()) {
					for (int i = 0; i < expected.getBacking().length; i++) {
						RealisticFluvialOverlayTest.assertSameCell(expected.getBacking()[i], actual.getBacking()[i], "tile " + t[0] + "," + t[1] + " cell " + i);
						RealisticFluvialOverlayTest.assertSameCell(old.getBacking()[i], actual.getBacking()[i], "fixed set against landmasses, tile " + t[0] + "," + t[1] + " cell " + i);
						cells++;
						water += FluvialLandform.holdsWater(actual.getBacking()[i].fluvialLandform) ? 1 : 0;
					}
				}
				for (int dz = 0; dz < TILE_BLOCKS; dz += 3) {
					for (int dx = 0; dx < TILE_BLOCKS; dx += 3) {
						int x = t[0] * TILE_BLOCKS + dx, z = t[1] * TILE_BLOCKS + dz;
						memory.lookup.applyCell(a.reset(), x, z, false, true);
						v2.lookup.applyCell(b.reset(), x, z, false, true);
						v1.lookup.applyCell(c.reset(), x, z, false, true);
						RealisticFluvialOverlayTest.assertSameCell(a, b, "uncached " + x + "," + z);
						RealisticFluvialOverlayTest.assertSameCell(c, b, "fixed set against landmasses, uncached " + x + "," + z);
						uncachedOwned += landmasses.owns(x, z) ? 1 : 0;
						uncached++;
					}
				}
			}
		} finally {
			memory.close();
			v1.close();
			v2.close();
			fixedSet.release();
			landmasses.release();
		}
		assertTrue(water > 0 && uncachedOwned > 0 && owned > 0, "the compared cells hold no water or no owned cell");
		System.out.printf("[landmass layout] ownership equal to the in-memory overlay on %d blocks (%d owned); tile path: %d cells bit-identical (%d holding water); uncached "
			+ "path: %d cells bit-identical (%d owned); the fixed-set reader gives the same cells%n", checked, owned, cells, water, uncached, uncachedOwned);
	}
}
