package com.nx036.dropshipping.orders.api.controller;

import com.nx036.dropshipping.orders.api.dto.in.CartSuggestionsDtoIn;
import com.nx036.dropshipping.orders.api.dto.out.CartParcelDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.CartSuggestionDtoOut;
import com.nx036.dropshipping.orders.api.dto.out.CartSuggestionsDtoOut;
import com.nx036.dropshipping.orders.application.service.CartSuggestionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Cuánto pesa el paquete del carrito y qué se le puede añadir sin apenas pagar más. */
@RestController
@RequestMapping("/api/catalog/cart-suggestions")
@RequiredArgsConstructor
@Tag(name = "Catálogo", description = "Sugerencias que abaratan el envío y el arancel")
public class CartSuggestionController {

    private final CartSuggestionService suggestions;

    @PostMapping
    @Operation(summary = "Productos que no suman arancel y apenas suman envío al carrito actual")
    public ResponseEntity<CartSuggestionsDtoOut> suggest(@Valid @RequestBody CartSuggestionsDtoIn body) {
        List<CartSuggestionService.Line> cart = body.getItems().stream()
                .map(l -> new CartSuggestionService.Line(l.getProductId(), l.getVariantId(), l.getQuantity()))
                .toList();
        CartSuggestionService.Suggestions result = suggestions.forTarget(cart, body.getLang());
        return ResponseEntity.ok(CartSuggestionsDtoOut.builder().gramosLibres(result.freeGrams())
                .otroBultoFormatted(result.extraParcelFormatted()).parcel(packageBox(result.packageBox()))
                .items(result.items().stream()
                        .map(s -> CartSuggestionDtoOut.builder().id(s.id()).slug(s.slug()).title(s.title())
                                .image(s.image()).dutyExtraFormatted(s.dutyExtraFormatted())
                                .shippingExtraFormatted(s.shippingExtraFormatted())
                                .shippingAloneFormatted(s.shippingAloneFormatted()).motivo(s.reason())
                                .weightGrams(s.weightGrams()).hasVariants(s.withVariants()).shippingEffect(s.effect())
                                .shippingDeltaFormatted(s.differenceFormatted())
                                .dutyDeltaFormatted(s.extraDutyFormatted()).build())
                        .toList())
                .build());
    }

    private static CartParcelDtoOut packageBox(CartSuggestionService.PackageBox p) {
        return p == null
                ? null
                : CartParcelDtoOut.builder().weightGrams(p.weightGrams()).parcels(p.parcels()).freeGrams(p.freeGrams())
                        .capacityGrams(p.capacityGrams()).freeShipping(p.freeShipping())
                        .shippingFormatted(p.shippingFormatted()).sameCostGrams(p.gramsWithoutPayingMore()).build();
    }
}
