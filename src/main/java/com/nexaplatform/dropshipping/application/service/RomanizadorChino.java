package com.nexaplatform.dropshipping.application.service;

import com.ibm.icu.text.Transliterator;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Nombres de empresa y lugares chinos en latino, para que la ingesta no los deje en chino a la vista.
 *
 * <p>Es el port de {@code scripts/romaniza_empresas_zh.py}, con la misma convención que ya usa el catálogo:
 * topónimo con su grafía asentada + nombre propio en pinyin junto + forma jurídica en inglés («Shangqiu
 * Suiyang Shiyu Garment Factory»). El barrido y el alta escriben en las mismas columnas: si se cambia una
 * tabla aquí hay que cambiarla allí, o la misma fábrica acaba con dos nombres.
 *
 * <p>Lo que no lleva chino se devuelve tal cual, y lo que no se consigue romanizar entero, también.
 */
public final class RomanizadorChino {

    private static final Pattern CHINO = Pattern.compile("[\\u4E00-\\u9FFF]");

    /** La ü con sus tonos, que se escribe «v» (lv, nv), como hace el barrido. */
    private static final Pattern U_CON_DIERESIS = Pattern.compile("[üǖǘǚǜ]");

    /** Lo que el script recorta de los extremos: espacios y paréntesis sueltos. */
    private static final Pattern EXTREMOS = Pattern.compile("^[ ()（）]++|(?<![ ()（）])[ ()（）]++$");

    private static final Pattern PARENTESIS_ABRE = Pattern.compile("\\(\\s*+");
    private static final Pattern PARENTESIS_CIERRA = Pattern.compile("\\s*+\\)");
    private static final Pattern MINUSCULA_TRAS_PARENTESIS = Pattern.compile("\\(([a-z])");
    private static final Pattern ESPACIOS = Pattern.compile("\\s++", Pattern.UNICODE_CHARACTER_CLASS);

    private static final Transliterator PINYIN = Transliterator.getInstance("Han-Latin");
    private static final Transliterator SIN_TONOS = Transliterator.getInstance("Latin-ASCII");

    private static final List<Giro> GIROS_DE_LARGO_A_CORTO = Arrays.stream(Giro.values())
            .sorted(Comparator.comparingInt((Giro g) -> g.chino.length()).reversed()).toList();

    private static final List<Lectura> LECTURAS_DE_LARGA_A_CORTA = Arrays.stream(Lectura.values())
            .sorted(Comparator.comparingInt((Lectura l) -> l.chino.length()).reversed()).toList();

    private static final List<Ciudad> CIUDADES_DE_LARGA_A_CORTA = Arrays.stream(Ciudad.values())
            .sorted(Comparator.comparingInt((Ciudad c) -> c.chino.length()).reversed()).toList();

    private static final List<Provincia> PROVINCIAS_DE_LARGA_A_CORTA = Arrays.stream(Provincia.values())
            .sorted(Comparator.comparingInt((Provincia p) -> p.chino.length()).reversed()).toList();

    private static final Pattern ESPACIOS_ENTRE_CHINO = Pattern.compile("(?<=\\p{IsHan})\\s+(?=\\p{IsHan})");
    private static final Pattern CUALQUIER_DIVISION = Pattern
            .compile(Arrays.stream(DivisionDeLugar.values()).map(d -> d.chino).collect(Collectors.joining("|")));

    private RomanizadorChino() {
    }

    /** El nombre de una fábrica o proveedor en latino. */
    public static String empresa(String nombre) {
        if (!tieneChino(nombre)) {
            return nombre;
        }
        String resto = nombre.strip();
        for (Ruido ruido : Ruido.values()) {
            resto = resto.replace(ruido.chino, "");
        }
        resto = EXTREMOS.matcher(resto).replaceAll("");

        String giro = "";
        for (Giro g : GIROS_DE_LARGO_A_CORTO) {
            if (resto.endsWith(g.chino)) {
                giro = g.latino;
                resto = resto.substring(0, resto.length() - g.chino.length());
                break;
            }
        }
        String categoria = "";
        for (Categoria c : Categoria.values()) {
            if (resto.endsWith(c.chino) && resto.length() > c.chino.length()) {
                categoria = c.latino;
                resto = resto.substring(0, resto.length() - c.chino.length());
                break;
            }
        }
        List<String> partes = new ArrayList<>();
        for (Ciudad c : CIUDADES_DE_LARGA_A_CORTA) {
            if (resto.startsWith(c.chino)) {
                partes.add(c.latino);
                resto = resto.substring(c.chino.length());
                break;
            }
        }
        for (Division d : Division.values()) {
            while (resto.startsWith(d.chino)) {
                resto = resto.substring(d.chino.length());
            }
        }
        // El distrito o municipio intermedio se conserva: distingue fábricas homónimas.
        for (Division d : Division.values()) {
            resto = resto.replace(d.chino, "·");
        }
        for (String trozo : resto.split("·")) {
            if (!trozo.isEmpty()) {
                partes.add(tieneChino(trozo) ? pinyin(trozo) : trozo);
            }
        }
        if (!categoria.isEmpty() && !giro.contains(categoria)) {
            partes.add(categoria);
        }
        if (!giro.isEmpty()) {
            partes.add(giro);
        }
        return oElOriginal(arregla(String.join(" ", partes)), nombre);
    }

