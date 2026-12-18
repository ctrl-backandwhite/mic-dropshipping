package com.nexaplatform.dropshipping.domain.enums;

import com.nexaplatform.dropshipping.api.exception.ErrorCode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Guardia de los textos que el servidor enseña a una persona: todos los enums de etiquetas y los
 * {@link ErrorCode} deben estar en los 8 idiomas, sin huecos, con las mismas variables en cada uno y
 * escritos con la tipografía y el trato de su idioma.
 *
 * <p>Qué se rompería en producción si falla: un comprador alemán recibiría un correo con un hueco o con el
 * texto en español; un {"{order}"} que falta en un idioma saldría sin número de pedido; un chino vería comas
 * ASCII pegadas a los ideogramas; y un portugués leería a la vez «o seu pedido» y «o teu plano».
 */
class TextosOchoIdiomasTest {

    private static final String[] IDIOMAS = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"};
    private static final Pattern CJK = Pattern.compile("[\\u4e00-\\u9fff]");
    private static final Pattern VARIABLE = Pattern.compile("\\{[a-zA-Z]+}|%[sd]");
    /** Signos ASCII pegados a un ideograma: en chino van de ancho completo. */
    private static final Pattern ASCII_JUNTO_A_CJK = Pattern
            .compile("[\\u4e00-\\u9fff][,;:!?()]|[,;:!?()][\\u4e00-\\u9fff]|\\([\\u4e00-\\u9fff]|[\\u4e00-\\u9fff]\\)");
    /** Formas de «tu» y del portugués de Brasil: el portugués de la plataforma es de Portugal y de usted. */
    private static final Pattern PT_INCORRECTO = Pattern.compile(
            "(?U)\\b(teu|tua|teus|tuas|tens|podes|queres|quiseres|ativaste|contrataste|utilizaste|escolhes|escolhe|"
                    + "tenta|entra|introduz|verifica|contacta|achas|manténs|você|Você|Seu|Obrigado por escolheres|"
                    + "Acompanhar meu|bem-vindo)\\b");
    /** El alemán de la plataforma tutea. */
    private static final Pattern DE_USTED = Pattern.compile("(?U)\\b(Sie|Ihr|Ihre|Ihren|Ihrem|Ihnen|Ihrer)\\b");

    /** Un texto con su nombre, en los 8 idiomas en orden. */
    private record Texto(String nombre, List<String> idiomas) {
    }

