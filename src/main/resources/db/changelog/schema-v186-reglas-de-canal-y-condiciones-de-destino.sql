--liquibase formatted sql

--changeset nexadrop:v186-regla-de-canal
--comment Que mercancia admite cada linea, como DATO por transportista y canal.
--
--QUE SE ROMPE SIN ESTO. La unica restriccion de mercancia que el sistema conocia era un enum con un
--caso: la linea de ropa de YunExpress (`FZZXR`). Al entrar 4PX se sembraron siete canales y ninguno
--heredo restriccion alguna, pero su 报价表 dice otra cosa:
--
--  · `S1427`, `S5234` y `S5537` son 服装专线, LINEAS DE ROPA: «只接收普通服装类产品，包括普通衣服、
--    帽子、围巾、袜子、床上四件套等» — ropa, sombreros, bufandas, calcetines y juegos de cama. Nada mas.
--  · Los siete son 普货: «本渠道只接收普货，不接收任何带电包裹» — ningun bulto con bateria.
--
--El sistema los ofrecia para cualquier mercancia. El transportista rechaza el bulto al recibirlo, con
--el pedido ya cobrado.
--
--YunExpress tiene la misma estructura y tampoco se aplicaba entera: sus lineas van por parejas
--普货 / 带电 (`THPHR` / `THZXR`). Las 普货 no admiten bateria; la de ropa, tampoco.
--
--POR QUE UNA TABLA PROPIA Y NO COLUMNAS EN `carrier_channel_limit`. Esa tabla resuelve por fila exacta
--o por la fila `*` del canal, ENTERA: para colgar la restriccion de un canal que no tiene fila `*`
--habria que crearle una, y una fila `*` con divisor 0 significa «este canal no aplica volumetrico».
--Sembrar la restriccion habria cambiado en silencio el reparto en bultos de YunExpress.
--
--`capitulos_admitidos` son PREFIJOS de la partida arancelaria separados por comas; vacio = mercancia
--general. Prefijos y no capitulos a secas porque los juegos de cama son la partida 6302 y el resto del
--capitulo 63 (mantas, cortinas, sacos) no entra.
CREATE TABLE IF NOT EXISTS carrier_channel_rule (
    id                   UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    carrier              VARCHAR(32)  NOT NULL,
    channel_code         VARCHAR(32)  NOT NULL,
    capitulos_admitidos  VARCHAR(200),
    admite_bateria       BOOLEAN      NOT NULL DEFAULT TRUE,
    notes                VARCHAR(600),
    active               BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    created_by           VARCHAR(64),
    updated_by           VARCHAR(64),
    CONSTRAINT carrier_channel_rule_unico UNIQUE (carrier, channel_code)
);

INSERT INTO carrier_channel_rule (carrier, channel_code, capitulos_admitidos, admite_bateria, notes, created_by) VALUES
  ('YUNEXPRESS', 'FZZXR',   '61,62,64,65', false, '云途全球服装专线挂号: linea de ropa. Calzado incluido por decision del titular (16-oct-2026).', 'v186'),
  ('YUNEXPRESS', 'THPHR',   NULL, false, '云途全球专线挂号（特惠普货）: mercancia general SIN bateria. Su pareja con bateria es THZXR.', 'v186'),
  ('YUNEXPRESS', 'THZXR',   NULL, true,  '云途全球专线挂号（特惠带电）: admite bateria.', 'v186'),
  ('YUNEXPRESS', 'ZBZXRPH', NULL, false, '云途中包专线挂号（特惠普货）: mercancia general SIN bateria.', 'v186'),
  ('YUNEXPRESS', 'DHZXRPH', NULL, false, '云途大货18000专线挂号（特惠普货）: mercancia general SIN bateria.', 'v186'),
  ('FOURPX', 'S1427', '61,62,65,6302', false, '菜鸟服装专线: 只接收普通服装类产品（衣服、帽子、围巾、袜子、床上四件套）。No calzado, no almohadas ni edredones, no ropa con LED o calefaccion.', 'v186'),
  ('FOURPX', 'S5234', '61,62,65,6302', false, '菜鸟服装快线: mismas condiciones que S1427.', 'v186'),
  ('FOURPX', 'S5537', '61,62,65,6302', false, '菜鸟标准商派服装专线: mismas condiciones que S1427.', 'v186'),
  ('FOURPX', 'QC',    NULL, false, '菜鸟标准挂号-普货: 本渠道只接收普货，不接收任何带电包裹。', 'v186'),
  ('FOURPX', 'O5',    NULL, false, '菜鸟经济挂号-普货: 本渠道只接收普货，不接收任何带电包裹。', 'v186'),
  ('FOURPX', 'S5058', NULL, false, '菜鸟轻小件-普货: 本渠道只接收普货，不接受任何带电包裹。', 'v186'),
  ('FOURPX', 'S5554', NULL, false, '菜鸟美国加州专线-普货: 本渠道只接收普货，不接收任何带电包裹。', 'v186')
