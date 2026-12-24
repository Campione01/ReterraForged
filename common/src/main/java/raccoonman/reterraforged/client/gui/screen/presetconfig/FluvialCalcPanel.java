package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialCanvas;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialPanel;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialProgressBar;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialText;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiPalette.StatusTone;
import raccoonman.reterraforged.client.gui.fluvialui.FluvialUiSprites;
import raccoonman.reterraforged.client.gui.screen.presetconfig.FluvialProgressLayout.Tier;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreparationStage;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialPreviewState;
import raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial.FluvialProgressSnapshot;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationProgress.MemoryDecision;

/**
 * The REALISTIC computation's panel over a preview. While it runs, the 2D preview carries the water gauge and the 3D preview the four
 * stage groups and the run's settings, so the two never print the same lines; otherwise both name the state, and the 2D preview its
 * message. All text is full size and unshadowed; what a small preview leaves out is in the preview's hover text.
 */
final class FluvialCalcPanel {
	/** The mask lifts off a READY result in three steps of this length: 75%, 40%, then gone. */
	static final long REVEAL_STEP_MILLIS = 60L;
	private static final int[] REVEAL_ALPHA = {0xBF, 0x66};
	/** How tall the gauge's normal layout is, from the title band's top to the hint's last pixel. */
	static final int NORMAL_CONTENT = 150;
	private static final int GLYPH = 9;
	private static final int ROW = 17;
	private static final int NARROW_ROW = 13;

	private FluvialCalcPanel() {
	}

	enum Side {
		/** The 2D preview: the gauge, or the state and its message. */
		GAUGE,
		/** The 3D preview: the stage groups and the run's settings, or the state. */
		STAGES
	}

	/** The settings of the run, as the stage side lists them. */
	record Run(String quality, int age, boolean fast, long seed, int evolutionSeed) {
		String shape() {
			return tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN_SHAPE_VALUE, this.age, this.fast ? CommonComponents.OPTION_ON : CommonComponents.OPTION_OFF);
		}

