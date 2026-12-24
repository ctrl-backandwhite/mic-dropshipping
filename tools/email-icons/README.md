# Iconos de los correos

Genera los PNG de `app/src/main/resources/email-icons/` (logo con aro y iconos de estado) a partir de los
glifos oficiales de FontAwesome Free 7.3.1 (CC BY 4.0) guardados en `glifos.tsv`.

```bash
cd backend && java tools/email-icons/GenerarIconosCorreo.java
```

Solo hace falta el JDK (25): no hay dependencias ni nada que instalar.

- **Color**: `#1f2937`, el primario de la web. Está en `COLOR` del script y debe coincidir con
  `ColorDeCorreo.PRIMARIO`; `LogoDeMarcaEnLosCorreosTest` lee los PNG y falla si no coinciden.
- **Logo** (`circle-nodes.png`, 112x112): el glifo dentro del aro de la utilidad `marca-icono` del
  escaparate (aro de 1,45 em y 0,11 em de grosor). Las plantillas lo pintan a 28 px, así que sale a 4x.
- **Iconos de estado** (128x128): glifo ajustado a 104 px, centrado. Todos con fondo transparente.
- `glifos.tsv` (nombre, ancho, alto del viewBox, trazo `d`) se extrajo de
  `front-nx036/node_modules/@fortawesome/free-solid-svg-icons` (`definition.icon[0..4]`). Para añadir un
  icono, añade su línea ahí y vuelve a ejecutar el script.

Los iconos viajan como adjunto inline (CID) tal cual: `EmailQueueService` los lee del classpath sin
pasarlos por `EmailImageThumbnailer`, que es el que aplana a fondo blanco las fotos de producto.
