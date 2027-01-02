package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import com.mojang.serialization.Lifecycle;

import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.ProtoChunk;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FluvialFreezeProtection;
import raccoonman.reterraforged.world.worldgen.surface.fluvial.FreezeTestChunk;
import sun.misc.Unsafe;

class ByePregenChunkSaveTest {
	private static final String API = "com.moepus.byepregen.api.chunksave.";
	private static final String KEY = FluvialFreezeProtection.NBT_KEY;

	@Test
	void missingRegistryWarnsOnce() {
		expectUnavailable(name -> null, "missing class");
	}

	@Test
	void wrongRegistrationSignatureWarnsOnce() {
		expectUnavailable(name -> {
			var registry = new ClassNode();
			registry.name = name;
			registry.methods.add(new MethodNode(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "register", "()V", null, null));
			return registry;
		}, "missing method");
	}

	private static void expectUnavailable(OptionalHooks.ClassSource source, String reason) {
		var warnings = new ArrayList<String>();
		ByePregenChunkSave.register(ByePregenChunkSaveTest.class.getClassLoader(), source, warnings::add);
		assertEquals(1, warnings.size());
		assertTrue(warnings.getFirst().contains("byepregen-chunk-save") && warnings.getFirst().contains(reason), warnings.toString());
	}

	@Test
	@EnabledIfEnvironmentVariable(named = "RTF_BYEPREGEN_JAR", matches = ".+")
	void registryWritesVanillaProtectionForProtoAndFullChunksAndOmitsEmpty() throws Exception {
		TestContexts.bootstrapMinecraft();
		var jar = Path.of(System.getenv("RTF_BYEPREGEN_JAR")).toUri().toURL();
		try (var loader = new URLClassLoader(new URL[] { jar }, getClass().getClassLoader())) {
			ByePregenChunkSave.register(loader, name -> {
				try (var stream = loader.getResourceAsStream(name + ".class")) {
					var node = new ClassNode();
					new ClassReader(stream).accept(node, 0);
					return node;
				}
			}, warning -> { throw new AssertionError(warning); });

			var plains = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
			var registry = new MappedRegistry<Biome>(Registries.BIOME, Lifecycle.stable());
			registry.register(Biomes.PLAINS, plains.value(), RegistrationInfo.BUILT_IN);
			var level = TestLevel.create(new RegistryAccess.ImmutableRegistryAccess(List.of(registry.freeze())));
			var pos = new ChunkPos(-3, 2);
			var proto = new FreezeTestChunk(pos, plains);
			assertTrue(raw(loader, level, proto).isEmpty());
			var water = new BlockPos(pos.getBlockX(6), -7, pos.getBlockZ(9));
			proto.setBlockState(water, Blocks.WATER.defaultBlockState(), false);
			var marked = new CompoundTag();
			marked.putIntArray(KEY, new int[] { pos.x, pos.z, (-7 << 8) | (9 << 4) | 6 });
			FluvialFreezeProtection.read(proto, marked);
			var full = new FullChunk(level, proto);
			for (ChunkAccess chunk : List.of(proto, full)) {
				var vanilla = new CompoundTag();
				FluvialFreezeProtection.write(chunk, vanilla);
				assertEquals(marked, vanilla);
				var persisted = raw(loader, level, chunk);
				assertArrayEquals(vanilla.getIntArray(KEY), persisted.getIntArray(KEY));
				var loaded = new FreezeTestChunk(pos, plains);
				loaded.setBlockState(water, Blocks.WATER.defaultBlockState(), false);
				FluvialFreezeProtection.read(loaded, persisted);
				var restored = new CompoundTag();
				FluvialFreezeProtection.write(loaded, restored);
				assertEquals(vanilla, restored);
			}
		}
	}

	private static CompoundTag raw(ClassLoader loader, ServerLevel level, ChunkAccess chunk) throws Exception {
		var registry = loader.loadClass(API + "ChunkSaveHandlerRegistry");
		var writer = loader.loadClass("com.moepus.byepregen.serialization.nbt.NbtWriter");
		var output = writer.getConstructor().newInstance();
		try {
			writer.getMethod("startRootCompound").invoke(output);
			registry.getMethod("write", ServerLevel.class, ChunkAccess.class, loader.loadClass(API + "ChunkSaveWriter"))
				.invoke(null, level, chunk, output);
			writer.getMethod("finishCompound").invoke(output);
			byte[] bytes = (byte[]) writer.getMethod("toByteArray").invoke(output);
			return NbtIo.read(new DataInputStream(new ByteArrayInputStream(bytes)));
		} finally {
			writer.getMethod("release").invoke(output);
		}
	}

	/** Supply the slot and promotion copy normally provided by the two chunk mixins. */
	private static final class FullChunk extends LevelChunk implements FluvialFreezeProtection.Slot {
		private FluvialFreezeProtection protection;

		FullChunk(ServerLevel level, ProtoChunk source) {
			super(level, source, null);
			FluvialFreezeProtection.copy(source, this);
		}

		@Override public FluvialFreezeProtection reterraforged$freezeProtection() { return protection; }
		@Override public void reterraforged$setFreezeProtection(FluvialFreezeProtection value) { protection = value; }
	}

	private static final class TestLevel extends ServerLevel {
		private RegistryAccess registries;

		private TestLevel() { super(null, null, null, null, null, null, null, false, 0L, null, false, null); }

		static TestLevel create(RegistryAccess registries) throws ReflectiveOperationException {
			var field = Unsafe.class.getDeclaredField("theUnsafe");
			field.setAccessible(true);
			var level = (TestLevel) ((Unsafe) field.get(null)).allocateInstance(TestLevel.class);
			level.registries = registries;
			return level;
		}

		@Override public int getMinBuildHeight() { return -64; }
		@Override public int getHeight() { return 384; }
		@Override public RegistryAccess registryAccess() { return registries; }
	}
}