		String seeds() {
			return tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN_SEED_VALUE, this.seed, this.evolutionSeed);
		}
	}

	/**
	 * What one pass shows; {@code refused} marks a failure that is a refusal (memory, no land, ...), not an error, and
	 * {@code hasResult} that the footer action reads Recalculate rather than Start Calculation.
	 */
	record View(FluvialPreviewState state, boolean refused, FluvialProgressSnapshot progress, @Nullable String message, @Nullable Run run,
		Locale locale, boolean hasResult, boolean previewFailed) {
		View {
			// The service has finished, but the editor still has to open the repository and draw both previews.
			if (state == FluvialPreviewState.COMPUTING && progress.stage() == FluvialPreparationStage.READY) {
				state = FluvialPreviewState.PUBLISHING;
			}
		}

		View(FluvialPreviewState state, boolean refused, FluvialProgressSnapshot progress, @Nullable String message, @Nullable Run run, Locale locale, boolean hasResult) {
			this(state, refused, progress, message, run, locale, hasResult, false);
		}

		View(FluvialPreviewState state, boolean refused, FluvialProgressSnapshot progress, @Nullable String message, @Nullable Run run, Locale locale) {
			this(state, refused, progress, message, run, locale, false);
		}

		FluvialProgressText text() {
			return FluvialProgressText.of(this.progress, this.state == FluvialPreviewState.PUBLISHING);
		}

		StatusTone tone() {
			return FluvialCalcPanel.tone(this.state, this.refused);
		}

		/** Whether the run is going on without the rest of its memory reserved; only a running calculation says so. */
		boolean memoryOnDemand() {
			return this.state == FluvialPreviewState.COMPUTING && this.progress.memoryDecision() == MemoryDecision.ON_DEMAND;
		}
	}

	static StatusTone tone(FluvialPreviewState state, boolean refused) {
		return switch (state) {
			case COMPUTING, PUBLISHING, CANCELLING -> StatusTone.COMPUTING;
			case READY -> StatusTone.READY;
			case STALE -> StatusTone.STALE;
			case FAILED -> refused ? StatusTone.REFUSED : StatusTone.FAILED;
			case NO_RESULT, CANCELLED -> StatusTone.IDLE;
		};
	}

	/** Publishing runs in clear green water, cancelling in still amber silt. */
	static FluvialProgressBar.Mode mode(FluvialPreviewState state) {
		return switch (state) {
			case PUBLISHING -> FluvialProgressBar.Mode.PUBLISHING;
			case CANCELLING -> FluvialProgressBar.Mode.CANCELLING;
			default -> FluvialProgressBar.Mode.WATER;
		};
	}

	static String title(FluvialPreviewState state, boolean refused) {
		return state == FluvialPreviewState.FAILED && refused ? tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REFUSED) : tr(RTFTranslationKeys.fluvialStatus(state));
	}

	/** The state in a word or two, for narrow panels and the badge on the other pages. */
	static String shortTitle(FluvialPreviewState state, boolean refused) {
		return switch (state) {
			case COMPUTING -> tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_COMPUTING);
			case PUBLISHING -> tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_PUBLISHING);
			case CANCELLING -> tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_CANCELLING);
			case STALE -> tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_STALE_SHORT);
			case NO_RESULT -> tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_NOT_RUN);
			case CANCELLED -> tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_CANCELLED);
			case FAILED -> tr(refused ? RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_REFUSED : RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_FAILED);
			default -> title(state, refused);
		};
	}

	static String failureTitleKey(boolean previewFailed, boolean refused) {
		if (previewFailed) return RTFTranslationKeys.GUI_FLUVIAL_PANEL_SHORT_PREVIEW_FAILED;
		return refused ? RTFTranslationKeys.GUI_FLUVIAL_PANEL_REFUSED : RTFTranslationKeys.fluvialStatus(FluvialPreviewState.FAILED);
	}

	private static String title(View view, boolean brief) {
		if (view.previewFailed()) return tr(failureTitleKey(true, view.refused()));
		return brief ? shortTitle(view.state(), view.refused()) : title(view.state(), view.refused());
	}

	/** The badge in a preview's corner on the other settings pages: the short state, with the overall percentage while busy. */
	static String badge(View view) {
		String name = title(view, true);
		return view.state().busy() ? name + " " + FluvialProgressText.percent(view.progress().totalProgress()) + "%" : name;
	}

	/** Everything the panel can say, one line each, for the hover text. */
	static String details(View view) {
		List<String> lines = new ArrayList<>();
		lines.add(title(view, false));
		if (view.state().busy()) {
			FluvialProgressText text = view.text();
			if (view.progress().islandIndex() > 0) lines.add(text.island().getString());
			lines.add(text.stage().getString());
			lines.add(text.time().getString());
			if (view.state() == FluvialPreviewState.COMPUTING) {
				switch (view.progress().memoryDecision()) {
					case GUARANTEED -> lines.add(tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_MEMORY_RESERVED));
					case ON_DEMAND -> lines.add(tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_MEMORY_NOT_RESERVED));
					case UNKNOWN -> {
					}
				}
			}
			Run run = view.run();
			if (run != null) {
				lines.add(tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN_QUALITY) + " " + run.quality());
				lines.add(tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN_SHAPE) + " " + run.shape());
				lines.add(tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN_SEED) + " " + run.seeds());
			}
		} else if (view.message() != null) {
			lines.add(FluvialText.keepUnits(view.message()));
		}
		return String.join("\n", lines);
	}

	/**
	 * The hover text a preview carries after drawing the panel: the full details when the panel left text out, and always on the
	 * gauge of a running calculation that knows its memory decision, because the reserved memory is explained only there.
	 */
	@Nullable
	static String hover(View view, Side side, boolean omitted) {
		boolean memoryKnown = side == Side.GAUGE && view.state() == FluvialPreviewState.COMPUTING && view.progress().memoryDecision() != MemoryDecision.UNKNOWN;
		return omitted || memoryKnown ? details(view) : null;
	}

	/** The mask's opacity at this time since a READY result came in, 0 once it has lifted. */
	static int revealAlpha(long sinceMillis) {
		int step = (int) Math.max(0L, sinceMillis / REVEAL_STEP_MILLIS);
		return step < REVEAL_ALPHA.length ? REVEAL_ALPHA[step] : 0;
	}

	/** Draws the panel over (x, y, width, height); returns whether it left text out, which the preview then offers on hover. */
	static boolean draw(FluvialCanvas canvas, View view, Side side, int x, int y, int width, int height, boolean hasUnderlay,
		FluvialProgressBar.Smooth smooth, long nowMillis) {
		FluvialPanel.drawOverlay(canvas, x, y, width, height, hasUnderlay, view.tone());
		Tier tier = FluvialProgressLayout.tier(width, height);
		if (!view.state().busy()) {
			return status(canvas, view, side, tier, x, y, width, height, nowMillis);
		}
		FluvialProgressText text = view.text();
		// Cancelling stands still: the water and the running icon alike.
		long iconMillis = view.state() == FluvialPreviewState.CANCELLING ? 0L : nowMillis;
		return side == Side.GAUGE ? gauge(canvas, view, text, tier, x, y, width, height, smooth, nowMillis, iconMillis)
			: stages(canvas, view, text, tier, x, y, width, height, iconMillis);
	}

	private static boolean gauge(FluvialCanvas canvas, View view, FluvialProgressText text, Tier tier, int x, int y, int width, int height,
		FluvialProgressBar.Smooth smooth, long nowMillis, long iconMillis) {
		StatusTone tone = view.tone();
		int barWidth = FluvialProgressBar.width(width);
		int left = x + (width - barWidth) / 2;
		int right = left + barWidth;
		int limit = y + height - 3;
		int filled = smooth.at(FluvialProgressBar.filled(barWidth, view.progress().totalProgress()), nowMillis);
		FluvialProgressBar.Mode mode = mode(view.state());
		String stage = text.stageAlone().getString();
		if (tier == Tier.NORMAL) {
			int top = y + Math.max(8, (height - NORMAL_CONTENT) / 2);
			boolean omitted = band(canvas, tone, left, top, barWidth, tier.band, title(view.state(), false), shortTitle(view.state(), false), text.percent(),
				iconMillis);
			String position = text.stagePosition().getString();
			// A stage name too long to share its line with the position leaves the position to the island's line, which is short.
			boolean shared = canvas.width(stage) + 6 + canvas.width(position) <= barWidth;
			int positionLeft = FluvialText.drawRight(canvas, position, right, shared ? top + 38 : top + 24, barWidth / 2, FluvialUiPalette.TEXT_MUTED);
			omitted |= line(canvas, text.island().getString(), left, top + 24, (shared ? right : positionLeft - 6) - left, FluvialUiPalette.TEXT_SECONDARY, limit);
			omitted |= line(canvas, stage, left, top + 38, (shared ? positionLeft - 6 : right) - left, tone.accent, limit);
			FluvialProgressBar.draw(canvas, left, top + 54, barWidth, tier.bar, mode, filled, FluvialProgressText.GROUP_MARKS, text.group(), nowMillis);
			omitted |= groupNames(canvas, text.group(), tone, left, top + 68, barWidth, limit);
			omitted |= timeWell(canvas, text, left, top + 88, barWidth, limit);
			if (view.state() == FluvialPreviewState.COMPUTING && top + 138 + GLYPH <= limit) {
				if (view.memoryOnDemand()) {
					// The warning takes the cancel hint's line; the full sentence is in the hover text.
					FluvialText.drawCentered(canvas, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_MEMORY_MAY_STOP), left + barWidth / 2, top + 138, barWidth,
						StatusTone.STALE.accent);
					omitted = true;
				} else {
					omitted |= FluvialText.drawCentered(canvas, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_CANCEL_HINT), left + barWidth / 2, top + 138, barWidth,
						FluvialUiPalette.TEXT_MUTED);
				}
			}
			return omitted;
		}
		// The smaller tiers keep the state, the gauge, the stage, the percentage and the time left, and point to the rest.
		String title = shortTitle(view.state(), false);
		if (!text.compactIsland().isEmpty()) {
			// Keep the complete fraction after the icon and the band's two margins.
			title = FluvialText.fit(canvas::width, title, barWidth - 22 - canvas.width(text.compactIsland())) + text.compactIsland();
		}
		boolean compact = tier == Tier.COMPACT;
		boolean warn = view.memoryOnDemand();
		List<String> hover = FluvialText.wrap(canvas::width, tr(warn ? RTFTranslationKeys.GUI_FLUVIAL_PANEL_MEMORY_MAY_STOP : RTFTranslationKeys.GUI_FLUVIAL_PANEL_HOVER),
			barWidth, 2, view.locale()).lines();
		int bar = compact ? 38 : 20;
		int stageY = compact ? 24 : 46;
		int numbers = compact ? 52 : 34;
		int hoverY = compact ? 64 : 58;
		int content = hoverY + hover.size() * FluvialText.LINE - 2;
		int top = y + Math.max(4, (height - content) / 2);
		band(canvas, tone, left, top, barWidth, tier.band, title, null, null, iconMillis);
		line(canvas, stage, left, top + stageY, barWidth, tone.accent, limit);
		FluvialProgressBar.draw(canvas, left, top + bar, barWidth, tier.bar, mode, filled, FluvialProgressText.GROUP_MARKS, text.group(), nowMillis);
		if (top + numbers + GLYPH <= limit) {
			int percentRight = left + canvas.text(text.percent(), left, top + numbers, tone.badgeText);
			if (view.state() != FluvialPreviewState.PUBLISHING) {
				String time = text.countdown() ? tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING_SHORT, text.remaining().getString())
					: text.remaining().getString();
				FluvialText.drawRight(canvas, time, right, top + numbers, right - percentRight - 6, FluvialUiPalette.TEXT_SECONDARY);
			}
		}
		for (int i = 0; i < hover.size(); i++) {
			line(canvas, hover.get(i), left, top + hoverY + i * FluvialText.LINE, barWidth, warn ? StatusTone.STALE.accent : FluvialUiPalette.TEXT_MUTED, limit);
		}
		return true;
	}

	// The four group names under the gauge, each centred on its quarter: passed green, current in the state's colour, the rest muted.
	private static boolean groupNames(FluvialCanvas canvas, int group, StatusTone tone, int left, int y, int width, int limit) {
		if (y + GLYPH > limit) return true;
		int inner = width - 4;
		int room = inner / FluvialProgressText.GROUPS - 2;
		boolean cut = false;
		for (int g = 0; g < FluvialProgressText.GROUPS; g++) {
			int center = left + 2 + (int) Math.round(inner * (g + 0.5D) / FluvialProgressText.GROUPS);
			cut |= FluvialText.drawCentered(canvas, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_GROUP_PREFIX + g), center, y, room, groupColor(g, group, tone));
		}
		return cut;
	}

	private static int groupColor(int g, int group, StatusTone tone) {
		return g < group ? StatusTone.READY.accent : g == group ? tone.accent : FluvialUiPalette.TEXT_MUTED;
	}

	// Elapsed and remaining in two fixed columns of a recessed box, so the numbers do not shift as they change.
	private static boolean timeWell(FluvialCanvas canvas, FluvialProgressText text, int left, int y, int width, int limit) {
		if (y + 28 > limit) return true;
		FluvialPanel.drawWell(canvas, left, y, width, 28);
		int half = width / 2;
		canvas.fill(left + half, y + 5, left + half + 1, y + 23, FluvialUiPalette.RULE);
		int column = half - 10;
		boolean cut = line(canvas, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_ELAPSED), left + 7, y + 5, column, FluvialUiPalette.TEXT_MUTED, limit);
		cut |= line(canvas, text.elapsed(), left + 7, y + 15, column, FluvialUiPalette.TEXT_PRIMARY, limit);
		cut |= line(canvas, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_REMAINING), left + half + 7, y + 5, column, FluvialUiPalette.TEXT_MUTED, limit);
		cut |= line(canvas, text.remaining().getString(), left + half + 7, y + 15, column, StatusTone.COMPUTING.accent, limit);
		return cut;
	}

	private static boolean stages(FluvialCanvas canvas, View view, FluvialProgressText text, Tier tier, int x, int y, int width, int height,
		long nowMillis) {
		StatusTone tone = view.tone();
		int pad = FluvialProgressBar.pad(width);
		int left = x + pad;
		int right = x + width - pad;
		int limit = y + height - 3;
		String percent = FluvialProgressText.percent(view.progress().stageProgress()) + "%";
		if (tier != Tier.NORMAL) {
			List<String> hover = FluvialText.wrap(canvas::width, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_HOVER), right - left, 2, view.locale()).lines();
			int hoverY = FluvialProgressText.GROUPS * NARROW_ROW + 3;
			int top = y + Math.max(4, (height - (hoverY + hover.size() * FluvialText.LINE - 2)) / 2);
			for (int g = 0; g < FluvialProgressText.GROUPS; g++) {
				int rowTop = top + g * NARROW_ROW;
				if (rowTop + GLYPH > limit) break;
				marker(canvas, g, text.group(), tone, left, rowTop, nowMillis);
				int statusLeft = g == text.group() ? FluvialText.drawRight(canvas, percent, right, rowTop, right - left, tone.badgeText) : right;
				FluvialText.drawLine(canvas, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_GROUP_PREFIX + g), left + 11, rowTop, statusLeft - 4 - (left + 11),
					groupColor(g, text.group(), tone));
			}
			for (int i = 0; i < hover.size(); i++) {
				line(canvas, hover.get(i), left, top + hoverY + i * FluvialText.LINE, right - left, FluvialUiPalette.TEXT_MUTED, limit);
			}
			return true;
		}
		int top = y + Math.max(6, (height - 158) / 2);
		boolean omitted = line(canvas, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_STAGES), left, top + 2, right - left, FluvialUiPalette.TEXT_SECTION, limit);
		canvas.fill(left, top + 13, right, top + 14, FluvialUiPalette.RULE);
		for (int g = 0; g < FluvialProgressText.GROUPS; g++) {
			int rowTop = top + 18 + g * ROW;
			boolean current = g == text.group();
			if (current) {
				canvas.fill(left - 2, rowTop, right + 2, rowTop + 16, tone.badgeBackground);
				canvas.fill(left - 2, rowTop, left, rowTop + 16, tone.accent);
			}
			marker(canvas, g, text.group(), tone, left + 3, rowTop + 4, nowMillis);
			int color = current ? tone.badgeText : groupColor(g, text.group(), tone);
			String status = g < text.group() ? tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_DONE) : current ? percent : "";
			int statusLeft = status.isEmpty() ? right : FluvialText.drawRight(canvas, status, right - 3, rowTop + 4, right - left, color) - 4;
			String name = (g + 1) + ". " + tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_GROUP_NAME_PREFIX + g);
			omitted |= line(canvas, name, left + 14, rowTop + 4, statusLeft - (left + 14), color, limit);
		}
		Run run = view.run();
		int card = top + 94;
		if (run != null && card + 58 <= limit) {
			FluvialPanel.drawWell(canvas, left, card, right - left, 58);
			omitted |= line(canvas, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN), left + 6, card + 6, right - left - 12, FluvialUiPalette.TEXT_SECTION, limit);
			String[] labels = {tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN_QUALITY), tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN_SHAPE),
				tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_RUN_SEED)};
			String[] values = {run.quality(), run.shape(), run.seeds()};
			int labelWidth = 0;
			for (String label : labels) labelWidth = Math.max(labelWidth, canvas.width(label));
			int valueX = left + 6 + labelWidth + 6;
			for (int i = 0; i < labels.length; i++) {
				int rowY = card + 20 + i * FluvialText.LINE;
				canvas.text(labels[i], left + 6, rowY, FluvialUiPalette.TEXT_MUTED);
				omitted |= line(canvas, values[i], valueX, rowY, right - 4 - valueX, FluvialUiPalette.TEXT_SECONDARY, limit);
			}
		} else if (run != null) {
			omitted = true;
		}
		return omitted;
	}

	// A group's mark, 7 x 7 (the running icon 8 x 8): a ticked box once passed, the state's icon while current, a dot while waiting.
	private static void marker(FluvialCanvas canvas, int g, int group, StatusTone tone, int x, int y, long nowMillis) {
		if (g < group) {
			canvas.fill(x, y, x + 7, y + 7, StatusTone.READY.badgeBackground);
			int tick = StatusTone.READY.accent;
			canvas.fill(x + 1, y + 3, x + 2, y + 5, tick);
			canvas.fill(x + 2, y + 4, x + 3, y + 6, tick);
			canvas.fill(x + 3, y + 3, x + 4, y + 5, tick);
			canvas.fill(x + 4, y + 2, x + 5, y + 4, tick);
			canvas.fill(x + 5, y + 1, x + 6, y + 3, tick);
		} else if (g == group) {
			FluvialUiSprites.drawIcon(canvas, tone, x, y, nowMillis);
		} else {
			canvas.fill(x + 2, y + 2, x + 5, y + 5, FluvialUiPalette.BEVEL_LIGHT);
		}
	}

	// Not running: the state's band and, on the 2D side, its message or what to do next, wrapped left-aligned.
	private static boolean status(FluvialCanvas canvas, View view, Side side, Tier tier, int x, int y, int width, int height, long nowMillis) {
		StatusTone tone = view.tone();
		int pad = FluvialProgressBar.pad(width);
		int left = x + pad;
		int bandWidth = width - 2 * pad;
		String title = title(view, tier != Tier.NORMAL);
		String body = side == Side.STAGES ? null : view.message();
		boolean hint = false;
		if (side == Side.GAUGE && body == null && (view.state() == FluvialPreviewState.NO_RESULT || view.state() == FluvialPreviewState.CANCELLED)) {
			body = tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_IDLE_HINT, FluvialStartLabel.of(view.state(), view.hasResult()));
			hint = true;
		}
		boolean omitted = false;
		List<String> lines = List.of();
		int hoverLine = -1;
		if (body != null) {
			int maxLines = Math.max(1, (height - 2 * pad - tier.band - 8) / FluvialText.LINE);
			FluvialText.Wrapped wrapped = FluvialText.wrap(canvas::width, body, bandWidth, maxLines, view.locale());
			lines = wrapped.lines();
			if (wrapped.truncated()) {
				// Room for one line fewer of the message, and a last line that says where the rest is.
				List<String> kept = new ArrayList<>(FluvialText.wrap(canvas::width, body, bandWidth, maxLines - 1, view.locale()).lines());
				hoverLine = kept.size();
				kept.add(FluvialText.fit(canvas::width, tr(RTFTranslationKeys.GUI_FLUVIAL_PANEL_HOVER), bandWidth));
				lines = kept;
				omitted = true;
			}
		}
		int content = tier.band + (lines.isEmpty() ? 0 : 8 + lines.size() * FluvialText.LINE - 2);
		int top = y + Math.max(pad, (height - content) / 2);
		omitted |= band(canvas, tone, left, top, bandWidth, tier.band, title, tier == Tier.NORMAL ? title(view, true) : null, null,
			nowMillis);
		for (int i = 0; i < lines.size(); i++) {
			int color = i == hoverLine || hint ? FluvialUiPalette.TEXT_MUTED : FluvialUiPalette.TEXT_SECONDARY;
			canvas.text(lines.get(i), left, top + tier.band + 8 + i * FluvialText.LINE, color);
		}
		return omitted;
	}

	/**
	 * The state's title band: its dark ground, 2 px accent bar, icon, title and, while running, the overall percentage on the right. A
	 * title too long for the band gives way to {@code shortTitle} whole rather than being cut; the long one is then in the hover text.
	 */
	private static boolean band(FluvialCanvas canvas, StatusTone tone, int x, int y, int width, int height, String title, @Nullable String shortTitle,
		@Nullable String percent, long nowMillis) {
		canvas.fill(x, y, x + width, y + height, tone.badgeBackground);
		canvas.fill(x, y, x + 2, y + height, tone.accent);
		FluvialUiSprites.drawIcon(canvas, tone, x + 6, y + (height - FluvialUiSprites.ICON) / 2, nowMillis);
		int textY = y + (height - 8) / 2;
		int titleRight = x + width - 5;
		if (percent != null) {
			titleRight = FluvialText.drawRight(canvas, percent, titleRight, textY, width, tone.badgeText) - 6;
		}
		int room = titleRight - (x + 17);
		if (shortTitle != null && canvas.width(title) > room) {
			FluvialText.drawLine(canvas, shortTitle, x + 17, textY, room, FluvialUiPalette.TEXT_PRIMARY);
			return true;
		}
		return FluvialText.drawLine(canvas, title, x + 17, textY, room, FluvialUiPalette.TEXT_PRIMARY);
	}

	private static boolean line(FluvialCanvas canvas, String text, int x, int y, int maxWidth, int color, int limit) {
		if (y + GLYPH > limit) return true;
		return FluvialText.drawLine(canvas, text, x, y, maxWidth, color);
	}

	private static String tr(String key, Object... args) {
		return Component.translatable(key, args).getString();
	}
}
