package com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

/**
 * Cuerpos de las peticiones a la YunExpress Open Platform, tipados.
 *
 * <p>Antes se armaban como {@code Map<String, Object>}: un nombre de campo mal escrito no lo detectaba
 * nadie hasta que el transportista rechazaba la guía en producción, y leer el payload obligaba a seguir
 * el orden de los {@code put}. Con records, el contrato queda a la vista y lo comprueba el compilador.
 *
 * <p>Los nombres van en {@code snake_case} como los espera la API, y los campos nulos NO se serializan:
 * mandar {@code null} en un opcional hace que su validador lo rechace.
 */
public final class YunExpressRequests {

    private YunExpressRequests() {
    }

    /** Alta de un envío: {@code POST /v1/order/package/create}. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CreateShipment(@JsonProperty("product_code") String productCode,
            @JsonProperty("customer_order_number") String customerOrderNumber,
            @JsonProperty("weight_unit") String weightUnit, @JsonProperty("size_unit") String sizeUnit,
            @JsonProperty("sensitive_type") String sensitiveType, @JsonProperty("label_type") String labelType,
            @JsonProperty("packages") List<Parcel> packages, @JsonProperty("receiver") Receiver receiver,
            @JsonProperty("declaration_info") List<DeclarationLine> declarationInfo,
            @JsonProperty("customs_number") CustomsNumber customsNumber,
            @JsonProperty("extra_services") List<ExtraService> extraServices, @JsonProperty("sender") Sender sender,
            @JsonProperty("platform") Platform platform, @JsonProperty("payment") Payment payment,
            @JsonProperty("order_numbers") OrderNumbers orderNumbers) {

        /** Alta sin remitente, plataforma, pago ni numeros de pedido: lo que se mandaba antes de v192. */
        public CreateShipment(String productCode, String customerOrderNumber, String weightUnit, String sizeUnit,
                String sensitiveType, String labelType, List<Parcel> packages, Receiver receiver,
                List<DeclarationLine> declarationInfo, CustomsNumber customsNumber, List<ExtraService> extraServices) {
            this(productCode, customerOrderNumber, weightUnit, sizeUnit, sensitiveType, labelType, packages, receiver,
                    declarationInfo, customsNumber, extraServices, null, null, null, null);
        }
    }

    /**
     * Remitente: la sociedad que vende (NX036 LLC). Con {@code sender} presente la API exige nombre, pais,
     * provincia, ciudad, direccion, codigo postal y telefono; lo vacio no se manda.
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Sender(@JsonProperty("first_name") String firstName, @JsonProperty("last_name") String lastName,
            @JsonProperty("company") String company, @JsonProperty("country_code") String countryCode,
            @JsonProperty("province") String province, @JsonProperty("city") String city,
            @JsonProperty("address_lines") List<String> addressLines, @JsonProperty("postal_code") String postalCode,
            @JsonProperty("phone_number") String phoneNumber, @JsonProperty("email") String email) {
    }

    /** Plataforma de venta; {@code goods_type} W = mercancia de compra en linea. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Platform(@JsonProperty("platform_name") String platformName, @JsonProperty("email") String email,
            @JsonProperty("sale_platform_url") String salePlatformUrl, @JsonProperty("goods_type") String goodsType) {
    }

    /** Pago del pedido con pasarela externa (Stripe/PayPal); sin pasarela (wallet) el objeto no se manda. */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Payment(@JsonProperty("pay_platform") String payPlatform,
            @JsonProperty("pay_transaction") String payTransaction) {
    }

    /** Numeros de pedido propios: el de la tienda ({@code NX-...}). */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record OrderNumbers(@JsonProperty("platform_order_number") String platformOrderNumber) {
    }

    /**
     * Servicio adicional del envío. El que importa aquí es {@code V1} (云途预缴, «prepago YunExpress»):
     * es como se le pide al transportista que liquide el IVA de la UE con SU número IOSS.
     *
     * <p>La tienda vende DDP —cobra el impuesto en el checkout y al cliente no le reclaman nada al
     * recibir—, y esa promesa solo se cumple si el envío lleva este extra: sin él el paquete se despacha
     * como si el impuesto no estuviera pagado y quien acaba pagándolo en destino es el cliente.
     */
    public record ExtraService(@JsonProperty("extra_code") String extraCode,
            @JsonProperty("extra_value") String extraValue) {
    }

    /** Medidas y peso del bulto. Las dimensiones son opcionales: no todo el catálogo las tiene. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Parcel(@JsonProperty("weight") BigDecimal weight, @JsonProperty("length") BigDecimal length,
            @JsonProperty("width") BigDecimal width, @JsonProperty("height") BigDecimal height) {
    }

    /** Destinatario. La API pide nombre y apellidos por separado. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Receiver(@JsonProperty("first_name") String firstName, @JsonProperty("last_name") String lastName,
            @JsonProperty("country_code") String countryCode, @JsonProperty("province") String province,
            @JsonProperty("city") String city, @JsonProperty("address_lines") List<String> addressLines,
            @JsonProperty("postal_code") String postalCode, @JsonProperty("phone_number") String phoneNumber,
            @JsonProperty("email") String email,
            @JsonProperty("house_number") @JsonInclude(JsonInclude.Include.NON_EMPTY) String houseNumber) {

        /** Destinatario sin numero de casa aparte (la calle ya lo lleva, o no lo hay). */
        public Receiver(String firstName, String lastName, String countryCode, String province, String city,
                List<String> addressLines, String postalCode, String phoneNumber, String email) {
            this(firstName, lastName, countryCode, province, city, addressLines, postalCode, phoneNumber, email, null);
        }
    }

    /**
     * Una línea de la declaración aduanera. {@code nameLocal} (CName) es obligatorio y debe llevar
     * ideogramas: el transportista rechaza la guía si falta o si va en alfabeto latino.
     *
     * <p>{@code mpid}, {@code nspid} y {@code spid} son los identificadores de producto que la aduana de la
     * UE exige desde el 1-nov-2026 (B2C hasta 150 EUR): string de 0 a 2350 caracteres, varios valores
     * separados por coma, cada uno de 70 como máximo. Se omiten si van vacíos. {@code sales_url} es la
     * ficha en la tienda, no la del proveedor.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DeclarationLine(@JsonProperty("name_en") String nameEn, @JsonProperty("name_local") String nameLocal,
            @JsonProperty("quantity") int quantity, @JsonProperty("unit_price") BigDecimal unitPrice,
            @JsonProperty("unit_weight") BigDecimal unitWeight, @JsonProperty("currency") String currency,
            @JsonProperty("hs_code") String hsCode, @JsonProperty("material") String material,
            @JsonProperty("purpose") String purpose, @JsonProperty("sales_url") String salesUrl,
            @JsonProperty("sku_code") String skuCode,
            @JsonProperty("mpid") @JsonInclude(JsonInclude.Include.NON_EMPTY) String mpid,
            @JsonProperty("nspid") @JsonInclude(JsonInclude.Include.NON_EMPTY) String nspid,
            @JsonProperty("spid") @JsonInclude(JsonInclude.Include.NON_EMPTY) String spid,
            @JsonProperty("brand") @JsonInclude(JsonInclude.Include.NON_EMPTY) String brand,
            @JsonProperty("spec") @JsonInclude(JsonInclude.Include.NON_EMPTY) String spec,
            @JsonProperty("manufacturer_name") @JsonInclude(JsonInclude.Include.NON_EMPTY) String manufacturerName,
            @JsonProperty("manufacturer_country") @JsonInclude(JsonInclude.Include.NON_EMPTY) String manufacturerCountry,
            @JsonProperty("fabric_creation_method") @JsonInclude(JsonInclude.Include.NON_EMPTY) String fabricCreationMethod,
            @JsonProperty("selling_price") BigDecimal sellingPrice,
            @JsonProperty("origin_country") @JsonInclude(JsonInclude.Include.NON_EMPTY) String originCountry) {

        /** Linea con solo los datos de siempre (sin marca, origen ni fabricante). */
        public DeclarationLine(String nameEn, String nameLocal, int quantity, BigDecimal unitPrice,
                BigDecimal unitWeight, String currency, String hsCode, String material, String purpose, String salesUrl,
                String skuCode, String mpid, String nspid, String spid) {
            this(nameEn, nameLocal, quantity, unitPrice, unitWeight, currency, hsCode, material, purpose, salesUrl,
                    skuCode, mpid, nspid, spid, null, null, null, null, null, null, null);
        }
    }

    /** Identificadores fiscales del despacho. Solo se envía el IOSS cuando el pedido no supera el umbral. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CustomsNumber(@JsonProperty("ioss_code") String iossCode) {
    }

    /** Suscripción al push de trazabilidad: {@code POST /v1/track-service/subscribe-by-order}. */
    public record SubscribeTracking(@JsonProperty("waybill_numbers") List<String> waybillNumbers,
            @JsonProperty("subscribe_type") String subscribeType, @JsonProperty("query_type") List<String> queryType) {
    }

    /** Anulación de una guía: {@code POST /v1/order/cancel}. */
    public record CancelShipment(@JsonProperty("waybill_number") String waybillNumber) {
    }
}
