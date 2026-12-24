# syntax=docker/dockerfile:1.7@sha256:a57df69d0ea827fb7266491f2813635de6f17269be881f696fbfdf2d83dda33e
# Las imágenes base van por digest (la etiqueta, al lado): para actualizarlas hay que cambiar el digest.
FROM maven:3.9-eclipse-temurin-25@sha256:93b8a14ea2f412782e4e842651273b4d903e35cc496284f178fbbe2d67d00976 AS build
WORKDIR /app
COPY pom.xml .
COPY common/pom.xml common/
COPY currency/pom.xml currency/
COPY identity/pom.xml identity/
COPY messaging/pom.xml messaging/
COPY catalog/pom.xml catalog/
COPY customs/pom.xml customs/
COPY pricing/pom.xml pricing/
COPY shipping/pom.xml shipping/
COPY storefront/pom.xml storefront/
COPY orders/pom.xml orders/
COPY fulfillment/pom.xml fulfillment/
COPY partners/pom.xml partners/
COPY extras/pom.xml extras/
COPY app/pom.xml app/
COPY test-support/pom.xml test-support/
# Las dependencias, en su propia capa: así se reutiliza entre construcciones
# mientras el pom.xml no cambie, que es lo que hace que esto tarde 10 minutos en
# vez de 20. Al cambiar el pom, la capa se invalida y se vuelven a resolver.
#
# Este patrón fue el que ocultó el fallo del 27-ago-2026 —una dependencia nueva no
# llegaba al jar— pero el problema no era el patrón: era que NADIE COMPROBABA el
# resultado. La verificación de más abajo cierra ese hueco, así que se puede
# conservar la velocidad sin volver a publicar imágenes incompletas.
RUN --mount=type=cache,target=/root/.m2/repository \
    mvn -B -N dependency:go-offline
# -N: solo el padre, que es quien declara las bibliotecas de todos los módulos. Sin él, Maven buscaría
# en internet los módulos propios, que todavía no están construidos.
COPY common/src common/src
COPY currency/src currency/src
COPY identity/src identity/src
COPY messaging/src messaging/src
COPY catalog/src catalog/src
COPY customs/src customs/src
COPY pricing/src pricing/src
COPY shipping/src shipping/src
COPY storefront/src storefront/src
COPY orders/src orders/src
COPY fulfillment/src fulfillment/src
COPY partners/src partners/src
COPY extras/src extras/src
COPY app/src app/src
# El empaquetado, con el mismo repositorio montado.
#
RUN --mount=type=cache,target=/root/.m2/repository \
    mvn -B -Dmaven.test.skip=true -pl app -am package

# Comprobación de que lo declarado en el pom ha llegado de verdad al jar.
#
# Se añade porque el fallo anterior fue SILENCIOSO: la aplicación arrancó tan
# contenta sin spring-session, y solo se notó al ver que el acceso fallaba con
# varias réplicas. Una construcción que se cree correcta y produzca un artefacto
# incompleto es peor que una que falle.
# Nombres de BIBLIOTECA, no de "starter": los starter son descriptores y no
# dejan ningún jar dentro, así que buscarlos aquí siempre falla.
RUN for LIB in spring-session-core spring-session-data-redis spring-boot-session \
               spring-data-redis \
               lettuce-core spring-security-oauth2-client postgresql; do \
      jar tf app/target/dropshipping-backend-*.jar | grep -q "$LIB" \
        || { echo "FALTA EN EL JAR: $LIB"; exit 1; }; \
    done && echo "Bibliotecas críticas presentes en el jar"

# Y que viajan todos los módulos del padre, menos el propio app y el de apoyo a las pruebas, que no debe ir.
RUN jar tf app/target/dropshipping-backend-*.jar > /tmp/contenido; \
    for M in $(sed -n 's#.*<module>\(.*\)</module>.*#\1#p' pom.xml | grep -vxE 'app|test-support'); do \
      grep -q "BOOT-INF/lib/dropshipping-$M-" /tmp/contenido || { echo "FALTA EL MÓDULO: $M"; exit 1; }; \
    done; \
    ! grep -q "dropshipping-test-support" /tmp/contenido || { echo "SOBRA test-support EN EL JAR"; exit 1; }; \
    echo "Todos los módulos presentes en el jar"

