package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.BooleanSupplier;

/**
 * What leaving the preset editor does with unsaved edits. Paging between editor pages keeps them in memory, Done saves them,
 * and every other way out asks first: save, discard or keep editing.
 */
final class PresetExitGuard {
	private PresetExitGuard() {
	}

	/** How the player leaves the page they are on. */
	enum Exit {
		/** ">>" or "<<" to another editor page. */
		PAGE,
		/** "<<" from the first editor page back to the preset list. */
		BACK,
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
	 * {@code editing}: an editor page is open; {@code dirty}: its preset differs from the saved copy; {@code builtin}: the preset has no
	 * file, so Done has nothing to save, but leaving still asks before the changes are dropped.
	 */
	static Outcome decide(Exit exit, boolean editing, boolean dirty, boolean builtin) {
		if (!editing) {
			return Outcome.PROCEED;
		}
		return switch (exit) {
			case PAGE -> Outcome.PROCEED;
			case DONE -> dirty && !builtin ? Outcome.COMMIT : Outcome.PROCEED;
			case BACK, CLOSE -> dirty ? Outcome.ASK : Outcome.PROCEED;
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
