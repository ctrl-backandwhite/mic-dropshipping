package com.nx036.dropshipping.orders.application.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IbanValidatorTest {
    @Test
    void acceptsValidIban() {
        assertTrue(IbanValidator.isValid("ES9121000418450200051332"));
        assertTrue(IbanValidator.isValid("es91 2100 0418 4502 0005 1332"));
    }

    @Test
    void rejectsInvalidIban() {
        assertFalse(IbanValidator.isValid("ES0021000418450200051332"));
        assertFalse(IbanValidator.isValid("XX"));
        assertFalse(IbanValidator.isValid(null));
        assertFalse(IbanValidator.isValid(""));
    }
}