    /** Un lugar («浙江省金华市») como «Jinhua, Zhejiang». */
    public static String lugar(String texto) {
        if (!tieneChino(texto)) {
            return texto;
        }
        // 1688 lo escribe de las dos maneras: «浙江省金华市» y «浙江 金华».
        String resto = ESPACIOS_ENTRE_CHINO.matcher(texto.strip()).replaceAll("");
        String provincia = "";
        for (Provincia p : PROVINCIAS_DE_LARGA_A_CORTA) {
            String corta = p.chino.endsWith("省") ? p.chino.substring(0, p.chino.length() - 1) : p.chino;
            if (resto.startsWith(corta)) {
                provincia = p.latino;
                resto = resto.substring(resto.startsWith(p.chino) ? p.chino.length() : corta.length());
                break;
            }
        }
        String ciudad = "";
        for (Ciudad c : CIUDADES_DE_LARGA_A_CORTA) {
            if (resto.startsWith(c.chino)) {
                ciudad = c.latino;
                resto = resto.substring(c.chino.length());
                break;
            }
        }
        for (DivisionDeLugar d : DivisionDeLugar.values()) {
            while (resto.startsWith(d.chino)) {
                resto = resto.substring(d.chino.length());
            }
        }
        if (ciudad.isEmpty() && !resto.isEmpty()) {
            ciudad = pinyin(CUALQUIER_DIVISION.matcher(resto).replaceAll(""));
            resto = "";
        }
        String cola = tieneChino(resto) ? pinyin(resto) : resto.strip();
        String donde = (ciudad + " " + cola).strip();
        if (!provincia.isEmpty() && !donde.isEmpty() && !donde.equals(provincia)) {
            return donde + ", " + provincia;
        }
        return oElOriginal(donde.isEmpty() ? provincia : donde, texto);
    }

    private static boolean tieneChino(String texto) {
        return texto != null && CHINO.matcher(texto).find();
    }

    private static String oElOriginal(String romanizado, String original) {
        return romanizado.isEmpty() || tieneChino(romanizado) ? original : romanizado;
    }

    /** Sílabas juntas y sin tonos, con la inicial en mayúscula; lo que no es chino se queda como está. */
    private static String pinyin(String texto) {
        StringBuilder junto = new StringBuilder();
        int i = 0;
        while (i < texto.length()) {
            Lectura lectura = lecturaEn(texto, i);
            if (lectura != null) {
                junto.append(lectura.pinyin);
                i += lectura.chino.length();
                continue;
            }
            int c = texto.codePointAt(i);
            if (Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN) {
                String silaba = PINYIN.transliterate(Character.toString(c));
                junto.append(SIN_TONOS.transliterate(U_CON_DIERESIS.matcher(silaba).replaceAll("v")));
            } else {
                junto.appendCodePoint(c);
            }
            i += Character.charCount(c);
        }
        return junto.substring(0, 1).toUpperCase(Locale.ROOT) + junto.substring(1).toLowerCase(Locale.ROOT);
    }

    private static Lectura lecturaEn(String texto, int desde) {
        for (Lectura lectura : LECTURAS_DE_LARGA_A_CORTA) {
            if (texto.startsWith(lectura.chino, desde)) {
                return lectura;
            }
        }
        return null;
    }

    private static String arregla(String texto) {
        String fuera = PARENTESIS_ABRE.matcher(texto).replaceAll(" (");
        fuera = PARENTESIS_CIERRA.matcher(fuera).replaceAll(") ");
        fuera = MINUSCULA_TRAS_PARENTESIS.matcher(fuera).replaceAll(m -> "(" + m.group(1).toUpperCase(Locale.ROOT));
        return ESPACIOS.matcher(fuera).replaceAll(" ").strip();
    }

