package com.nx036.dropshipping.messaging.application;

import com.nx036.dropshipping.messaging.application.service.LegalDocumentService;
import com.nx036.dropshipping.messaging.application.service.LegalUpdateNoticeService;
import com.nx036.dropshipping.messaging.infrastructure.persistence.entity.LegalDocumentEntity;
import com.nx036.dropshipping.messaging.infrastructure.persistence.repository.LegalDocumentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Edición y publicación de los textos legales.
 *
 * <p>Lo que se protege aquí es la separación entre BORRADOR y PUBLICADO. Sin ella, guardar cambiaba el
 * texto en vivo: quien redactara una nueva privacidad la publicaría frase a frase y cualquiera que
 * entrara mientras tanto leería un documento a medio escribir. En un texto legal eso no es un detalle
 * estético — es la redacción que vincula al usuario, y tiene que estar completa cuando se hace visible.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class Cov08LegalDocumentServiceTest {

    @Mock
    private LegalDocumentRepository repository;
    @Mock
    private LegalUpdateNoticeService noticeService;

    @InjectMocks
    private LegalDocumentService service;

    private static LegalDocumentEntity doc(String kind, String lang, String title, String body) {
        return LegalDocumentEntity.builder().docType(kind).lang(lang).title(title).body(body).version("2026-08-15")
                .published(true).build();
    }

    @Test
    @DisplayName("guardar escribe en el BORRADOR y no toca lo publicado")
    void savingDoesNotTouchThePublished() {
        LegalDocumentEntity existing = doc("cookies", "es", "Publicado", "{\"intro\":\"vigente\"}");
        when(repository.findByDocTypeAndLang("cookies", "es")).thenReturn(Optional.of(existing));
        when(repository.save(existing)).thenReturn(existing);

        service.save("cookies", "es", "A medio escribir", "{\"intro\":\"sin terminar\"}", "admin@test");

        // Lo que sirve el escaparate sigue intacto; el trabajo en curso va aparte.
        assertThat(existing.getTitle()).isEqualTo("Publicado");
        assertThat(existing.getBody()).isEqualTo("{\"intro\":\"vigente\"}");
        assertThat(existing.getDraftTitle()).isEqualTo("A medio escribir");
        assertThat(existing.getDraftBody()).isEqualTo("{\"intro\":\"sin terminar\"}");
    }

    @Test
    @DisplayName("guardar no cambia la versión ni avisa a nadie")
    void savingDoesNotNotify() {
        LegalDocumentEntity existing = doc("terms", "es", "T", "{}");
        when(repository.findByDocTypeAndLang("terms", "es")).thenReturn(Optional.of(existing));
        when(repository.save(existing)).thenReturn(existing);

        service.save("terms", "es", "T2", "{\"intro\":\"x\"}", "admin@test");

        // Un correo a toda la base de usuarios en cada pulsación del botón de guardar sería insufrible —
        // y quemaría la credibilidad del aviso justo cuando de verdad haga falta.
        assertThat(existing.getVersion()).isEqualTo("2026-08-15");
        verify(noticeService, org.mockito.Mockito.never()).notifyVersion(anyString());
    }

    @Test
    @DisplayName("publicar promociona el borrador y lo limpia")
    void publishingPromotesTheDraft() {
        LegalDocumentEntity d = doc("cookies", "es", "Viejo", "{\"intro\":\"viejo\"}");
        d.setDraftTitle("Nuevo");
        d.setDraftBody("{\"intro\":\"nuevo\"}");
        when(repository.findAll()).thenReturn(List.of(d));

        service.publish("2026-09-01", "admin@test");

        assertThat(d.getTitle()).isEqualTo("Nuevo");
        assertThat(d.getBody()).isEqualTo("{\"intro\":\"nuevo\"}");
        assertThat(d.getDraftTitle()).isNull();
        assertThat(d.getDraftBody()).isNull();
        assertThat(d.getVersion()).isEqualTo("2026-09-01");
    }

    @Test
    @DisplayName("un documento SIN borrador no se vacía al publicar")
    void publishingDoesNotEmptyTheUntouched() {
        // Se publica en bloque: si al hacerlo se copiara un borrador nulo sobre el cuerpo, publicar una
        // corrección de la privacidad dejaría en blanco los otros cuatro documentos.
        LegalDocumentEntity untouched = doc("notice", "es", "Aviso legal", "{\"intro\":\"contenido\"}");
        when(repository.findAll()).thenReturn(List.of(untouched));

        service.publish("2026-09-01", "admin@test");

        assertThat(untouched.getTitle()).isEqualTo("Aviso legal");
        assertThat(untouched.getBody()).isEqualTo("{\"intro\":\"contenido\"}");
        assertThat(untouched.getVersion()).isEqualTo("2026-09-01");
    }

    @Test
    @DisplayName("publicar avisa a los usuarios con la versión nueva")
    void publishingNotifies() {
        when(repository.findAll()).thenReturn(List.of(doc("terms", "es", "T", "{}")));
        when(noticeService.notifyVersion("2026-09-01")).thenReturn(42);

        assertThat(service.publish("2026-09-01", "admin@test")).isEqualTo(42);

        ArgumentCaptor<String> v = ArgumentCaptor.forClass(String.class);
        verify(noticeService).notifyVersion(v.capture());
        assertThat(v.getValue()).isEqualTo("2026-09-01");
    }

    @Test
    @DisplayName("si el documento no existe en el idioma pedido, se sirve el español")
    void fallbackToSpanish() {
        // Cookies, aviso legal y desistimiento solo existen en dos idiomas. Un texto legal ausente no se
        // puede resolver con una página en blanco: el usuario tiene derecho a leer lo que le vincula, y es
        // mejor leerlo en otro idioma que no leerlo.
        LegalDocumentEntity es = doc("cookies", "es", "Política de cookies", "{}");
        when(repository.findByDocTypeAndLangAndPublishedTrue("cookies", "de")).thenReturn(Optional.empty());
        when(repository.findByDocTypeAndLangAndPublishedTrue("cookies", "es")).thenReturn(Optional.of(es));

        assertThat(service.published("cookies", "de")).contains(es);
    }

    @Test
    @DisplayName("sin idioma se sirve el español directamente")
    void withoutSpanishLanguage() {
        LegalDocumentEntity es = doc("terms", "es", "Términos", "{}");
        when(repository.findByDocTypeAndLangAndPublishedTrue("terms", "es")).thenReturn(Optional.of(es));

        assertThat(service.published("terms", null)).contains(es);
        assertThat(service.published("terms", "  ")).contains(es);
    }

    @Test
    @DisplayName("solo se aceptan los cinco tipos conocidos")
    void validTypes() {
        assertThat(service.isValidType("privacy")).isTrue();
        assertThat(service.isValidType("TERMS")).isTrue();
        assertThat(service.isValidType(" cookies ")).isTrue();
        assertThat(service.isValidType("notice")).isTrue();
        assertThat(service.isValidType("withdrawal")).isTrue();
        // Cualquier otra cosa se corta antes de tocar la base.
        assertThat(service.isValidType("inventado")).isFalse();
        assertThat(service.isValidType("../../etc/passwd")).isFalse();
        assertThat(service.isValidType(null)).isFalse();
        assertThat(service.isValidType("")).isFalse();
    }

    @Test
    @DisplayName("guardar un documento que aún no existe lo crea como borrador")
    void savingCreatesIfMissing() {
        when(repository.findByDocTypeAndLang("withdrawal", "de")).thenReturn(Optional.empty());
        when(repository.save(org.mockito.ArgumentMatchers.any(LegalDocumentEntity.class)))
                .thenAnswer(i -> i.getArgument(0));

        LegalDocumentEntity created = service.save("withdrawal", "de", "Widerruf", "{\"intro\":\"x\"}", "admin");

        // Nace SIN PUBLICAR: hasta que alguien pulse Publicar, el escaparate sigue cayendo al español por
        // la reserva de idioma (solo sirve filas con published=true) en vez de enseñar una traducción a medias.
        assertThat(created.getDocType()).isEqualTo("withdrawal");
        assertThat(created.getLang()).isEqualTo("de");
        assertThat(created.isPublished()).isFalse();
        assertThat(created.getDraftTitle()).isEqualTo("Widerruf");
        assertThat(created.getDraftBody()).isEqualTo("{\"intro\":\"x\"}");
        // title y body son NOT NULL en la tabla. Con ellos a nulo, el panel no podía dar de alta un idioma
        // nuevo: el guardado reventaba con DB001 «Falta un valor obligatorio en el campo 'title'» (PRE,
        // 18-dic-2026, al subir la política de cookies en pt, fr, it, de, nl y zh). El simulacro del
        // repositorio no lo veía: lo exige la base.
        assertThat(created.getTitle()).isEqualTo("Widerruf");
        assertThat(created.getBody()).isEqualTo("{\"intro\":\"x\"}");
    }
}
