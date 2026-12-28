package raccoonman.reterraforged.compat.roadweaver;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.UpgradeData;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import sun.misc.Unsafe;

class RoadWeaverPreviewTest {
	private static final class World extends ServerLevel implements RoadWeaverPreview.Host {
		RoadWeaverPreview preview;
		MinecraftServer server;
		int notifications;

		World() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }
		@Override public MinecraftServer getServer() { return server; }
		@Override public RoadWeaverPreview reterraforged$roadWeaverPreview() { return preview; }
		@Override public void reterraforged$roadWeaverStartsChanged(ChunkAccess chunk, boolean update) { notifications++; }
	}

	private static void requests(World world, ChunkAccess chunk, int calls) {
		for (int i = 0; i < calls; i++) {
			RoadWeaverPreview.ordinaryDemand(world, ChunkPos.asLong(i, 37));
			RoadWeaverPreview.beforeOrdinaryRead(world, chunk);
		}
	}

	@Test
	void idleChunksSkipBothLookupsAndDeferredStartsOutliveTheLease() throws Exception {
		TestContexts.bootstrapMinecraft();
		var field = Unsafe.class.getDeclaredField("theUnsafe");
		field.setAccessible(true);
		var allocator = (Unsafe) field.get(null);
		var world = (World) allocator.allocateInstance(World.class);
		world.server = (MinecraftServer) allocator.allocateInstance(DedicatedServer.class);
		world.preview = new RoadWeaverPreview();
		var position = new ChunkPos(25, 37);
		var biomes = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
		var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
		biomes.register(Biomes.PLAINS, plains.value(), RegistrationInfo.BUILT_IN);
		var chunk = new ProtoChunk(position, UpgradeData.EMPTY, LevelHeightAccessor.create(-64, 384), biomes.freeze(), null);

		// Record the cost with the real collections. Only the lookup counts are assertions.
		int calls = 4096;
		for (int tick = 0; tick < 64; tick++) requests(world, chunk, calls);
		long start = System.nanoTime();
		for (int tick = 0; tick < 256; tick++) requests(world, chunk, calls);
		System.out.println("RoadWeaver idle pairs=" + calls + " ns per batch=" + (System.nanoTime() - start) / 256);

		var active = new HashSet<Long>() {
			int reads;
			@Override public boolean contains(Object key) { reads++; return super.contains(key); }
		};
		var states = new ConcurrentHashMap<Long, Object>() {
			int reads;
			@Override public Object get(Object key) { reads++; return super.get(key); }
		};
		var keys = RoadWeaverPreview.class.getDeclaredField("active");
		var entries = RoadWeaverPreview.class.getDeclaredField("states");
		keys.setAccessible(true);
		entries.setAccessible(true);
		keys.set(world.preview, active);
		entries.set(world.preview, states);
		requests(world, chunk, calls);
		assertEquals(0, active.reads);
		assertEquals(0, states.reads);

		var acquire = RoadWeaverPreview.class.getDeclaredMethod("acquire", long.class);
		acquire.setAccessible(true);
		var injections = new AtomicInteger();
		try (var lease = (RoadWeaverPreview.Lease) acquire.invoke(world.preview, position.toLong())) {
			RoadWeaverPreview.onStructureStarts(world, chunk, injections::incrementAndGet);
			assertEquals(0, injections.get());
			RoadWeaverPreview.ordinaryDemand(world, position.toLong());
			assertTrue(active.reads > 0);
			RoadWeaverPreview.onStructureStarts(world, chunk, injections::incrementAndGet);
			assertEquals(1, injections.get());
		}
		try (var lease = (RoadWeaverPreview.Lease) acquire.invoke(world.preview, position.toLong())) {
			RoadWeaverPreview.onStructureStarts(world, chunk, injections::incrementAndGet);
			assertEquals(1, injections.get());
		}
		assertTrue(active.isEmpty());
		assertTrue(RoadWeaverPreview.deferSignText(world, position));
		RoadWeaverPreview.onStructureStarts(world, chunk, injections::incrementAndGet);
		assertEquals(2, injections.get());
		assertEquals(2, world.notifications);
		assertTrue(states.isEmpty());
		int reads = active.reads + states.reads;
		requests(world, chunk, calls);
		assertEquals(reads, active.reads + states.reads);
	}
}
