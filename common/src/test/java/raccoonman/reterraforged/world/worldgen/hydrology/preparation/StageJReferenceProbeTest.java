package raccoonman.reterraforged.world.worldgen.hydrology.preparation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import java.util.TreeMap;

import org.junit.jupiter.api.Test;

class StageJReferenceProbeTest {
	@Test
	void normalizedHashChangesOnlyWorkerCountAndPreservesRawEvidence() {
		var one = new TreeMap<String, Object>(Map.of("threads", 1, "seed", 42, "epsilon", 0.001f, "network.width", 2.0));
		var many = new TreeMap<>(one);
		many.put("threads", 16);
		String raw = StageJReferenceProbe.parameterHash(one, false);
		assertEquals(raw, StageJReferenceProbe.parameterHash(one, true));
		assertEquals(raw, StageJReferenceProbe.parameterHash(many, true));
		assertNotEquals(raw, StageJReferenceProbe.parameterHash(many, false));
		assertEquals(16, many.get("threads"));
		for (String key : new String[] { "seed", "epsilon", "network.width", "read.threads" }) {
			var changed = new TreeMap<>(many);
			changed.put(key, 17);
			assertNotEquals(raw, StageJReferenceProbe.parameterHash(changed, true), key);
		}
	}

	@Test
	void missingOrInvalidWorkerCountCannotBeNormalizedAway() {
		assertThrows(IllegalArgumentException.class, () -> StageJReferenceProbe.parameterHash(Map.of("seed", 42), true));
		assertThrows(IllegalArgumentException.class, () -> StageJReferenceProbe.parameterHash(Map.of("threads", 0), true));
		assertThrows(IllegalArgumentException.class, () -> StageJReferenceProbe.parameterHash(Map.of("threads", "16"), true));
	}
}
