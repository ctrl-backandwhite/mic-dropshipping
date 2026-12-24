package com.nexaplatform.dropshipping.api.exception;

import java.util.List;
import java.util.Locale;

/**
 * Mensajes de error localizados a los 8 idiomas soportados, resueltos por el CÓDIGO estable que lleva
 * cada excepción. Es la ÚNICA fuente de verdad de los textos de error: el {@link GlobalExceptionHandler}
 * traduce el mensaje según el idioma de la petición ({@code LocaleHolder}). Escalable: para localizar un
 * error basta con lanzarlo con un código que exista aquí; añadir un error = una constante con sus 8
 * traducciones, en un solo sitio. Mismo patrón que {@code InvoiceLabel}/{@code OrderEmailLabel}.
 *
 * <p>Los códigos por defecto de cada tipo de excepción (BR001, ENF001, AE001, DM001, CF001, RL001,
 * IS001) tienen un mensaje GENÉRICO localizado, para que TODO error salga en el idioma del usuario aunque
 * no tenga un código específico.
 */
public enum ErrorCode {

    // ---------- genéricos por tipo de excepción ----------
    BR001("No se pudo completar la operación. Revisa los datos e inténtalo de nuevo.",
            "The operation could not be completed. Please check your input and try again.",
            "Não foi possível concluir a operação. Verifique os dados e tente novamente.", "无法完成操作。请检查输入后重试。",
            "L'opération n'a pas pu être effectuée. Vérifiez vos informations et réessayez.",
            "Der Vorgang konnte nicht abgeschlossen werden. Bitte überprüfe deine Eingaben und versuche es erneut.",
            "Impossibile completare l'operazione. Controlla i dati e riprova.",
            "De bewerking kon niet worden voltooid. Controleer je gegevens en probeer het opnieuw."), ENF001(
                    "No se encontró el recurso solicitado.", "The requested item was not found.",
                    "O recurso solicitado não foi encontrado.", "未找到请求的资源。", "La ressource demandée est introuvable.",
                    "Die angeforderte Ressource wurde nicht gefunden.", "La risorsa richiesta non è stata trovata.",
                    "De gevraagde bron is niet gevonden."), AE001(
                            "Hay datos no válidos. Revisa los campos e inténtalo de nuevo.",
                            "Some data is invalid. Please review the fields and try again.",
                            "Alguns dados são inválidos. Reveja os campos e tente novamente.", "部分数据无效。请检查字段后重试。",
                            "Certaines données sont invalides. Vérifiez les champs et réessayez.",
                            "Einige Daten sind ungültig. Überprüfe die Felder und versuche es erneut.",
                            "Alcuni dati non sono validi. Controlla i campi e riprova.",
                            "Sommige gegevens zijn ongeldig. Controleer de velden en probeer het opnieuw."), DM001(
                                    "El recurso ya existe o hay un conflicto con el estado actual.",
                                    "The resource already exists or conflicts with the current state.",
                                    "O recurso já existe ou há um conflito com o estado atual.", "资源已存在或与当前状态冲突。",
                                    "La ressource existe déjà ou est en conflit avec l'état actuel.",
                                    "Die Ressource existiert bereits oder steht im Konflikt mit dem aktuellen Status.",
                                    "La risorsa esiste già o è in conflitto con lo stato attuale.",
                                    "De bron bestaat al of is in conflict met de huidige status."), CF001(
                                            "El recurso ya existe o hay un conflicto con el estado actual.",
                                            "The resource already exists or conflicts with the current state.",
                                            "O recurso já existe ou há um conflito com o estado atual.",
                                            "资源已存在或与当前状态冲突。",
                                            "La ressource existe déjà ou est en conflit avec l'état actuel.",
                                            "Die Ressource existiert bereits oder steht im Konflikt mit dem aktuellen Status.",
                                            "La risorsa esiste già o è in conflitto con lo stato attuale.",
                                            "De bron bestaat al of is in conflict met de huidige status."), RL001(
                                                    "Demasiadas solicitudes. Espera unos segundos e inténtalo de nuevo.",
                                                    "Too many requests. Please wait a few seconds and try again.",
                                                    "Demasiados pedidos. Aguarde alguns segundos e tente novamente.",
                                                    "请求过于频繁。请稍等几秒后重试。",
                                                    "Trop de requêtes. Patientez quelques secondes et réessayez.",
                                                    "Zu viele Anfragen. Bitte warte einige Sekunden und versuche es erneut.",
                                                    "Troppe richieste. Attendi qualche secondo e riprova.",
                                                    "Te veel verzoeken. Wacht enkele seconden en probeer het opnieuw."), IS001(
                                                            "Ocurrió un error inesperado. Inténtalo de nuevo en unos minutos.",
                                                            "An unexpected error occurred. Please try again in a few minutes.",
                                                            "Ocorreu um erro inesperado. Tente novamente dentro de alguns minutos.",
                                                            "发生意外错误。请稍后几分钟再试。",
                                                            "Une erreur inattendue s'est produite. Réessayez dans quelques minutes.",
                                                            "Ein unerwarteter Fehler ist aufgetreten. Bitte versuche es in einigen Minuten erneut.",
                                                            "Si è verificato un errore imprevisto. Riprova tra qualche minuto.",
                                                            "Er is een onverwachte fout opgetreden. Probeer het over een paar minuten opnieuw."),

    // ---------- seguridad ----------
    /*
     * Los errores de acceso salían SIEMPRE en inglés: el manejador escribía «Unauthorized» a mano y aquí
     * no había ningún código de seguridad, así que `localize` devolvía null y pasaba el literal tal cual.
     * Quien entra con la contraseña mal en la aplicación, con el idioma en español, leía «Unauthorized».
     *
     * El texto sigue siendo el MISMO para todos los motivos —contraseña mala, cuenta sin activar,
     * bloqueada o inexistente—: traducirlo no puede convertirlo en un delator de qué cuentas existen.
     */
    SE001("No tienes permiso para hacer esto.", "You do not have permission to do this.",
            "Não tem permissão para fazer isto.", "您没有执行此操作的权限。",
            "Vous n'avez pas l'autorisation d'effectuer cette action.", "Du hast keine Berechtigung, das zu tun.",
            "Non hai i permessi per farlo.",
            "Je hebt geen toestemming om dit te doen."), SE002("El correo o la contraseña no son correctos.",
                    "The email or password is incorrect.", "O e-mail ou a palavra-passe não estão corretos.",
                    "邮箱或密码不正确。", "L'adresse e-mail ou le mot de passe est incorrect.",
                    "E-Mail-Adresse oder Passwort sind nicht korrekt.", "L'email o la password non sono corretti.",
                    "Het e-mailadres of wachtwoord is onjuist."), MFA_REQUIRED(
                            "Introduce el código de verificación de tu aplicación de autenticación.",
                            "Enter the verification code from your authenticator app.",
                            "Introduza o código de verificação da sua aplicação de autenticação.", "请输入身份验证器应用中的验证码。",
                            "Saisissez le code de vérification de votre application d'authentification.",
                            "Gib den Bestätigungscode aus deiner Authenticator-App ein.",
                            "Inserisci il codice di verifica della tua app di autenticazione.",
                            "Voer de verificatiecode uit je authenticator-app in."), MFA_INVALID(
                                    "El código de verificación no es correcto o ha caducado.",
                                    "The verification code is incorrect or has expired.",
                                    "O código de verificação não está correto ou expirou.", "验证码不正确或已过期。",
                                    "Le code de vérification est incorrect ou a expiré.",
                                    "Der Bestätigungscode ist falsch oder abgelaufen.",
                                    "Il codice di verifica non è corretto o è scaduto.",
                                    "De verificatiecode is onjuist of verlopen."),

    // ---------- petición con sesión que no sale de nuestra web (CSRF) ----------
    CSRF_REJECTED("No hemos podido comprobar esta acción. Recarga la página y vuelve a intentarlo.",
            "We couldn't verify this action. Reload the page and try again.",
            "Não foi possível verificar esta ação. Recarregue a página e tente novamente.", "无法验证此操作，请刷新页面后重试。",
            "Nous n'avons pas pu vérifier cette action. Rechargez la page et réessayez.",
            "Wir konnten diese Aktion nicht prüfen. Lade die Seite neu und versuche es noch einmal.",
            "Non siamo riusciti a verificare questa azione. Ricarica la pagina e riprova.",
            "We konden deze actie niet controleren. Laad de pagina opnieuw en probeer het nog eens."),

