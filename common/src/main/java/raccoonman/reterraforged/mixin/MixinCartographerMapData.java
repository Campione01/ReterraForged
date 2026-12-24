package raccoonman.reterraforged.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview;
import raccoonman.reterraforged.world.worldgen.structure.MapBiomePreview.PaintProgress;

@Mixin(MapItemSavedData.class)
abstract class MixinCartographerMapData extends SavedData implements PaintProgress {
	@Unique private static final String reterraforged$previewTag = "reterraforged:biome_preview_pixel";
	@Unique private int reterraforged$previewPixel = UNSTARTED;

	@Inject(method = "load", at = @At("RETURN"))
	private static void reterraforged$readPreview(CompoundTag tag, HolderLookup.Provider registries,
			CallbackInfoReturnable<MapItemSavedData> callback) {
		if (tag.contains(reterraforged$previewTag, Tag.TAG_INT)) {
			int pixel = tag.getInt(reterraforged$previewTag);
			if (pixel == COMPLETE || MapBiomePreview.isPendingPaint(pixel)) {
				((MixinCartographerMapData) (Object) callback.getReturnValue()).reterraforged$previewPixel = pixel;
			}
		}
	}

	@Inject(method = "save", at = @At("RETURN"))
	private void reterraforged$writePreview(CompoundTag tag, HolderLookup.Provider registries,
			CallbackInfoReturnable<CompoundTag> callback) {
		if (this.reterraforged$previewPixel == COMPLETE || MapBiomePreview.isPendingPaint(this.reterraforged$previewPixel)) {
			callback.getReturnValue().putInt(reterraforged$previewTag, this.reterraforged$previewPixel);
		}
	}

	@Override
	public int reterraforged$previewPixel() {
		return this.reterraforged$previewPixel;
	}

	@Override
	public void reterraforged$setPreviewPixel(int pixel) {
		if (this.reterraforged$previewPixel != pixel) {
			this.reterraforged$previewPixel = pixel;
			this.setDirty();
		}
	}
}
