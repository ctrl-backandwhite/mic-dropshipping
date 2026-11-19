package com.nexaplatform.dropshipping.infrastructure.email;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import javax.imageio.ImageIO;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Todos los correos llevan el MISMO logo que la web.
 *
 * <p>Quien recibe un correo lo compara con la pantalla de la que viene, y una cabecera distinta se lee
 * como que el correo no es de quien dice ser — que es justo lo que uno mira antes de pinchar en el
 * enlace de una factura.
 *
 * <p>Se comprueba contra los FICHEROS y no montando el servicio: lo que se rompe aquí es que alguien
 * toque una plantilla y se deje el logo, o que el PNG desaparezca del empaquetado. Las dos cosas se
 * ven leyendo, y así la prueba no cuesta un contexto de Spring.
 */
class LogoDeMarcaEnLosCorreosTest {

    private static final Path PLANTILLAS = Path.of("src/main/resources/templates/emails");
    private static final Path PAGINA_DE_BAJA = Path.of("src/main/resources/templates/pages/unsubscribe-result.html");
    private static final String CID = "cid:circle-nodes";
    private static final String BASE_COMUN = "emails/_marca";

    /**
     * La paleta ANTERIOR de los correos (azul corporativo viejo, neutros azulados, el morado de la página
     * de baja y los estados de la factura). Ninguna plantilla ni fragmento puede volver a escribirla: la
     * web ya no la usa y quien compara el correo con la pantalla lo nota. Sin distinguir mayúsculas.
     */
    private static final List<String> PALETA_VIEJA = List.of("#f4f6f9", "#e3e8ef", "#14212e", "#5c6e7c", "#9aa4b2",
            "#0c4a97", "#eaf1fb", "#fcfdfe", "#7c6cd0", "#28323c", "#e6f6ec", "#1b8a4b", "#fbf1e0", "#b7791f",
            "#1e6b52", "#f4f1fb", "rgba(12,74,151");

    /** Un color hexadecimal escrito en el marcado; el {@code &} previo descarta entidades como {@code &#183;}. */
    private static final Pattern HEXADECIMAL = Pattern.compile("(?<![&\\w])#(?:[0-9a-fA-F]{6}|[0-9a-fA-F]{3})\\b");

    /** El color del logo y de los iconos: el primario de la web. */
    private static final int PRIMARIO_RGB = 0x1f2937;

    /**
     * La plantilla de prueba de la campaña NO se mira: es un `th:replace` de una línea sobre
     * `new-products`, sin cabecera propia. Exigirle el logo obligaría a duplicarlo, que es justo lo que
     * esa plantilla evita.
     */
    private static final List<String> SIN_CABECERA_PROPIA = List.of("new-products-test.html");

    /**
     * Se recorre el DIRECTORIO, no una lista escrita a mano.
     *
     * <p>Es la corrección de un fallo real: la primera versión de esta prueba enumeraba cinco
     * plantillas, y había ocho. Las tres que faltaban dibujaban una caja azul con la letra «N» como
     * logotipo, siguieron haciéndolo después del arreglo y la prueba pasaba en verde, porque no podía
     * ver lo que no estaba en su lista. Una prueba que enumera aquello que vigila solo protege lo que
     * ya se conocía el día que se escribió; en cuanto alguien añade una plantilla, deja de cubrirla y
     * nadie se entera.
     */
    @Test
    void todaslasPlantillasDeCorreoLlevanElLogoDeLaWeb() throws IOException {
        List<String> sinLogo = new ArrayList<>();

        for (Path plantilla : plantillasDeCorreo()) {
            String nombre = plantilla.getFileName().toString();
            if (SIN_CABECERA_PROPIA.contains(nombre) || nombre.startsWith("_")) {
                continue;
            }
            // El logo vive en la base común: la plantilla lo lleva si la incluye (la prueba de renderizado
            // comprueba que, ya montado, el CID está en el correo) o si lo pinta ella misma.
            String texto = Files.readString(plantilla, StandardCharsets.UTF_8);
            if (!texto.contains(CID) && !texto.contains(BASE_COMUN)) {
                sinLogo.add(nombre);
            }
        }
        assertThat(Files.readString(PLANTILLAS.resolve("_marca.html"), StandardCharsets.UTF_8))
                .as("la base común no lleva el logo").contains(CID);

        assertThat(sinLogo).as("estas plantillas de correo no llevan el logo de la marca").isEmpty();
    }

