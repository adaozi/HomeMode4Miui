@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.galaxyrio.gracelauncher.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.ContactsContract
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.CommonDataKinds.Phone
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.withContext

internal data class SearchContact(
    val id: Long,
    val uri: Uri,
    val name: String,
    val photo: Uri?,
    val numbers: List<String>,
) {
    val searchName = SearchName(name)
    fun score(query: SearchQuery): Int? = searchName.score(query)
        ?: if (query.isPhone && numbers.any { it.contains(query.phone) }) 10 else null
}

/**
 * Contacts stay in memory only while the permitted search surface is open.
 *
 * @param unnamedLabel 无显示名联系人的占位文案。由 Compose 层用模块资源 Context 解析
 * grace_search_unnamed_contact 后传入 —— 数据层不直接 getString(模块 R)：宿主进程里
 * `applicationContext` 拿到的是宿主资源表，查模块 string id 会错位/NotFound（M7）。
 */
internal class SearchContacts(context: Context, private val unnamedLabel: String = "?") {
    // 宿主进程里传入的是宿主 Context（applicationContext 非空）；万一拿到无 Application 的
    // 包 Context（applicationContext == null）则回落入参 Context，同样以当前进程 UID 查权限。
    private val context: Context = context.applicationContext ?: context
    private val resolver = this.context.contentResolver

    fun hasAccess(): Boolean = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun observe(): Flow<List<SearchContact>> = callbackFlow {
        if (!hasAccess()) { close(); return@callbackFlow }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        resolver.registerContentObserver(ContactsContract.AUTHORITY_URI, true, observer)
        trySend(Unit)
        awaitClose { resolver.unregisterContentObserver(observer) }
    }.conflate().mapLatest { load() }.catch { emit(emptyList()) }

    private suspend fun load(): List<SearchContact> = withContext(Dispatchers.IO) {
        if (!hasAccess()) return@withContext emptyList()
        val contacts = linkedMapOf<Long, SearchContact>()
        resolver.query(Contacts.CONTENT_URI, arrayOf(Contacts._ID, Contacts.LOOKUP_KEY,
            Contacts.DISPLAY_NAME_PRIMARY, Contacts.PHOTO_THUMBNAIL_URI), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val id = cursor.getLong(0)
                val uri = cursor.getString(1)?.let { Contacts.getLookupUri(id, it) }
                    ?: ContentUris.withAppendedId(Contacts.CONTENT_URI, id)
                val name = cursor.getString(2)?.takeIf(String::isNotBlank) ?: unnamedLabel
                val photo = cursor.getString(3)?.toUri()?.takeIf { it.scheme == "content" }
                contacts[id] = SearchContact(id, uri, name, photo, emptyList())
            }
        }
        val numbers = mutableMapOf<Long, MutableSet<String>>()
        resolver.query(Phone.CONTENT_URI, arrayOf(Phone.CONTACT_ID, Phone.NUMBER), null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val number = cursor.getString(1)?.filter(Char::isDigit).orEmpty()
                if (number.isNotEmpty()) numbers.getOrPut(cursor.getLong(0)) { linkedSetOf() }.add(number)
            }
        }
        contacts.values.map { it.copy(numbers = numbers[it.id]?.toList().orEmpty()) }
            .sortedWith(compareBy({ appSortKey(it.name) }, { it.id }))
    }

    suspend fun photo(contact: SearchContact): ImageBitmap? = withContext(Dispatchers.IO) {
        if (!hasAccess() || contact.photo == null) return@withContext null
        runCatching { resolver.openInputStream(contact.photo)?.use { BitmapFactory.decodeStream(it)?.asImageBitmap() } }.getOrNull()
    }
}

/**
 * G-8 联系人权限模型（宿主 / 模块两进程）：
 *  - 执行门禁（G1/G3）：联系人读取发生在 **宿主进程 com.miui.home**，权威判定是
 *    [SearchContacts.hasAccess]（宿主进程 UID 的 READ_CONTACTS 授权态）；无权限 → 搜索页
 *    隐藏联系人结果（G5 降级），不崩溃。
 *  - 本对象只服务 **模块 App 进程的设置页**（设置页无权替宿主弹框/授权）：用
 *    `packageManager.checkPermission(权限, 包名)` 与 `getPackageInfo(GET_PERMISSIONS)`
 *    做只读展示/引导（G4 显式状态；同日历源 `calendarCapabilityGranted` 模式）。
 *    授权引导 = 跳宿主应用详情页，由用户手动授予；SP 记住用户意愿 `SearchSettings.contacts`，
 *    宿主一旦获权即生效，无需回到设置页重新开关（G6）。
 */
internal object HostContactsAccess {
    const val HOST_PACKAGE = "com.miui.home"
    const val PERMISSION = Manifest.permission.READ_CONTACTS

    /** 宿主是否已获 READ_CONTACTS（仅展示用；查询失败按未授权展示引导，不抛）。 */
    fun granted(context: Context): Boolean = runCatching {
        context.packageManager.checkPermission(PERMISSION, HOST_PACKAGE) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /**
     * 宿主清单是否声明 READ_CONTACTS：true/false；包不可见或查询失败返回 null（未知，
     * 不武断判死 —— 仍给通用引导，点击跳宿主应用详情）。
     */
    fun declared(context: Context): Boolean? = runCatching {
        context.packageManager.getPackageInfo(HOST_PACKAGE, PackageManager.GET_PERMISSIONS)
            .requestedPermissions?.contains(PERMISSION) == true
    }.getOrNull()
}
