package raccoonman.reterraforged.platform;

import com.mojang.serialization.Codec;
import com.mojang.serialization.Lifecycle;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import raccoonman.reterraforged.RTFCommon;

/** Binds the common-source platform placeholder for offline worldgen tests only. */
public final class RegistryUtil {
    private RegistryUtil() {}

    public static <T> Registry<T> createRegistry(ResourceKey<Registry<T>> key) {
        return new MappedRegistry<>(key, Lifecycle.stable());
    }

    // Only the datapack gate's child JVM bootstraps RTF content; it unfreezes the vanilla registries around that call.
    public static <T> void register(Registry<T> registry, String name, T value) {
        Registry.register(registry, RTFCommon.location(name), value);
    }

    public static <T> void createDataRegistry(ResourceKey<Registry<T>> key, Codec<T> codec, boolean synced) {
    }
}
