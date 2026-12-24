import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.geom.Area;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;

/**
 * Genera los PNG de {@code messaging/src/main/resources/email-icons/} a partir de los glifos oficiales de
 * FontAwesome Free (CC BY 4.0) guardados en {@code glifos.tsv}.
 *
 * <p>Se ejecuta con el JDK, sin dependencias, desde la carpeta {@code backend/}:
 *
 * <pre>java tools/email-icons/GenerarIconosCorreo.java</pre>
 *
 * <p>Por qué existe: los correos no pueden llevar SVG ni fuentes de iconos (Gmail los bloquea), así que
 * cada icono viaja como PNG adjunto por CID. Si el color de la marca cambia, se cambia {@link #COLOR} y
 * se vuelve a ejecutar; retocar PNG a mano deja la marca desincronizada de la web.
 *
 * <p>El logo reproduce la utilidad {@code marca-icono} del escaparate (styles.css): el glifo
 * {@code circle-nodes} de 1 em dentro de un aro de 1,45 em de diámetro y 0,11 em de grosor. Los PNG
 * salen con fondo TRANSPARENTE: el correo se pinta sobre cabeceras de distinto color.
 */
public final class GenerarIconosCorreo {

    /** Color primario de la web (tema claro). Debe coincidir con {@code ColorDeCorreo.PRIMARIO}. */
    private static final Color COLOR = new Color(0x1f, 0x29, 0x37);

    /** El logo se pinta a 28 px en las plantillas; se genera a 4x para que se vea nítido en pantallas densas. */
    private static final int LOGO_PX = 112;
    private static final double AIRE_ARO = 1.45;
    private static final double GROSOR_ARO = 0.11;

    /** Iconos de estado: 128 px, con el glifo ajustado a 104 (margen de 12 a cada lado, como los anteriores). */
    private static final int ICONO_PX = 128;
    private static final double ICONO_GLIFO_PX = 104;

    private static final Pattern TOKEN = Pattern.compile("[a-zA-Z]|-?(?:\\d+\\.?\\d*|\\.\\d+)(?:e-?\\d+)?");

    private GenerarIconosCorreo() {
    }

    public static void main(String[] args) throws IOException {
        Path herramientas = Path.of("tools/email-icons");
        Path destino = Path.of("messaging/src/main/resources/email-icons");
        List<String> lineas = Files.readAllLines(herramientas.resolve("glifos.tsv"));
        for (String linea : lineas) {
            if (linea.isBlank()) {
                continue;
            }
            String[] c = linea.split("\t");
            String nombre = c[0];
            double ancho = Double.parseDouble(c[1]);
            double alto = Double.parseDouble(c[2]);
            Path2D glifo = parsear(c[3]);
            BufferedImage imagen = "circle-nodes".equals(nombre) ? logo(glifo) : icono(glifo, ancho, alto);
            ImageIO.write(imagen, "png", destino.resolve(nombre + ".png").toFile());
            System.out.println("generado " + nombre + ".png " + imagen.getWidth() + "x" + imagen.getHeight());
        }
    }

    private static BufferedImage logo(Path2D glifo) {
        double em = LOGO_PX / AIRE_ARO;
        double grosor = GROSOR_ARO * em;
        Area aro = new Area(new Ellipse2D.Double(0, 0, LOGO_PX, LOGO_PX));
        aro.subtract(new Area(new Ellipse2D.Double(grosor, grosor, LOGO_PX - 2 * grosor, LOGO_PX - 2 * grosor)));
        BufferedImage img = lienzo(LOGO_PX);
        Graphics2D g = preparar(img);
        g.fill(aro);
        double escala = em / 512.0;
        AffineTransform t = new AffineTransform();
        t.translate((LOGO_PX - 512 * escala) / 2, (LOGO_PX - 512 * escala) / 2);
        t.scale(escala, escala);
        g.fill(t.createTransformedShape(glifo));
        g.dispose();
        return img;
    }

