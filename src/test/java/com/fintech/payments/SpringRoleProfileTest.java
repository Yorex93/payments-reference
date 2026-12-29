package com.fintech.payments;

import com.fintech.payments.adapter.web.api.TransferController;
import com.fintech.payments.adapter.web.callbacks.ProviderCallbackController;
import com.fintech.payments.adapter.web.staff.StaffCreditController;
import com.fintech.payments.adapter.web.staff.StaffTransferController;
import com.fintech.payments.bootstrap.PaymentsApplication;
import com.fintech.payments.bootstrap.SchedulerRoleConfiguration;
import com.fintech.payments.bootstrap.WorkersRoleConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Role profiles activate only their own inbound adapters and schedulers.
 */
class SpringRoleProfileTest {
    @SpringBootTest(classes = PaymentsApplication.class)
    @ActiveProfiles("api")
    static class ApiProfile {
        @Autowired
        private ApplicationContext context;

        @Test
        void apiProfileLoadsTransferControllerOnly() {
            assertTrue(context.getBeanNamesForType(TransferController.class).length > 0);
            assertTrue(context.getBeanNamesForType(ProviderCallbackController.class).length == 0);
            assertTrue(context.getBeanNamesForType(WorkersRoleConfiguration.class).length == 0);
            assertTrue(context.getBeanNamesForType(StaffCreditController.class).length == 0, "customers reach this role");
            assertTrue(context.getBeanNamesForType(StaffTransferController.class).length == 0, "customers reach this role");
        }
    }

    @SpringBootTest(classes = PaymentsApplication.class)
    @ActiveProfiles("staff")
    static class StaffProfile {
        @Autowired
        private ApplicationContext context;

        @Test
        void staffProfileLoadsStaffDecisionsOnly() {
            assertTrue(context.getBeanNamesForType(StaffCreditController.class).length > 0);
            assertTrue(context.getBeanNamesForType(TransferController.class).length == 0);
            assertTrue(context.getBeanNamesForType(SchedulerRoleConfiguration.class).length == 0);
        }
    }

    @SpringBootTest(classes = PaymentsApplication.class)
    @ActiveProfiles("callbacks")
    static class CallbacksProfile {
        @Autowired
        private ApplicationContext context;

        @Test
        void callbacksProfileLoadsWebhookControllerOnly() {
            assertTrue(context.getBeanNamesForType(ProviderCallbackController.class).length > 0);
            assertTrue(context.getBeanNamesForType(TransferController.class).length == 0);
        }
    }

    @SpringBootTest(classes = PaymentsApplication.class)
    @ActiveProfiles("workers")
    static class WorkersProfile {
        @Autowired
        private ApplicationContext context;

        @Test
        void workersProfileLoadsRelayWithoutApiControllers() {
            assertTrue(context.getBeanNamesForType(WorkersRoleConfiguration.class).length > 0);
            assertFalse(context.getBeanNamesForType(TransferController.class).length > 0);
            assertTrue(context.getBeanNamesForType(SchedulerRoleConfiguration.class).length == 0);
        }
    }
}
