package raccoonman.reterraforged.client.gui.screen.presetconfig;

import java.util.function.LongSupplier;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import net.minecraft.network.chat.Component;
import raccoonman.reterraforged.client.data.RTFTranslationKeys;

public final class DatapackPublicationTransaction {
    private final LongSupplier previewRevision;
    private final Supplier<Component> startLabel;
    private State state = State.IDLE;
    private String error = "";
    private @Nullable Component failureStatus;
    private long failedAtPreviewRevision;

    public DatapackPublicationTransaction() {
        this(() -> 0L);
    }

    DatapackPublicationTransaction(LongSupplier previewRevision) {
        this(previewRevision, () -> FluvialStartLabel.START);
    }

    /** {@code startLabel}: the footer action as the REALISTIC page shows it now, which the refusal of a Done without a result names. */
    DatapackPublicationTransaction(LongSupplier previewRevision, Supplier<Component> startLabel) {
        this.previewRevision = previewRevision;
        this.startLabel = startLabel;
    }

    public synchronized boolean begin(boolean ready) {
        if (this.state.busy()) {
            return false;
        }
        if (!ready) {
            return this.fail("REALISTIC world creation requires the current READY fluvial result",
                Component.translatable(RTFTranslationKeys.GUI_FLUVIAL_DONE_NEEDS_RESULT, this.startLabel.get()));
        }
        this.state = State.EXPORTING;
        this.error = "";
        this.failureStatus = null;
        return true;
    }

    public synchronized void applying() {
        requireState(State.EXPORTING);
        this.state = State.APPLYING;
    }

    public synchronized void completeApplication(Throwable failure) {
        requireState(State.APPLYING);
        if (failure == null) {
            this.state = State.SUCCEEDED;
            this.error = "";
        } else {
            this.fail(messageOf(failure), Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_APPLICATION_FAILED));
        }
    }

    public synchronized boolean exportFailed(Throwable failure) {
        return this.fail("Datapack export failed: " + messageOf(failure),
            Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_EXPORT_FAILED));
    }

    public synchronized boolean packSelectionRejected(String packId) {
        return this.fail("Generated ReTerraForged datapack could not be selected: " + packId,
            Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_PACK_SELECTION_REJECTED, String.valueOf(packId)));
    }

    public synchronized boolean fail(String message) {
        return this.fail(message, Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_FAILED));
    }

    private boolean fail(String message, Component status) {
        if (message == null || message.isBlank()) {
            message = "Datapack publication failed without an error message";
        }
        this.state = State.FAILED;
        this.error = message;
        this.failureStatus = status;
        this.failedAtPreviewRevision = this.previewRevision.getAsLong();
        return false;
    }

    synchronized void clearFailure() {
        if (this.state == State.FAILED) {
            this.state = State.IDLE;
            this.error = "";
            this.failureStatus = null;
        }
    }

    synchronized void clearFailureAfterPreviewChange() {
        if (this.state == State.FAILED && this.previewRevision.getAsLong() != this.failedAtPreviewRevision) {
            this.clearFailure();
        }
    }

    public synchronized State state() {
        return this.state;
    }

    public synchronized String error() {
        return this.error;
    }

    /** Localizable editor status, kept separate from diagnostic detail. */
    public synchronized @Nullable Component status() {
        return switch (this.state) {
            case IDLE, SUCCEEDED -> null;
            case EXPORTING -> Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_EXPORTING);
            case APPLYING -> Component.translatable(RTFTranslationKeys.GUI_DATAPACK_PUBLICATION_APPLYING);
            case FAILED -> this.failureStatus;
        };
    }

    public synchronized boolean busy() {
        return this.state.busy();
    }

    public synchronized boolean canClose() {
        return this.state == State.SUCCEEDED;
    }

    private static String messageOf(Throwable failure) {
        if (failure == null) {
            return "unknown failure";
        }
        return failure.getMessage() == null || failure.getMessage().isBlank() ? failure.toString() : failure.getMessage();
    }

    private void requireState(State expected) {
        if (this.state != expected) {
            throw new IllegalStateException("Datapack publication expected " + expected + " but was " + this.state);
        }
    }

    public enum State {
        IDLE,
        EXPORTING,
        APPLYING,
        SUCCEEDED,
        FAILED;

        public boolean busy() {
            return this == EXPORTING || this == APPLYING;
        }
    }
}