    private static BufferedImage icono(Path2D glifo, double ancho, double alto) {
        double escala = ICONO_GLIFO_PX / Math.max(ancho, alto);
        BufferedImage img = lienzo(ICONO_PX);
        Graphics2D g = preparar(img);
        AffineTransform t = new AffineTransform();
        t.translate((ICONO_PX - ancho * escala) / 2, (ICONO_PX - alto * escala) / 2);
        t.scale(escala, escala);
        g.fill(t.createTransformedShape(glifo));
        g.dispose();
        return img;
    }

    private static BufferedImage lienzo(int px) {
        return new BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB);
    }

    private static Graphics2D preparar(BufferedImage img) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(COLOR);
        return g;
    }

    // ---------------------------------------------------------------------------------------------
    // Intérprete mínimo de «d» de SVG: M L H V C S Q T A Z, en absoluto y relativo.
    // ---------------------------------------------------------------------------------------------

    private static Path2D parsear(String d) {
        Matcher m = TOKEN.matcher(d);
        List<String> tokens = m.results().map(java.util.regex.MatchResult::group).toList();
        Path2D.Double p = new Path2D.Double(Path2D.WIND_NON_ZERO);
        int i = 0;
        char cmd = 0;
        double x = 0, y = 0, inicioX = 0, inicioY = 0, ultCx = 0, ultCy = 0;
        char anterior = 0;
        while (i < tokens.size()) {
            String t = tokens.get(i);
            if (Character.isLetter(t.charAt(0))) {
                cmd = t.charAt(0);
                i++;
                if (cmd == 'z' || cmd == 'Z') {
                    p.closePath();
                    x = inicioX;
                    y = inicioY;
                    anterior = cmd;
                    continue;
                }
            }
            boolean rel = Character.isLowerCase(cmd);
            char c = Character.toUpperCase(cmd);
            switch (c) {
                case 'M' -> {
                    double nx = num(tokens, i++) + (rel ? x : 0);
                    double ny = num(tokens, i++) + (rel ? y : 0);
                    p.moveTo(nx, ny);
                    x = nx;
                    y = ny;
                    inicioX = nx;
                    inicioY = ny;
                    cmd = rel ? 'l' : 'L'; // los pares siguientes de un M son L implícitos
                }
                case 'L' -> {
                    x = num(tokens, i++) + (rel ? x : 0);
                    y = num(tokens, i++) + (rel ? y : 0);
                    p.lineTo(x, y);
                }
                case 'H' -> {
                    x = num(tokens, i++) + (rel ? x : 0);
                    p.lineTo(x, y);
                }
                case 'V' -> {
                    y = num(tokens, i++) + (rel ? y : 0);
                    p.lineTo(x, y);
                }
                case 'C' -> {
                    double x1 = num(tokens, i++) + (rel ? x : 0), y1 = num(tokens, i++) + (rel ? y : 0);
                    double x2 = num(tokens, i++) + (rel ? x : 0), y2 = num(tokens, i++) + (rel ? y : 0);
                    double nx = num(tokens, i++) + (rel ? x : 0), ny = num(tokens, i++) + (rel ? y : 0);
                    p.curveTo(x1, y1, x2, y2, nx, ny);
                    ultCx = x2;
                    ultCy = y2;
                    x = nx;
                    y = ny;
                }
                case 'S' -> {
                    boolean previaCubica = anterior == 'C' || anterior == 'S';
                    double x1 = previaCubica ? 2 * x - ultCx : x, y1 = previaCubica ? 2 * y - ultCy : y;
                    double x2 = num(tokens, i++) + (rel ? x : 0), y2 = num(tokens, i++) + (rel ? y : 0);
                    double nx = num(tokens, i++) + (rel ? x : 0), ny = num(tokens, i++) + (rel ? y : 0);
                    p.curveTo(x1, y1, x2, y2, nx, ny);
                    ultCx = x2;
                    ultCy = y2;
                    x = nx;
                    y = ny;
                }
                case 'A' -> {
                    double rx = num(tokens, i++), ry = num(tokens, i++), rot = num(tokens, i++);
                    boolean grande = num(tokens, i++) != 0, barrido = num(tokens, i++) != 0;
                    double nx = num(tokens, i++) + (rel ? x : 0), ny = num(tokens, i++) + (rel ? y : 0);
                    arco(p, x, y, rx, ry, rot, grande, barrido, nx, ny);
                    x = nx;
                    y = ny;
                }
                default -> throw new IllegalArgumentException("Comando SVG no soportado: " + cmd);
            }
            anterior = c;
        }
        return p;
    }

    private static double num(List<String> tokens, int i) {
        return Double.parseDouble(tokens.get(i));
    }

    /** Arco elíptico SVG (apéndice F.6.5 de la especificación) convertido a cúbicas de Bézier. */
    private static void arco(Path2D.Double p, double x1, double y1, double rx, double ry, double gradosRot,
            boolean grande, boolean barrido, double x2, double y2) {
        if (rx == 0 || ry == 0) {
            p.lineTo(x2, y2);
            return;
        }
        rx = Math.abs(rx);
        ry = Math.abs(ry);
        double phi = Math.toRadians(gradosRot), cosP = Math.cos(phi), sinP = Math.sin(phi);
        double dx = (x1 - x2) / 2, dy = (y1 - y2) / 2;
        double x1p = cosP * dx + sinP * dy, y1p = -sinP * dx + cosP * dy;
        double lambda = x1p * x1p / (rx * rx) + y1p * y1p / (ry * ry);
        if (lambda > 1) {
            double s = Math.sqrt(lambda);
            rx *= s;
            ry *= s;
        }
        double num = rx * rx * ry * ry - rx * rx * y1p * y1p - ry * ry * x1p * x1p;
        double den = rx * rx * y1p * y1p + ry * ry * x1p * x1p;
        double coef = (grande == barrido ? -1 : 1) * Math.sqrt(Math.max(0, num / den));
        double cxp = coef * rx * y1p / ry, cyp = -coef * ry * x1p / rx;
        double cx = cosP * cxp - sinP * cyp + (x1 + x2) / 2, cy = sinP * cxp + cosP * cyp + (y1 + y2) / 2;
        double th1 = Math.atan2((y1p - cyp) / ry, (x1p - cxp) / rx);
        double th2 = Math.atan2((-y1p - cyp) / ry, (-x1p - cxp) / rx);
        double delta = th2 - th1;
        if (barrido && delta < 0) {
            delta += 2 * Math.PI;
        } else if (!barrido && delta > 0) {
            delta -= 2 * Math.PI;
        }
        int segmentos = (int) Math.ceil(Math.abs(delta) / (Math.PI / 2) - 1e-9);
        double paso = delta / segmentos;
        double k = 4.0 / 3.0 * Math.tan(paso / 4);
        double t = th1;
        for (int s = 0; s < segmentos; s++) {
            double c1 = Math.cos(t), s1 = Math.sin(t), c2 = Math.cos(t + paso), s2 = Math.sin(t + paso);
            double[] a = punto(cx, cy, rx, ry, cosP, sinP, c1 - k * s1, s1 + k * c1);
            double[] b = punto(cx, cy, rx, ry, cosP, sinP, c2 + k * s2, s2 - k * c2);
            double[] e = punto(cx, cy, rx, ry, cosP, sinP, c2, s2);
            p.curveTo(a[0], a[1], b[0], b[1], e[0], e[1]);
            t += paso;
        }
    }

    private static double[] punto(double cx, double cy, double rx, double ry, double cosP, double sinP, double u,
            double v) {
        double px = rx * u, py = ry * v;
        return new double[]{cosP * px - sinP * py + cx, sinP * px + cosP * py + cy};
    }
}
