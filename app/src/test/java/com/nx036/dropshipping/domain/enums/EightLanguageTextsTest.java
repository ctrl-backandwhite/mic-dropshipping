package com.nx036.dropshipping.domain.enums;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.identity.domain.enums.AuthEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.AppUpdateLabel;
import com.nx036.dropshipping.messaging.domain.enums.InvoiceLabel;
import com.nx036.dropshipping.messaging.domain.enums.LegalUpdateEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.NewProductsEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.OrderEmailLabel;
import com.nx036.dropshipping.messaging.domain.enums.UnsubscribeLabel;
import com.nx036.dropshipping.messaging.domain.enums.ViewedProductsEmailLabel;
import com.nx036.dropshipping.orders.domain.enums.PaymentMethodEmailLabel;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionCancelReminderEmailLabel;
import com.nx036.dropshipping.partners.domain.enums.SubscriptionEmailLabel;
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
import java.util.stream.Stream;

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
class EightLanguageTextsTest {

    private static final String[] LANGUAGES = {"es", "en", "pt", "zh", "fr", "de", "it", "nl"};
    private static final Pattern CJK = Pattern.compile("[\\u4e00-\\u9fff]");
    private static final Pattern VARIABLE = Pattern.compile("\\{\\w+}|%[sd]");
    /** Signos ASCII pegados a un ideograma: en chino van de ancho completo. */
    private static final Pattern ASCII_NEXT_TO_CJK = Pattern
            .compile("[\\u4e00-\\u9fff][,;:!?()]|[,;:!?()][\\u4e00-\\u9fff]|\\([\\u4e00-\\u9fff]|[\\u4e00-\\u9fff]\\)");
    /** Formas de «tu» y del portugués de Brasil: el portugués de la plataforma es de Portugal y de usted. */
    private static final Pattern INCORRECT_PT = Pattern.compile(
            "(?U)\\b(teu|tua|teus|tuas|tens|podes|queres|quiseres|ativaste|contrataste|utilizaste|escolhes|escolhe|"
                    + "tenta|entra|introduz|verifica|contacta|achas|manténs|você|Você|Seu|Obrigado por escolheres|"
                    + "Acompanhar meu|bem-vindo)\\b");
    /** El alemán de la plataforma tutea. */
    private static final Pattern FORMAL_ADDRESS = Pattern.compile("(?U)\\b(Sie|Ihr|Ihre|Ihren|Ihrem|Ihnen|Ihrer)\\b");

    /** Un texto con su nombre, en los 8 idiomas en orden. */
    private record Text(String name, List<String> languages) {
    }

