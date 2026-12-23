#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""python3 -m unittest discover -s backend/scripts -p 'test_*.py'"""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import pesos_realistas as pr  # noqa: E402


def producto(**k):
    p = {'id': 'x', 'ext': '1', 'peso': 900, 'caja': (330, 210, 130), 'hs': '640411', 'verificado': False,
         'categoria': 'Zapatillas de deporte para hombre', 'padre': 'Calzado', 'titulo': '男童运动鞋', 'infantil': True,
         'forma': 'zapato', 'bruto': None, 'declarados': {'a': 500}}
    p.update(k)
    return p


class Pesos(unittest.TestCase):
    def test_el_zapato_de_nino_que_pidio_el_titular_baja_de_900_a_500(self):
        p = producto()
        cambios, _ = pr.decide({'1': p}, {'1': [('v', 'a', 900)]}, {})
        self.assertEqual(cambios[0][1][0][1:3], (900, 500))

    def test_nunca_sube_un_peso_aunque_se_quede_corto(self):
        p = producto(declarados={'a': 400})
        cambios, cortos = pr.decide({'1': p}, {'1': [('v', 'a', 180)]}, {})
        self.assertEqual(cambios, [])
        self.assertEqual(len(cortos), 1)

    def test_repetirlo_no_cambia_nada_mas(self):
        self.assertEqual(pr.decide({'1': producto()}, {'1': [('v', 'a', 500)]}, {})[0], [])

    def test_las_botas_pesadas_en_el_almacen_quedan_en_lo_medido(self):
        p = producto(ext='991640094778', infantil=False, forma='bota', declarados={'a': 500})
        self.assertEqual(pr.realista(p, 500, [])[0], 613)

    def test_un_peso_redondo_de_calzado_de_adulto_se_aumenta(self):
        p = producto(infantil=False)
        self.assertEqual(pr.realista(p, 500, [])[0], 600)
        self.assertEqual(pr.realista(p, 735, [])[0], 735)

    def test_un_relleno_no_se_cree_y_sin_semejantes_no_se_toca(self):
        p = producto(hs='420222', infantil=False, categoria='Bolso', declarados={'a': 1300})
        self.assertIsNone(pr.realista(p, 1300, [])[0])
        self.assertEqual(pr.realista(p, 1300, [280, 300, 320, 330, 350])[0], 330)
        self.assertIsNone(pr.realista(producto(infantil=False), 1, [])[0])

    def test_si_el_proveedor_declara_de_mas_no_se_baja_a_la_mediana(self):
        p, refs = producto(hs='610432', infantil=False, categoria='Vestido'), [200, 220, 260, 280, 300, 340, 410, 420]
        self.assertIsNone(pr.realista(p, 815, refs)[0])          # preciso: puede ser pesado de verdad
        self.assertEqual(pr.realista(p, 800, refs)[0], 410)      # redondo: se compara con los pesados

    def test_manda_el_mayor_de_los_dos_que_declara_el_proveedor(self):
        self.assertEqual(pr.realista(producto(bruto=550), 400, [])[0], 550)

    def test_cada_talla_baja_por_su_cuenta_y_el_producto_lleva_la_mas_ligera(self):
        p = producto(infantil=False, declarados={'a': 610, 'b': 742, 'c': 980})
        cambios, _ = pr.decide({'1': p}, {'1': [('va', 'a', 900), ('vb', 'b', 900), ('vc', 'c', 900)]}, {})
        self.assertEqual([(b[0], b[2]) for b in cambios[0][1]], [('va', 610), ('vb', 742)])
        self.assertIn("('x'::uuid,610)", pr.escribe_sql(cambios, [], [], 's'))

    def test_un_desplome_sin_semejantes_no_se_cree(self):
        p = producto(hs='481810', infantil=False, categoria='Papel', declarados={'a': 5})
        self.assertEqual(pr.decide({'1': p}, {'1': [('v', 'a', 400)]}, {})[0], [])

    def test_infantil_lo_dice_el_titulo_y_las_tallas_lo_pueden_desmentir(self):
        self.assertTrue(pr.es_infantil('女童凉鞋', ['26码 内长17cm', '37']))
        self.assertTrue(pr.es_infantil('Chanclas infantiles', []))
        self.assertFalse(pr.es_infantil('亲子拖鞋 儿童', ['24', '44']))
        self.assertFalse(pr.es_infantil('儿童拖鞋', ['24', '44']))
        self.assertFalse(pr.es_infantil('厚底凉鞋女', ['30', '40']))

    def test_gramos_entiende_las_unidades(self):
        self.assertEqual([pr.gramos(x) for x in ('0.5kg', '500', '620克', '0.45', '1kg', '1', '无')],
                         [500, 500, 620, 450, 1000, None, None])

    def test_una_joya_no_baja_del_peso_de_su_embalaje(self):
        p = producto(hs='711719', infantil=False, categoria='Anillo', declarados={'a': 6})
        self.assertEqual(pr.realista(p, 6, [3, 5, 6, 8, 9])[0], pr.MINIMO)

    def test_categoria_infantil(self):
        self.assertEqual(pr.categoria_infantil(producto()), 'Zapatillas deportivas para niños')
        self.assertEqual(pr.categoria_infantil(producto(titulo='女童皮鞋')), 'Zapatos de cuero para niños')
        self.assertEqual(pr.categoria_infantil(producto(titulo='儿童板鞋休闲单鞋')), 'Zapatillas deportivas para niños')
        self.assertEqual(pr.categoria_infantil(producto(titulo='儿童外穿拖鞋', forma='sandalia')), 'Pantuflas para niños')
        self.assertEqual(pr.categoria_infantil(producto(titulo='女童凉鞋', forma='sandalia')), 'Sandalias para niños')
        self.assertIsNone(pr.categoria_infantil(producto(padre='Ropa infantil')))
        self.assertIsNone(pr.categoria_infantil(producto(infantil=False)))

    def test_un_dato_del_proveedor_no_puede_colarse_como_identificador(self):
        fila = "V\t'); drop table product;--\t1\ta\t900"
        with self.assertRaises(ValueError):
            pr.monta(fila, {})
        self.assertEqual(pr.celda('=HYPERLINK("x")'), '\'=HYPERLINK("x")')
        self.assertEqual(pr.celda('bota;=1+1'), 'bota =1+1')

    def test_solo_se_cambia_la_caja_de_adulto_en_calzado_infantil(self):
        self.assertEqual(pr.caja_corregida(producto()), (280, 180, 100))
        self.assertIsNone(pr.caja_corregida(producto(caja=(230, 150, 65))))
        self.assertIsNone(pr.caja_corregida(producto(infantil=False)))


if __name__ == '__main__':
    unittest.main()
