package tachiyomi.domain.novel.content

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Detects and decodes the charset of a Chinese/English novel text file.
 *
 * ## 检测顺序（P1-3 修订）
 *
 * ```
 * BOM → UTF-16 零字节启发 → 严格 UTF-8 校验
 *      → 双字节候选（GB18030 / Big5）按"能不能解开 + 解开后像不像中文"打分
 *      → 都不成立时回退 GB18030（GBK 的超集，兼容历史行为）
 * ```
 *
 * ## 为什么需要 Big5 打分（而不是"GB18030 能解开就用它"）
 *
 * GB18030 几乎能为**任意**字节串解出字符，所以"能解开"完全无法区分 GBK 与 Big5：
 * 一本繁体 Big5 书按 GB18030 解出来是**一堆合法但毫无意义的汉字**（mojibake），
 * 旧实现因此把 Big5 永远判成 GB18030，用户看到整本乱码且无法纠正。
 *
 * 现在对两个候选各自解码，用**常用汉字命中率**判别：
 * - 正确编码 → 解出的多数字符是高频汉字（[COMMON_CJK]）；
 * - 错误编码 → 解出的字符落在生僻字/扩展区，命中率极低；
 * - Big5 还会先被"严格解码"筛掉：GBK 字节流里的 0x80–0xA0 尾字节在 Big5 里非法，
 *   因此简体文本不会被误判成 Big5。
 *
 * 两个候选得分接近（含极短样本）时**保持历史行为**（GB18030），不引入回归。
 *
 * ## 关于 Shift-JIS 的评估结论（未加入）
 *
 * Shift-JIS 与 GBK/Big5 的字节区间大面积重叠（双字节首字节均为 0x81–0x9F/0xE0–0xEF 等），
 * 在**没有假名**的文本上三者可以同时"合法解开"，靠常用汉字命中率也无法稳定区分。
 * 本项目没有任何日文小说的实际样本或使用场景证据，凭猜测加入只会提高中文书被误判的概率
 * （这类误判的代价是整本乱码），因此**不加入自动检测**。若将来出现真实的日文样本，
 * 应以该样本为准单独设计候选与权重，并补上对应测试。
 *
 * [decode] 始终使用 REPLACE 策略，畸形输入永不抛异常；调用方也可以传入明确的 charset
 * 做**手动覆盖**（用户选择），覆盖与自动检测互不写回（见 `NovelEncodingOverrideStore`）。
 */
object TextEncodingDetector {

    val UTF8: Charset = StandardCharsets.UTF_8
    val UTF16LE: Charset = StandardCharsets.UTF_16LE
    val UTF16BE: Charset = StandardCharsets.UTF_16BE
    val GB18030: Charset? = charsetOrNull("GB18030")
    val GBK: Charset? = charsetOrNull("GBK")
    val BIG5: Charset? = charsetOrNull("Big5")

    /**
     * **自动检测可能返回**的全部编码（与 [detect] 的实现严格一致）。
     *
     * 单测锁定"detect 只返回这个集合里的值"，避免再次出现"SUPPORTED 里有、detect 永远不会
     * 返回"的脱节（这正是 P1-3 的根因：BIG5 曾在 SUPPORTED 里，但 detect 从不选它）。
     */
    val AUTO_DETECTABLE: List<Charset> = listOfNotNull(UTF8, GB18030, BIG5, UTF16LE, UTF16BE)

    /**
     * 供用户在**正文菜单里手动指定**的编码。
     *
     * 比 [AUTO_DETECTABLE] 多一个 [GBK]：自动检测统一给出 GB18030（GBK 的超集，解码结果
     * 逐字符相同），但手工列表里出现 "GBK" 更符合用户对文件编码的认知。
     */
    val SUPPORTED: List<Charset> = listOfNotNull(UTF8, GB18030, GBK, BIG5, UTF16LE, UTF16BE)

