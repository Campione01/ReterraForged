package raccoonman.reterraforged.world.worldgen.biome;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import raccoonman.reterraforged.world.worldgen.TestContexts;

class ClimatePointCacheTest {
	private static Holder<Biome> plains;
	private static Holder<Biome> desert;

	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		var biomes = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME);
		plains = biomes.getOrThrow(Biomes.PLAINS);
		desert = biomes.getOrThrow(Biomes.DESERT);
	}

	@Test
	void hitsOnlyForTheExactSourceIdentityAndPoint() {
		Object source = new Object();
		Object token = new Object();
		ClimatePointCache.store(source, token, 1, 2, 3, plains);
		assertSame(plains, ClimatePointCache.find(source, token, 1, 2, 3));
		assertNull(ClimatePointCache.find(source, token, 1, 2, 4));
		assertNull(ClimatePointCache.find(new Object(), token, 1, 2, 3));
	}

	@Test
	void collisionsEvictTheOldEntryWithoutReturningWrongData() {
		Object source = new Object();
		Object token = new Object();
		ClimatePointCache.store(source, token, 0, 0, 0, plains);
		int collision = java.util.stream.IntStream.range(1, 100000)
			.filter(x -> ClimatePointCache.slot(x, 0, 0) == ClimatePointCache.slot(0, 0, 0)).findFirst().orElseThrow();
		ClimatePointCache.store(source, token, collision, 0, 0, desert);
		assertSame(desert, ClimatePointCache.find(source, token, collision, 0, 0));
		assertNull(ClimatePointCache.find(source, token, 0, 0, 0));
	}

	@Test
	void tokenSwitchIsolatedAndWorkerThreadStartsEmpty() throws Exception {
		Object source = new Object();
		Object first = new Object();
		Object second = new Object();
		ClimatePointCache.store(source, first, 8, 0, 8, plains);
		ClimatePointCache.store(source, second, 8, 0, 8, desert);
		assertSame(desert, ClimatePointCache.find(source, second, 8, 0, 8));
		assertNull(ClimatePointCache.find(source, first, 8, 0, 8));
		AtomicReference<Holder<Biome>> otherThread = new AtomicReference<>();
		Thread worker = new Thread(() -> otherThread.set(ClimatePointCache.find(source, second, 8, 0, 8)));
		worker.start();
		worker.join();
		assertNull(otherThread.get());
	}
}