    /**
     * Palabras y caracteres con más de una lectura en los que ICU, que va letra a letra, no acierta en nombres
     * de comercio y topónimos. Se eligió la lectura del barrido (pypinyin) salvo donde el barrido se equivoca
     * (漯 «luo», 朴 «pu», 似 «si», 珩 «heng», 蚌山 «bengshan»), que se deja la buena.
     */
    private enum Lectura {

        W00("番禺", "panyu"), W01("长安", "changan"), W02("长汀", "changting"), W03("长乐", "changle"), W04("长春",
                "changchun"), W05("长治", "changzhi"), W06("六安", "luan"), W07("铅山", "yanshan"), W08("商行",
                        "shanghang"), W09("鞋行", "xiehang"), W10("丽都", "lidu"), W11("乐迷", "yuemi"), W12("靓丽",
                                "liangli"), W13("仔细", "zixi"), W14("大埔", "dabu"), W15("仔", "zai"), W16("佛",
                                        "fo"), W17("拓", "tuo"), W18("伽", "ga"), W19("埔", "pu"), W20("地", "di"), W21("吖",
                                                "ya"), W22("陂", "bei"), W23("桔", "ju"), W24("唛", "ma"), W25("蚌",
                                                        "beng"), W26("长兴", "changxing"), W27("长葛",
                                                                "changge"), W28("长垣", "changyuan"), W29("东阿", "donge");

        private final String chino;
        private final String pinyin;

        Lectura(String chino, String pinyin) {
            this.chino = chino;
            this.pinyin = pinyin;
        }
    }

    /** Formas jurídicas y giros al final del nombre; se buscan de más largo a más corto. */
    private enum Giro {

