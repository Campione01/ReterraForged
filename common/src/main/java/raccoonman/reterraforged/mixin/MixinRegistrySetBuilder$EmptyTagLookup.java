package raccoonman.reterraforged.mixin;

import net.minecraft.core.HolderOwner;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import raccoonman.reterraforged.platform.EmptyTagLookupAccess;

@Mixin(targets = "net.minecraft.core.RegistrySetBuilder$EmptyTagLookup")
public abstract class MixinRegistrySetBuilder$EmptyTagLookup<T> implements EmptyTagLookupAccess<T> {
    @Shadow @Final private HolderOwner<T> owner;

    @Override
    public HolderOwner<T> reterraforged$getOwner() {
        return this.owner;
    }
}
