/******************************************************************************
 *                                                                            *
 * Copyright (C) 2026  Exclave contributors                                   *
 *                                                                            *
 * This program is free software: you can redistribute it and/or modify      *
 * it under the terms of the GNU General Public License as published by      *
 * the Free Software Foundation, either version 3 of the License, or         *
 *  (at your option) any later version.                                       *
 *                                                                            *
 ******************************************************************************/

package io.nekohasekai.sagernet.ui

/**
 * round 49: 分应用代理预设 (per-app proxy presets) used by [AppManagerActivity].
 *
 * An entry ending with "." is a package prefix; any other entry matches the package itself
 * and its sub-packages (e.g. "com.whatsapp" also matches "com.whatsapp.w4b").
 */
object AppPresets {

    /** round 49: common mainland-China apps, applied in bypass mode (国内应用直连). */
    val chinaApps = listOf(
        "com.tencent.",
        "com.qq.",
        "com.alibaba.",
        "com.taobao.",
        "com.tmall.",
        "com.alipay.",
        "com.eg.android.AlipayGphone",
        "com.sina.",
        "com.weibo.",
        "com.baidu.",
        "com.jingdong.",
        "com.jd.",
        "com.xunmeng.",
        "com.ss.android.",
        "com.bytedance.",
        "com.smile.gifmaker",
        "com.kuaishou.",
        "tv.danmaku.bili",
        "com.bilibili.",
        "com.netease.",
        "com.xiaomi.",
        "com.miui.",
        "com.huawei.",
        "com.hihonor.",
        "com.oppo.",
        "com.coloros.",
        "com.heytap.",
        "com.vivo.",
        "com.bbk.",
        "com.meituan.",
        "com.sankuai.",
        "com.dianping.",
        "com.zhihu.",
        "com.autonavi.",
        "com.UCMobile",
        "com.uc.",
        "cn.wps.",
        "com.unionpay",
        "cmb.",
        "com.cmbchina.",
        "com.chinamworld.",
        "com.icbc",
        "com.ccb.",
        "com.android.bankabc",
        "com.bankcomm.",
        "com.chinamobile.",
        "com.sinovatech.unicom.",
        "com.ct.client",
        "com.xingin.xhs",
        "com.sdu.didi.",
        "com.didiglobal.",
        "com.wuba",
        "ctrip.android.view",
        "com.MobileTicket",
        "com.youku.",
        "com.qiyi.",
        "com.iqiyi.",
        "com.hunantv.",
        "com.kugou.",
        "cn.kuwo.",
        "com.ximalaya.",
        "com.dragon.read",
        "com.douban.",
        "com.achievo.vipshop",
        "com.suning.",
        "com.moji.",
        "com.ifeng.",
        "cn.com.",
        "cn.gov.",
    )

    /** round 49: common foreign apps, applied in proxy mode (仅代理指定应用). */
    val foreignApps = listOf(
        "com.google.android.youtube",
        "com.google.android.apps.youtube.",
        "com.android.vending",
        "com.google.android.gm",
        "com.google.android.apps.bard",
        "com.google.android.googlequicksearchbox",
        "com.android.chrome",
        "org.telegram.",
        "org.thunderdog.challegram",
        "com.twitter.android",
        "com.instagram.android",
        "com.facebook.",
        "com.whatsapp",
        "com.discord",
        "com.spotify.music",
        "com.netflix.mediaclient",
        "com.disney.disneyplus",
        "com.openai.chatgpt",
        "com.anthropic.claude",
        "com.reddit.frontpage",
        "com.github.android",
        "org.wikipedia",
    )

    fun matches(packageName: String, presets: List<String>) = presets.any { entry ->
        if (entry.endsWith('.')) {
            packageName.startsWith(entry)
        } else {
            packageName == entry || packageName.startsWith("$entry.")
        }
    }

}
