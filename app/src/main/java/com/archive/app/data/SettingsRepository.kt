package com.archive.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.archive.app.data.remote.UrlProvider
import com.archive.app.ui.theme.AppColorMode
import com.archive.app.ui.theme.AppMonetStyle
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

// 文件损坏（写盘中途进程被杀等）时抛 CorruptionException，sessionCookie/baseUrl 的
// runCatching 会静默吞成默认值——登录态与自定义域名永久失效且无提示；替换为空偏好可恢复。
@Suppress("MissingPermission")
private val Context.settingsDataStore by preferencesDataStore(
    name = "archive_settings",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
        androidx.datastore.preferences.core.emptyPreferences()
    },
)

data class AppSettings(
    val colorMode: AppColorMode = AppColorMode.FOLLOW_SYSTEM,
    val monetStyle: AppMonetStyle = AppMonetStyle.TONAL_SPOT,
    val seedColor: Long = 0L,
    /** 默认留空：首次使用时由 ArchiveRoot 弹窗引导用户填写站点地址。 */
    val baseUrl: String = "",
    val sessionCookie: String = "",
    val blurThumbnails: Boolean = false,
    /** 详情页直接加载原图；默认关（省流量），点进大图查看器仍会取原图。 */
    val loadOriginalInDetail: Boolean = false,
    val flagSecure: Boolean = false,
    val ageConfirmed: Boolean = false,
)

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {

    private object Keys {
        val COLOR_MODE = stringPreferencesKey("color_mode")
        val MONET_STYLE = stringPreferencesKey("monet_style")
        val SEED_COLOR = longPreferencesKey("seed_color")
        val BASE_URL = stringPreferencesKey("base_url")
        val SESSION_COOKIE = stringPreferencesKey("session_cookie")
        val BLUR_THUMBNAILS = booleanPreferencesKey("blur_thumbnails")
        val LOAD_ORIGINAL_IN_DETAIL = booleanPreferencesKey("load_original_in_detail")
        val FLAG_SECURE = booleanPreferencesKey("flag_secure")
        val AGE_CONFIRMED = booleanPreferencesKey("age_confirmed")
    }

    /**
     * [baseUrlOnce] / [sessionCookieOnce] 的内存快照（OkHttp 拦截器热路径读）。
     *
     * 此前每请求都 runBlocking 读 DataStore（挂起/调度/事件循环各来一遍），
     * 列表页几十个请求的纯税。快照策略：
     * - 首次读取（快照未就绪）仍同步读一次 DataStore——冷启动第一请求的行为与旧实现一致，
     *   不会拿默认域名/空 cookie 发出去；
     * - 之后常驻内存零开销；本 init 里的 collector 与各 set* 写入方负责刷新。
     */
    @Volatile private var baseUrlSnapshot: String? = null
    @Volatile private var sessionCookieSnapshot: String? = null

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching {
                settings.collect { p ->
                    baseUrlSnapshot = p.baseUrl
                    sessionCookieSnapshot = p.sessionCookie
                }
            }
        }
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { p ->
        val defaults = AppSettings()
        AppSettings(
            colorMode = p[Keys.COLOR_MODE]?.let { runCatching { AppColorMode.valueOf(it) }.getOrNull() }
                ?: defaults.colorMode,
            monetStyle = p[Keys.MONET_STYLE]?.let { runCatching { AppMonetStyle.valueOf(it) }.getOrNull() }
                ?: defaults.monetStyle,
            seedColor = p[Keys.SEED_COLOR] ?: defaults.seedColor,
            // 读盘时同样规范化：修复历史版本存入的无 scheme 值（如手输「httoz...」）
            baseUrl = normalizeBaseUrl(p[Keys.BASE_URL] ?: defaults.baseUrl),
            sessionCookie = p[Keys.SESSION_COOKIE] ?: "",
            blurThumbnails = p[Keys.BLUR_THUMBNAILS] ?: defaults.blurThumbnails,
            loadOriginalInDetail = p[Keys.LOAD_ORIGINAL_IN_DETAIL] ?: defaults.loadOriginalInDetail,
            flagSecure = p[Keys.FLAG_SECURE] ?: defaults.flagSecure,
            ageConfirmed = p[Keys.AGE_CONFIRMED] ?: defaults.ageConfirmed,
        )
    }

    /**
     * 是否已经读到磁盘上的真实设置。
     *
     * 存在的理由：上面 [settings] 流的第一帧只有默认值（其中 `ageConfirmed = false`）。
     * 界面若据此判断，**每次冷启动都会先闪一下年龄确认页**——磁盘真实值抵达后又被换掉。
     * 因此界面先等这个信号，再决定是进主界面还是显示年龄确认。
     */
    val loaded: Flow<Boolean> = settings.map { true }

    /** 拦截器热路径读（内存快照；首读同步落一次盘，见快照注释）。 */
    fun baseUrlOnce(): String {
        baseUrlSnapshot?.let { return it }
        val value = runCatching { kotlinx.coroutines.runBlocking { settings.first().baseUrl } }
            .getOrDefault("")
        baseUrlSnapshot = value
        return value
    }

    fun sessionCookieOnce(): String {
        sessionCookieSnapshot?.let { return it }
        val value = runCatching {
            kotlinx.coroutines.runBlocking { settings.first().sessionCookie }
        }.getOrDefault("")
        sessionCookieSnapshot = value
        return value
    }

    suspend fun setColorMode(value: AppColorMode) = edit { it[Keys.COLOR_MODE] = value.name }
    suspend fun setMonetStyle(value: AppMonetStyle) = edit { it[Keys.MONET_STYLE] = value.name }
    suspend fun setSeedColor(value: Long) = edit { it[Keys.SEED_COLOR] = value }
    suspend fun setBaseUrl(value: String) {
        val normalized = normalizeBaseUrl(value)
        edit { it[Keys.BASE_URL] = normalized }
        // 写入方同步刷新快照：改完立即生效，不等 collector 的下一帧
        baseUrlSnapshot = normalized
    }

    /**
     * 规范化 Base URL：自动补 https:// 前缀、去尾部斜杠。
     * 手输「pawchive.pw」「pawchive.pw/」都能得到合法 URL；
     * 没有这步，Coil/OkHttp 拿到无 scheme 的地址会抛 IllegalArgumentException 闪退。
     */
    fun normalizeBaseUrl(value: String): String {
        val trimmed = value.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        // 已带 http(s) scheme：校验后面是合法 host（防止「httoz://pawchive.pw」这种
        // 误输入的伪 scheme 混进来——OkHttp/Coil 解析到它直接抛异常闪退）。
        val schemeMatch = Regex("^(?i)(https?://)(.+)$").find(trimmed)
        if (schemeMatch != null) {
            val scheme = schemeMatch.groupValues[1].lowercase()
            val rest = schemeMatch.groupValues[2]
            // host 部分：取第一个 / 之前，要求含点号或为 localhost
            val host = rest.substringBefore('/').substringBefore(':')
            return if (host.contains('.') || host == "localhost") {
                scheme + rest
            } else {
                "https://$rest"
            }
        }
        // 无 scheme：可能是「httoz:pawchive.pw」这种伪 scheme，先剥掉 xxx: 前缀
        val cleaned = trimmed.replace(Regex("^(?i)[a-z0-9+.-]+:{1,2}(?://)?"), "").trim()
        val candidate = if (cleaned.contains('.') ) cleaned else trimmed
        return "https://$candidate"
    }

    suspend fun setSessionCookie(value: String) {
        val trimmed = value.trim()
        edit { it[Keys.SESSION_COOKIE] = trimmed }
        sessionCookieSnapshot = trimmed
    }
    suspend fun setBlurThumbnails(value: Boolean) = edit { it[Keys.BLUR_THUMBNAILS] = value }
    suspend fun setLoadOriginalInDetail(value: Boolean) = edit { it[Keys.LOAD_ORIGINAL_IN_DETAIL] = value }
    suspend fun setFlagSecure(value: Boolean) = edit { it[Keys.FLAG_SECURE] = value }
    suspend fun setAgeConfirmed(value: Boolean) = edit { it[Keys.AGE_CONFIRMED] = value }

    private suspend fun edit(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        context.settingsDataStore.edit(block)
    }
}
