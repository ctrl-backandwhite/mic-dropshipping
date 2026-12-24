# Normas del backend

## NORMA OBLIGATORIA: todo desarrollo lleva sus pruebas

**Ningún cambio de código se da por terminado sin las pruebas que lo cubren.** No es una
recomendación ni algo que se deje para una tarea posterior: las pruebas se escriben en el mismo
trabajo que el código, y el trabajo no está hecho hasta que existen y pasan.

Aplica a todo: funcionalidad nueva, corrección de fallos, refactorizaciones y cambios de
configuración que alteren comportamiento.

### Cómo se aplica

- **Fallo corregido → prueba que lo reproduce.** Primero en rojo, comprobando que falla por el
  motivo esperado; después el arreglo; después en verde. Una prueba escrita después del arreglo
  pasa a la primera y no demuestra nada.
- **Código nuevo → prueba de cada conducta observable**, incluidos los bordes: nulos, cero,
  negativos, decimales, desbordamiento, colecciones vacías y el camino de error. El caso feliz
  solo no basta.
- **La cobertura no baja del 80 %.** Es el umbral del quality gate de SonarCloud sobre código
  nuevo, y cruzarlo hacia abajo rompe la construcción.

### Comandos

```bash
scripts/modules.py       # lo de cada día: las unitarias de los módulos a los que alcanza tu cambio (--ver, --it, --todo)
mvn test                 # todas las unitarias (surefire)
mvn verify               # incluye los *IT con Testcontainers (failsafe) y genera JaCoCo; antes de cada entrega
```