ON CONFLICT (carrier, channel_code) DO NOTHING;

--rollback DROP TABLE IF EXISTS carrier_channel_rule;

--changeset nexadrop:v186-condiciones-de-destino
--comment El valor declarado que cada transportista acepta en cada pais, que es suyo y no del pais.
--
--QUE SE ROMPE SIN ESTO. El unico tope de valor vivia en `country_customs_rule` (`carrier_max_*`), que
--es por PAIS: es el de la linea de YunExpress, escrito donde parece una ley del destino. El 报价表 de
--4PX fija el suyo pais a pais, casi siempre MAS BAJO, y no se aplicaba en ningun sitio.
--
--Medido el 11-nov-2026: Serbia —el primer destino encendido para 4PX— admite paquetes de hasta 50 EUR
--(«塞尔维亚：不接受超过50欧的包裹») y el checkout cotizo y habria cobrado uno de 116 USD.
--
--La clave lleva el canal porque el contrato es por hoja; `*` = todos los canales de ese transportista
--en ese pais, que es como lo escribe 4PX (las mismas clausulas de pais se repiten en cada hoja).
--
--`tope_estricto` distingue «no mas de X» (se admite X) de «menos de X» (X ya no). No es un matiz: en
--Noruega el tope es «3000 NOK o mas, no», y un pedido de 3000 exactos se rechaza.
--
--`max_unidades_iguales` se GUARDA pero todavia no se aplica: hoy el enrutador no conoce las cantidades
--por linea. Queda escrito para que el dato no se pierda y para que nadie crea que se cumple.
--
--Los topes de YunExpress siguen donde estaban, en la regla del pais. Moverlos es otra entrega.
CREATE TABLE IF NOT EXISTS carrier_destination_terms (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    carrier               VARCHAR(32)   NOT NULL,
    channel_code          VARCHAR(32)   NOT NULL DEFAULT '*',
    country_code          VARCHAR(2)    NOT NULL,
    valor_minimo          NUMERIC(12,2),
    valor_maximo          NUMERIC(12,2),
    divisa_valor          VARCHAR(3),
    tope_estricto         BOOLEAN       NOT NULL DEFAULT FALSE,
    max_unidades_iguales  INT           NOT NULL DEFAULT 0,
    notes                 VARCHAR(600),
    active                BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ   NOT NULL DEFAULT NOW(),
    created_by            VARCHAR(64),
    updated_by            VARCHAR(64),
    CONSTRAINT carrier_destination_terms_unico UNIQUE (carrier, channel_code, country_code)
);

-- Los 27 de la UE: «只接受申报价值≤150欧元或≤150美金的货物».
INSERT INTO carrier_destination_terms (carrier, country_code, valor_maximo, divisa_valor, notes, created_by)
SELECT 'FOURPX', p, 150.00, 'EUR', 'UE: 只接受申报价值≤150欧元的货物; IOSS obligatorio al dar de alta el envio.', 'v186'
  FROM unnest(ARRAY['AT','BE','BG','HR','CY','CZ','DK','EE','FI','FR','DE','GR','HU','IE','IT','LV','LT','LU',
                    'MT','NL','PL','PT','RO','SK','SI','ES','SE']) AS p
ON CONFLICT (carrier, channel_code, country_code) DO NOTHING;

INSERT INTO carrier_destination_terms
  (carrier, country_code, valor_minimo, valor_maximo, divisa_valor, tope_estricto, max_unidades_iguales, notes, created_by)
