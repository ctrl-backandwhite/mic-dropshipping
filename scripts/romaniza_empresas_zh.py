# -*- coding: utf-8 -*-
"""Romaniza nombres de empresa chinos con la convención que ya usa el catálogo:
   «Shishi Chengyacheng Garment Factory», «Rui'an Qimeizi E-Commerce Co., Ltd.»

   Topónimo con su grafía convencional + nombre propio en pinyin junto + forma jurídica en inglés.
   Nada de transliterar sílaba a sílaba el nombre entero, que es como salieron los peores del
   catálogo («Wen Ling Ze Guo Hui Tian Dian Zi Shang Wu Shang Hang»).
"""
import re, sys
from pypinyin import lazy_pinyin

# Formas jurídicas y giros. Se buscan de más largo a más corto (ver romaniza): escritos en otro orden,
# «日用品有限公司» no se alcanzaba nunca porque «用品有限公司» casaba antes.
GIROS = [
    ('服饰有限公司','Apparel Co., Ltd.'), ('服装有限公司','Garment Co., Ltd.'),
    ('鞋业有限公司','Footwear Co., Ltd.'), ('电子商务有限公司','E-Commerce Co., Ltd.'),
    ('贸易有限公司','Trading Co., Ltd.'), ('针织有限公司','Knitwear Co., Ltd.'),
    ('内衣有限公司','Underwear Co., Ltd.'), ('制衣有限公司','Garment Co., Ltd.'),
    ('科技有限公司','Technology Co., Ltd.'), ('实业有限公司','Industrial Co., Ltd.'),
    ('用品有限公司','Products Co., Ltd.'), ('日用品有限公司','Household Products Co., Ltd.'),
    ('工艺品有限公司','Crafts Co., Ltd.'), ('箱包有限公司','Luggage Co., Ltd.'),
    ('皮具有限公司','Leather Goods Co., Ltd.'), ('纺织有限公司','Textile Co., Ltd.'),
    ('商贸有限公司','Commerce Co., Ltd.'), ('网络科技有限公司','Network Technology Co., Ltd.'),
    ('供应链有限公司','Supply Chain Co., Ltd.'), ('有限责任公司','Co., Ltd.'), ('有限公司','Co., Ltd.'),
    ('服饰商行','Garment Trading'), ('服装商行','Garment Trading'), ('鞋业商行','Footwear Trading'),
    ('商行','Trading'), ('经营部','Business Dept.'), ('服饰经营部','Garment Business Dept.'),
    ('服装厂','Garment Factory'), ('制衣厂','Garment Factory'), ('服饰厂','Garment Factory'),
    ('鞋厂','Footwear Factory'), ('针织厂','Knitwear Factory'), ('内衣厂','Underwear Factory'),
    ('织造厂','Weaving Factory'), ('加工厂','Processing Factory'), ('工厂店','Factory Store'),
    ('专营店','Specialty Store'), ('服饰店','Garment Store'), ('服装店','Garment Store'),
    ('鞋业','Footwear'), ('服饰','Apparel'), ('服装','Garment'), ('内衣','Underwear'),
    ('针织','Knitwear'), ('纺织','Textile'), ('箱包','Luggage'), ('皮具','Leather Goods'),
    ('百货','General Goods'), ('商店','Store'), ('店','Store'), ('厂','Factory'), ('公司','Co.'),
]
# Giros que quedan PEGADOS al nombre una vez quitada la forma jurídica («…饰品» + «有限公司»).
# Se despegan en un segundo paso, o acaban dentro del pinyin del nombre propio.
CATEGORIAS = [
    ('运动用品','Sporting Goods'), ('日用品','Household Goods'), ('化妆品','Cosmetics'),
    ('服饰配件','Apparel Accessories'), ('电子商务','E-Commerce'), ('网络科技','Network Technology'),
    ('工艺品','Crafts'), ('饰品','Accessories'), ('配件','Accessories'), ('用品','Products'),
    ('商贸','Commerce'), ('贸易','Trading'), ('实业','Industrial'), ('科技','Technology'),
    ('百货','General Goods'), ('鞋业','Footwear'), ('服饰','Apparel'), ('服装','Garment'),
    ('内衣','Underwear'), ('针织','Knitwear'), ('纺织','Textile'), ('箱包','Luggage'),
    ('皮具','Leather Goods'), ('制衣','Garment'),
]
# Coletillas registrales que no aportan nada al nombre comercial.
RUIDO = ['（个体工商户）','(个体工商户)','（个人独资）','(个人独资)','（普通合伙）','(普通合伙)',
         '个体工商户','个人独资','普通合伙']
