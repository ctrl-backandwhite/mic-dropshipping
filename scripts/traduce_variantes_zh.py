# -*- coding: utf-8 -*-
"""Traduce los valores de variante chinos por COMPONENTES.

No es un traductor general: es un diccionario de los términos que de verdad aparecen en estas
fichas (colores, matices, prendas y coletillas del vendedor), aplicado de más largo a más corto
para que «藏蓝色» no se parta en «藏» + «蓝色». Lo que no reconoce se deja tal cual y se marca,
que es mejor que inventar.
"""
import re, sys
from pypinyin import lazy_pinyin

IDIOMAS = ['es', 'en', 'pt', 'fr', 'de', 'it', 'nl']

# token -> (es, en, pt, fr, de, it, nl)
T = {
    # ── colores compuestos primero ──────────────────────────────────────────────────────────
    '藏蓝色': ('azul marino','navy blue','azul-marinho','bleu marine','Marineblau','blu marino','marineblauw'),
    '藏青色': ('azul marino','navy blue','azul-marinho','bleu marine','Marineblau','blu marino','marineblauw'),
    '米黄色': ('beige','beige','bege','beige','Beige','beige','beige'),
    '胭脂红': ('rojo carmín','carmine red','vermelho carmim','rouge carmin','Karminrot','rosso carminio','karmijnrood'),
    '正绿色': ('verde puro','true green','verde puro','vert franc','Reingrün','verde pieno','zuiver groen'),
    '粉红色': ('rosa','pink','rosa','rose','Rosa','rosa','roze'),
    '荧光绿': ('verde flúor','fluorescent green','verde fluorescente','vert fluo','Neongrün','verde fluo','fluorgroen'),
    '大地黄': ('amarillo tierra','earth yellow','amarelo terra','jaune terre','Erdgelb','giallo terra','aardgeel'),
    '黑灰色': ('gris oscuro','dark grey','cinza-escuro','gris foncé','Dunkelgrau','grigio scuro','donkergrijs'),
    '复古蓝': ('azul vintage','vintage blue','azul vintage','bleu vintage','Vintageblau','blu vintage','vintageblauw'),
    '浅绿': ('verde claro','light green','verde-claro','vert clair','Hellgrün','verde chiaro','lichtgroen'),
    '深蓝': ('azul oscuro','dark blue','azul-escuro','bleu foncé','Dunkelblau','blu scuro','donkerblauw'),
    '米白': ('blanco crudo','off-white','branco-cru','blanc cassé','Cremeweiß','bianco crema','gebroken wit'),
    '玫紫': ('morado rosado','rose purple','roxo rosado','violet rosé','Rosaviolett','viola rosato','roze paars'),
    '枪色': ('gris metal','gunmetal','cinza-metal','gris métal','Gunmetal','canna di fucile','gunmetal'),
    '杏色': ('albaricoque','apricot','damasco','abricot','Aprikose','albicocca','abrikoos'),
    '咖色': ('café','coffee','café','café','Kaffeebraun','caffè','koffiebruin'),
    '棕色': ('marrón','brown','castanho','marron','Braun','marrone','bruin'),
    '灰色': ('gris','grey','cinza','gris','Grau','grigio','grijs'),
    '黑色': ('negro','black','preto','noir','Schwarz','nero','zwart'),
    '白色': ('blanco','white','branco','blanc','Weiß','bianco','wit'),
    '蓝色': ('azul','blue','azul','bleu','Blau','blu','blauw'),
    '绿色': ('verde','green','verde','vert','Grün','verde','groen'),
    '红色': ('rojo','red','vermelho','rouge','Rot','rosso','rood'),
    '金色': ('dorado','gold','dourado','doré','Gold','oro','goud'),
    '银色': ('plateado','silver','prateado','argenté','Silber','argento','zilver'),
    '紫色': ('morado','purple','roxo','violet','Lila','viola','paars'),
    '粉色': ('rosa','pink','rosa','rose','Rosa','rosa','roze'),
    '棕': ('marrón','brown','castanho','marron','Braun','marrone','bruin'),
    '白': ('blanco','white','branco','blanc','Weiß','bianco','wit'),
    '黑': ('negro','black','preto','noir','Schwarz','nero','zwart'),
    '蓝': ('azul','blue','azul','bleu','Blau','blu','blauw'),
    '绿': ('verde','green','verde','vert','Grün','verde','groen'),
    '红': ('rojo','red','vermelho','rouge','Rot','rosso','rood'),
    '咖': ('café','coffee','café','café','Kaffeebraun','caffè','koffiebruin'),
    # ── prendas y formatos ──────────────────────────────────────────────────────────────────
    '半身裙': ('falda','skirt','saia','jupe','Rock','gonna','rok'),
    '外套': ('chaqueta','jacket','casaco','veste','Jacke','giacca','jas'),
    '短袖': ('manga corta','short sleeve','manga curta','manche courte','Kurzarm','manica corta','korte mouw'),
    '长袖': ('manga larga','long sleeve','manga comprida','manche longue','Langarm','manica lunga','lange mouw'),
    '束脚裤': ('pantalón de puño','cuffed trousers','calça com punho','pantalon resserré','Hose mit Bündchen','pantalone con polsino','broek met boord'),
    '直筒裤': ('pantalón recto','straight trousers','calça reta','pantalon droit','gerade Hose','pantalone dritto','rechte broek'),
    '棉靴': ('bota de algodón','cotton boot','bota de algodão','botte en coton','Baumwollstiefel','stivale di cotone','katoenen laars'),
    '披肩': ('chal','shawl','xale','châle','Schal','scialle','omslagdoek'),
    '网袜': ('medias de rejilla','fishnet stockings','meias arrastão','bas résille','Netzstrümpfe','calze a rete','netkousen'),
    # ── matices ─────────────────────────────────────────────────────────────────────────────
    '不含': ('sin','without','sem','sans','ohne','senza','zonder'),
    '含': ('con','with','com','avec','mit','con','met'),
    '渐变': ('degradado','gradient','degradê','dégradé','Verlauf','sfumato','kleurverloop'),
    '发泡': ('espuma','foam','espuma','mousse','Schaum','schiuma','schuim'),
    '加绒': ('con forro polar','fleece-lined','com forro polar','doublé polaire','mit Fleecefutter','felpato','met fleecevoering'),
    '常规款': ('modelo estándar','standard model','modelo padrão','modèle standard','Standardmodell','modello standard','standaardmodel'),
    '优质款': ('modelo premium','premium model','modelo premium','modèle premium','Premiummodell','modello premium','premiummodel'),
    '纯色': ('liso','solid colour','liso','uni','einfarbig','tinta unita','effen'),
    '光板': ('liso','plain','liso','uni','glatt','liscio','glad'),
    '全棉': ('algodón puro','pure cotton','algodão puro','coton pur','reine Baumwolle','puro cotone','puur katoen'),
    '高跟': ('tacón alto','high heel','salto alto','talon haut','High Heel','tacco alto','hoge hak'),
    '均码': ('talla única','one size','tamanho único','taille unique','Einheitsgröße','taglia unica','één maat'),
    '大码': ('talla grande','large size','tamanho grande','grande taille','große Größe','taglia grande','grote maat'),
    '小码': ('talla pequeña','small size','tamanho pequeno','petite taille','kleine Größe','taglia piccola','kleine maat'),
    '特大码': ('talla extra grande','extra large size','tamanho extra grande','très grande taille','sehr große Größe','taglia extra large','extra grote maat'),
    '厚': ('grueso','thick','grosso','épais','dick','spesso','dik'),
    '花朵': ('flores','floral','flores','fleurs','Blumen','fiori','bloemen'),
    '蝴蝶': ('mariposa','butterfly','borboleta','papillon','Schmetterling','farfalla','vlinder'),
    '爱心': ('corazón','heart','coração','cœur','Herz','cuore','hart'),
    '线条': ('líneas','lines','linhas','lignes','Linien','linee','lijnen'),
    '图案': ('estampado','print','estampa','imprimé','Muster','stampa','print'),
    '鱼纹': ('efecto pez','fish pattern','padrão peixe','motif poisson','Fischmuster','motivo pesce','vispatroon'),
    '贴皮': ('símil piel','faux leather','couro sintético','simili cuir','Kunstleder','similpelle','kunstleer'),
    '花': ('flor','flower','flor','fleur','Blume','fiore','bloem'),
    '号色': ('color n.º','colour no.','cor n.º','couleur n°','Farbe Nr.','colore n.','kleur nr.'),
    '款': ('modelo','model','modelo','modèle','Modell','modello','model'),
    '正面': ('frontal','front','frente','avant','Vorderseite','fronte','voorkant'),
    '巴西': ('Brasil','Brazil','Brasil','Brésil','Brasilien','Brasile','Brazilië'),
    # ── coletillas del vendedor ─────────────────────────────────────────────────────────────
    '现货': ('en stock','in stock','em stock','en stock','auf Lager','disponibile','op voorraad'),
    '当天发货': ('envío el mismo día','same-day dispatch','envio no mesmo dia','expédition le jour même','Versand am selben Tag','spedizione in giornata','zelfde dag verzonden'),
    '需定制': ('bajo pedido','made to order','sob encomenda','sur commande','auf Bestellung','su ordinazione','op bestelling'),
    '广州货源': ('origen Cantón','Guangzhou stock','origem Cantão','stock Canton','Ware aus Guangzhou','merce da Canton','voorraad Guangzhou'),
    '袋装': ('en bolsa','bagged','em saco','en sachet','im Beutel','in busta','in zak'),
    '建议': ('recomendado','recommended','recomendado','recommandé','empfohlen','consigliato','aanbevolen'),
    '适合平时': ('equivale a la','fits usual','equivale ao','équivaut au','entspricht','equivale alla','komt overeen met'),
    '适合身高': ('altura recomendada','recommended height','altura recomendada','taille recommandée','empfohlene Körpergröße','altezza consigliata','aanbevolen lengte'),
    '适合': ('para','for','para','pour','für','per','voor'),
    '斤': ('jin','jin','jin','jin','Jin','jin','jin'),
    '五件套豪华大礼包': ('pack de 5 piezas','5-piece gift set','conjunto de 5 peças','coffret 5 pièces','5-teiliges Set','set da 5 pezzi','set van 5 stuks'),
    '暴力熊': ('oso Gloomy','Gloomy Bear','urso Gloomy','ours Gloomy','Gloomy Bear','orso Gloomy','Gloomy Bear'),
    '支持分销代发': ('admite dropshipping','dropshipping available','aceita dropshipping','dropshipping accepté','Dropshipping möglich','dropshipping disponibile','dropshipping mogelijk'),
    '关注店铺 优先发货': ('sigue la tienda para envío prioritario','follow the shop for priority dispatch','siga a loja para envio prioritário','suivez la boutique pour un envoi prioritaire','Shop folgen für bevorzugten Versand','segui il negozio per spedizione prioritaria','volg de winkel voor voorrang'),
    '此链接为定制链接': ('enlace de personalización','customisation link','link de personalização','lien de personnalisation','Link für Sonderanfertigung','link per personalizzazione','link voor maatwerk'),
    '代发请拍另外一个链接': ('para dropshipping, usa el otro enlace','for dropshipping use the other link','para dropshipping use o outro link','pour le dropshipping, utilisez l’autre lien','für Dropshipping den anderen Link nutzen','per dropshipping usa l’altro link','gebruik voor dropshipping de andere link'),
    '详情页链接发货更快优惠更高': ('enlace de la ficha: envío más rápido y mejor precio','product page link: faster dispatch and better price','link da ficha: envio mais rápido e melhor preço','lien de la fiche : envoi plus rapide et meilleur prix','Link der Produktseite: schnellerer Versand, besserer Preis','link della scheda: spedizione più rapida e prezzo migliore','link van de productpagina: sneller en goedkoper'),
    '素娑': ('Susuo','Susuo','Susuo','Susuo','Susuo','Susuo','Susuo'),
    '素语': ('Suyu','Suyu','Suyu','Suyu','Suyu','Suyu','Suyu'),
    '尘安': ('Chenan','Chenan','Chenan','Chenan','Chenan','Chenan','Chenan'),
    '万凯邦': ('Wankaibang','Wankaibang','Wankaibang','Wankaibang','Wankaibang','Wankaibang','Wankaibang'),
    '三伊': ('Sanyi','Sanyi','Sanyi','Sanyi','Sanyi','Sanyi','Sanyi'),
    '休闲单层': ('monocapa casual','casual single layer','camada única casual','monocouche décontracté','einlagig casual','monostrato casual','enkellaags casual'),
    '版': ('versión','version','versão','version','Version','versione','versie'),
    # ── añadidos tras la primera pasada ─────────────────────────────────────────────────────
    '摩卡慕斯': ('mousse de moca','mocha mousse','mousse de moca','mousse moka','Mokka-Mousse','mousse al moka','mokka-mousse'),
    '蓝白格': ('cuadros azul y blanco','blue and white check','xadrez azul e branco','carreaux bleu et blanc','blau-weiß kariert','quadri blu e bianco','blauw-wit geruit'),
    '祖母绿': ('esmeralda','emerald','esmeralda','émeraude','Smaragdgrün','smeraldo','smaragdgroen'),
    '橄榄绿': ('verde oliva','olive green','verde-oliva','vert olive','Olivgrün','verde oliva','olijfgroen'),
    '海妖绿': ('verde sirena','siren green','verde sereia','vert sirène','Sirenengrün','verde sirena','sirenegroen'),
    '酒红色': ('rojo vino','wine red','vermelho-vinho','rouge bordeaux','Weinrot','rosso vino','wijnrood'),
    '锡器灰': ('gris peltre','pewter grey','cinza estanho','gris étain','Zinngrau','grigio peltro','tingrijs'),
    '巧克力': ('chocolate','chocolate','chocolate','chocolat','Schokolade','cioccolato','chocolade'),
    '松茶': ('té de pino','pine tea','chá de pinho','thé de pin','Kieferntee','tè di pino','dennenthee'),
    '米白色': ('blanco crudo','off-white','branco-cru','blanc cassé','Cremeweiß','bianco crema','gebroken wit'),
    '卡其色': ('caqui','khaki','caqui','kaki','Khaki','kaki','kaki'),
    '卡其': ('caqui','khaki','caqui','kaki','Khaki','kaki','kaki'),
    '深棕': ('marrón oscuro','dark brown','castanho-escuro','marron foncé','Dunkelbraun','marrone scuro','donkerbruin'),
    '藏青': ('azul marino','navy blue','azul-marinho','bleu marine','Marineblau','blu marino','marineblauw'),
    '磨砂': ('mate','matte','fosco','mat','matt','opaco','mat'),
    '压胶连体': ('enterizo termosellado','heat-sealed one-piece','peça única termocolada','combinaison thermocollée','verschweißter Einteiler','intero termosaldato','gelast eendelig'),
    '烫金连体': ('enterizo estampado en dorado','gold-foil one-piece','peça única com dourado','combinaison dorée','Einteiler mit Goldprägung','intero con stampa oro','eendelig met goudopdruk'),
    '春秋': ('entretiempo','mid-season','meia-estação','mi-saison','Übergangszeit','mezza stagione','tussenseizoen'),
    '小象': ('elefantito','little elephant','elefantinho','petit éléphant','Elefantchen','elefantino','olifantje'),
    '小熊': ('osito','little bear','ursinho','petit ours','Bärchen','orsetto','beertje'),
    '星星': ('estrellas','stars','estrelas','étoiles','Sterne','stelle','sterren'),
    '直筒': ('recto','straight','reto','droit','gerade','dritto','recht'),
    '束脚': ('puño elástico','cuffed','com punho','resserré','mit Bündchen','con polsino','met boord'),
    '速发': ('envío rápido','fast dispatch','envio rápido','expédition rapide','schneller Versand','spedizione rapida','snelle verzending'),
    '新款': ('modelo nuevo','new model','modelo novo','nouveau modèle','neues Modell','modello nuovo','nieuw model'),
    '以下': ('o menos','or less','ou menos','ou moins','oder weniger','o meno','of minder'),
    '黄': ('amarillo','yellow','amarelo','jaune','Gelb','giallo','geel'),
    '粉': ('rosa','pink','rosa','rose','Rosa','rosa','roze'),
    '灰': ('gris','grey','cinza','gris','Grau','grigio','grijs'),
    '深': ('oscuro','dark','escuro','foncé','dunkel','scuro','donker'),
    '女': ('mujer','women','mulher','femme','Damen','donna','dames'),
    '格': ('cuadros','check','xadrez','carreaux','kariert','quadri','geruit'),
    # ── ampliación 3-oct-2026: lo que más caía a pinyin en el catálogo ya crecido ────────────
    '带可拆胸垫': ('con copas extraíbles','with removable pads','com bojo removível','avec coussinets amovibles','mit herausnehmbaren Pads','con coppe estraibili','met uitneembare pads'),
    '弹力高品质': ('elástico de alta calidad','high-quality stretch','elástico de alta qualidade','extensible haute qualité','hochwertig elastisch','elastico di alta qualità','hoogwaardig elastisch'),
    '高质量弹力': ('elástico de alta calidad','high-quality stretch','elástico de alta qualidade','extensible haute qualité','hochwertig elastisch','elastico di alta qualità','hoogwaardig elastisch'),
    '老年两件套': ('conjunto de 2 piezas para mayores','2-piece set for seniors','conjunto de 2 peças sénior','ensemble 2 pièces senior','2-teiliges Set für Senioren','set 2 pezzi per anziani','2-delige set voor senioren'),
    '条独立罐装': ('unidades en lata individual','units in individual tin','unidades em lata individual','unités en boîte individuelle','Stück in Einzeldose','pezzi in lattina singola','stuks in aparte blik'),
    '毛绒燕尾熊': ('oso de peluche','plush bear','urso de pelúcia','ours en peluche','Plüschbär','orso di peluche','pluchen beer'),
    '偏小一码': ('talla pequeña: pide una más','runs small: size up','veste pequeno: suba um número','taille petit : prenez au-dessus','fällt klein aus: eine Nummer größer','veste piccolo: prendi una taglia in più','valt klein uit: neem een maat groter'),
    '实力厂家': ('fabricante acreditado','verified manufacturer','fabricante acreditado','fabricant vérifié','geprüfter Hersteller','produttore verificato','gecontroleerde fabrikant'),
    '标准运动鞋码': ('talla estándar de zapatilla','standard sneaker size','tamanho padrão de ténis','pointure standard de basket','Standard-Sneakergröße','taglia standard sneaker','standaard sneakermaat'),
    '有安全裤': ('con short interior','with safety shorts','com short interior','avec short intégré','mit Innenhose','con pantaloncino interno','met binnenbroekje'),
    '三件套': ('conjunto de 3 piezas','3-piece set','conjunto de 3 peças','ensemble 3 pièces','3-teiliges Set','set da 3 pezzi','3-delige set'),
    '两件套': ('conjunto de 2 piezas','2-piece set','conjunto de 2 peças','ensemble 2 pièces','2-teiliges Set','set da 2 pezzi','2-delige set'),
    '四件套': ('juego de 4 piezas','4-piece set','jogo de 4 peças','parure 4 pièces','4-teiliges Set','set da 4 pezzi','4-delige set'),
    '气泡袋': ('bolsa de burbujas','bubble bag','saco de bolhas','pochette à bulles','Luftpolstertasche','busta a bolle','bubbeltjeszak'),
    '纯棉': ('algodón puro','pure cotton','algodão puro','coton pur','reine Baumwolle','puro cotone','puur katoen'),
    '皮革': ('piel','leather','couro','cuir','Leder','pelle','leer'),
    '牛皮': ('piel vacuna','cowhide','couro bovino','cuir de vachette','Rindsleder','pelle bovina','runderleer'),
    '推荐': ('recomendado','recommended','recomendado','recommandé','empfohlen','consigliato','aanbevolen'),
    '短裤': ('pantalón corto','shorts','calção','short','Shorts','pantaloncini','short'),
    '跟高': ('altura de tacón','heel height','altura do salto','hauteur de talon','Absatzhöhe','altezza tacco','hakhoogte'),
    '鞋底': ('suela','sole','sola','semelle','Sohle','suola','zool'),
    '高质量': ('alta calidad','high quality','alta qualidade','haute qualité','hohe Qualität','alta qualità','hoge kwaliteit'),
    '单件': ('pieza suelta','single item','peça avulsa','pièce seule','Einzelstück','pezzo singolo','los stuk'),
    '重量': ('peso','weight','peso','poids','Gewicht','peso','gewicht'),
    '豹纹': ('leopardo','leopard print','leopardo','léopard','Leopardenmuster','leopardo','luipaardprint'),
    '左右': ('aprox.','approx.','aprox.','env.','ca.','circa','ca.'),
    '升级': ('mejorado','upgraded','melhorado','amélioré','verbessert','migliorato','verbeterd'),
    '条围': ('contorno','girth','contorno','tour','Umfang','circonferenza','omtrek'),
    '速干': ('secado rápido','quick-dry','secagem rápida','séchage rapide','schnelltrocknend','asciugatura rapida','sneldrogend'),
    '珍珠': ('perla','pearl','pérola','perle','Perle','perla','parel'),
    '加厚': ('grueso','thickened','reforçado','épaissi','verdickt','ispessito','verdikt'),
    '大红': ('rojo intenso','bright red','vermelho vivo','rouge vif','Knallrot','rosso acceso','felrood'),
    '酒红': ('rojo vino','wine red','vermelho-vinho','rouge bordeaux','Weinrot','rosso vino','wijnrood'),
    '浅蓝': ('azul claro','light blue','azul-claro','bleu clair','Hellblau','azzurro','lichtblauw'),
    '浅灰': ('gris claro','light grey','cinza-claro','gris clair','Hellgrau','grigio chiaro','lichtgrijs'),
    '浅粉': ('rosa claro','light pink','rosa-claro','rose clair','Hellrosa','rosa chiaro','lichtroze'),
    '浅咖': ('café claro','light coffee','café claro','café clair','Hellbraun','caffè chiaro','lichtbruin'),
    '咖啡': ('café','coffee','café','café','Kaffeebraun','caffè','koffiebruin'),
    '米色': ('beige','beige','bege','beige','Beige','beige','beige'),
    '米红': ('rojo beige','beige red','vermelho bege','rouge beige','Beigerot','rosso beige','beigerood'),
    '克莱因蓝': ('azul Klein','Klein blue','azul Klein','bleu Klein','Klein-Blau','blu Klein','Kleinblauw'),
    '织标': ('etiqueta tejida','woven label','etiqueta tecida','étiquette tissée','Webetikett','etichetta tessuta','geweven label'),
    '立领': ('cuello alzado','stand collar','gola alta','col montant','Stehkragen','collo alla coreana','opstaande kraag'),
    '提臀': ('efecto push-up','butt-lift','efeito push-up','effet push-up','Push-up-Effekt','effetto push-up','push-upeffect'),
    '桔': ('naranja','orange','laranja','orange','Orange','arancione','oranje'),
    '棉': ('algodón','cotton','algodão','coton','Baumwolle','cotone','katoen'),
    '纹': ('textura','texture','textura','texture','Textur','texture','textuur'),
    '浅': ('claro','light','claro','clair','hell','chiaro','licht'),
    '米': ('beige','beige','bege','beige','Beige','beige','beige'),
    '双': ('par','pair','par','paire','Paar','paio','paar'),
    '底': ('fondo','base','fundo','fond','Grund','fondo','ondergrond'),
    '大': ('grande','large','grande','grand','groß','grande','groot'),
    # ── segunda ampliación 3-oct: lo que seguía cayendo a pinyin ────────────────────────────
    '面料成分': ('composición','composition','composição','composition','Zusammensetzung','composizione','samenstelling'),
    '承接外贸': ('admite exportación','export orders accepted','aceita exportação','export accepté','Export möglich','export accettato','export mogelijk'),
    '标准尺码': ('talla estándar','standard size','tamanho padrão','taille standard','Standardgröße','taglia standard','standaardmaat'),
    '化妆包': ('neceser','cosmetic bag','nécessaire','trousse','Kosmetiktasche','beauty case','make-uptasje'),
    '双面穿': ('reversible','reversible','reversível','réversible','wendbar','reversibile','omkeerbaar'),
    '高帮': ('caña alta','high top','cano alto','montante','High-Top','alto','hoog'),
    '二件套': ('conjunto de 2 piezas','2-piece set','conjunto de 2 peças','ensemble 2 pièces','2-teiliges Set','set da 2 pezzi','2-delige set'),
    '内长': ('longitud interior','inner length','comprimento interior','longueur intérieure','Innenlänge','lunghezza interna','binnenlengte'),
    '涤纶': ('poliéster','polyester','poliéster','polyester','Polyester','poliestere','polyester'),
    '氨纶': ('elastano','spandex','elastano','élasthanne','Elasthan','elastan','elastaan'),
    '色差': ('diferencia de color','colour variance','variação de cor','écart de couleur','Farbabweichung','variazione di colore','kleurafwijking'),
    '方头': ('punta cuadrada','square toe','bico quadrado','bout carré','eckige Spitze','punta quadrata','vierkante neus'),
    '尖头': ('punta fina','pointed toe','bico fino','bout pointu','spitze Form','punta affusolata','spitse neus'),
    '圆头': ('punta redonda','round toe','bico redondo','bout rond','runde Spitze','punta tonda','ronde neus'),
    '凉鞋': ('sandalia','sandal','sandália','sandale','Sandale','sandalo','sandaal'),
    '拖鞋': ('chancla','slipper','chinelo','claquette','Pantolette','ciabatta','slipper'),
    '单靴': ('bota sin forro','unlined boot','bota sem forro','botte non doublée','ungefütterter Stiefel','stivale non foderato','ongevoerde laars'),
    '吊带': ('tirantes','strappy','alças','à bretelles','Träger','spalline','spaghettibandjes'),
    '衬衫': ('camisa','shirt','camisa','chemise','Hemd','camicia','overhemd'),
    '西服': ('traje','suit','fato','costume','Anzug','abito','pak'),
    '裤子': ('pantalón','trousers','calça','pantalon','Hose','pantalone','broek'),
    '增高': ('con alza','height-increasing','com alça interna','rehaussant','erhöhend','rialzato','verhogend'),
    '盒装': ('en caja','boxed','em caixa','en boîte','in Schachtel','in scatola','in doos'),
    '带标': ('con etiqueta','with tag','com etiqueta','avec étiquette','mit Etikett','con etichetta','met label'),
    '唐帽': ('gorro Tang','Tang cap','boné Tang','casquette Tang','Tang-Mütze','berretto Tang','Tang-pet'),
    '帽身': ('cuerpo del gorro','cap body','corpo do boné','corps de la casquette','Mützenkörper','corpo del berretto','petlichaam'),
    '牛头': ('cabeza de toro','bull head','cabeça de touro','tête de taureau','Stierkopf','testa di toro','stierenkop'),
    '墨绿': ('verde oscuro','dark green','verde-escuro','vert foncé','Dunkelgrün','verde scuro','donkergroen'),
    '玫红': ('rosa intenso','rose red','rosa intenso','rose vif','Knallrosa','rosa acceso','felroze'),
    '藏蓝': ('azul marino','navy blue','azul-marinho','bleu marine','Marineblau','blu marino','marineblauw'),
    '弹力': ('elástico','stretch','elástico','extensible','elastisch','elastico','elastisch'),
    '通杯': ('copa continua','full cup','taça inteira','bonnet entier','durchgehender Cup','coppa intera','doorlopende cup'),
    '军绿': ('verde militar','army green','verde militar','vert militaire','Armeegrün','verde militare','legergroen'),
    '咖色': ('café','coffee','café','café','Kaffeebraun','caffè','koffiebruin'),
    '紫': ('morado','purple','roxo','violet','Lila','viola','paars'),
    '印': ('estampado','print','estampa','imprimé','Druck','stampa','print'),
    '组': ('juego','set','conjunto','lot','Set','set','set'),
    '衣': ('prenda','garment','peça','vêtement','Kleidungsstück','capo','kledingstuk'),
    '配': ('con','with','com','avec','mit','con','met'),
    '珠': ('cuentas','beads','contas','perles','Perlen','perline','kralen'),
    '军': ('militar','military','militar','militaire','Militär','militare','militair'),
    '到': ('a','to','a','à','bis','a','tot'),
    # ── tercera ampliación 3-oct: la cola que todavía se repetía ────────────────────────────
    '石踩屎感凉': ('sandalia de suela blanda','soft-sole sandal','sandália de sola macia','sandale semelle souple','Sandale mit weicher Sohle','sandalo con suola morbida','sandaal met zachte zool'),
    '四季单鞋': ('zapato de entretiempo','all-season shoe','sapato de meia-estação','chaussure mi-saison','Übergangsschuh','scarpa mezza stagione','tussenseizoensschoen'),
    '电泳胶片': ('película electroforética','electrophoretic film','película eletroforética','film électrophorétique','elektrophoretische Folie','pellicola elettroforetica','elektroforetische film'),
    '交叉串': ('tiras cruzadas','cross straps','tiras cruzadas','brides croisées','gekreuzte Riemen','fasce incrociate','gekruiste bandjes'),
    '镂空': ('calado','cut-out','vazado','ajouré','ausgeschnitten','traforato','opengewerkt'),
    '网纱': ('tul','mesh','tule','tulle','Tüll','tulle','tule'),
    '网面': ('malla','mesh upper','malha','maille','Mesh','rete','mesh'),
    '阿甘': ('estilo retro','retro style','estilo retro','style rétro','Retro-Stil','stile retrò','retrostijl'),
    '夏季': ('verano','summer','verão','été','Sommer','estate','zomer'),
    '身高': ('altura','height','altura','taille','Körpergröße','altezza','lengte'),
    '裙子': ('falda','skirt','saia','jupe','Rock','gonna','rok'),
    '玫瑰': ('rosa','rose','rosa','rose','Rose','rosa','roos'),
    '薄荷': ('menta','mint','menta','menthe','Mint','menta','mint'),
    '水泥': ('gris cemento','cement grey','cinza cimento','gris ciment','Zementgrau','grigio cemento','cementgrijs'),
    '编带': ('trenzado','braided','trançado','tressé','geflochten','intrecciato','gevlochten'),
    '橘': ('naranja','orange','laranja','orange','Orange','arancione','oranje'),
    '杏': ('albaricoque','apricot','damasco','abricot','Aprikose','albicocca','abrikoos'),
    '墨': ('negro tinta','ink black','preto tinta','noir encre','Tintenschwarz','nero inchiostro','inktzwart'),
    '玫': ('rosa','rose','rosa','rose','Rosa','rosa','roze'),
    '雨': ('lluvia','rain','chuva','pluie','Regen','pioggia','regen'),
    '皮': ('piel','leather','couro','cuir','Leder','pelle','leer'),
    '纯': ('puro','pure','puro','pur','rein','puro','puur'),
    '沙': ('arena','sand','areia','sable','Sand','sabbia','zand'),
    '云': ('nube','cloud','nuvem','nuage','Wolke','nuvola','wolk'),
    '蜜': ('miel','honey','mel','miel','Honig','miele','honing'),
    '宝': ('bebé','baby','bebé','bébé','Baby','bebè','baby'),
    '标': ('etiqueta','label','etiqueta','étiquette','Etikett','etichetta','label'),
    '天': ('día','day','dia','jour','Tag','giorno','dag'),
    '四': ('cuatro','four','quatro','quatre','vier','quattro','vier'),
    '二': ('dos','two','dois','deux','zwei','due','twee'),
    # ── cuarta ampliación 3-oct: colores y tejidos, que son el grueso de un valor de variante ─
    '珠光': ('nacarado','pearlescent','perolado','nacré','perlmutt','perlato','parelmoer'),
    '波尔多': ('burdeos','bordeaux','bordô','bordeaux','Bordeaux','bordeaux','bordeaux'),
    '玛瑙': ('ágata','agate','ágata','agate','Achat','agata','agaat'),
    '海蓝': ('azul mar','sea blue','azul-mar','bleu mer','Meerblau','blu mare','zeeblauw'),
    '天蓝': ('azul cielo','sky blue','azul-céu','bleu ciel','Himmelblau','azzurro cielo','hemelsblauw'),
    '枣棕': ('marrón dátil','date brown','castanho tâmara','brun datte','Dattelbraun','marrone dattero','dadelbruin'),
    '砖岩': ('ladrillo','brick','tijolo','brique','Ziegel','mattone','baksteen'),
    '柿色': ('caqui anaranjado','persimmon','caqui','kaki orangé','Persimone','cachi','kaki'),
    '丝绒': ('terciopelo','velvet','veludo','velours','Samt','velluto','fluweel'),
    '刺绣': ('bordado','embroidered','bordado','brodé','bestickt','ricamato','geborduurd'),
    '迷彩': ('camuflaje','camouflage','camuflagem','camouflage','Camouflage','mimetico','camouflage'),
    '内衬': ('forro','lining','forro','doublure','Futter','fodera','voering'),
    '抽绳': ('cordón','drawstring','cordão','cordon','Kordelzug','coulisse','trekkoord'),
    '优质': ('de calidad','premium','de qualidade','de qualité','hochwertig','di qualità','kwaliteits-'),
    '五分裤': ('pantalón pirata','cropped trousers','calça pirata','pantacourt','Caprihose','pantalone pinocchietto','capribroek'),
    '七分裤': ('pantalón tres cuartos','three-quarter trousers','calça 3/4','pantalon 3/4','7/8-Hose','pantalone 3/4','driekwartbroek'),
    '单裤': ('pantalón sin forro','unlined trousers','calça sem forro','pantalon non doublé','ungefütterte Hose','pantalone non foderato','ongevoerde broek'),
    '睡裙': ('camisón','nightdress','camisa de dormir','chemise de nuit','Nachthemd','camicia da notte','nachthemd'),
    '睡衣': ('pijama','pyjamas','pijama','pyjama','Schlafanzug','pigiama','pyjama'),
    '蚂蚁': ('hormiga','ant','formiga','fourmi','Ameise','formica','mier'),
    '咖啡色': ('café','coffee','café','café','Kaffeebraun','caffè','koffiebruin'),
    '香槟': ('champán','champagne','champanhe','champagne','Champagner','champagne','champagne'),
    '焦糖': ('caramelo','caramel','caramelo','caramel','Karamell','caramello','karamel'),
    '雾霾蓝': ('azul neblina','haze blue','azul névoa','bleu brume','Nebelblau','blu nebbia','mistblauw'),
    '姜黄': ('amarillo mostaza','turmeric yellow','amarelo açafrão','jaune curcuma','Kurkumagelb','giallo curcuma','kurkumageel'),
    '雾': ('neblina','haze','névoa','brume','Nebel','nebbia','mist'),
    '银': ('plateado','silver','prateado','argenté','Silber','argento','zilver'),
    '橙': ('naranja','orange','laranja','orange','Orange','arancione','oranje'),
    '青': ('verde azulado','teal','verde-azulado','bleu-vert','Blaugrün','verde acqua','blauwgroen'),
    '卡其': ('caqui','khaki','caqui','kaki','Khaki','kaki','kaki'),
    '件起订': ('unidades mínimo por pedido','units minimum order','unidades mínimo por pedido','unités minimum par commande','Stück Mindestbestellung','pezzi ordine minimo','stuks minimale bestelling'),
    '水洗唛': ('etiqueta de lavado','care label','etiqueta de lavagem','étiquette d\'entretien','Pflegeetikett','etichetta di lavaggio','wasetiket'),
    '产品': ('producto','product','produto','produit','Produkt','prodotto','product'),
    '小碎花': ('flores pequeñas','ditsy floral','flores miúdas','petites fleurs','Millefleurs','fiorellini','bloemetjes'),
    '颜色': ('Color','Colour','Cor','Couleur','Farbe','Colore','Kleur'),
    '色': ('color','colour','cor','couleur','Farbe','colore','kleur'),
}

