package raccoonman.reterraforged.world.worldgen.hydrology.landscape.world;

import raccoonman.reterraforged.platform.RegistryUtil;
import raccoonman.reterraforged.registries.RTFBuiltInRegistries;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.StoredWorldExpressionTest.IslandGround;
import raccoonman.reterraforged.world.worldgen.noise.domain.Domains;
import raccoonman.reterraforged.world.worldgen.noise.module.Noises;

/** Registers the same serialization kinds used by the production transport identity. */
public final class FluvialTransportTestBootstrap {
	private FluvialTransportTestBootstrap() {}

	public static void bootstrap() {
		TestContexts.bootstrapMinecraft();
		synchronized (RTFBuiltInRegistries.NOISE_TYPE) {
			if (RTFBuiltInRegistries.NOISE_TYPE.getKey(Noises.constant(0F).codec()) == null) Noises.bootstrap();
			if (RTFBuiltInRegistries.NOISE_TYPE.getKey(IslandGround.CODEC) == null) {
				RegistryUtil.register(RTFBuiltInRegistries.NOISE_TYPE, "test_stored_world_island_ground", IslandGround.CODEC);
			}
			if (RTFBuiltInRegistries.NOISE_TYPE.getKey(ReleaseWorldFixture.Ground.CODEC) == null) {
				RegistryUtil.register(RTFBuiltInRegistries.NOISE_TYPE, "test_release_world_ground", ReleaseWorldFixture.Ground.CODEC);
			}
			RTFBuiltInRegistries.NOISE_TYPE.freeze();
		}
		synchronized (RTFBuiltInRegistries.DOMAIN_TYPE) {
			if (RTFBuiltInRegistries.DOMAIN_TYPE.getKey(Domains.direct().codec()) == null) Domains.bootstrap();
			RTFBuiltInRegistries.DOMAIN_TYPE.freeze();
		}
	}
}
