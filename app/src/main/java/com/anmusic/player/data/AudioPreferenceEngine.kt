package com.anmusic.player.data

import com.anmusic.player.model.LocalMediaItem
import com.anmusic.player.model.MediaKind
import com.anmusic.player.model.MediaStat
import com.anmusic.player.model.Playlist
import java.net.URLDecoder
import java.util.Locale
import kotlin.math.ln
import kotlin.random.Random

/**
 * Pure offline preference profiling, auto-tagging, and personalized recommendation engine.
 * Covers both audio and video with a fine-grained R18 / DLsite / ASMR / AV taxonomy,
 * clean CV/author normalization, URL-decoded remote paths, and strict spam/noise filtering.
 */
object AudioPreferenceEngine {

    enum class StatsMediaScope(val label: String) {
        AUDIO("音声"),
        VIDEO("视频"),
        ALL("全部")
    }

    enum class StatsDurationBucket(val label: String) {
        SHORT("<3分"),
        MEDIUM("3–20分"),
        LONG(">20分");

        fun matches(durationMs: Long): Boolean = when (this) {
            SHORT -> durationMs in 1L until (3 * 60_000L)
            MEDIUM -> durationMs in (3 * 60_000L)..(20 * 60_000L)
            LONG -> durationMs > 20 * 60_000L
        }
    }

    enum class PreferenceTagDimension(val label: String) {
        VIDEO_TYPE("类型"),
        STUDIO("厂牌"),
        ACTRESS("女演员"),
        PLAY("玩法"),
        PERSONA("人设"),
        THEME("题材"),
        CUSTOM("自定义")
    }

    data class PreferenceFacet(
        val label: String,
        val dimension: PreferenceTagDimension? = null,
        val score: Double,
        val audioCount: Int,
        val unlistenedCount: Int
    )

    data class AudioDashboard(
        val totalAudioCount: Int,
        val listenedAudioCount: Int,
        val totalPlays: Long,
        val totalListenMs: Long,
        val tagsByDimension: Map<PreferenceTagDimension, List<PreferenceFacet>>,
        val durationCounts: Map<StatsDurationBucket, Int>,
        val topAuthors: List<PreferenceFacet>,
        val detectedTags: List<String>,
        val similarReason: String,
        val similarItems: List<LocalMediaItem>,
        val unlistenedItems: List<LocalMediaItem>,
        val topListened: List<LocalMediaItem>
    ) {
        val hasAnyPreferenceProfile: Boolean
            get() = tagsByDimension.values.any { it.isNotEmpty() } ||
                topAuthors.isNotEmpty() ||
                durationCounts.values.any { it > 0 }
    }

    internal data class TaxonomyRule(
        val dimension: PreferenceTagDimension,
        val canonical: String,
        val synonyms: List<String>,
        val videoOnly: Boolean = false
    )

    internal data class CompiledRule(
        val rule: TaxonomyRule,
        val patterns: List<SynonymMatcher>
    )

    internal sealed interface SynonymMatcher {
        fun matches(lowerText: String): Boolean
        data class Substring(val needle: String) : SynonymMatcher {
            override fun matches(lowerText: String): Boolean = lowerText.contains(needle)
        }
        data class BoundedRegex(val regex: Regex) : SynonymMatcher {
            override fun matches(lowerText: String): Boolean = regex.containsMatchIn(lowerText)
        }
    }

    internal data class AudioFeatures(
        val item: LocalMediaItem,
        val canonicalUri: String,
        val tagsByDimension: Map<PreferenceTagDimension, Set<String>>,
        val allTags: Set<String>,
        val authorOrSeries: String?,
        val workGroupKey: String?,
        val durationBucket: Int
    )

    private val workCodeRegex = Regex("""(?i)(?<![a-z0-9])((?:RJ|VJ|BJ)\d{4,8})(?![a-z0-9])""")
    private val javCodeRegex = Regex("""(?i)(?<![a-z0-9])([a-z]{2,5})-?(\d{3,4})(?:-?(cs|c))?(?![a-z0-9])""")
    private val javNonCodePrefixes = setOf(
        "vid", "img", "mp4", "mp3", "m4a", "wav", "ogg", "aac", "mkv", "mov", "flv", "avi",
        "h264", "h265", "x264", "x265", "hevc", "avc", "hdr", "fps", "kbps", "khz",
        "part", "disc", "track", "vol", "ver", "asmr", "min", "sec", "day", "mon", "year",
        "fc20", "no", "ep", "ch", "cd"
    )
    private val md5OrHexHashRegex = Regex("""(?i)^[0-9a-f]{16,64}$""")
    private val cvPrefixRegex = Regex("""(?i)(?:^|[\s\[\]【】()（）/_\-])(?:cv|声优|声優)[:：.\s]*([^\[\]【】()（）/\\,，、]{2,18})""")
    private val trailingAuthorRegex = Regex("""(?:\s*[-—_]\s*)([\u4e00-\u9fa5A-Za-z][\u4e00-\u9fa5A-Za-z0-9_]{1,12})$""")
    private val trailingParenAuthorRegex = Regex("""[（(]([\u4e00-\u9fa5A-Za-z]{2,10})[）)](?:\s*\(\d+\))?$""")
    private val hashtagRegex = Regex("""#([\u4e00-\u9fa5A-Za-z0-9_]{2,16})""")
    private val bracketRegex = Regex("""(?:\[([^\]\r\n]{1,32})\]|【([^】\r\n]{1,32})】|（([^）\r\n]{1,32})）|\(([^)\r\n]{1,32})\)|「([^」\r\n]{1,32})」)""")
    private val artistSplitRegex = Regex("""[;；/|、]+""")
    private val pureNumberOrCodeRegex = Regex("""(?i)^(?:\d{1,10}|track\s*\d+|tr\d+|cd\s*\d+|disc\s*\d+|vol\.?\s*\d+|part\s*\d+|ch\s*\d+|ep\s*\d+|no\.?\s*\d+|mp3|wav|flac|m4a|aac|ogg|opus|wma|ape|alac|mp4|mkv|webm|mov|\d+kbps|\d+k|\d+min|\d+bit|44\.?1khz|48khz|96khz|192khz|\d{4}[-._/]\d{1,2}[-._/]\d{1,2}|\d{6,10})$""")
    private val spamAuthorRegex = Regex("""(?i)(?:^tg@|@|https?://|\.com|\.xyz|\.org|\.net|asmr|基佬中心|浮音|浮力|浅墨|吃瓜|视频播放器|dplayer|missav|51视频|hanime|extracteddir|quark|clouddrive|ringtone|cloudmusic)""")

    private val knownCreators = listOf(
        "摇摇星光", "江夫人", "井上鸢御", "雪音", "大宝", "伊达洌子", "迪莎拉Dechala",
        "身本望欲", "一色雨", "小野猫", "Nice奶思", "日南", "Canan", "金克丝",
        "Nana_taipei", "Voulezj", "SweetieFox", "Miuzxc", "jindayul", "Grace"
    )

    private val javPrefixToStudio: Map<String, String> = mapOf(
        "SONE" to "S1",
        "SSIS" to "S1",
        "SSNI" to "S1",
        "SNIS" to "S1",
        "STARS" to "SOD",
        "START" to "SOD",
        "SDDE" to "SOD",
        "SDNM" to "SOD",
        "SDMF" to "SOD",
        "SDAB" to "SOD",
        "MIAB" to "MOODYZ",
        "MIAA" to "MOODYZ",
        "MIDE" to "MOODYZ",
        "MIDV" to "MOODYZ",
        "MIFD" to "MOODYZ",
        "MIMK" to "MOODYZ",
        "LULU" to "LUNATICS",
        "MEYD" to "溜池ゴロー",
        "MDYD" to "溜池ゴロー",
        "DLDSS" to "DAHLIA",
        "CJOD" to "痴女ヘブン",
        "CJOB" to "痴女ヘブン",
        "HND" to "本中",
        "HNDS" to "本中",
        "HMN" to "本中",
        "DASS" to "DAS!",
        "DASD" to "DAS!",
        "DVAJ" to "ALICE JAPAN",
        "DV" to "ALICE JAPAN",
        "PRED" to "PREMIUM",
        "PRTD" to "PREMIUM",
        "EBWH" to "E-BODY",
        "EBOD" to "E-BODY",
        "EYAN" to "E-BODY",
        "NGOD" to "JET映像",
        "NDRA" to "JET映像",
        "MRHP" to "Madonna",
        "JUQ" to "Madonna",
        "JUR" to "Madonna",
        "JUL" to "Madonna",
        "JUY" to "Madonna",
        "ROE" to "Madonna",
        "IPX" to "IdeaPocket",
        "IPZZ" to "IdeaPocket",
        "IPZ" to "IdeaPocket",
        "ABP" to "Prestige",
        "ABW" to "Prestige",
        "ABF" to "Prestige",
        "FSDSS" to "FALENO",
        "CAWD" to "kawaii*",
        "WAAA" to "WANZ",
        "WANZ" to "WANZ",
        "PPPE" to "OPPAI",
        "PPPD" to "OPPAI",
        "MVSD" to "MVP",
        "VENX" to "VENUS",
        "VENU" to "VENUS",
        "ATID" to "Attackers",
        "ADN" to "Attackers",
        "RBK" to "Attackers",
        "SHKD" to "Attackers",
        "RBD" to "Attackers",
        "MILK" to "MILK",
        "SMOK" to "SMOK",
        "HALT" to "HALT",
        "VRTM" to "VRTM",
        "KYMI" to "KYMI"
    )