ORDEN = sorted(T, key=len, reverse=True)

NUM_COLOR = {0:'color n.º {n}',1:'colour no. {n}',2:'cor n.º {n}',3:'couleur n° {n}',4:'Farbe Nr. {n}',5:'colore n. {n}',6:'kleur nr. {n}'}
NUM_MODELO = {0:'modelo {n}',1:'model {n}',2:'modelo {n}',3:'modèle {n}',4:'Modell {n}',5:'modello {n}',6:'model {n}'}

# El JIN es media unidad de kilo (500 g exactos) y es como el proveedor da la talla por peso:
# «L【110-130斤】». Dejarlo como «jin» es fiel y a la vez inútil para quien compra en Europa, así
# que se CONVIERTE. La división es exacta y el medio kilo se escribe con el separador decimal de
# cada idioma.
DECIMAL = {0:',', 1:'.', 2:',', 3:',', 4:',', 5:',', 6:','}
MENOS_DE = {0:'menos de {k} kg',1:'under {k} kg',2:'menos de {k} kg',3:'moins de {k} kg',
            4:'unter {k} kg',5:'meno di {k} kg',6:'minder dan {k} kg'}

def _kg(jin, i):
    k = int(jin) / 2
    txt = f'{k:.1f}'.rstrip('0').rstrip('.') if k != int(k) else str(int(k))
    return txt.replace('.', DECIMAL[i])

