package raccoonman.reterraforged.client.gui.screen.presetconfig.fluvial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;
import raccoonman.reterraforged.world.worldgen.TestContexts;
import raccoonman.reterraforged.world.worldgen.hydrology.landscape.world.FluvialOverlayUnavailableException;
import raccoonman.reterraforged.world.worldgen.hydrology.preparation.FluvialPreparationRefusedException;
import raccoonman.reterraforged.world.worldgen.hydrology.runtime.LandmassUnavailableException;

class FluvialFailureMessagesTest {
	@BeforeAll
	static void bootstrap() {
		TestContexts.bootstrapMinecraft();
	}

	private record Display(boolean refused, boolean memory, Component line, Component detail) {
		static Display read(Throwable failure) {
			return new Display(FluvialMessages.refused(failure), FluvialMessages.memoryFailure(failure),
				FluvialMessages.describe(failure, ""), FluvialMessages.detail(failure));
		}

		static Display memory(String kind) {
			String key = "reterraforged.gui.fluvial.memory." + kind;
			return new Display(true, true, Component.translatable(key), Component.translatable(key + ".detail"));
		}

		void check(Throwable failure, Display mutant) {
			assertEquals(this, read(failure));
			assertThrows(AssertionError.class, () -> assertEquals(this, mutant));
		}
	}

	@Test
	void heapHasLocalizedAdviceInsteadOfRawDiagnostics() {
		for (String message : new String[] { "Java heap space", "GC overhead limit exceeded" }) {
			var error = new OutOfMemoryError(message);
			var rawMutant = Display.read(new IOException(message));
			Display.memory("heap").check(error, rawMutant);
		}
	}

	@Test
	void directBuffersDoNotGetHeapAdvice() {
		for (String message : new String[] { "Direct buffer memory", "Cannot reserve 8192 bytes of direct buffer memory (allocated: 8192, limit: 8192)" }) {
			Display.memory("direct").check(new OutOfMemoryError(message), Display.read(new OutOfMemoryError("Java heap space")));
		}
	}

	@Test
	void nativeThreadLimitsDoNotGetHeapAdvice() {
		var error = new OutOfMemoryError("unable to create native thread: possibly out of memory or process/resource limits reached");
		Display.memory("thread").check(error, Display.read(new OutOfMemoryError("Java heap space")));
	}

	@Test
	void unknownMemoryErrorsDoNotAssumeHeapExhaustion() {
		for (var error : new OutOfMemoryError[] { new OutOfMemoryError("Metaspace"), new OutOfMemoryError() }) {
			Display.memory("other").check(error, Display.read(new OutOfMemoryError("Java heap space")));
		}
	}

	@Test
	void threeWrappersCannotHideTheCauseOrOverrideItWithTheirText() {
		var failure = new CompletionException(new ExecutionException(new IOException("Java heap space", new OutOfMemoryError("Direct buffer memory"))));
		var shallowMutant = Display.read(new CompletionException(failure.getMessage(), null));
		Display.memory("direct").check(failure, shallowMutant);
	}

	@Test
	void structuredRefusalsTakePrecedenceOverMemoryErrors() {
		var error = new OutOfMemoryError("Java heap space");
		var refusal = FluvialPreparationRefusedException.previewMemory(error);
		var message = Component.literal(refusal.getMessage());
		var memoryFirstMutant = Display.read(error);
		new Display(true, false, message, message).check(new CompletionException(refusal), memoryFirstMutant);

		var reason = FluvialOverlayUnavailableException.Reason.NOT_ENOUGH_MEMORY;
		var overlay = new FluvialOverlayUnavailableException(reason, "read failed", refusal);
		var unreadable = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_REFUSAL_UNREADABLE, Component.translatable(RTFTranslationKeys.enumValue(reason)));
		new Display(true, false, unreadable, unreadable).check(new CompletionException(overlay), memoryFirstMutant);
	}

	@Test
	void retainedTimeoutUsesLoadingTextInsteadOfAnError() {
		var timeout = new FluvialPreviewCoordinator.PreviewTimeout(false, true);
		var pending = Component.translatable("reterraforged.gui.fluvial.preview.pending");
		assertEquals(pending, FluvialMessages.previewNotice(timeout));
		assertThrows(AssertionError.class, () -> assertEquals(pending, FluvialMessages.describe(timeout, "")));
	}

	@Test
	void previewErrorsStayDistinctFromTimeoutsAndNestedMemoryErrors() {
		var error = new FluvialPreviewCoordinator.PreviewFailure(new IOException("frame"));
		var timeout = new FluvialPreviewCoordinator.PreviewTimeout(true, false);
		var failed = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PREVIEW_FAILED);
		var expired = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PREVIEW_TIMEOUT);
		new Display(false, false, failed, failed).check(error, Display.read(timeout));
		new Display(false, false, expired, expired).check(timeout, Display.read(error));
		Display.memory("direct").check(new FluvialPreviewCoordinator.PreviewFailure(new OutOfMemoryError("Direct buffer memory")), Display.read(error));
	}

	@Test
	void onlyAVerifiedPreviewFailureSaysTheResultIsKept() {
		var verified = new FluvialPreviewCoordinator.PreviewFailure(new IOException("frame"), true);
		var unverified = new FluvialPreviewCoordinator.PreviewFailure(new IOException("frame"), false);
		var failed = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PREVIEW_FAILED);
		var kept = Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_PREVIEW_FAILED_DETAIL);
		assertEquals(failed, FluvialMessages.describe(verified, ""));
		assertEquals(kept, FluvialMessages.detail(verified));
		assertEquals(failed, FluvialMessages.detail(unverified));
		assertEquals(true, FluvialMessages.hasDetail(verified));
		assertEquals(false, FluvialMessages.hasDetail(unverified));
		assertThrows(AssertionError.class, () -> assertEquals(kept, FluvialMessages.detail(unverified)));
	}

	@Test
	void anUntranslatedBudgetFailureKeepsItsMemoryCategory() {
		var failure = LandmassUnavailableException.memory("short", null);
		Display.memory("heap").check(new IOException(failure), Display.read(new LandmassUnavailableException("short")));
	}

	@Test
	void ordinaryExceptionsAreNotClassifiedByMessage() {
		var failure = new IllegalStateException("Java heap space");
		var literal = Component.literal(failure.getMessage());
		var messageOnlyMutant = Display.read(new OutOfMemoryError(failure.getMessage()));
		new Display(false, false, literal, literal).check(failure, messageOnlyMutant);
	}
}
