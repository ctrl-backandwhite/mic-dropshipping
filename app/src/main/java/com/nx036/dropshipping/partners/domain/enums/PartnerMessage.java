package com.nx036.dropshipping.partners.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Avisos a socios y tiendas conectadas: los textos de error que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum PartnerMessage implements MessageCode {

    CLIENT_SECRET_SHOWN_ONCE("Guarda ahora el clientSecret: no se volverá a mostrar.",
            "Store the clientSecret now: it will not be shown again.",
            "Guarde agora o clientSecret: não voltará a ser mostrado.", "请立即保存 clientSecret，之后将不再显示。",
            "Enregistrez le clientSecret maintenant : il ne sera plus affiché.",
            "Speichere das clientSecret jetzt: Es wird nicht noch einmal angezeigt.",
            "Salva ora il clientSecret: non verrà più mostrato.",
            "Sla het clientSecret nu op: het wordt niet opnieuw getoond."),
    SHOP_PLATFORM_COMING_SOON(
            "La integración con {0} aún no está disponible (próximamente). No se ha publicado ningún producto.",
            "The {0} integration is not available yet (coming soon). No product was published.",
            "A integração com {0} ainda não está disponível (em breve). Não foi publicado nenhum produto.",
            "{0} 对接尚未开放（即将推出）。未发布任何商品。",
            "L'intégration avec {0} n'est pas encore disponible (bientôt). Aucun produit n'a été publié.",
            "Die Anbindung an {0} ist noch nicht verfügbar (demnächst). Es wurde kein Produkt veröffentlicht.",
            "L'integrazione con {0} non è ancora disponibile (prossimamente). Nessun prodotto è stato pubblicato.",
            "De koppeling met {0} is nog niet beschikbaar (binnenkort). Er is geen product gepubliceerd."),
    SHOP_NOTHING_TO_SYNC("No hay productos que sincronizar. Añade productos a la tienda antes de sincronizar.",
            "There are no products to sync. Add products to the store before syncing.",
            "Não há produtos para sincronizar. Adicione produtos à loja antes de sincronizar.",
            "没有可同步的商品。请先将商品添加到店铺再同步。",
            "Aucun produit à synchroniser. Ajoutez des produits à la boutique avant de synchroniser.",
            "Es gibt keine Produkte zum Synchronisieren. Füge dem Shop zuerst Produkte hinzu.",
            "Non ci sono prodotti da sincronizzare. Aggiungi prodotti al negozio prima di sincronizzare.",
            "Er zijn geen producten om te synchroniseren. Voeg eerst producten toe aan de winkel."),
    SHOP_SYNC_RESULT("{0} publicados, {1} con error.", "{0} published, {1} with errors.",
            "{0} publicados, {1} com erro.", "已发布 {0} 件，{1} 件出错。", "{0} publiés, {1} en erreur.",
            "{0} veröffentlicht, {1} mit Fehler.", "{0} pubblicati, {1} con errori.",
            "{0} gepubliceerd, {1} met fouten."),
    SHOP_TOKEN_MISSING("Falta el token de acceso de {0}.", "The {0} access token is missing.",
            "Falta o token de acesso de {0}.", "缺少 {0} 的访问令牌。", "Le jeton d'accès {0} est manquant.",
            "Das Zugriffstoken von {0} fehlt.", "Manca il token di accesso di {0}.",
            "De toegangstoken van {0} ontbreekt."),
    SHOP_CREDENTIALS_INVALID("Credenciales de {0} no válidas: escribe el token como consumerKey:consumerSecret.",
            "Invalid {0} credentials: enter the token as consumerKey:consumerSecret.",
            "Credenciais de {0} inválidas: escreva o token como consumerKey:consumerSecret.",
            "{0} 凭证无效：请按 consumerKey:consumerSecret 格式填写令牌。",
            "Identifiants {0} non valides : saisissez le jeton sous la forme consumerKey:consumerSecret.",
            "Ungültige Zugangsdaten für {0}: Gib das Token als consumerKey:consumerSecret ein.",
            "Credenziali di {0} non valide: scrivi il token come consumerKey:consumerSecret.",
            "Ongeldige gegevens voor {0}: voer de token in als consumerKey:consumerSecret."),
    SHOP_ADDRESS_INVALID("La dirección de la tienda no es válida. Ejemplo: {0}.",
            "The store address is not valid. Example: {0}.", "O endereço da loja não é válido. Exemplo: {0}.",
            "店铺地址无效。示例：{0}。", "L'adresse de la boutique n'est pas valide. Exemple : {0}.",
            "Die Adresse des Shops ist ungültig. Beispiel: {0}.", "L'indirizzo del negozio non è valido. Esempio: {0}.",
            "Het adres van de winkel is ongeldig. Voorbeeld: {0}."),
    SHOP_UNREACHABLE("No se pudo conectar con {0}.", "Could not connect to {0}.", "Não foi possível ligar a {0}.",
            "无法连接 {0}。", "Connexion à {0} impossible.", "Verbindung zu {0} nicht möglich.",
            "Impossibile connettersi a {0}.", "Kan geen verbinding maken met {0}."),
    SHOP_REJECTED("{0} ha rechazado la petición (código {1}).", "{0} rejected the request (code {1}).",
            "{0} rejeitou o pedido (código {1}).", "{0} 拒绝了请求（代码 {1}）。", "{0} a refusé la demande (code {1}).",
            "{0} hat die Anfrage abgelehnt (Code {1}).", "{0} ha rifiutato la richiesta (codice {1}).",
            "{0} heeft het verzoek geweigerd (code {1}).");

    private final LocalizedText text;

    PartnerMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