def aKilos(texto, i):
    t = re.sub(r'(\d+)\s*斤\s*[-–]{1,2}\s*(\d+)\s*斤',
               lambda m: f'\x00{_kg(m.group(1), i)}-{_kg(m.group(2), i)} kg\x00', texto)
    t = re.sub(r'(\d+)\s*[-–]{1,2}\s*(\d+)\s*斤',
               lambda m: f'\x00{_kg(m.group(1), i)}-{_kg(m.group(2), i)} kg\x00', t)
    t = re.sub(r'(\d+)\s*斤以下', lambda m: '\x00' + MENOS_DE[i].format(k=_kg(m.group(1), i)) + '\x00', t)
    t = re.sub(r'(\d+)\s*斤', lambda m: f'\x00{_kg(m.group(1), i)} kg\x00', t)
    return t

INTERIOR = {0:'talla {t} (interior {c})',1:'size {t} (inner {c})',2:'tamanho {t} (interior {c})',
            3:'pointure {t} (intérieur {c})',4:'Größe {t} (innen {c})',5:'taglia {t} (interno {c})',
            6:'maat {t} (binnenwerk {c})'}

PULGADA = {0:'pulgadas',1:'inch',2:'polegadas',3:'pouces',4:'Zoll',5:'pollici',6:'inch'}

