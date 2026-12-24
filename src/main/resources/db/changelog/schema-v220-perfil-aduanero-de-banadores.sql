--liquibase formatted sql

--changeset nexadrop:v220-perfil-aduanero-de-banadores
--comment Perfil aduanero de los banadores: sin el, 101 fichas quedaron sin caja y sin material declarado.
-- Solo las hojas de ropa de bano. La familia dep-acu-* tambien tiene gafas, aletas y flotadores, y una partida de banador
-- en ellas seria peor que rechazar la carga y decir que falta.
INSERT INTO category_customs_profile
 (id, category_slug, hs_code, material, usage_text, battery_type, pack_length_mm, pack_width_mm, pack_height_mm)
VALUES
 (gen_random_uuid(),'dep-acu-01','611241','Knitted polyester and elastane','Womens swimwear','NONE',200,150,30),
 (gen_random_uuid(),'dep-acu-02','611241','Knitted polyester and elastane','Womens swimwear','NONE',200,150,30),
 (gen_random_uuid(),'dep-acu-03','611241','Knitted polyester and elastane','Childrens swimwear','NONE',200,150,30),
 (gen_random_uuid(),'dep-acu-04','611241','Knitted polyester and elastane','Womens swimwear set','NONE',200,150,30),
 (gen_random_uuid(),'dep-acu-07','620892','Polyester woven fabric','Womens beach cover-up','NONE',200,150,30),
 (gen_random_uuid(),'dep-acu-08','611231','Knitted polyester and elastane','Mens swimwear','NONE',200,150,30),
 (gen_random_uuid(),'dep-acu-20','611231','Knitted polyester and elastane','Mens swimwear','NONE',200,150,30),
 (gen_random_uuid(),'dep-acu-23','611241','Knitted polyester and elastane','Family matching swimwear','NONE',200,150,30)
ON CONFLICT (category_slug) DO NOTHING;
--rollback DELETE FROM category_customs_profile WHERE category_slug IN ('dep-acu-01','dep-acu-02','dep-acu-03','dep-acu-04','dep-acu-07','dep-acu-08','dep-acu-20','dep-acu-23');
