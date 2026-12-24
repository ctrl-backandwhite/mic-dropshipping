package com.nx036.dropshipping.storefront.domain.enums;

/** Estado de una denuncia de reseña. Se guarda por NOMBRE en {@code review_report.status}. */
public enum ReviewReportStatus {

    /** Pendiente de que un administrador la mire. */
    OPEN,

    /** El administrador la descartó: la reseña se queda. */
    DISMISSED,

    /** Se actuó: la reseña se ocultó. */
    ACTIONED
}