        G00("服饰有限公司", "Apparel Co., Ltd."), G01("服装有限公司", "Garment Co., Ltd."), G02("鞋业有限公司",
                "Footwear Co., Ltd."), G03("电子商务有限公司", "E-Commerce Co., Ltd."), G04("贸易有限公司", "Trading Co., Ltd."), G05(
                        "针织有限公司", "Knitwear Co., Ltd."), G06("内衣有限公司", "Underwear Co., Ltd."), G07("制衣有限公司",
                                "Garment Co., Ltd."), G08("科技有限公司", "Technology Co., Ltd."), G09("实业有限公司",
                                        "Industrial Co., Ltd."), G10("用品有限公司", "Products Co., Ltd."), G11("日用品有限公司",
                                                "Household Products Co., Ltd."), G12("工艺品有限公司",
                                                        "Crafts Co., Ltd."), G13("箱包有限公司", "Luggage Co., Ltd."), G14(
                                                                "皮具有限公司", "Leather Goods Co., Ltd."), G15("纺织有限公司",
                                                                        "Textile Co., Ltd."), G16("商贸有限公司",
                                                                                "Commerce Co., Ltd."), G17("网络科技有限公司",
                                                                                        "Network Technology Co., Ltd."), G18(
                                                                                                "供应链有限公司",
                                                                                                "Supply Chain Co., Ltd."), G19(
                                                                                                        "有限责任公司",
                                                                                                        "Co., Ltd."), G20(
                                                                                                                "有限公司",
                                                                                                                "Co., Ltd."), G21(
                                                                                                                        "服饰商行",
                                                                                                                        "Garment Trading"), G22(
                                                                                                                                "服装商行",
                                                                                                                                "Garment Trading"), G23(
                                                                                                                                        "鞋业商行",
                                                                                                                                        "Footwear Trading"), G24(
                                                                                                                                                "商行",
                                                                                                                                                "Trading"), G25(
                                                                                                                                                        "经营部",
                                                                                                                                                        "Business Dept."), G26(
                                                                                                                                                                "服饰经营部",
                                                                                                                                                                "Garment Business Dept."), G27(
                                                                                                                                                                        "服装厂",
                                                                                                                                                                        "Garment Factory"), G28(
                                                                                                                                                                                "制衣厂",
                                                                                                                                                                                "Garment Factory"), G29(
                                                                                                                                                                                        "服饰厂",
                                                                                                                                                                                        "Garment Factory"), G30(
                                                                                                                                                                                                "鞋厂",
                                                                                                                                                                                                "Footwear Factory"), G31(
                                                                                                                                                                                                        "针织厂",
                                                                                                                                                                                                        "Knitwear Factory"), G32(
                                                                                                                                                                                                                "内衣厂",
                                                                                                                                                                                                                "Underwear Factory"), G33(
                                                                                                                                                                                                                        "织造厂",
                                                                                                                                                                                                                        "Weaving Factory"), G34(
                                                                                                                                                                                                                                "加工厂",
                                                                                                                                                                                                                                "Processing Factory"), G35(
                                                                                                                                                                                                                                        "工厂店",
                                                                                                                                                                                                                                        "Factory Store"), G36(
                                                                                                                                                                                                                                                "专营店",
                                                                                                                                                                                                                                                "Specialty Store"), G37(
                                                                                                                                                                                                                                                        "服饰店",
                                                                                                                                                                                                                                                        "Garment Store"), G38(
                                                                                                                                                                                                                                                                "服装店",
                                                                                                                                                                                                                                                                "Garment Store"), G39(
                                                                                                                                                                                                                                                                        "鞋业",
                                                                                                                                                                                                                                                                        "Footwear"), G40(
                                                                                                                                                                                                                                                                                "服饰",
                                                                                                                                                                                                                                                                                "Apparel"), G41(
                                                                                                                                                                                                                                                                                        "服装",
                                                                                                                                                                                                                                                                                        "Garment"), G42(
                                                                                                                                                                                                                                                                                                "内衣",
                                                                                                                                                                                                                                                                                                "Underwear"), G43(
                                                                                                                                                                                                                                                                                                        "针织",
                                                                                                                                                                                                                                                                                                        "Knitwear"), G44(
                                                                                                                                                                                                                                                                                                                "纺织",
                                                                                                                                                                                                                                                                                                                "Textile"), G45(
                                                                                                                                                                                                                                                                                                                        "箱包",
                                                                                                                                                                                                                                                                                                                        "Luggage"), G46(
                                                                                                                                                                                                                                                                                                                                "皮具",
                                                                                                                                                                                                                                                                                                                                "Leather Goods"), G47(
                                                                                                                                                                                                                                                                                                                                        "百货",
                                                                                                                                                                                                                                                                                                                                        "General Goods"), G48(
                                                                                                                                                                                                                                                                                                                                                "商店",
                                                                                                                                                                                                                                                                                                                                                "Store"), G49(
                                                                                                                                                                                                                                                                                                                                                        "店",
                                                                                                                                                                                                                                                                                                                                                        "Store"), G50(
                                                                                                                                                                                                                                                                                                                                                                "厂",
                                                                                                                                                                                                                                                                                                                                                                "Factory"), G51(
                                                                                                                                                                                                                                                                                                                                                                        "公司",
                                                                                                                                                                                                                                                                                                                                                                        "Co.");

        private final String chino;
        private final String latino;

        Giro(String chino, String latino) {
            this.chino = chino;
            this.latino = latino;
        }
    }

    /** Giros que quedan pegados al nombre una vez quitada la forma jurídica. */
    private enum Categoria {

        C00("运动用品", "Sporting Goods"), C01("日用品", "Household Goods"), C02("化妆品", "Cosmetics"), C03("服饰配件",
                "Apparel Accessories"), C04("电子商务", "E-Commerce"), C05("网络科技", "Network Technology"), C06("工艺品",
                        "Crafts"), C07("饰品", "Accessories"), C08("配件", "Accessories"), C09("用品", "Products"), C10("商贸",
                                "Commerce"), C11("贸易", "Trading"), C12("实业", "Industrial"), C13("科技",
                                        "Technology"), C14("百货", "General Goods"), C15("鞋业", "Footwear"), C16("服饰",
                                                "Apparel"), C17("服装", "Garment"), C18("内衣", "Underwear"), C19("针织",
                                                        "Knitwear"), C20("纺织", "Textile"), C21("箱包", "Luggage"), C22(
                                                                "皮具", "Leather Goods"), C23("制衣", "Garment");

        private final String chino;
        private final String latino;

        Categoria(String chino, String latino) {
            this.chino = chino;
            this.latino = latino;
        }
    }

    /** Coletillas registrales que no aportan nada al nombre comercial. */
    private enum Ruido {

        R00("（个体工商户）"), R01("(个体工商户)"), R02("（个人独资）"), R03("(个人独资)"), R04("（普通合伙）"), R05("(普通合伙)"), R06("个体工商户"), R07(
                "个人独资"), R08("普通合伙");

        private final String chino;

        Ruido(String chino) {
            this.chino = chino;
        }
    }