Se lanzan desde la raíz. El proyecto va por módulos: el mapa y las reglas, en
[`docs/ARQUITECTURA.md`](docs/ARQUITECTURA.md#módulos).

- **Una prueba que recorra el código usa `SourceTree.mainJava()`**, nunca `Path.of("src/main/java")`: eso solo ve su propio
  módulo y seguiría en verde sin mirar los demás.
- **Una prueba de integración nueva lleva `@Tag` con los módulos que cubre**: sin él, `scripts/modules.py --it` no la elige.
- **Un nombre de clase, método o parámetro dentro de un texto** (`T(com.nx036…)` en `@Cacheable`) va entero en una línea. El compilador no lo
  comprueba; lo hace `ClassNamesInExpressionsTest`.

### Formateo

```bash
mvn formatter:format impsort:sort        # formatea Y limpia imports
mvn formatter:validate impsort:check     # comprueba sin tocar nada
```

**Son dos plugins y hacen falta los dos.** `formatter` recoloca código pero no toca los imports, así
que un import huérfano sobrevivía a cualquier pasada de formato por mucho que se repitiera. De eso se
encarga `impsort`, que además los ordena. Ejecutar solo el primero deja el trabajo a medias.

Los tests de integración terminan en `*IT` y **solo corren con `mvn verify`**, nunca con
`-Dtest=`. Para lanzar uno suelto:

```bash
mvn verify -Dit.test=MiClaseIT -Dtest=ZZZSinTests -Dsurefire.failIfNoSpecifiedTests=false
```

Ojo: no existe `./mvnw` en este repositorio. Se usa `mvn` del sistema.

### Qué hace buena a una prueba aquí

- El nombre describe **una conducta observable**, no un detalle de implementación. Mal:
  «testCalculaPrecio». Bien: «con MOQ mayor que uno el margen se aplica a la mitad».
- Se afirma sobre el resultado que ve quien usa el sistema, no sobre el simulacro. Comprobar el
  cuerpo de una petición sí vale cuando el dato enviado es lo que importa.
- Los casos que no son evidentes llevan un comentario explicando **qué se rompería en producción**
  si esa prueba fallara. Varias de las pruebas de este repositorio documentan así fallos reales que
  costaron dinero; ese comentario es lo que impide que se vuelvan a introducir.

### Que la batería siga siendo rápida

La suite tarda **unos 2-3 minutos para unas 4.150 pruebas**. Ese número hay que defenderlo a medida que se
añaden pruebas, y se defiende escribiéndolas bien, no con trucos de configuración.

**Lo que hay que evitar al escribir una prueba nueva:**

- **No regenerar material criptográfico en cada prueba.** Un par RSA de 2048 bits cuesta unos 0,7 s.
  Generarlo en `@BeforeEach` lo multiplica por el número de pruebas de la clase; en agosto de 2026
  dos clases se llevaban así ~10 s de la batería. Una clave de prueba es dato inmutable: va en un
  `static final` que se genera una vez. Lo mismo aplica a BCrypt y a cualquier derivación de clave.
- **Nada de `Thread.sleep` ni esperas por reloj.** Si hay que esperar a algo, se espera a la
  condición, no al tiempo. La norma sigue en pie, pero **ya hay una excepción viva** y conviene
  saberlo en vez de creer que la batería está limpia:
  `ResilientOidcIdTokenDecoderFactoryTest:201`. O se corrige ese test o se documenta por qué no
  puede corregirse; lo que no vale es seguir diciendo que no hay ninguna.
- **`@SpringBootTest` solo en los `*IT`.** Levantar el contexto de Spring en una prueba unitaria
  cuesta segundos; hoy no queda ninguna unitaria que lo haga. Una prueba unitaria construye su clase con
  `new` y simulacros.
- **Vigila el coste por prueba.** Si una clase supera el segundo por prueba, casi siempre es que
  monta algo caro que podría compartirse.

**Lo que NO hay que hacer: paralelizar surefire.** Se midió el 19-ago-2026 y **empeora**:

| Configuración | Tiempo |
|---|---|
| `forkCount=1` (la actual) | **2:37** |
| `forkCount=4` | 3:33 |
| `forkCount=1C` (8 forks) | 3:28 |

Con 388 clases pequeñas, el arranque de cada JVM extra —carga de clases más el agente de ByteBuddy
de Mockito— cuesta más de lo que se gana solapando. Y paralelizar **por hilos** dentro de un mismo
JVM está directamente descartado: 5 clases usan `mockStatic`, que sustituye estáticos de forma global
al proceso, y 16 manipulan `SecurityContextHolder`, `PricingCountryHolder` o `LocaleHolder`. Con
hilos compartiendo JVM aparecerían fallos intermitentes imposibles de reproducir.

Ojo también con `-T1C`: este proyecto es **de un solo módulo**, así que esa bandera no hace nada.

## NORMA OBLIGATORIA: todo cambio actualiza la documentación y la memoria

Un cambio **no está terminado** hasta que la documentación que lo describe dice la verdad. Va en el
**mismo commit**, no en uno posterior «de documentación»: si van separados, el segundo no llega.

- ¿Tocaste una ruta, un campo o una cabecera de la API? → `docs/api/INTEGRATION.md`
- ¿El despliegue, las ramas o los entornos? → `docs/DESPLIEGUE.md`
- ¿Una norma, una versión o una cifra de este repositorio? → este mismo fichero
- ¿Cómo se arranca o se prueba? → el `README.md`
- ¿Una decisión, o algo que te hizo perder tiempo y volverá a pasar? → una **memoria** del proyecto

**Si una frase deja de ser cierta, se corrige o se borra**; no se añade otra debajo dejando la vieja,
porque entonces hay dos versiones y ninguna fiable. Y **las cifras se cuentan antes de escribirlas**.

Lo que cuesta no hacerlo, medido el 25-sep-2026: el contrato de la API documentaba un campo de pago
que no existe en el código, y cualquiera que integrara siguiéndolo no encontraba nada.

## Otras normas del repositorio

- **Imports, no nombres completos en línea.** Se importa la clase; no se escribe el paquete entero
  dentro del código.
- **Nombres en inglés**: clases, métodos, variables, módulos y pruebas, con el vocabulario de `docs/GLOSARIO.md`. Comentarios,
  documentación y `@DisplayName`, en español. No se tocan los nombres que salen del código: JSON, columnas, enums guardados.
- **Al renombrar un campo, mira los avisos de MapStruct** («Unmapped target property»): si solo cambia un lado, el dato se pierde
  sin error.
- **Tipos explícitos, nada de `var`.**
- **Constantes en `enum`, no en `Map`.**
- **Ningún mensaje en duro.** Todo texto que lea una persona vive en un enum que implementa `MessageCode`, con sus 8
  traducciones: `ErrorCode` si el código se publica con nombre propio en la API, y si no, el del módulo
  (`OrderErrorCode`, `CouponMessage`…), que conserva el código de su familia (BR001, ENF001…). Añadir un mensaje es añadir una
  constante; los datos van como `{0}`, `{1}`: `new BusinessException(OrderErrorCode.X, dato)`. Lo que solo ayuda a diagnosticar
  va en `.because("…")`: al registro, nunca a la respuesta. En una validación, `message = "NOMBRE_DE_ValidationMessage"`.
  Lo vigilan `HardcodedMessageTest` y `EightLanguageTextsTest`. En una prueba se comprueba el código, no el texto.
- **Los secretos van con el prefijo `nexadrop`**; un `@Value` sin él aborta el arranque a propósito.

**Lo que NO hay que hacer: compartir un solo Postgres entre contextos.** Se probó el 19-ago-2026 y
**rompe la batería de integración**: 23 pruebas en rojo. La idea era tentadora —siete clases `*IT`
fuerzan su propio contexto de Spring con `@MockitoBean` o `@TestPropertySource`, y cada contexto
levanta su Postgres y repite las 178 migraciones de Liquibase—, pero convertir el contenedor de
`TestContainersConfiguration` en un `static final` compartido falla por dos motivos:

- **Se pierden los datos de referencia.** `BaseIntegration` vacía las tablas antes de cada prueba, y
  eso se lleva también las filas que siembran las migraciones. Con un contenedor por contexto no se
  notaba, porque el contexto siguiente volvía a migrar; con la base compartida, Liquibase encuentra su
  tabla de cambios poblada y no repone nada. Síntoma: `DestinationTaxCoverageIT` con
  `expected: 90 but was: 0`.
- **Los datos cifrados dejan de leerse.** Los JWK guardados en la base se cifran con la clave maestra
  del contexto que los escribió, y otro contexto no puede descifrarlos. Síntoma:
  `AEADBadTagException: Tag mismatch` dentro de `JwkKeyService.toRsaKey`.

Si algún día se retoma, la vía es aislar por **esquema o base distinta por contexto** dentro del mismo
contenedor, nunca compartir la misma.

## NORMA IMPERATIVA: el código muerto se elimina, no se comenta ni se deja «por si acaso»

**Si al pasar por un fichero se ve código que no se está usando, se borra en ese momento.** No es
opcional ni se aparca para una tarea de limpieza que no llega nunca.

Cuenta como código muerto:

- Imports, variables y constantes que nadie usa.
- Parámetros y propiedades que se declaran, se pasan desde quien llama y no se leen en el cuerpo. Se
  quitan de los TRES sitios: la firma, el tipo y la llamada. Dejarlos solo en la firma hace creer al
  siguiente que el dato importa.
- Funciones, componentes y ramas de código a los que no llega nadie.
- Ficheros enteros que ya no se importan.

**Por qué es imperativo y no una preferencia:** el código que no se ejecuta sigue costando. Se lee,
se mantiene, aparece en las búsquedas, se refactoriza por error y hace ruido en el análisis estático
—donde además tapa los avisos que sí importan—. Y un parámetro que se pasa y no se usa es peor que
inútil: es una mentira sobre lo que hace la función.

**Cómo se hace bien:** antes de borrar, comprobar que de verdad nadie lo usa (búsqueda en todo el
repositorio, no solo en el fichero). Si algo se retira temporalmente y va a volver, se comenta con la
fecha y el motivo —eso NO es código muerto, es una decisión anotada—; todo lo demás se borra.
