package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Choice;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Exit;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Outcome;
import raccoonman.reterraforged.client.gui.screen.presetconfig.PresetExitGuard.Resolution;

/** D284: paging keeps edits in memory, Done saves without asking, every other way out asks when the preset has unsaved changes. */
class PresetExitGuardTest {

	@Test
	void pagingNeverAsksAndNeverSaves() {
		for (boolean dirty : new boolean[] { false, true }) {
			for (boolean builtin : new boolean[] { false, true }) {
				assertEquals(Outcome.PROCEED, PresetExitGuard.decide(Exit.PAGE, true, dirty, builtin), "paging, dirty=" + dirty + " builtin=" + builtin);
			}
		}
	}

	@Test
	void leavingWithUnsavedChangesAsks() {
		for (Exit exit : new Exit[] { Exit.BACK, Exit.CLOSE }) {
			assertEquals(Outcome.ASK, PresetExitGuard.decide(exit, true, true, false), exit + " with changes asks");
			assertEquals(Outcome.ASK, PresetExitGuard.decide(exit, true, true, true), exit + " with changes to a built-in preset asks too");
		}
	}

	@Test
	void leavingWithoutChangesGoesStraightOut() {
		for (Exit exit : new Exit[] { Exit.BACK, Exit.CLOSE }) {
			assertEquals(Outcome.PROCEED, PresetExitGuard.decide(exit, true, false, false), exit + " without changes");
			assertEquals(Outcome.PROCEED, PresetExitGuard.decide(exit, true, false, true), exit + " without changes, built-in");
		}
	}

	@Test
	void doneSavesChangesWithoutAsking() {
		assertEquals(Outcome.COMMIT, PresetExitGuard.decide(Exit.DONE, true, true, false), "Done with changes saves");
		assertEquals(Outcome.PROCEED, PresetExitGuard.decide(Exit.DONE, true, false, false), "Done without changes writes nothing");
		assertEquals(Outcome.PROCEED, PresetExitGuard.decide(Exit.DONE, true, true, true), "a built-in preset has no file to save");
	}

	@Test
	void outsideTheEditorNothingAsks() {
		for (Exit exit : Exit.values()) {
			assertEquals(Outcome.PROCEED, PresetExitGuard.decide(exit, false, true, false), "the preset list, " + exit);
		}
	}

	@Test
	void eachDialogChoiceHasItsOutcome() {
		assertEquals(Resolution.LEAVE, PresetExitGuard.resolve(Choice.SAVE, () -> true), "a saved preset leaves");
		assertEquals(Resolution.STAY, PresetExitGuard.resolve(Choice.SAVE, () -> false), "a failed save stays in the editor");
		AtomicBoolean asked = new AtomicBoolean();
		assertEquals(Resolution.LEAVE, PresetExitGuard.resolve(Choice.DISCARD, () -> asked.getAndSet(true)), "discard leaves");
		assertEquals(Resolution.STAY, PresetExitGuard.resolve(Choice.KEEP_EDITING, () -> asked.getAndSet(true)), "keep editing stays");
		assertFalse(asked.get(), "only Save writes the file");
	}
}
