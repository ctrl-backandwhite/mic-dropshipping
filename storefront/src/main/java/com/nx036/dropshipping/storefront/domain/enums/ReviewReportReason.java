package com.nx036.dropshipping.storefront.domain.enums;

/** Motivo con el que un usuario denuncia una reseña. Se guarda por NOMBRE en {@code review_report.reason}. */
public enum ReviewReportReason {
    SPAM,
    OFFENSIVE,
    NOT_RELATED,
    PERSONAL_DATA,
    OTHER
}
