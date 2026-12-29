package com.nx036.dropshipping.fulfillment.api;

import com.nx036.dropshipping.common.api.dto.PageResponse;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminJointShipmentDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPackOrderCancelDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPurchaseBoughtDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPurchasePackedDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.in.AdminPurchaseShippedDtoIn;
import com.nx036.dropshipping.fulfillment.api.dto.out.AdminJointShipmentsDtoOut;
import com.nx036.dropshipping.fulfillment.api.dto.out.AdminSupplierPurchaseDtoOut;
import com.nx036.dropshipping.fulfillment.api.dto.out.PackOrderRegistrationDtoOut;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Contrato de la cola de compras a proveedores: lo que hay que comprar en 1688, en qué estado va cada
 * bulto y el fichero de re-empaquetado para subir al OMS de Yunfulfillment.
 */
@Tag(name = "Admin Supplier Purchases")
public interface AdminSupplierPurchaseApi {

    @Operation(summary = "Cola de compras (tablero), paginada, ordenada por comprador y filtrable por estado y por "
            + "comprador (search: nombre, correo o número de pedido)")
    @ApiResponse(responseCode = "200", description = "Página de la cola devuelta")
    @GetMapping
    ResponseEntity<PageResponse<AdminSupplierPurchaseDtoOut>> queue(@RequestParam(required = false) String status,
            @RequestParam(required = false) String search, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "25") int size);

    @Operation(summary = "Compras de un pedido concreto")
    @ApiResponse(responseCode = "200", description = "Compras devueltas")
    @GetMapping("/order/{orderId}")
    ResponseEntity<List<AdminSupplierPurchaseDtoOut>> forOrder(@PathVariable UUID orderId);

    @Operation(summary = "Generar las compras de un pedido ya pagado que aún no las tiene")
    @ApiResponse(responseCode = "200", description = "Compras generadas (o las que ya había)")
    @PostMapping("/order/{orderId}/plan")
    ResponseEntity<List<AdminSupplierPurchaseDtoOut>> plan(@PathVariable UUID orderId);

    @Operation(summary = "Bultos en riesgo de destrucción por llevar demasiado tiempo en el almacén")
    @ApiResponse(responseCode = "200", description = "Bultos en riesgo devueltos")
    @GetMapping("/at-risk")
    ResponseEntity<List<AdminSupplierPurchaseDtoOut>> atRisk();

    @Operation(summary = "Registrar la compra en 1688 con su referencia y coste real")
    @ApiResponse(responseCode = "200", description = "Compra registrada")
    @PostMapping("/{id}/bought")
    ResponseEntity<AdminSupplierPurchaseDtoOut> bought(@PathVariable UUID id,
            @Valid @RequestBody AdminPurchaseBoughtDtoIn body);

    @Operation(summary = "Registrar que el proveedor ha enviado el bulto al almacén")
    @ApiResponse(responseCode = "200", description = "Envío registrado")
    @PostMapping("/{id}/shipped")
    ResponseEntity<AdminSupplierPurchaseDtoOut> shipped(@PathVariable UUID id,
            @Valid @RequestBody AdminPurchaseShippedDtoIn body);

    @Operation(summary = "Registrar que el almacén ha recibido el bulto")
    @ApiResponse(responseCode = "200", description = "Recepción registrada")
    @PostMapping("/{id}/received")
    ResponseEntity<AdminSupplierPurchaseDtoOut> received(@PathVariable UUID id);

    @Operation(summary = "Confirmar la orden de re-empaquetado dada de alta en Yunfulfillment")
    @ApiResponse(responseCode = "200", description = "Orden de re-empaquetado registrada")
    @PostMapping("/{id}/packed")
    ResponseEntity<AdminSupplierPurchaseDtoOut> packed(@PathVariable UUID id,
            @Valid @RequestBody AdminPurchasePackedDtoIn body);

    @Operation(summary = "Cancelar una compra")
    @ApiResponse(responseCode = "200", description = "Compra cancelada")
    @PostMapping("/{id}/cancel")
    ResponseEntity<AdminSupplierPurchaseDtoOut> cancel(@PathVariable UUID id,
            @RequestParam(required = false) String reason);

    @Operation(summary = "Reabrir una compra cancelada: vuelve a «Por comprar». Deshace una cancelación por error.")
    @ApiResponse(responseCode = "200", description = "Compra reabierta")
    @ApiResponse(responseCode = "422", description = "PURCHASE_NOT_CANCELLED si no está cancelada; PURCHASE_ORDER_CLOSED si el pedido está cancelado o reembolsado")
    @PostMapping("/{id}/reopen")
    ResponseEntity<AdminSupplierPurchaseDtoOut> reopen(@PathVariable UUID id);

    @Operation(summary = "Vista previa del fichero de re-empaquetado: qué se exporta y qué falta arreglar")
    @ApiResponse(responseCode = "200", description = "Plan devuelto")
    @GetMapping("/pack-sheet/preview")
    ResponseEntity<Map<String, Object>> packSheetPreview();

    @Operation(summary = "Generar y descargar el .xls de importación masiva para el OMS de Yunfulfillment. "
            + "Marca las compras incluidas como exportadas para que no se repitan en el siguiente fichero.")
    @ApiResponse(responseCode = "200", description = "Fichero generado")
    // POST y no GET: la descarga TIENE efecto (marca las compras como exportadas). Un GET no debe mutar,
    // y un prefetch/retry del navegador consumiría la cola sin que el operador lo pida.
    @PostMapping("/pack-sheet")
    ResponseEntity<byte[]> packSheet();

    @Operation(summary = "Volver a poner una compra en la cola de exportación (re-marca manual del admin)")
    @ApiResponse(responseCode = "200", description = "Compra devuelta a la cola de exportación")
    @PostMapping("/{id}/reexport")
    ResponseEntity<AdminSupplierPurchaseDtoOut> reexport(@PathVariable UUID id);

    @Operation(summary = "Marcar como reempaquetadas las compras del fichero ya subido al OMS")
    @ApiResponse(responseCode = "200", description = "Compras marcadas")
    @PostMapping("/pack-sheet/confirm")
    ResponseEntity<Map<String, Object>> confirmPacked(@RequestBody List<UUID> purchaseIds);

    @Operation(summary = "Estado del registro por API del pedido en Yunfulfillment (order_code, estado, error)")
    @ApiResponse(responseCode = "200", description = "Registro devuelto")
    @ApiResponse(responseCode = "204", description = "El pedido aún no tiene registro")
    @GetMapping("/order/{orderId}/pack-order")
    ResponseEntity<PackOrderRegistrationDtoOut> packOrder(@PathVariable UUID orderId);

    @Operation(summary = "Enviar a Yunfulfillment el pedido PENDIENTE (o reintentar uno FAILED). El cron nunca envía.")
    @ApiResponse(responseCode = "200", description = "Resultado del envío; un Failure del almacén viaja en el registro (FAILED)")
    @PostMapping("/order/{orderId}/pack-order/send")
    ResponseEntity<PackOrderRegistrationDtoOut> sendPackOrder(@PathVariable UUID orderId);

    @Operation(summary = "Cancelar el registro. Si la orden ya está en el almacén (DRAFT/REGISTERED) se anula allí.")
    @ApiResponse(responseCode = "200", description = "Registro cancelado")
    @ApiResponse(responseCode = "422", description = "PACK_ORDER_CANCEL_REJECTED si el almacén no la anula; PACK_ORDER_IN_PROGRESS")
    @PostMapping("/order/{orderId}/pack-order/cancel")
    ResponseEntity<PackOrderRegistrationDtoOut> cancelPackOrder(@PathVariable UUID orderId,
            @Valid @RequestBody AdminPackOrderCancelDtoIn body);

    @Operation(summary = "Bandeja de registros en Yunfulfillment, paginada en servidor y filtrable por estado (lista separada por comas)")
    @ApiResponse(responseCode = "200", description = "Página de la bandeja")
    @GetMapping("/pack-orders")
    ResponseEntity<PageResponse<PackOrderRegistrationDtoOut>> packOrders(
            @RequestParam(required = false) List<String> status, @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size);

    @Operation(summary = "Borrar un registro CANCELADO para que el cron vuelva a detectar el pedido como pendiente")
    @ApiResponse(responseCode = "204", description = "Registro borrado")
    @DeleteMapping("/order/{orderId}/pack-order")
    ResponseEntity<Void> resetPackOrder(@PathVariable UUID orderId);

    @Operation(summary = "Paquetes compartidos y partidos de los compradores de esos pedidos: qué se puede juntar y "
            + "cuánto se ahorra, qué está ya junto y qué pedido saldrá en más de un paquete, con el motivo")
    @ApiResponse(responseCode = "200", description = "Propuestas, uniones y pedidos partidos")
    @GetMapping("/joint-shipments")
    ResponseEntity<AdminJointShipmentsDtoOut> jointShipments(@RequestParam List<UUID> orderIds);

    @Operation(summary = "Juntar esos pedidos en un solo paquete")
    @ApiResponse(responseCode = "200", description = "Pedidos juntados")
    @ApiResponse(responseCode = "409", description = "JOINT_NOT_POSSIBLE: alguno cambió o ya no caben juntos")
    @PostMapping("/joint-shipments/join")
    ResponseEntity<AdminJointShipmentsDtoOut.Group> joinShipments(@Valid @RequestBody AdminJointShipmentDtoIn body);

    @Operation(summary = "Enviar esos pedidos por separado (deshace la unión si la había) y no volver a proponerlos")
    @ApiResponse(responseCode = "204", description = "Irán por separado")
    @ApiResponse(responseCode = "409", description = "JOINT_ALREADY_ISSUED: la guía común ya existe")
    @PostMapping("/joint-shipments/separate")
    ResponseEntity<Void> separateShipments(@Valid @RequestBody AdminJointShipmentDtoIn body);
}