    // ---------- acceso con Google desde la app (selector nativo de Android) ----------
    GOOGLE_TOKEN_INVALID("No se ha podido comprobar tu cuenta de Google. Inténtalo de nuevo.",
            "We couldn't verify your Google account. Please try again.",
            "Não foi possível verificar a sua conta Google. Tente novamente.", "无法验证您的 Google 账号，请重试。",
            "Impossible de vérifier votre compte Google. Veuillez réessayer.",
            "Dein Google-Konto konnte nicht überprüft werden. Bitte versuche es erneut.",
            "Non è stato possibile verificare il tuo account Google. Riprova.",
            "We konden je Google-account niet verifiëren. Probeer het opnieuw."), GOOGLE_EMAIL_UNVERIFIED(
                    "Tu correo de Google no está verificado. Verifícalo en Google y vuelve a intentarlo.",
                    "Your Google email isn't verified. Verify it with Google and try again.",
                    "O seu e-mail do Google não está verificado. Verifique-o no Google e tente novamente.",
                    "您的 Google 邮箱尚未验证。请在 Google 中验证后重试。",
                    "Votre adresse e-mail Google n'est pas vérifiée. Vérifiez-la auprès de Google et réessayez.",
                    "Deine Google-E-Mail-Adresse ist nicht bestätigt. Bestätige sie bei Google und versuche es erneut.",
                    "La tua email di Google non è verificata. Verificala su Google e riprova.",
                    "Je Google-e-mailadres is niet geverifieerd. Verifieer het bij Google en probeer het opnieuw."), SOCIAL_LINK_REQUIRED(
                            "Ese correo ya tiene una cuenta con contraseña. Entra con ella una vez para vincular Google.",
                            "That email already has an account with a password. Sign in with it once to link Google.",
                            "Esse e-mail já tem uma conta com palavra-passe. Entre com ela uma vez para associar o Google.",
                            "该邮箱已有设置密码的账号。请先用密码登录一次以关联 Google。",
                            "Cette adresse e-mail a déjà un compte avec mot de passe. Connectez-vous une fois avec celui-ci pour associer Google.",
                            "Für diese E-Mail-Adresse gibt es bereits ein Konto mit Passwort. Melde dich einmal damit an, um Google zu verknüpfen.",
                            "Questa email ha già un account con password. Accedi una volta con quello per collegare Google.",
                            "Dit e-mailadres heeft al een account met wachtwoord. Log er één keer mee in om Google te koppelen."), SOCIAL_MFA_REQUIRED(
                                    "Tu cuenta tiene verificación en dos pasos. Entra con tu correo y contraseña.",
                                    "Your account has two-step verification. Sign in with your email and password.",
                                    "A sua conta tem verificação em dois passos. Entre com o seu e-mail e a palavra-passe.",
                                    "您的账号已开启两步验证。请使用邮箱和密码登录。",
                                    "Votre compte utilise la validation en deux étapes. Connectez-vous avec votre e-mail et votre mot de passe.",
                                    "Dein Konto hat die Bestätigung in zwei Schritten. Melde dich mit E-Mail und Passwort an.",
                                    "Il tuo account ha la verifica in due passaggi. Accedi con email e password.",
                                    "Je account heeft verificatie in twee stappen. Log in met je e-mailadres en wachtwoord."), SOCIAL_ACCOUNT_DISABLED(
                                            "Esta cuenta no está activa. Escríbenos si crees que es un error.",
                                            "This account is not active. Contact us if you think this is a mistake.",
                                            "Esta conta não está ativa. Contacte-nos se acha que é um erro.",
                                            "此账号未处于激活状态。如认为有误，请联系我们。",
                                            "Ce compte n'est pas actif. Contactez-nous si vous pensez qu'il s'agit d'une erreur.",
                                            "Dieses Konto ist nicht aktiv. Schreib uns, wenn du glaubst, dass es ein Fehler ist.",
                                            "Questo account non è attivo. Scrivici se pensi che sia un errore.",
                                            "Dit account is niet actief. Neem contact met ons op als je denkt dat dit een vergissing is."),

