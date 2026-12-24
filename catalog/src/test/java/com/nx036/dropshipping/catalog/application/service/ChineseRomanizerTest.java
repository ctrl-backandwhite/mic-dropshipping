package com.nx036.dropshipping.catalog.application.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * La ingesta ya no puede dejar el nombre de una fábrica ni un «envía desde» en chino a la vista.
 *
 * <p>Los resultados esperados son los que da {@code scripts/romaniza_empresas_zh.py} (con pypinyin): las dos
 * vías escriben en las mismas columnas, y si divergieran la misma fábrica tendría dos nombres.
 */
@DisplayName("Romanización de nombres de empresa y lugares chinos")
class ChineseRomanizerTest {

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            商丘市睢阳区时隅服装厂|Shangqiu Suiyang Shiyu Garment Factory
            义乌市丽羽鞋业商行|Yiwu Liyu Footwear Trading
            佛山市禅城区鹿小小童装店|Foshan Chancheng Luxiaoxiaotongzhuang Store
            汕头市宏格服饰有限责任公司|Shantou Hongge Apparel Co., Ltd.
            温州浙尚鞋业有限公司|Wenzhou Zheshang Footwear Co., Ltd.
            广州市天河区好生仔新潮服饰店(个体工商户)|Guangzhou Tianhe Haoshengzaixinchao Garment Store
            惠本制衣有限公司|Huiben Garment Co., Ltd.
            新余市烁格商贸有限公司|Xinyu Shuoge Commerce Co., Ltd.
            晋江市合运鞋业工贸有限公司|Jinjiang Heyunxieyegongmao Co., Ltd.
            泉州市小槟电子科技有限公司|Quanzhou Xiaobindianzi Technology Co., Ltd.
            瑞安市奇美子电子商务有限公司|Rui'an Qimeizi E-Commerce Co., Ltd.
            """)
    @DisplayName("una fábrica sale como topónimo + nombre propio en pinyin + forma jurídica en inglés")
    void romanizesFactories(String chinese, String expected) {
        assertThat(ChineseRomanizer.company(chinese)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            浙江省金华市|Jinhua, Zhejiang
            浙江省温州市|Wenzhou, Zhejiang
            河南省商丘市|Shangqiu, Henan
            广东省佛山市|Foshan, Guangdong
            浙江省|Zhejiang
            广东|Guangdong
            广西壮族自治区南宁市|Nanning, Guangxi
            上海市|Shanghai
            河北省邢台市|Xingtai, Hebei
            重庆市渝中区|Yuzhong, Chongqing
            浙江省台州市温岭市|Taizhou Wenlingshi, Zhejiang
            浙江省长兴市|Changxing, Zhejiang
            山西省长治市|Changzhi, Shanxi
            河南省漯河市|Luohe, Henan
            安徽省六安市|Luan, Anhui
            浙江 金华|Jinhua, Zhejiang
            浙江金华|Jinhua, Zhejiang
            广东 广州市|Guangzhou, Guangdong
            浙江省 义乌市|Yiwu, Zhejiang
            """)
    @DisplayName("un lugar sale como ciudad, provincia")
    void romanizesPlaces(String chinese, String expected) {
        assertThat(ChineseRomanizer.place(chinese)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            广州天河日用品有限公司|Guangzhou Tianhe Household Products Co., Ltd.
            杭州云创网络科技有限公司|Hangzhou Yunchuang Network Technology Co., Ltd.
            义乌市小美服饰经营部|Yiwu Xiaomei Garment Business Dept.
            """)
    @DisplayName("gana la forma jurídica más larga, no la primera que casa")
    void theLongestOneWins(String chinese, String expected) {
        assertThat(ChineseRomanizer.company(chinese)).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0} -> {1}")
    @CsvSource(delimiter = '|', textBlock = """
            广州番禺韩彩娜服装店|Guangzhou Panyuhancaina Garment Store
            长汀县京溢服装店|Changting Jingyi Garment Store
            六安市裕安区丽祥服装厂|Luan Yuan Lixiang Garment Factory
            蚌埠市蚌山区凯杰服装有限公司|Bengbu Bengshan Kaijie Garment Co., Ltd.
            铅山县青鹏电子商务有限公司|Yanshan Qingpeng E-Commerce Co., Ltd.
            揭阳市榕城区飞拓鞋厂|Jieyang Rongcheng Feituo Footwear Factory
            义乌市丽都鞋行|Yiwu Liduxiehang
            广州美龙牛仔服装厂|Guangzhou Meilongniuzai Garment Factory
            纽菲(佛山)服饰有限公司|Niufei (Foshan) Apparel Co., Ltd.
            漯河市源汇区绣栀五金店|Luohe Yuanhui Xiuzhiwujin Store
            """)
    @DisplayName("los caracteres con dos lecturas se leen como en el nombre real")
    void charactersWithTwoReadings(String chinese, String expected) {
        assertThat(ChineseRomanizer.company(chinese)).isEqualTo(expected);
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "Rui'an Qimeizi E-Commerce Co., Ltd.", "Jinhua, Zhejiang", "ACME Store"})
    @DisplayName("nulo, vacío y lo que ya está en latino no se tocan")
    void whatIsNotChineseStaysTheSame(String text) {
        assertThat(ChineseRomanizer.company(text)).isEqualTo(text);
        assertThat(ChineseRomanizer.place(text)).isEqualTo(text);
    }

    @Test
    @DisplayName("un nombre que se quedaría vacío al quitarle las coletillas se deja como vino")
    void doesNotReturnEmpty() {
        assertThat(ChineseRomanizer.company("个体工商户")).isEqualTo("个体工商户");
    }
}