# El JRE corregido de Adoptium, en su propia etapa: la imagen de ejecución no trae ni wget ni curl,
# y así la descarga la hace BuildKit verificando la suma, sin dejar el fichero en ninguna capa final.
FROM scratch AS jre-corregido
ARG TEMURIN_URL=https://github.com/adoptium/temurin25-binaries/releases/download/jdk-25.0.5.1%2B2/OpenJDK25U-jre_x64_linux_hotspot_25.0.5.1_2.tar.gz
ARG TEMURIN_SHA256=2edef9e4f81ec5ee426d023336d4cfbd7b4644e99884e7a73a6a867b70b17acf
ADD --checksum=sha256:${TEMURIN_SHA256} ${TEMURIN_URL} /jre.tgz

FROM eclipse-temurin:25-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a AS runtime

# Java4Shell (CVE-2026-114938, 17-nov-2026): escritura fuera de límites en el decodificador Base64
# del JDK, con ejecución de código en hosts x86-64 con AVX-512 VBMI. Afecta a Java 25 anterior a la
# 25.0.5.1. El 19-nov-2026 la imagen oficial `eclipse-temurin:25-jre` seguía en 25.0.5+8 —sin el
# arreglo— aunque Adoptium ya había publicado el binario corregido, así que una imagen recién
# construida salía vulnerable sin que nada avisara.
#
# Mientras la imagen oficial no traiga un JRE corregido, se sustituye por el de Adoptium (etapa
# `jre-corregido`, con su suma de comprobación). En cuanto la traiga, el bloque se salta solo. Y la comprobación del final NO
# se quita nunca: hace fallar la construcción si el JRE que va a producción es anterior al mínimo.
# ARM64 no está afectado y no se toca.
ARG JRE_MINIMO=25.0.5.1
RUN --mount=type=bind,from=jre-corregido,source=/jre.tgz,target=/tmp/jre.tgz \
    set -eu; \
    actual() { java -XshowSettings:properties -version 2>&1 | sed -n 's/^ *java.version = //p'; }; \
    vale() { [ "$(printf '%s\n%s\n' "$JRE_MINIMO" "$(actual)" | sort -V | head -1)" = "$JRE_MINIMO" ]; }; \
    if [ "$(uname -m)" = "x86_64" ] && ! vale; then \
      echo "JRE de la imagen base: $(actual), anterior a $JRE_MINIMO. Se sustituye por el de Adoptium."; \
      rm -rf "${JAVA_HOME:?}"/*; \
      tar -xzf /tmp/jre.tgz -C "$JAVA_HOME" --strip-components=1; \
    fi; \
    if [ "$(uname -m)" = "x86_64" ]; then \
      vale || { echo "EL JRE ($(actual)) ES ANTERIOR A $JRE_MINIMO: vulnerable a CVE-2026-114938"; exit 1; }; \
    fi; \
    echo "JRE en la imagen: $(actual)"

WORKDIR /app
COPY --from=build /app/app/target/dropshipping-backend-*.jar app.jar

# Usuario sin privilegios. El despliegue exige runAsNonRoot, así que una imagen
# que arranque como root no llega ni a levantar el contenedor: Kubernetes se
# niega antes de ejecutar nada.
RUN groupadd -g 10001 nexadrop \
 && useradd -u 10001 -g nexadrop -m -s /usr/sbin/nologin nexadrop \
 && chown -R nexadrop:nexadrop /app
USER 10001

# 18082, que es el puerto real por defecto de la aplicación
# (server.port -> PORT -> SERVER_PORT -> 18082). Antes ponía 18080 y no
# coincidía con nada: EXPOSE no abre puertos, pero sí engaña a quien lo lee.
EXPOSE 18082
# Segunda barrera contra Java4Shell: se apaga la ruta optimizada del decodificador Base64, que es
# donde está el fallo. El JRE de arriba ya lleva el arreglo (JDK-8393212 en las notas de Temurin
# 25.0.5.1), pero el 18-nov-2026 todavía había fuentes que no daban por confirmada esa distribución,
# y el coste de la opción es solo un Base64 algo más lento. Va en la orden de arranque y no en
# JAVA_TOOL_OPTIONS porque el despliegue redefine esa variable. Se puede retirar cuando la imagen
# oficial traiga un JRE >= 25.0.5.1 y el proveedor lo confirme.
ENTRYPOINT ["java","-XX:-UseBASE64Intrinsics","-jar","/app/app.jar"]
