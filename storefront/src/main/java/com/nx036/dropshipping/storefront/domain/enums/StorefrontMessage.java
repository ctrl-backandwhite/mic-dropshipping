package com.nx036.dropshipping.storefront.domain.enums;

import com.nx036.dropshipping.common.domain.enums.LocalizedText;
import com.nx036.dropshipping.common.domain.enums.MessageCode;

/** Resultado de buscar un producto por su enlace: los textos que ve una persona, en los 8 idiomas y en el orden de {@code Lang}. */
public enum StorefrontMessage implements MessageCode {

    IMPORT_URL_UNSUPPORTED(
            "Pega un enlace de 1688, Taobao, AliExpress o eBay (por ejemplo, https://detail.1688.com/offer/123456789.html).",
            "Paste a link from 1688, Taobao, AliExpress or eBay (for example, https://detail.1688.com/offer/123456789.html).",
            "Cole uma ligação do 1688, Taobao, AliExpress ou eBay (por exemplo, https://detail.1688.com/offer/123456789.html).",
            "请粘贴 1688、淘宝、AliExpress 或 eBay 的链接（例如 https://detail.1688.com/offer/123456789.html）。",
            "Collez un lien 1688, Taobao, AliExpress ou eBay (par exemple, https://detail.1688.com/offer/123456789.html).",
            "Füge einen Link von 1688, Taobao, AliExpress oder eBay ein (zum Beispiel https://detail.1688.com/offer/123456789.html).",
            "Incolla un link di 1688, Taobao, AliExpress o eBay (per esempio, https://detail.1688.com/offer/123456789.html).",
            "Plak een link van 1688, Taobao, AliExpress of eBay (bijvoorbeeld https://detail.1688.com/offer/123456789.html)."),
    IMPORT_URL_NOT_IN_CATALOG(
            "Enlace de {0} reconocido, pero esa oferta aún no está en el catálogo. Puedes pedir que la busquemos en /sourcing.",
            "{0} link recognised, but that offer is not in the catalogue yet. You can ask us to source it at /sourcing.",
            "Ligação de {0} reconhecida, mas essa oferta ainda não está no catálogo. Pode pedir que a procuremos em /sourcing.",
            "已识别 {0} 链接，但该商品尚未收录。您可以在 /sourcing 提交寻源申请。",
            "Lien {0} reconnu, mais cette offre n'est pas encore au catalogue. Vous pouvez nous demander de la rechercher sur /sourcing.",
            "Link von {0} erkannt, aber dieses Angebot ist noch nicht im Katalog. Unter /sourcing kannst du es anfragen.",
            "Link di {0} riconosciuto, ma questa offerta non è ancora nel catalogo. Puoi chiederci di cercarla su /sourcing.",
            "Link van {0} herkend, maar dit aanbod staat nog niet in de catalogus. Via /sourcing kun je het aanvragen."),
    HOME_TRENDING("Tendencias", "Trending now", "Tendências", "热门趋势", "Tendances", "Im Trend", "Di tendenza",
            "Nu populair"),
    HOME_NEWEST("Novedades", "New arrivals", "Novidades", "新品上架", "Nouveautés", "Neuheiten", "Novità", "Nieuw binnen"),
    HOME_VIDEO("Productos con vídeo", "Products with video", "Produtos com vídeo", "视频商品", "Produits en vidéo",
            "Produkte mit Video", "Prodotti con video", "Producten met video"),
    HOME_TOP_SELLING("Más vendidos", "Top selling", "Mais vendidos", "热销商品", "Meilleures ventes", "Bestseller",
            "Più venduti", "Bestverkocht"),
    ANONYMOUS_REVIEWER("Anónimo", "Anonymous", "Anónimo", "匿名用户", "Anonyme", "Anonym", "Anonimo", "Anoniem");

    private final LocalizedText text;

    StorefrontMessage(String... translations) {
        this.text = new LocalizedText(translations);
    }

    @Override
    public String of(String lang) {
        return text.of(lang);
    }
}