    // ---------- específicos ----------
    REVIEW_TOO_MANY_IMAGES("Puedes adjuntar como máximo 4 fotos a una reseña.",
            "You can attach up to 4 photos to a review.", "Pode anexar no máximo 4 fotos a uma avaliação.",
            "每条评价最多可附 4 张照片。", "Vous pouvez joindre au maximum 4 photos à un avis.",
            "Du kannst einer Bewertung höchstens 4 Fotos anhängen.",
            "Puoi allegare al massimo 4 foto a una recensione.",
            "Je kunt maximaal 4 foto's aan een beoordeling toevoegen."), REVIEW_IMAGE_INVALID(
                    "Una de las fotos no es válida. Usa imágenes JPG, PNG, WebP o GIF de tamaño normal.",
                    "One of the photos is not valid. Please use JPG, PNG, WebP or GIF images of a normal size.",
                    "Uma das fotos não é válida. Use imagens JPG, PNG, WebP ou GIF de tamanho normal.",
                    "其中一张照片无效。请使用尺寸正常的 JPG、PNG、WebP 或 GIF 图片。",
                    "Une des photos n'est pas valide. Utilisez des images JPG, PNG, WebP ou GIF de taille normale.",
                    "Eines der Fotos ist ungültig. Bitte verwende JPG-, PNG-, WebP- oder GIF-Bilder in normaler Größe.",
                    "Una delle foto non è valida. Usa immagini JPG, PNG, WebP o GIF di dimensioni normali.",
                    "Een van de foto's is ongeldig. Gebruik JPG-, PNG-, WebP- of GIF-afbeeldingen van normale grootte."), REVIEW_IMAGE_TOO_LARGE(
                            "Una de las fotos pesa más de 5 MB. Elige una más ligera.",
                            "One of the photos is larger than 5 MB. Please choose a smaller one.",
                            "Uma das fotos tem mais de 5 MB. Escolha uma mais leve.", "其中一张照片超过 5 MB。请选择较小的照片。",
                            "Une des photos pèse plus de 5 Mo. Choisissez-en une plus légère.",
                            "Eines der Fotos ist größer als 5 MB. Bitte wähle ein kleineres.",
                            "Una delle foto pesa più di 5 MB. Scegline una più leggera.",
                            "Een van de foto's is groter dan 5 MB. Kies een kleinere."), REVIEW_IMAGES_UNAVAILABLE(
                                    "Ahora mismo no podemos guardar fotos. Inténtalo de nuevo en unos minutos o publica la reseña sin fotos.",
                                    "We can't save photos right now. Please try again in a few minutes or post your review without photos.",
                                    "De momento não conseguimos guardar fotos. Tente novamente dentro de alguns minutos ou publique a avaliação sem fotos.",
                                    "目前无法保存照片。请几分钟后重试，或不带照片发布评价。",
                                    "Nous ne pouvons pas enregistrer de photos pour le moment. Réessayez dans quelques minutes ou publiez votre avis sans photos.",
                                    "Wir können gerade keine Fotos speichern. Versuche es in einigen Minuten erneut oder veröffentliche deine Bewertung ohne Fotos.",
                                    "Al momento non possiamo salvare foto. Riprova tra qualche minuto o pubblica la recensione senza foto.",
                                    "We kunnen nu geen foto's opslaan. Probeer het over een paar minuten opnieuw of plaats je beoordeling zonder foto's."), REVIEW_ALREADY_EXISTS(
                                            "Ya has publicado una reseña de este producto.",
                                            "You have already reviewed this product.",
                                            "Já publicou uma avaliação deste produto.", "您已经评价过该商品。",
                                            "Vous avez déjà publié un avis sur ce produit.",
                                            "Du hast dieses Produkt bereits bewertet.",
                                            "Hai già recensito questo prodotto.",
                                            "Je hebt dit product al beoordeeld."), REVIEW_RATE_LIMITED(
                                                    "Has publicado demasiadas reseñas en poco tiempo. Inténtalo de nuevo más tarde.",
                                                    "You have posted too many reviews in a short time. Please try again later.",
                                                    "Publicou demasiadas avaliações em pouco tempo. Tente novamente mais tarde.",
                                                    "您在短时间内发布了过多评价。请稍后再试。",
                                                    "Vous avez publié trop d'avis en peu de temps. Réessayez plus tard.",
                                                    "Du hast zu viele Bewertungen in kurzer Zeit veröffentlicht. Bitte versuche es später erneut.",
                                                    "Hai pubblicato troppe recensioni in poco tempo. Riprova più tardi.",
                                                    "Je hebt in korte tijd te veel beoordelingen geplaatst. Probeer het later opnieuw."), REVIEW_REPORT_RATE_LIMITED(
                                                            "Has enviado demasiadas denuncias en poco tiempo. Inténtalo de nuevo más tarde.",
                                                            "You have sent too many reports in a short time. Please try again later.",
                                                            "Enviou demasiadas denúncias em pouco tempo. Tente novamente mais tarde.",
                                                            "您在短时间内提交了过多举报。请稍后再试。",
                                                            "Vous avez envoyé trop de signalements en peu de temps. Réessayez plus tard.",
                                                            "Du hast in kurzer Zeit zu viele Meldungen gesendet. Bitte versuche es später erneut.",
                                                            "Hai inviato troppe segnalazioni in poco tempo. Riprova più tardi.",
                                                            "Je hebt in korte tijd te veel meldingen verstuurd. Probeer het later opnieuw."), ORDER_NOT_CANCELLABLE(
                                                                    "Este pedido ya ha sido procesado y no puede cancelarse. Si deseas devolverlo, contáctanos cuando lo recibas y gestionaremos la devolución.",
                                                                    "This order has already been processed and can no longer be cancelled. If you'd like to return it, please contact us once you receive it and we'll arrange the return.",
                                                                    "Esta encomenda já foi processada e não pode ser cancelada. Se desejar devolvê-la, contacte-nos quando a receber e trataremos da devolução.",
                                                                    "此订单已处理，无法取消。如需退货，请在收到后联系我们，我们将为您办理退货。",
                                                                    "Cette commande a déjà été traitée et ne peut plus être annulée. Si vous souhaitez la retourner, contactez-nous dès réception et nous organiserons le retour.",
                                                                    "Diese Bestellung wurde bereits bearbeitet und kann nicht mehr storniert werden. Wenn du sie zurückgeben möchtest, kontaktiere uns nach Erhalt und wir kümmern uns um die Rücksendung.",
                                                                    "Questo ordine è già stato elaborato e non può più essere annullato. Se desideri restituirlo, contattaci una volta ricevuto e gestiremo il reso.",
                                                                    "Deze bestelling is al verwerkt en kan niet meer worden geannuleerd. Als je hem wilt retourneren, neem dan contact met ons op zodra je hem hebt ontvangen en wij regelen de retour."), REFUND_NOT_POSSIBLE(
                                                                            "No hemos podido devolver el importe a tu método de pago original. Puedes cancelar recibiendo el dinero en tu billetera, o escríbenos y lo resolvemos.",
                                                                            "We couldn't refund the amount to your original payment method. You can cancel and receive the money in your wallet instead, or contact us and we'll sort it out.",
                                                                            "Não conseguimos devolver o valor ao seu método de pagamento original. Pode cancelar recebendo o dinheiro na sua carteira, ou contacte-nos e resolvemos.",
                                                                            "无法将款项退回您的原支付方式。您可以选择将金额退回钱包，或联系我们协助处理。",
                                                                            "Nous n'avons pas pu rembourser le montant sur votre moyen de paiement d'origine. Vous pouvez annuler en recevant l'argent sur votre portefeuille, ou nous contacter et nous nous en occupons.",
                                                                            "Wir konnten den Betrag nicht auf dein ursprüngliches Zahlungsmittel erstatten. Du kannst stattdessen stornieren und das Geld in deinem Wallet erhalten, oder schreib uns und wir kümmern uns darum.",
                                                                            "Non siamo riusciti a rimborsare l'importo sul tuo metodo di pagamento originale. Puoi annullare ricevendo il denaro nel tuo wallet, oppure scrivici e lo risolviamo.",
                                                                            "We konden het bedrag niet terugstorten naar je oorspronkelijke betaalmethode. Je kunt annuleren en het geld in je wallet ontvangen, of neem contact met ons op en wij lossen het op."), ORDER_NOT_PAYABLE(
                                                                                    "Este pedido ya no admite pago: se canceló o fue sustituido por otro más reciente. Vuelve a tu carrito y paga desde ahí.",
                                                                                    "This order can no longer be paid: it was cancelled or replaced by a newer one. Go back to your cart and pay from there.",
                                                                                    "Esta encomenda já não aceita pagamento: foi cancelada ou substituída por outra mais recente. Volte ao seu carrinho e pague a partir daí.",
                                                                                    "该订单已无法支付：已被取消或被较新的订单取代。请返回购物车重新支付。",
                                                                                    "Cette commande ne peut plus être payée : elle a été annulée ou remplacée par une plus récente. Retournez à votre panier et payez depuis là.",
                                                                                    "Diese Bestellung kann nicht mehr bezahlt werden: Die Bestellung wurde storniert oder durch eine neuere ersetzt. Gehe zurück in deinen Warenkorb und bezahle von dort aus.",
                                                                                    "Questo ordine non può più essere pagato: è stato annullato o sostituito da uno più recente. Torna al carrello e paga da lì.",
                                                                                    "Deze bestelling kan niet meer worden betaald: ze is geannuleerd of vervangen door een nieuwere. Ga terug naar je winkelwagen en betaal vanaf daar."), ORDER_NOT_FOUND(
                                                                                            "No se encontró el pedido.",
                                                                                            "The order could not be found.",
                                                                                            "Não foi possível encontrar a encomenda.",
                                                                                            "找不到该订单。",
                                                                                            "Commande introuvable.",
                                                                                            "Bestellung nicht gefunden.",
                                                                                            "Ordine non trovato.",
                                                                                            "Bestelling niet gevonden."), ORDER_NOT_CHARGED(
                                                                                                    "Este pedido no consta como cobrado.",
                                                                                                    "This order has not been paid.",
                                                                                                    "Esta encomenda não consta como paga.",
                                                                                                    "该订单没有付款记录。",
                                                                                                    "Cette commande n'a pas été payée.",
                                                                                                    "Diese Bestellung wurde nicht bezahlt.",
                                                                                                    "Questo ordine non risulta pagato.",
                                                                                                    "Deze bestelling is niet betaald."), COUPON_JUST_EXHAUSTED(
                                                                                                            "Ese cupón se acaba de agotar o ya lo has usado. Quítalo para continuar con tu pedido.",
                                                                                                            "That coupon has just run out or you have already used it. Remove it to continue with your order.",
                                                                                                            "Esse cupão acabou de se esgotar ou já o utilizou. Retire-o para continuar com a sua encomenda.",
                                                                                                            "该优惠券刚刚用完，或您已使用过。请移除后继续下单。",
                                                                                                            "Ce coupon vient d'être épuisé ou vous l'avez déjà utilisé. Retirez-le pour poursuivre votre commande.",
                                                                                                            "Dieser Gutschein ist gerade aufgebraucht oder du hast ihn schon verwendet. Entferne ihn, um fortzufahren.",
                                                                                                            "Questo coupon è appena esaurito o lo hai già usato. Rimuovilo per continuare con l'ordine.",
                                                                                                            "Deze coupon is net op of je hebt hem al gebruikt. Verwijder hem om door te gaan met je bestelling."), WALLET_INSUFFICIENT_BALANCE(
                                                                                                                    "No tienes saldo suficiente en tu billetera.",
                                                                                                                    "You don't have enough balance in your wallet.",
                                                                                                                    "Não tem saldo suficiente na sua carteira.",
                                                                                                                    "您的钱包余额不足。",
                                                                                                                    "Vous n'avez pas assez de solde dans votre portefeuille.",
                                                                                                                    "Du hast nicht genügend Guthaben in deinem Wallet.",
                                                                                                                    "Non hai saldo sufficiente nel tuo wallet.",
                                                                                                                    "Je hebt niet genoeg saldo in je wallet."), MOQ_NOT_REACHED(
                                                                                                                            "No llegas al pedido mínimo de uno de los productos. Puedes completarlo mezclando colores o tallas del mismo producto.",
                                                                                                                            "You haven't reached the minimum order for one of the products. You can make it up by mixing colours or sizes of the same product.",
                                                                                                                            "Não atingiu a encomenda mínima de um dos produtos. Pode completá-la misturando cores ou tamanhos do mesmo produto.",
                                                                                                                            "其中一件商品未达到起订量。可以用同一商品的不同颜色或尺码凑单。",
                                                                                                                            "Vous n'atteignez pas la commande minimale de l'un des produits. Vous pouvez la compléter en mélangeant couleurs ou tailles du même produit.",
                                                                                                                            "Bei einem der Produkte ist die Mindestbestellmenge nicht erreicht. Du kannst sie mit anderen Farben oder Größen desselben Produkts auffüllen.",
                                                                                                                            "Non raggiungi l'ordine minimo di uno dei prodotti. Puoi completarlo mescolando colori o taglie dello stesso prodotto.",
                                                                                                                            "Je haalt de minimale bestelhoeveelheid van een van de producten niet. Je kunt die aanvullen met andere kleuren of maten van hetzelfde product."), SHIPPING_NOT_AVAILABLE(
                                                                                                                                    "Ninguna de nuestras líneas de envío puede llevar este pedido a ese destino. Prueba a quitar algún producto o a cambiar la dirección.",
                                                                                                                                    "None of our shipping lines can carry this order to that destination. Try removing a product or changing the address.",
                                                                                                                                    "Nenhuma das nossas linhas de envio pode transportar esta encomenda para esse destino. Tente remover um produto ou alterar a morada.",
                                                                                                                                    "我们的物流线路均无法将此订单寄往该目的地。请尝试移除某件商品或更改地址。",
                                                                                                                                    "Aucune de nos lignes d'expédition ne peut acheminer cette commande vers cette destination. Essayez de retirer un produit ou de changer d'adresse.",
                                                                                                                                    "Keine unserer Versandlinien kann diese Bestellung an dieses Ziel liefern. Entferne ein Produkt oder ändere die Adresse.",
                                                                                                                                    "Nessuna delle nostre linee di spedizione può consegnare questo ordine a quella destinazione. Prova a rimuovere un prodotto o a cambiare indirizzo.",
                                                                                                                                    "Geen van onze verzendlijnen kan deze bestelling naar die bestemming brengen. Verwijder een product of wijzig het adres."), SHIPPING_PRODUCT_WITHOUT_CUSTOMS_CODE(
                                                                                                                                            "Uno de los productos del pedido todavía no se puede enviar: le falta la clasificación aduanera. Quítalo de la cesta o inténtalo más tarde.",
                                                                                                                                            "One of the products in your order can't be shipped yet: its customs classification is missing. Remove it from the cart or try again later.",
                                                                                                                                            "Um dos produtos da encomenda ainda não pode ser enviado: falta-lhe a classificação aduaneira. Retire-o do carrinho ou tente mais tarde.",
                                                                                                                                            "订单中有一件商品暂时无法发货：缺少海关归类。请将其从购物车移除，或稍后再试。",
                                                                                                                                            "L'un des produits de la commande ne peut pas encore être expédié : sa classification douanière est manquante. Retirez-le du panier ou réessayez plus tard.",
                                                                                                                                            "Eines der Produkte in deiner Bestellung kann noch nicht versendet werden: Es fehlt die Zolleinreihung. Entferne es aus dem Warenkorb oder versuche es später erneut.",
                                                                                                                                            "Uno dei prodotti dell'ordine non può ancora essere spedito: manca la classificazione doganale. Toglilo dal carrello o riprova più tardi.",
                                                                                                                                            "Een van de producten in je bestelling kan nog niet worden verzonden: de douaneclassificatie ontbreekt. Haal het uit de winkelwagen of probeer het later opnieuw."), PURCHASE_NOT_EXPORTED(
                                                                                                                                                    "Descarga antes el fichero de re-empaquetado y súbelo a Yunfulfillment: el número de la orden lo devuelve el OMS al importarlo.",
                                                                                                                                                    "Download the repacking file first and upload it to Yunfulfillment: the order number is returned by the OMS on import.",
                                                                                                                                                    "Descarregue primeiro o ficheiro de reembalagem e carregue-o no Yunfulfillment: o número da ordem é devolvido pelo OMS ao importar.",
                                                                                                                                                    "请先下载重新打包文件并上传到 Yunfulfillment：订单号由 OMS 在导入时返回。",
                                                                                                                                                    "Téléchargez d'abord le fichier de réemballage et importez-le dans Yunfulfillment : le numéro de commande est renvoyé par l'OMS à l'import.",
                                                                                                                                                    "Lade zuerst die Umpack-Datei herunter und spiele sie in Yunfulfillment ein: Die Auftragsnummer gibt das OMS beim Import zurück.",
                                                                                                                                                    "Scarica prima il file di reimballaggio e caricalo su Yunfulfillment: il numero dell'ordine lo restituisce l'OMS all'importazione.",
                                                                                                                                                    "Download eerst het herverpakkingsbestand en upload het naar Yunfulfillment: het ordernummer geeft het OMS terug bij de import."), PACK_ORDER_API_DISABLED(
                                                                                                                                                            "El registro automático en Yunfulfillment está apagado en este entorno.",
                                                                                                                                                            "Automatic registration with Yunfulfillment is switched off in this environment.",
                                                                                                                                                            "O registo automático no Yunfulfillment está desligado neste ambiente.",
                                                                                                                                                            "此环境已关闭 Yunfulfillment 自动登记。",
                                                                                                                                                            "L'enregistrement automatique chez Yunfulfillment est désactivé dans cet environnement.",
                                                                                                                                                            "Die automatische Registrierung bei Yunfulfillment ist in dieser Umgebung ausgeschaltet.",
                                                                                                                                                            "La registrazione automatica su Yunfulfillment è disattivata in questo ambiente.",
                                                                                                                                                            "De automatische registratie bij Yunfulfillment staat in deze omgeving uit."), PACK_ORDER_NOT_READY(
                                                                                                                                                                    "El pedido aún no se puede registrar en el almacén: revisa los motivos indicados.",
                                                                                                                                                                    "The order cannot be registered with the warehouse yet: check the reasons listed.",
                                                                                                                                                                    "A encomenda ainda não pode ser registada no armazém: verifique os motivos indicados.",
                                                                                                                                                                    "该订单暂时无法登记到仓库：请查看所列原因。",
                                                                                                                                                                    "La commande ne peut pas encore être enregistrée à l'entrepôt : vérifiez les motifs indiqués.",
                                                                                                                                                                    "Die Bestellung kann noch nicht im Lager registriert werden: Prüfe die genannten Gründe.",
                                                                                                                                                                    "L'ordine non può ancora essere registrato nel magazzino: controlla i motivi indicati.",
                                                                                                                                                                    "De bestelling kan nog niet in het magazijn worden geregistreerd: controleer de genoemde redenen."), PACK_ORDER_ALREADY_REGISTERED(
                                                                                                                                                                            "Este pedido ya está registrado en el almacén. Repetirlo crearía una orden duplicada.",
                                                                                                                                                                            "This order is already registered with the warehouse. Repeating it would create a duplicate order.",
                                                                                                                                                                            "Esta encomenda já está registada no armazém. Repetir criaria uma ordem duplicada.",
                                                                                                                                                                            "该订单已在仓库登记。重复登记会产生重复订单。",
                                                                                                                                                                            "Cette commande est déjà enregistrée à l'entrepôt. La répéter créerait un doublon.",
                                                                                                                                                                            "Diese Bestellung ist bereits im Lager registriert. Eine Wiederholung würde einen doppelten Auftrag erzeugen.",
                                                                                                                                                                            "Questo ordine è già registrato nel magazzino. Ripeterlo creerebbe un ordine duplicato.",
                                                                                                                                                                            "Deze bestelling is al in het magazijn geregistreerd. Herhalen zou een dubbele order aanmaken."), PACK_ORDER_NOT_PENDING(
                                                                                                                                                                                    "El registro no está en un estado que admita esta acción.",
                                                                                                                                                                                    "The registration is not in a state that allows this action.",
                                                                                                                                                                                    "O registo não está num estado que permita esta ação.",
                                                                                                                                                                                    "该登记当前状态不允许此操作。",
                                                                                                                                                                                    "L'enregistrement n'est pas dans un état qui permet cette action.",
                                                                                                                                                                                    "Die Registrierung befindet sich nicht in einem Zustand, der diese Aktion erlaubt.",
                                                                                                                                                                                    "La registrazione non è in uno stato che consenta questa azione.",
                                                                                                                                                                                    "De registratie bevindt zich niet in een toestand die deze actie toestaat."), PACK_ORDER_CANCEL_REJECTED(
                                                                                                                                                                                            "El almacén no ha aceptado anular la orden (puede que ya la haya procesado). El estado no ha cambiado.",
                                                                                                                                                                                            "The warehouse did not accept cancelling the order (it may already have processed it). The status has not changed.",
                                                                                                                                                                                            "O armazém não aceitou anular a ordem (pode já a ter processado). O estado não mudou.",
                                                                                                                                                                                            "仓库未接受取消该订单（可能已处理）。状态未改变。",
                                                                                                                                                                                            "L'entrepôt n'a pas accepté d'annuler la commande (il l'a peut-être déjà traitée). Le statut n'a pas changé.",
                                                                                                                                                                                            "Das Lager hat die Stornierung nicht akzeptiert (möglicherweise bereits bearbeitet). Der Status wurde nicht geändert.",
                                                                                                                                                                                            "Il magazzino non ha accettato l'annullamento dell'ordine (forse l'ha già elaborato). Lo stato non è cambiato.",
                                                                                                                                                                                            "Het magazijn heeft de annulering niet geaccepteerd (mogelijk al verwerkt). De status is niet gewijzigd."), PACK_ORDER_IN_PROGRESS(
                                                                                                                                                                                                    "El registro de este pedido ya está en curso. Espera a que termine.",
                                                                                                                                                                                                    "Registration of this order is already in progress. Wait for it to finish.",
                                                                                                                                                                                                    "O registo desta encomenda já está em curso. Aguarde que termine.",
                                                                                                                                                                                                    "该订单正在登记中，请等待完成。",
                                                                                                                                                                                                    "L'enregistrement de cette commande est déjà en cours. Attendez qu'il se termine.",
                                                                                                                                                                                                    "Die Registrierung dieser Bestellung läuft bereits. Warte, bis sie abgeschlossen ist.",
                                                                                                                                                                                                    "La registrazione di questo ordine è già in corso. Attendi che termini.",
                                                                                                                                                                                                    "De registratie van deze bestelling loopt al. Wacht tot ze klaar is."), PURCHASE_NOT_CANCELLED(
                                                                                                                                                                                                            "Solo se puede reabrir una compra cancelada.",
                                                                                                                                                                                                            "Only a cancelled purchase can be reopened.",
                                                                                                                                                                                                            "Só é possível reabrir uma compra cancelada.",
                                                                                                                                                                                                            "只能重新打开已取消的采购。",
                                                                                                                                                                                                            "Seul un achat annulé peut être rouvert.",
                                                                                                                                                                                                            "Nur ein stornierter Einkauf kann wieder geöffnet werden.",
                                                                                                                                                                                                            "Si può riaprire solo un acquisto annullato.",
                                                                                                                                                                                                            "Alleen een geannuleerde inkoop kan worden heropend."), PURCHASE_ORDER_CLOSED(
                                                                                                                                                                                                                    "El pedido de esta compra está cancelado o reembolsado: no se puede volver a comprar.",
                                                                                                                                                                                                                    "The order for this purchase is cancelled or refunded: it cannot be bought again.",
                                                                                                                                                                                                                    "A encomenda desta compra está cancelada ou reembolsada: não se pode voltar a comprar.",
                                                                                                                                                                                                                    "该采购对应的订单已取消或已退款，无法重新采购。",
                                                                                                                                                                                                                    "La commande de cet achat est annulée ou remboursée : impossible de la racheter.",
                                                                                                                                                                                                                    "Die Bestellung zu diesem Einkauf ist storniert oder erstattet: Ein erneuter Kauf ist nicht möglich.",
                                                                                                                                                                                                                    "L'ordine di questo acquisto è annullato o rimborsato: non si può riacquistare.",
                                                                                                                                                                                                                    "De bestelling van deze inkoop is geannuleerd of terugbetaald: ze kan niet opnieuw worden gekocht."), CART_EMPTY(
                                                                                                                                                                                                                            "Tu carrito debe tener al menos un producto.",
                                                                                                                                                                                                                            "Your cart must have at least one product.",
                                                                                                                                                                                                                            "O seu carrinho deve ter pelo menos um produto.",
                                                                                                                                                                                                                            "您的购物车至少需要一件商品。",
                                                                                                                                                                                                                            "Votre panier doit contenir au moins un produit.",
                                                                                                                                                                                                                            "Dein Warenkorb muss mindestens ein Produkt enthalten.",
                                                                                                                                                                                                                            "Il tuo carrello deve contenere almeno un prodotto.",
                                                                                                                                                                                                                            "Je winkelwagen moet minstens één product bevatten."), SHIPPING_ADDRESS_REQUIRED(
                                                                                                                                                                                                                                    "Debes indicar una dirección de envío.",
                                                                                                                                                                                                                                    "A shipping address is required.",
                                                                                                                                                                                                                                    "É necessário indicar uma morada de envio.",
                                                                                                                                                                                                                                    "需要填写收货地址。",
                                                                                                                                                                                                                                    "Une adresse de livraison est requise.",
                                                                                                                                                                                                                                    "Eine Lieferadresse ist erforderlich.",
                                                                                                                                                                                                                                    "È necessario un indirizzo di spedizione.",
                                                                                                                                                                                                                                    "Een verzendadres is verplicht."), PLAN_COUNTRY_REQUIRED(
                                                                                                                                                                                                                                            "Selecciona un país en tu perfil antes de contratar un plan.",
                                                                                                                                                                                                                                            "Select a country in your profile before subscribing to a plan.",
                                                                                                                                                                                                                                            "Selecione um país no seu perfil antes de contratar um plano.",
                                                                                                                                                                                                                                            "订阅套餐前，请先在个人资料中选择国家/地区。",
                                                                                                                                                                                                                                            "Sélectionnez un pays dans votre profil avant de souscrire à un plan.",
                                                                                                                                                                                                                                            "Wähle ein Land in deinem Profil, bevor du einen Plan abschließt.",
                                                                                                                                                                                                                                            "Seleziona un paese nel tuo profilo prima di sottoscrivere un piano.",
                                                                                                                                                                                                                                            "Selecteer een land in je profiel voordat je een abonnement afsluit."), PLAN_CARD_REQUIRED(
                                                                                                                                                                                                                                                    "Añade una tarjeta en tu perfil antes de contratar un plan.",
                                                                                                                                                                                                                                                    "Add a card in your profile before subscribing to a plan.",
                                                                                                                                                                                                                                                    "Adicione um cartão no seu perfil antes de contratar um plano.",
                                                                                                                                                                                                                                                    "订阅套餐前，请先在个人资料中添加银行卡。",
                                                                                                                                                                                                                                                    "Ajoutez une carte dans votre profil avant de souscrire à un plan.",
                                                                                                                                                                                                                                                    "Füge eine Karte in deinem Profil hinzu, bevor du einen Plan abschließt.",
                                                                                                                                                                                                                                                    "Aggiungi una carta nel tuo profilo prima di sottoscrivere un piano.",
                                                                                                                                                                                                                                                    "Voeg een kaart toe in je profiel voordat je een abonnement afsluit."), FREE_TRIAL_ALREADY_USED(
                                                                                                                                                                                                                                                            "Ya has utilizado tu prueba gratis de 15 días. Elige un plan de pago.",
                                                                                                                                                                                                                                                            "You have already used your 15-day free trial. Please choose a paid plan.",
                                                                                                                                                                                                                                                            "Já utilizou a sua avaliação gratuita de 15 dias. Escolha um plano pago.",
                                                                                                                                                                                                                                                            "您已经使用过 15 天免费试用。请选择一个付费套餐。",
                                                                                                                                                                                                                                                            "Vous avez déjà utilisé votre essai gratuit de 15 jours. Choisissez un forfait payant.",
                                                                                                                                                                                                                                                            "Du hast deine 15-tägige kostenlose Testphase bereits genutzt. Bitte wähle einen kostenpflichtigen Tarif.",
                                                                                                                                                                                                                                                            "Hai già utilizzato la tua prova gratuita di 15 giorni. Scegli un piano a pagamento.",
                                                                                                                                                                                                                                                            "Je hebt je gratis proefperiode van 15 dagen al gebruikt. Kies een betaald abonnement."), CART_ITEM_UNAVAILABLE(
                                                                                                                                                                                                                                                                    "Uno de los productos de tu carrito ya no está disponible porque el catálogo se actualizó. Quítalo y vuelve a añadirlo desde el catálogo.",
                                                                                                                                                                                                                                                                    "One of the products in your cart is no longer available because the catalog was updated. Remove it and add it again from the catalog.",
                                                                                                                                                                                                                                                                    "Um dos produtos do seu carrinho já não está disponível porque o catálogo foi atualizado. Remova-o e adicione-o novamente a partir do catálogo.",
                                                                                                                                                                                                                                                                    "您购物车中的某件商品已不再可用，因为目录已更新。请将其移除并从目录中重新添加。",
                                                                                                                                                                                                                                                                    "L'un des produits de votre panier n'est plus disponible car le catalogue a été mis à jour. Retirez-le et ajoutez-le à nouveau depuis le catalogue.",
                                                                                                                                                                                                                                                                    "Eines der Produkte in deinem Warenkorb ist nicht mehr verfügbar, da der Katalog aktualisiert wurde. Entferne es und füge es erneut aus dem Katalog hinzu.",
                                                                                                                                                                                                                                                                    "Uno dei prodotti nel carrello non è più disponibile perché il catalogo è stato aggiornato. Rimuovilo e aggiungilo di nuovo dal catalogo.",
                                                                                                                                                                                                                                                                    "Een van de producten in je winkelwagen is niet meer beschikbaar omdat de catalogus is bijgewerkt. Verwijder het en voeg het opnieuw toe vanuit de catalogus."), ACCOUNT_NOT_ACTIVATED(
                                                                                                                                                                                                                                                                            "Tu cuenta aún no está activada. Escribe el código de 6 cifras que te enviamos por correo.",
                                                                                                                                                                                                                                                                            "Your account isn't activated yet. Enter the 6-digit code we emailed you.",
                                                                                                                                                                                                                                                                            "A sua conta ainda não está ativada. Introduza o código de 6 dígitos que lhe enviámos por e-mail.",
                                                                                                                                                                                                                                                                            "您的账户尚未激活。请输入我们通过邮件发送给您的 6 位验证码。",
                                                                                                                                                                                                                                                                            "Votre compte n'est pas encore activé. Saisissez le code à 6 chiffres que nous vous avons envoyé par e-mail.",
                                                                                                                                                                                                                                                                            "Dein Konto ist noch nicht aktiviert. Gib den 6-stelligen Code ein, den wir dir per E-Mail geschickt haben.",
                                                                                                                                                                                                                                                                            "Il tuo account non è ancora attivo. Inserisci il codice di 6 cifre che ti abbiamo inviato via email.",
                                                                                                                                                                                                                                                                            "Je account is nog niet geactiveerd. Voer de 6-cijferige code in die we je per e-mail hebben gestuurd."), ACTIVATION_CODE_INVALID(
                                                                                                                                                                                                                                                                                    "El código de activación no es válido o ha caducado. Si lo necesitas, pide otro.",
                                                                                                                                                                                                                                                                                    "The activation code is invalid or has expired. Request a new one if you need it.",
                                                                                                                                                                                                                                                                                    "O código de ativação é inválido ou expirou. Se precisar, peça outro.",
                                                                                                                                                                                                                                                                                    "激活码无效或已过期。如有需要，请重新获取。",
                                                                                                                                                                                                                                                                                    "Le code d'activation n'est pas valide ou a expiré. Demandez-en un nouveau si nécessaire.",
                                                                                                                                                                                                                                                                                    "Der Aktivierungscode ist ungültig oder abgelaufen. Fordere bei Bedarf einen neuen an.",
                                                                                                                                                                                                                                                                                    "Il codice di attivazione non è valido o è scaduto. Se ti serve, richiedine un altro.",
                                                                                                                                                                                                                                                                                    "De activeringscode is ongeldig of verlopen. Vraag zo nodig een nieuwe aan."), DELETION_CODE_INVALID(
                                                                                                                                                                                                                                                                                            "El código de eliminación no es válido o ha expirado.",
                                                                                                                                                                                                                                                                                            "The deletion code is invalid or has expired.",
                                                                                                                                                                                                                                                                                            "O código de eliminação é inválido ou expirou.",
                                                                                                                                                                                                                                                                                            "删除验证码无效或已过期。",
                                                                                                                                                                                                                                                                                            "Le code de suppression est invalide ou a expiré.",
                                                                                                                                                                                                                                                                                            "Der Löschcode ist ungültig oder abgelaufen.",
                                                                                                                                                                                                                                                                                            "Il codice di eliminazione non è valido o è scaduto.",
                                                                                                                                                                                                                                                                                            "De verwijdercode is ongeldig of verlopen."), PRODUCT_SOURCE_URL_INVALID(
                                                                                                                                                                                                                                                                                                    "El enlace de origen no es válido: debe ser una dirección http(s) de 1688 o Alibaba.",
                                                                                                                                                                                                                                                                                                    "The source link is not valid: it must be an http(s) address from 1688 or Alibaba.",
                                                                                                                                                                                                                                                                                                    "A ligação de origem não é válida: tem de ser um endereço http(s) do 1688 ou da Alibaba.",
                                                                                                                                                                                                                                                                                                    "来源链接无效：必须是 1688 或 Alibaba 的 http(s) 网址。",
                                                                                                                                                                                                                                                                                                    "Le lien d'origine n'est pas valide : il doit s'agir d'une adresse http(s) de 1688 ou Alibaba.",
                                                                                                                                                                                                                                                                                                    "Der Herkunftslink ist ungültig: Es muss eine http(s)-Adresse von 1688 oder Alibaba sein.",
                                                                                                                                                                                                                                                                                                    "Il link di origine non è valido: deve essere un indirizzo http(s) di 1688 o Alibaba.",
                                                                                                                                                                                                                                                                                                    "De bronlink is niet geldig: het moet een http(s)-adres van 1688 of Alibaba zijn."), PAYPAL_NOT_AVAILABLE(
                                                                                                                                                                                                                                                                                                            "PayPal no está disponible por ahora. Paga con tarjeta o con tu saldo.",
                                                                                                                                                                                                                                                                                                            "PayPal is not available right now. Pay by card or with your balance.",
                                                                                                                                                                                                                                                                                                            "O PayPal não está disponível de momento. Pague com cartão ou com o seu saldo.",
                                                                                                                                                                                                                                                                                                            "PayPal 暂时不可用。请使用银行卡或账户余额支付。",
                                                                                                                                                                                                                                                                                                            "PayPal n'est pas disponible pour le moment. Payez par carte ou avec votre solde.",
                                                                                                                                                                                                                                                                                                            "PayPal ist derzeit nicht verfügbar. Bezahle mit Karte oder mit deinem Guthaben.",
                                                                                                                                                                                                                                                                                                            "PayPal non è disponibile al momento. Paga con carta o con il tuo saldo.",
                                                                                                                                                                                                                                                                                                            "PayPal is momenteel niet beschikbaar. Betaal met kaart of met je saldo."),

