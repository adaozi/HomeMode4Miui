/*
 * D8（G-4）宿主侧通知图标缓存 —— 新建文件（非搬运）。
 *
 * 模块 App 进程（NLS 持有方）把通知大图标编码为 PNG/JPEG 字节 → `EXTRA_ICON_BLOB`
 * + 哈希索引跨进程下发（契约 §1.3：`Icon`/`Drawable` 不可跨进程，只能传 ByteArray）。
 * 宿主广播 receiver 跑在主线程，**位图解码必须发生在 Dispatchers.Default**
 * （见 BridgeInbox.scheduleIconDecode）；解码产物 `ImageBitmap` 由本类按 hash 缓存：
 *
 *   - LRU，上限 **64 条 / 4 MB**（D8 设计 Q2.3），按 accessOrder 淘汰最久未用项；
 *   - key = 图标 hash（8 位十六进制），同 hash 多通知共用同一张位图；
 *   - 线程安全（Default 线程 put / 主线程 get + 回收线程无关），全部外部调用者自带
 *     runCatching（M7：宿主零崩溃）。
 *
 * 容量按 `width * height * 4` 字节估算（ARGB_8888）。
 */
package com.homemode4miui.grace

import androidx.compose.ui.graphics.ImageBitmap

internal class NotificationIconCache(
    private val maxEntries: Int = MAX_ENTRIES,
    private val maxBytes: Long = MAX_BYTES,
) {
    private val lock = Any()
    private var bytes = 0L
    private val map = object : LinkedHashMap<String, ImageBitmap>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean = false
    }

    /** 命中会更新 LRU 访问序；未命中返回 null（调用方回落 AppIcon，M6）。 */
    fun get(hash: String): ImageBitmap? = synchronized(lock) { map[hash] }

    fun put(hash: String, bitmap: ImageBitmap) {
        if (hash.isEmpty()) return
        val weigh = weigh(bitmap)
        if (weigh > maxBytes) return
        synchronized(lock) {
            map.remove(hash)?.let { bytes -= weigh(it) }
            map[hash] = bitmap
            bytes += weigh
            val it = map.entries.iterator()
            while ((map.size > maxEntries || bytes > maxBytes) && it.hasNext()) {
                val eldest = it.next()
                bytes -= weigh(eldest.value)
                it.remove()
            }
        }
    }

    fun clear() = synchronized(lock) {
        map.clear()
        bytes = 0L
    }

    private fun weigh(bitmap: ImageBitmap): Long =
        bitmap.width.toLong().coerceAtLeast(1L) * bitmap.height.toLong().coerceAtLeast(1L) * 4L

    companion object {
        const val MAX_ENTRIES = 64
        const val MAX_BYTES = 4L * 1024 * 1024
    }
}