    /**
     * Y no queda ni un rastro del logotipo viejo.
     *
     * <p>Era una caja azul con la letra «N» dentro, dibujada con estilos en línea. No basta con
     * comprobar que el logo bueno está: la factura llegó a tener LOS DOS a la vez —la caja a la
     * izquierda y el icono al lado del nombre— y desde fuera se ve como un correo con dos logotipos.
     */
    @Test
    void noQuedaNingunRastroDelLogotipoViejo() throws IOException {
        List<String> conLaCaja = new ArrayList<>();

        for (Path plantilla : plantillasDeCorreo()) {
            if (Files.readString(plantilla, StandardCharsets.UTF_8).contains(">N</div>")) {
                conLaCaja.add(plantilla.getFileName().toString());
            }
        }

        assertThat(conLaCaja).as("estas plantillas siguen pintando la caja con la letra «N»").isEmpty();
    }

    /**
     * Y el PNG tiene que estar donde el servicio lo busca. Si falta, el correo sale con el hueco de una
     * imagen rota, que es peor que no ponerla: el CID se referencia igual y no se adjunta nada.
     */
    @Test
    void elLogoEstaEmpaquetadoDondeElServicioLoBusca() throws IOException {
        ClassPathResource logo = new ClassPathResource("email-icons/circle-nodes.png");

        assertThat(logo.exists()).as("falta email-icons/circle-nodes.png").isTrue();
        assertThat(logo.contentLength()).as("el logo está vacío").isGreaterThan(200L);
    }

    /**
     * La página de baja se abre pulsando en un correo, así que cuenta como parte de la misma pantalla.
     * Ahí el icono va en SVG y no por CID: es una página, no un correo, y no hay adjuntos que
     * referenciar.
     */
    @Test
    void laPaginaDeBajaLlevaLaMismaMarcaQueLosCorreos() throws IOException {
        String html = sinComentarios(Files.readString(PAGINA_DE_BAJA, StandardCharsets.UTF_8));

        assertThat(html).as("la página de baja no pinta el icono de la marca").contains("<svg");
        assertThat(html).as("la página de baja sigue con la caja de la letra «N»").doesNotContain(">N</div>");
        assertThat(html).as("la página de baja usa un color que no es de la marca").doesNotContain("#7C6CD0");
    }

