package com.orbit.browser.adblock

/**
 * Varsayılan abonelikler. uBlock Origin'in "built-in" listelerinin aynısı;
 * motor da aynı sözdizimini okuduğu için kural davranışı birebir aynı.
 */
data class FilterList(
    val id: String,
    val title: String,
    val url: String,
    val defaultOn: Boolean
)

object FilterLists {

    val CATALOG: List<FilterList> = listOf(
        // --------------------- Küresel çekirdek (öntanımlı açık) ------------------
        FilterList(
            "ubo-filters", "uBlock Origin — 基础规则",
            "https://ublockorigin.github.io/uAssets/filters/filters.txt", true
        ),
        FilterList(
            "ubo-badware", "uBlock Origin — 恶意网站",
            "https://ublockorigin.github.io/uAssets/filters/badware.txt", true
        ),
        FilterList(
            "ubo-privacy", "uBlock Origin — 隐私",
            "https://ublockorigin.github.io/uAssets/filters/privacy.txt", true
        ),
        FilterList(
            "ubo-quick-fixes", "uBlock Origin — 快速修复",
            "https://ublockorigin.github.io/uAssets/filters/quick-fixes.txt", true
        ),
        FilterList(
            "ubo-unbreak", "uBlock Origin — 破例修复",
            "https://ublockorigin.github.io/uAssets/filters/unbreak.txt", true
        ),
        FilterList(
            "easylist", "EasyList",
            "https://easylist.to/easylist/easylist.txt", true
        ),
        FilterList(
            "easyprivacy", "EasyPrivacy",
            "https://easylist.to/easylist/easyprivacy.txt", true
        ),
        FilterList(
            "peter-lowe", "Peter Lowe — 广告/跟踪服务器",
            "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&mimetype=plaintext", true
        ),
        // AdGuard Base ve Tracking Protection öntanımlı KAPALI. İkisi
        // EasyList/EasyPrivacy'nin yaptığını büyük ölçüde tekrarlıyor ama
        // motoru dört katına çıkarıyor: 2.5'teki 14 listelik varsayılan
        // derlemede ~450 MB yerel bellek (yalnız Tracking 13,8 MB metin,
        // ~320 MB), önbellek 11 MB'tan 48 MB'a. 1 GB'lık cihazda derleme
        // süreci 1 GB'ın üstüne çıkarıp OOM ile öldürüyordu. Ayrıntı:
        // Prefs'teki `KEY_LISTS_MIGRATED_V3`.
        FilterList(
            "adguard-base", "AdGuard — 英文基础规则",
            "https://filters.adtidy.org/extension/ublock/filters/2.txt", false
        ),
        FilterList(
            "adguard-tracking", "AdGuard — 跟踪防护",
            "https://filters.adtidy.org/extension/ublock/filters/3.txt", false
        ),
        FilterList(
            "adguard-mobile", "AdGuard — 移动广告",
            "https://filters.adtidy.org/extension/ublock/filters/11.txt", true
        ),
        FilterList(
            "adguard-annoyances", "AdGuard — 干扰元素",
            "https://filters.adtidy.org/extension/ublock/filters/14.txt", false
        ),
        FilterList(
            "adguard-social", "AdGuard — 社交媒体",
            "https://filters.adtidy.org/extension/ublock/filters/4.txt", false
        ),
        FilterList(
            "easylist-cookie", "EasyList Cookie（Cookie 提示）",
            "https://secure.fanboy.co.nz/fanboy-cookiemonster.txt", false
        ),
        FilterList(
            // annoyances.txt 2024'ten beri yalnızca bu dosyayı `!#include` eden
            // boş bir kabuk; doğrudan içerik dosyası indirilir.
            "ubo-annoyances", "uBlock Origin — rahatsız edici öğeler",
            "https://ublockorigin.github.io/uAssets/filters/annoyances-others.txt", false
        ),
        // uBO rahatsız edici öğeleri ikiye böldü; çerez uyarıları bu ayrı
        // dosyada (uBO'nun "uBlock filters – Cookie Notices" listesi).
        FilterList(
            "ubo-annoyances-cookies", "uBlock Origin — Cookie 提示",
            "https://ublockorigin.github.io/uAssets/filters/annoyances-cookies.txt", false
        ),
        FilterList(
            "fanboy-social", "Fanboy — 社交媒体按钮",
            "https://easylist.to/easylist/fanboy-social.txt", false
        ),
        FilterList(
            "fanboy-annoyance", "Fanboy — 通用干扰元素",
            "https://secure.fanboy.co.nz/fanboy-annoyance.txt", false
        ),

        // --------------------- Yerel/dile özgü listeler (öntanımlı açık: TR/RU) ---
        // Adlar listenin kendi dilinde yazılır (uBO'daki gibi): kullanıcı kendi
        // dilini arayüz dilinden bağımsız olarak tanısın.
        FilterList(
            "adguard-turkish", "AdGuard — 土耳其语",
            "https://filters.adtidy.org/extension/ublock/filters/13.txt", true
        ),
        FilterList(
            "adguard-russian", "AdGuard — 俄语",
            "https://filters.adtidy.org/extension/ublock/filters/1.txt", true
        ),
        FilterList(
            "ruadlist", "RU AdList — 俄语、乌克兰语、乌兹别克语、哈萨克语",
            "https://easylist-downloads.adblockplus.org/advblock.txt", true
        ),
        FilterList(
            "adguard-german", "AdGuard — 德语",
            "https://filters.adtidy.org/extension/ublock/filters/6.txt", false
        ),
        FilterList(
            "adguard-french", "AdGuard — 法语",
            "https://filters.adtidy.org/extension/ublock/filters/16.txt", false
        ),
        FilterList(
            "adguard-spanish-portuguese", "AdGuard — 西班牙语 / 葡萄牙语",
            "https://filters.adtidy.org/extension/ublock/filters/9.txt", false
        ),
        FilterList(
            "adguard-japanese", "AdGuard — 日语",
            "https://filters.adtidy.org/extension/ublock/filters/7.txt", false
        ),
        FilterList(
            "adguard-dutch", "AdGuard — 荷兰语",
            "https://filters.adtidy.org/extension/ublock/filters/8.txt", false
        ),
        FilterList(
            "easylist-italy", "EasyList — 意大利语",
            "https://easylist-downloads.adblockplus.org/easylistitaly.txt", false
        ),
        FilterList(
            "easylist-china", "EasyList — 中文",
            "https://easylist-downloads.adblockplus.org/easylistchina.txt", false
        ),
        FilterList(
            "easylist-poland", "EasyList — 波兰语",
            "https://easylist-downloads.adblockplus.org/easylistpolish.txt", false
        ),
        FilterList(
            "abpindo", "ABPindo — 印度尼西亚语",
            "https://raw.githubusercontent.com/ABPindo/indonesianadblockrules/master/subscriptions/abpindo.txt", false
        ),
        FilterList(
            "koreanlist", "YousList — 韩语",
            "https://raw.githubusercontent.com/yous/YousList/master/youslist.txt", false
        )
    )

    fun byId(id: String): FilterList? = CATALOG.firstOrNull { it.id == id }

    val defaultIds: Set<String> get() = CATALOG.filter { it.defaultOn }.map { it.id }.toSet()

    /**
     * 2.5'te öntanımlı açılıp `KEY_LISTS_MIGRATED_V2` göçüyle herkese
     * zorla eklenen, bellek yüzünden geri alınan listeler.
     */
    val withdrawnDefaults: Set<String> = setOf("adguard-base", "adguard-tracking")
}