    /** Topónimos con grafía asentada; el que no esté se romaniza con pinyin. */
    private enum Ciudad {

        M00("广州", "Guangzhou"), M01("深圳", "Shenzhen"), M02("东莞", "Dongguan"), M03("佛山", "Foshan"), M04("中山",
                "Zhongshan"), M05("汕头", "Shantou"), M06("潮州", "Chaozhou"), M07("揭阳", "Jieyang"), M08("普宁",
                        "Puning"), M09("海丰", "Haifeng"), M10("义乌", "Yiwu"), M11("杭州", "Hangzhou"), M12("宁波",
                                "Ningbo"), M13("温州", "Wenzhou"), M14("台州", "Taizhou"), M15("金华", "Jinhua"), M16("绍兴",
                                        "Shaoxing"), M17("嘉兴", "Jiaxing"), M18("湖州", "Huzhou"), M19("瑞安",
                                                "Rui'an"), M20("慈溪", "Cixi"), M21("余姚", "Yuyao"), M22("苍南",
                                                        "Cangnan"), M23("平阳", "Pingyang"), M24("诸暨", "Zhuji"), M25("泉州",
                                                                "Quanzhou"), M26("石狮", "Shishi"), M27("晋江",
                                                                        "Jinjiang"), M28("厦门", "Xiamen"), M29("福州",
                                                                                "Fuzhou"), M30("莆田", "Putian"), M31(
                                                                                        "漳州", "Zhangzhou"), M32("南安",
                                                                                                "Nanan"), M33("苏州",
                                                                                                        "Suzhou"), M34(
                                                                                                                "南京",
                                                                                                                "Nanjing"), M35(
                                                                                                                        "常熟",
                                                                                                                        "Changshu"), M36(
                                                                                                                                "昆山",
                                                                                                                                "Kunshan"), M37(
                                                                                                                                        "无锡",
                                                                                                                                        "Wuxi"), M38(
                                                                                                                                                "南通",
                                                                                                                                                "Nantong"), M39(
                                                                                                                                                        "连云港",
                                                                                                                                                        "Lianyungang"), M40(
                                                                                                                                                                "徐州",
                                                                                                                                                                "Xuzhou"), M41(
                                                                                                                                                                        "盐城",
                                                                                                                                                                        "Yancheng"), M42(
                                                                                                                                                                                "上海",
                                                                                                                                                                                "Shanghai"), M43(
                                                                                                                                                                                        "北京",
                                                                                                                                                                                        "Beijing"), M44(
                                                                                                                                                                                                "天津",
                                                                                                                                                                                                "Tianjin"), M45(
                                                                                                                                                                                                        "重庆",
                                                                                                                                                                                                        "Chongqing"), M46(
                                                                                                                                                                                                                "成都",
                                                                                                                                                                                                                "Chengdu"), M47(
                                                                                                                                                                                                                        "西安",
                                                                                                                                                                                                                        "Xi'an"), M48(
                                                                                                                                                                                                                                "郑州",
                                                                                                                                                                                                                                "Zhengzhou"), M49(
                                                                                                                                                                                                                                        "武汉",
                                                                                                                                                                                                                                        "Wuhan"), M50(
                                                                                                                                                                                                                                                "长沙",
                                                                                                                                                                                                                                                "Changsha"), M51(
                                                                                                                                                                                                                                                        "南昌",
                                                                                                                                                                                                                                                        "Nanchang"), M52(
                                                                                                                                                                                                                                                                "新余",
                                                                                                                                                                                                                                                                "Xinyu"), M53(
                                                                                                                                                                                                                                                                        "合肥",
                                                                                                                                                                                                                                                                        "Hefei"), M54(
                                                                                                                                                                                                                                                                                "济南",
                                                                                                                                                                                                                                                                                "Jinan"), M55(
                                                                                                                                                                                                                                                                                        "青岛",
                                                                                                                                                                                                                                                                                        "Qingdao"), M56(
                                                                                                                                                                                                                                                                                                "石家庄",
                                                                                                                                                                                                                                                                                                "Shijiazhuang"), M57(
                                                                                                                                                                                                                                                                                                        "沈阳",
                                                                                                                                                                                                                                                                                                        "Shenyang"), M58(
                                                                                                                                                                                                                                                                                                                "哈尔滨",
                                                                                                                                                                                                                                                                                                                "Harbin"), M59(
                                                                                                                                                                                                                                                                                                                        "大连",
                                                                                                                                                                                                                                                                                                                        "Dalian"), M60(
                                                                                                                                                                                                                                                                                                                                "桂林",
                                                                                                                                                                                                                                                                                                                                "Guilin"), M61(
                                                                                                                                                                                                                                                                                                                                        "南宁",
                                                                                                                                                                                                                                                                                                                                        "Nanning"), M62(
                                                                                                                                                                                                                                                                                                                                                "昆明",
                                                                                                                                                                                                                                                                                                                                                "Kunming"), M63(
                                                                                                                                                                                                                                                                                                                                                        "贵阳",
                                                                                                                                                                                                                                                                                                                                                        "Guiyang"), M64(
                                                                                                                                                                                                                                                                                                                                                                "兰州",
                                                                                                                                                                                                                                                                                                                                                                "Lanzhou"), M65(
                                                                                                                                                                                                                                                                                                                                                                        "灌云",
                                                                                                                                                                                                                                                                                                                                                                        "Guanyun"), M66(
                                                                                                                                                                                                                                                                                                                                                                                "海宁",
                                                                                                                                                                                                                                                                                                                                                                                "Haining"), M67(
                                                                                                                                                                                                                                                                                                                                                                                        "桐乡",
                                                                                                                                                                                                                                                                                                                                                                                        "Tongxiang"), M68(
                                                                                                                                                                                                                                                                                                                                                                                                "永康",
                                                                                                                                                                                                                                                                                                                                                                                                "Yongkang"), M69(
                                                                                                                                                                                                                                                                                                                                                                                                        "乐清",
                                                                                                                                                                                                                                                                                                                                                                                                        "Yueqing");

