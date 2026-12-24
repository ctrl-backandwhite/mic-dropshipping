--liquibase formatted sql

--changeset nexadrop:v197-calzado-de-piel-fuera-de-la-linea-de-ropa
--comment La linea de ropa de YunExpress deja de admitir el calzado de piel autentica y las piezas.
--
-- QUE SE ROMPE SIN ESTO. El 13-dic-2026 el almacen de YunExpress intercepto la guia YT2634500715261813
-- por «restriccion de canal»: unas botas de piel (640391) por la linea de ropa. Sus condiciones solo
-- admiten calzado de tela o de piel sintetica (织物面料/人造革鞋类), y la v186 dejaba entrar el capitulo 64
-- entero. Quedan dentro 6401 y 6402 (caucho o plastico), 6404 (tela) y 640520 (otros, parte superior
-- textil). Fuera, y por tanto por la linea de mercancia general: 6403 (piel), 640510, 640590 y 6406.
SET lock_timeout = '10s';

UPDATE carrier_channel_rule
   SET capitulos_admitidos = '61,62,6401,6402,6404,640520,65',
       notes = '云途全球服装专线挂号: linea de ropa. Solo calzado de tela o de piel sintetica: la piel autentica '
               || 'la intercepto el almacen (13-dic-2026).',
       updated_at = now(),
       updated_by = 'v197'
 WHERE carrier = 'YUNEXPRESS' AND channel_code = 'FZZXR';
