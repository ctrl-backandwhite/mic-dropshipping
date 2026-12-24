package com.nx036.dropshipping.infrastructure.integration.translation;

public interface TranslationProvider {
    String name();

    boolean available();

    String translate(String text, String sourceLang, String targetLang);
}
