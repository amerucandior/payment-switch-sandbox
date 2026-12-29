package dev.mwirigi.switchsandbox;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModulithArchitectureTest {

    @Test
    void verifiesCleanAcyclicSpringModulithBoundaries() {
        ApplicationModules modules = ApplicationModules.of(PaymentSwitchApplication.class);
        modules.verify();
    }
}