VALUES
  ('FOURPX','IS', NULL, 150.00,'EUR', false, 0, '冰岛：只接受申报价值≤150欧元的货物; impuestos a cargo del destinatario.', 'v186'),
  ('FOURPX','BA', NULL, 150.00,'EUR', false, 0, '波黑：不接受超过150欧的包裹.', 'v186'),
  ('FOURPX','AL', NULL,  22.00,'EUR', false, 0, '阿尔巴尼亚：不接受超过22欧的包裹.', 'v186'),
  ('FOURPX','MK', NULL,  22.00,'EUR', false, 0, '马其顿：不接受超过22欧的包裹; el destinatario paga 18 %.', 'v186'),
  ('FOURPX','RS', NULL,  50.00,'EUR', false, 0, '塞尔维亚：不接受超过50欧的包裹; el destinatario paga el 20 % de IVA.', 'v186'),
  ('FOURPX','GB', NULL, 135.00,'GBP', false, 0, '英国：不接受申报价值大于135英镑的货物; el IVA lo declara el vendedor.', 'v186'),
  ('FOURPX','NO', NULL,3000.00,'NOK', true,  0, '挪威：不接受申报价值等于或超过3000NOK; VOEC obligatorio.', 'v186'),
  ('FOURPX','US', 1.00, 248.00,'USD', false, 0, '美国：申报价值需大于1美金，小于等于248美金; precobran el 27,5 % del valor.', 'v186'),
  ('FOURPX','CA', NULL, 136.00,'CAD', false, 0, '加拿大：不接受申报价值＞136加币; DDP por defecto, 18 % entre 20 y 136 CAD.', 'v186'),
  ('FOURPX','MX', NULL,  50.00,'USD', false, 0, '墨西哥：不接受申报价值＞50美金; RFC/CURP obligatorio; precobran el 33,5 %.', 'v186'),
  ('FOURPX','BR', NULL,3000.00,'USD', true,  5, '巴西：3000美金以下; DDU; se aconsejan no mas de 5 unidades iguales.', 'v186'),
  ('FOURPX','PE', NULL, 100.00,'USD', false, 5, '秘鲁：暂不接受申报价值大于100USD; DDU; DNI/RUC obligatorio.', 'v186'),
  ('FOURPX','EC', NULL, 100.00,'USD', false, 3, '厄瓜多尔：不接受申报价值>100美元; no mas de 3 categorias y 3 uds. de cada una.', 'v186'),
  ('FOURPX','AR', NULL, 400.00,'USD', false, 0, '阿根廷：只接受商品价值≤400美金; DDP, precobran el 23 %.', 'v186'),
  ('FOURPX','CO', NULL, 200.00,'USD', false, 5, '哥伦比亚：暂不接受申报价值大于200USD; no mas de 5 unidades por paquete.', 'v186'),
  ('FOURPX','PR', NULL, 100.00,'USD', false, 5, '波多黎各：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','BO', NULL, 100.00,'USD', false, 5, '玻利维亚：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','SV', NULL, 100.00,'USD', false, 5, '萨尔瓦多：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','DO', NULL, 100.00,'USD', false, 5, '多米尼加：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','TT', NULL, 100.00,'USD', false, 5, '特立尼达和多巴哥：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','UY', NULL, 100.00,'USD', false, 3, '乌拉圭：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','CR', NULL, 100.00,'USD', false, 3, '哥斯达黎加：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','HN', NULL, 100.00,'USD', false, 3, '洪都拉斯：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','NI', NULL, 100.00,'USD', false, 3, '尼加拉瓜：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','GT', NULL, 100.00,'USD', false, 3, '危地马拉：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','PY', NULL, 100.00,'USD', false, 3, '巴拉圭：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','PA', NULL, 100.00,'USD', false, 3, '巴拿马：暂不接受申报价值大于100USD; DDU.', 'v186'),
  ('FOURPX','RU', NULL, 130.00,'USD', false, 0, '俄罗斯：单件包裹申报价值≤130USD.', 'v186'),
  ('FOURPX','KZ', NULL, 200.00,'EUR', false, 0, '哈萨克斯坦：暂不接受申报价值超过200欧元; ID del destinatario obligatorio.', 'v186'),
  ('FOURPX','IL', NULL,  75.00,'USD', false, 0, '以色列：暂不接受申报价值超过75USD的货物.', 'v186'),
  ('FOURPX','SA', NULL, 265.00,'USD', false, 0, '沙特：只接收申报价值265USD以内的包裹; DDP, 15 % de IVA.', 'v186'),
  ('FOURPX','AE', NULL, 273.00,'USD', false, 0, '阿联酋：只接收申报价值273USD以内的包裹; DDP, 5 % de IVA.', 'v186'),
  ('FOURPX','SG', NULL, 400.00,'SGD', false, 0, '新加坡：不接受超过400新币的包裹.', 'v186'),
  ('FOURPX','MY', NULL, 500.00,'MYR', false, 0, '马来西亚：不接受超过500马来西亚林吉特的包裹.', 'v186'),
  ('FOURPX','TH', NULL,40000.00,'THB', false, 0, '泰国：不接受申报价值超过40,000泰铢; cobran el 18 % del valor.', 'v186'),
  ('FOURPX','KR', NULL, 130.00,'USD', true,  0, '韩国：仅接受申报货值130美金以下; codigo personal de aduana obligatorio.', 'v186'),
  ('FOURPX','AU', NULL,1000.00,'AUD', false, 0, '澳大利亚：不接受申报价值超过1000澳元的包裹.', 'v186'),
  ('FOURPX','NZ', NULL,1000.00,'NZD', true,  0, '新西兰：不接受申报价值≥1000新西兰元的货物.', 'v186'),
  ('FOURPX','MA', 5.00, 125.00,'USD', false, 3, '摩洛哥：申报限制5-125美元 (su hoja da tambien 5-200: se toma el mas estricto); 56 % de arancel.', 'v186'),
  ('FOURPX','ZA', 5.00,   NULL,'USD', false, 0, '南非：申报价格>5USD/票; IVA del 45 % del valor declarado.', 'v186'),
  ('FOURPX','JP', NULL,   NULL, NULL, false, 5, '日本：同SKU不超过5件; por encima de 16.000 JPY precobran el 20 %.', 'v186')
ON CONFLICT (carrier, channel_code, country_code) DO NOTHING;

--rollback DROP TABLE IF EXISTS carrier_destination_terms;
