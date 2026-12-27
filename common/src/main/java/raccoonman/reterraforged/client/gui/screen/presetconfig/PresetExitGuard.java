package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.BooleanSupplier;

/**
 * What leaving the preset being edited does with unsaved edits. Done saves them, and every other way out asks first: save, discard or keep
 * editing. The tabs keep them in memory and do not ask here.
 */
final class PresetExitGuard {
	private PresetExitGuard() {
	}

	/** How the player leaves the preset. */
	enum Exit {
		/** To another preset of the list. */
		SWITCH,
		/** Escape, Cancel or any other close of the screen. */
		CLOSE,
		/** Done, after its datapack was applied or published. */
		DONE
	}

	enum Outcome {
		/** Go on without writing anything. */
		PROCEED,
		/** Open the unsaved-changes dialog first. */
		ASK,
		/** Save the preset Done used, then go on. */
		COMMIT
	}

	/** The three buttons of the unsaved-changes dialog. */
	enum Choice {
		SAVE,
		DISCARD,
		KEEP_EDITING
	}

	enum Resolution {
		LEAVE,
		STAY
	}

	/**
	 * {@code editing}: a preset is open; {@code dirty}: its preset differs from the saved copy; {@code builtin}: the preset has no
	 * file, so Done has nothing to save, but leaving still asks before the changes are dropped.
	 */
	static Outcome decide(Exit exit, boolean editing, boolean dirty, boolean builtin) {
		if (!editing) {
			return Outcome.PROCEED;
		}
		return switch (exit) {
			case DONE -> dirty && !builtin ? Outcome.COMMIT : Outcome.PROCEED;
			case SWITCH, CLOSE -> dirty ? Outcome.ASK : Outcome.PROCEED;
		};
	}

	/** {@code saved}: whether Save wrote the file; it is consulted for Save only. */
	static Resolution resolve(Choice choice, BooleanSupplier saved) {
		return switch (choice) {
			case SAVE -> saved.getAsBoolean() ? Resolution.LEAVE : Resolution.STAY;
			case DISCARD -> Resolution.LEAVE;
			case KEEP_EDITING -> Resolution.STAY;
		};
	}
}
