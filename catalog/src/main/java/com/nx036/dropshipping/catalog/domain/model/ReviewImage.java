package com.nx036.dropshipping.catalog.domain.model;

import java.util.UUID;

/** Foto visible de una reseña (las ocultas por el administrador no llegan al dominio de lectura). */
public record ReviewImage(UUID id, String url, int width, int height) {
}
