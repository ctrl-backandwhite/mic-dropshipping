#!/usr/bin/env python3
"""python3 -m unittest discover -s backend/scripts -p 'test_*.py'"""
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import completa_aduana as ca  # noqa: E402

ID = '11111111-1111-1111-1111-111111111111'


def juego(*opciones, **k):
    p = {'id': ID, 'ext': '1', 'cat': ca.JUEGOS, 'partida': '', 'peso': 200, 'material': '', 'uso': '', 'caja': (0, 0, 0),
         'titulo': '商务礼品套装'}
    p.update(k)
    return p, [{'id': f'{i:032x}', 'sku': str(i), 'peso': 200, 'talla': '', 'opcion': o} for i, o in enumerate(opciones)]


class Piezas(unittest.TestCase):
    def test_cuenta_las_repetidas_y_no_confunde_piezas_parecidas(self):
        c = ca.piezas('11件套：皮带+钱包+手表+手链3串+领带+领带夹+袖扣+笔+精美礼盒')
        self.assertEqual(c, {'cinturón': 1, 'cartera': 1, 'reloj': 1, 'pulsera': 3, 'corbata': 1, 'pasador': 1,
                             'gemelos': 1, 'bolígrafo': 1})
        self.assertEqual(ca.piezas('手链*3+袖扣')['pulsera'], 3)
        self.assertNotIn('cinturón', ca.piezas('手表+皮带扣'))
        self.assertNotIn('bolígrafo', ca.piezas('笔记本+水笔笔芯'))

    def test_si_la_variante_no_detalla_manda_el_titulo(self):
        self.assertEqual(set(ca.contenido('套装', '满钻手表项链手环')), {'reloj', 'collar', 'pulsera'})


class Juegos(unittest.TestCase):
    def test_la_suma_de_piezas_cuadra_con_los_juegos_de_peso_fiable(self):
        ocho = ca.piezas('皮带+领带+领带夹+钱包+手表+袖扣+香水+笔')
        self.assertAlmostEqual(ca.suma(ocho), 700, delta=50)

    def test_se_cree_al_proveedor_solo_si_es_creible(self):
        c = ca.piezas('皮带+钱包+手表')
        self.assertEqual(ca.peso_del_juego(c, 480), (480, 'declarado'))
        for relleno in (30, 6000, None):
            self.assertEqual(ca.peso_del_juego(c, relleno), (500, 'suma de las piezas'))

    def test_el_reloj_da_la_partida_y_la_bateria(self):
        r = ca.completa_juego(*juego('手表+钱包', '钱包+手表'), None)
        self.assertEqual((r['partida'], r['bateria'], r['pausar']), ('910211', 'BUILT_IN', False))

    def test_unas_gafas_en_la_mitad_de_las_variantes_no_mandan_sobre_la_cartera(self):
        r = ca.completa_juego(*juego('皮夹+墨镜', '皮夹+钥匙扣'), None)
        self.assertEqual((r['partida'], r['bateria']), ('420232', 'NONE'))

    def test_el_perfume_y_el_mechero_se_pausan(self):
        self.assertTrue(ca.completa_juego(*juego('香水+手表'), None)['pausar'])
        self.assertTrue(ca.completa_juego(*juego('打火机+手表'), None)['pausar'])

    def test_el_perfume_y_la_bateria_cuentan_aunque_los_nombre_un_solo_texto(self):
        self.assertTrue(ca.completa_juego(*juego('皮夹+钥匙扣', '香水', titulo='商务钱包礼盒'), None)['pausar'])
        self.assertTrue(ca.completa_juego(*juego('皮夹+钥匙扣', titulo='香水钱包礼盒'), None)['pausar'])
        r = ca.completa_juego(*juego('皮夹+钥匙扣', '皮夹+笔', '手表+皮夹'), None)
        self.assertEqual((r['partida'], r['bateria']), ('420232', 'BUILT_IN'))

    def test_una_fila_mal_formada_detiene_el_guion(self):
        with self.assertRaises(SystemExit):
            ca.monta('V\x1f' + ID + '\x1f' + ID + '\x1fsku')

    def test_un_juego_sin_pieza_conocida_no_se_adivina(self):
        with self.assertRaises(ValueError):
            ca.completa_juego(*juego('盒子'), None)


class Huecos(unittest.TestCase):
    def producto(self, **k):
        p = {'id': ID, 'ext': '1', 'cat': 'x', 'partida': '611241', 'peso': 100, 'material': 'M', 'uso': 'U',
             'caja': (1, 1, 1)}
        p.update(k)
        return p

    def test_la_variante_toma_la_mediana_de_su_talla_y_si_no_la_mas_pesada(self):
        v = [{'id': 'a', 'peso': 500, 'talla': 'L'}, {'id': 'b', 'peso': 520, 'talla': 'L'},
             {'id': 'c', 'peso': 700, 'talla': 'XL'}, {'id': 'd', 'peso': 0, 'talla': 'L'}, {'id': 'e', 'peso': 0, 'talla': 'S'}]
        self.assertEqual(ca.completa_huecos(self.producto(), v)['variantes'], {'d': 510, 'e': 700})

    def test_lo_que_ya_esta_no_se_propone_cambiar(self):
        self.assertEqual(ca.completa_huecos(self.producto(), [{'id': 'a', 'peso': 100, 'talla': ''}]),
                         {'variantes': {}, 'falta': []})

    def test_sin_partida_se_dice_y_no_se_inventa(self):
        self.assertEqual(ca.completa_huecos(self.producto(partida=''), [])['falta'], ['partida'])

    def test_el_sql_solo_admite_identificadores(self):
        p, _ = juego('手表+钱包', id="x'; drop table product; --")
        with self.assertRaises(ValueError):
            ca.escribe_sql([(p, {'variantes': {}, 'falta': []})], 's')


if __name__ == '__main__':
    unittest.main()
