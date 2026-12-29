package com.nx036.dropshipping.fulfillment.domain.model;

import com.nx036.dropshipping.fulfillment.domain.enums.JointRefusal;
import lombok.Getter;

/** La unión no se puede hacer o deshacer. Es del dominio: la API la traduce a su código y a su texto. */
@Getter
public class JointShipmentRefused extends RuntimeException {

    private final JointRefusal reason;

    public JointShipmentRefused(JointRefusal reason) {
        super(reason.name());
        this.reason = reason;
    }
}
