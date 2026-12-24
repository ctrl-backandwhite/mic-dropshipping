-- Control: productos que se podrían cobrar y no enviar. Todas las cifras tienen que ser 0, en PRE y en PRO.
--   infra/vps/psql.sh pre backend/scripts/revisa_aduana.sql
select count(*) filter (where coalesce(hs_code, '') !~ '^[0-9]{6,10}$')                sin_partida,
       count(*) filter (where coalesce(weight_grams, 0) <= 0)                          sin_peso,
       count(*) filter (where exists (select 1 from product_variant v
                                       where v.product_id = p.id and coalesce(v.weight_grams, 0) <= 0)) variante_sin_peso,
       count(*) filter (where coalesce(trim(country_of_origin), '') = '')              sin_origen,
       count(*) filter (where coalesce(length_mm, 0) <= 0 or coalesce(width_mm, 0) <= 0
                           or coalesce(height_mm, 0) <= 0)                             sin_caja,
       count(*) filter (where coalesce(trim(customs_material), '') = ''
                           or coalesce(trim(customs_usage), '') = '')                  sin_material_o_uso
  from product p;
