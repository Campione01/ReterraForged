package raccoonman.reterraforged.data.worldgen.preset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.lang.reflect.Field;
import java.util.List;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import net.minecraft.resources.ResourceLocation;

class PresetTemplatePathsTest {
	// A template that is not found loads as an empty one: the tree is chosen and nothing grows.
	@Test
	void everyListedTemplateIsInTheJar() throws ReflectiveOperationException {
		var listed = new TreeSet<String>();
		var missing = new TreeSet<String>();
		for (Field field : PresetTemplatePaths.class.getDeclaredFields()) {
			if (field.getType() != List.class) continue;
			for (Object entry : (List<?>) field.get(null)) {
				ResourceLocation path = (ResourceLocation) entry;
				String file = "/data/" + path.getNamespace() + "/" + path.getPath();
				listed.add(file);
				if (PresetTemplatePaths.class.getResource(file) == null) missing.add(file);
			}
		}
		assertFalse(listed.isEmpty());
		assertEquals(new TreeSet<String>(), missing);
	}
}
