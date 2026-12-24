package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.LinkedHashMap;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;

class StageJ5BudgetTimingProbeTest {
	private static final String ROW = """
		{"caseId":"owner/a","preset":"owner","seed":-9223372036854775808,"x":-17,"z":25,"oldCoarseNodes":8,"budget":250000,"workers":4}
		""";

	@Test
	void schemaKeepsTheFullSeedAndRejectsDuplicatesAndInexactFields() {
		var cases = StageJ5BudgetTimingProbe.readSelection(JsonParser.parseString("[" + ROW + "]"));
		assertEquals(1, cases.size());
		assertEquals(new StageJ5BudgetTimingProbe.Case("owner/a", "owner", Long.MIN_VALUE, -17, 25, 8, 250_000, 4), cases.getFirst());
		assertThrows(IllegalArgumentException.class, () -> StageJ5BudgetTimingProbe.readSelection(JsonParser.parseString("[" + ROW + "," + ROW + "]")));
		assertThrows(IllegalArgumentException.class, () -> StageJ5BudgetTimingProbe.readSelection(JsonParser.parseString("[" + ROW.replace("-17", "-17.5") + "]")));
		assertThrows(IllegalArgumentException.class, () -> StageJ5BudgetTimingProbe.readSelection(JsonParser.parseString("[" + ROW.replace("250000", "2147483648") + "]")));
	}

	@Test
	void csvPreservesCommaQuoteAndCrLfInsideQuotedFields() {
		assertEquals("row,\"a,b\",\"a\"\"b\",\"first\r\nsecond\",,16",
			StageJ5BudgetTimingProbe.csv(Arrays.asList("row", "a,b", "a\"b", "first\r\nsecond", null, 16)));
	}

	@Test
	void coverageIsNestedAndIsletDiscoveryIsSeparateWithoutDoubleCounting() {
		var row = new LinkedHashMap<String, Object>();
		StageJ5BudgetTimingProbe.recordTimings(row, new LandmassPreparation.Timings(103, 60, 25, 5, 20, 10, 3));
		assertEquals("MEASURED", row.get("stageTimingsStatus"));
		assertEquals(60L, row.get("sampleMillis"));
		assertEquals(20L, row.get("coverageMillis"));
		assertEquals(40L, row.get("sampleExcludingCoverageMillis"));
		assertEquals(10L, row.get("isletDiscoveryMillis"));
		assertEquals(3L, row.get("apiPrepareGeodesicMillis"));
		assertEquals(103L, row.get("apiComputeMillis"));
		assertThrows(IllegalStateException.class,
			() -> StageJ5BudgetTimingProbe.recordTimings(row, new LandmassPreparation.Timings(100, 20, 25, 5, 21, 10)));
	}

	@Test
	void unownedResolutionDoesNotInventZeroComputeOrComponentTimings() {
		var row = new LinkedHashMap<String, Object>();
		row.put("stageTimingsStatus", "NOT_RUN");
		StageJ5BudgetTimingProbe.recordUnowned(row, new LandmassPreparation.UnownedLand(new BlockPos(784, 0, 16), null));
		assertEquals("UNOWNED_LAND", row.get("outcome"));
		assertEquals("SUB16_NO_REPRESENTED_COMPONENT", row.get("unownedComponentStatus"));
		assertEquals("NOT_RUN", row.get("stageTimingsStatus"));
		assertFalse(row.containsKey("unownedComponentJson"));
		assertFalse(row.containsKey("sampleMillis"));
		assertFalse(row.containsKey("coverageMillis"));
		assertFalse(row.containsKey("isletDiscoveryMillis"));
		assertFalse(row.containsKey("apiComputeMillis"));
	}

	@Test
	void quietGuardChecksExactFirstLineAndStopsBeforeOpeningAnOutput(@TempDir Path root) throws IOException {
		Path lock = root.resolve("QUIET.lock"), output = root.resolve("fresh.csv");
		String[] args = {root.resolve("not-read-selection.json").toString(), root.resolve("not-read-owner.json").toString(), output.toString(), lock.toString()};
		for (String text : new String[] {"HELD\n", "RELEASED \n", " RELEASED\n", "other\nRELEASED\n"}) {
			Files.writeString(lock, text);
			assertThrows(IOException.class, () -> StageJ5BudgetTimingProbe.main(args));
			assertFalse(Files.exists(output));
		}
	}

	@Test
	void quietGuardRejectsEitherModifiedBytesOrModifiedTime(@TempDir Path root) throws IOException {
		Path lock = root.resolve("QUIET.lock");
		String initial = "RELEASED\r\nfirst owner\r\n";
		Files.writeString(lock, initial);
		Files.setLastModifiedTime(lock, FileTime.fromMillis(1_780_000_000_000L));
		var quiet = StageJ5BudgetTimingProbe.QuietGuard.start(lock);
		quiet.verify();
		FileTime originalTime = Files.getLastModifiedTime(lock);
		Files.writeString(lock, "RELEASED\r\nother owner\r\n");
		Files.setLastModifiedTime(lock, originalTime);
		assertEquals(originalTime, Files.getLastModifiedTime(lock));
		assertThrows(IOException.class, quiet::verify, "the first line and mtime alone are insufficient");
		Files.writeString(lock, initial);
		Files.setLastModifiedTime(lock, FileTime.fromMillis(originalTime.toMillis() + 5000));
		assertThrows(IOException.class, quiet::verify, "the bytes alone are insufficient");
	}
}
