--liquibase formatted sql

--changeset nexadrop:v185-limites-de-canal-4px
--comment Los canales de 4PX no tenian limites, asi que caian al divisor global que no es el de nadie.
--
--QUE SE ROMPE SIN ESTO. `carrier_channel_limit` tenia 57 filas, TODAS de YunExpress. Un canal sin fila
--cae al `volumetricDivisorGlobal` (6000), y 6000 no es el divisor de ninguno de los siete canales de
--4PX que tenemos contratados. El peso facturable sale mal, y con el el reparto en bultos — y cada
--bulto extra de la UE son 3 EUR de arancel MAS su propio 挂号费.
--
--DE DONDE SALEN LOS NUMEROS. Del 报价表 del 9-nov-2026 (菜鸟-4PX折扣报价表), hoja por hoja, de la
--columna de observaciones de cada canal. No son estimaciones: es el documento contractual.
--
--  S1427, S5234, S5537  ->  /6000
--  S5058, S5554, O5, QC ->  /8000
--
--QC ES EL UNICO CON DOS DIVISORES: /8000 en general y **/6000 en Sudafrica y en Africa**, que su hoja
--declara aparte («南非» y «非洲»). Por eso lleva filas por pais ademas de la general.
--
--UNA SALVEDAD HONESTA SOBRE S1427. Su hoja no dice «/6000» a secas, dice «取实重…泡比>1.2倍计泡,
--材积/6000»: cobra el peso REAL salvo que el volumetrico lo supere en mas de 1,2 veces, y entonces
--cobra el volumetrico. Nuestro modelo solo sabe `max(real, volumetrico)`, asi que en la franja donde
--el volumetrico supera al real pero no llega a 1,2 veces calculamos de MAS (como mucho un 20 %).
--Se elige ese lado a proposito: calcular de menos seria cobrarle al cliente menos de lo que nos
--factura el transportista, y eso se paga del margen. Queda escrito para que no parezca un descuadre.
--
--El tope de peso sale del ultimo tramo de la tarifa de cada canal, que es hasta donde cotiza.
--`single_parcel_only` va a FALSE: estos canales llegan a 30 kg y el reparto en varios bultos es
--justamente lo que hay que poder hacer.
DELETE FROM carrier_channel_limit WHERE carrier = 'FOURPX';

INSERT INTO carrier_channel_limit (id, carrier, channel_code, country_code, max_weight_grams,
                                   volumetric_divisor, min_billable_grams, max_length_mm, max_width_mm,
                                   max_height_mm, single_parcel_only, notes, active, created_by)
VALUES
  (gen_random_uuid(), 'FOURPX', 'S1427', '*', 30000, 6000, 0, 0, 0, 0, false,
   'Divisor del 报价表 9-nov-2026. Su hoja cobra peso real salvo泡比>1.2; calculamos de mas en esa franja.', true, 'v185'),
  (gen_random_uuid(), 'FOURPX', 'S5234', '*', 30000, 6000, 0, 0, 0, 0, false,
   'Divisor /6000 del 报价表 9-nov-2026.', true, 'v185'),
  (gen_random_uuid(), 'FOURPX', 'S5537', '*',  5000, 6000, 0, 0, 0, 0, false,
   'Divisor /6000 del 报价表 9-nov-2026.', true, 'v185'),
  (gen_random_uuid(), 'FOURPX', 'S5058', '*',  2000, 8000, 0, 0, 0, 0, false,
   'Divisor /8000 del 报价表 9-nov-2026. Canal de ligeros: no pasa de 2 kg.', true, 'v185'),
  (gen_random_uuid(), 'FOURPX', 'S5554', '*',  5000, 8000, 0, 0, 0, 0, false,
   'Divisor /8000 del 报价表 9-nov-2026.', true, 'v185'),
  (gen_random_uuid(), 'FOURPX', 'O5',    '*', 30000, 8000, 0, 0, 0, 0, false,
   'Divisor /8000 del 报价表 9-nov-2026.', true, 'v185'),
  (gen_random_uuid(), 'FOURPX', 'QC',    '*', 30000, 8000, 0, 0, 0, 0, false,
   'Divisor /8000 del 报价表 9-nov-2026. Sudafrica y Africa van a /6000, en sus propias filas.', true, 'v185');

-- QC en Sudafrica y Africa: /6000. Solo se crean filas para los paises que de verdad tienen tarifa,
-- asi la lista no inventa cobertura que no existe.
INSERT INTO carrier_channel_limit (id, carrier, channel_code, country_code, max_weight_grams,
                                   volumetric_divisor, min_billable_grams, max_length_mm, max_width_mm,
                                   max_height_mm, single_parcel_only, notes, active, created_by)
SELECT gen_random_uuid(), 'FOURPX', 'QC', r.country_code, 30000, 6000, 0, 0, 0, 0, false,
       'Divisor /6000: su hoja declara Sudafrica y Africa aparte del /8000 general.', true, 'v185'
  FROM (SELECT DISTINCT country_code FROM carrier_rate
         WHERE carrier = 'FOURPX' AND channel_code = 'QC'
           AND country_code IN ('ZA','AO','DZ','GH','KE','MA','MG','MU','NG','RE','RW','TZ','UG','ZM')) r;

--rollback DELETE FROM carrier_channel_limit WHERE carrier = 'FOURPX';