    /** 供 UI 显示的稳定名称（顺序与 [SUPPORTED] 一致）。 */
    fun supportedNames(): List<String> = SUPPORTED.map { it.name() }

    /** 名称 → charset（大小写不敏感）；未知名称或编码不可用时返回 null。 */
    fun forName(name: String?): Charset? {
        if (name.isNullOrBlank()) return null
        return charsetOrNull(name)
    }

    fun detect(bytes: ByteArray): Charset {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return UTF8
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return UTF16LE
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return UTF16BE
        if (looksLikeUtf16Le(bytes)) return UTF16LE
        if (looksLikeUtf16Be(bytes)) return UTF16BE
        if (isValidUtf8(bytes)) return UTF8
        return detectDoubleByte(bytes)
    }

    /** Decodes [bytes] with [charset], stripping a leading BOM and never throwing on bad input. */
    fun decode(bytes: ByteArray, charset: Charset): String = String(stripBom(bytes), charset)

    fun charsetOrNull(name: String): Charset? = try {
        Charset.forName(name)
    } catch (_: Exception) {
        null
    }

    // ---- 双字节候选判别 ------------------------------------------------------

    /** 打分只看前 [SCORE_SAMPLE_BYTES] 字节（外加样本尾部），避免对 96MB 文件全量扫描。 */
    private const val SCORE_SAMPLE_BYTES = 64 * 1024

    /** 少于这个字符数时不做候选打分：极短样本的统计不可靠，保持历史行为。 */
    private const val MIN_SCORE_CHARS = 8

    /**
     * 在 GB18030 / Big5 之间选一个。
     *
     * 判定顺序：
     * 1. 严格解码（REPORT）——Big5 解不开的直接淘汰（简体 GBK 文本通常在此淘汰）；
     * 2. 常用汉字命中率比较——正确编码明显占优；
     * 3. 无法区分（分数接近 / 样本太短 / 两个都解不开）→ 回退 GB18030（历史行为）。
     */
    private fun detectDoubleByte(bytes: ByteArray): Charset {
        val fallback = GB18030 ?: GBK ?: UTF8
        val big5 = BIG5 ?: return fallback
        val gb = GB18030 ?: GBK ?: return fallback

        val sample = sampleForScoring(bytes)
        val gbText = strictDecode(sample, gb) ?: return fallback
        val big5Text = strictDecode(sample, big5)
            // Big5 解不开（含 GBK 的 0x80–0xA0 尾字节等）：不是 Big5。
            ?: return fallback

        val gbChars = gbText.count { it.isCjkIdeograph() }
        val big5Chars = big5Text.count { it.isCjkIdeograph() }
        if (gbChars < MIN_SCORE_CHARS && big5Chars < MIN_SCORE_CHARS) return fallback

        val gbScore = commonCjkScore(gbText)
        val big5Score = commonCjkScore(big5Text)

        // 只有 Big5 **明显**更好时才改判：避免把简体中文书误判成 Big5 造成整本乱码。
        val decisive = big5Score > gbScore * BIG5_WIN_RATIO && big5Score >= MIN_ABSOLUTE_COMMON
        return if (decisive) big5 else fallback
    }

    /**
     * Big5 需要比 GB18030 高出这个倍数的常用字命中数才改判。
     *
     * 1.5 的依据：正确解码的命中率是"成段的高频字"，错误解码基本只剩零星巧合命中，
     * 实测差距普遍在 5 倍以上；取 1.5 是为了在**短样本**上也留足安全边界。
     */
    private const val BIG5_WIN_RATIO = 1.5

    /** 绝对下限：命中数太少的样本不足以支撑改判（宁可不改，也不要把书变成乱码）。 */
    private const val MIN_ABSOLUTE_COMMON = 12

