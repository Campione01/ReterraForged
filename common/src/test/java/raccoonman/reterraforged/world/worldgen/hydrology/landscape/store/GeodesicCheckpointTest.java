package raccoonman.reterraforged.world.worldgen.hydrology.landscape.store;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.A_START;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.B_EAST;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.B_MIDDLE;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.B_START;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.index;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.open;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.page;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.regions;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.requireCanonical;
import static raccoonman.reterraforged.world.worldgen.hydrology.landscape.store.GeodesicCheckpointProcess.requirePoint;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GeodesicCheckpointTest {
	@TempDir Path scratch;

	@Test
	void anOldValidCatalogKeepsPriorGeometryAndPermitsTheNextRegionToRepublish() throws Exception {
		Path directory = Files.createDirectory(this.scratch.resolve("store"));
		var regions = regions();
		Path catalog = index(directory).resolve("catalog.bin");
		byte[] oldCatalog;
		try (var store = open(directory)) {
			store.publish(regions.a());
			oldCatalog = Files.readAllBytes(catalog);
			store.publish(regions.b());
		}
		assertFalse(Arrays.equals(oldCatalog, Files.readAllBytes(catalog)));
		// Model loss of just the catalog rename after publication. Both immutable envelopes and newer caches survive.
		Files.write(catalog, oldCatalog, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
		assertFalse(Files.exists(index(directory).resolve("publication.pending")));
		try (var cold = open(directory)) {
			requireCanonical(cold, regions.a());
			requireCanonical(cold, regions.b());
			requirePoint(cold, regions.a(), A_START);
			assertTrue(cold.findPoint(B_START.x(), B_START.z()).isEmpty());
			assertEquals(-1, cold.coarseSample(0, 0));
			assertEquals(regions.b().key(), cold.publish(regions.b()));
		}
		try (var cold = open(directory)) {
			requirePoint(cold, regions.a(), A_START);
			requirePoint(cold, regions.b(), B_START);
			requirePoint(cold, regions.b(), B_EAST);
		}
	}

	@Test
	void missingAndTornProjectionsUseCanonicalGeometryAndPreserveUnboundBytes() throws Exception {
		Path directory = Files.createDirectory(this.scratch.resolve("store"));
		var regions = regions();
		Path owners = index(directory).resolve("owners");
		Path priorOwner;
		try (var store = open(directory)) {
			store.publish(regions.a());
			List<Path> records = ownerFiles(owners);
			assertEquals(1, records.size());
			priorOwner = records.getFirst();
			store.publish(regions.b());
		}
		List<Path> records = ownerFiles(owners);
		assertEquals(2, records.size());
		Path tornOwner = records.stream().filter(record -> !record.equals(priorOwner)).findFirst().orElseThrow();
		Path missingPage = page(directory, 1, 0);
		Path oldPage = Files.move(missingPage, this.scratch.resolve("retained-middle.page"));
		Path tornPage = page(directory, 2, 0);
		byte[] pagePrefix = truncate(tornPage);
		byte[] ownerPrefix = truncate(tornOwner);
		byte[] oldOwner = Files.readAllBytes(priorOwner);

		try (var cold = open(directory)) {
			var screen = cold.screenView();
			assertNull(screen.page(1, 0));
			assertNull(screen.page(2, 0));
			requirePoint(cold, regions.a(), A_START);
			requirePoint(cold, regions.b(), B_MIDDLE);
			requirePoint(cold, regions.b(), B_EAST);
			requireCanonical(cold, regions.a());
			requireCanonical(cold, regions.b());
			assertTrue(cold.stats().pageRebuilds() >= 2);
		}
		assertArrayEquals(Files.readAllBytes(oldPage), Files.readAllBytes(missingPage));
		assertArrayEquals(pagePrefix, Files.readAllBytes(tornPage));
		assertArrayEquals(ownerPrefix, Files.readAllBytes(tornOwner));
		assertArrayEquals(oldOwner, Files.readAllBytes(priorOwner));
	}

	private static List<Path> ownerFiles(Path directory) throws IOException {
		try (var records = Files.newDirectoryStream(directory, "*.owner")) {
			var files = new ArrayList<Path>();
			records.forEach(files::add);
			return files;
		}
	}

	private static byte[] truncate(Path file) throws IOException {
		byte[] prefix = Arrays.copyOf(Files.readAllBytes(file), 7);
		Files.write(file, prefix, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
		return prefix;
	}
}
