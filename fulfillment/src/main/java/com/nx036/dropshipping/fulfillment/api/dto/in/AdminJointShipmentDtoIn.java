package com.nx036.dropshipping.fulfillment.api.dto.in;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;
import java.util.UUID;

/** Los pedidos que un administrador junta en un paquete o manda por separado. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class AdminJointShipmentDtoIn {

    @NotEmpty
    @Size(max = 50)
    private List<@NotNull UUID> orderIds;
}