    private val actressRules: List<Pair<String, List<String>>> = listOf(
        "凪光" to listOf("凪光", "凪ひかる", "有栖花绯", "有栖花あか", "汐世"),
        "三上悠亚" to listOf("三上悠亚", "三上悠亜"),
        "河北彩伽" to listOf("河北彩伽", "河北彩花"),
        "深田咏美" to listOf("深田咏美", "深田えいみ"),
        "新有菜" to listOf("新有菜", "桥本有菜", "橋本ありな"),
        "相泽南" to listOf("相泽南", "相沢みなみ"),
        "桃乃木香奈" to listOf("桃乃木香奈", "桃乃木かな"),
        "明里紬" to listOf("明里紬", "明里つむぎ"),
        "枫富爱" to listOf("枫富爱", "楓ふうあ"),
        "枫可怜" to listOf("枫可怜", "楓カレン", "田中柠檬", "田中レモン"),
        "伊藤舞雪" to listOf("伊藤舞雪"),
        "樱空桃" to listOf("樱空桃", "桜空もも"),
        "山岸あや花" to listOf("山岸逢花", "山岸あや花"),
        "美谷朱音" to listOf("美谷朱音", "美谷朱里"),
        "筱田优" to listOf("筱田优", "篠田ゆう"),
        "波多野结衣" to listOf("波多野结衣"),
        "森泽佳奈" to listOf("森泽佳奈", "森沢かな"),
        "葵司" to listOf("葵司", "葵つかさ"),
        "凉森玲梦" to listOf("凉森玲梦", "涼森れむ"),
        "七泽美亚" to listOf("七泽美亚", "七沢みあ"),
        "小宵虎南" to listOf("小宵虎南", "小宵こなん"),
        "石川澪" to listOf("石川澪"),
        "八木奈奈" to listOf("八木奈奈", "八木奈々"),
        "天使萌" to listOf("天使萌", "天使もえ"),
        "弥生美月" to listOf("弥生美月", "弥生みづき"),
        "松本一香" to listOf("松本一香", "松本いちか"),
        "木下日葵" to listOf("木下日葵", "木下ひまり"),
        "神宫寺奈绪" to listOf("神宫寺奈绪", "神宮寺ナオ"),
        "北条麻妃" to listOf("北条麻妃"),
        "水户香奈" to listOf("水户香奈", "水戸かな"),
        "白石茉莉奈" to listOf("白石茉莉奈"),
        "希岛爱理" to listOf("希岛爱理", "希島あいり"),
        "JULIA" to listOf("julia"),
        "安斋拉拉" to listOf("安斋拉拉", "安齋らら", "宇都宫紫苑", "rion"),
        "梦乃爱华" to listOf("梦乃爱华", "夢乃あいか"),
        "奥田咲" to listOf("奥田咲"),
        "小岛南" to listOf("小岛南", "小島みなみ"),
        "小野六花" to listOf("小野六花"),
        "本庄铃" to listOf("本庄铃", "本庄鈴"),
        "小仓由菜" to listOf("小仓由菜", "小倉由菜"),
        "纱仓真菜" to listOf("纱仓真菜", "紗倉まな"),
        "仓本堇" to listOf("仓本堇", "倉本すみれ"),
        "沙月芽衣" to listOf("沙月芽衣", "沙月恵奈"),
        "黑川堇" to listOf("黑川堇", "黒川すみれ"),
        "大槻响" to listOf("大槻响", "大槻ひびき"),
        "美园和花" to listOf("美园和花", "美園和花"),
        "田中宁宁" to listOf("田中宁宁", "田中ねね"),
        "佐山爱" to listOf("佐山爱", "佐山愛"),
        "吉根柚莉爱" to listOf("吉根柚莉爱", "吉根ゆりあ"),
        "水川堇" to listOf("水川堇", "水川スミレ"),
        "藤森里穗" to listOf("藤森里穗", "藤森里穂"),
        "天海翼" to listOf("天海翼", "天海つばさ"),
        "田野忧" to listOf("田野忧", "田野憂"),
        "濑户环奈" to listOf("濑户环奈", "瀬戸環奈"),
        "神木丽" to listOf("神木丽", "神木麗"),
        "新村明里" to listOf("新村明里", "新村あかり"),
        "木下凛凛子" to listOf("木下凛凛子", "木下凛々子"),
        "白峰美羽" to listOf("白峰美羽", "白峰ミウ"),
        "美乃雀" to listOf("美乃雀", "美乃すずめ"),
        "未步奈奈" to listOf("未步奈奈", "未歩なな"),
        "黑岛玲衣" to listOf("黑岛玲衣", "黒島玲衣"),
        "五条恋" to listOf("五条恋"),
        "陈敏" to listOf("陈敏")
    )

    private val actressByCanonicalLower: Map<String, String> =
        actressRules.associate { (canonical, _) -> canonical.lowercase(Locale.ROOT) to canonical }

    private val studioCanonicalSet: Set<String> = javPrefixToStudio.values.toSet()

    private val studioByLower: Map<String, String> =
        studioCanonicalSet.associateBy { it.lowercase(Locale.ROOT) }

    private val ignoredAuthorTokens = setOf(
        "", "/", "music", "audio", "video", "camera", "dcim", "download", "downloads", "recordings", "documents",
        "internal", "storage", "emulated", "0", "primary", "音频", "视频", "内部存储", "下载", "未知",
        "音乐", "语音", "音声", "收藏", "合集", "mp3", "wav", "flac", "se", "bgm", "无se", "有se",
        "track", "tracks", "disc1", "disc2", "cd1", "cd2", "bonus", "extra", "中文", "汉化",
        "中字", "字幕", "无损", "高音质", "完整版", "未删减", "步兵", "无修", "纯享", "纯人声",
        "r18", "r-18", "18+", "nsfw", "asmr", "dlsite", "自购", "自购分享", "汉化组", "中文音声", "日语音声",
        "record", "dj", "weixin", "pictures", "h265", "h264", "m3u8", "apollotmp", "带掏耳", "不带掏耳",
        "第一部", "第二部", "第三部", "第四部", "第五部", "上", "下", "完结", "完整", "特典", "舰长"
    )

    private val noiseGroupSuffixes = listOf(
        "汉化组", "汉化", "字幕组", "压制", "自购", "分享", "合集", "整理", "备份", "分卷",
        "视频", "吃瓜网", "播放器", "频道", "中心"
    )

    private val traditionalToSimplified = mapOf(
        '乾' to '干', '騷' to '骚', '調' to '调', '絲' to '丝', '襪' to '袜',
        '裏' to '里', '動' to '动', '漫' to '漫', '種' to '种', '愛' to '爱',
        '墮' to '堕', '惡' to '恶', '語' to '语', '責' to '责', '絕' to '绝',
        '頂' to '顶', '臉' to '脸', '戲' to '戏', '師' to '师', '親' to '亲',
        '濕' to '湿', '誘' to '诱', '壓' to '压', '強' to '强', '姦' to '奸',
        '亂' to '乱', '雙' to '双', '聲' to '声', '聽' to '听', '體' to '体',
        '無' to '无', '純' to '纯', '與' to '与', '為' to '为', '從' to '从',
        '開' to '开', '關' to '关', '點' to '点', '這' to '这', '讓' to '让',
        '給' to '给', '對' to '对', '學' to '学', '長' to '长', '門' to '门',
        '間' to '间', '時' to '时', '後' to '后', '頭' to '头', '腳' to '脚'
    )