    /**
     * (a) Ni un rastro de la paleta vieja, en NINGÚN fichero: plantillas, fragmentos y página de baja,
     * comentarios incluidos. Se mira el fichero entero y no lo renderizado porque un color olvidado en una
     * rama que hoy no se pinta (un estado de la factura, un botón secundario) reaparece el día que esa
     * rama se active.
     */
    @Test
    void niUnaPlantillaNiUnFragmentoConservanLaPaletaVieja() throws IOException {
        List<String> restos = new ArrayList<>();

        for (Path fichero : ficherosDeMarcado()) {
            String texto = Files.readString(fichero, StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
            for (String viejo : PALETA_VIEJA) {
                if (texto.contains(viejo)) {
                    restos.add(fichero.getFileName() + " -> " + viejo);
                }
            }
        }

        assertThat(restos).as("colores de la paleta anterior que siguen escritos").isEmpty();
    }

    /**
     * (b) Todo color hexadecimal que aparezca en el marcado tiene que pertenecer al tema. Hoy no debería
     * quedar ninguno escrito: las plantillas piden el color por nombre. Si alguien pega uno a mano, tiene
     * que ser uno que {@link ColorDeCorreo} conoce, y lo normal será pedirlo del tema en vez de copiarlo.
     */
    @Test
    void todoColorEscritoEnLasPlantillasPerteneceAlTema() throws IOException {
        List<String> ajenos = new ArrayList<>();
        List<String> delTema = Stream.of(ColorDeCorreo.values()).map(c -> c.hex().toLowerCase(Locale.ROOT)).toList();

        for (Path fichero : ficherosDeMarcado()) {
            Matcher m = HEXADECIMAL.matcher(Files.readString(fichero, StandardCharsets.UTF_8));
            while (m.find()) {
                if (!delTema.contains(m.group().toLowerCase(Locale.ROOT))) {
                    ajenos.add(fichero.getFileName() + " -> " + m.group());
                }
            }
        }

        assertThat(ajenos).as("colores que no son del tema de los correos").isEmpty();
    }

    /**
     * (c) El PNG del logo es el aro de la web en el color primario, con fondo transparente. Se lee la
     * imagen: comprobar solo que el fichero existe dejó pasar un logo azul durante meses. Lo que se rompe
     * en producción si falla: un fondo opaco se ve como un recuadro blanco sobre la cabecera gris, y un
     * aro ausente deja el glifo suelto, que ya no es el logo de la web.
     */
    @Test
    void elLogoEsElAroDeLaWebEnElColorPrimarioYConFondoTransparente() throws IOException {
        BufferedImage logo = leer("circle-nodes");
        int ancho = logo.getWidth();
        int centro = ancho / 2;

        assertThat(logo.getColorModel().hasAlpha()).as("el PNG no tiene canal alfa").isTrue();
        assertThat(ancho).as("a 28 px en pantalla necesita al menos 2x para verse nítido").isGreaterThanOrEqualTo(56);
        assertThat(logo.getHeight()).isEqualTo(ancho);
        assertThat(alfa(logo, 0, 0)).as("la esquina es fondo: transparente").isZero();
        // El aro ocupa el borde: justo dentro del extremo superior, a mitad de ancho.
        int enElAro = logo.getRGB(centro, 2);
        assertThat(alfaDe(enElAro)).as("el aro no es opaco en su borde").isEqualTo(255);
        assertThat(enElAro & 0xFFFFFF).as("color del aro").isEqualTo(PRIMARIO_RGB);
        // Entre el aro y el glifo hay aire: a media altura, pegado al aro por dentro, no hay trazo.
        assertThat(alfa(logo, (int) (ancho * 0.14), centro)).as("el hueco entre aro y glifo está ocupado").isZero();
        assertThat(pixelesOpacos(logo)).as("todo píxel opaco es del color primario").allMatch(c -> c == PRIMARIO_RGB);
    }

    /**
     * Los iconos de estado del título llevan el mismo color y también van sobre transparente. El servicio
     * los adjunta tal cual (sin pasar por el reductor de fotos, que sí aplana a fondo blanco), así que lo
     * que se ve aquí es lo que llega.
     */
    @Test
    void losIconosDeEstadoVanEnElColorPrimarioYSobreTransparente() throws IOException {
        for (String icono : List.of("box-open", "circle-check", "money-bill-transfer", "truck", "truck-fast")) {
            BufferedImage imagen = leer(icono);

            assertThat(imagen.getColorModel().hasAlpha()).as(icono + " sin canal alfa").isTrue();
            assertThat(alfa(imagen, 0, 0)).as(icono + ": la esquina debe ser transparente").isZero();
            assertThat(pixelesOpacos(imagen)).as(icono).isNotEmpty().allMatch(c -> c == PRIMARIO_RGB);
        }
    }

    /**
     * Los comentarios se quitan ANTES de mirar el marcado.
     *
     * <p>Sin esto la prueba falla por su propia documentación: el comentario que explica de qué morado
     * venía la página menciona el color, y una búsqueda sobre el fichero entero no distingue entre
     * pintar algo de ese color y contar que ya no se pinta. Lo que se vigila es lo que se RENDERIZA.
     */
    private static String sinComentarios(String html) {
        return html.replaceAll("(?s)<!--.*?-->", "");
    }

    /** Plantillas, fragmentos y la página de baja: todo el marcado que lleva la marca. */
    private static List<Path> ficherosDeMarcado() throws IOException {
        List<Path> ficheros = new ArrayList<>(plantillasDeCorreo());
        ficheros.add(PAGINA_DE_BAJA);
        return ficheros;
    }

    private static BufferedImage leer(String icono) throws IOException {
        try (InputStream in = new ClassPathResource("email-icons/" + icono + ".png").getInputStream()) {
            return ImageIO.read(in);
        }
    }

    private static int alfa(BufferedImage imagen, int x, int y) {
        return alfaDe(imagen.getRGB(x, y));
    }

    private static int alfaDe(int argb) {
        return argb >>> 24;
    }

    /** Color (sin alfa) de cada píxel TOTALMENTE opaco; los de los bordes suavizados se ignoran. */
    private static List<Integer> pixelesOpacos(BufferedImage imagen) {
        List<Integer> colores = new ArrayList<>();
        for (int y = 0; y < imagen.getHeight(); y++) {
            for (int x = 0; x < imagen.getWidth(); x++) {
                int argb = imagen.getRGB(x, y);
                if (alfaDe(argb) == 255) {
                    colores.add(argb & 0xFFFFFF);
                }
            }
        }
        return colores;
    }

    private static List<Path> plantillasDeCorreo() throws IOException {
        try (Stream<Path> ficheros = Files.list(PLANTILLAS)) {
            return ficheros.filter(p -> p.getFileName().toString().endsWith(".html")).sorted().toList();
        }
    }
}
