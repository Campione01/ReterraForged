package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.RegistryAccess;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.biome.territory.BiomeOverview;

/** When the biome mods are read and who hears of it. What is read, {@link BiomeSettingsOfModsTest} shows. */
class BiomeOverviewLoaderTest {
	private static final BiomeOverview OVERVIEW = SixBiomeMods.all();

	private final Queue<Runnable> background = new ArrayDeque<>(), client = new ArrayDeque<>();
	private final List<RegistryAccess> asked = new ArrayList<>();
	private final List<BiomeOverview> arrived = new ArrayList<>();

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	@Test
	void registriesAreReadOnceHoweverOftenThePageOpens() {
		RegistryAccess registries = registries(), others = registries();
		var loader = new BiomeOverviewLoader(access -> {
			this.asked.add(access);
			return OVERVIEW;
		}, this.background::add, this.client::add);
		loader.load(registries, this.arrived::add);
		loader.load(registries, this.arrived::add);
		assertTrue(this.asked.isEmpty(), "not on the client thread");
		run(this.background);
		assertTrue(this.arrived.isEmpty(), "not on the background thread");
		run(this.client);
		assertEquals(List.of(OVERVIEW, OVERVIEW), this.arrived);
		loader.load(registries, this.arrived::add);
		assertEquals(3, this.arrived.size(), "at once");
		assertEquals(1, this.asked.size());

		loader.load(others, this.arrived::add);
		run(this.background);
		assertEquals(2, this.asked.size());
		assertSame(others, this.asked.getLast());
	}

	@Test
	void aModThatFailsIsAnswerOfItsOwn() {
		for (Throwable failure : List.of(new IllegalStateException("a mod with a mistake"), new NoClassDefFoundError("a mod of another version"))) {
			var loader = new BiomeOverviewLoader(access -> {
				if (failure instanceof Error error) throw error;
				throw (RuntimeException) failure;
			}, this.background::add, this.client::add);
			loader.load(registries(), this.arrived::add);
			run(this.background);
			run(this.client);
			assertNull(this.arrived.removeLast());
		}
	}

	/** What is read, {@link PreviewBiomesTest} shows. From registries without an overworld it is nothing. */
	@Test
	void thePreviewsWaitForOneReadingAfterTheMods() {
		RegistryAccess registries = registries();
		var loader = new BiomeOverviewLoader(access -> {
			this.asked.add(access);
			return OVERVIEW;
		}, this.background::add, this.client::add);
		var biomes = loader.biomes(registries);
		loader.load(registries, this.arrived::add);
		assertSame(biomes, loader.biomes(registries));
		assertFalse(biomes.isDone(), "not on the client thread");
		run(this.background);
		run(this.client);
		assertEquals(List.of(OVERVIEW), this.arrived);
		assertEquals(1, this.asked.size(), "one reading of the mods for both");
		assertTrue(biomes.isDone());
		assertNull(biomes.join());
		assertNotSame(biomes, loader.biomes(registries()));
	}

	private static RegistryAccess registries() {
		return new RegistryAccess.ImmutableRegistryAccess(List.of());
	}

	private static void run(Queue<Runnable> tasks) {
		for (Runnable task = tasks.poll(); task != null; task = tasks.poll()) task.run();
	}
}