TALLA_U = {0:'talla',1:'size',2:'tamanho',3:'taille',4:'Größe',5:'taglia',6:'maat'}
NUM_U   = {0:'n.º',1:'no.',2:'n.º',3:'n°',4:'Nr.',5:'n.',6:'nr.'}

def aUnidades(texto, i):
    """Gramos, centímetros y tallas. Los símbolos de peso y longitud son iguales en los siete
    idiomas; «码» (talla) y «号» (número) sí se traducen, y van DETRÁS del valor, no delante."""
    t = re.sub(r'(\d[\d.,]*)\s*(千克|公斤)', r'\1 kg', texto)
    t = re.sub(r'(\d[\d.,]*)\s*克', r'\1 g', t)
    t = re.sub(r'(\d[\d.,-]*)\s*厘米', r'\1 cm', t)
    t = re.sub(r'(\d[\d.,-]*)\s*毫米', r'\1 mm', t)
    # «1.2米» son METROS. Sin dígito delante, 米 es el color beige (米色, 米白): de ahí que esta
    # regla exija el número y vaya después de 厘米/毫米, que también acaban en 米.
    t = re.sub(r'(\d[\d.,-]*)\s*米', r'\1 m', t)
    # 寸 en una ficha de producto es la PULGADA (maleta, pantalla), no el cun tradicional.
    t = re.sub(r'(\d[\d.,]*)\s*寸', lambda m: '\x00' + m.group(1) + ' ' + PULGADA[i] + '\x00', t)
    # La talla puede venir con letra («S码», «XXL码»), no solo con número.
    t = re.sub(r'([A-Za-z0-9]+(?:-[A-Za-z0-9]+)?)\s*码',
               lambda m: '\x00' + TALLA_U[i] + ' ' + m.group(1) + '\x00', t)
    t = re.sub(r'(\d+)\s*号', lambda m: '\x00' + NUM_U[i] + ' ' + m.group(1) + '\x00', t)
    return t

