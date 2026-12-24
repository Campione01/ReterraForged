package raccoonman.reterraforged.world.worldgen.structure.locate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;

class LocateSavedDataTest {
	@Test
	void restoresHintsButStartsANewGeneration() {
		var target = new StructureLocateService.Target(
			ResourceKey.create(Registries.STRUCTURE, ResourceLocation.withDefaultNamespace("monument")),
			new ChunkPos(-3, 5), new BlockPos(-48, 0, 80));
		LocateSavedData initial = new LocateSavedData();
		long firstGeneration = initial.open("dimension/seed/settings");
		initial.remember(target);

		CompoundTag written = initial.save(new CompoundTag(), null);
		LocateSavedData loaded = LocateSavedData.read(written, null);
		assertEquals(firstGeneration + 1, loaded.open("dimension/seed/settings"));
		assertTrue(loaded.hasHint(target.chunk(), target.structure()));
		assertEquals(firstGeneration + 2, loaded.invalidate());
		assertFalse(loaded.hasHint(target.chunk(), target.structure()));

		written.putInt("version", LocateSavedData.VERSION + 1);
		LocateSavedData incompatible = LocateSavedData.read(written, null);
		assertFalse(incompatible.hasHint(target.chunk(), target.structure()));
	}
}
