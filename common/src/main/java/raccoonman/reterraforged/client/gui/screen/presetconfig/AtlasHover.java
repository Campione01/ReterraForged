package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.concurrent.CompletableFuture;

import org.jetbrains.annotations.Nullable;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.concurrent.ThreadPools;

/** One overlay texture per hovered Atlas. No terrain or base texture writes. The worker borrows only the scratch array. */
final class AtlasHover {
	private static final long INTERVAL = 33;
	private volatile long revision;
	private boolean painting, shown;
	private int width, height;
	private long started = -INTERVAL;
	@Nullable
	private ResourceKey<Biome> selection;
	@Nullable
	private AtlasHighlight mask;
	@Nullable
	private DynamicTexture texture;
	@Nullable
	private ResourceLocation id;
	@Nullable
	private int[] scratch;

	void clear() {
		if (this.mask != null) {
			this.revision++;
			this.mask = null;
			this.selection = null;
			this.shown = false;
		}
	}

	void close() {
		this.clear();
		if (this.id != null) Minecraft.getInstance().getTextureManager().release(this.id);
		this.texture = null;
		this.id = null;
		this.scratch = null;
	}

	void draw(GuiGraphics graphics, AtlasHighlight mask, ResourceKey<Biome> selected, int x, int y, int w, int h) {
		Minecraft minecraft = Minecraft.getInstance();
		int scale = WindowPixels.now().scale();
		int width = w * scale, height = h * scale;
		if (width != this.width || height != this.height) {
			this.close();
			this.width = width;
			this.height = height;
		}
		if (this.mask != mask || this.selection != selected) {
			this.clear();
			this.mask = mask;
			this.selection = selected;
		}
		long now = Util.getMillis();
		if (!this.painting && now - this.started >= INTERVAL) {
			this.started = now;
			this.painting = true;
			long revision = this.revision;
			if (this.scratch == null) this.scratch = new int[width * height];
			int[] buffer = this.scratch;
			CompletableFuture.supplyAsync(() -> mask.paint(buffer, width, height, scale, selected, now, () -> revision == this.revision), ThreadPools.BACKGROUND)
				.whenCompleteAsync((pixels, failure) -> {
					this.painting = false;
					if (revision != this.revision) return;
					if (failure != null) {
						RTFCommon.LOGGER.error("Could not highlight the selected biome", failure);
						this.shown = false;
						return;
					}
					this.upload(pixels);
					this.shown = true;
				}, minecraft);
		}
		if (!this.shown) return;
		RenderSystem.enableBlend();
		RenderSystem.defaultBlendFunc();
		graphics.blit(this.id, x, y, w, h, 0.0F, 0.0F, width, height, width, height);
	}

	private void upload(int[] pixels) {
		if (this.texture == null) {
			this.texture = new DynamicTexture(new NativeImage(this.width, this.height, false));
			this.id = Minecraft.getInstance().getTextureManager().register(RTFCommon.MOD_ID + "-atlas-" + Integer.toUnsignedString(System.identityHashCode(this)), this.texture);
		}
		NativeImage image = this.texture.getPixels();
		for (int y = 0; y < this.height; y++) {
			for (int x = 0; x < this.width; x++) image.setPixelRGBA(x, y, pixels[y * this.width + x]);
		}
		this.texture.upload();
	}
}