    private static List<Text> all() throws Exception {
        List<Text> out = new ArrayList<>();
        ClassPathScanningCandidateComponentProvider scan = new ClassPathScanningCandidateComponentProvider(false) {
            @Override
            protected boolean isCandidateComponent(AnnotatedBeanDefinition d) {
                return true;
            }
        };
        scan.addIncludeFilter((r, f) -> "java.lang.Enum".equals(r.getClassMetadata().getSuperClassName()));
        for (var bd : scan.findCandidateComponents("com.nx036.dropshipping")) {
            Class<?> c = Class.forName(bd.getBeanClassName());
            for (Object k : c.getEnumConstants()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers())) {
                        continue;
                    }
                    f.setAccessible(true);
                    List<String> t = tuple(f.get(k));
                    if (t != null) {
                        out.add(new Text(c.getSimpleName() + "." + k + "." + f.getName(), t));
                    }
                }
            }
        }
        return out;
    }

    private static List<String> tuple(Object v) throws Exception {
        if (v instanceof LocalizedText text) {
            return Stream.of(LANGUAGES).map(text::of).toList();
        }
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
    void texts_from_all_areas_are_found() throws Exception {
        Set<String> enums = new java.util.TreeSet<>();
        for (Text t : all()) {
            enums.add(t.name().substring(0, t.name().indexOf('.')));
        }
        assertThat(enums).contains("ErrorCode", "OrderErrorCode", "CouponMessage", "ValidationMessage", "InvoiceLabel",
                "OrderEmailLabel", "AuthEmailLabel", "ShipmentPhaseMessage", "AppUpdateLabel", "NewProductsEmailLabel",
                "ViewedProductsEmailLabel");
    }

    @Test
    void no_text_is_empty_and_chinese_is_chinese_and_the_rest_is_not() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Text t : all()) {
            for (int i = 0; i < 8; i++) {
                String s = t.languages().get(i);
                if (s == null || s.isBlank()) {
                    failures.add(t.name() + " " + LANGUAGES[i] + " vacío");
                    continue;
                }
                boolean cjk = CJK.matcher(s).find();
                boolean untranslatedMarker = s.matches("[A-Za-z0-9 :·.\\-]*") && i == 3;
                if (i == 3 && !cjk && !untranslatedMarker) {
                    failures.add(t.name() + " zh sin ideogramas: " + s);
                }
                if (i != 3 && cjk) {
                    failures.add(t.name() + " " + LANGUAGES[i] + " con ideogramas: " + s);
                }
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void each_language_has_the_same_variables_as_spanish() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Text t : all()) {
            List<String> base = variables(t.languages().get(0));
            for (int i = 1; i < 8; i++) {
                if (!base.equals(variables(t.languages().get(i)))) {
                    failures.add(t.name() + " " + LANGUAGES[i] + " variables " + variables(t.languages().get(i))
                            + " en vez de " + base);
                }
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void no_foreign_text_is_identical_to_spanish_unless_spelled_the_same() throws Exception {
        // Se escriben igual a propósito (cognados, marcas, siglas): se listan para que no sea un descuido.
        Set<String> spelledTheSame = Set.of("IVA estimado (%s %%)", "Pro", "Total", "Subtotal", "Material", "Color",
                "Modelo", "Estilo", "Medidas", "Estampado", "Fabricante", "Importador", "Representante autorizado",
                "Altura recomendada", "Cancelada", "Reembolsada", "Pedido {order}", "Ver pedido", "Gratis", "Inicial",
                "Empresa", "Descripción", "Dropshipping", "NX036 · Support", "1 product", "Description", "Enterprise",
                "Anual", "EIN", "EIN: ", "Nº de seguimiento: ", "Navegador", "País: {0}.", "Empresa: {0}.",
                "Automática: {0}", "{0} % de {1} {2}", "disputa perdida", "Anónimo", "mín. {0}", "min. {0}", "medido",
                "Moderation: {0}", "Motivo: {0}", "Código: {0}", "Code: {0}", "De: {0}");
        List<String> failures = new ArrayList<>();
        for (Text t : all()) {
            String es = t.languages().get(0);
            for (int i = 1; i < 8; i++) {
                String s = t.languages().get(i);
                if (i != 1 && s.equals(es) && es.length() > 3 && !spelledTheSame.contains(es)) {
                    failures.add(t.name() + " " + LANGUAGES[i] + " = español: " + es);
                }
            }
            String en = t.languages().get(1);
            for (int i = 2; i < 8; i++) {
                String s = t.languages().get(i);
                if (s.equals(en) && en.length() > 7 && !spelledTheSame.contains(en) && !en.equals(es)) {
                    failures.add(t.name() + " " + LANGUAGES[i] + " = inglés: " + en);
                }
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void chinese_uses_full_width_punctuation_and_formal_address() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Text t : all()) {
            String zh = t.languages().get(3);
            Matcher m = ASCII_NEXT_TO_CJK.matcher(zh);
            if (m.find()) {
                failures.add(t.name() + " signo ASCII: " + zh);
            }
            if (zh.contains("你")) {
                failures.add(t.name() + " «你» en vez de «您»: " + zh);
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void portuguese_from_portugal_and_formal_and_german_informal() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Text t : all()) {
            String pt = t.languages().get(2);
            Matcher m = INCORRECT_PT.matcher(pt);
            if (m.find()) {
                failures.add(t.name() + " pt «" + m.group() + "»: " + pt);
            }
            String de = t.languages().get(5);
            if (FORMAL_ADDRESS.matcher(de).find()) {
                failures.add(t.name() + " de trata de usted: " + de);
            }
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void spanish_opens_question_and_exclamation_marks() throws Exception {
        List<String> failures = new ArrayList<>();
        for (Text t : all()) {
            String es = t.languages().get(0);
            if ((es.contains("?") && !es.contains("¿")) || (es.contains("!") && !es.contains("¡"))) {
                failures.add(t.name() + ": " + es);
            }
            for (int i = 0; i < 8; i++) {
                String s = t.languages().get(i);
                if (s.contains("  ") || s.startsWith(" ") && !s.isBlank() && !t.name().contains("TRACKING")) {
                    failures.add(t.name() + " " + LANGUAGES[i] + " espacios dobles o inicial: «" + s + "»");
                }
            }
        }
        assertThat(failures).isEmpty();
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
    void the_language_is_normalized_before_choosing_the_text() throws Exception {
        // Un usuario con «pt-BR» o «EN» guardado (o un locale con región) NO puede caer en español.
        Map<String, String> failures = new TreeMap<>();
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
                    failures.put(c.getSimpleName() + "." + k, "«PT-br» o «zh_CN» no se reconocen");
                }
            }
        }
        assertThat(failures).isEmpty();
    }
}