    private fun sampleForScoring(bytes: ByteArray): ByteArray {
        if (bytes.size <= SCORE_SAMPLE_BYTES * 2) return bytes
        // 取头 + 尾：很多书开头是英文书名/版权页（纯 ASCII，无区分度），
        // 只看开头会在这种书上失去判别力。
        val head = bytes.copyOfRange(0, SCORE_SAMPLE_BYTES)
        val tail = bytes.copyOfRange(bytes.size - SCORE_SAMPLE_BYTES, bytes.size)
        return head + tail
    }

    /** 严格解码；出现畸形/不可映射字符时返回 null（该候选被淘汰）。 */
    private fun strictDecode(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun commonCjkScore(text: CharSequence): Int {
        var score = 0
        for (c in text) {
            if (c in COMMON_CJK) score++
        }
        return score
    }

    private fun Char.isCjkIdeograph(): Boolean = code in 0x3400..0x9FFF || code in 0xF900..0xFAFF

    /**
     * 高频汉字集合（简体 + 繁体），用于判别"这段解码结果像不像自然中文"。
     *
     * 只收录新闻/小说中出现频率极高的一批字：正确解码时它们会成片出现，错误解码时
     * 几乎只能偶然命中。**不要**把它当完整字典用 —— 它只服务于"哪个候选更像中文"这一个判断，
     * 因此宁可少收，也不要收录会同时出现在两种错误解码里的字。
     */
    @Suppress("ktlint:standard:max-line-length")
    private val COMMON_CJK: Set<Char> = (
        "的一是不了在人有我他这个们中来上大为和国地到以说时要就出会可也你对生能而子那得于着下自之年过发后作里用道行所然家种事成方多经么去法学如都同现当没动面起看定天分还进好小部其些主样理心她本前开但因只从想实日军者意无力它与长把机十民第公此已工使情明性知全三又关点正业外将两高间由问很最重并物手应战向头文体政美相见被利什二等产或新己制身果加西斯月话合回特代内信表化老给世位次度门任常先海通教儿原东声提立及比员解水名真论处走义各入几口认条平系气题活尔更别打女变四神总何电数安少报才结反受目太量再感建务做接必场件计管期市直德资命山金指克许统区保至队形社便空决治展马科司五基眼书非则听白却界达光放强即像难且权思王象完设式色路记南品住告类求据程北边死张该交规万取拉格望觉术领共确传师观清今切院让识候带导争运笑飞风步改收根干造言联持组每济车亲极林服快办议往元英士证近失转夫令准布始怎呢存未远叫台单影具罗字爱击流备兵连调深商算质团集百需价花党华城石级整府离况亚请技际约示复病息究线似官火断精满支视消越器容照须九增研写称企八功吗包片史委乎查轻易早曾除农找装广显吧阿李标谈吃图念六引历首医局突专费号尽另周较注语仅考落青随选列武红响虽推势参希古众构房半节土投某案黑维革划敌致陈律足态护七兴派孩验责营星够章音跟志底站严巴例防族供效续施留讲型料终答紧黄绝奇察母京段依批群项故按河米围江织害斗双境客纪采举杀攻父苏密低朝友诉止细愿千值仍男钱破网热助倒育属坐帝限船脸职速刻乐否刚威毛状率甚独球般普怕弹校苦创假久错承印晚兰试股拿脑预谁益阳若哪微尼继送急血惊伤素药适波夜省初喜卫源食险待述陆习置居劳财环排福纳欢雷警获模充负云停木游龙树疑层冷洲冲射略范竟句室异激汉村哈策演简卡罪判担州静退既衣您宗积余痛检差富灵协角占配征修皮挥胜降阶审沉坚善妈刘读啊超免压银买皇养伊怀执副乱抗犯追帮宣佛岁航优怪香著田铁控税左右份穿艺背阵草脚概恶块顿敢守酒岛托央户烈洋哥索胡款靠评版宝座释景顾弟登货互付伯慢欧换闻危忙核暗姐介坏讨丽良序升监临亮露永呼味野架域沙掉括舰鱼杂误湾吉减编楚肯测败屋跑梦散温困剑渐封救贵枪缺楼县尚毫移娘朋画班智亦耳恩短掌恐遗固席松秘谢鲁遇康虑幸均销钟诗藏赶剧票损忽巨炮旧端探湖录叶春乡附吸予礼港雨呀板庭妇归睛饭额含顺输摇招婚脱补谓督毒油疗旅泽材灭逐莫笔亡鲜词圣择寻厂睡博勒烟授诺伦岸奥唐卖俄炸载洛健堂旁宫喝借君禁阴园谋宋避抓荣姑孙逃牙束跳顶玉镇雪午练迫爷篇肉嘴馆遍凡础洞卷坦牛宁纸诸训私庄祖丝翻暴森塔默握戏隐熟骨访弱蒙歌店鬼软典欲萨伙遭盘爸扩盖弄雄稳忘亿刺拥徒姆杨齐赛趣曲刀床迎冰虚玩析窗醒妻透购替塞努休虎扬途侵刑绿兄迅套贸毕唯谷轮库迹尤竞街促延震弃甲伟麻川申缓潜闪售灯针哲络抵朱埃抱鼓植纯夏忍页杰筑折郑贝尊吴秀混臣雅振染盛怒舞圆搞狂措姓残秋培迷诚宽宇猛摆梅毁伸摩盟末乃悲拍丁赵硬麦蒋操耶阻订彩抽赞魔纷沿喊违妹浪汇币丰蓝殊献桌啦瓦莱援译夺汽烧距裁偏符勇触课敬哭懂墙袭召罚侠厅拜巧侧韩冒债曼融惯享戴童犹乘挂奖绍厚纵障讯涉彻刊丈爆乌役描洗玛患妙镜唱烦签仙彼弗症仿倾牌陷鸟轰咱菜闭奋庆撤泪茶疾缘播朗杜奶季丹狗尾仪偷奔珠虫驻孔宜艾桥淡翼恨繁寒伴叹旦愈潮粮缩罢聚径恰挑袋灰捕徐珍幕映裂泰隔启尖忠累炎暂估泛荒偿横拒瑞忆孤鼻闹羊呆厉衡胞零穷舍码赫婆魂灾洪腿胆津俗辩胸晓劲贫仁偶辑邦恢赖圈摸仰润堆碰艇稍迟辆废净凶署壁御奉旋冬矿抬蛋晨伏吹鸡倍糊秦盾杯租骑乏隆诊奴摄丧污渡旗甘耐凭扎抢绪粗肩梁幻菲皆碎宙叔岩荡综爬荷悉蒂返井壮薄悄扫敏碍殖详迪矛霍允幅撒剩凯颗骂赏液番箱贴漫酸郎腰舒眉忧浮辛恋餐吓挺励辞艘键伍峰尺昨黎辈贯侦滑券崇扰宪绕趋慈乔阅汗枝拖墨胁插箭腊粉泥氏彭拔骗凤慧媒佩愤扑龄驱惜豪掩兼跃尸肃帕驶堡届欣惠册储飘桑闲惨洁踪勃宾频仇磨递邪撞拟滚奏巡颜剂绩贡疯坡瞧截燃焦殿伪柳锁逼颇昏劝呈搜勤戒驾漂饮曹朵仔柔俩孟腐幼践籍牧凉牲佳娜浓芳稿竹腹跌逻垂遵脉貌柏狱猜怜惑陶兽帐饰贷昌叙躺钢沟寄扶铺邓寿惧询汤盗肥尝匆辉奈扣廷澳嘛董迁凝慰厌脏腾幽怨鞋丢埋泉涌辖躲晋紫艰魏吾慌祝邮吐狠鉴曰械咬邻赤挤弯椅陪割揭韦悟聪雾锋梯猫祥阔誉筹丛牵鸣沈阁穆屈旨袖猎臂蛇贺柱抛鼠瑟戈牢逊迈欺吨琴衰瓶恼燕仲诱狼池疼卢仗冠粒遥吕玄尘冯抚浅敦纠钻晶岂峡苍喷耗凌敲菌赔涂粹扁亏寂煤熊恭湿循暖糖赋抑秩帽哀宿踏烂袁侯抖夹昆肝擦猪炼恒慎搬纽纹玻渔磁铜齿跨押怖漠疲叛遣兹祭醉拳弥斜档稀捷肤疫肿豆削岗晃吞宏癌肚隶履涨耀扭坛拨沃绘伐堪仆郭牺歼墓雇廉契拼惩捉覆刷劫嫌瓜歇雕闷乳串娃缴唤赢莲霸桃妥瘦搭赴岳嘉舱俊址庞耕锐缝悔邀玲惟斥宅添挖呵讼氧浩羽斤酷掠妖祸侍乙妨贪挣汪尿莉悬唇翰仓轨枚盐览傅帅庙芬屏寺胖璃愚滴疏萧姿颤丑劣柯寸扔盯辱匹俱辨饿蜂哦腔郁溃谨糟葛苗肠忌溜鸿爵鹏鹰笼丘桂滋聊挡纲肌茨壳痕碗穴膀卓贤卧膜毅锦欠哩函茫昂薛皱夸豫胃舌剥傲拾窝睁携陵哼棉晴铃填饲渴吻扮逆脆喘罩卜炉柴愉绳胎蓄眠竭喂傻慕浑奸扇柜悦拦诞饱乾泡贼亭夕爹酬儒姻卵氛泄杆挨僧蜜吟猩遂狭肖甜霞驳裕顽於摘宰煌肝(症禹颂)" +
            // 繁体高频字（Big5 书里必然大量出现；与简体不完全重合，两个方向都要能命中）
            "這個們來上大為和國地到以說時要就出會可也對生能而子那得於著下自之年過發後作裡用道行所然家種事成方多經麼去法學如都同現當沒動面起看定天分還進好小部其些主樣理心她本前開但因只從想實日軍者意無力它與長把機十民第公此已工使情明性知全三又關點正業外將兩高間由問很最重並物手應戰向頭文體政美相見被利什二等產或新己制身果加西斯月話合回特代內信表化老給世位次度門任常先海通教兒原東聲提立及比員解水名真論處走義各入幾口認條平系氣題活爾更別打女變四神總何電數安少報才結反受目太量再感建務做接必場件計管期市直德資命山金指克許統區保至隊形社便空決治展馬科司五基眼書非則聽白卻界達光放強即像難且權思王象完設式色路記南品住告類求據程北邊死張該交規萬取拉格望覺術領共確傳師觀清今切院讓識候帶導爭運笑飛風步改收根幹造言聯持組每濟車親極林服快辦議往元英士證近失轉夫令準布始怎呢存未遠叫台單影具羅字愛擊流備兵連調深商算質團集百需價花黨華城石級整府離況亞請技際約示復病息究線似官火斷精滿支視消越器容照須九增研寫稱企八功嗎包片史委乎查輕易早曾除農找裝廣顯吧阿李標談吃圖念六引歷首醫局突專費號盡另周較註語僅考落青隨選列武紅響雖推勢參希古眾構房半節土投某案黑維革劃敵致陳律足態護七興派孩驗責營星夠章音跟誌底站嚴巴例防族供效續施留講型料終答緊黃絕奇察母京段依批群項故按河米圍江織害鬥雙境客紀採舉殺攻父蘇密低朝友訴止細願千值仍男錢破網熱助倒育屬坐帝限船臉職速刻樂否剛威毛狀率甚獨球般普怕彈校苦創假久錯承印晚蘭試股拿腦預誰益陽若哪微尼繼送急血驚傷素藥適波夜省初喜衛源食險待述陸習置居勞財環排福納歡雷警獲模充負雲停木遊龍樹疑層冷洲衝射略範竟句室異激漢村哈策演簡卡罪判擔州靜退既衣您宗積餘痛檢差富靈協角佔配徵修皮揮勝降階審沉堅善媽劉讀啊超免壓銀買皇養伊懷執副亂抗犯追幫宣佛歲航優怪香著田鐵控稅左右份穿藝背陣草腳概惡塊頓敢守酒島托央戶烈洋哥索胡款靠評版寶座釋景顧弟登貨互付伯慢歐換聞危忙核暗姐介壞討麗良序升監臨亮露永呼味野架域沙掉括艦魚雜誤灣吉減編楚肯測敗屋跑夢散溫困劍漸封救貴槍缺樓縣尚毫移娘朋畫班智亦耳恩短掌恐遺固席松秘謝魯遇康慮幸均銷鐘詩藏趕劇票損忽巨炮舊端探湖錄葉春鄉附吸予禮港雨呀板庭婦歸睛飯額含順輸搖招婚脫補謂督毒油療旅澤材滅逐莫筆亡鮮詞聖擇尋廠睡博勒煙授諾倫岸奧唐賣俄炸載洛健堂旁宮喝借君禁陰園謀宋避抓榮姑孫逃牙束跳頂玉鎮雪午練迫爺篇肉嘴館遍凡礎洞卷坦牛寧紙諸訓私莊祖絲翻暴森塔默握戲隱熟骨訪弱蒙歌店鬼軟典欲薩夥遭盤爸擴蓋弄雄穩忘億刺擁徒姆楊齊賽趣曲刀床迎冰虛玩析窗醒妻透購替塞努休虎揚途侵刑綠兄迅套貿畢唯谷輪庫跡尤競街促延震棄甲偉麻川申緩潛閃售燈針哲絡抵朱埃抱鼓植純夏忍頁傑築折鄭貝尊吳秀混臣雅振染盛怒舞圓搞狂措姓殘秋培迷誠寬宇猛擺梅毀伸摩盟末乃悲拍丁趙硬麥蔣操耶阻訂彩抽贊魔紛沿喊違妹浪匯幣豐藍殊獻桌啦瓦萊援譯奪汽燒距裁偏符勇觸課敬哭懂牆襲召罰俠廳拜巧側韓冒債曼融慣享戴童猶乘掛獎紹厚縱障訊涉徹刊丈爆烏役描洗瑪患妙鏡唱煩簽仙彼弗症仿傾牌陷鳥轟咱菜閉奮慶撤淚茶疾緣播朗杜奶季丹狗尾儀偷奔珠蟲駐孔宜艾橋淡翼恨繁寒伴嘆旦愈潮糧縮罷聚徑恰挑袋灰捕徐珍幕映裂泰隔啟尖忠累炎暫估泛荒償橫拒瑞憶孤鼻鬧羊呆厲衡胞零窮捨碼赫婆魂災洪腿膽津俗辯胸曉勁貧仁偶輯邦恢賴圈摸仰潤堆碰艇稍遲輛廢淨兇署壁御奉旋冬礦抬蛋晨伏吹雞倍糊秦盾杯租騎乏隆診奴攝喪污渡旗甘耐憑紮搶緒粗肩梁幻菲皆碎宙叔岩蕩綜爬荷悉蒂返井壯薄悄掃敏礙殖詳迪矛霍允幅撒剩凱顆罵賞液番箱貼漫酸郎腰舒眉憂浮辛戀餐嚇挺勵辭艘鍵伍峰尺昨黎輩貫偵滑券崇擾憲繞趨慈喬閱汗枝拖墨脅插箭臘粉泥氏彭拔騙鳳慧媒佩憤撲齡驅惜豪掩兼躍屍肅帕駛堡屆欣惠冊儲飄桑閒慘潔蹤勃賓頻仇磨遞邪撞擬滾奏巡顏劑績貢瘋坡瞧截燃焦殿偽柳鎖逼頗昏勸呈搜勤戒駕漂飲曹朵仔柔倆孟腐幼踐籍牧涼牲佳娜濃芳稿竹腹跌邏垂遵脈貌柏獄猜憐惑陶獸帳飾貸昌敘躺鋼溝寄扶鋪鄧壽懼詢湯盜肥嘗匆輝奈扣廷澳嘛董遷凝慰厭臟騰幽怨鞋丟埋泉湧轄躲晉紫艱魏吾慌祝郵吐狠鑑曰械咬鄰赤擠彎椅陪割揭韋悟聰霧鋒梯貓祥闊譽籌叢牽鳴沈閣穆屈旨袖獵臂蛇賀柱拋鼠瑟戈牢遜邁欺噸琴衰瓶惱燕仲誘狼池疼盧仗冠粒遙呂玄塵馮撫淺敦糾鑽晶豈峽蒼噴耗凌敲菌賠塗粹扁虧寂煤熊恭濕循暖糖賦抑秩帽哀宿踏爛袁侯抖夾昆肝擦豬煉恆慎搬紐紋玻漁磁銅齒跨押怖漠疲叛遣茲祭醉拳彌斜檔稀捷膚疫腫豆削崗晃吞宏癌肚隸履漲耀扭壇撥沃繪伐堪僕郭犧殲墓雇廉契拼懲捉覆刷劫嫌瓜歇雕悶乳串娃繳喚贏蓮霸桃妥瘦搭赴岳嘉艙俊址龐耕銳縫悔邀玲惟斥宅添挖呵訟氧浩羽斤酷掠妖禍侍乙妨貪掙汪尿莉懸唇翰倉軌枚鹽覽傅帥廟芬屏寺胖璃愚滴疏蕭姿顫醜劣柯寸扔盯辱匹俱辨餓蜂哦腔鬱潰謹糟葛苗腸忌溜鴻爵鵬鷹籠丘桂滋聊擋綱肌茨殼痕碗穴膀卓賢臥膜毅錦欠哩函茫昂薛皺誇豫胃舌剝傲拾窩睜攜陵哼棉晴鈴填飼渴吻扮逆脆喘罩卜爐柴愉繩胎蓄眠竭餵傻慕渾奸扇櫃悅攔誕飽乾泡賊亭夕爹酬儒姻卵氛洩桿挨僧蜜吟猩遂狹肖甜霞駁裕頑於摘宰煌"
        ).toSet()

    private fun isValidUtf8(bytes: ByteArray): Boolean = try {
        UTF8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
        true
    } catch (_: CharacterCodingException) {
        false
    }

    private fun looksLikeUtf16Le(bytes: ByteArray): Boolean =
        zeroByteRatio(bytes, odd = true) > 0.25 && zeroByteRatio(bytes, odd = false) < 0.08

    private fun looksLikeUtf16Be(bytes: ByteArray): Boolean =
        zeroByteRatio(bytes, odd = false) > 0.25 && zeroByteRatio(bytes, odd = true) < 0.08

    private fun zeroByteRatio(bytes: ByteArray, odd: Boolean): Double {
        val sample = bytes.copyOfRange(0, minOf(bytes.size, 4096))
        if (sample.size < 16) return 0.0
        var count = 0
        val offset = if (odd) 1 else 0
        for (i in sample.indices) {
            if (i % 2 == offset && sample[i] == 0.toByte()) count++
        }
        return count.toDouble() / (sample.size / 2)
    }

    private fun stripBom(bytes: ByteArray): ByteArray = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() ->
            bytes.copyOfRange(3, bytes.size)
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() ->
            bytes.copyOfRange(2, bytes.size)
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() ->
            bytes.copyOfRange(2, bytes.size)
        else -> bytes
    }
}
