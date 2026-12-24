# Despliegue del backend

GitOps sobre k3s con Argo CD: **nadie ejecuta `docker build` ni `kubectl apply` a mano**. Se empuja
a una rama y el resto lo hace el CI (`.github/workflows/imagen.yml`).

## La rama decide el entorno

| Rama | Entorno | Overlay en `nexadrop-deploy` |
|---|---|---|
| `features` | desarrollo | `overlays/des/` |
| `develop` | preproducción | `overlays/pre/` |
| `main` | producción | `overlays/pro/` |

Una rama sin entorno asignado **falla a propósito**: el workflow corta con «la rama no tiene entorno
asignado» en vez de desplegar a un sitio cualquiera.

## Qué hace el CI

1. **Puerta de calidad**: todas las unitarias, en tres trabajos a la vez (`scripts/modules.py --grupos 3` reparte los módulos).
   Si uno sale en rojo, no se publica imagen.
2. **Construye y publica** `registry.nx036.com/nexadrop/backend:sha-<commit>`. El tag es **siempre el
   SHA**, nunca `latest` ni un número de versión: así se sabe exactamente qué código corre dónde.
3. **Escribe el tag** en `nexadrop-deploy`, reescribiendo el `newTag` del overlay que toca.
4. **Argo CD** sincroniza el clúster en unos minutos.

Se construye con **Java 25**. Secretos del CI: `HARBOR_USUARIO`, `HARBOR_SECRETO`, `DESPLIEGUE_SSH`.

Además hay `snyk-security.yml` y `sonarcloud.yml`: **no despliegan**, pero fallan en el mismo push y
conviene no confundir su rojo con el del despliegue. Desde el 23-oct-2026 `snyk-security.yml` **cierra
de verdad**: `snyk test --severity-threshold=high` FALLA el workflow si hay una dependencia con
vulnerabilidad alta o crítica sin parche ni supresión justificada en `.snyk` (antes todo acababa en
`|| true` y solo monitorizaba). Como no bloquea la imagen, su rojo sale como check fallido en el PR
hacia `main` —que es donde se decide lo que llega a producción—, no como un despliegue caído.
**Requiere el secret `SNYK_TOKEN`** (token gratuito en snyk.io): sin él la puerta se SALTA con un aviso
en vez de bloquear, para no dejar el workflow siempre en rojo por un 401 de autenticación en vez de por
un hallazgo real. Mientras no se configure, Snyk no protege nada.

## Empujar NO es desplegar

Dos averías reales lo demuestran: una imagen se publicó **sin que se escribiera el tag** y el
entorno siguió sirviendo lo anterior sin que nada lo dijera; y el CI murió **a los dos segundos**
durante días por un problema de facturación de GitHub, mientras en el repositorio todo se veía
verde.

Después de cada push:

```bash
gh run list --limit 3                      # ¿arrancó y terminó bien?
```

Inspeccionar el clúster necesita acceso SSH al VPS, que **no forma parte de este repositorio**: se
configura aparte y no todo el mundo lo tiene. Con un clon suelto se construye, se prueba y se
despliega; comprobar los pods requiere ese acceso. Cuando lo tengas:

```bash
kubectl -n nexadrop-pro get deploy -o \
  custom-columns=D:.metadata.name,IMAGEN:.spec.template.spec.containers[0].image,LISTOS:.status.readyReplicas
```

**Una conexión SSH por comando hace que fail2ban banee la IP**: agrupa todo en una sola llamada.

## Dos trampas del despliegue

- **Un despliegue corta la repoblación del índice de búsqueda.** Corre dentro del proceso, así que
  el pod se la lleva por delante. Desde el 12-oct-2026 el arranque siguiente la reanuda solo, pero
  la pasada entera se pierde: no despliegues mientras se está repoblando.
- **Las bases de datos no van en k3s**: corren en Compose sobre el host, así que un despliegue no
  las toca — y tampoco las repara.

## Un pod nuevo no entra hasta estar caliente (18-dic-2026)

La sonda de preparación (`readiness`) mira la base **y** `calentamientoDeArranque`. Al arrancar, el pod
tarifica el catálogo para las combinaciones de `nexadrop.catalogo.precalentar-combinaciones` (la caché de
precios vive en la memoria de cada JVM) y calienta la portada; hasta entonces responde `OUT_OF_SERVICE` y
Kubernetes sigue mandando el tráfico a los pods viejos. Con fallo, o pasados
`nexadrop.arranque.calentar-max-segundos` (120), acepta igual. En el registro: `[ARRANQUE] Precios y portada
calientes en N ms`. Se apaga con `ARRANQUE_CALENTAR=false` (lo lleva `backend-espejado`, que no atiende al
escaparate).

Antes, el pod entraba a los ~80 s con la caché vacía y, al terminar de cambiar las réplicas, la tienda
tardaba de 3 a 26 s por petición durante minutos. La pausa antes de apagar los pods viejos (`preStop`) y el
plazo de gracia están en `nexadrop-deploy`.

## Avisos push de la app: secreto de Firebase (17-dic-2026)

Los avisos push salen **directamente por Firebase Cloud Messaging (HTTP v1)**; ya no se usa el servicio de Expo
ni hace falta salir a `exp.host`. El backend necesita para ello, en PRE y en PRO:

| Qué | Dónde | Valor |
|---|---|---|
| `NEXADROP_PUSH_ENABLED` | ConfigMap (ya está) | `true` |
| `NEXADROP_FCM_PROJECT_ID` | opcional; por defecto `nx036-fc8b0` | id del proyecto de Firebase |
| **`NEXADROP_FCM_CREDENTIALS`** | **Secreto de Kubernetes** (variable de entorno del backend, `secretKeyRef`) | el **JSON completo** de la clave de la cuenta de servicio de Firebase (rol «Firebase Cloud Messaging API Admin» / `firebase.messaging`) |

El secreto **no está creado**: lo crea el titular con la clave que genere en Firebase. Sin él el backend **arranca
igual** con el push desactivado y deja un aviso en el registro («Push desactivado: falta la credencial de Firebase»).
Salida a red: `fcm.googleapis.com` y `oauth2.googleapis.com` por HTTPS.
