package com.fintech.payments;

import com.fintech.payments.inbound.domain.CreditReturnState;
import com.fintech.payments.inbound.domain.IncomingCreditState;
import com.fintech.payments.outbound.domain.TransferState;
import com.fintech.payments.projection.CustomerPaymentSource;
import com.fintech.payments.projection.CustomerStatusMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** States reach the read model by name, so the compiler does not notice one that is missing there. */
class CustomerStatusMapperTest {
    @Test
    void everyStateHasACustomerStatus() {
        check(CustomerPaymentSource.TRANSFER, TransferState.values());
        check(CustomerPaymentSource.INTERNAL_TRANSFER, TransferState.values());
        check(CustomerPaymentSource.INCOMING_CREDIT, IncomingCreditState.values());
        check(CustomerPaymentSource.CREDIT_RETURN, CreditReturnState.values());
    }

    private static void check(CustomerPaymentSource source, Enum<?>[] states) {
        for (var state : states) {
            assertDoesNotThrow(() -> CustomerStatusMapper.customerStatus(source, state.name()), source + " " + state);
        }
    }
}
