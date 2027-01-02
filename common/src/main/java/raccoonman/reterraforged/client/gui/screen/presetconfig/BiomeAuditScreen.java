package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import com.mojang.blaze3d.systems.RenderSystem;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.RTFCommon;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.Toasts;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BiomeAuditView.Counts;
import raccoonman.reterraforged.client.gui.screen.presetconfig.BiomeAuditView.Filter;
import raccoonman.reterraforged.client.gui.screen.presetconfig.EditorLayout.Span;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Phase;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetAudit.Snapshot;

/** Every biome there is, by its mod, and whether a world of the edited preset has it. The search goes on while the player looks at the map. */
final class BiomeAuditScreen extends Screen {
	private static final int TITLE_Y = 8;
	private static final int TEXT = 0xFFFFFF;
	private static final int QUIET = 0xA0A0A0;
	private static final int FAILURE = 0xE07A68;
	private static final int BAR_HEIGHT = 5;
	private static final String FILE_SUFFIX = " biomes.txt";

	private final PresetConfigScreen editor;
	private final PresetAudit audit;
	private final BiomeAuditView view;
	private BiomeAuditLayout layout;
	private BiomeAuditList list;
	private CycleButton<Filter> filter;
	private Button stop;
	private Button export;

	BiomeAuditScreen(PresetConfigScreen editor, PresetAudit audit, BiomeAuditView view) {
		super(Component.translatable(RTFTranslationKeys.GUI_AUDIT_TITLE));
		this.editor = editor;
		this.audit = audit;
		this.view = view;
	}

	@Override
	protected void init() {
		// A window of another size makes the list anew.
		if (this.list != null) this.view.scroll = this.list.getScrollAmount();
		this.layout = BiomeAuditLayout.of(this.width, this.height);
		Span[] toolbar = this.layout.toolbar();
		var search = new EditBox(this.font, 0, 0, 1, EditorLayout.CONTROL_HEIGHT, Component.translatable(RTFTranslationKeys.GUI_AUDIT_SEARCH_HINT));
		search.setHint(Component.translatable(RTFTranslationKeys.GUI_AUDIT_SEARCH_HINT).withStyle(ChatFormatting.DARK_GRAY));
		search.setValue(this.view.typed());
		search.setResponder(text -> {
			this.view.search(text);
			this.showFromTheTop();
		});
		this.filter = CycleButton.<Filter>builder(Filter::label).withValues(Filter.values()).withInitialValue(this.view.filter())
			.create(0, 0, 1, EditorLayout.CONTROL_HEIGHT, Component.translatable(RTFTranslationKeys.GUI_AUDIT_FILTER), (button, chosen) -> {
				this.view.filter(chosen);
				this.fitFilterLabel();
				this.showFromTheTop();
			});
		this.stop = Button.builder(CommonComponents.EMPTY, button -> this.stopOrRestart()).build();
		this.export = Button.builder(Component.translatable(RTFTranslationKeys.GUI_AUDIT_EXPORT), button -> this.export()).build();
		AbstractWidget[] controls = { search, this.filter, this.stop, this.export };
		for (int i = 0; i < controls.length; i++) {
			controls[i].setRectangle(toolbar[i].width(), EditorLayout.CONTROL_HEIGHT, toolbar[i].x(), this.layout.toolbarY());
			this.addRenderableWidget(controls[i]);
		}
		this.fitFilterLabel();
		this.list = this.addRenderableWidget(new BiomeAuditList(this.minecraft, this.layout, this.view, this::showLines, this::locate));
		this.addRenderableWidget(Button.builder(Component.translatable(RTFTranslationKeys.GUI_AUDIT_BACK), button -> this.onClose())
			.bounds(this.layout.back().x(), this.layout.backY(), this.layout.back().width(), EditorLayout.CONTROL_HEIGHT).build());
		this.update(this.snapshot());
		// The list is a new one, also where the results are the same.
		this.showLines();
		this.list.setScrollAmount(this.view.scroll);
	}

	// A narrow button shows the filter alone, and the full label on hover.
	private void fitFilterLabel() {
		Component value = this.filter.getValue().label();
		Component full = CommonComponents.optionNameValue(Component.translatable(RTFTranslationKeys.GUI_AUDIT_FILTER), value);
		var fit = FittedCycleLabel.fit(full.getString(), value.getString(), this.filter.getWidth(), this.font::width);
		this.filter.setMessage(Component.literal(fit.shown()));
		this.filter.setTooltip(fit.shortened() ? Tooltip.create(full) : null);
	}

	/** Starts where there is no result for the preset as it is now. */
	private Snapshot snapshot() {
		Snapshot snapshot = this.audit.snapshot();
		if (snapshot.phase() != Phase.IDLE) return snapshot;
		this.audit.start();
		return this.audit.snapshot();
	}

	private static boolean running(Phase phase) {
		return phase == Phase.READING || phase == Phase.SEARCHING;
	}

	private void update(Snapshot snapshot) {
		if (this.view.update(snapshot)) this.showLines();
		this.stop.setMessage(Component.translatable(running(snapshot.phase()) ? RTFTranslationKeys.GUI_AUDIT_STOP : RTFTranslationKeys.GUI_AUDIT_RESTART));
		this.export.active = !snapshot.rows().isEmpty();
	}

