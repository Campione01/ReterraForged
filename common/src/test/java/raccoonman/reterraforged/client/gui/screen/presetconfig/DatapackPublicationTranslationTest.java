package raccoonman.reterraforged.client.gui.screen.presetconfig;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

class DatapackPublicationTranslationTest {
	@Test
	void missingReadyUsesTheExistingTranslationWithoutPublishing(@TempDir Path root) throws Exception {
		var host = new RealisticPublicationTest.FakeHost(root);
		var publication = new RealisticPublication(Runnable::run, Runnable::run);
		publication.publish(host, null, 42L);
		assertTrue(host.notReady);
		assertEquals(0, host.presetWrites);
		var transaction = publication.transaction();
		assertEquals(DatapackPublicationTransaction.State.FAILED, transaction.state());
		assertEquals("REALISTIC world creation requires the current READY fluvial result", transaction.error());
		assertStatus(transaction, RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, FluvialStartLabel.START);
	}

	@Test
	void allDisplayedTransactionMessagesAreTranslatedAndDiagnosticsStaySeparate() throws Exception {
		var transaction = new DatapackPublicationTransaction();
		assertNull(transaction.status());
		assertTrue(transaction.begin(true));
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_EXPORTING);
		assertFalse(transaction.begin(false));
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_EXPORTING);
		transaction.applying();
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_APPLYING);
		transaction.completeApplication(null);
		assertNull(transaction.status());

		String diagnostic = "technical failure from another layer";
		assertTrue(transaction.begin(true));
		assertFalse(transaction.exportFailed(new IOException(diagnostic)));
		assertEquals("Datapack export failed: " + diagnostic, transaction.error());
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_EXPORT_FAILED);
		assertFalse(transaction.exportFailed(null));
		assertEquals("Datapack export failed: unknown failure", transaction.error());
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_EXPORT_FAILED);

		assertTrue(transaction.begin(true));
		assertFalse(transaction.packSelectionRejected(RealisticPublication.PACK_ID));
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_PACK_SELECTION_REJECTED, RealisticPublication.PACK_ID);

		assertTrue(transaction.begin(true));
		transaction.applying();
		transaction.completeApplication(new IOException(diagnostic));
		assertEquals(diagnostic, transaction.error());
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_APPLICATION_FAILED);
		assertTrue(transaction.begin(true));
		transaction.applying();
		transaction.completeApplication(new IOException());
		assertEquals("java.io.IOException", transaction.error());
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_APPLICATION_FAILED);

		assertFalse(transaction.fail(diagnostic));
		assertEquals(diagnostic, transaction.error());
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED);
		assertFalse(transaction.fail(null));
		assertEquals("Datapack publication failed without an error message", transaction.error());
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED);
		assertFalse(transaction.fail(" "));
		assertEquals("Datapack publication failed without an error message", transaction.error());
		assertStatus(transaction, RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED);
	}

	private static void assertStatus(DatapackPublicationTransaction transaction, String expectedKey, Object... arguments) throws Exception {
		Component status = transaction.status();
		assertNotNull(status);
		var localized = assertInstanceOf(TranslatableContents.class, status.getContents());
		assertEquals(expectedKey, localized.getKey());
		assertArrayEquals(arguments, localized.getArgs());
		var english = TranslationCoverageTest.lang("en_us").get(expectedKey);
		var chinese = TranslationCoverageTest.lang("zh_cn").get(expectedKey);
		assertNotNull(english, "en_us " + expectedKey);
		assertNotNull(chinese, "zh_cn " + expectedKey);
		assertFalse(english.getAsString().isBlank());
		assertFalse(chinese.getAsString().isBlank());
		assertNotEquals(english.getAsString(), chinese.getAsString());
		assertEquals(arguments.length, TranslationCoverageTest.placeholders(english.getAsString()));
		assertEquals(arguments.length, TranslationCoverageTest.placeholders(chinese.getAsString()));
	}
}