    /**
     * Fine-grained DLsite / CN-ASMR / R18-video taxonomy across PLAY / PERSONA / THEME / VIDEO_TYPE.
     */
    internal val taxonomyRules: List<TaxonomyRule> = listOf(
        // ==================== PLAY (玩法 / 听感) ====================
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "耳舐",
            listOf("耳舐", "舔耳", "耳舐め", "耳なめ", "舌舔", "湿舔", "舔耳朵", "舔舐", "ear licking", "耳奥", "耳边侍奉")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "口腔音",
            listOf("口腔音", "口腔", "亲亲", "亲吻", "口水", "湿润", "吸吮", "口舌", "舌吻")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "掏耳捂耳",
            listOf("掏耳", "采耳", "耳かき", "耳搔", "棉签", "梵天", "捂耳朵", "捂耳", "鹅毛棒", "芦荟胶", "敲击指甲", "丝袜摩擦", "ear cleaning")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "耳语喘息",
            listOf("耳语", "低语", "吐息", "喘息", "娇喘", "淫语", "淫語", "ささやき", "囁き", "喘ぎ", "耳边低语", "whisper")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "口交侍奉",
            listOf("口交", "口爆", "口活", "深喉", "侍奉", "奉仕", "口内", "含吮", "口乳", "乳交", "奶子", "肉棒", "肉偿", "上门服务", "特殊服务", "フェラ", "イラマ", "パイズリ", "手交", "手コキ", "blowjob")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "自慰实录",
            listOf("自慰", "自卫", "zw", "实录", "喷水", "白浆", "淫水", "大秀", "手冲", "露点")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "榨精",
            listOf("榨精", "榨干", "榨取", "搾精", "連続射精", "连射", "射精管理", "榨汁", "潮吹", "潮吹き")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "寸止",
            listOf("寸止", "寸止め", "忍耐", "焦らし", "憋精", "延射", "我慢", "忍精", "edging")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "言语羞辱",
            listOf("言语羞辱", "羞辱", "骂倒", "言葉責め", "淫語責め", "嘲讽", "挑衅", "轻蔑", "杂鱼", "ざぁこ", "ざこ", "屈辱", "贬低", "辱骂", "死变态", "lsp", "调戏")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "节奏引导",
            listOf("节奏引导", "撸管引导", "射精引导", "倒计时", "オナサポ", "カウントダウン", "自慰辅助", "导冲", "手冲问答", "指导使用", "色气诱导", "joi")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "催眠暗示",
            listOf("催眠", "洗脑", "暗示", "催眠音声", "脳イキ", "メスイキ", "雌堕", "精神控制", "トランス", "hypnosis")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "足部丝袜",
            listOf("足交", "足控", "足コキ", "黑丝", "白丝", "丝袜", "踩踏", "脚交", "玉足", "美脚", "パンスト", "足責め", "旗袍", "情趣内衣", "婚纱", "footjob")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "乳首挑逗",
            listOf("乳首", "乳头", "乳首責め", "玩弄乳头", "乳首开发", "敏感乳首", "爆乳", "k罩杯")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "调教支配",
            listOf("调教", "支配", "束缚", "拘束", "项圈", "训诫", "陵辱", "責め", "捆绑", "打屁股", "母狗", "便器", "粗暴", "爆操", "操干", "控制欲", "bdsm")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "骑乘逆推",
            listOf("骑乘", "骑乘位", "逆推", "逆强", "逆レ", "逆レイプ", "推倒", "女上位", "跨坐", "騎乗位", "勾引", "诱惑")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "中出内射",
            listOf("中出", "内射", "生中", "中出し", "无套", "受孕", "妊娠", "孕ませ", "颜射", "弄到妈妈脸上", "三洞", "插py", "开苞")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "连续高潮",
            listOf("连续高潮", "高潮", "高潮脸", "绝顶", "絶頂", "連続絶頂", "阿黑颜", "アヘ顔", "失神", "痉挛", "イキまくり")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "道具play",
            listOf("道具", "跳蛋", "按摩棒", "飞机杯", "震动棒", "筋膜枪", "木珠", "バイブ", "電マ", "ローター", "玩具", "假阳具", "假肉棒", "remote_control")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "双人夹击",
            listOf("双人", "夹击", "左右声道", "両耳", "両耳責め", "ダブル", "姐妹夹击", "左右夹击", "双耳同时", "魅魔姐妹")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PLAY, "双声道",
            listOf("双声道", "立体声", "バイノーラル", "binaural", "人头麦", "ku100", "3d环绕", "立体环绕")
        ),

