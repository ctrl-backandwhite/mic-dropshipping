package com.nx036.dropshipping.identity.application.port;

import java.util.Map;

/** Encola un correo de la cuenta (alta, código, aviso de acceso). Lo envía el módulo de mensajería. */
public interface AccountMailer {

    void send(String to, String subject, String template, Map<String, Object> vars);
}
