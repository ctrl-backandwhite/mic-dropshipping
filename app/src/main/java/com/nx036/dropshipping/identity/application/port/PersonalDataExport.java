package com.nx036.dropshipping.identity.application.port;

import java.util.Map;
import java.util.UUID;

/** La copia de los datos personales de una cuenta. La reúne la aplicación, que es quien conoce todos los módulos. */
public interface PersonalDataExport {

    Map<String, Object> export(UUID userId);
}
