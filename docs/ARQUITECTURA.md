# Arquitectura del backend

Un **solo módulo** de Spring Boot —no microservicios, aunque el repositorio se llame
`mic-dropshipping`— con unos 1.150 ficheros Java repartidos en cuatro capas.

## Las cuatro capas, y hacia dónde apuntan

```
api  ──▶  application  ──▶  domain  ◀──  infrastructure
```

| Capa | Qué hay | Cuánto |
|---|---|---|
| `api/` | Controladores, DTOs, mapeadores y el manejo de errores. Es el **contrato**. | ~384 |
| `application/` | Casos de uso y servicios: es donde vive la regla de negocio. | ~180 |
| `domain/` | Entidades, enumerados, puertos de repositorio y los tipos de dinero. Sin Spring. | ~147 |
| `infrastructure/` | Todo lo que habla con el exterior: base, buscador, mensajería, pasarelas. | ~442 |

`domain` no conoce a nadie. `infrastructure` implementa sus puertos. Un caso de uso que importe algo
de `infrastructure` directamente está saltándose el diseño.

## Con qué habla

- **PostgreSQL** por JPA, con el esquema versionado en **Liquibase** (`resources/db/changelog`).
  Las migraciones tienen trampas propias: `.claude/rules/migraciones.md`.
- **OpenSearch** como motor de búsqueda, con un índice versionado por esquema. El listado NO pasa
  por él —va por SQL—, así que un índice roto no vacía el catálogo: solo rompe el buscador.
- **Redis** para caché y para la sesión.
- **Kafka** para el bus de catálogo entre entornos. Ojo: un consumidor que falla **no avisa**.
- **MinIO** para las imágenes espejadas.
- **Stripe** y **PayPal** para el cobro; **YunExpress** para el envío.

Cada integración vive en `infrastructure/integration/<nombre>`: `search`, `payment`, `fulfillment`,
`storage`, `translation`, `currency`, `bus`, `crawler`, `chat`, `push`, `shop`, `pricing`, `locale`.

## Lo que conviene saber antes de buscar

- **El precio se calcula ENTERO aquí.** El escaparate no recalcula nada: recibe el importe ya
  formateado. El modelo —que ha cambiado varias veces— está en `.claude/rules/precio-y-margen.md`.
- **El catálogo entra por alta masiva**, y esa operación **borra lo que no mandas**:
  `.claude/rules/catalogo.md`.
- **El contrato de la API es público** para socios: `docs/api/INTEGRATION.md`. Cambiarlo rompe a
  quien ya integró.
- **Los secretos llevan el prefijo `nexadrop`** y, sin él, el arranque aborta a propósito.

## Dónde NO buscar

- **No hay microservicios.** Si buscas otro servicio, no existe: está todo aquí.
- **Las bases de datos y el resto de servicios con estado no corren en el clúster**, sino en Compose
  sobre el host. Un despliegue no los toca.
- **El stock no existe como tal**: es dropshipping y no se agota.