	private void showLines() {
		this.list.show(this.view.lines());
	}

	private void showFromTheTop() {
		this.showLines();
		this.list.setScrollAmount(0.0D);
	}

	private void stopOrRestart() {
		if (running(this.audit.snapshot().phase())) this.audit.stop();
		else this.audit.restart();
	}

	private void locate(BlockPos place) {
		this.onClose();
		this.editor.preview().jump(place.getX(), place.getZ());
	}

	@Override
	public void onClose() {
		this.view.scroll = this.list.getScrollAmount();
		this.editor.reshow();
	}

	private void export() {
		Path file = PresetLibrary.EXPORT_PATH.resolve(this.editor.editedEntry().getName().getString() + FILE_SUFFIX);
		try {
			Files.createDirectories(file.getParent());
			Files.writeString(file, this.audit.exportText(), StandardCharsets.UTF_8);
		} catch (IOException | RuntimeException failure) {
			RTFCommon.LOGGER.error("Could not write the biome check to {}", file, failure);
			Toasts.notify(RTFTranslationKeys.GUI_AUDIT_TITLE, PresetConfigScreen.saveReason(failure), SystemToastId.PACK_LOAD_FAILURE, StatusTone.FAILED);
			return;
		}
		Toasts.notify(RTFTranslationKeys.GUI_AUDIT_TITLE, Component.literal(file.toString()), SystemToastId.PERIODIC_NOTIFICATION, StatusTone.READY);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTicks) {
		Snapshot snapshot = this.snapshot();
		this.update(snapshot);
		super.render(graphics, mouseX, mouseY, partialTicks);
		graphics.drawCenteredString(this.font, this.title, this.width / 2, TITLE_Y, TEXT);
		RenderSystem.enableBlend();
		graphics.blit(Screen.HEADER_SEPARATOR, 0, BiomeAuditLayout.HEADER_HEIGHT, 0.0F, 0.0F, this.width, 2, 32, 2);
		graphics.blit(Screen.FOOTER_SEPARATOR, 0, this.layout.footerY(), 0.0F, 0.0F, this.width, 2, 32, 2);
		RenderSystem.disableBlend();
		this.renderStatus(graphics, this.font, snapshot);
		if (this.list.children().isEmpty() && !snapshot.rows().isEmpty()) {
			graphics.drawCenteredString(this.font, Component.translatable(RTFTranslationKeys.GUI_AUDIT_EMPTY), this.width / 2, this.layout.listY() + this.layout.listHeight() / 2 - 4, QUIET);
		}
	}

	private void renderStatus(GuiGraphics graphics, Font font, Snapshot snapshot) {
		boolean running = running(snapshot.phase());
		Span bar = this.layout.bar();
		int room = (running ? bar.x() - EditorLayout.CONTROL_GAP : bar.right()) - this.layout.statusX();
		String text = FluvialText.fit(font::width, status(snapshot, this.view.counts()).getString(), room);
		graphics.drawString(font, text, this.layout.statusX(), this.layout.statusY(), snapshot.phase() == Phase.FAILED ? FAILURE : QUIET);
		if (!running) return;
		// It ends when everything is found or the time is over, whichever comes first.
		double done = Math.clamp(Math.max(snapshot.elapsedMillis() * 1_000_000.0D / AuditSweep.LIMIT, this.view.foundShare()), 0.0D, 1.0D);
		PreviewComputeOverlay.drawPlain(graphics, new PreviewComputeOverlay.Bar(PreviewComputeOverlay.BarColor.BLUE, bar.x(), this.layout.barY(), bar.width(), (int) (bar.width() * done)));
	}

	static Component status(Snapshot snapshot, Counts counts) {
		if (snapshot.needsResult()) {
			return Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, Component.translatable(RTFTranslationKeys.GUI_BUTTON_START_FLUVIAL));
		}
		String found = BiomeAuditList.number(counts.found());
		// A search that ran out of time has not looked everywhere.
		return switch (snapshot.timedOut() ? Phase.STOPPED : snapshot.phase()) {
			case IDLE, READING, SEARCHING -> Component.translatable(RTFTranslationKeys.GUI_AUDIT_STATUS_SCANNING, BiomeAuditList.number(snapshot.radius()), found, BiomeAuditList.number(counts.all()),
				snapshot.elapsedMillis() / 1000L);
			case STOPPED -> Component.translatable(RTFTranslationKeys.GUI_AUDIT_STATUS_STOPPED, found, BiomeAuditList.number(counts.never()), BiomeAuditList.number(counts.missing()));
			case FINISHED -> Component.translatable(RTFTranslationKeys.GUI_AUDIT_STATUS_DONE, found, BiomeAuditList.number(counts.never()), BiomeAuditList.number(counts.missing()));
			case FAILED -> Component.translatable(RTFTranslationKeys.GUI_AUDIT_STATUS_FAILED);
		};
	}

	@Override
	protected void renderMenuBackground(GuiGraphics graphics) {
		graphics.blit(CreateWorldScreen.TAB_HEADER_BACKGROUND, 0, 0, 0.0F, 0.0F, this.width, BiomeAuditLayout.HEADER_HEIGHT, 16, 16);
		this.renderMenuBackground(graphics, 0, BiomeAuditLayout.HEADER_HEIGHT, this.width, this.height);
	}
}
