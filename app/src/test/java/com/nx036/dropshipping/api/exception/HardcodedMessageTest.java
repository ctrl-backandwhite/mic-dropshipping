package com.nx036.dropshipping.api.exception;

import com.nx036.dropshipping.common.api.exception.ErrorCode;
import com.nx036.dropshipping.common.domain.enums.MessageCode;
import com.nx036.dropshipping.common.domain.enums.ValidationMessage;
import com.nx036.dropshipping.testsupport.SourceTree;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ningún mensaje en duro: el texto de un error vive en el enum de su módulo. El compilador ya impide crear una excepción
 * propia con una cadena; esto cierra los otros caminos por los que se colaba.
 */
class HardcodedMessageTest {

    private static final String OWN_EXCEPTION = "(?:(?:Base|Business|Argument|Domain|Conflict|NotFound|RateLimitExceeded)Exception|FulfillmentFailure)";
    private static final Pattern THROW = Pattern.compile("new\\s+" + OWN_EXCEPTION + "\\(");
    private static final Pattern VALIDATION = Pattern.compile("@\\w+\\([^;{]*?\\bmessage\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern STATUS_EXCEPTION = Pattern.compile("new\\s+ResponseStatusException\\([^;]*\"");
    private static final Pattern FAILURE_TEXT = Pattern.compile("\\.(?:fail|message)\\(\\s*\"[^\"]* [^\"]*\"");
    private static final Pattern ERROR_VARIABLE = Pattern
            .compile("\\b\\w*(?:[eE]rror|[mM]essage)\\s*=\\s*\"[^\"]*\\p{L}\\s+\\p{L}[^\"]*\"\\s*;");
    /** Un dato («1688», «mi-tienda.com») es una sola palabra; con espacios ya es una frase. */
    private static final Pattern PHRASE = Pattern.compile("\"[^\"]*\\p{L}\\s+\\p{L}[^\"]*\"");
    private static final Pattern CODE = Pattern.compile("(\\w+)\\.([A-Z][A-Z0-9_]+)");
    private static final Pattern COMMENT = Pattern.compile("(?s:/\\*.*?\\*/)|(?m)^\\s*//.*$|(?m)\\s//\\s.*$");
    /** Un enum con sus textos dentro, en los 8 idiomas. */
    private static final Pattern TRANSLATED = Pattern
            .compile("LocalizedText|\\bTranslations\\b|enum BrowserBlockedMessage|enum EuOperatorRole");
    /** El registro, la causa técnica, la documentación de la API y los errores de programación. */
    private static final String LITERAL = "\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\"";
    private static final String FLAT = "(?:[^()\"]++|" + LITERAL + ")*+";
    private static final String NESTED = "(?:[^()\"]++|" + LITERAL + "|\\(" + FLAT + "\\))*+";
    private static final Pattern NOT_FOR_PEOPLE = Pattern.compile(
            "(?s)\\blog\\s*\\.\\w+\\(.*?\\);|\\.because\\(.*?\\);|new (?:Illegal|Unchecked|Security|AccessDenied|BadCredentials|ObjectStorage)\\w*\\(.*?\\);|ReviewImageException\\s*\\.invalid\\(.*?\\);|afterCommitEffects\\.execute\\(\"[^\"]*\"[^,]*,|@\\w+\\((?:[^()\"]++|"
                    + LITERAL + "|\\(" + NESTED + "\\))*+\\)");
    private static final Pattern SPANISH_PHRASE = Pattern
            .compile("\"[^\"]*(?:[áéíóúñ¿¡]| (?:el|la|los|las|del|de|que|para|con|por|no) )[^\"]* [^\"]*\"");
    /** Lo que ve una máquina o quien despliega: las instrucciones del asistente y la causa técnica de una excepción. */
    private static final List<String> INTERNAL = List.of("ChatPrompt.java", "CatalogSearchTool.java", "OrdersTool.java",
            "DeepSeekTranslationProvider.java", "DeepSeekChatProvider.java", "BaseCrudOperations.java",
            "BaseRepository.java", "StartupSecretsValidator.java", "BusAnnouncementScheduler.java",
            "TokenCryptoService.java", "VariantAxis.java", "ChatUseCaseImpl.java", "ObjectStorageService.java",
            "BoundedBody.java", "WebhookProcessingException.java", "ReviewImageException.java", "ReviewPhoto.java");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d)}");

    @Test
    @DisplayName("ninguna excepción lleva una frase entre sus datos")
    void noExceptionCarriesAPhrase() throws IOException {
        List<String> found = new ArrayList<>();
        for (Throw t : throwsInCode()) {
            if (PHRASE.matcher(t.arguments()).find()) {
                found.add(t.file() + ": " + t.arguments());
            }
        }
        assertThat(found).as("lleva el texto al enum de mensajes de su módulo").isEmpty();
    }

    @Test
    @DisplayName("ninguna respuesta ni validación lleva el texto escrito en el código")
    void noResponseOrValidationHasItsTextInTheCode() throws IOException {
        List<String> known = Stream.<MessageCode[]>of(ValidationMessage.values(), ErrorCode.values())
                .flatMap(Arrays::stream).map(MessageCode::name).toList();
        List<String> found = new ArrayList<>();
        for (Path file : SourceTree.mainJava()) {
            String source = Files.readString(file);
            Matcher validation = VALIDATION.matcher(source);
            while (validation.find()) {
                if (!known.contains(validation.group(1))) {
                    found.add(file.getFileName() + ": message = " + validation.group(1));
                }
            }
            for (Pattern p : List.of(STATUS_EXCEPTION, FAILURE_TEXT, ERROR_VARIABLE)) {
                Matcher m = p.matcher(source);
                while (m.find()) {
                    found.add(file.getFileName() + ": " + m.group());
                }
            }
        }
        assertThat(found).as("lleva el texto al enum de mensajes de su módulo").isEmpty();
    }

    @Test
    @DisplayName("cada excepción da todos los datos que pide su mensaje")
    void eachExceptionGivesAllTheDataItsMessageNeeds() throws IOException {
        Map<String, MessageCode> codes = MessageCatalog.all().stream().collect(
                Collectors.toMap(c -> ((Enum<?>) c).getDeclaringClass().getSimpleName() + "." + c.name(), c -> c));
        List<String> wrong = new ArrayList<>();
        int checked = 0;
        for (Throw t : throwsInCode()) {
            List<String> arguments = split(t.arguments());
            Matcher code = CODE.matcher(arguments.getFirst());
            if (code.matches() && codes.containsKey(code.group())) {
                checked++;
                long needed = PLACEHOLDER.matcher(codes.get(code.group()).of("es")).results().map(m -> m.group(1))
                        .distinct().count();
                if (needed != arguments.size() - 1) {
                    wrong.add(
                            t.file() + ": " + code.group() + " pide " + needed + " y recibe " + (arguments.size() - 1));
                }
            }
        }
        assertThat(checked).as("excepciones revisadas").isGreaterThan(300);
        assertThat(wrong).isEmpty();
    }

    @Test
    @DisplayName("ninguna frase en español suelta en el código: vive en un enum de mensajes o en el registro")
    void noSpanishPhraseOutsideTheMessageEnums() throws IOException {
        List<String> found = new ArrayList<>();
        for (Path file : SourceTree.mainJava()) {
            String source = COMMENT.matcher(Files.readString(file)).replaceAll("");
            if (TRANSLATED.matcher(source).find() || INTERNAL.contains(file.getFileName().toString())) {
                continue;
            }
            for (String statement : NOT_FOR_PEOPLE.matcher(source).replaceAll("").split(";")) {
                Matcher m = SPANISH_PHRASE.matcher(statement);
                if (m.find()) {
                    found.add(file.getFileName() + ": " + m.group());
                }
            }
        }
        assertThat(found).as("lleva el texto al enum de mensajes de su módulo").isEmpty();
    }

    private static List<Throw> throwsInCode() throws IOException {
        List<Throw> all = new ArrayList<>();
        for (Path file : SourceTree.mainJava()) {
            String source = Files.readString(file);
            Matcher m = THROW.matcher(source);
            while (m.find()) {
                all.add(new Throw(file.getFileName().toString(), argumentsFrom(source, m.end())));
            }
        }
        return all;
    }

    /** Lo que hay hasta el paréntesis que cierra, contando los de dentro y saltando las cadenas. */
    private static String argumentsFrom(String source, int start) {
        int depth = 1;
        boolean text = false;
        int i = start;
        while (depth > 0) {
            char c = source.charAt(i);
            if (c == '"' && source.charAt(i - 1) != '\\') {
                text = !text;
            } else if (!text && c == '(') {
                depth++;
            } else if (!text && c == ')') {
                depth--;
            }
            i++;
        }
        return source.substring(start, i - 1).trim();
    }

    private static List<String> split(String arguments) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        boolean text = false;
        int from = 0;
        for (int i = 0; i < arguments.length(); i++) {
            char c = arguments.charAt(i);
            if (c == '"' && (i == 0 || arguments.charAt(i - 1) != '\\')) {
                text = !text;
            } else if (!text && c == '(') {
                depth++;
            } else if (!text && c == ')') {
                depth--;
            } else if (!text && depth == 0 && c == ',') {
                parts.add(arguments.substring(from, i).trim());
                from = i + 1;
            }
        }
        parts.add(arguments.substring(from).trim());
        return parts;
    }

    private record Throw(String file, String arguments) {
    }
}
