/*
 * appfont-bridge（v2.9.67）：宿主侧字体按需拉取 —— 新建文件（非搬运）。
 *
 * SelectedTypefaceApi29 / ClockFontStore 双目录都缺文件时（宿主进程缺该导入字体），
 * 从模块 FontBridgeProvider 单次 binder 流式拉取，落宿主自己的 filesDir（UID/SELinux
 * 标签天然正确，零 root、零广播风暴）。主目录被 root 时代污染（root:root 700，装机
 * hostDir=[null] 实锤）时探测失败自动换 clock_fonts_h 备用目录 —— 读取端 ClockFontStore
 * 双目录兜底。
 *
 * v2.9.190（重启手机后字体回落内置修复）：旧实现 `if (!failed.add(id)) return null`
 * 在尝试【之前】登记、一次失败即永久跳过 —— 重启手机后宿主进程先起、模块进程/Provider
 * 尚未就绪，首次解析导入字体的临时失败会锁死整个宿主进程生命周期（字体回落内置，
 * 重启桌面进程才恢复）。现在区分两类失败：
 *   - 临时失败（Provider 不可达 / 冷启动未就绪 / Binder 异常 / 目录探测或拷贝/rename 失败）：
 *     只记冷却表 retryAfter，冷却（1.5s）后允许再次拉取；
 *   - 永久失败：仅 Provider 明确抛 FileNotFoundException（fontFile 校验 = 模块侧也无此
 *     文件；导入 id 为一次性 UUID 不复用）才进 missing 永久跳过；
 *   - 成功后清冷却标记（成功文件常驻宿主目录，后续走 candidates 命中不再拉取）。
 */
package com.homemode4miui.bridge

import android.content.Context
import android.net.Uri
import com.homemode4miui.util.ModLog
import java.io.File

object FontBridgePull {

    private const val TAG = "FontBridgePull"
    private const val AUTHORITY = "com.homemode4miui.fontbridge"
    /** 临时失败冷却：避免每次重组/每权重解析都同步 binder 拉取，同时不让临时失败变永久。 */
    private const val TEMP_RETRY_COOLDOWN_MS = 1500L

    /** 模块侧明确 404（模块侧确实无此文件）→ 永久跳过。 */
    private val missing = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** 临时失败冷却表：id → 允许下次拉取的 elapsedRealtime。 */
    private val retryAfter = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** 双目录都缺文件时的按需拉取（宿主进程持模块 Context 时 isHostProcess 判定不可用，
     *  不做进程守卫）。
     *  用 acquireContentProviderClient 显式取异常（openInputStream 会把 SecurityException
     *  /FNFE 吞成 null，装机排障实锤）。 */
    fun pull(context: Context, id: String): File? {
        if (id in missing) return null
        val retryAt = retryAfter[id]
        if (retryAt != null && android.os.SystemClock.elapsedRealtime() < retryAt) return null
        return runCatching {
            val dir = usableFontDir(context) ?: throw IllegalStateException("no usable font dir")
            val uri = Uri.parse("content://$AUTHORITY/font/$id")
            val client = context.contentResolver.acquireContentProviderClient(uri)
                ?: throw IllegalStateException("provider not reachable: $uri")
            try {
                val pfd = client.openFile(uri, "r")
                    ?: throw IllegalStateException("openFile returned null")
                val tmp = File(dir, "$id.part")
                val target = File(dir, id)
                android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
                if (tmp.renameTo(target)) {
                    ModLog.i("$TAG: pulled $id (${target.length()}B)")
                    target
                } else {
                    tmp.delete()
                    throw IllegalStateException("rename failed")
                }
            } finally {
                client.close()
            }
        }.onSuccess {
            retryAfter.remove(id)
        }.onFailure { error ->
            if (error is java.io.FileNotFoundException) {
                // FontBridgeProvider.fontFile() 只在模块侧确实无此文件时抛 FNFE（校验后 404）
                missing.add(id)
                ModLog.e("$TAG: pull $id missing on module side, skip permanently", error)
            } else {
                retryAfter[id] = android.os.SystemClock.elapsedRealtime() + TEMP_RETRY_COOLDOWN_MS
                ModLog.e("$TAG: pull $id failed (temporary), retry after ${TEMP_RETRY_COOLDOWN_MS}ms", error)
            }
        }.getOrNull()
    }

    /** 落盘基准目录 = 【宿主自己的】filesDir（装机二次实锤：此前用 context.filesDir =
     *  模块 Context 的私有目录，宿主进程 mkdirs failed —— 跨 UID 不可写）。主子目录
     *  clock_fonts 被 root 时代污染（root:root 700）时探测失败 → 换 clock_fonts_h。 */
    internal fun usableFontDir(context: Context): File? {
        val base = runCatching {
            if (FontCrossProcess.isHostProcess(context)) context
            else context.createPackageContext(GraceBridge.PACKAGE_HOST,
                android.content.Context.CONTEXT_IGNORE_SECURITY)
        }.getOrNull() ?: context
        val primary = File(base.filesDir, "clock_fonts")
        val chosen = runCatching {
            check(primary.isDirectory || primary.mkdirs()) { "mkdirs failed" }
            val probe = File(primary, ".probe")
            check(probe.createNewFile()) { "probe refused" }
            probe.delete()
            primary
        }.getOrElse {
            ModLog.i("$TAG: primary font dir unusable, fallback clock_fonts_h (${it.message})")
            File(base.filesDir, "clock_fonts_h").apply { runCatching { mkdirs() } }
        }
        return if (chosen.isDirectory) chosen else null
    }
}