# Topónimos con grafía asentada (si no está, se romaniza con pinyin).
CIUDADES = {
    '广州':'Guangzhou','深圳':'Shenzhen','东莞':'Dongguan','佛山':'Foshan','中山':'Zhongshan',
    '汕头':'Shantou','潮州':'Chaozhou','揭阳':'Jieyang','普宁':'Puning','海丰':'Haifeng',
    '义乌':'Yiwu','杭州':'Hangzhou','宁波':'Ningbo','温州':'Wenzhou','台州':'Taizhou',
    '金华':'Jinhua','绍兴':'Shaoxing','嘉兴':'Jiaxing','湖州':'Huzhou','瑞安':"Rui'an",
    '慈溪':'Cixi','余姚':'Yuyao','苍南':'Cangnan','平阳':'Pingyang','诸暨':'Zhuji',
    '泉州':'Quanzhou','石狮':'Shishi','晋江':'Jinjiang','厦门':'Xiamen','福州':'Fuzhou',
    '莆田':'Putian','漳州':'Zhangzhou','南安':'Nanan','苏州':'Suzhou','南京':'Nanjing',
    '常熟':'Changshu','昆山':'Kunshan','无锡':'Wuxi','南通':'Nantong','连云港':'Lianyungang',
    '徐州':'Xuzhou','盐城':'Yancheng','上海':'Shanghai','北京':'Beijing','天津':'Tianjin',
    '重庆':'Chongqing','成都':'Chengdu','西安':"Xi'an",'郑州':'Zhengzhou','武汉':'Wuhan',
    '长沙':'Changsha','南昌':'Nanchang','新余':'Xinyu','合肥':'Hefei','济南':'Jinan',
    '青岛':'Qingdao','石家庄':'Shijiazhuang','沈阳':'Shenyang','哈尔滨':'Harbin','大连':'Dalian',
    '桂林':'Guilin','南宁':'Nanning','昆明':'Kunming','贵阳':'Guiyang','兰州':'Lanzhou',
    '灌云':'Guanyun','海宁':'Haining','桐乡':'Tongxiang','永康':'Yongkang','乐清':'Yueqing',
}
DIVISION = ['市辖区','自治县','自治区','开发区','新区','市','县','区','镇','村','街道','乡']
CHINO = re.compile(r'[一-鿿]')

def pinyin(txt):
    silabas = lazy_pinyin(txt)
    if not silabas:
        return ''
    return ''.join(silabas).capitalize()

