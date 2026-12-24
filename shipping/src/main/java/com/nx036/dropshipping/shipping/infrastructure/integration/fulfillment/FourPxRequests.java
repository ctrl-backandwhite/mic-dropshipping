package com.nx036.dropshipping.shipping.infrastructure.integration.fulfillment;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.List;

/**
 * Cuerpos de las peticiones a la 4PX Open Platform, tipados.
 *
 * <p>Mismo motivo que en {@link YunExpressRequests}: con mapas, un nombre de campo mal escrito no lo
 * detecta nadie hasta que el transportista rechaza la guía. Y aquí pesa más, porque <b>los envíos de
 * 4PX no se editan</b>: para corregir algo hay que cancelar y volver a crear.
 *
 * <p>Los nombres van tal cual los espera su API y los nulos NO se serializan. Lo segundo no es estética:
 * un opcional que viaja como {@code null} lo rechazan sus validadores, y como la firma se calcula sobre
 * el cuerpo ya serializado, cualquier campo de más entra en la firma.
 */
public final class FourPxRequests {

    private FourPxRequests() {
    }

    /**
     * Alta del envío: {@code ds.xms.order.create}.
     *
     * <p><b>{@code refNo} tiene que ser estable</b>, derivado del bulto y no del intento: su API lo
     * considera único por cuenta y un alta repetida responde «este pedido ya existe». Con un número
     * nuevo por intento, un reintento tras un corte de red crea una segunda guía —pagada— para el mismo
     * paquete.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CreateOrder(@JsonProperty("ref_no") String refNo, @JsonProperty("business_type") String businessType,
            @JsonProperty("duty_type") String dutyType, @JsonProperty("cargo_type") String cargoType,
            @JsonProperty("logistics_service_info") LogisticsService logisticsServiceInfo,
            @JsonProperty("ioss_no") String iossNo, @JsonProperty("vat_no") String vatNo,
            @JsonProperty("eori_no") String eoriNo, @JsonProperty("is_insure") String isInsure,
            @JsonProperty("parcel_list") List<Parcel> parcelList, @JsonProperty("sender") Party sender,
            @JsonProperty("recipient_info") Party recipientInfo, @JsonProperty("return_info") ReturnInfo returnInfo,
            @JsonProperty("deliver_type_info") DeliverType deliverTypeInfo) {
    }

    /** {@code logistics_service_info}: el canal por el que viaja, que es el único campo obligatorio. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LogisticsService(@JsonProperty("logistics_product_code") String logisticsProductCode) {
    }

    /**
     * Un bulto. {@code weight} va en <b>gramos enteros</b> y las medidas en <b>centímetros</b>: son dos
     * unidades distintas en el mismo objeto, y es como lo pide su API.
     *
     * <p>Las tres medidas van juntas o no van: mandar una sola las rechaza.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Parcel(@JsonProperty("weight") int weight, @JsonProperty("length") BigDecimal length,
            @JsonProperty("width") BigDecimal width, @JsonProperty("height") BigDecimal height,
            @JsonProperty("parcel_value") BigDecimal parcelValue, @JsonProperty("currency") String currency,
            @JsonProperty("include_battery") String includeBattery,
            @JsonProperty("declare_product_info") List<DeclareProduct> declareProductInfo) {
    }

    /**
     * Una línea de la declaración de aduana.
     *
     * <p>Obligatorios de verdad: cantidad, los dos unitarios con sus dos monedas y <b>las dos marcas</b>
     * —{@code brand_export} y {@code brand_import}, con {@code none} cuando no hay—. Los dos nombres
     * figuran como opcionales en su esquema, pero su guía exige que el chino lleve <b>al menos un
     * ideograma</b> y que el inglés no lleve ninguno, así que de opcionales tienen poco.
     *
     * <p>{@code material} y {@code uses} se dejan fuera a propósito en los canales que no son DHL ni
     * FedEx: su propia guía recomienda no mandarlos ahí.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DeclareProduct(@JsonProperty("declare_product_name_cn") String declareProductNameCn,
            @JsonProperty("declare_product_name_en") String declareProductNameEn,
            @JsonProperty("declare_product_code_qty") int declareProductCodeQty,
            @JsonProperty("declare_unit_price_export") BigDecimal declareUnitPriceExport,
            @JsonProperty("currency_export") String currencyExport,
            @JsonProperty("declare_unit_price_import") BigDecimal declareUnitPriceImport,
            @JsonProperty("currency_import") String currencyImport, @JsonProperty("brand_export") String brandExport,
            @JsonProperty("brand_import") String brandImport, @JsonProperty("hscode_export") String hscodeExport,
            @JsonProperty("hscode_import") String hscodeImport, @JsonProperty("origin_country") String originCountry,
            @JsonProperty("unit_net_weight") Integer unitNetWeight, @JsonProperty("sales_url") String salesUrl) {
    }

    /**
     * Nombre y dirección, con el mismo formato para remitente y destinatario.
     *
     * <p>En el destinatario, {@code street} es la primera línea de la dirección y {@code district} la
     * segunda — no una provincia ni un barrio, que es lo que sus nombres sugieren.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Party(@JsonProperty("first_name") String firstName, @JsonProperty("last_name") String lastName,
            @JsonProperty("company") String company, @JsonProperty("phone") String phone,
            @JsonProperty("email") String email, @JsonProperty("post_code") String postCode,
            @JsonProperty("country") String country, @JsonProperty("state") String state,
            @JsonProperty("city") String city, @JsonProperty("district") String district,
            @JsonProperty("street") String street, @JsonProperty("house_number") String houseNumber) {
    }

    /**
     * Qué hacer con el paquete si no se puede entregar: {@code Y} devolver, {@code N} destruir,
     * {@code U} esperar instrucciones.
     *
     * <p>Su sistema trata hoy {@code N} y {@code U} igual —no devolver—, así que la elección es entre
     * devolver o no. En dropshipping desde 1688 la devolución a China cuesta más que la mercancía, y por
     * eso aquí va {@code N}: es una decisión de negocio, no un valor por defecto heredado.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ReturnInfo(@JsonProperty("is_return_on_domestic") String isReturnOnDomestic,
            @JsonProperty("is_return_on_oversea") String isReturnOnOversea) {
    }

    /**
     * Cómo llega la mercancía a su almacén. En dropshipping es siempre el tipo {@code 2} (por mensajería
     * china al almacén), con la empresa y la guía del envío interno.
     *
     * <p><b>Esos dos datos van ANIDADOS en {@code express_to_4px_info}</b>, no como hijos directos de
     * {@code deliver_type_info}. Serializarlos un nivel más arriba no da error de validación: el alta se
     * acepta y su almacén se queda sin saber qué paquete entrante es el nuestro, que es exactamente el
     * fallo que nadie detecta hasta que la mercancía está allí sin asignar.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record DeliverType(@JsonProperty("deliver_type") String deliverType,
            @JsonProperty("express_to_4px_info") ExpressTo4px expressTo4pxInfo) {
    }

    /** La mensajería china y su número de seguimiento, que es lo que su almacén espera recibir. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ExpressTo4px(@JsonProperty("express_company") String expressCompany,
            @JsonProperty("tracking_no") String trackingNo) {
    }

    /**
     * Consulta del envío: {@code ds.xms.order.get}. Admite su número y el nuestro, no el del proveedor.
     *
     * <p><b>El campo se llama {@code request_no}, no {@code ref_no}.</b> Mandar {@code ref_no} —que es
     * como lo llama el alta— no da un error que lo diga: su servidor ignora el campo desconocido, se
     * queda sin número que buscar y entonces exige el rango de fechas con
     * {@code DS000021 Start time of create consignment can not be empty}. Medido contra
     * {@code open-test} el 9-nov-2026, y es lo que habría dejado la idempotencia del alta fallando para
     * siempre: sin poder consultar, no se puede saber si el envío ya existe.
     *
     * <p>El rango de creación va en <b>epoch en milisegundos</b> y es opcional cuando se pregunta por un
     * número concreto. No puede abarcar más de siete días ({@code DS000023}).
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record GetOrder(@JsonProperty("request_no") String requestNo,
            @JsonProperty("start_time_of_create_consignment") Long desdeEpochMs,
            @JsonProperty("end_time_of_create_consignment") Long hastaEpochMs) {

        /** Consulta por número, que es el caso de la idempotencia del alta. */
        public GetOrder(String requestNo) {
            this(requestNo, null, null);
        }
    }

    /**
     * Consulta de trayectoria: {@code tr.order.tracking.get}.
     *
     * <p><b>Su único campo va en camelCase</b> —{@code deliveryOrderNo}—, al contrario que el resto de
     * la API, que es snake_case. Es la interfaz de otro servicio suyo ({@code tr.*} y no
     * {@code ds.xms.*}) y no comparte convención. Admite su número y el del proveedor, <b>no el de
     * cliente</b>.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record GetTracking(@JsonProperty("deliveryOrderNo") String deliveryOrderNo) {
    }

    /** Anulación: {@code ds.xms.order.cancel}. Los dos campos son obligatorios. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CancelOrder(@JsonProperty("request_no") String requestNo,
            @JsonProperty("cancel_reason") String cancelReason) {
    }

    /**
     * Etiqueta: {@code ds.xms.label.get}.
     *
     * <p>{@code is_print_merge} fusiona etiqueta y declaración en un solo PDF, <b>pero solo fusiona lo
     * que además se pida pieza a pieza</b>: pedir la fusión sin pedir la declaración devuelve la etiqueta
     * sola y sin avisar.
     *
     * <p><b>Aquí NO hay {@code label_size}.</b> El tamaño se elige al crear el envío, en
     * {@code label_config_info}, y no al pedir la etiqueta: mandarlo aquí es un campo que su servidor
     * descarta en silencio, así que la etiqueta saldría del tamaño por defecto y la declaración
     * fusionada no cabría. Y el número es {@code request_no}, igual que en la consulta.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record GetLabel(@JsonProperty("request_no") String requestNo,
            @JsonProperty("response_label_format") String responseLabelFormat,
            @JsonProperty("is_print_declaration_list") String isPrintDeclarationList,
            @JsonProperty("create_package_label") String createPackageLabel,
            @JsonProperty("is_print_merge") String isPrintMerge) {
    }

    /** Corrección de peso: {@code ds.xms.order.updateweight}. Solo antes de que llegue al almacén. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record UpdateWeight(@JsonProperty("request_no") String requestNo, @JsonProperty("weight") int weight) {
    }

    /**
     * Cotización: {@code ds.xms.estimated_cost.get}. <b>Solo existe en producción.</b>
     *
     * <p>El peso va en gramos. Si se manda {@code logistics_product_code}, cotiza solo esos canales —y
     * eso es lo que interesa, porque la cuenta tiene más canales abiertos que canales contratados.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record EstimatedCost(@JsonProperty("country_code") String countryCode, @JsonProperty("weight") int weight,
            @JsonProperty("length") BigDecimal length, @JsonProperty("width") BigDecimal width,
            @JsonProperty("height") BigDecimal height, @JsonProperty("cargocode") String cargoCode,
            @JsonProperty("recipient_post_code") String recipientPostCode,
            @JsonProperty("logistics_product_code") List<String> logisticsProductCode) {
    }

    /**
     * Canales abiertos de la cuenta: {@code ds.xms.logistics_product.getlist}.
     *
     * <p>{@code transport_mode} es obligatorio y el que interesa es el {@code 5} (联邮通), que es la
     * familia del canal cotizado. Sus filtros por país <b>están declarados y no funcionan</b>, así que
     * no se mandan.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record LogisticsProducts(@JsonProperty("transport_mode") String transportMode) {
    }
}