    private static List<Texto> todos() throws Exception {
        List<Texto> out = new ArrayList<>();
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition d) {
                return true;
            }
        };
        scan.addIncludeFilter((r, f) -> "java.lang.Enum".equals(r.getClassMetadata().getSuperClassName()));
        for (var bd : scan.findCandidateComponents("com.nexaplatform.dropshipping")) {
            Class<?> c = Class.forName(bd.getBeanClassName());
            for (Object k : c.getEnumConstants()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    f.setAccessible(true);
                    List<String> t = tupla(f.get(k));
                    if (t != null) {
                        out.add(new Texto(c.getSimpleName() + "." + k + "." + f.getName(), t));
                    }
                }
            }
        }
        return out;
    }

    private static List<String> tupla(Object v) throws Exception {
        if (v instanceof List<?> l && l.size() == 8 && l.get(0) instanceof String) {
            @SuppressWarnings("unchecked")
            List<String> r = (List<String>) l;
            return r;
        }
        if (v != null && v.getClass().isRecord()) {
            RecordComponent[] rc = v.getClass().getRecordComponents();
            if (rc.length == 8 && "es".equals(rc[0].getName())) {
                List<String> r = new ArrayList<>();
                for (RecordComponent x : rc) {
                    Method m = x.getAccessor();
                    m.setAccessible(true);
                    r.add((String) m.invoke(v));
                }
                return r;
            }
        }
        return null;
    }

    @Test
    void se_encuentran_los_textos_de_todas_las_zonas() throws Exception {
        Set<String> enums = new java.util.TreeSet<>();
        for (Texto t : todos()) {
            enums.add(t.nombre().substring(0, t.nombre().indexOf('.')));
        }
        assertThat(enums).contains("ErrorCode", "InvoiceLabel", "OrderEmailLabel", "AuthEmailLabel",
                "ShipmentPhaseMessage", "AppUpdateLabel", "NewProductsEmailLabel", "ViewedProductsEmailLabel");
    }

    @Test
    void ningun_texto_esta_vacio_y_el_chino_es_chino_y_lo_demas_no() throws Exception {
        List<String> fallos = new ArrayList<>();
        for (Texto t : todos()) {
            for (int i = 0; i < 8; i++) {
                String s = t.idiomas().get(i);
                if (s == null || s.isBlank()) {
                    fallos.add(t.nombre() + " " + IDIOMAS[i] + " vacío");
                    continue;
                }
                boolean cjk = CJK.matcher(s).find();
                boolean marcaSinTraducir = s.matches("[A-Za-z0-9 :·.\\-]*") && i == 3;
                if (i == 3 && !cjk && !marcaSinTraducir) {
                    fallos.add(t.nombre() + " zh sin ideogramas: " + s);
                }
                if (i != 3 && cjk) {
                    fallos.add(t.nombre() + " " + IDIOMAS[i] + " con ideogramas: " + s);
                }
            }
        }
        assertThat(fallos).isEmpty();
    }

    @Test
    void cada_idioma_lleva_las_mismas_variables_que_el_espanol() throws Exception {
        List<String> fallos = new ArrayList<>();
        for (Texto t : todos()) {
            List<String> base = variables(t.idiomas().get(0));
            for (int i = 1; i < 8; i++) {
                if (!base.equals(variables(t.idiomas().get(i)))) {
                    fallos.add(t.nombre() + " " + IDIOMAS[i] + " variables " + variables(t.idiomas().get(i))
                            + " en vez de " + base);
                }
            }
        }
        assertThat(fallos).isEmpty();
    }

    @Test
    void ningun_texto_extranjero_es_identico_al_espanol_salvo_que_se_escriba_igual() throws Exception {
        // Se escriben igual a propósito (cognados, marcas, siglas): se listan para que no sea un descuido.
        Set<String> escribenseIgual = Set.of("Pro", "Total", "Subtotal", "Material", "Color", "Modelo", "Estilo",
                "Medidas", "Estampado", "Fabricante", "Importador", "Representante autorizado", "Altura recomendada",
                "Cancelada", "Reembolsada", "Pedido {order}", "Ver pedido", "Gratis", "Inicial", "Empresa",
                "Descripción", "Dropshipping", "NX036 · Support", "1 product", "24 a 48 horas", "Description",
                "Enterprise", "Anual", "EIN", "EIN: ", "Nº de seguimiento: ");
        List<String> fallos = new ArrayList<>();
        for (Texto t : todos()) {
            String es = t.idiomas().get(0);
            for (int i = 1; i < 8; i++) {
                String s = t.idiomas().get(i);
                if (i != 1 && s.equals(es) && es.length() > 3 && !escribenseIgual.contains(es)) {
                    fallos.add(t.nombre() + " " + IDIOMAS[i] + " = español: " + es);
                }
            }
            String en = t.idiomas().get(1);
            for (int i = 2; i < 8; i++) {
                String s = t.idiomas().get(i);
                if (s.equals(en) && en.length() > 7 && !escribenseIgual.contains(en) && !en.equals(es)) {
                    fallos.add(t.nombre() + " " + IDIOMAS[i] + " = inglés: " + en);
                }
            }
        }
        assertThat(fallos).isEmpty();
    }

    @Test
    void el_chino_usa_signos_de_ancho_completo_y_trata_de_usted() throws Exception {
        List<String> fallos = new ArrayList<>();
        for (Texto t : todos()) {
            String zh = t.idiomas().get(3);
            Matcher m = ASCII_JUNTO_A_CJK.matcher(zh);
            if (m.find()) {
                fallos.add(t.nombre() + " signo ASCII: " + zh);
            }
            if (zh.contains("你")) {
                fallos.add(t.nombre() + " «你» en vez de «您»: " + zh);
            }
        }
        assertThat(fallos).isEmpty();
    }

    @Test
    void portugues_de_portugal_y_de_usted_y_aleman_de_tu() throws Exception {
        List<String> fallos = new ArrayList<>();
        for (Texto t : todos()) {
            String pt = t.idiomas().get(2);
            Matcher m = PT_INCORRECTO.matcher(pt);
            if (m.find()) {
                fallos.add(t.nombre() + " pt «" + m.group() + "»: " + pt);
            }
            String de = t.idiomas().get(5);
            if (DE_USTED.matcher(de).find()) {
                fallos.add(t.nombre() + " de trata de usted: " + de);
            }
        }
        assertThat(fallos).isEmpty();
    }

    @Test
    void el_castellano_abre_las_interrogaciones_y_exclamaciones() throws Exception {
        List<String> fallos = new ArrayList<>();
        for (Texto t : todos()) {
            String es = t.idiomas().get(0);
            if ((es.contains("?") && !es.contains("¿")) || (es.contains("!") && !es.contains("¡"))) {
                fallos.add(t.nombre() + ": " + es);
            }
            for (int i = 0; i < 8; i++) {
                String s = t.idiomas().get(i);
                if (s.contains("  ") || s.startsWith(" ") && !s.isBlank() && !t.nombre().contains("TRACKING")) {
                    fallos.add(t.nombre() + " " + IDIOMAS[i] + " espacios dobles o inicial: «" + s + "»");
                }
            }
        }
        assertThat(fallos).isEmpty();
    }

    private static List<String> variables(String s) {
        List<String> r = new ArrayList<>();
        Matcher m = VARIABLE.matcher(s);
        while (m.find()) {
            r.add(m.group());
        }
        r.sort(String::compareTo);
        return r;
    }

    @Test
    void el_idioma_se_normaliza_antes_de_elegir_el_texto() throws Exception {
        // Un usuario con «pt-BR» o «EN» guardado (o un locale con región) NO puede caer en español.
        Map<String, String> fallos = new TreeMap<>();
        for (Class<?> c : new Class<?>[]{OrderEmailLabel.class, AuthEmailLabel.class, InvoiceLabel.class,
                NewProductsEmailLabel.class, ViewedProductsEmailLabel.class, SubscriptionEmailLabel.class,
                SubscriptionCancelReminderEmailLabel.class, PaymentMethodEmailLabel.class, LegalUpdateEmailLabel.class,
                UnsubscribeLabel.class, AppUpdateLabel.class}) {
            Method of = c.getMethod("of", String.class);
            for (Object k : c.getEnumConstants()) {
                String pt = (String) of.invoke(k, "pt");
                String ptBr = (String) of.invoke(k, "PT-br");
                String zh = (String) of.invoke(k, "zh");
                String zhCn = (String) of.invoke(k, "zh_CN");
                if (!pt.equals(ptBr) || !zh.equals(zhCn)) {
                    fallos.put(c.getSimpleName() + "." + k, "«PT-br» o «zh_CN» no se reconocen");
                }
            }
        }
        assertThat(fallos).isEmpty();
    }
}
