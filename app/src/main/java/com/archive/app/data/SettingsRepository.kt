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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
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

/**
 * Base URL 规范化的纯函数版本（无 Android 依赖，便于单测）：
 * - 显式 `http(s)://` 保留 scheme/host/port/path（`http://nas:5000` 不再被升级成 https）；
 * - 无 scheme 的 `host[:port][/path]` 整体保留，只补 `https://`；
 * - 纠正伪 scheme（`httoz://pawchive.pw`）与少斜杠（`http:/pawchive.pw`）；
 * - 最后用 OkHttp `toHttpUrlOrNull()` 校验，非法返回 ""。
 */
internal fun normalizeBaseUrlValue(value: String): String {
    val trimmed = value.trim().trimEnd('/')
    if (trimmed.isEmpty()) return ""
    // 只有 scheme 没有主机（http://、https:）不能把 "http:" 当成主机名补成 https://http:
    if (trimmed.equals("http:", ignoreCase = true) || trimmed.equals("https:", ignoreCase = true)) return ""

    // 1) 显式 http(s)://：保留用户写的 scheme（http 不升级成 https）与 host/port/path。
    val explicit = Regex("^(?i)(https?)://(.+)$").find(trimmed)
    if (explicit != null) {
        val scheme = explicit.groupValues[1].lowercase()
        // rest 前多写的斜杠（http:///host）一并修掉
        val rest = explicit.groupValues[2].trimStart('/')
        return validBaseUrl("$scheme://$rest")
    }
    // 1b) http(s) 少写一个斜杠（http:/pawchive.pw）：按 https 规范补全（旧实现会得到 https:///）。
    val oneSlash = Regex("^(?i)https?:/{1,2}(.+)$").find(trimmed)
    if (oneSlash != null) {
        val rest = oneSlash.groupValues[1].trimStart('/')
        return validBaseUrl("https://$rest")
    }

    // 2) 伪 scheme 纠正。只有冒号前缀符合 scheme 语法（不含点，故 host:port 不会进这里）才判断；
    //    冒号后是数字（如 localhost:8080、nas:5000）则是端口，不剥。
    val schemeLike = Regex("^(?i)([a-z][a-z0-9+-]*):(//)?(.*)$").matchEntire(trimmed)
    if (schemeLike != null) {
        val after = schemeLike.groupValues[3].trimStart('/')
        val hadSlashes = schemeLike.groupValues[2].isNotEmpty()
        val isPort = after.isNotEmpty() && after[0].isDigit()
        val looksLikeHost = after.contains('.') ||
            after.startsWith("localhost", ignoreCase = true)
        if (!isPort && (hadSlashes || looksLikeHost)) {
            // httoz://pawchive.pw、httoz:pawchive.pw、http:pawchive.pw、ftp://pawchive.pw
            return validBaseUrl("https://$after")
        }
    }

    // 3) 无 scheme 的 host[:port][/path]（含 IP:port、pawchive.pw:8443/x.y）：整体保留，只补 https://。
    //    「//host」（协议相对）去掉开头的斜杠。
    val hostPath = trimmed.trimStart('/')
    if (hostPath.isEmpty()) return ""
    return validBaseUrl("https://$hostPath")
}

/** 校验候选 Base URL；非法返回 ""（不再让无 scheme/坏端口的地址流到 OkHttp/Coil 抛异常）。 */
private fun validBaseUrl(candidate: String): String =
    if (candidate.toHttpUrlOrNull() != null) candidate else ""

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
     *
     * 规则：
     * - 显式 `http(s)://`（含单标签 host、`nas:5000`、`IP:port`、带路径）**原样保留**，
     *   不再按「host 是否含点」改写 scheme；
     * - 无 scheme 的 `host[:port][/path]` 整体保留，只补 `https://`；`host:port` 的冒号后是端口，
     *   不会被当成伪 scheme 剥掉；
     * - 仅纠正真正的伪 scheme / 少斜杠：`httoz://pawchive.pw`、`httoz:pawchive.pw`、
     *   `http:/pawchive.pw` → `https://pawchive.pw`；
     * - 最后用 OkHttp 的 `toHttpUrlOrNull()` 校验，非法返回 ""。
     */
    fun normalizeBaseUrl(value: String): String = normalizeBaseUrlValue(value)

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
