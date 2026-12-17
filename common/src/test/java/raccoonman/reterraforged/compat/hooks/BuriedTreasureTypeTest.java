package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Optional;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.HolderSet;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasureStructure;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class BuriedTreasureTypeTest {
	private static Method matches;

	@BeforeAll
	static void bootstrap() throws ReflectiveOperationException {
		TestContexts.bootstrapMinecraft();
		matches = Class.forName("raccoonman.reterraforged.mixin.MixinStructure").getDeclaredMethod("reterraforged$isBuriedTreasure", Structure.class);
		matches.setAccessible(true);
	}

	@Test
	void unregisteredTreasureWithDirectBiomesStillQualifies() throws ReflectiveOperationException {
		var settings = new Structure.StructureSettings.Builder(HolderSet.direct()).build();
		var treasure = new BuriedTreasureStructure(settings);
		assertTrue(treasure.biomes().unwrapKey().isEmpty());
		assertTrue((boolean) matches.invoke(null, treasure));
	}

	@Test
	void onlyTheDeclaredTypeMattersForCustomStructures() throws ReflectiveOperationException {
		assertTrue((boolean) matches.invoke(null, structure(StructureType.BURIED_TREASURE)));
		assertFalse((boolean) matches.invoke(null, structure(StructureType.SHIPWRECK)));
	}

	private static Structure structure(StructureType<?> type) {
		return new Structure(new Structure.StructureSettings.Builder(HolderSet.direct()).build()) {
			@Override
			protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
				return Optional.empty();
			}

			@Override
			public StructureType<?> type() {
				return type;
			}
		};
	}
}
