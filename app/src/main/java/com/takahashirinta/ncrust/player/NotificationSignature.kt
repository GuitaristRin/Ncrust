package com.takahashirinta.ncrust.player

/**
 * 通知「内容」的签名：只有它变了才值得重建那条 MediaStyle 通知。
 *
 * 为什么单独抽出来：`updateNotify()` 至少有两个调用点（`onIsPlayingChanged` 与
 * `applyNowPlaying`），切歌那一瞬间会连做两次「组装 3 个 PendingIntent + 挂位图 + 走
 * NotificationManager」，而这些都是主线程上的工作 —— issue #34 里「切歌时界面掉帧」的候选
 * 之一正是这一段。签名把「内容没变就别重建」这条判断变成纯函数，可以在 JVM 里钉住，
 * 不必拿真机看通知有没有闪。
 *
 * 计入字段就是通知模板真正显示的字段：标题、歌手、播放/暂停图标、封面位图、主色。
 * **位置与进度不计**：它们由 `PlaybackStateCompat` 外推，重建通知对它们没有任何作用
 * （进度 ticker 早就只推 state，不碰通知）。
 */
object NotificationSignature {
    fun of(
        title: String,
        artist: String,
        isPlaying: Boolean,
        artworkHash: Int,
        color: Int
    ): String = buildString {
        // 每个字符串字段带长度前缀：直接拿 '|' 拼接时 ("a|b","c") 与 ("a","b|c") 会得出同一个
        // 签名，通知就会在该重建的时候被跳过（歌名 / 歌手里出现分隔符并非不可能）。
        field(title)
        field(artist)
        field(if (isPlaying) "play" else "pause")
        // 位图用 identity hash（同一张图不重建；新封面加载完成时 hashCode 会变）
        append(artworkHash)
        append('|').append(color)
    }

    private fun StringBuilder.field(value: String) {
        append(value.length).append(':').append(value).append('|')
    }
}
