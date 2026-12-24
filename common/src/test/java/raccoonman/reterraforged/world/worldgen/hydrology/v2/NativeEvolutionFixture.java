package raccoonman.reterraforged.world.worldgen.hydrology.v2;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

/** Synthetic adaptive graphs exercise the native engine, including its page and retry protocol. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ResourceLock(Resources.SYSTEM_PROPERTIES)
@ExtendWith(NativeEvolutionFixture.Engine.class)
public @interface NativeEvolutionFixture {
    final class Engine implements BeforeAllCallback, AfterAllCallback {
        private static final String PROPERTY = "rtf.fluvial.evolutionEngine";
        private String previous;

        @Override public void beforeAll(ExtensionContext context) {
            previous = System.setProperty(PROPERTY, "native");
        }

        @Override public void afterAll(ExtensionContext context) {
            if (previous == null) System.clearProperty(PROPERTY);
            else System.setProperty(PROPERTY, previous);
        }
    }
}
