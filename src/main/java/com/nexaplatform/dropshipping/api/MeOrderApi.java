package com.nexaplatform.dropshipping.api;

import com.nexaplatform.dropshipping.api.dto.in.MeCheckoutDtoIn;
import com.nexaplatform.dropshipping.api.dto.out.MeOrderDetailDtoOut;
import com.nexaplatform.dropshipping.api.dto.out.MeOrderPageDtoOut;
import com.nexaplatform.dropshipping.api.dto.out.MeOrderRowDtoOut;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.UUID;

/**
 * API contract + OpenAPI documentation for the authenticated user's Orders resource.
 * The controller only implements these methods; all routing and Swagger
 * documentation live here (springdoc "API interface" pattern).
 */
@Tag(name = "My Orders")
public interface MeOrderApi {

    @Operation(summary = "Checkout and create an order for the authenticated user")
    @ApiResponse(responseCode = "201", description = "Order created")
    @PostMapping("/checkout")
    ResponseEntity<MeOrderDetailDtoOut> checkout(Authentication auth, @Valid @RequestBody MeCheckoutDtoIn req,
            @Parameter(description = "Clave del INTENTO de compra, no de la petición: la misma en los "
                    + "reintentos del mismo carrito, distinta al comprar otra cosa. Sin ella cada POST "
                    + "crearía un pedido nuevo, así que un doble clic sería un segundo cobro.", required = true) @RequestHeader(value = "Idempotency-Key") String idem);

    @Operation(summary = "List the authenticated user's orders (all of them; the mobile app uses this form)")
    @ApiResponse(responseCode = "200", description = "Orders listed")
    @GetMapping
    ResponseEntity<List<MeOrderRowDtoOut>> list(Authentication auth);

    @Operation(summary = "One page of the authenticated user's orders, filtered on the server", description = "Se "
            + "atiende cuando la llamada lleva `page`; sin él responde la lista completa de siempre. Las fechas "
            + "(`from`, `to`, `year`, `month`, `day`) se leen en la zona `tz` de quien mira (IANA, p. ej. "
            + "America/Bogota; ausente o inválida = UTC). `size` por defecto 50 y como mucho 100.")
    @ApiResponse(responseCode = "200", description = "Page of orders with the years that have orders")
    @GetMapping(params = "page")
    ResponseEntity<MeOrderPageDtoOut> page(Authentication auth, @RequestParam int page,
            @RequestParam(defaultValue = "50") int size, @RequestParam(required = false) String status,
            @RequestParam(required = false) String q, @RequestParam(required = false) String from,
            @RequestParam(required = false) String to, @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month, @RequestParam(required = false) Integer day,
            @RequestParam(required = false) String tz);

    @Operation(summary = "Get the detail of one of the authenticated user's orders")
    @ApiResponse(responseCode = "200", description = "Order found")
    @GetMapping("/{id}")
    ResponseEntity<MeOrderDetailDtoOut> detail(Authentication auth, @PathVariable UUID id,
            @RequestParam(defaultValue = "es") String lang);

    @Operation(summary = "Cancel the authenticated user's order (only while PAID, not yet forwarded) and refund to the original payment method")
    @ApiResponse(responseCode = "200", description = "Order cancelled and refunded")
    @PostMapping("/{id}/cancel")
    ResponseEntity<MeOrderDetailDtoOut> cancel(Authentication auth, @PathVariable UUID id,
            @RequestParam(defaultValue = "es") String lang);
}
