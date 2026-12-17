package raccoonman.reterraforged.compat.hooks;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.objectweb.asm.Opcodes.*;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.biome.Biomes;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.surface.StrataBiomeExclusions;

class ByePregenBiomeBoundsTest {
	private static final String WRAPPER = ByePregenBiomeBounds.WRAPPER;
	private static final String RESOURCE = WRAPPER + ".class";
	private static final String MANAGER = Type.getInternalName(BiomeManager.class);
	private static final String CONSTRUCTOR = Type.getMethodDescriptor(Type.VOID_TYPE, Type.getType(BiomeManager.NoiseBiomeSource.class), Type.LONG_TYPE);
	private static Holder<Biome> exactBiome;

	@BeforeAll
	static void initializeBiomes() {
		TestContexts.bootstrapMinecraft();
		exactBiome = VanillaRegistries.createLookup().lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS);
	}

	@Test
	void missingWrapperResourceUsesExactLookup() throws Exception {
		assertExactLookup(wrapper(false), null);
	}

	@Test
	void unsupportedClassVersionUsesExactLookup() throws Exception {
		byte[] loaded = wrapper(false);
		byte[] newerResource = loaded.clone();
		// The resource reader can encounter a class-file version newer than its ASM can parse.
		ByteBuffer.wrap(newerResource).putShort(6, Short.MAX_VALUE);
		assertExactLookup(loaded, newerResource);
	}

	@Test
	void unprovedQuartDispatchUsesExactLookup() throws Exception {
		byte[] loaded = wrapper(true);
		var failure = ByePregenBiomeBounds.failure(WRAPPER, name -> name.equals("/" + RESOURCE) ? new ByteArrayInputStream(loaded) : null);
		assertTrue(failure.contains("inherited quart lookup"), failure);
		assertExactLookup(loaded, loaded);
	}

	private static void assertExactLookup(byte[] loaded, byte[] resource) throws Exception {
		var loader = new WrapperLoader(resource);
		var manager = loader.define(loaded).getConstructor(BiomeManager.NoiseBiomeSource.class, long.class)
			.newInstance((BiomeManager.NoiseBiomeSource) (x, y, z) -> exactBiome, 0L);
		assertFalse(StrataBiomeExclusions.hasVanillaBounds(manager));
		assertSame(exactBiome, manager.getBiome(BlockPos.ZERO));
	}

	private static byte[] wrapper(boolean overridesQuartLookup) {
		var writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
		writer.visit(V21, ACC_PUBLIC | ACC_FINAL | ACC_SUPER, WRAPPER, null, MANAGER, null);
		var constructor = writer.visitMethod(ACC_PUBLIC, "<init>", CONSTRUCTOR, null, null);
		constructor.visitCode();
		constructor.visitVarInsn(ALOAD, 0);
		constructor.visitVarInsn(ALOAD, 1);
		constructor.visitVarInsn(LLOAD, 2);
		constructor.visitMethodInsn(INVOKESPECIAL, MANAGER, "<init>", CONSTRUCTOR, false);
		constructor.visitInsn(RETURN);
		constructor.visitMaxs(0, 0);
		constructor.visitEnd();
		if (overridesQuartLookup) {
			var method = writer.visitMethod(ACC_PUBLIC, "getNoiseBiomeAtQuart", "(III)" + Type.getDescriptor(Holder.class), null, null);
			method.visitCode();
			method.visitInsn(ACONST_NULL);
			method.visitInsn(ARETURN);
			method.visitMaxs(0, 0);
			method.visitEnd();
		}
		writer.visitEnd();
		return writer.toByteArray();
	}

	private static final class WrapperLoader extends ClassLoader {
		private final byte[] resource;

		private WrapperLoader(byte[] resource) {
			super(BiomeManager.class.getClassLoader());
			this.resource = resource;
		}

		private Class<? extends BiomeManager> define(byte[] loaded) {
			return this.defineClass(WRAPPER.replace('/', '.'), loaded, 0, loaded.length).asSubclass(BiomeManager.class);
		}

		@Override
		public InputStream getResourceAsStream(String name) {
			if (name.equals(RESOURCE)) {
				return this.resource == null ? null : new ByteArrayInputStream(this.resource);
			}
			return super.getResourceAsStream(name);
		}
	}
}