        // ==================== PERSONA (人设 / 关系) ====================
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "妈妈/母亲",
            listOf("妈妈", "母亲", "后妈", "继母", "淫母", "美母", "岳母", "小妈", "母子", "好儿子", "ママ", "母親", "母女")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "人妻/太太",
            listOf("人妻", "妻子", "太太", "房东太太", "老板娘", "少妇", "已婚", "奥さん", "新婚妻", "别人的妻子", "美妇", "婚纱")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "阿姨/熟女",
            listOf("熟女", "阿姨", "伯母", "舅妈", "妈妈的闺蜜", "未亡人", "milf")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "御姐/姐姐",
            listOf("御姐", "大姐姐", "姐姐", "大姐", "义姐", "姐系", "姐弟", "邻家", "お姉さん", "年上姐姐")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "妹妹",
            listOf("妹妹", "义妹", "实妹", "妹系", "年下", "実妹", "義妹")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "雌小鬼",
            listOf("雌小鬼", "小恶魔", "メスガキ", "小悪魔", "嚣张萝莉", "杂鱼控")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "病娇",
            listOf("病娇", "黑化", "占有欲", "ヤンデレ", "偏执", "狂爱")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "傲娇",
            listOf("傲娇", "ツンデレ", "口嫌体正直", "傲慢", "高傲")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "反差/痴女",
            listOf("反差", "痴女", "荡妇", "骚货", "淫乱", "淫荡", "风骚", "骚技师", "色气", "涩气", "欲求未满", "欲求不满", "発情", "发情", "ビッチ")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "女仆",
            listOf("女仆", "女仆长", "侍女", "メイド", "女佣", "ご主人様")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "魅魔",
            listOf("魅魔", "𩲙魔", "サキュバス", "恶魔娘", "魔物娘", "succubus", "梦魔")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "猫娘兽耳",
            listOf("猫娘", "猫神", "狐娘", "兔女郎", "兽耳", "犬娘", "ケモミミ", "バニー", "狐狸精", "猫耳")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "老师/主任",
            listOf("老师", "女教师", "教师", "班主任", "年级主任", "家庭教师", "女老师", "先生", "导师")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "学姐学妹",
            listOf("学姐", "学妹", "先辈", "后辈", "先輩", "後輩", "女大学生", "女学生", "青梅竹马", "幼馴染", "幼驯染")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "职场OL",
            listOf("女上司", "女社长", "秘书", "ol", "白领", "女同事", "职场女性", "安慰下属", "女上司与下属", "搜查官")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "护士医生",
            listOf("护士", "医生", "女医生", "诊察", "医院", "白大衣", "心理咨询师", "ナース", "看護")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "修女圣女",
            listOf("修女", "圣女", "巫女", "シスター", "女骑士", "公主", "女爵")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "仙子师尊",
            listOf("仙子", "师尊", "仙师", "炉鼎", "精灵")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "辣妹",
            listOf("辣妹", "ギャル", "地雷系", "太妹", "不良少女", "援交")
        ),
        TaxonomyRule(
            PreferenceTagDimension.PERSONA, "青涩少女",
            listOf("少女", "jk", "制服", "处女", "ロリ", "萝莉")
        ),

        // ==================== THEME (题材 / 倾向) ====================
        TaxonomyRule(
            PreferenceTagDimension.THEME, "NTR背德",
            listOf("ntr", "寝取", "寝取られ", "寝取り", "绿帽", "背德", "出轨", "偷情", "情夫", "肉偿", "一日交易", "浮気", "禁忌", "不伦", "不倫", "领导的太太", "教练")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "家庭禁忌",
            listOf("母子", "姐弟", "岳母", "女婿", "后妈", "继母", "舅妈", "伯母", "小妈", "家庭模拟", "妈妈的闺蜜", "女朋友的妈妈", "同学的妈妈", "好儿子", "母女")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "纯爱向",
            listOf("纯爱", "純愛", "新婚", "夫妻", "结婚", "爱你的妻子", "いちゃラブ")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "强制胁迫",
            listOf("强制", "强迫", "胁迫", "威胁", "把柄", "弱点", "强奸", "强x", "qj", "輪姦", "轮奸", "侵犯", "偷袭", "被关起来", "被摘下戒指")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "后宫多人",
            listOf("后宫", "多人", "3p", "4p", "乱交", "ハーレム", "姐妹丼", "母女丼", "双飞", "群p")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "实用向",
            listOf("实用向", "实用", "抜き", "拔作", "纯h", "纯肉", "ノンストップ", "无剧情", "纯口腔音", "无人声")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "剧情向",
            listOf("剧情向", "剧情", "台本", "音声剧", "ドラマ", "故事向", "课堂内容", "房租", "圣诞礼物", "隐藏秘密", "安慰下属", "彻夜狂欢", "履行契约", "纪念日")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "SM主奴",
            listOf("sm", "s向", "m向", "抖s", "抖m", "ドs", "ドm", "女王", "主奴", "奴隶", "主从", "女攻", "母狗", "便器")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "角色扮演",
            listOf("角色扮演", "扮演", "第一人称", "情景剧", "roleplay", "rp", "cos", "模拟", "考验")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "场景/公共",
            listOf("露出", "野外", "公共场合", "羞耻", "偷听", "隔墙", "超市", "商场", "卫生间", "驾驶座", "温泉", "厨房", "教室", "健身房", "便利店", "办公室", "电车")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "睡眠奸/媚药",
            listOf("睡奸", "睡眠奸", "昏睡", "下药", "催情", "媚药", "媚薬", "春药", "发情药", "迷奸", "醉酒")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "奇幻异世界",
            listOf("异世界", "魔法", "魔王", "触手", "ファンタジー", "精霊", "精灵", "仙子", "师尊", "仙师", "魅魔", "召唤")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "性转/扶她",
            listOf("性转", "ts", "娘化", "伪娘", "男娘", "ふたなり", "扶她", "扶他", "女装", "tsf")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "密室监禁",
            listOf("监禁", "密室", "囚禁", "地下室", "逃不掉", "软禁", "被关起来")
        ),
        TaxonomyRule(
            PreferenceTagDimension.THEME, "催眠恶堕",
            listOf("恶堕", "悪堕ち", "堕落", "沉沦", "洗礼", "沦陷", "征服", "常识改变", "常識改変", "調教堕ち", "炉鼎")
        ),

        // ==================== VIDEO_TYPE (视频分类) ====================
        TaxonomyRule(
            PreferenceTagDimension.VIDEO_TYPE, "ASMR视频",
            listOf("asmr", "会限", "日南", "canan", "金克丝", "手冲问答", "nice奶思", "雨教皇", "一色雨"),
            videoOnly = true
        ),
        TaxonomyRule(
            PreferenceTagDimension.VIDEO_TYPE, "福利姬/网红",
            listOf("onlyfans", "51视频", "51吃瓜", "网红", "网黄", "福利", "大秀", "nana_taipei", "voulezj", "sweetiefox", "miuzxc", "jindayul", "妖精视频", "情趣内衣"),
            videoOnly = true
        ),
        TaxonomyRule(
            PreferenceTagDimension.VIDEO_TYPE, "里番/动画",
            listOf("hanime", "里番", "h动漫", "zzz", "3d动画"),
            videoOnly = true
        )
    )

    private val asciiLettersOnlyRegex = Regex("""^[a-z]+$""")
    private val asciiAlnumRegex = Regex("""^[a-z0-9_+]+$""")
    private val leadingAsciiRegex = Regex("""^[a-z0-9]""")

    private val compiledRules: List<CompiledRule> = taxonomyRules.map { rule ->
        val matchers = rule.synonyms.map { syn ->
            val lower = normalizeText(syn)
            when {
                // Pure ASCII letters (ntr, zw, qj, ol, sm, ts, rp, cos, jk, lsp): use LETTER boundaries so NTR21min / 一边zw match!
                asciiLettersOnlyRegex.matches(lower) -> {
                    val escaped = Regex.escape(lower)
                    SynonymMatcher.BoundedRegex(Regex("""(?<![a-z])$escaped(?![a-z])"""))
                }
                asciiAlnumRegex.matches(lower) -> {
                    val escaped = Regex.escape(lower)
                    SynonymMatcher.BoundedRegex(Regex("""(?<![a-z0-9])$escaped(?![a-z0-9])"""))
                }
                leadingAsciiRegex.containsMatchIn(lower) -> {
                    val escaped = Regex.escape(lower)
                    SynonymMatcher.BoundedRegex(Regex("""(?<![a-z0-9])$escaped"""))
                }
                else -> SynonymMatcher.Substring(lower)
            }
        }
        CompiledRule(rule, matchers)
    }

    private val compiledActressRules: List<Pair<String, List<SynonymMatcher>>> = actressRules.map { (canonical, aliases) ->
        canonical to aliases.map { alias ->
            val lower = normalizeText(alias)
            if (asciiLettersOnlyRegex.matches(lower)) {
                SynonymMatcher.BoundedRegex(Regex("""(?<![a-z])${Regex.escape(lower)}(?![a-z])"""))
            } else {
                SynonymMatcher.Substring(lower)
            }
        }
    }

    private val actressAliasToCanonical: Map<String, String> = buildMap {
        for ((canonical, aliases) in actressRules) {
            put(normalizeText(canonical), canonical)
            for (alias in aliases) {
                put(normalizeText(alias), canonical)
            }
        }
    }

    internal fun canonicalActressName(raw: String): String {
        val cleaned = raw.trim()
        if (cleaned.isEmpty()) return ""
        return actressAliasToCanonical[normalizeText(cleaned)] ?: cleaned
    }

    private val rulesByCanonicalLower: Map<String, TaxonomyRule> =
        taxonomyRules.associateBy { it.canonical.lowercase(Locale.ROOT) }

    const val CURRENT_AUTO_TAG_VERSION: Int = 4

    val managedAutoTags: Set<String> = buildSet {
        taxonomyRules.forEach { add(it.canonical) }
        studioCanonicalSet.forEach { add(it) }
        actressRules.forEach { add(it.first) }
        add("日本AV")
        add("中文字幕")
        add("普通音乐")
        add("收藏视频")
        add("剧情音声")
        add("音频")
    }

    internal fun normalizeText(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch == '♡' || ch == '❤' || ch == '♥' || ch == '·') continue
            val mapped = traditionalToSimplified[ch] ?: ch
            sb.append(mapped.lowercaseChar())
        }
        return sb.toString()
    }

    private fun isPlainMusicOrRingtone(item: LocalMediaItem): Boolean {
        val pathLower = item.folderPath.lowercase(Locale.ROOT)
        val titleLower = item.title.lowercase(Locale.ROOT)
        return pathLower.contains("cloudmusic") ||
            pathLower.contains("ringtone") ||
            titleLower.startsWith("nm_ringtone_") ||
            titleLower.contains("80s remix")
    }

    private data class JavMatch(val prefix: String, val fullCode: String, val hasChineseSub: Boolean)

    private fun detectJavCode(text: String): JavMatch? {
        for (match in javCodeRegex.findAll(text)) {
            val prefix = match.groupValues[1].uppercase(Locale.ROOT)
            if (prefix.lowercase(Locale.ROOT) in javNonCodePrefixes) continue
            val digits = match.groupValues[2]
            val sub = match.groupValues[3]
            return JavMatch(
                prefix = prefix,
                fullCode = "$prefix-$digits",
                hasChineseSub = sub.isNotEmpty()
            )
        }
        return null
    }

    fun extractJavCodeForMedia(item: LocalMediaItem, fileName: String? = null): String? {
        if (item.kind != MediaKind.VIDEO) return null
        return detectJavCode(listOfNotNull(fileName, item.title).joinToString(" "))?.fullCode
    }

    /**
     * Computes clean, concise auto-tags for any audio or video item, guaranteeing at least 1 honest tag.
     */
    fun computeAutoTagsForItem(
        item: LocalMediaItem,
        fileName: String? = null,
        customKeywords: List<String> = emptyList(),
        blockedKeywords: Set<String> = emptySet(),
        javMetadataByCode: Map<String, JavVideoMetadata> = emptyMap()
    ): List<String> {
        val blockedLower = blockedKeywords.mapTo(hashSetOf()) { it.trim().lowercase(Locale.ROOT) }
        val feat = extractFeatures(
            item = item,
            canonicalUri = item.uri,
            fileName = fileName,
            manualTags = emptyList(),
            customKeywords = customKeywords,
            blockedLower = blockedLower,
            javMetadataByCode = javMetadataByCode
        )
        val ordered = buildList {
            for (dim in listOf(
                PreferenceTagDimension.VIDEO_TYPE,
                PreferenceTagDimension.STUDIO,
                PreferenceTagDimension.ACTRESS,
                PreferenceTagDimension.PLAY,
                PreferenceTagDimension.PERSONA,
                PreferenceTagDimension.THEME,
                PreferenceTagDimension.CUSTOM
            )) {
                feat.tagsByDimension[dim].orEmpty().forEach { tag ->
                    if (tag !in this) add(tag)
                }
            }
        }
        if (ordered.isNotEmpty()) return ordered.take(6)

        val fallback = when {
            isPlainMusicOrRingtone(item) -> "普通音乐"
            item.kind == MediaKind.VIDEO -> "收藏视频"
            feat.authorOrSeries != null || item.isWebDav -> "剧情音声"
            else -> "音频"
        }
        return if (fallback.lowercase(Locale.ROOT) in blockedLower) emptyList() else listOf(fallback)
    }

    fun buildDashboard(
        audioItems: List<LocalMediaItem>,
        statsByUri: Map<String, MediaStat>,
        aliases: Map<String, String> = emptyMap(),
        favoriteUris: Set<String> = emptySet(),
        tagsByUri: Map<String, List<String>> = emptyMap(),
        playlists: List<Playlist> = emptyList(),
        excludedUris: Set<String> = emptySet(),
        excludedFolders: Set<String> = emptySet(),
        folderMembers: Map<String, Set<String>> = emptyMap(),
        audioFileNames: Map<String, String> = emptyMap(),
        customKeywords: List<String> = emptyList(),
        blockedKeywords: Set<String> = emptySet(),
        javMetadataByCode: Map<String, JavVideoMetadata> = emptyMap(),
        scope: StatsMediaScope = StatsMediaScope.AUDIO,
        activeTagFilters: Map<PreferenceTagDimension, String> = emptyMap(),
        activeAuthorFilter: String? = null,
        activeDurationFilter: StatsDurationBucket? = null,
        similarRefreshSeed: Int = 0,
        unlistenedRefreshSeed: Int = 0,
        similarLimit: Int = 5,
        unlistenedLimit: Int = 5,
        topListenedLimit: Int = 10
    ): AudioDashboard {
        fun canonical(uri: String): String = aliases[uri] ?: uri
        val normalizedBlocked = blockedKeywords.mapTo(hashSetOf()) { it.trim().lowercase(Locale.ROOT) }
        val normalizedCustom = customKeywords.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase(Locale.ROOT) }

        val scopedItems = audioItems
            .asSequence()
            .filter { item ->
                when (scope) {
                    StatsMediaScope.AUDIO -> item.kind == MediaKind.AUDIO
                    StatsMediaScope.VIDEO -> item.kind == MediaKind.VIDEO
                    StatsMediaScope.ALL -> true
                }
            }
            .distinctBy { canonical(it.uri) }
            .toList()

        val statFor: (String) -> MediaStat? = { uri -> statsByUri[canonical(uri)] }
        val canonicalFavorites = favoriteUris.mapTo(hashSetOf(), ::canonical)
        val canonicalExcludedUris = excludedUris.mapTo(hashSetOf(), ::canonical)
        val excludedMembers = excludedFolders.flatMap { folderMembers[it].orEmpty() }.mapTo(hashSetOf(), ::canonical)

        fun isExcluded(item: LocalMediaItem): Boolean {
            val cUri = canonical(item.uri)
            return cUri in canonicalExcludedUris ||
                cUri in excludedMembers ||
                (item.folderPath.isNotBlank() && item.folderPath in excludedFolders)
        }

        val featuresList = scopedItems.map { item ->
            extractFeatures(
                item = item,
                canonicalUri = canonical(item.uri),
                fileName = audioFileNames[item.uri],
                manualTags = tagsByUri[canonical(item.uri)].orEmpty(),
                customKeywords = normalizedCustom,
                blockedLower = normalizedBlocked,
                javMetadataByCode = javMetadataByCode
            )
        }

        val playlistsByUri = mutableMapOf<String, MutableSet<String>>()
        for (playlist in playlists) {
            for (rawUri in playlist.mediaUris) {
                val cUri = canonical(rawUri)
                playlistsByUri.getOrPut(cUri) { hashSetOf() }.add(playlist.id)
            }
        }

        var listenedCount = 0
        var totalPlays = 0L
        var totalListenMs = 0L
        for (feat in featuresList) {
            val st = statFor(feat.canonicalUri)
            val plays = st?.totalPlayCount ?: 0
            val listenMs = st?.totalListenMs ?: 0L
            if (plays > 0 || listenMs > 0L) listenedCount++
            totalPlays += plays.toLong()
            totalListenMs += listenMs
        }

        val affinityByUri = HashMap<String, Double>(featuresList.size)
        for (feat in featuresList) {
            val st = statFor(feat.canonicalUri)
            val plays = st?.totalPlayCount ?: 0
            val listenMins = (st?.totalListenMs ?: 0L) / 60_000.0
            val isFav = feat.canonicalUri in canonicalFavorites
            val score = plays * 2.2 + ln(1.0 + listenMins) * 1.8 + if (isFav) 5.0 else 0.0
            if (score > 0.0) affinityByUri[feat.canonicalUri] = score
        }

        val tagAffinityByDim = PreferenceTagDimension.entries.associateWith { linkedMapOf<String, Double>() }
        val tagCountsByDim = PreferenceTagDimension.entries.associateWith { linkedMapOf<String, Int>() }
        val tagUnlistenedByDim = PreferenceTagDimension.entries.associateWith { linkedMapOf<String, Int>() }
        val globalTagAffinity = linkedMapOf<String, Double>()
        val globalTagCounts = linkedMapOf<String, Int>()

        val authorAffinity = linkedMapOf<String, Double>()
        val authorCounts = linkedMapOf<String, Int>()
        val authorUnlistened = linkedMapOf<String, Int>()
        val workGroupAffinity = linkedMapOf<String, Double>()
        val playlistAffinity = linkedMapOf<String, Double>()
        val bucketAffinity = IntArray(4)

        for (feat in featuresList) {
            val st = statFor(feat.canonicalUri)
            val unlistened = (st?.totalPlayCount ?: 0) == 0 && (st?.totalListenMs ?: 0L) == 0L
            val aff = affinityByUri[feat.canonicalUri] ?: 0.0

            for ((dim, tags) in feat.tagsByDimension) {
                val dimAff = tagAffinityByDim.getValue(dim)
                val dimCnt = tagCountsByDim.getValue(dim)
                val dimUnl = tagUnlistenedByDim.getValue(dim)
                for (tag in tags) {
                    dimCnt[tag] = (dimCnt[tag] ?: 0) + 1
                    globalTagCounts[tag] = (globalTagCounts[tag] ?: 0) + 1
                    if (unlistened) dimUnl[tag] = (dimUnl[tag] ?: 0) + 1
                    if (aff > 0.0) {
                        dimAff[tag] = (dimAff[tag] ?: 0.0) + aff
                        globalTagAffinity[tag] = (globalTagAffinity[tag] ?: 0.0) + aff
                    }
                }
            }

            feat.authorOrSeries?.let { author ->
                authorCounts[author] = (authorCounts[author] ?: 0) + 1
                if (unlistened) authorUnlistened[author] = (authorUnlistened[author] ?: 0) + 1
                if (aff > 0.0) authorAffinity[author] = (authorAffinity[author] ?: 0.0) + aff
            }
            if (aff > 0.0) {
                feat.workGroupKey?.let { key ->
                    workGroupAffinity[key] = (workGroupAffinity[key] ?: 0.0) + aff
                }
                playlistsByUri[feat.canonicalUri]?.forEach { pid ->
                    playlistAffinity[pid] = (playlistAffinity[pid] ?: 0.0) + aff
                }
                if (feat.durationBucket in bucketAffinity.indices) {
                    bucketAffinity[feat.durationBucket] += aff.toInt().coerceAtLeast(1)
                }
            }
        }

        val allowedDimensions = when (scope) {
            StatsMediaScope.AUDIO -> setOf(
                PreferenceTagDimension.PLAY,
                PreferenceTagDimension.PERSONA,
                PreferenceTagDimension.THEME,
                PreferenceTagDimension.CUSTOM
            )
            StatsMediaScope.VIDEO, StatsMediaScope.ALL -> PreferenceTagDimension.entries.toSet()
        }

        val durationCounts = linkedMapOf<StatsDurationBucket, Int>()
        if (scope == StatsMediaScope.VIDEO) {
            for (bucket in StatsDurationBucket.entries) {
                val c = featuresList.count { bucket.matches(it.item.durationMs) }
                if (c > 0) durationCounts[bucket] = c
            }
        }

        val topTagsByDimension = linkedMapOf<PreferenceTagDimension, List<PreferenceFacet>>()
        for (dim in PreferenceTagDimension.entries) {
            if (dim !in allowedDimensions) continue
            val counts = tagCountsByDim.getValue(dim)
            if (counts.isEmpty()) continue
            val affs = tagAffinityByDim.getValue(dim)
            val unls = tagUnlistenedByDim.getValue(dim)
            val ordered = counts.keys.sortedWith(
                compareByDescending<String> { affs[it] ?: 0.0 }
                    .thenByDescending { counts[it] ?: 0 }
                    .thenBy { it }
            ).map { label ->
                PreferenceFacet(
                    label = label,
                    dimension = dim,
                    score = affs[label] ?: (counts[label]?.toDouble() ?: 0.0),
                    audioCount = counts[label] ?: 0,
                    unlistenedCount = unls[label] ?: 0
                )
            }
            if (ordered.isNotEmpty()) topTagsByDimension[dim] = ordered
        }

        val topAuthors = authorCounts.keys.sortedWith(
            compareByDescending<String> { authorAffinity[it] ?: 0.0 }
                .thenByDescending { authorCounts[it] ?: 0 }
                .thenBy { it }
        ).take(15).map { label ->
            PreferenceFacet(
                label = label,
                dimension = null,
                score = authorAffinity[label] ?: (authorCounts[label]?.toDouble() ?: 0.0),
                audioCount = authorCounts[label] ?: 0,
                unlistenedCount = authorUnlistened[label] ?: 0
            )
        }

        val detectedTags = globalTagCounts.entries
            .filter { (tag, _) ->
                topTagsByDimension.values.any { facets -> facets.any { it.label == tag } }
            }
            .sortedByDescending { it.value }
            .map { it.key }
            .take(24)

        val eligibleFeatures = featuresList.filterNot { isExcluded(it.item) }
        val effectiveFilters = activeTagFilters.filterKeys { it in allowedDimensions }
        val effectiveDurationFilter = activeDurationFilter.takeIf { scope == StatsMediaScope.VIDEO }
        val hasExplicitFilter = effectiveFilters.values.any { it.isNotBlank() } ||
            !activeAuthorFilter.isNullOrBlank() ||
            effectiveDurationFilter != null

        val (similarReason, similarItems) = buildSimilarRecommendations(
            eligible = eligibleFeatures,
            statFor = statFor,
            affinityByUri = affinityByUri,
            globalTagAffinity = globalTagAffinity,
            authorAffinity = authorAffinity,
            workGroupAffinity = workGroupAffinity,
            playlistAffinity = playlistAffinity,
            playlistsByUri = playlistsByUri,
            preferredDurationBucket = bucketAffinity.indices.maxByOrNull { bucketAffinity[it] }
                ?.takeIf { bucketAffinity[it] > 0 },
            topTagsByDimension = topTagsByDimension,
            topAuthors = topAuthors,
            activeTagFilters = effectiveFilters,
            activeAuthorFilter = activeAuthorFilter,
            activeDurationFilter = effectiveDurationFilter,
            refreshSeed = similarRefreshSeed,
            limit = if (hasExplicitFilter) maxOf(similarLimit, 30) else similarLimit
        )

        val similarUris = similarItems.mapTo(hashSetOf()) { canonical(it.uri) }
        val unlistenedItems = buildUnlistenedRecommendations(
            eligible = eligibleFeatures,
            statFor = statFor,
            avoidUris = similarUris,
            refreshSeed = unlistenedRefreshSeed,
            limit = unlistenedLimit
        )

        val topListened = featuresList
            .filter { feat ->
                val st = statFor(feat.canonicalUri)
                (st?.totalPlayCount ?: 0) > 0 || (st?.totalListenMs ?: 0L) > 0L
            }
            .sortedWith(
                compareByDescending<AudioFeatures> { statFor(it.canonicalUri)?.totalPlayCount ?: 0 }
                    .thenByDescending { statFor(it.canonicalUri)?.totalListenMs ?: 0L }
                    .thenByDescending { statFor(it.canonicalUri)?.lastPlayedAtMs ?: 0L }
                    .thenBy { it.item.title.lowercase(Locale.getDefault()) }
            )
            .take(topListenedLimit)
            .map { it.item }

        return AudioDashboard(
            totalAudioCount = featuresList.size,
            listenedAudioCount = listenedCount,
            totalPlays = totalPlays,
            totalListenMs = totalListenMs,
            tagsByDimension = topTagsByDimension,
            durationCounts = durationCounts,
            topAuthors = topAuthors,
            detectedTags = detectedTags,
            similarReason = similarReason,
            similarItems = similarItems,
            unlistenedItems = unlistenedItems,
            topListened = topListened
        )
    }

    internal fun extractFeatures(
        item: LocalMediaItem,
        canonicalUri: String = item.uri,
        fileName: String? = null,
        manualTags: List<String> = emptyList(),
        customKeywords: List<String> = emptyList(),
        blockedLower: Set<String> = emptySet(),
        javMetadataByCode: Map<String, JavVideoMetadata> = emptyMap()
    ): AudioFeatures {
        val dimMap = PreferenceTagDimension.entries.associateWith { linkedSetOf<String>() }

        fun addToDimension(dimension: PreferenceTagDimension, raw: String) {
            val cleaned = raw.trim()
            if (cleaned.length < 2 || cleaned.length > 20) return
            if (cleaned.lowercase(Locale.ROOT) in blockedLower) return
            dimMap.getValue(dimension).add(cleaned)
        }

        val parentSegments = extractPathSegments(item)
        val javMatch = if (item.kind == MediaKind.VIDEO) {
            detectJavCode(listOfNotNull(fileName, item.title).joinToString(" "))
        } else null
        val javMeta = javMatch?.let { javMetadataByCode[it.fullCode] }
        val knownScrapedActressesLower = buildSet {
            javMeta?.actresses?.forEach { add(canonicalActressName(it).lowercase(Locale.ROOT)) }
        }

        val combinedParts = buildList {
            if (item.title.isNotBlank()) add(item.title)
            if (!fileName.isNullOrBlank()) add(fileName)
            if (javMeta != null && javMeta.title.isNotBlank()) add(javMeta.title)
            if (item.artist.isNotBlank()) add(item.artist)
            if (item.album.isNotBlank()) add(item.album)
            if (item.genre.isNotBlank()) add(item.genre)
            addAll(parentSegments)
        }
        val combinedRaw = combinedParts.joinToString(" ")
        val combinedNormalized = normalizeText(combinedRaw)
        val plainMusic = isPlainMusicOrRingtone(item)

        // 1. Standard taxonomy matching (skip R18 taxonomy for plain cloudmusic/ringtones unless manually tagged)
        if (!plainMusic) {
            for (compiled in compiledRules) {
                if (compiled.rule.videoOnly && item.kind != MediaKind.VIDEO) continue
                val canonical = compiled.rule.canonical
                if (canonical.lowercase(Locale.ROOT) in blockedLower) continue
                if (compiled.patterns.any { it.matches(combinedNormalized) }) {
                    dimMap.getValue(compiled.rule.dimension).add(canonical)
                }
            }

            // Video-specific structural detectors (JAV codes -> Studio + Scraped/Title Actress + Chinese sub + ASMR video)
            if (item.kind == MediaKind.VIDEO) {
                if (javMatch != null) {
                    addToDimension(PreferenceTagDimension.VIDEO_TYPE, "日本AV")
                    if (javMatch.hasChineseSub) {
                        addToDimension(PreferenceTagDimension.VIDEO_TYPE, "中文字幕")
                    }
                    val studioName = javPrefixToStudio[javMatch.prefix] ?: javMatch.prefix
                    addToDimension(PreferenceTagDimension.STUDIO, studioName)
                }
                javMeta?.actresses?.forEach { rawActress ->
                    val normalizedActress = canonicalActressName(rawActress)
                    if (normalizedActress.isNotEmpty()) {
                        addToDimension(PreferenceTagDimension.ACTRESS, normalizedActress)
                    }
                }
                if (parentSegments.any { it.contains("音声") || it.contains("ASMR", ignoreCase = true) }) {
                    addToDimension(PreferenceTagDimension.VIDEO_TYPE, "ASMR视频")
                }
                for ((canonicalActress, matchers) in compiledActressRules) {
                    if (canonicalActress.lowercase(Locale.ROOT) in blockedLower) continue
                    if (matchers.any { it.matches(combinedNormalized) }) {
                        addToDimension(PreferenceTagDimension.ACTRESS, canonicalActress)
                    }
                }
            }
        }

        // 2. Manual user tags: map to standard dimension if recognized, otherwise CUSTOM
        val genericFallbackTags = setOf("普通音乐", "收藏视频", "剧情音声", "音频")
        for (rawTag in manualTags) {
            val trimmed = rawTag.trim()
            if (trimmed.length < 2 || trimmed.length > 20) continue
            val lower = trimmed.lowercase(Locale.ROOT)
            if (lower in blockedLower) continue
            if (trimmed in genericFallbackTags) continue
            val matchedRule = findMatchingRule(trimmed)
            when {
                matchedRule != null -> {
                    if (matchedRule.canonical.lowercase(Locale.ROOT) !in blockedLower) {
                        dimMap.getValue(matchedRule.dimension).add(matchedRule.canonical)
                    }
                }
                trimmed == "日本AV" || trimmed == "中文字幕" -> addToDimension(PreferenceTagDimension.VIDEO_TYPE, trimmed)
                studioByLower[lower] != null -> addToDimension(PreferenceTagDimension.STUDIO, studioByLower.getValue(lower))
                actressByCanonicalLower[lower] != null -> addToDimension(PreferenceTagDimension.ACTRESS, actressByCanonicalLower.getValue(lower))
                lower in knownScrapedActressesLower -> addToDimension(PreferenceTagDimension.ACTRESS, canonicalActressName(trimmed))
                else -> addToDimension(PreferenceTagDimension.CUSTOM, trimmed)
            }
        }

        // 3. User custom keywords
        for (kw in customKeywords) {
            val trimmed = kw.trim()
            if (trimmed.length < 2) continue
            val lower = normalizeText(trimmed)
            if (lower in blockedLower || trimmed.lowercase(Locale.ROOT) in blockedLower) continue
            val matcher = if (asciiLettersOnlyRegex.matches(lower)) {
                SynonymMatcher.BoundedRegex(Regex("""(?<![a-z])${Regex.escape(lower)}(?![a-z])"""))
            } else if (asciiAlnumRegex.matches(lower)) {
                SynonymMatcher.BoundedRegex(Regex("""(?<![a-z0-9])${Regex.escape(lower)}(?![a-z0-9])"""))
            } else {
                SynonymMatcher.Substring(lower)
            }
            if (matcher.matches(combinedNormalized)) {
                val matchedRule = findMatchingRule(trimmed)
                if (matchedRule != null && matchedRule.canonical.lowercase(Locale.ROOT) !in blockedLower) {
                    dimMap.getValue(matchedRule.dimension).add(matchedRule.canonical)
                } else {
                    addToDimension(PreferenceTagDimension.CUSTOM, trimmed)
                }
            }
        }

        // 4. Clean Author / CV / Creator / Series extraction
        val rawAuthor = if (plainMusic) null else extractAuthorOrSeries(item, fileName, parentSegments)
        val author = rawAuthor?.takeUnless { it.lowercase(Locale.ROOT) in blockedLower }

        val workCode = workCodeRegex.find(combinedRaw)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
            ?: if (item.kind == MediaKind.VIDEO) detectJavCode(listOfNotNull(fileName, item.title).joinToString(" "))?.fullCode else null
        val workGroupKey = workCode
            ?: author?.let { "author:${it.lowercase(Locale.ROOT)}" }
            ?: item.folderPath.takeIf { it.isNotBlank() && !md5OrHexHashRegex.matches(item.folderName) }

        val durationBucket = when {
            item.durationMs <= 0L -> 0
            item.durationMs < 5 * 60_000L -> 1
            item.durationMs <= 30 * 60_000L -> 2
            else -> 3
        }

        val nonEmptyByDim = dimMap.filterValues { it.isNotEmpty() }.mapValues { it.value.toSet() }
        val allTags = nonEmptyByDim.values.flatten().toSet()

        return AudioFeatures(
            item = item,
            canonicalUri = canonicalUri,
            tagsByDimension = nonEmptyByDim,
            allTags = allTags,
            authorOrSeries = author,
            workGroupKey = workGroupKey,
            durationBucket = durationBucket
        )
    }

    private fun findMatchingRule(token: String): TaxonomyRule? {
        val lower = normalizeText(token.trim())
        rulesByCanonicalLower[token.trim().lowercase(Locale.ROOT)]?.let { return it }
        return compiledRules.firstOrNull { compiled ->
            compiled.rule.synonyms.any { normalizeText(it) == lower }
        }?.rule
    }

    private fun buildSimilarRecommendations(
        eligible: List<AudioFeatures>,
        statFor: (String) -> MediaStat?,
        affinityByUri: Map<String, Double>,
        globalTagAffinity: Map<String, Double>,
        authorAffinity: Map<String, Double>,
        workGroupAffinity: Map<String, Double>,
        playlistAffinity: Map<String, Double>,
        playlistsByUri: Map<String, Set<String>>,
        preferredDurationBucket: Int?,
        topTagsByDimension: Map<PreferenceTagDimension, List<PreferenceFacet>>,
        topAuthors: List<PreferenceFacet>,
        activeTagFilters: Map<PreferenceTagDimension, String>,
        activeAuthorFilter: String?,
        activeDurationFilter: StatsDurationBucket?,
        refreshSeed: Int,
        limit: Int
    ): Pair<String, List<LocalMediaItem>> {
        if (eligible.isEmpty()) return "暂无可推荐的内容" to emptyList()

        val cleanFilters = activeTagFilters.filterValues { it.isNotBlank() }
        val cleanAuthor = activeAuthorFilter?.trim()?.takeIf { it.isNotEmpty() }

        if (cleanFilters.isNotEmpty() || cleanAuthor != null || activeDurationFilter != null) {
            val matching = eligible.filter { feat ->
                val matchesTags = cleanFilters.all { (dim, tag) ->
                    feat.tagsByDimension[dim].orEmpty().any { it.equals(tag, ignoreCase = true) }
                }
                val matchesAuthor = cleanAuthor == null || feat.authorOrSeries.equals(cleanAuthor, ignoreCase = true)
                val matchesDuration = activeDurationFilter == null || activeDurationFilter.matches(feat.item.durationMs)
                matchesTags && matchesAuthor && matchesDuration
            }
            val filterSummary = buildList {
                PreferenceTagDimension.entries.forEach { dim -> cleanFilters[dim]?.let(::add) }
                cleanAuthor?.let(::add)
                activeDurationFilter?.let { add(it.label) }
            }.joinToString(" + ")

            val picked = pickDiversifiedBatch(
                candidates = matching,
                scoreOf = { feat ->
                    noveltyMultiplier(statFor(feat.canonicalUri)) *
                        (1.0 + feat.allTags.sumOf { globalTagAffinity[it] ?: 0.0 } * 0.05 +
                            (feat.authorOrSeries?.let { authorAffinity[it] } ?: 0.0) * 0.08)
                },
                refreshSeed = refreshSeed,
                limit = limit
            )
            val reason = if (picked.isEmpty()) {
                "暂无同时满足「$filterSummary」的内容"
            } else {
                "筛选：$filterSummary（共 ${matching.size} 项）"
            }
            return reason to picked
        }

        if (affinityByUri.isEmpty()) {
            val picked = pickDiversifiedBatch(
                candidates = eligible,
                scoreOf = { feat -> 1.0 + feat.allTags.size * 0.25 },
                refreshSeed = refreshSeed,
                limit = limit
            )
            return "多听几条后会自动学习你的偏好" to picked
        }

        val scored = eligible.mapNotNull { feat ->
            val tagScore = feat.allTags.sumOf { globalTagAffinity[it] ?: 0.0 } * 1.4
            val authorScore = (feat.authorOrSeries?.let { authorAffinity[it] } ?: 0.0) * 1.6
            val workScore = (feat.workGroupKey?.let { workGroupAffinity[it] } ?: 0.0) * 0.9
            val playlistScore = (playlistsByUri[feat.canonicalUri]?.sumOf { playlistAffinity[it] ?: 0.0 } ?: 0.0) * 1.2
            val durationBonus = if (preferredDurationBucket != null && feat.durationBucket == preferredDurationBucket) 0.4 else 0.0

            val similarity = tagScore + authorScore + workScore + playlistScore + durationBonus
            if (similarity <= 0.0) return@mapNotNull null

            val plays = statFor(feat.canonicalUri)?.totalPlayCount ?: 0
            val novelty = when {
                plays == 0 -> 2.2
                plays == 1 -> 1.3
                plays <= 3 -> 0.85
                else -> 0.45
            }
            feat to (similarity * novelty)
        }

        val pool = if (scored.isNotEmpty()) scored else eligible.map { it to noveltyMultiplier(statFor(it.canonicalUri)) }
        val picked = pickDiversifiedScoredBatch(pool, refreshSeed, limit)

        val reason = buildString {
            val highlights = buildList {
                topTagsByDimension[PreferenceTagDimension.STUDIO]?.firstOrNull()?.let { add(it.label) }
                topTagsByDimension[PreferenceTagDimension.ACTRESS]?.firstOrNull()?.let { add(it.label) }
                topTagsByDimension[PreferenceTagDimension.PLAY]?.firstOrNull()?.let { add(it.label) }
                topTagsByDimension[PreferenceTagDimension.PERSONA]?.firstOrNull()?.let { add(it.label) }
                topTagsByDimension[PreferenceTagDimension.THEME]?.firstOrNull()?.let { add(it.label) }
                if (isEmpty()) topTagsByDimension[PreferenceTagDimension.VIDEO_TYPE]?.firstOrNull()?.let { add(it.label) }
                if (isEmpty()) topAuthors.firstOrNull()?.let { add(it.label) }
            }.distinct().take(3)
            if (highlights.isNotEmpty()) {
                append("基于你偏好的")
                append(highlights.joinToString("") { "「$it」" })
            } else {
                append("基于你的收听与收藏偏好")
            }
        }
        return reason to picked
    }

    private fun buildUnlistenedRecommendations(
        eligible: List<AudioFeatures>,
        statFor: (String) -> MediaStat?,
        avoidUris: Set<String>,
        refreshSeed: Int,
        limit: Int
    ): List<LocalMediaItem> {
        if (eligible.isEmpty()) return emptyList()
        val neverListened = eligible.filter { feat ->
            val st = statFor(feat.canonicalUri)
            (st?.totalPlayCount ?: 0) == 0 && (st?.totalListenMs ?: 0L) == 0L
        }
        val basePool = if (neverListened.isNotEmpty()) {
            neverListened
        } else {
            val sorted = eligible.sortedWith(
                compareBy<AudioFeatures>(
                    { statFor(it.canonicalUri)?.totalPlayCount ?: 0 },
                    { statFor(it.canonicalUri)?.totalListenMs ?: 0L }
                )
            )
            sorted.take(((sorted.size * 3 + 4) / 5).coerceAtLeast(limit))
        }

        val preferredPool = basePool.filterNot { it.canonicalUri in avoidUris }.ifEmpty { basePool }
        val rng = Random(refreshSeed * 7919L + 31L)
        val shuffled = preferredPool.shuffled(rng)

        val result = ArrayList<LocalMediaItem>(limit)
        val usedGroups = hashSetOf<String>()
        for (feat in shuffled) {
            if (result.size >= limit) break
            val group = feat.workGroupKey
            if (group == null || usedGroups.add(group)) {
                result.add(feat.item)
            }
        }
        if (result.size < limit) {
            val added = result.mapTo(hashSetOf()) { it.uri }
            for (feat in shuffled) {
                if (result.size >= limit) break
                if (added.add(feat.item.uri)) result.add(feat.item)
            }
        }
        return result
    }

    private fun noveltyMultiplier(stat: MediaStat?): Double {
        val plays = stat?.totalPlayCount ?: 0
        return when {
            plays == 0 -> 2.0
            plays <= 2 -> 1.1
            else -> 0.5
        }
    }

    private fun pickDiversifiedBatch(
        candidates: List<AudioFeatures>,
        scoreOf: (AudioFeatures) -> Double,
        refreshSeed: Int,
        limit: Int
    ): List<LocalMediaItem> = pickDiversifiedScoredBatch(
        scored = candidates.map { it to scoreOf(it) },
        refreshSeed = refreshSeed,
        limit = limit
    )

    private fun pickDiversifiedScoredBatch(
        scored: List<Pair<AudioFeatures, Double>>,
        refreshSeed: Int,
        limit: Int
    ): List<LocalMediaItem> {
        if (scored.isEmpty()) return emptyList()
        val sorted = scored.sortedWith(
            compareByDescending<Pair<AudioFeatures, Double>> { it.second }
                .thenBy { it.first.item.title.lowercase(Locale.getDefault()) }
        )
        val windowSize = (limit * 4).coerceAtLeast(16).coerceAtMost(sorted.size)
        val window = sorted.take(windowSize)
        val ordered = if (refreshSeed == 0) {
            window.map { it.first }
        } else {
            val rng = Random(refreshSeed * 104729L + 17L)
            window.shuffled(rng).map { it.first }
        }

        val picked = ArrayList<LocalMediaItem>(limit)
        val usedGroups = hashSetOf<String>()
        for (feat in ordered) {
            if (picked.size >= limit) break
            val group = feat.workGroupKey
            if (group == null || usedGroups.add(group)) {
                picked.add(feat.item)
            }
        }
        if (picked.size < limit) {
            val added = picked.mapTo(hashSetOf()) { it.uri }
            for (feat in ordered) {
                if (picked.size >= limit) break
                if (added.add(feat.item.uri)) picked.add(feat.item)
            }
        }
        return picked
    }

    private fun safeUrlDecode(segment: String): String {
        if (!segment.contains('%')) return segment
        return runCatching { URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8") }.getOrDefault(segment)
    }

    private fun extractPathSegments(item: LocalMediaItem): List<String> {
        val raw = when {
            !item.webDavRemotePath.isNullOrBlank() -> item.webDavRemotePath.substringBeforeLast('/', "")
            item.folderPath.startsWith("mediastore://") ->
                item.folderPath.removePrefix("mediastore://").substringAfter('/', "")
            item.folderPath.startsWith("content://") -> item.folderName
            else -> item.folderPath
        }
        val segments = raw.split('/')
            .map { safeUrlDecode(it).trim() }
            .filter { it.isNotEmpty() && !md5OrHexHashRegex.matches(it) }
            .toMutableList()
        val folder = safeUrlDecode(item.folderName).trim()
        if (folder.isNotEmpty() && !md5OrHexHashRegex.matches(folder) &&
            segments.lastOrNull()?.equals(folder, ignoreCase = true) != true
        ) {
            segments.add(folder)
        }
        return segments
    }

    private fun cleanAuthorToken(raw: String): String? {
        val cleaned = raw.trim()
            .removeSuffix("official")
            .removeSuffix("Official")
            .removeSuffix("OFFICIAL")
            .trim()
        if (!isMeaningfulAuthor(cleaned)) return null
        return cleaned
    }

    private fun extractAuthorOrSeries(
        item: LocalMediaItem,
        fileName: String?,
        parentSegments: List<String>
    ): String? {
        // 1. Clean artist metadata (split out TG spam / aggregator tags like "江夫人/TG@Jingluoasmr" or "井上鸢御;tg@asmrgay")
        if (item.artist.isNotBlank()) {
            artistSplitRegex.split(item.artist)
                .mapNotNull(::cleanAuthorToken)
                .firstOrNull()
                ?.let { return it }
        }

        // 2. Recognized creator names in title / filename / immediate folder (handles "摇—", "江夫人 ...", "Nice奶思 ...", "Voulezj", etc.)
        val titleTexts = listOfNotNull(fileName?.substringBeforeLast('.'), item.title)
        val searchArea = (titleTexts + parentSegments.takeLast(1)).joinToString(" ")
        for (creator in knownCreators) {
            if (searchArea.contains(creator, ignoreCase = true)) return creator
        }
        if (titleTexts.any { it.contains("摇—") || it.startsWith("摇-") }) return "摇摇星光"

        // 3. Explicit CV / 声优 marker
        val combined = titleTexts + parentSegments.reversed().take(2)
        for (text in combined) {
            val cvMatch = cvPrefixRegex.find(text)?.groupValues?.get(1)?.let(::cleanAuthorToken)
            if (cvMatch != null) return cvMatch
        }

        // 4. Hashtag creator (#日南, #金克丝)
        for (text in titleTexts) {
            val hashCreator = hashtagRegex.findAll(text)
                .mapNotNull { cleanAuthorToken(it.groupValues[1]) }
                .firstOrNull { findMatchingRule(it) == null }
            if (hashCreator != null) return hashCreator
        }

        // 5. Trailing "-CV名" / "_CV名" or parenthesized "(CV名)" (e.g., "-江夫人", "-雪音", "（大宝）")
        for (text in titleTexts) {
            val trimmed = text.trim()
            trailingParenAuthorRegex.find(trimmed)?.groupValues?.get(1)?.let(::cleanAuthorToken)?.let { token ->
                if (findMatchingRule(token) == null && token.lowercase(Locale.ROOT) !in actressByCanonicalLower) return token
            }
            trailingAuthorRegex.find(trimmed)?.groupValues?.get(1)?.let(::cleanAuthorToken)?.let { token ->
                if (findMatchingRule(token) == null &&
                    !workCodeRegex.matches(token) &&
                    token.lowercase(Locale.ROOT) !in actressByCanonicalLower
                ) return token
            }
        }

        // 6. Clean album metadata (ignoring MD5 hashes & TG spam)
        val folder = item.folderName.trim()
        cleanMetaTag(item.album)?.let(::cleanAuthorToken)?.let { album ->
            if (!album.equals(folder, ignoreCase = true)) return album
        }

        // 7. Bracketed circle/CV token (excluding work codes, standard tags, and release noise)
        for (text in combined) {
            val bracketToken = bracketRegex.findAll(text)
                .mapNotNull { m -> m.groupValues.drop(1).firstOrNull { it.isNotBlank() }?.let(::cleanAuthorToken) }
                .firstOrNull { token ->
                    !workCodeRegex.matches(token) &&
                        findMatchingRule(token) == null &&
                        !token.contains(' ') &&
                        token.length <= 16
                }
            if (bracketToken != null) return bracketToken
        }

        // 8. RJ/VJ/BJ work folder name or JAV series prefix
        for (text in combined) {
            val code = workCodeRegex.find(text)?.groupValues?.get(1)?.uppercase(Locale.ROOT)
            if (code != null) {
                val candidateFolder = parentSegments.lastOrNull { isMeaningfulAuthor(it) }
                if (candidateFolder != null && candidateFolder.contains(code, ignoreCase = true)) {
                    val cleanedName = candidateFolder
                        .replace(workCodeRegex, "")
                        .trim(' ', '-', '_', '[', ']', '【', '】', '(', ')', '（', '）')
                    if (cleanedName.length in 2..24 && isMeaningfulAuthor(cleanedName)) return cleanedName
                }
                return code
            }
        }
        if (item.kind == MediaKind.VIDEO) {
            // For JAV videos, Studio & Actress already appear in their own dedicated dimensions;
            // only return a creator/author when it's an ASMR/OnlyFans/web creator, not a duplicate JAV studio code.
            if (detectJavCode(titleTexts.joinToString(" ")) != null) return null
        }

        // 9. Meaningful parent folder (e.g. remote "/音声/小野猫" -> "小野猫", "/音声/一色雨" -> "一色雨")
        return parentSegments.lastOrNull { isMeaningfulAuthor(it) }?.take(24)
    }

    private fun isMeaningfulAuthor(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.length < 2 || trimmed.length > 24) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in ignoredAuthorTokens) return false
        if (md5OrHexHashRegex.matches(trimmed)) return false
        if (pureNumberOrCodeRegex.matches(trimmed)) return false
        if (spamAuthorRegex.containsMatchIn(lower)) return false
        if (noiseGroupSuffixes.any { lower.endsWith(it) || lower == it }) return false
        return true
    }

    private fun cleanMetaTag(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.equals("<unknown>", ignoreCase = true) || trimmed.equals("unknown", ignoreCase = true)) {
            return null
        }
        return trimmed
    }
}
