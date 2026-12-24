package com.nx036.dropshipping.common.domain.enums;

/** Informes de cargas masivas: los textos que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum ReportMessage implements MessageCode {

    ROW_FAILED("Fila {0}: {1}", "Row {0}: {1}", "Linha {0}: {1}", "第 {0} 行：{1}", "Ligne {0} : {1}", "Zeile {0}: {1}",
            "Riga {0}: {1}", "Rij {0}: {1}"),
    PERSONAL_DATA_COPY(
            "Copia de los datos personales asociados a tu cuenta, entregada en cumplimiento de los artículos 15 y 20 del RGPD (derecho de acceso y portabilidad).",
            "Copy of the personal data linked to your account, provided under Articles 15 and 20 of the GDPR (right of access and data portability).",
            "Cópia dos dados pessoais associados à sua conta, fornecida nos termos dos artigos 15.º e 20.º do RGPD (direito de acesso e de portabilidade).",
            "根据 GDPR 第 15 条和第 20 条（访问权和可携带权）提供的、与您的账户相关的个人数据副本。",
            "Copie des données personnelles liées à votre compte, fournie en application des articles 15 et 20 du RGPD (droit d'accès et portabilité).",
            "Kopie der mit deinem Konto verknüpften personenbezogenen Daten, bereitgestellt gemäß Artikel 15 und 20 DSGVO (Auskunftsrecht und Datenübertragbarkeit).",
            "Copia dei dati personali associati al tuo account, fornita ai sensi degli articoli 15 e 20 del GDPR (diritto di accesso e portabilità).",
            "Kopie van de persoonsgegevens die aan je account zijn gekoppeld, verstrekt op grond van de artikelen 15 en 20 van de AVG (recht van inzage en overdraagbaarheid).");

    private final LocalizedText text;

    ReportMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