def traduce(texto, i):
    # «21码内长13.5cm»: talla y largo interior del zapato, con el número delante en chino.
    texto = re.sub(r'(\d+)\s*码内长\s*([\d.,]+\s*cm)',
                   lambda m: '\x00' + INTERIOR[i].format(t=m.group(1), c=m.group(2)) + '\x00', texto)
    texto = aKilos(texto, i)
    texto = aUnidades(texto, i)
    # «10号色» y «1821款» llevan el número delante en chino y detrás en los ocho idiomas: se
    # resuelven ANTES de trocear, o el token suelto deja el número donde no va.
    fuera = re.sub(r'(\d+)号色', lambda m: '\x00' + NUM_COLOR[i].format(n=m.group(1)) + '\x00', texto)
    fuera = re.sub(r'(\d+)款', lambda m: '\x00' + NUM_MODELO[i].format(n=m.group(1)) + '\x00', fuera)
    for tok in ORDEN:
        fuera = fuera.replace(tok, '\x00' + T[tok][i] + '\x00')
    fuera = fuera.replace('\x00', ' ')
    fuera = fuera.replace('（', ' (').replace('）', ') ').replace('【', ' (').replace('】', ') ')
    fuera = re.sub(r'\s+', ' ', fuera).strip()
    fuera = re.sub(r'\s+([)\],.!:;/])', r'\1', fuera)
    fuera = re.sub(r'([(\[])\s+', r'\1', fuera)
    fuera = fuera.replace('( ', '(').replace(' )', ')')
    # Lo que quede en chino es casi siempre un prefijo de marca o serie («荣P04», «陆K656»,
    # «三伊»): se romaniza con pinyin en vez de dejarlo en caracteres. Va al FINAL para que no
    # se coma los términos del diccionario, que son los que llevan el significado.
    fuera = re.sub(r'[\u4e00-\u9fff]+',
                   lambda m: ''.join(lazy_pinyin(m.group(0))).capitalize() + ' ', fuera)
    fuera = re.sub(r'\s+', ' ', fuera)
    fuera = re.sub(r'\s+([)\],.!:;/])', r'\1', fuera)
    return fuera.strip(' -+/')

CHINO = re.compile(r'[一-鿿]')

# El bloque de abajo solo corre al ejecutar el fichero a mano, con un `valores.txt` al lado.
# Como MÓDULO lo importa `limpia_mezcla_idiomas.py`, que le pasa los valores leídos de la base.
if __name__ == '__main__':
    valores = [l.rstrip('\n') for l in open('valores.txt', encoding='utf-8') if l.strip()]
    restos, salida = [], []
    for v in valores:
        es = traduce(v, 0)
        if CHINO.search(es):
            restos.append((v, es))
        salida.append((v, [traduce(v, i) for i in range(7)]))

    print(f"valores={len(valores)}  con chino sin resolver={len(restos)}")
    for v, es in restos[:40]:
        print(f"  RESTO  {v}  ->  {es}")
    print("\n--- muestra ---")
    for v, t in salida[:25]:
        print(f"  {v:<34} -> {t[0]}")
    import json
    json.dump(salida, open('traducciones.json','w',encoding='utf-8'), ensure_ascii=False)
