package com.nexaplatform.dropshipping.domain.enums;

/** Qué decide el administrador ante una denuncia. */
public enum ReviewReportAction {

    /** Oculta la reseña con la moderación de siempre y cierra todas las denuncias abiertas de ella. */
    HIDE_REVIEW,

    /** Descarta SOLO esa denuncia. */
    DISMISS
}
