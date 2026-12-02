package raccoonman.reterraforged.data.worldgen.tags;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.level.block.Block;
import raccoonman.reterraforged.tags.RTFBlockTags;
import raccoonman.reterraforged.world.worldgen.TestContexts;

/**
 * RTF's block tags were defined only by the preset datapack. Once a Create World screen had applied one, the block registry kept
 * the tags, and the next datapack load without that pack (Create World cancelled and opened again) logged "Not all defined tags
 * for registry minecraft:block are present in data pack: reterraforged:clay, ...". The mod now defines each of them empty, so
 * every load has them, and the preset datapack still decides what they hold.
 */
class RTFBlockTagsDefinedTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void withoutThePresetDatapackEveryRtfBlockTagIsPresentAndEmpty() throws Exception {
		Map<ResourceLocation, Collection<ResourceLocation>> tags = load(List.of(modData()));
		for (TagKey<Block> tag : rtfBlockTags()) {
			assertTrue(tags.containsKey(tag.location()), tag.location() + " is loaded with the mod's own data");
			assertTrue(tags.get(tag.location()).isEmpty(), tag.location() + " holds nothing until a preset datapack fills it");
		}
	}

	@Test
	void thePresetDatapackStillDecidesWhatTheTagsHold(@TempDir Path preset) throws Exception {
		Path clay = preset.resolve("data/reterraforged/tags/block/clay.json");
		Files.createDirectories(clay.getParent());
		// As RTFBlockTagsProvider writes it into every preset datapack.
		Files.writeString(clay, "{\n  \"values\": [\n    \"minecraft:clay\"\n  ]\n}", StandardCharsets.UTF_8);
		Map<ResourceLocation, Collection<ResourceLocation>> tags = load(List.of(modData(), pack("preset", preset)));
		assertEquals(List.of(ResourceLocation.withDefaultNamespace("clay")), List.copyOf(tags.get(RTFBlockTags.CLAY.location())));
		assertTrue(tags.get(RTFBlockTags.SOIL.location()).isEmpty(), "a tag the datapack leaves out stays empty");
	}

	@Test
	void theModsDefinitionsAddNothingAndReplaceNothing() throws Exception {
		for (TagKey<Block> tag : rtfBlockTags()) {
			String name = "/data/" + tag.location().getNamespace() + "/tags/block/" + tag.location().getPath() + ".json";
			URL url = RTFBlockTagsDefinedTest.class.getResource(name);
			assertNotNull(url, name);
			String json = new String(url.openStream().readAllBytes(), StandardCharsets.UTF_8).replaceAll("\\s", "");
			assertEquals("{\"replace\":false,\"values\":[]}", json, name);
		}
	}

	private static List<TagKey<Block>> rtfBlockTags() throws IllegalAccessException {
		List<TagKey<Block>> tags = new ArrayList<>();
		for (Field field : RTFBlockTags.class.getDeclaredFields()) {
			if (Modifier.isStatic(field.getModifiers()) && field.getType() == TagKey.class) {
				@SuppressWarnings("unchecked")
				TagKey<Block> tag = (TagKey<Block>) field.get(null);
				tags.add(tag);
			}
		}
		assertFalse(tags.isEmpty());
		return tags;
	}

	private static Map<ResourceLocation, Collection<ResourceLocation>> load(List<PackResources> packs) {
		try (MultiPackResourceManager manager = new MultiPackResourceManager(PackType.SERVER_DATA, packs)) {
			return new TagLoader<ResourceLocation>(Optional::of, Registries.tagsDirPath(Registries.BLOCK)).loadAndBuild(manager);
		}
	}

	// The mod's own data, from the resource root this test runs with.
	private static PackResources modData() throws Exception {
		URL clay = RTFBlockTagsDefinedTest.class.getResource("/data/reterraforged/tags/block/clay.json");
		assertNotNull(clay, "the mod defines reterraforged:clay");
		Path root = Path.of(clay.toURI()).getParent().getParent().getParent().getParent().getParent();
		return pack("mod", root);
	}

	private static PackResources pack(String id, Path root) {
		return new PathPackResources(new PackLocationInfo(id, Component.literal(id), PackSource.BUILT_IN, Optional.empty()), root);
	}
}