        private final String chino;
        private final String latino;

        Ciudad(String chino, String latino) {
            this.chino = chino;
            this.latino = latino;
        }
    }

    /** Divisiones administrativas que se quitan de un nombre de empresa. */
    private enum Division {

        D00("市辖区"), D01("自治县"), D02("自治区"), D03("开发区"), D04("新区"), D05("市"), D06("县"), D07("区"), D08("镇"), D09(
                "村"), D10("街道"), D11("乡");

        private final String chino;

        Division(String chino) {
            this.chino = chino;
        }
    }

    /** Provincias, regiones y municipios de primer nivel. */
    private enum Provincia {

        P00("广东省", "Guangdong"), P01("福建省", "Fujian"), P02("浙江省", "Zhejiang"), P03("江苏省", "Jiangsu"), P04("河北省",
                "Hebei"), P05("辽宁省", "Liaoning"), P06("江西省", "Jiangxi"), P07("山东省", "Shandong"), P08("河南省",
                        "Henan"), P09("湖北省", "Hubei"), P10("湖南省", "Hunan"), P11("安徽省", "Anhui"), P12("四川省",
                                "Sichuan"), P13("陕西省", "Shaanxi"), P14("山西省", "Shanxi"), P15("云南省", "Yunnan"), P16(
                                        "贵州省", "Guizhou"), P17("甘肃省", "Gansu"), P18("青海省", "Qinghai"), P19("吉林省",
                                                "Jilin"), P20("黑龙江省", "Heilongjiang"), P21("海南省", "Hainan"), P22(
                                                        "广西壮族自治区", "Guangxi"), P23("广西", "Guangxi"), P24("内蒙古自治区",
                                                                "Inner Mongolia"), P25("新疆维吾尔自治区", "Xinjiang"), P26(
                                                                        "宁夏回族自治区",
                                                                        "Ningxia"), P27("西藏自治区", "Tibet"), P28("上海市",
                                                                                "Shanghai"), P29("北京市", "Beijing"), P30(
                                                                                        "天津市", "Tianjin"), P31("重庆市",
                                                                                                "Chongqing"), P32("香港",
                                                                                                        "Hong Kong"), P33(
                                                                                                                "澳门",
                                                                                                                "Macao"), P34(
                                                                                                                        "台湾省",
                                                                                                                        "Taiwan");

        private final String chino;
        private final String latino;

        Provincia(String chino, String latino) {
            this.chino = chino;
            this.latino = latino;
        }
    }

    /** Divisiones administrativas que se quitan de un lugar. */
    private enum DivisionDeLugar {

        L00("市辖区"), L01("自治州"), L02("自治县"), L03("地区"), L04("市"), L05("县"), L06("区"), L07("镇"), L08("盟");

        private final String chino;

        DivisionDeLugar(String chino) {
            this.chino = chino;
        }
    }
}