def romaniza(nombre):
    s = nombre.strip()
    for r in RUIDO:
        s = s.replace(r, '')
    s = s.strip(' ()（）')

    giro = ''
    for zh, en in sorted(GIROS, key=lambda g: len(g[0]), reverse=True):
        if s.endswith(zh):
            giro = en
            s = s[:-len(zh)]
            break
    # Segundo paso: la categoría que haya quedado pegada al nombre propio.
    categoria = ''
    for zh, en in CATEGORIAS:
        if s.endswith(zh) and len(s) > len(zh):
            categoria = en
            s = s[:-len(zh)]
            break

    # Topónimo: el prefijo más largo que casa, seguido o no de su división administrativa.
    ciudad = ''
    for zh in sorted(CIUDADES, key=len, reverse=True):
        if s.startswith(zh):
            ciudad = CIUDADES[zh]
            s = s[len(zh):]
            break
    for d in DIVISION:
        while s.startswith(d):
            s = s[len(d):]
    # Distrito o municipio intermedio: se romaniza y se conserva, que distingue fábricas homónimas.
    partes = []
    if ciudad:
        partes.append(ciudad)
    resto = s
    for d in DIVISION:
        resto = resto.replace(d, '·')
    for trozo in [t for t in resto.split('·') if t]:
        partes.append(pinyin(trozo) if CHINO.search(trozo) else trozo)
    if categoria and categoria not in giro:
        partes.append(categoria)
    if giro:
        partes.append(giro)
    fuera = ' '.join(p for p in partes if p)
    fuera = re.sub(r'\(\s*', ' (', fuera)
    fuera = re.sub(r'\s*\)', ') ', fuera)
    fuera = re.sub(r'\(([a-z])', lambda m: '(' + m.group(1).upper(), fuera)
    return re.sub(r'\s+', ' ', fuera).strip()

PROVINCIAS = {
    '广东省':'Guangdong','福建省':'Fujian','浙江省':'Zhejiang','江苏省':'Jiangsu','河北省':'Hebei',
    '辽宁省':'Liaoning','江西省':'Jiangxi','山东省':'Shandong','河南省':'Henan','湖北省':'Hubei',
    '湖南省':'Hunan','安徽省':'Anhui','四川省':'Sichuan','陕西省':'Shaanxi','山西省':'Shanxi',
    '云南省':'Yunnan','贵州省':'Guizhou','甘肃省':'Gansu','青海省':'Qinghai','吉林省':'Jilin',
    '黑龙江省':'Heilongjiang','海南省':'Hainan','广西壮族自治区':'Guangxi','广西':'Guangxi',
    '内蒙古自治区':'Inner Mongolia','新疆维吾尔自治区':'Xinjiang','宁夏回族自治区':'Ningxia',
    '西藏自治区':'Tibet','上海市':'Shanghai','北京市':'Beijing','天津市':'Tianjin','重庆市':'Chongqing',
    '香港':'Hong Kong','澳门':'Macao','台湾省':'Taiwan',
}
DIV = ['市辖区','自治州','自治县','地区','市','县','区','镇','盟']
CHINO = re.compile(r'[一-鿿]')

def lugar(txt):
    s = txt.strip()
    prov = ''
    for zh in sorted(PROVINCIAS, key=len, reverse=True):
        if s.startswith(zh):
            prov = PROVINCIAS[zh]; s = s[len(zh):]; break
    ciudad = ''
    for zh in sorted(CIUDADES, key=len, reverse=True):
        if s.startswith(zh):
            ciudad = CIUDADES[zh]; s = s[len(zh):]; break
    for d in DIV:
        while s.startswith(d):
            s = s[len(d):]
    if not ciudad and s:
        ciudad = pinyin(re.sub('|'.join(DIV), '', s)); s = ''
    resto = pinyin(s) if CHINO.search(s) else s.strip()
    partes = [p for p in [ciudad, resto] if p]
    aguja = ' '.join(partes)
    if prov and aguja and aguja != prov:
        return f'{aguja}, {prov}'
    return aguja or prov


if __name__ == '__main__':
    nombres = [l.rstrip('\n') for l in open('proveedores.txt', encoding='utf-8') if l.strip()]
    malos = []
    for n in nombres:
        r = romaniza(n)
        if not r or CHINO.search(r):
            malos.append((n, r))
    print(f"proveedores={len(nombres)}  sin resolver={len(malos)}")
    for n, r in malos[:15]:
        print(f"  RESTO {n} -> {r}")
    print("\n--- muestra ---")
    for n in nombres[:20]:
        print(f"  {n:<28} -> {romaniza(n)}")
    import json
    json.dump({n: romaniza(n) for n in nombres}, open('proveedores.json','w',encoding='utf-8'), ensure_ascii=False)