    // ---------- códigos que antes salían con texto fijo (18-dic-2026) ----------
    CAPTCHA_FAILED("Verificación anti-robot fallida o caducada. Vuelve a intentarlo.",
            "The anti-bot check failed or has expired. Please try again.",
            "A verificação anti-robô falhou ou expirou. Tente novamente.", "人机验证失败或已过期。请重试。",
            "La vérification anti-robot a échoué ou a expiré. Veuillez réessayer.",
            "Die Anti-Roboter-Prüfung ist fehlgeschlagen oder abgelaufen. Bitte versuche es erneut.",
            "La verifica anti-robot non è riuscita o è scaduta. Riprova.",
            "De anti-robotcontrole is mislukt of verlopen. Probeer het opnieuw."), CONTACT_INVALID(
                    "Revisa el formulario: indica un email válido y escribe un mensaje (y un asunto, si se pide).",
                    "Please check the form: enter a valid email and write a message (and a subject, if requested).",
                    "Verifique o formulário: indique um e-mail válido e escreva uma mensagem (e um assunto, se for pedido).",
                    "请检查表单：请填写有效的电子邮箱并输入留言（如需填写主题，也请一并填写）。",
                    "Veuillez vérifier le formulaire : indiquez une adresse e-mail valide et rédigez un message (et un objet, s'il est demandé).",
                    "Bitte überprüfe das Formular: Gib eine gültige E-Mail-Adresse an und schreibe eine Nachricht (und einen Betreff, falls verlangt).",
                    "Controlla il modulo: indica un'email valida e scrivi un messaggio (e un oggetto, se richiesto).",
                    "Controleer het formulier: vul een geldig e-mailadres in en schrijf een bericht (en een onderwerp, indien gevraagd)."), CUSTOMS_THRESHOLD_EXCEEDED(
                            "El valor de los productos supera el límite de importación de {0}{1}, por encima del cual se aplican aranceles de aduana. Reduce el carrito por debajo de ese importe para completar la compra.",
                            "The value of the products exceeds the import limit for {0}{1}, above which customs duties apply. Reduce your cart below that amount to complete the purchase.",
                            "O valor dos produtos excede o limite de importação de {0}{1}, acima do qual são aplicados direitos aduaneiros. Reduza o carrinho para abaixo desse valor para concluir a compra.",
                            "商品价值超过了{0}的进口限额{1}，超过该限额将征收关税。请将购物车金额减少到限额以下，以完成购买。",
                            "La valeur des produits dépasse la limite d'importation de {0}{1}, au-delà de laquelle des droits de douane s'appliquent. Veuillez réduire votre panier en dessous de ce montant pour finaliser l'achat.",
                            "Der Warenwert überschreitet die Einfuhrgrenze für {0}{1}, ab der Zollgebühren anfallen. Reduziere deinen Warenkorb unter diesen Betrag, um den Kauf abzuschließen.",
                            "Il valore dei prodotti supera il limite di importazione per {0}{1}, oltre il quale si applicano i dazi doganali. Riduci il carrello al di sotto di tale importo per completare l'acquisto.",
                            "De waarde van de producten overschrijdt de invoerlimiet voor {0}{1}, waarboven douanerechten worden geheven. Verlaag je winkelwagen tot onder dat bedrag om de aankoop te voltooien."), INVALID_QUANTITY(
                                    "La cantidad por línea debe estar entre 1 y {0}.",
                                    "The quantity per line must be between 1 and {0}.",
                                    "A quantidade por linha deve estar entre 1 e {0}.", "每行的数量必须在 1 到 {0} 之间。",
                                    "La quantité par ligne doit être comprise entre 1 et {0}.",
                                    "Die Menge pro Position muss zwischen 1 und {0} liegen.",
                                    "La quantità per riga deve essere compresa tra 1 e {0}.",
                                    "De hoeveelheid per regel moet tussen 1 en {0} liggen."), VARIANT_IMAGE_NOT_OURS(
                                            "La foto tiene que ser una de las guardadas en nuestro almacén. Súbela primero a la ficha.",
                                            "The photo must be one stored in our media storage. Upload it to the product first.",
                                            "A foto tem de ser uma das guardadas no nosso armazenamento. Carregue-a primeiro na ficha.",
                                            "图片必须是保存在我们媒体库中的图片。请先将其上传到商品页。",
                                            "La photo doit être une de celles stockées dans notre espace média. Ajoutez-la d’abord à la fiche.",
                                            "Das Foto muss aus unserem Medienspeicher stammen. Lade es zuerst beim Produkt hoch.",
                                            "La foto deve essere una di quelle salvate nel nostro archivio. Caricala prima nella scheda.",
                                            "De foto moet in onze mediaopslag staan. Upload hem eerst bij het product."), LOGIN_REQUIRED_TO_SEE_MORE(
                                                    "Inicia sesión para seguir viendo el catálogo.",
                                                    "Sign in to keep browsing the catalogue.",
                                                    "Inicie sessão para continuar a ver o catálogo.", "请登录后继续浏览商品目录。",
                                                    "Connectez-vous pour continuer à parcourir le catalogue.",
                                                    "Melde dich an, um den Katalog weiter anzusehen.",
                                                    "Accedi per continuare a sfogliare il catalogo.",
                                                    "Log in om verder door de catalogus te bladeren."), NAME_MARKUP_NOT_ALLOWED(
                                                            "El nombre no puede contener los signos < ni >.",
                                                            "The name cannot contain the characters < or >.",
                                                            "O nome não pode conter os sinais < nem >.",
                                                            "名称不能包含 < 或 > 符号。",
                                                            "Le nom ne peut pas contenir les caractères < ou >.",
                                                            "Der Name darf die Zeichen < und > nicht enthalten.",
                                                            "Il nome non può contenere i caratteri < o >.",
                                                            "De naam mag de tekens < en > niet bevatten."), SHOP_PRODUCT_NOT_AVAILABLE(
                                                                    "El producto no está disponible y no se puede publicar en tu tienda.",
                                                                    "This product is not available and cannot be published to your store.",
                                                                    "O produto não está disponível e não pode ser publicado na sua loja.",
                                                                    "该商品暂不可售，无法发布到您的店铺。",
                                                                    "Ce produit n'est pas disponible et ne peut pas être publié dans votre boutique.",
                                                                    "Das Produkt ist nicht verfügbar und kann nicht in deinem Shop veröffentlicht werden.",
                                                                    "Il prodotto non è disponibile e non può essere pubblicato nel tuo negozio.",
                                                                    "Dit product is niet beschikbaar en kan niet in je winkel worden gepubliceerd."), SHOP_PRODUCT_NOT_TRANSLATED(
                                                                            "El producto todavía no está traducido a tu idioma; no se ha publicado.",
                                                                            "This product has not been translated into your language yet, so it was not published.",
                                                                            "O produto ainda não está traduzido para o seu idioma; não foi publicado.",
                                                                            "该商品尚未翻译成您的语言，因此未发布。",
                                                                            "Ce produit n'est pas encore traduit dans votre langue ; il n'a pas été publié.",
                                                                            "Das Produkt ist noch nicht in deine Sprache übersetzt und wurde nicht veröffentlicht.",
                                                                            "Il prodotto non è ancora tradotto nella tua lingua e non è stato pubblicato.",
                                                                            "Dit product is nog niet in jouw taal vertaald en is niet gepubliceerd."), SHOP_PRICE_UNAVAILABLE(
                                                                                    "No se puede calcular el precio del producto en {0}, la divisa de tu tienda.",
                                                                                    "The price of this product cannot be calculated in {0}, the currency of your store.",
                                                                                    "Não é possível calcular o preço do produto em {0}, a moeda da sua loja.",
                                                                                    "无法以您店铺的货币 {0} 计算该商品价格。",
                                                                                    "Impossible de calculer le prix de ce produit en {0}, la devise de votre boutique.",
                                                                                    "Der Preis des Produkts kann nicht in {0}, der Währung deines Shops, berechnet werden.",
                                                                                    "Non è possibile calcolare il prezzo del prodotto in {0}, la valuta del tuo negozio.",
                                                                                    "De prijs van dit product kan niet worden berekend in {0}, de valuta van je winkel."), PRODUCT_UNAVAILABLE(
                                                                                            "«{0}» ya no está disponible. Quítalo del carrito para continuar.",
                                                                                            "“{0}” is no longer available. Remove it from your cart to continue.",
                                                                                            "«{0}» já não está disponível. Retire-o do carrinho para continuar.",
                                                                                            "“{0}”已不再可售。请将其从购物车中移除后继续。",
                                                                                            "« {0} » n'est plus disponible. Veuillez le retirer de votre panier pour continuer.",
                                                                                            "„{0}“ ist nicht mehr verfügbar. Entferne den Artikel aus dem Warenkorb, um fortzufahren.",
                                                                                            "«{0}» non è più disponibile. Rimuovilo dal carrello per continuare.",
                                                                                            "“{0}” is niet meer beschikbaar. Verwijder het uit je winkelwagen om verder te gaan."), UNSERVICEABLE_POSTAL_CODE(
                                                                                                    "El transportista no entrega en el código postal {0}. Prueba con otra dirección.",
                                                                                                    "The carrier does not deliver to postal code {0}. Please try another address.",
                                                                                                    "A transportadora não entrega no código postal {0}. Experimente outra morada.",
                                                                                                    "承运商不派送至邮政编码 {0}。请尝试其他地址。",
                                                                                                    "Le transporteur ne livre pas au code postal {0}. Veuillez essayer une autre adresse.",
                                                                                                    "Der Versanddienstleister liefert nicht an die Postleitzahl {0}. Versuche es mit einer anderen Adresse.",
                                                                                                    "Il corriere non consegna al CAP {0}. Prova con un altro indirizzo.",
                                                                                                    "De vervoerder bezorgt niet op postcode {0}. Probeer een ander adres."), EU_COUNTRY_LOCKED(
                                                                                                            "Los usuarios registrados en la UE no pueden cambiar su país.",
                                                                                                            "Users registered in the EU cannot change their country.",
                                                                                                            "Os utilizadores registados na UE não podem alterar o seu país.",
                                                                                                            "在欧盟注册的用户无法更改所在国家/地区。",
                                                                                                            "Les utilisateurs inscrits dans l'UE ne peuvent pas changer de pays.",
                                                                                                            "In der EU registrierte Nutzer können ihr Land nicht ändern.",
                                                                                                            "Gli utenti registrati nell'UE non possono cambiare paese.",
                                                                                                            "Gebruikers die in de EU zijn geregistreerd, kunnen hun land niet wijzigen."), INCOMPLETE_CUSTOMS_DATA(
                                                                                                                    "Faltan datos obligatorios de aduana. {0}. Complétalos en la ficha del producto y vuelve a intentarlo.",
                                                                                                                    "Required customs data is missing. {0}. Complete it in the product page and try again.",
                                                                                                                    "Faltam dados aduaneiros obrigatórios. {0}. Complete-os na ficha do produto e tente novamente.",
                                                                                                                    "缺少必填的海关数据。{0}。请在商品页面补全后重试。",
                                                                                                                    "Des données douanières obligatoires sont manquantes. {0}. Veuillez les compléter dans la fiche produit et réessayer.",
                                                                                                                    "Es fehlen verpflichtende Zolldaten. {0}. Ergänze sie auf der Produktseite und versuche es erneut.",
                                                                                                                    "Mancano dati doganali obbligatori. {0}. Completali nella scheda del prodotto e riprova.",
                                                                                                                    "Verplichte douanegegevens ontbreken. {0}. Vul ze aan op de productpagina en probeer het opnieuw."), INVALID_EMAIL(
                                                                                                                            "El email de PayPal no es válido.",
                                                                                                                            "The PayPal email is not valid.",
                                                                                                                            "O e-mail do PayPal não é válido.",
                                                                                                                            "PayPal 邮箱无效。",
                                                                                                                            "L'adresse e-mail PayPal n'est pas valide.",
                                                                                                                            "Die PayPal-E-Mail-Adresse ist ungültig.",
                                                                                                                            "L'email di PayPal non è valida.",
                                                                                                                            "Het PayPal-e-mailadres is ongeldig."), INVALID_IBAN(
                                                                                                                                    "El IBAN no es válido.",
                                                                                                                                    "The IBAN is not valid.",
                                                                                                                                    "O IBAN não é válido.",
                                                                                                                                    "IBAN 无效。",
                                                                                                                                    "L'IBAN n'est pas valide.",
                                                                                                                                    "Die IBAN ist ungültig.",
                                                                                                                                    "L'IBAN non è valido.",
                                                                                                                                    "De IBAN is ongeldig."), INVALID_PASSWORD(
                                                                                                                                            "La contraseña es incorrecta.",
                                                                                                                                            "The password is incorrect.",
                                                                                                                                            "A palavra-passe está incorreta.",
                                                                                                                                            "密码不正确。",
                                                                                                                                            "Le mot de passe est incorrect.",
                                                                                                                                            "Das Passwort ist falsch.",
                                                                                                                                            "La password non è corretta.",
                                                                                                                                            "Het wachtwoord is onjuist."), INVALID_PAYOUT_METHOD(
                                                                                                                                                    "El método de cobro no es válido.",
                                                                                                                                                    "The payout method is not valid.",
                                                                                                                                                    "O método de recebimento não é válido.",
                                                                                                                                                    "收款方式无效。",
                                                                                                                                                    "Le mode de versement n'est pas valide.",
                                                                                                                                                    "Die Auszahlungsmethode ist ungültig.",
                                                                                                                                                    "Il metodo di pagamento non è valido.",
                                                                                                                                                    "De uitbetalingsmethode is ongeldig."), PAYOUT_DETAILS_MISSING(
                                                                                                                                                            "Configura primero los datos del método de cobro elegido (cuenta bancaria o PayPal).",
                                                                                                                                                            "First set up the details of the payout method you chose (bank account or PayPal).",
                                                                                                                                                            "Configure primeiro os dados do método de recebimento escolhido (conta bancária ou PayPal).",
                                                                                                                                                            "请先设置所选收款方式的信息（银行账户或 PayPal）。",
                                                                                                                                                            "Veuillez d'abord renseigner les informations du mode de versement choisi (compte bancaire ou PayPal).",
                                                                                                                                                            "Richte zuerst die Daten der gewählten Auszahlungsmethode ein (Bankkonto oder PayPal).",
                                                                                                                                                            "Configura prima i dati del metodo di pagamento scelto (conto bancario o PayPal).",
                                                                                                                                                            "Stel eerst de gegevens van de gekozen uitbetalingsmethode in (bankrekening of PayPal)."), INVALID_POSTAL_CODE(
                                                                                                                                                                    "El código postal no es válido para {0}. Ejemplo: {1}",
                                                                                                                                                                    "The postal code is not valid for {0}. Example: {1}",
                                                                                                                                                                    "O código postal não é válido para {0}. Exemplo: {1}",
                                                                                                                                                                    "邮政编码对 {0} 无效。示例：{1}",
                                                                                                                                                                    "Le code postal n'est pas valide pour {0}. Exemple : {1}",
                                                                                                                                                                    "Die Postleitzahl ist für {0} ungültig. Beispiel: {1}",
                                                                                                                                                                    "Il CAP non è valido per {0}. Esempio: {1}",
                                                                                                                                                                    "De postcode is niet geldig voor {0}. Voorbeeld: {1}"), INVALID_POSTAL_CODE_NO_EXAMPLE(
                                                                                                                                                                            "El código postal no es válido para {0}.",
                                                                                                                                                                            "The postal code is not valid for {0}.",
                                                                                                                                                                            "O código postal não é válido para {0}.",
                                                                                                                                                                            "邮政编码对 {0} 无效。",
                                                                                                                                                                            "Le code postal n'est pas valide pour {0}.",
                                                                                                                                                                            "Die Postleitzahl ist für {0} ungültig.",
                                                                                                                                                                            "Il CAP non è valido per {0}.",
                                                                                                                                                                            "De postcode is niet geldig voor {0}."), MOCK_PAYMENT_DISABLED(
                                                                                                                                                                                    "Los pagos simulados no están permitidos en este entorno.",
                                                                                                                                                                                    "Simulated payments are not allowed in this environment.",
                                                                                                                                                                                    "Os pagamentos simulados não são permitidos neste ambiente.",
                                                                                                                                                                                    "此环境不允许模拟支付。",
                                                                                                                                                                                    "Les paiements simulés ne sont pas autorisés dans cet environnement.",
                                                                                                                                                                                    "Simulierte Zahlungen sind in dieser Umgebung nicht erlaubt.",
                                                                                                                                                                                    "I pagamenti simulati non sono consentiti in questo ambiente.",
                                                                                                                                                                                    "Gesimuleerde betalingen zijn in deze omgeving niet toegestaan."), PAYMENT_REQUIRES_REAL_CONFIRMATION(
                                                                                                                                                                                            "Este pago debe completarse en la pasarela de pago real.",
                                                                                                                                                                                            "This payment must be completed in the real payment gateway.",
                                                                                                                                                                                            "Este pagamento tem de ser concluído na plataforma de pagamento real.",
                                                                                                                                                                                            "此付款必须在真实支付网关中完成。",
                                                                                                                                                                                            "Ce paiement doit être finalisé sur la passerelle de paiement réelle.",
                                                                                                                                                                                            "Diese Zahlung muss im echten Zahlungsportal abgeschlossen werden.",
                                                                                                                                                                                            "Questo pagamento deve essere completato nel gateway di pagamento reale.",
                                                                                                                                                                                            "Deze betaling moet worden voltooid in de echte betaalpoort."), PAYPAL_ALREADY_SAVED(
                                                                                                                                                                                                    "Esa cuenta de PayPal ya está guardada.",
                                                                                                                                                                                                    "That PayPal account is already saved.",
                                                                                                                                                                                                    "Essa conta PayPal já está guardada.",
                                                                                                                                                                                                    "该 PayPal 账户已保存。",
                                                                                                                                                                                                    "Ce compte PayPal est déjà enregistré.",
                                                                                                                                                                                                    "Dieses PayPal-Konto ist bereits gespeichert.",
                                                                                                                                                                                                    "Quell'account PayPal è già salvato.",
                                                                                                                                                                                                    "Dat PayPal-account is al opgeslagen."), PM_DELETE_CODE_INVALID(
                                                                                                                                                                                                            "El código no es válido o ha caducado.",
                                                                                                                                                                                                            "The code is not valid or has expired.",
                                                                                                                                                                                                            "O código não é válido ou expirou.",
                                                                                                                                                                                                            "验证码无效或已过期。",
                                                                                                                                                                                                            "Le code n'est pas valide ou a expiré.",
                                                                                                                                                                                                            "Der Code ist ungültig oder abgelaufen.",
                                                                                                                                                                                                            "Il codice non è valido o è scaduto.",
                                                                                                                                                                                                            "De code is ongeldig of verlopen."), VE007(
                                                                                                                                                                                                                    "La petición no es válida: faltan partes o el formato es incorrecto.",
                                                                                                                                                                                                                    "The request is not valid: parts are missing or the format is wrong.",
                                                                                                                                                                                                                    "O pedido não é válido: faltam partes ou o formato está incorreto.",
                                                                                                                                                                                                                    "请求无效：缺少部分内容或格式不正确。",
                                                                                                                                                                                                                    "La requête n'est pas valide : des parties sont manquantes ou le format est incorrect.",
                                                                                                                                                                                                                    "Die Anfrage ist ungültig: Teile fehlen oder das Format ist falsch.",
                                                                                                                                                                                                                    "La richiesta non è valida: mancano delle parti o il formato è errato.",
                                                                                                                                                                                                                    "Het verzoek is ongeldig: er ontbreken onderdelen of het formaat is onjuist."), INVALID_PATH(
                                                                                                                                                                                                                            "La dirección de la petición no es válida.",
                                                                                                                                                                                                                            "The request address is not valid.",
                                                                                                                                                                                                                            "O endereço do pedido não é válido.",
                                                                                                                                                                                                                            "请求地址无效。",
                                                                                                                                                                                                                            "L'adresse de la requête n'est pas valide.",
                                                                                                                                                                                                                            "Die Adresse der Anfrage ist ungültig.",
                                                                                                                                                                                                                            "L'indirizzo della richiesta non è valido.",
                                                                                                                                                                                                                            "Het adres van het verzoek is ongeldig."), SESSION_REVOKED(
                                                                                                                                                                                                                                    "Esta sesión se ha cerrado desde tus dispositivos. Vuelve a iniciar sesión.",
                                                                                                                                                                                                                                    "This session was closed from your devices. Please sign in again.",
                                                                                                                                                                                                                                    "Esta sessão foi terminada nos seus dispositivos. Inicie sessão novamente.",
                                                                                                                                                                                                                                    "此会话已从您的设备列表中关闭。请您重新登录。",
                                                                                                                                                                                                                                    "Cette session a été fermée depuis vos appareils. Reconnectez-vous.",
                                                                                                                                                                                                                                    "Diese Sitzung wurde über deine Geräte beendet. Melde dich erneut an.",
                                                                                                                                                                                                                                    "Questa sessione è stata chiusa dai tuoi dispositivi. Accedi di nuovo.",
                                                                                                                                                                                                                                    "Deze sessie is via je apparaten afgesloten. Log opnieuw in."), TOKEN_REVOKED(
                                                                                                                                                                                                                                            "Tu sesión se ha actualizado. Vuelve a iniciar sesión para continuar.",
                                                                                                                                                                                                                                            "Your session has changed. Please sign in again to continue.",
                                                                                                                                                                                                                                            "A sua sessão foi atualizada. Inicie sessão novamente para continuar.",
                                                                                                                                                                                                                                            "您的会话已更新。请重新登录后继续。",
                                                                                                                                                                                                                                            "Votre session a été mise à jour. Reconnectez-vous pour continuer.",
                                                                                                                                                                                                                                            "Deine Sitzung wurde aktualisiert. Melde dich erneut an, um fortzufahren.",
                                                                                                                                                                                                                                            "La tua sessione è stata aggiornata. Accedi di nuovo per continuare.",
                                                                                                                                                                                                                                            "Je sessie is bijgewerkt. Log opnieuw in om verder te gaan."), REAUTH_REQUIRED(
                                                                                                                                                                                                                                                    "Para cambiar la verificación en dos pasos, confirma tu contraseña o vuelve a iniciar sesión.",
                                                                                                                                                                                                                                                    "To change two-step verification, confirm your password or sign in again.",
                                                                                                                                                                                                                                                    "Para alterar a verificação em dois passos, confirme a sua palavra-passe ou inicie sessão novamente.",
                                                                                                                                                                                                                                                    "如需更改两步验证，请确认您的密码或重新登录。",
                                                                                                                                                                                                                                                    "Pour modifier la validation en deux étapes, confirmez votre mot de passe ou reconnectez-vous.",
                                                                                                                                                                                                                                                    "Um die Bestätigung in zwei Schritten zu ändern, bestätige dein Passwort oder melde dich erneut an.",
                                                                                                                                                                                                                                                    "Per modificare la verifica in due passaggi, conferma la password o accedi di nuovo.",
                                                                                                                                                                                                                                                    "Bevestig je wachtwoord of log opnieuw in om verificatie in twee stappen te wijzigen."), ACCOUNT_LOCKED(
                                                                                                                                                                                                                                                            "Demasiados intentos fallidos. Espera 15 minutos y vuelve a probar.",
                                                                                                                                                                                                                                                            "Too many failed attempts. Wait 15 minutes and try again.",
                                                                                                                                                                                                                                                            "Demasiadas tentativas falhadas. Aguarde 15 minutos e tente novamente.",
                                                                                                                                                                                                                                                            "失败次数过多。请您 15 分钟后重试。",
                                                                                                                                                                                                                                                            "Trop de tentatives échouées. Patientez 15 minutes et réessayez.",
                                                                                                                                                                                                                                                            "Zu viele Fehlversuche. Warte 15 Minuten und versuche es erneut.",
                                                                                                                                                                                                                                                            "Troppi tentativi non riusciti. Attendi 15 minuti e riprova.",
                                                                                                                                                                                                                                                            "Te veel mislukte pogingen. Wacht 15 minuten en probeer het opnieuw."), INVALID_OTP(
                                                                                                                                                                                                                                                                    "El código de verificación no es correcto.",
                                                                                                                                                                                                                                                                    "The verification code is incorrect.",
                                                                                                                                                                                                                                                                    "O código de verificação não está correto.",
                                                                                                                                                                                                                                                                    "验证码不正确。",
                                                                                                                                                                                                                                                                    "Le code de vérification est incorrect.",
                                                                                                                                                                                                                                                                    "Der Bestätigungscode ist falsch.",
                                                                                                                                                                                                                                                                    "Il codice di verifica non è corretto.",
                                                                                                                                                                                                                                                                    "De verificatiecode is onjuist."), MEASURES_OUT_OF_RANGE(
                                                                                                                                                                                                                                                                            "El peso debe estar entre 1 y 100.000 g y cada medida entre 0,1 y 1.000 cm. No se ha guardado nada.",
                                                                                                                                                                                                                                                                            "The weight must be between 1 and 100,000 g and each dimension between 0.1 and 1,000 cm. Nothing was saved.",
                                                                                                                                                                                                                                                                            "O peso deve estar entre 1 e 100.000 g e cada medida entre 0,1 e 1.000 cm. Nada foi guardado.",
                                                                                                                                                                                                                                                                            "重量必须在 1 至 100,000 克之间，每项尺寸必须在 0.1 至 1,000 厘米之间。未保存任何更改。",
                                                                                                                                                                                                                                                                            "Le poids doit être compris entre 1 et 100 000 g et chaque dimension entre 0,1 et 1 000 cm. Rien n'a été enregistré.",
                                                                                                                                                                                                                                                                            "Das Gewicht muss zwischen 1 und 100.000 g liegen, jedes Maß zwischen 0,1 und 1.000 cm. Es wurde nichts gespeichert.",
                                                                                                                                                                                                                                                                            "Il peso deve essere tra 1 e 100.000 g e ogni misura tra 0,1 e 1.000 cm. Non è stato salvato nulla.",
                                                                                                                                                                                                                                                                            "Het gewicht moet tussen 1 en 100.000 g liggen en elke afmeting tussen 0,1 en 1.000 cm. Er is niets opgeslagen."), VARIANT_NOT_OF_PRODUCT(
                                                                                                                                                                                                                                                                                    "Alguna variante ya no es de este producto. Recarga la ficha e inténtalo de nuevo.",
                                                                                                                                                                                                                                                                                    "One of the variants no longer belongs to this product. Reload the page and try again.",
                                                                                                                                                                                                                                                                                    "Uma das variantes já não pertence a este produto. Recarregue a página e tente novamente.",
                                                                                                                                                                                                                                                                                    "有规格已不属于该商品。请刷新页面后重试。",
                                                                                                                                                                                                                                                                                    "Une des variantes n'appartient plus à ce produit. Rechargez la page et réessayez.",
                                                                                                                                                                                                                                                                                    "Eine der Varianten gehört nicht mehr zu diesem Produkt. Lade die Seite neu und versuche es erneut.",
                                                                                                                                                                                                                                                                                    "Una delle varianti non appartiene più a questo prodotto. Ricarica la pagina e riprova.",
                                                                                                                                                                                                                                                                                    "Een van de varianten hoort niet meer bij dit product. Laad de pagina opnieuw en probeer het nogmaals.");

