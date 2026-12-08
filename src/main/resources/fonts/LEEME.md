# Fuentes del PDF de la factura

`DroidSansFallbackFull.ttf` — Droid Sans Fallback, de Google, con licencia **Apache 2.0**:

> Copyright © 2006-2010 Google Corp. Licensed under the Apache License, Version 2.0
> (http://www.apache.org/licenses/LICENSE-2.0).

**Para qué sirve:** openhtmltopdf solo trae fuentes latinas. Sin esta fuente, cada carácter chino de la
factura PDF se pinta como «#»: tanto la variante del proveedor como las facturas enteras en chino.
`InvoiceService.htmlAPdf` la registra como «Droid Sans Fallback», y la plantilla la pone detrás de Arial en
`font-family`, así que solo se usa para los caracteres que Arial no tiene. En cada PDF se incrustan solo
los caracteres que se usan.

**Por qué esta y no Noto Sans SC:** PDFBox 2.x necesita un TTF, y no admite ni `.ttc` ni fuentes
variables. Esta pesa 4 MB y cubre chino simplificado y tradicional, japonés y coreano.