    /**
     * Orden EXACTO en el que cada constante declara sus textos. Añadir un idioma es añadirlo aquí y en
     * todas las constantes.
     */
    private enum Lang {
        ES, EN, PT, ZH, FR, DE, IT, NL;

        /** Idioma del código ISO recibido, con el castellano como respaldo. */
        static Lang of(String code) {
            for (Lang candidate : values()) {
                if (candidate.name().equalsIgnoreCase(code)) {
                    return candidate;
                }
            }
            return ES;
        }
    }

    private final List<String> messages;

    /**
     * Los textos llegan como lista variable en el orden de {@link Lang}: ocho parámetros {@code String}
     * seguidos son justo el caso en el que intercambiar dos al declarar una constante compila igual y el
     * error sale en el idioma equivocado. Si a una constante le faltara un idioma, la clase falla al
     * cargarse en vez de devolver un mensaje vacío al usuario.
     */
    ErrorCode(String... messages) {
        if (messages.length != Lang.values().length) {
            throw new IllegalArgumentException(
                    "Cada ErrorCode debe declarar " + Lang.values().length + " traducciones");
        }
        this.messages = List.of(messages);
    }

    public String of(String lang) {
        String code = lang == null ? "es" : lang.trim().toLowerCase(Locale.ROOT).split("[-_]")[0];
        return messages.get(Lang.of(code).ordinal());
    }

    /** Mensaje localizado para el {@code code} indicado, o {@code null} si el código no está catalogado. */
    public static String localize(String code, String lang) {
        return localize(code, lang, List.of());
    }

    /**
     * Igual que {@link #localize(String, String)}, sustituyendo {@code {0}}, {@code {1}}… por los datos de la
     * excepción (código postal, límite de aduana, nombre del producto…). Sustitución literal, no
     * {@code MessageFormat}: los apóstrofos del francés y del italiano rompen su sintaxis.
     */
    public static String localize(String code, String lang, List<String> params) {
        if (code == null || code.isBlank()) {
            return null;
        }
        try {
            String text = valueOf(code.trim()).of(lang);
            for (int i = 0; params != null && i < params.size(); i++) {
                text = text.replace("{" + i + "}", String.valueOf(params.get(i)));
            }
            return text;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
