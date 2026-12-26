package com.archive.app.ui.screens

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioManager
import android.util.LruCache
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.navigation.NavHostController
import coil3.compose.AsyncImage
import com.archive.app.ui.components.ScreenSnapshot
import com.archive.app.ui.components.ThumbImage
import com.archive.app.ui.components.VideoPosterCell
import com.archive.app.ui.components.captureWindowSnapshot
import com.archive.app.ui.components.findHostActivity
import com.archive.app.ui.design.AppCard
import com.archive.app.ui.design.AppEmptyState
import com.archive.app.ui.design.AppIconButton
import com.archive.app.ui.design.AppScaffold
import com.archive.app.ui.design.AppSmallTitle
import com.archive.app.ui.design.AppSpinner
import com.archive.app.ui.design.AppText
import com.archive.app.ui.design.AppTextStyle
import com.archive.app.ui.design.AppTopBar
import com.archive.app.ui.design.appListModifier
import com.archive.app.ui.design.lucide.LucideIcons
import com.archive.app.ui.navigation.Routes
import com.archive.app.ui.theme.LocalPurrColors
import com.archive.app.util.Fmt
import com.archive.core.model.DownloadRecord
import com.archive.core.model.DownloadStatus
import com.archive.data.repository.DownloadCenter
import com.archive.data.repository.DownloadRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 下载中心（重设计）：任务管理 + 已下载文件浏览。
 *
 * - 顶部：进行中 / 暂停 / 失败任务卡（暂停 / 继续 / 取消 / 重试 / 删记录），已完成可一键清空；
 * - 主区：按作品分文件夹浏览下载产物（「未整理」收纳散落文件），文件夹封面取首图；
 * - 文件夹内：图片缩略图、视频播放器、zip 预览（包内图片/视频可直接预览，临时文件预览后即删）、
 *   解压（以压缩包名新建唯一子文件夹，重名加括号编号，支持密码 zip）；
 * - 多选删除（弹窗可选是否删除源文件，默认删）、分享；
 * - 图片大图：左右滑动按排序切换 + 底部缩略图条联动 + 左上角退出；
 * - 文件夹页：返回一次回上一级，支持左边缘右滑返回；
 * - 手机 2 列文件夹 / 3 列文件，平板 3 列 / 4 列并按 1.35x 放大文字。
 */
@HiltViewModel
class DownloadsViewModel @Inject constructor(
    private val downloadCenter: DownloadCenter,
    private val downloadRepository: DownloadRepository,
) : ViewModel() {

    /** 密码输入请求（解压或包内条目预览触发）。entryNames 非空 = 仅解压所选条目。 */
    data class PasswordRequest(
        val zipUri: Uri,
        val zipName: String?,
        val entryName: String?,
        val entryNames: Set<String>? = null,
    )

    /** 已解密到 cache 的包内条目，等 UI 打开查看器 / 播放器。
     *  zipUri / playlist / index 非空时表示来自压缩包内：UI 打开「包内滑动预览」。 */
    data class PreparedEntry(
        val file: File,
        val kind: Int,
        val name: String,
        val size: Long,
        val zipUri: Uri? = null,
        val playlist: List<String> = emptyList(),
        val index: Int = 0,
    )

    val records: StateFlow<List<DownloadRecord>> =
        downloadCenter.observeHistory().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** null = 首次加载中；空列表 = 没有可浏览的下载产物 */
    val folders = MutableStateFlow<List<DownloadRepository.DownloadWorkFolder>?>(null)
    val message = MutableStateFlow<String?>(null)
    val extracting = MutableStateFlow(false)
    val extractDone = MutableStateFlow(0)
    val extractTotal = MutableStateFlow(0)
    /** 正在解压的文件名与大小（抽屉进度卡展示）。 */
    val extractCurrent = MutableStateFlow("")
    val extractCurrentSize = MutableStateFlow(0L)
    val passwordRequest = MutableStateFlow<PasswordRequest?>(null)
    val passwordError = MutableStateFlow(false)
    val preparedEntry = MutableStateFlow<PreparedEntry?>(null)

    /** 解压成功后指向的新作品文件夹名：UI 收到后关闭弹窗并直接打开该文件夹。 */
    val extractedFolder = MutableStateFlow<String?>(null)

    /** 每个压缩包记住的密码（本次会话内）：包内临时预览 / 再次解压不再重复输入。 */
    private val zipPasswords = HashMap<String, String>()

    /** 包内滑动预览产生的 cache 临时文件（按压缩包归组，关闭时统一删除）。 */
    private val zipTemps = HashMap<String, MutableSet<File>>()

    private fun trackTemp(zipUri: Uri, f: File) {
        zipTemps.getOrPut(zipUri.toString()) { mutableSetOf() }.add(f)
    }

    init {
        viewModelScope.launch { runCatching { downloadCenter.selfHealPending() } }
        refresh()
    }

    fun refresh() = viewModelScope.launch {
        val result = withContext(Dispatchers.IO) {
            runCatching { downloadRepository.listDownloadedFolders() }.getOrDefault(emptyList())
        }
        folders.value = result
    }

    fun pause(id: String) = downloadCenter.pause(id)
    fun resume(id: String) = downloadCenter.requestResume(id)
    fun cancel(id: String) = downloadCenter.cancel(id)
    fun retry(id: String) = viewModelScope.launch { runCatching { downloadCenter.retry(id) } }
    fun remove(id: String) = viewModelScope.launch { runCatching { downloadCenter.removeHistory(id) } }
    fun clearCompleted() = viewModelScope.launch {
        records.value
            .filter { it.status == DownloadStatus.COMPLETED || it.status == DownloadStatus.CANCELLED }
            .forEach { runCatching { downloadCenter.removeHistory(it.id) } }
        message.value = "已清空已完成记录"
    }

    private suspend fun removeRecordsMatching(uris: List<Uri>) {
        val uriStrings = uris.map { it.toString() }.toSet()
        records.value
            .filter { it.filePath != null && it.filePath in uriStrings }
            .forEach { runCatching { downloadCenter.removeHistory(it.id) } }
    }

    /** 删除所选：deleteSource = true 删文件本体 + 记录；false 仅删记录（文件保留）。 */
    fun deleteFiles(uris: List<Uri>, deleteSource: Boolean) = viewModelScope.launch {
        val ok = if (deleteSource) {
            withContext(Dispatchers.IO) {
                uris.count { runCatching { downloadRepository.deleteFile(it) }.getOrDefault(false) }
            }
        } else {
            0
        }
        removeRecordsMatching(uris)
        message.value = if (deleteSource) {
            if (ok == uris.size) "已删除 $ok 个文件" else "已删除 $ok / ${uris.size} 个文件"
        } else {
            "已删除下载记录（文件保留）"
        }
        refresh()
    }

    /** 删除整个作品文件夹（可选是否删源文件）。 */
    fun deleteFolder(folder: DownloadRepository.DownloadWorkFolder, deleteSource: Boolean) =
        viewModelScope.launch {
            val uris = folder.files.map { it.uri }
            if (deleteSource) {
                withContext(Dispatchers.IO) {
                    uris.forEach { runCatching { downloadRepository.deleteFile(it) } }
                    runCatching { downloadRepository.deleteDirectory(folder.dirUri) }
                }
            }
            removeRecordsMatching(uris)
            message.value = if (deleteSource) {
                "已删除「${folder.name}」（${uris.size} 个文件）"
            } else {
                "已删除下载记录（文件保留）"
            }
            refresh()
        }

    /** 压缩包元信息（条目列表 + 是否加密）。 */
    suspend fun zipMeta(uri: Uri): DownloadRepository.ZipMeta? = withContext(Dispatchers.IO) {
        runCatching { downloadRepository.zipMeta(uri) }.getOrNull()
    }

    /**
     * 解压 zip：在下载目录以压缩包名（去扩展名）新建唯一子文件夹（重名依次加
     * `作品名(1)(2)…`）。entryNames 为 null 解压全部，非 null 只解压所选条目。
     * 加密包缺密码 / 密码错误时弹出密码输入请求（重试时保留所选的条目）。
     */
    fun extractZip(
        zipUri: Uri,
        zipName: String,
        password: String? = null,
        entryNames: Set<String>? = null,
    ) = viewModelScope.launch {
        passwordRequest.value = null
        passwordError.value = false
        extracting.value = true
        extractDone.value = 0
        extractTotal.value = 0
        extractCurrent.value = ""
        extractCurrentSize.value = 0L
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val target = downloadRepository.resolveZipTargetFolder(zipName)
                val count = downloadRepository.extractZip(
                    zipUri = zipUri,
                    targetSubfolder = target,
                    password = password,
                    entryNames = entryNames,
                    onFile = { name, size ->
                        extractCurrent.value = name
                        extractCurrentSize.value = size
                    },
                    onProgress = { done, total ->
                        extractDone.value = done
                        extractTotal.value = total
                    },
                )
                target to count
            }
        }
        extracting.value = false
        extractCurrent.value = ""
        extractCurrentSize.value = 0L
        result.fold(
            onSuccess = { (target, count) ->
                if (password != null) zipPasswords[zipUri.toString()] = password
                message.value = "解压完成：作品文件夹「$target」（$count 个文件）"
                refresh()
                // 解压完成后：关闭解压 / 密码弹窗并自动打开解压出的文件夹（由 UI 消费）
                extractedFolder.value = target
            },
            onFailure = { e ->
                if (e is DownloadRepository.ZipWrongPasswordException) {
                    passwordError.value = true
                    passwordRequest.value = PasswordRequest(zipUri, zipName, null, entryNames)
                } else {
                    message.value = "解压失败：${e.message ?: "未知错误"}"
                }
            },
        )
    }

    /** 预览压缩包内单个条目：解密到 cache 临时文件，由 UI 打开包内滑动预览。
     *  密码不传时自动使用该压缩包记住的密码（本会话内输入过一次即可）。 */
    fun openZipEntry(zipUri: Uri, entryName: String, size: Long, password: String? = null) =
        viewModelScope.launch {
            passwordError.value = false
            val pwd = password ?: zipPasswords[zipUri.toString()]
            val result = withContext(Dispatchers.IO) {
                runCatching { downloadRepository.zipEntryToTempFile(zipUri, entryName, pwd) }
            }
            result.fold(
                onSuccess = { f ->
                    if (pwd != null) zipPasswords[zipUri.toString()] = pwd
                    trackTemp(zipUri, f)
                    passwordRequest.value = null
                    // 包内媒体条目（图片 / 视频）列表 + 当前位置：左右滑动直接切换预览
                    val media = withContext(Dispatchers.IO) {
                        runCatching { downloadRepository.zipMeta(zipUri) }.getOrNull()
                    }?.entries
                        ?.filter { !it.isDirectory }
                        ?.filter { fileKind(it.name) == KIND_IMAGE || fileKind(it.name) == KIND_VIDEO }
                        ?.map { it.name }
                        .orEmpty()
                    val idx = media.indexOf(entryName)
                    preparedEntry.value = PreparedEntry(
                        file = f,
                        kind = fileKind(entryName),
                        name = entryName,
                        size = size,
                        zipUri = zipUri,
                        playlist = media,
                        index = if (idx >= 0) idx else 0,
                    )
                },
                onFailure = { e ->
                    if (e is DownloadRepository.ZipWrongPasswordException) {
                        passwordError.value = true
                        passwordRequest.value = PasswordRequest(zipUri, null, entryName)
                    } else {
                        message.value = "预览失败：${e.message ?: "未知错误"}"
                    }
                },
            )
        }

    /**
     * 包内条目 → cache 临时文件（滑动预览翻页时按需加载）。
     * 用该压缩包记住的密码；密码错误时弹密码请求并返回 null。
     */
    suspend fun zipEntryFile(zipUri: Uri, entryName: String): File? = withContext(Dispatchers.IO) {
        val pwd = zipPasswords[zipUri.toString()]
        runCatching { downloadRepository.zipEntryToTempFile(zipUri, entryName, pwd) }
            .onSuccess { trackTemp(zipUri, it) }
            .onFailure { e ->
                if (e is DownloadRepository.ZipWrongPasswordException) {
                    passwordError.value = true
                    passwordRequest.value = PasswordRequest(zipUri, null, entryName)
                }
            }
            .getOrNull()
    }

    /** 关闭包内滑动预览：统一清理该压缩包产生的全部临时文件。 */
    fun clearZipTemps(zipUri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        zipTemps.remove(zipUri.toString())?.forEach {
            runCatching { downloadRepository.deleteTempZipEntry(it) }
        }
    }

    fun consumeExtractedFolder() {
        extractedFolder.value = null
    }

    fun consumePreparedEntry() {
        preparedEntry.value = null
    }

    fun cancelPasswordRequest() {
        passwordRequest.value = null
        passwordError.value = false
    }

    /** 预览结束：删除该条目的 cache 临时文件。 */
    fun clearZipTempFile(file: File) = viewModelScope.launch(Dispatchers.IO) {
        runCatching { downloadRepository.deleteTempZipEntry(file) }
    }

    fun clearMessage() {
        message.value = null
    }
}

private fun DownloadRecord.statusLabel(): String = when (status) {
    DownloadStatus.PENDING -> "排队中"
    DownloadStatus.RUNNING -> if (progress > 0) "下载中 $progress%" else "下载中"
    DownloadStatus.PAUSED -> "已暂停（${Fmt.bytes(tempOffset)} 已下载）"
    DownloadStatus.COMPLETED -> "已完成 · ${Fmt.bytes(fileSize)}"
    DownloadStatus.FAILED -> "失败：${errorMessage ?: "未知错误"}"
    DownloadStatus.CANCELLED -> "已取消"
}

private fun DownloadRecord.isRunning() =
    status == DownloadStatus.RUNNING || status == DownloadStatus.PENDING

// ===== 文件类型判定 =====

private const val KIND_IMAGE = 0
private const val KIND_VIDEO = 1
private const val KIND_ZIP = 2
private const val KIND_OTHER = 3

private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "avif", "svg")
private val VIDEO_EXTS = setOf("mp4", "webm", "mkv", "mov", "avi", "m4v", "3gp", "ts")

private fun fileKind(name: String): Int {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        ext in IMAGE_EXTS -> KIND_IMAGE
        ext in VIDEO_EXTS -> KIND_VIDEO
        ext == "zip" -> KIND_ZIP
        else -> KIND_OTHER
    }
}

private fun DownloadRepository.DownloadWorkFolder.firstImage(): DownloadRepository.DownloadedFile? =
    files.firstOrNull { fileKind(it.name) == KIND_IMAGE && it.size > 0 }
        ?: files.firstOrNull { fileKind(it.name) == KIND_VIDEO && it.size > 0 }

/** 统一媒体查看器的一页：图片或视频。url 为 content:// 字符串（本地文件）、
 *  File（已解密的 zip 临时文件）或 null（包内模式，由 loadPage 按需解密）。 */
private data class MediaPage(
    val name: String,
    val kind: Int,
    val url: Any? = null,
    val size: Long = 0,
)

/** 从（可能被包装的）Context 中取宿主 Activity（用于监听前后台生命周期）。 */
private tailrec fun Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** 播放时间格式化：m:ss / h:mm:ss。 */
private fun formatPlayTime(ms: Long): String {
    val totalSeconds = (ms / 1000).coerceAtLeast(0)
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds % 3600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%02d:%02d".format(minutes, seconds)
}

@Composable
fun DownloadsScreen(
    navController: NavHostController,
    viewModel: DownloadsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val records by viewModel.records.collectAsStateWithLifecycle()
    val folders by viewModel.folders.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val extracting by viewModel.extracting.collectAsStateWithLifecycle()
    val extractDone by viewModel.extractDone.collectAsStateWithLifecycle()
    val extractTotal by viewModel.extractTotal.collectAsStateWithLifecycle()
    val extractCurrent by viewModel.extractCurrent.collectAsStateWithLifecycle()
    val extractCurrentSize by viewModel.extractCurrentSize.collectAsStateWithLifecycle()
    val passwordRequest by viewModel.passwordRequest.collectAsStateWithLifecycle()
    val passwordError by viewModel.passwordError.collectAsStateWithLifecycle()
    val preparedEntry by viewModel.preparedEntry.collectAsStateWithLifecycle()
    val extractedFolder by viewModel.extractedFolder.collectAsStateWithLifecycle()

    val configuration = LocalConfiguration.current
    val isTablet = configuration.screenWidthDp >= 600
    val fs = if (isTablet) 1.35f else 1f
    val folderColumns = if (isTablet) 3 else 2
    val fileColumns = if (isTablet) 4 else 3
    val colors = LocalPurrColors.current

    // 当前打开的作品文件夹（null = 主页）
    var openFolderName by rememberSaveable { mutableStateOf<String?>(null) }
    // 多选集合（文件 uri 字符串）
    val selected = remember { mutableStateListOf<String>() }
    val selecting = selected.isNotEmpty()

    // 对话框 / 查看器状态
    // 统一媒体查看器（OPPO 相册式）：图片 / 视频混合翻页，视频页左右滑可切到图片
    var viewerPages by remember { mutableStateOf<List<MediaPage>>(emptyList()) }
    var viewerStartIndex by remember { mutableStateOf(0) }
    // 非 null = 包内模式：条目按需解密临时文件，关闭时统一清理
    var viewerZipUri by remember { mutableStateOf<Uri?>(null) }
    var previewZip by remember { mutableStateOf<DownloadRepository.DownloadedFile?>(null) }
    // 解压完成后通知解压抽屉播放收起动画（抽屉自己滑出后再 onClose）
    var autoCloseZip by remember { mutableStateOf(false) }
    var confirmDeleteFiles by remember { mutableStateOf<List<DownloadRepository.DownloadedFile>?>(null) }
    var confirmDeleteFolder by remember { mutableStateOf<DownloadRepository.DownloadWorkFolder?>(null) }

    // 打开文件夹前截下的主页画面：文件夹页跟手右滑时铺在下方，左侧露出真实上一界面
    var folderSnapshot by remember { mutableStateOf<Bitmap?>(null) }
    // 解压成功 + 抽屉收起后要自动打开的文件夹（等抽屉关闭动画播完再截主页快照）
    var pendingOpenFolder by remember { mutableStateOf<String?>(null) }

    fun openFolderWithSnapshot(name: String) {
        captureWindowSnapshot(context.findHostActivity()?.window) { bmp ->
            if (bmp != null) folderSnapshot = bmp
            openFolderName = name
        }
    }

    val activeFolder = openFolderName?.let { name -> folders?.firstOrNull { it.name == name } }

    DisposableEffect(Unit) {
        onDispose {
            // 离开下载中心时释放上一界面快照，避免长期占用内存
            ScreenSnapshot.current = null
            folderSnapshot = null
        }
    }

    // 文件夹页：系统返回键 / 手势返回到主页文件夹列表（返回一次 = 上一级）
    BackHandler(enabled = activeFolder != null) { openFolderName = null }

    // Toast 提示
    LaunchedEffect(message) {
        message?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
            viewModel.clearMessage()
        }
    }

    // 包内条目解密完成 → 打开统一媒体查看器（图片 / 视频混合翻页）
    LaunchedEffect(preparedEntry) {
        preparedEntry?.let { p ->
            if (p.zipUri != null && p.playlist.isNotEmpty()) {
                // 包内模式：全部媒体条目按需解密
                viewerZipUri = p.zipUri
                viewerStartIndex = p.index
                viewerPages = p.playlist.map { name -> MediaPage(name, fileKind(name)) }
            } else {
                viewerZipUri = null
                viewerStartIndex = 0
                viewerPages = listOf(MediaPage(p.name, p.kind, p.file, p.size))
            }
            viewModel.consumePreparedEntry()
        }
    }

    // 解压成功 → 通知解压抽屉滑出收起；等抽屉完全收起（onClose）后再打开解压出的文件夹
    LaunchedEffect(extractedFolder) {
        extractedFolder?.let { name ->
            pendingOpenFolder = name
            autoCloseZip = true
            viewModel.consumeExtractedFolder()
        }
    }

    // 主页/文件夹页切换时清空多选
    LaunchedEffect(openFolderName) { selected.clear() }

    fun closeViewer() {
        viewerPages.forEach { p -> (p.url as? File)?.let(viewModel::clearZipTempFile) }
        // 包内预览产生的 cache 临时文件统一清理
        viewerZipUri?.let { viewModel.clearZipTemps(it) }
        viewerPages = emptyList()
        viewerZipUri = null
    }

    // 系统打开其他格式文件
    fun openWithSystem(file: DownloadRepository.DownloadedFile) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(file.uri, file.mimeType.ifBlank { "*/*" })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "打开文件"))
        } catch (_: Exception) {
            android.widget.Toast.makeText(context, "没有可打开此文件的应用", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun shareFiles(files: List<DownloadRepository.DownloadedFile>) {
        try {
            if (files.size == 1) {
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = files[0].mimeType.ifBlank { "*/*" }
                    putExtra(Intent.EXTRA_STREAM, files[0].uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "分享文件"))
            } else {
                val streams = java.util.ArrayList<android.os.Parcelable>(files.map { it.uri })
                val send = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                    type = "*/*"
                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, streams)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "分享 ${files.size} 个文件"))
            }
        } catch (_: Exception) {
            android.widget.Toast.makeText(context, "分享失败", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    fun onFileTap(file: DownloadRepository.DownloadedFile) {
        when {
            selecting -> {
                val key = file.uri.toString()
                if (key in selected) selected.remove(key) else selected.add(key)
            }
            fileKind(file.name) == KIND_IMAGE || fileKind(file.name) == KIND_VIDEO -> {
                // 统一媒体查看器：文件夹内图片 + 视频按排序混合翻页
                // —— 视频左右滑可切到图片，图片左右滑也可切到视频
                val media = activeFolder?.files
                    ?.filter { fileKind(it.name) == KIND_IMAGE || fileKind(it.name) == KIND_VIDEO }
                    .orEmpty()
                val start = media.indexOf(file).coerceAtLeast(0)
                viewerZipUri = null
                viewerStartIndex = start
                viewerPages = media.map { MediaPage(it.name, fileKind(it.name), it.uri.toString(), it.size) }
            }
            fileKind(file.name) == KIND_ZIP -> {
                autoCloseZip = false
                previewZip = file
            }
            else -> openWithSystem(file)
        }
    }

    // ===== 整页从左往右滑动返回（顶栏和内容一起跟手平移）=====
    // 文件夹页：滑出后回到下载中心主页；下载中心主页：滑出后返回上一页。
    // 跟手位移直接写 float 状态：之前每次拖动都用协程 snapTo，多个协程在
    // MutatorMutex 上互相取消、且下次拖动读到的是滞后值，手指滑到一半页面位移
    // 却远远落后，松手时按 25% 阈值判断就退回原位。改成同步赋值后完全跟手。
    var backOffset by remember { mutableFloatStateOf(0f) }
    val backScope = rememberCoroutineScope()
    var backBusy by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxSize()
            .background(colors.background),
    ) {
    // 跟手右滑时垫在底下的「上一界面」：
    // - 文件夹页 → 打开文件夹前截下的下载中心主页；
    // - 主页 → 进入下载中心前截下的「我」页面。
    val previousBitmap = if (activeFolder != null) folderSnapshot else ScreenSnapshot.current
    if (previousBitmap != null && !previousBitmap.isRecycled) {
        Image(
            bitmap = previousBitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(activeFolder?.name, selecting) {
                if (selecting) return@pointerInput
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, amount ->
                        if (backBusy) return@detectHorizontalDragGestures
                        change.consume()
                        val max = size.width.coerceAtLeast(1).toFloat()
                        backOffset = (backOffset + amount).coerceIn(0f, max)
                    },
                    onDragEnd = {
                        if (backBusy) return@detectHorizontalDragGestures
                        val max = size.width.coerceAtLeast(1).toFloat()
                        if (backOffset > max * 0.18f) {
                            backBusy = true
                            val start = backOffset
                            backScope.launch {
                                Animatable(start).animateTo(max, tween(180)) {
                                    backOffset = value
                                }
                                if (activeFolder != null) {
                                    // 文件夹 → 主页：本页还在，滑出后归零让主页从左侧回位
                                    openFolderName = null
                                    backOffset = 0f
                                    backBusy = false
                                } else {
                                    // 主页 → 上一页：当前页已滑出，底下露出的是进入前截下的
                                    // 上一界面快照。标记本次为跟手右滑返回，NavHost 不再叠加
                                    // pop 滑动/淡入，切到真实上一页时画面保持一致。
                                    navController.currentBackStackEntry?.savedStateHandle
                                        ?.set(Routes.KEY_SWIPE_BACK_DISMISS, true)
                                    val popped = navController.popBackStack()
                                    if (!popped) {
                                        backOffset = 0f
                                        backBusy = false
                                    }
                                }
                            }
                        } else {
                            val start = backOffset
                            backScope.launch {
                                Animatable(start).animateTo(0f, tween(220)) {
                                    backOffset = value
                                }
                            }
                        }
                    },
                    onDragCancel = {
                        if (!backBusy) {
                            val start = backOffset
                            backScope.launch {
                                Animatable(start).animateTo(0f, tween(180)) {
                                    backOffset = value
                                }
                            }
                        }
                    },
                )
            }
            .graphicsLayer { translationX = backOffset },
    ) {
    AppScaffold(
        topBar = {
            AppTopBar(
                title = activeFolder?.name ?: "下载中心",
                onBack = {
                    if (activeFolder != null) openFolderName = null else navController.popBackStack()
                },
            )
        },
    ) { padding ->
        Box(
            Modifier
                .fillMaxSize()
                .padding(top = padding.calculateTopPadding()),
        ) {
            when {
                // ===== 文件夹内：文件网格 =====
                activeFolder != null -> {
                    Column(Modifier.fillMaxSize()) {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(fileColumns),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .appListModifier(),
                            contentPadding = PaddingValues(
                                start = 10.dp, end = 10.dp, top = 10.dp,
                                bottom = padding.calculateBottomPadding() + if (selecting) 72.dp else 12.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 2.dp, horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "${activeFolder.files.size} 个文件 · " +
                                            Fmt.bytes(activeFolder.files.sumOf { it.size }),
                                        color = colors.textSecondary,
                                        fontSize = (12 * fs).sp,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        "长按文件可多选",
                                        color = colors.textSecondary,
                                        fontSize = (11 * fs).sp,
                                    )
                                }
                            }
                            items(
                                activeFolder.files.size,
                                key = { activeFolder.files[it].uri.toString() },
                            ) { i ->
                                val file = activeFolder.files[i]
                                FileCell(
                                    file = file,
                                    scale = fs,
                                    selected = file.uri.toString() in selected,
                                    selecting = selecting,
                                    onClick = { onFileTap(file) },
                                    onLongClick = {
                                        val key = file.uri.toString()
                                        if (key in selected) selected.remove(key) else selected.add(key)
                                    },
                                )
                            }
                        }
                        if (selecting) {
                            SelectionBar(
                                scale = fs,
                                count = selected.size,
                                totalSize = activeFolder.files
                                    .filter { it.uri.toString() in selected }
                                    .sumOf { it.size },
                                onSelectAll = {
                                    selected.clear()
                                    activeFolder.files.forEach { selected.add(it.uri.toString()) }
                                },
                                onShare = {
                                    shareFiles(activeFolder.files.filter { it.uri.toString() in selected })
                                },
                                onDelete = {
                                    confirmDeleteFiles =
                                        activeFolder.files.filter { it.uri.toString() in selected }
                                },
                            )
                        }
                    }
                }

                // ===== 主页：作品文件夹网格 + 任务区 =====
                else -> {
                    val unfinished = records.filter {
                        it.status == DownloadStatus.RUNNING || it.status == DownloadStatus.PENDING ||
                            it.status == DownloadStatus.PAUSED || it.status == DownloadStatus.FAILED
                    }
                    val finishedCount = records.size - unfinished.size
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(folderColumns),
                        modifier = Modifier
                            .fillMaxSize()
                            .appListModifier(),
                        contentPadding = PaddingValues(
                            start = 12.dp, end = 12.dp,
                            bottom = padding.calculateBottomPadding() + 16.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (unfinished.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                Column(Modifier.padding(vertical = 4.dp)) {
                                    AppSmallTitle("下载任务")
                                    unfinished.forEach { record ->
                                        TaskCard(
                                            record = record,
                                            scale = fs,
                                            onPause = { viewModel.pause(record.id) },
                                            onResume = { viewModel.resume(record.id) },
                                            onCancel = { viewModel.cancel(record.id) },
                                            onRetry = { viewModel.retry(record.id) },
                                            onRemove = { viewModel.remove(record.id) },
                                        )
                                    }
                                }
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                val totalSize = folders.orEmpty().sumOf { f -> f.files.sumOf { it.size } }
                                Text(
                                    "${folders.orEmpty().size} 个作品文件夹 · " + Fmt.bytes(totalSize),
                                    color = colors.textSecondary,
                                    fontSize = (12 * fs).sp,
                                    modifier = Modifier.weight(1f),
                                )
                                if (finishedCount > 0) {
                                    Text(
                                        "清空记录（$finishedCount）",
                                        color = colors.textSecondary,
                                        fontSize = (11 * fs).sp,
                                        modifier = Modifier
                                            .clickable { viewModel.clearCompleted() }
                                            .padding(horizontal = 6.dp, vertical = 4.dp),
                                    )
                                }
                                AppIconButton(
                                    onClick = { viewModel.refresh() },
                                    icon = LucideIcons.refresh,
                                    contentDescription = "刷新",
                                )
                            }
                        }
                        val list = folders.orEmpty()
                        if (folders != null && list.isEmpty() && unfinished.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }) {
                                AppEmptyState("没有已下载的文件\n先在 设置 → 下载 里选择下载目录，再到帖子详情点下载")
                            }
                        }
                        items(list.size, key = { list[it].name }) { i ->
                            val folder = list[i]
                            FolderCard(
                                folder = folder,
                                scale = fs,
                                onClick = { openFolderWithSnapshot(folder.name) },
                                onLongClick = { confirmDeleteFolder = folder },
                            )
                        }
                    }
                }
            }
        }
    }
    }
    }

    // ===== 统一媒体查看器（OPPO 相册式：图片 / 视频混合翻页 + MX 视频页） =====
    if (viewerPages.isNotEmpty()) {
        MediaViewerDialog(
            pages = viewerPages,
            startIndex = viewerStartIndex,
            zipUri = viewerZipUri,
            loadPage = { page ->
                viewerZipUri?.let { zipUri -> viewModel.zipEntryFile(zipUri, page.name) }
            },
            onClose = { closeViewer() },
        )
    }

    // ===== 压缩包解压抽屉 =====
    previewZip?.let { file ->
        ZipPreviewDialog(
            file = file,
            extracting = extracting,
            extractDone = extractDone,
            extractTotal = extractTotal,
            extractCurrent = extractCurrent,
            extractCurrentSize = extractCurrentSize,
            autoClose = autoCloseZip,
            loadMeta = { viewModel.zipMeta(file.uri) },
            onExtract = { entryNames -> viewModel.extractZip(file.uri, file.name, entryNames = entryNames) },
            onEntryPreview = { entryName, size ->
                viewModel.openZipEntry(file.uri, entryName, size)
            },
            onClose = {
                previewZip = null
                autoCloseZip = false
                pendingOpenFolder?.let { name ->
                    pendingOpenFolder = null
                    openFolderWithSnapshot(name)
                }
            },
        )
    }

    // ===== 删除确认（是否删除源文件，默认勾选） =====
    confirmDeleteFiles?.let { files ->
        ConfirmDeleteDialog(
            title = "删除 ${files.size} 个文件？",
            text = "将移除所选下载记录。",
            onConfirm = { deleteSource ->
                viewModel.deleteFiles(files.map { it.uri }, deleteSource)
                selected.clear()
                confirmDeleteFiles = null
            },
            onDismiss = { confirmDeleteFiles = null },
        )
    }
    confirmDeleteFolder?.let { folder ->
        ConfirmDeleteDialog(
            title = "删除「${folder.name}」？",
            text = "将移除该作品文件夹内 ${folder.files.size} 个文件的下载记录。",
            onConfirm = { deleteSource ->
                viewModel.deleteFolder(folder, deleteSource)
                confirmDeleteFolder = null
            },
            onDismiss = { confirmDeleteFolder = null },
        )
    }

    // ===== 压缩包密码输入（居中卡片，适配手机 / 平板） =====
    passwordRequest?.let { request ->
        var password by remember(request) { mutableStateOf("") }
        var showPassword by remember(request) { mutableStateOf(false) }
        val colors = LocalPurrColors.current
        val ps = if (isTablet) 1.2f else 1f
        Dialog(
            onDismissRequest = { if (!extracting) viewModel.cancelPasswordRequest() },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    Modifier
                        .widthIn(max = 400.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(colors.surfaceContainer)
                        .padding(horizontal = 20.dp, vertical = 22.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 锁图标
                    Box(
                        Modifier
                            .size((52 * ps).dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0x1AD97706)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = LucideIcons.lock,
                            contentDescription = null,
                            tint = Color(0xFFD97706),
                            modifier = Modifier.size((24 * ps).dp),
                        )
                    }
                    Text(
                        "该压缩包已加密",
                        color = colors.textPrimary,
                        fontSize = (16 * ps).sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                    Text(
                        (request.zipName ?: request.entryName ?: "").let { name ->
                            if (request.entryName != null) "预览「$name」需要密码"
                            else "解压「$name」需要密码"
                        },
                        color = colors.textSecondary,
                        fontSize = (11 * ps).sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    // 错误提示条
                    if (passwordError) {
                        Text(
                            "密码错误或未输入，请重试",
                            color = Color.White,
                            fontSize = (11 * ps).sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color(0xFFB3403A))
                                .padding(vertical = 7.dp),
                        )
                    }
                    // 密码框：左侧锁图标 + 右侧显示 / 隐藏
                    var focused by remember(request) { mutableStateOf(false) }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(colors.surfaceContainerHigh)
                            .border(
                                width = 1.5.dp,
                                color = when {
                                    passwordError -> Color(0xFFB3403A)
                                    focused -> colors.primary
                                    else -> Color.Transparent
                                },
                                shape = RoundedCornerShape(10.dp),
                            ),
                    ) {
                        OutlinedTextField(
                            value = password,
                            onValueChange = { password = it },
                            singleLine = true,
                            placeholder = { Text("请输入密码", fontSize = (12 * ps).sp, color = colors.textSecondary) },
                            visualTransformation =
                                if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                            ),
                            leadingIcon = {
                                Icon(
                                    LucideIcons.lock,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size((16 * ps).dp),
                                )
                            },
                            trailingIcon = {
                                IconButton(onClick = { showPassword = !showPassword }) {
                                    Icon(
                                        if (showPassword) LucideIcons.eyeOff else LucideIcons.eye,
                                        contentDescription = if (showPassword) "隐藏密码" else "显示密码",
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size((16 * ps).dp),
                                    )
                                }
                            },
                            colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { focused = it.isFocused },
                        )
                    }
                    Text(
                        "密码仅本次使用，不会保存",
                        color = colors.textSecondary,
                        fontSize = (10 * ps).sp,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    // 主按钮：解压 / 重试解压
                    Text(
                        if (passwordError) "重试解压" else "解压",
                        color = Color.White,
                        fontSize = (13 * ps).sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp)
                            .clip(RoundedCornerShape(22.dp))
                            .background(colors.primary)
                            .clickable {
                                if (password.isBlank()) return@clickable
                                if (request.entryName != null) {
                                    viewModel.openZipEntry(
                                        request.zipUri,
                                        request.entryName,
                                        0L,
                                        password,
                                    )
                                } else {
                                    viewModel.extractZip(
                                        request.zipUri,
                                        request.zipName ?: "未命名",
                                        password,
                                        request.entryNames,
                                    )
                                }
                            }
                            .padding(vertical = (11 * ps).dp),
                    )
                    Text(
                        "取消",
                        color = colors.textSecondary,
                        fontSize = (12 * ps).sp,
                        modifier = Modifier
                            .clickable { viewModel.cancelPasswordRequest() }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

// ===== 组件 =====

/** 主页作品文件夹卡片：首图封面 + 「N 个文件」角标 + 名字/大小。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderCard(
    folder: DownloadRepository.DownloadWorkFolder,
    scale: Float,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalPurrColors.current
    val cover = folder.firstImage()
    val hasZip = folder.files.any { fileKind(it.name) == KIND_ZIP }
    AppCard(modifier = Modifier.padding(0.dp)) {
        Column(
            Modifier
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .background(colors.surfaceContainerHigh),
            ) {
                if (cover != null) {
                    if (fileKind(cover.name) == KIND_VIDEO) {
                        VideoThumb(
                            url = cover.uri.toString(),
                            modifier = Modifier.fillMaxSize(),
                            contentDescription = folder.name,
                        )
                    } else {
                        ThumbImage(
                            url = cover.uri.toString(),
                            modifier = Modifier.fillMaxSize(),
                            contentDescription = folder.name,
                            blurredOverride = false,
                            cornerRadius = 0,
                        )
                    }
                } else {
                    Icon(
                        imageVector = LucideIcons.folder,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size((40 * scale).dp),
                    )
                }
                if (hasZip) {
                    Text(
                        "含压缩包",
                        color = Color.White,
                        fontSize = (9 * scale).sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding((7 * scale).dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFFD97706))
                            .padding(horizontal = (7 * scale).dp, vertical = (2 * scale).dp),
                    )
                }
                Text(
                    "${folder.files.size} 个文件",
                    color = Color.White,
                    fontSize = (9 * scale).sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding((7 * scale).dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0x88000000))
                        .padding(horizontal = (7 * scale).dp, vertical = (3 * scale).dp),
                )
            }
            Column(Modifier.padding(horizontal = (8 * scale).dp, vertical = (6 * scale).dp)) {
                Text(
                    folder.name,
                    color = colors.textPrimary,
                    fontSize = (12 * scale).sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    Fmt.bytes(folder.files.sumOf { it.size }),
                    color = colors.textSecondary,
                    fontSize = (10 * scale).sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

/** 文件夹内单个文件格：图片缩略图 / 视频播放角标 / 压缩包徽标 / 多选对勾。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileCell(
    file: DownloadRepository.DownloadedFile,
    scale: Float,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val colors = LocalPurrColors.current
    val kind = fileKind(file.name)
    Column {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape((10 * scale).dp))
                .background(colors.surfaceContainerHigh)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        ) {
            when (kind) {
                KIND_IMAGE -> ThumbImage(
                    url = file.uri.toString(),
                    modifier = Modifier.fillMaxSize(),
                    contentDescription = file.name,
                    blurredOverride = false,
                    cornerRadius = 0,
                )
                KIND_VIDEO -> {
                    // 视频首帧缩略图（MediaMetadataRetriever 解码本地视频），中央叠加播放角标
                    VideoThumb(
                        url = file.uri.toString(),
                        modifier = Modifier.fillMaxSize(),
                        contentDescription = file.name,
                    )
                    Box(
                        Modifier
                            .align(Alignment.Center)
                            .size((34 * scale).dp)
                            .clip(CircleShape)
                            .background(Color(0x99000000)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = LucideIcons.play,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier
                                .size((18 * scale).dp)
                                .padding((2 * scale).dp),
                        )
                    }
                }
                KIND_ZIP -> Icon(
                    imageVector = LucideIcons.downloads,
                    contentDescription = null,
                    tint = Color(0xFFD97706),
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size((30 * scale).dp),
                )
                else -> Icon(
                    imageVector = LucideIcons.folder,
                    contentDescription = null,
                    tint = colors.textSecondary,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size((26 * scale).dp),
                )
            }
            if (selecting) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding((6 * scale).dp)
                        .size((20 * scale).dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (selected) colors.primary else Color(0x66000000),
                        )
                        .padding((3 * scale).dp),
                ) {
                    if (selected) {
                        Icon(
                            imageVector = LucideIcons.check,
                            contentDescription = "已选",
                            tint = Color.White,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
        Text(
            file.name,
            color = colors.textPrimary,
            fontSize = (10 * scale).sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = (4 * scale).dp),
        )
        Text(
            Fmt.bytes(file.size),
            color = colors.textSecondary,
            fontSize = (9 * scale).sp,
            maxLines = 1,
        )
    }
}

/** 多选模式底部操作条：全选 / 分享 / 删除。 */
@Composable
private fun SelectionBar(
    scale: Float,
    count: Int,
    totalSize: Long,
    onSelectAll: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = LocalPurrColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .padding(horizontal = (12 * scale).dp, vertical = (10 * scale).dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "已选 $count 项 · ${Fmt.bytes(totalSize)}",
            color = colors.textPrimary,
            fontSize = (12 * scale).sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        Text(
            "全选",
            color = colors.primary,
            fontSize = (12 * scale).sp,
            modifier = Modifier
                .clickable(onClick = onSelectAll)
                .padding(horizontal = (8 * scale).dp, vertical = (6 * scale).dp),
        )
        AppIconButton(
            onClick = onShare,
            icon = LucideIcons.forward,
            contentDescription = "分享所选",
        )
        AppIconButton(
            onClick = onDelete,
            icon = LucideIcons.delete,
            contentDescription = "删除所选",
        )
    }
}

/** 删除确认弹窗：附「同时删除源文件」勾选框，默认勾选。 */
@Composable
private fun ConfirmDeleteDialog(
    title: String,
    text: String,
    onConfirm: (deleteSource: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var deleteSource by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(text)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .clickable { deleteSource = !deleteSource },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = deleteSource, onCheckedChange = { deleteSource = it })
                    Text(
                        "同时删除源文件（文件本体）",
                        fontSize = 13.sp,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
                if (!deleteSource) {
                    Text(
                        "仅删除下载记录，文件仍保留在设备上",
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(deleteSource) }) { Text("删除") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/** 下载任务卡：名字 + 状态 + 进度条 + 操作按钮。 */
@Composable
private fun TaskCard(
    record: DownloadRecord,
    scale: Float,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = LocalPurrColors.current
    AppCard(modifier = Modifier.padding(vertical = 4.dp)) {
        Column(Modifier.fillMaxWidth().padding((10 * scale).dp)) {
            Text(
                record.fileName,
                color = colors.textPrimary,
                fontSize = (13 * scale).sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                record.statusLabel(),
                color = colors.textSecondary,
                fontSize = (11 * scale).sp,
                modifier = Modifier.padding(top = (2 * scale).dp),
            )
            if (record.status == DownloadStatus.RUNNING && record.progress > 0) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = (6 * scale).dp)
                        .height((4 * scale).dp)
                        .clip(RoundedCornerShape(50))
                        .background(colors.surfaceContainerHigh),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(record.progress / 100f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(50))
                            .background(colors.primary),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End,
            ) {
                when (record.status) {
                    DownloadStatus.RUNNING, DownloadStatus.PENDING -> {
                        AppIconButton(onClick = onPause, icon = LucideIcons.pause, contentDescription = "暂停")
                        AppIconButton(onClick = onCancel, icon = LucideIcons.close, contentDescription = "取消")
                    }
                    DownloadStatus.PAUSED -> {
                        AppIconButton(onClick = onResume, icon = LucideIcons.play, contentDescription = "继续")
                        AppIconButton(onClick = onCancel, icon = LucideIcons.close, contentDescription = "取消")
                    }
                    DownloadStatus.FAILED -> {
                        AppIconButton(onClick = onRetry, icon = LucideIcons.refresh, contentDescription = "重试")
                        AppIconButton(onClick = onCancel, icon = LucideIcons.close, contentDescription = "取消")
                    }
                    else -> {
                        AppIconButton(onClick = onRemove, icon = LucideIcons.delete, contentDescription = "删除记录")
                    }
                }
            }
        }
    }
}

// ===== 对话框 =====

// ===== 对话框 =====

/**
 * 统一媒体查看器（OPPO 相册式重做）：
 * - 图片 / 视频混合 HorizontalPager 翻页：**视频左右滑可切到图片，图片左右滑也可切到视频**；
 * - 单击呼出 / 隐藏顶栏 + 底部胶片条；图片双击放大 / 还原（放大后可拖动、双指微调）；
 * - 视频页 MX Player 式：双击左右 ±10 秒、双击中间暂停 / 继续、长按 2x、
 *   上滑左半屏亮度 / 右半屏音量、**从上往下滑动跟手退出**、可锁定手势；
 * - 下滑退出对图片页同样生效（跟手 + 滑出动画）；
 * - 包内模式（zipUri != null）：条目按需解密临时文件，关闭统一清理。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaViewerDialog(
    pages: List<MediaPage>,
    startIndex: Int,
    zipUri: Uri?,
    loadPage: suspend (MediaPage) -> File?,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalPurrColors.current
    val view = LocalView.current
    val dialogWindow = remember { (view.parent as? DialogWindowProvider)?.window }
    val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
    val maxVolume = remember {
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
    }
    val initialVolume = remember { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: maxVolume }
    val initialBrightness = remember {
        val win = dialogWindow?.attributes?.screenBrightness ?: -1f
        if (win > 0f) {
            win
        } else {
            runCatching {
                android.provider.Settings.System.getInt(
                    context.contentResolver,
                    android.provider.Settings.System.SCREEN_BRIGHTNESS,
                ) / 255f
            }.getOrDefault(0.5f).coerceIn(0.02f, 1f)
        }
    }

    val pagerState = rememberPagerState(initialPage = startIndex.coerceIn(0, pages.lastIndex)) {
        pages.size
    }
    val scope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage
    val currentKind = pages[currentPage].kind

    // ===== 状态 =====
    var uiVisible by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var brightnessValue by remember { mutableFloatStateOf(initialBrightness) }
    var volumeValue by remember { mutableIntStateOf(initialVolume) }
    var showBrightnessHud by remember { mutableStateOf(false) }
    var showVolumeHud by remember { mutableStateOf(false) }
    // 图片页缩放（当前页共享；翻页自动复位）。
    // 捏合缩放直接写 float 状态（手势里立即生效、不起协程），双击/复位用 Animatable 补动画
    var imageScale by remember { mutableFloatStateOf(1f) }
    var imageOffset by remember { mutableStateOf(Offset.Zero) }
    val zoomed = imageScale > 1.01f
    // 视频页当前播放器与播放状态（手势 / 控制条要用）
    var activePlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var activePlaying by remember { mutableStateOf(false) }
    var activeBuffering by remember { mutableStateOf(false) }
    var videoPosition by remember { mutableLongStateOf(0L) }
    var videoDuration by remember { mutableLongStateOf(0L) }
    var seekDragging by remember { mutableStateOf(false) }
    // 下滑退出跟手位移：直接用 float 状态更新（不再每个触摸点都启动协程 snapTo，
    // 否则快速滑动时会明显跟不上手指），松手时再用 animate 补完回弹 / 退出动画
    var exitOffset by remember { mutableFloatStateOf(0f) }
    var exitClosing by remember { mutableStateOf(false) }
    var boxHeight by remember { mutableIntStateOf(0) }
    // 长按 2x 提示是否常驻（按住期间一直显示，松手才消失）
    var feedbackHold by remember { mutableStateOf(false) }

    LaunchedEffect(pagerState.currentPage) {
        imageScale = 1f
        imageOffset = Offset.Zero
        // 翻页后解除锁定，避免在视频页锁定后翻到图片页一直锁着手势
        locked = false
        // 离开视频页时清空当前播放器引用（播放器本体由 VideoPage 释放）
        if (pages.getOrNull(pagerState.currentPage)?.kind != KIND_VIDEO) {
            activePlayer = null
        }
    }
    LaunchedEffect(feedback, feedbackHold) {
        if (feedback != null && !feedbackHold) {
            delay(700)
            if (!feedbackHold) feedback = null
        }
    }
    // 视频播放中 3 秒自动隐藏控制层（MX 风格）
    LaunchedEffect(uiVisible, activePlaying, locked, currentPage) {
        if (uiVisible && activePlaying && !locked) {
            delay(3000)
            uiVisible = false
        }
    }
    LaunchedEffect(showBrightnessHud) {
        if (showBrightnessHud) {
            delay(900)
            showBrightnessHud = false
        }
    }
    LaunchedEffect(showVolumeHud) {
        if (showVolumeHud) {
            delay(900)
            showVolumeHud = false
        }
    }
    // 亮度只作用于查看器窗口
    LaunchedEffect(brightnessValue) {
        dialogWindow?.attributes = dialogWindow?.attributes?.apply {
            screenBrightness = brightnessValue.coerceIn(0.02f, 1f)
        }
    }
    // 视频进度轮询
    LaunchedEffect(activePlayer) {
        while (true) {
            activePlayer?.let { p ->
                if (!seekDragging) videoPosition = p.currentPosition
                videoDuration = p.duration.coerceAtLeast(0L)
            }
            delay(400)
        }
    }
    fun seekBy(player: ExoPlayer, deltaMs: Long) {
        val target = player.currentPosition + deltaMs
        player.seekTo(
            if (player.duration > 0) target.coerceIn(0L, player.duration) else target.coerceAtLeast(0L),
        )
    }

    // 退到后台 / 息屏 / 返回桌面时自动暂停，回到前台不自动续播（停在暂停状态）
    val hostActivity = remember(context) { context.findActivity() }
    val hostLifecycle = (hostActivity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
    DisposableEffect(hostLifecycle, activePlayer) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) {
                activePlayer?.pause()
            }
        }
        hostLifecycle?.addObserver(observer)
        onDispose { hostLifecycle?.removeObserver(observer) }
    }

    Dialog(
        onDismissRequest = { if (!locked) onClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { boxHeight = it.height }
                .graphicsLayer {
                    translationY = exitOffset
                    alpha = 1f - (exitOffset / boxHeight.coerceAtLeast(1).toFloat()) * 0.4f
                },
        ) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = !zoomed && !locked,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val p = pages[page]
                val pageKind = p.kind
                val isCurrent = page == pagerState.currentPage
                Box(Modifier.fillMaxSize()) {
                    if (pageKind == KIND_IMAGE) {
                        ImagePage(
                            page = p,
                            loadPage = loadPage,
                            scale = imageScale,
                            offset = imageOffset,
                        )
                    } else {
                        VideoPage(
                            page = p,
                            loadPage = loadPage,
                            isActive = isCurrent,
                            onPlayerActive = { player ->
                                if (player != null) {
                                    activePlayer = player
                                } else if (pages.getOrNull(pagerState.currentPage)?.kind != KIND_VIDEO) {
                                    // 仅当已离开视频页（如翻到图片）才清空，避免向左翻页时序覆盖新播放器
                                    activePlayer = null
                                }
                            },
                            onPlayingChange = {
                                activePlaying = it
                                activeBuffering = false
                            },
                            onBufferingChange = { activeBuffering = it },
                        )
                    }

                    // ===== 本页手势层：单击 / 双击 / 长按 2x / 双指缩放 / 纵向手势与下滑退出 =====
                    // 放在 Pager 页内部：横向拖动不消费，交给 HorizontalPager 跟手翻页。
                    // 图片页常驻本层（放大后也由这里接管平移与双指缩放），保证从 1x 捏合放大
                    // 到放大后拖动是同一个连续手势，不会因为层被移除而中断。
                    if (isCurrent) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .pointerInput(pageKind, locked) {
                                    var longPressConsumedTap = false
                                    detectTapGestures(
                                        onTap = {
                                            if (longPressConsumedTap) longPressConsumedTap = false
                                            else uiVisible = !uiVisible
                                        },
                                        onDoubleTap = { offset ->
                                            if (locked) return@detectTapGestures
                                            if (pageKind == KIND_IMAGE) {
                                                // 双击放大 / 还原
                                                scope.launch {
                                                    if (imageScale > 1.01f) {
                                                        Animatable(imageScale)
                                                            .animateTo(1f, tween(200)) {
                                                                imageScale = value
                                                            }
                                                        imageOffset = Offset.Zero
                                                    } else {
                                                        Animatable(imageScale)
                                                            .animateTo(2.5f, tween(200)) {
                                                                imageScale = value
                                                            }
                                                    }
                                                }
                                            } else {
                                                val player = activePlayer ?: return@detectTapGestures
                                                val w = size.width
                                                when {
                                                    // 双击左侧 = 后退 10 秒
                                                    offset.x < w / 3f -> {
                                                        seekBy(player, -10_000L)
                                                        feedback = "后退 10 秒"
                                                    }
                                                    // 双击右侧 = 快进 10 秒
                                                    offset.x > w * 2f / 3f -> {
                                                        seekBy(player, 10_000L)
                                                        feedback = "快进 10 秒"
                                                    }
                                                    // 双击中间 = 暂停 / 继续（不弹文字提示，中央三角显示状态）
                                                    else -> {
                                                        if (player.isPlaying) player.pause()
                                                        else player.play()
                                                    }
                                                }
                                            }
                                        },
                                        onPress = {
                                            if (locked || pageKind != KIND_VIDEO) return@detectTapGestures
                                            val player = activePlayer ?: return@detectTapGestures
                                            // 长按 = 2 倍速，持续到松开才恢复 1x；
                                            // 提示文字在按住期间常驻显示，松手才消失
                                            val boostJob = scope.launch {
                                                delay(350)
                                                longPressConsumedTap = true
                                                player.setPlaybackSpeed(2f)
                                                feedbackHold = true
                                                feedback = "2x 倍速播放"
                                            }
                                            try {
                                                awaitRelease()
                                            } finally {
                                                boostJob.cancel()
                                                if (feedbackHold) {
                                                    feedbackHold = false
                                                    feedback = null
                                                }
                                                player.setPlaybackSpeed(1f)
                                            }
                                        },
                                    )
                                }
                                .pointerInput(pageKind, locked) {
                                    if (locked) return@pointerInput
                                    // 统一方向判定：
                                    // - 横向为主 → 不消费，完全交给 HorizontalPager 翻页；
                                    // - 图片：双指缩放（1x~5x）/ 放大后单指平移 / 未放大时单指下滑跟手退出；
                                    //   图片页不再把上下滑当作亮度音量（那是视频页的 MX 手势）
                                    // - 视频：单指下滑退出，上滑左半屏亮度、右半屏音量
                                    awaitEachGesture {
                                        val down = awaitFirstDown(requireUnconsumed = false)
                                        // 0 未定 / 1 下滑退出 / 2 亮度 / 3 音量 / 4 图片平移 / 5 图片双指缩放
                                        var mode = 0
                                        var velY = 0f
                                        var lastT = 0L
                                        var lastY = 0f
                                        var startVol = maxVolume
                                        var startBri = brightnessValue
                                        var prevCentroid = Offset.Zero
                                        var prevDistance = 0f
                                        val slop = viewConfiguration.touchSlop
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            if (exitClosing) break
                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.isEmpty()) break

                                            // ── 图片双指：捏合缩放 + 双指平移（以双指中点为焦点）──
                                            if (pageKind == KIND_IMAGE && pressed.size >= 2) {
                                                val a = pressed[0].position
                                                val b = pressed[1].position
                                                val centroid = Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f)
                                                val dist = (a - b).getDistance().coerceAtLeast(1f)
                                                if (mode != 5) {
                                                    mode = 5
                                                    // 进入缩放前先把可能已产生的下滑位移清掉
                                                    exitOffset = 0f
                                                } else {
                                                    val oldScale = imageScale
                                                    val newScale = (oldScale * dist / prevDistance)
                                                        .coerceIn(1f, 5f)
                                                    val k = newScale / oldScale
                                                    val cx = size.width / 2f
                                                    val cy = size.height / 2f
                                                    val pan = centroid - prevCentroid
                                                    var ox = pan.x + (prevCentroid.x - cx) * (1f - k) +
                                                        imageOffset.x * k
                                                    var oy = pan.y + (prevCentroid.y - cy) * (1f - k) +
                                                        imageOffset.y * k
                                                    if (newScale <= 1.001f) {
                                                        ox = 0f
                                                        oy = 0f
                                                    } else {
                                                        val maxX =
                                                            (size.width * (newScale - 1f) / 2f).coerceAtLeast(0f)
                                                        val maxY =
                                                            (size.height * (newScale - 1f) / 2f).coerceAtLeast(0f)
                                                        ox = ox.coerceIn(-maxX, maxX)
                                                        oy = oy.coerceIn(-maxY, maxY)
                                                    }
                                                    imageScale = newScale
                                                    imageOffset = Offset(ox, oy)
                                                }
                                                prevCentroid = centroid
                                                prevDistance = dist
                                                event.changes.forEach { it.consume() }
                                                continue
                                            }
                                            // 视频页出现双指：放弃当前模式且不消费
                                            if (pressed.size >= 2) {
                                                if (mode == 1) exitOffset = 0f
                                                mode = -1
                                                continue
                                            }
                                            // 双指缩放中抬起一根手指：结束本次手势
                                            if (mode == 5) break

                                            val change = event.changes.firstOrNull { it.id == down.id }
                                                ?: break
                                            val dx = change.position.x - down.position.x
                                            val dy = change.position.y - down.position.y
                                            if (mode == 0) {
                                                if (abs(dx) > slop || abs(dy) > slop) {
                                                    if (pageKind == KIND_IMAGE && imageScale > 1.01f) {
                                                        // 放大态：任意方向单指拖动都是平移画面
                                                        mode = 4
                                                    } else if (abs(dx) > abs(dy)) {
                                                        // 横向翻页：不消费事件，完全交给 HorizontalPager
                                                        break
                                                    } else if (pageKind == KIND_IMAGE) {
                                                        if (dy > 0f) {
                                                            mode = 1
                                                            lastT = change.uptimeMillis
                                                            lastY = change.position.y
                                                        } else {
                                                            mode = -1
                                                        }
                                                    } else {
                                                        mode = when {
                                                            dy > 0f -> {
                                                                lastT = change.uptimeMillis
                                                                lastY = change.position.y
                                                                1
                                                            }
                                                            down.position.x < size.width / 2f -> 2
                                                            else -> 3
                                                        }
                                                    }
                                                    startVol = audioManager
                                                        ?.getStreamVolume(AudioManager.STREAM_MUSIC)
                                                        ?: maxVolume
                                                    startBri = brightnessValue
                                                } else {
                                                    if (!change.pressed) break
                                                    continue
                                                }
                                            }
                                            if (!change.pressed) break
                                            when (mode) {
                                                1 -> {
                                                    val dt = change.uptimeMillis - lastT
                                                    if (dt > 0) {
                                                        val inst =
                                                            (change.position.y - lastY) * 1000f / dt
                                                        velY = if (velY == 0f) inst
                                                        else velY * 0.6f + inst * 0.4f
                                                        lastT = change.uptimeMillis
                                                        lastY = change.position.y
                                                    }
                                                    val max = size.height.coerceAtLeast(1).toFloat()
                                                    exitOffset = dy.coerceIn(0f, max)
                                                }
                                                4 -> {
                                                    // 放大后单指拖动画面（限制在图片边界内）
                                                    val s = imageScale
                                                    val maxX = (size.width * (s - 1f) / 2f)
                                                        .coerceAtLeast(0f)
                                                    val maxY = (size.height * (s - 1f) / 2f)
                                                        .coerceAtLeast(0f)
                                                    imageOffset = Offset(
                                                        (imageOffset.x +
                                                            change.position.x - change.previousPosition.x)
                                                            .coerceIn(-maxX, maxX),
                                                        (imageOffset.y +
                                                            change.position.y - change.previousPosition.y)
                                                            .coerceIn(-maxY, maxY),
                                                    )
                                                }
                                                2 -> {
                                                    brightnessValue =
                                                        (startBri + (-dy / size.height))
                                                            .coerceIn(0.02f, 1f)
                                                    showBrightnessHud = true
                                                }
                                                3 -> {
                                                    val v = (startVol + (-dy / size.height) * maxVolume)
                                                        .toInt().coerceIn(0, maxVolume)
                                                    audioManager?.setStreamVolume(
                                                        AudioManager.STREAM_MUSIC, v, 0,
                                                    )
                                                    volumeValue = v
                                                    showVolumeHud = true
                                                }
                                            }
                                            if (mode in 1..4) change.consume()
                                        }
                                        if (mode == 1) {
                                            val max = size.height.coerceAtLeast(1).toFloat()
                                            // 轻轻往下一滑就退出：位移超过 1/16 屏高，或轻甩（速度够快）即关闭
                                            val quickFlick =
                                                velY > 650f && exitOffset > max * 0.012f
                                            if (exitOffset > max * 0.06f || quickFlick) {
                                                if (!exitClosing) {
                                                    exitClosing = true
                                                    scope.launch {
                                                        Animatable(exitOffset).animateTo(max, tween(180)) {
                                                            exitOffset = value
                                                        }
                                                        onClose()
                                                    }
                                                }
                                            } else {
                                                scope.launch {
                                                    Animatable(exitOffset).animateTo(0f, tween(220)) {
                                                        exitOffset = value
                                                    }
                                                }
                                            }
                                        }
                                    }
                                },
                        )
                    }
                }
            }

            // ===== 手势反馈 =====
            // 长按 2 倍速提示上移约 1/4 屏高，避免和画面中心撞在一起
            val screenQuarter = LocalConfiguration.current.screenHeightDp.dp * 0.25f
            feedback?.let { text ->
                Text(
                    text,
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .offset(y = if (feedbackHold) -screenQuarter else 0.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.Black.copy(alpha = 0.6f))
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (showBrightnessHud) {
                GestureHud(
                    icon = LucideIcons.sun,
                    valueText = "${(brightnessValue * 100).toInt()}%",
                    fraction = brightnessValue,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            if (showVolumeHud) {
                GestureHud(
                    icon = LucideIcons.volume,
                    valueText = "${volumeValue * 100 / maxVolume}%",
                    fraction = volumeValue.toFloat() / maxVolume,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            if (currentKind == KIND_VIDEO && activeBuffering) {
                AppSpinner(
                    size = 36.dp,
                    strokeWidth = 3.dp,
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
            // 视频暂停时中央播放三角（纯标志，不拦截手势：双击中间切换播放 / 暂停）
            if (currentKind == KIND_VIDEO && !activePlaying && !activeBuffering) {
                Box(
                    Modifier
                        .align(Alignment.Center)
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.4f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = LucideIcons.play,
                        contentDescription = "已暂停",
                        tint = Color.White,
                        modifier = Modifier.size(30.dp),
                    )
                }
            }
            // 锁定：只留解锁按钮
            if (locked && uiVisible) {
                Box(Modifier.align(Alignment.Center)) {
                    VideoCircleButton(
                        icon = LucideIcons.lock,
                        contentDescription = "解锁",
                    ) {
                        locked = false
                        uiVisible = true
                    }
                }
            }

            // ===== 顶栏（单击呼出 / 隐藏）=====
            androidx.compose.animation.AnimatedVisibility(
                visible = uiVisible,
                enter = androidx.compose.animation.fadeIn(tween(180)),
                exit = androidx.compose.animation.fadeOut(tween(180)),
                modifier = Modifier.align(Alignment.TopStart),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppIconButton(
                        onClick = onClose,
                        icon = LucideIcons.close,
                        contentDescription = "关闭",
                        tint = Color.White,
                    )
                    Text(
                        "${currentPage + 1} / ${pages.size} · ${pages[currentPage].name}",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 4.dp),
                    )
                }
            }

            // ===== 视频控制条（MX 风格底栏）=====
            if (currentKind == KIND_VIDEO && uiVisible && !locked) {
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.35f))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VideoCircleButton(
                        icon = if (activePlaying) LucideIcons.pause else LucideIcons.play,
                        contentDescription = if (activePlaying) "暂停" else "播放",
                    ) {
                        val p = activePlayer
                        if (p != null) {
                            if (p.isPlaying) p.pause() else p.play()
                        }
                    }
                    VideoSeekBar(
                        position = videoPosition,
                        duration = videoDuration,
                        accent = colors.primary,
                        onSeek = { fraction ->
                            seekDragging = true
                            videoPosition = (fraction * videoDuration).toLong()
                        },
                        onSeekFinished = {
                            activePlayer?.seekTo(videoPosition)
                            seekDragging = false
                        },
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 4.dp),
                    )
                    Text(
                        "${formatPlayTime(videoPosition)} / ${formatPlayTime(videoDuration)}",
                        color = Color.White,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                    )
                    VideoCircleButton(
                        icon = LucideIcons.lock,
                        contentDescription = "锁定手势",
                    ) {
                        locked = true
                        uiVisible = false
                    }
                }
            }

            // ===== 底部胶片条（图片页 / 未锁定时显示）=====
            if (uiVisible && !locked) {
                val thumbState = rememberLazyListState()
                LaunchedEffect(pagerState) {
                    snapshotFlow { pagerState.currentPage }.collect { page ->
                        runCatching { thumbState.animateScrollToItem(page) }
                    }
                }
                LazyRow(
                    state = thumbState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(bottom = if (currentKind == KIND_VIDEO) 52.dp else 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp),
                ) {
                    items(pages.size, key = { it }) { i ->
                        val p = pages[i]
                        val current = currentPage == i
                        Box(
                            Modifier
                                .size(52.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(colors.surfaceContainerHigh)
                                .border(
                                    width = if (current) 2.dp else 1.dp,
                                    color = if (current) colors.primary else Color(0x55FFFFFF),
                                    shape = RoundedCornerShape(8.dp),
                                )
                                .clickable {
                                    scope.launch { pagerState.animateScrollToPage(i) }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if ((p.kind == KIND_IMAGE || p.kind == KIND_VIDEO) &&
                                (p.url != null || zipUri == null)
                            ) {
                                AsyncImage(
                                    model = p.url,
                                    contentDescription = null,
                                    modifier = Modifier.fillMaxSize(),
                                    contentScale = ContentScale.Crop,
                                )
                                if (p.kind == KIND_VIDEO) {
                                    Icon(
                                        imageVector = LucideIcons.play,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clip(CircleShape)
                                            .background(Color(0x99000000))
                                            .padding(3.dp),
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = if (p.kind == KIND_VIDEO) LucideIcons.play else LucideIcons.image,
                                    contentDescription = null,
                                    tint = Color.White.copy(alpha = 0.75f),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * 图片页：按需解密（包内模式）+ 缩放显示。放大后支持拖动 / 双指调整，
 * 未放大时不拦截任何手势 —— 翻页与下滑退出都交给查看器手势层。
 */
@Composable
private fun ImagePage(
    page: MediaPage,
    loadPage: suspend (MediaPage) -> File?,
    scale: Float,
    offset: Offset,
) {
    var file by remember(page.name) { mutableStateOf<Any?>(page.url) }
    var failed by remember(page.name) { mutableStateOf(false) }
    LaunchedEffect(page.name) {
        if (file == null) {
            file = loadPage(page)
            failed = file == null
        }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val f = file
        when {
            failed -> Text(
                "该文件无法预览",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 13.sp,
            )
            f == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AppSpinner(size = 32.dp, strokeWidth = 3.dp, color = Color.White)
                Text(
                    "解密中…",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            else -> AsyncImage(
                model = f,
                contentDescription = page.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
            )
        }
    }
}

/**
 * 视频页：按需解密（包内模式）+ ExoPlayer 播放（仅活动页创建 / 播放）。
 * 手势与控制条都在查看器层统一处理，本组件只负责画面与播放器生命周期。
 */
@Composable
private fun VideoPage(
    page: MediaPage,
    loadPage: suspend (MediaPage) -> File?,
    isActive: Boolean,
    onPlayerActive: (ExoPlayer?) -> Unit,
    onPlayingChange: (Boolean) -> Unit,
    onBufferingChange: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    var file by remember(page.name) { mutableStateOf<Any?>(page.url) }
    var failed by remember(page.name) { mutableStateOf(false) }
    LaunchedEffect(page.name) {
        if (file == null) {
            file = loadPage(page)
            failed = file == null
        }
    }
    val uri = remember(file) {
        when (val f = file) {
            is File -> Uri.fromFile(f)
            is String -> Uri.parse(f)
            else -> null
        }
    }
    var player by remember(uri) { mutableStateOf<ExoPlayer?>(null) }
    // 仅活动页创建 / 播放播放器；离开页面立即释放
    DisposableEffect(uri, isActive) {
        var created: ExoPlayer? = null
        if (isActive && uri != null) {
            created = ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(uri))
                prepare()
                playWhenReady = true
            }
            player = created
            onPlayerActive(created)
        } else {
            onPlayerActive(null)
        }
        onDispose {
            created?.release()
            player = null
            onPlayerActive(null)
        }
    }
    DisposableEffect(player) {
        val p = player
        var listener: Player.Listener? = null
        if (p != null) {
            listener = object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    onPlayingChange(playing)
                }

                override fun onPlaybackStateChanged(state: Int) {
                    onBufferingChange(state == Player.STATE_BUFFERING)
                }
            }
            p.addListener(listener)
        }
        onDispose { listener?.let { p?.removeListener(it) } }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        when {
            failed -> Text(
                "该文件无法预览",
                color = Color.White.copy(alpha = 0.7f),
                fontSize = 13.sp,
            )
            uri == null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                AppSpinner(size = 32.dp, strokeWidth = 3.dp, color = Color.White)
                Text(
                    "解密中…",
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 11.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            else -> AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    }
                },
                update = { it.player = player },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
/** MX 风格手势 HUD：图标 + 横向进度条 + 百分比。 */
@Composable
private fun GestureHud(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    valueText: String,
    fraction: Float,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .clip(RoundedCornerShape(20.dp))
            .background(Color.Black.copy(alpha = 0.65f))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        Box(
            Modifier
                .padding(start = 10.dp)
                .size(width = 110.dp, height = 4.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White.copy(alpha = 0.25f)),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(50))
                    .background(Color.White),
            )
        }
        Text(
            valueText,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

/** 播放器圆形按钮（白 18% 底 + 白色图标）。 */
@Composable
private fun VideoCircleButton(icon: androidx.compose.ui.graphics.vector.ImageVector, contentDescription: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

/** 细进度条：2dp 可视高度 + 28dp 触控区，可点可拖。 */
@Composable
private fun VideoSeekBar(
    position: Long,
    duration: Long,
    accent: Color,
    onSeek: (Float) -> Unit,
    onSeekFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableStateOf(1) }
    val fraction = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    Box(
        modifier
            .height(28.dp)
            .onSizeChanged { widthPx = it.width.coerceAtLeast(1) }
            .pointerInput(duration) {
                detectTapGestures { offset ->
                    onSeek((offset.x / widthPx).coerceIn(0f, 1f))
                    onSeekFinished()
                }
            }
            .pointerInput(duration) {
                detectHorizontalDragGestures(
                    onDragStart = { offset -> onSeek((offset.x / widthPx).coerceIn(0f, 1f)) },
                    onDragEnd = { onSeekFinished() },
                ) { change, _ ->
                    onSeek((change.position.x / widthPx).coerceIn(0f, 1f))
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(2.dp)
                .background(Color.White.copy(alpha = 0.3f)),
        )
        Box(
            Modifier
                .fillMaxWidth(fraction)
                .height(2.dp)
                .background(accent),
        )
    }
}
/** 本地视频首帧缩略图缓存（256px，最多 64 张，避免网格反复解码）。 */
private val videoThumbCache = LruCache<String, Bitmap>(64)

/**
 * 本地视频首帧缩略图：MediaMetadataRetriever 异步解码到 256px（API 27+ 的
 * getScaledFrameAtTime），带内存缓存。加载失败时保持透明，由调用方叠加播放角标。
 */
@Composable
private fun VideoThumb(
    url: String,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val context = LocalContext.current
    var bitmap by remember(url) { mutableStateOf(videoThumbCache.get(url)) }
    LaunchedEffect(url) {
        if (bitmap != null) return@LaunchedEffect
        val decoded = withContext(Dispatchers.IO) {
            runCatching {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, Uri.parse(url))
                    retriever.getScaledFrameAtTime(
                        0L,
                        android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        256,
                        256,
                    )
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrNull()
        }
        if (decoded != null) {
            videoThumbCache.put(url, decoded)
            bitmap = decoded
        }
    }
    val bmp = bitmap
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

/** 解压抽屉里的「类型」标签：图片 / 视频 / 压缩包 / 其他。 */
private fun zipKindLabel(kind: Int): String = when (kind) {
    KIND_IMAGE -> "图片"
    KIND_VIDEO -> "视频"
    KIND_ZIP -> "压缩包"
    else -> "其他"
}

/** 圆角虚线描边（解压说明卡用）。 */
private fun Modifier.dashedBorder(color: Color, radius: Dp, width: Dp = 1.dp): Modifier = drawBehind {
    val strokePx = width.toPx()
    drawRoundRect(
        color = color,
        cornerRadius = CornerRadius(radius.toPx(), radius.toPx()),
        style = Stroke(
            width = strokePx,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()), 0f),
        ),
    )
}

/** 解压进度统计的一格：数值 + 说明（已完成 / 剩余 / 总大小）。 */
@Composable
private fun ExtractStatCell(value: String, label: String, fs: Float, modifier: Modifier = Modifier) {
    val colors = LocalPurrColors.current
    Column(
        modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceContainerHigh)
            .padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            value,
            color = colors.textPrimary,
            fontSize = (14 * fs).sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        Text(
            label,
            color = colors.textSecondary,
            fontSize = (10 * fs).sp,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/**
 * 压缩包解压抽屉（按确认的样品图重做，适配手机 / 平板）：
 * - 底部抽屉：把手 / 头部可跟手下滑关闭，滑入与收起动画跟随系统高刷（120Hz 逐帧渲染）；
 * - 头部：压缩包图标 + 文件名 + 加密徽标 + 关闭按钮，副行「N 个文件 · 大小」；
 * - 分类筛选条：全部 / 图片 / 视频 / 其他（带数量）；
 * - 条目卡片：类型图标 + 文件名 + 「类型 · 大小」+ 预览眼睛（图片 / 视频）+ 勾选圈（可只解压所选）；
 * - 说明虚线卡：解压到下载目录新建作品文件夹「包名」，重名自动加编号；
 * - 解压中：进度环 + 进度条 + 当前文件 + 已完成 / 剩余 / 总大小三格统计；
 * - 主按钮：「解压所选（N）」/「全部解压（N）」+ 底部「全部解压 · 关闭抽屉下滑即可」；
 * - 平板：居中限宽 680dp 抽屉 + 1.35 倍字号与 1.2 倍控件，手机 88% 高抽屉。
 */
@Composable
private fun ZipPreviewDialog(
    file: DownloadRepository.DownloadedFile,
    extracting: Boolean,
    extractDone: Int,
    extractTotal: Int,
    extractCurrent: String,
    extractCurrentSize: Long,
    autoClose: Boolean,
    loadMeta: suspend () -> DownloadRepository.ZipMeta?,
    onExtract: (entryNames: Set<String>?) -> Unit,
    onEntryPreview: (entryName: String, size: Long) -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalPurrColors.current
    val configuration = LocalConfiguration.current
    val isTablet = configuration.screenWidthDp >= 600
    val fs = if (isTablet) 1.35f else 1f
    val sc = if (isTablet) 1.2f else 1f
    val density = LocalDensity.current
    val screenHeightPx = with(density) { configuration.screenHeightDp.dp.toPx() }

    var meta by remember(file.uri) { mutableStateOf<DownloadRepository.ZipMeta?>(null) }
    var metaError by remember(file.uri) { mutableStateOf<String?>(null) }
    LaunchedEffect(file.uri) {
        val loaded = loadMeta()
        if (loaded == null) {
            metaError = "暂不支持预览该压缩包格式（仅支持 zip）"
        } else {
            meta = loaded
        }
    }
    // 分类筛选：0 全部 / 1 图片 / 2 视频 / 3 其他
    var filter by remember(file.uri) { mutableIntStateOf(0) }
    // 已勾选条目（存压缩包内完整条目名，用于部分解压）
    var selected by remember(file.uri) { mutableStateOf(setOf<String>()) }

    val allFiles = meta?.entries.orEmpty().filter { !it.isDirectory }
    val imageCount = allFiles.count { fileKind(it.name) == KIND_IMAGE }
    val videoCount = allFiles.count { fileKind(it.name) == KIND_VIDEO }
    val otherCount = allFiles.size - imageCount - videoCount
    val shownEntries = when (filter) {
        1 -> allFiles.filter { fileKind(it.name) == KIND_IMAGE }
        2 -> allFiles.filter { fileKind(it.name) == KIND_VIDEO }
        3 -> allFiles.filter { fileKind(it.name) != KIND_IMAGE && fileKind(it.name) != KIND_VIDEO }
        else -> allFiles
    }
    val selectedFiles = allFiles.filter { it.name in selected }
    val extractFraction = if (extractTotal > 0) extractDone.toFloat() / extractTotal else 0f
    val totalBytes = (if (selectedFiles.isNotEmpty()) selectedFiles else allFiles).sumOf { it.size }
    val folderName = file.name.substringBeforeLast('.')

    // ---- 抽屉动画：滑入、跟手下滑、滑出关闭（跟随系统高刷，120Hz 下逐帧渲染）----
    val offsetY = remember { Animatable(1f) }
    var dragOffsetPx by remember { mutableFloatStateOf(0f) }
    var draggingDrawer by remember { mutableStateOf(false) }
    val settledDrag by animateFloatAsState(
        targetValue = dragOffsetPx,
        animationSpec = tween(durationMillis = 180),
        label = "zipDrawerDrag",
    )
    var closing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun slideOutAndClose() {
        if (closing) return
        closing = true
        scope.launch {
            offsetY.animateTo(1f, tween(durationMillis = 220, easing = FastOutLinearInEasing))
            onClose()
        }
    }

    LaunchedEffect(Unit) {
        offsetY.animateTo(0f, tween(durationMillis = 300, easing = FastOutSlowInEasing))
    }
    // 解压成功 → 抽屉自动滑出收起（滑完再通知上层移除）
    LaunchedEffect(autoClose) {
        if (autoClose) slideOutAndClose()
    }

    val dragModifier = Modifier.pointerInput(extracting, closing) {
        if (extracting || closing) return@pointerInput
        detectVerticalDragGestures(
            onDragStart = { draggingDrawer = true },
            onVerticalDrag = { change, dragAmount ->
                change.consume()
                dragOffsetPx = (dragOffsetPx + dragAmount).coerceAtLeast(0f)
            },
            onDragEnd = {
                draggingDrawer = false
                if (dragOffsetPx > 110.dp.toPx()) {
                    slideOutAndClose()
                } else {
                    dragOffsetPx = 0f
                }
            },
            onDragCancel = {
                draggingDrawer = false
                dragOffsetPx = 0f
            },
        )
    }

    Dialog(
        onDismissRequest = { if (!extracting && !closing) slideOutAndClose() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize()) {
            // 半透明遮罩：点击收起（解压中不可关闭）
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .pointerInput(extracting, closing) {
                        detectTapGestures { if (!extracting && !closing) slideOutAndClose() }
                    },
            )
            // 底部抽屉（平板居中限宽 680dp）
            Column(
                Modifier
                    .align(Alignment.BottomCenter)
                    .then(
                        if (isTablet) {
                            Modifier
                                .padding(horizontal = 24.dp, vertical = 14.dp)
                                .widthIn(max = 680.dp)
                                .fillMaxWidth()
                                .fillMaxHeight(0.82f)
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(0.88f)
                        },
                    )
                    .graphicsLayer {
                        translationY = offsetY.value * screenHeightPx +
                            (if (draggingDrawer) dragOffsetPx else settledDrag)
                    }
                    .clip(
                        if (isTablet) RoundedCornerShape(24.dp)
                        else RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
                    )
                    .background(colors.surfaceContainer)
                    .navigationBarsPadding()
                    // 吃掉抽屉空白区域的点击，避免穿透到遮罩触发关闭
                    .pointerInput(Unit) { detectTapGestures { } },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // ===== 顶部把手（下滑跟手关闭） =====
                Box(
                    Modifier
                        .fillMaxWidth()
                        .then(if (extracting || closing) Modifier else dragModifier)
                        .padding(top = 10.dp, bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .width(40.dp)
                            .height(4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(colors.textSecondary.copy(alpha = 0.35f)),
                    )
                }

                // ===== 头部：压缩包图标 + 名称 + 加密徽标 + 关闭 =====
                Row(
                    Modifier
                        .fillMaxWidth()
                        .then(if (extracting || closing) Modifier else dragModifier)
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size((42 * sc).dp)
                            .clip(RoundedCornerShape(13.dp))
                            .background(colors.primary.copy(alpha = 0.15f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = LucideIcons.archive,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size((21 * sc).dp),
                        )
                    }
                    Column(Modifier.weight(1f).padding(start = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                file.name,
                                color = colors.textPrimary,
                                fontSize = (14 * fs).sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            if (meta?.encrypted == true) {
                                Row(
                                    Modifier
                                        .padding(start = 6.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(Color(0x1AD97706))
                                        .padding(horizontal = 7.dp, vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        imageVector = LucideIcons.lock,
                                        contentDescription = null,
                                        tint = Color(0xFFD97706),
                                        modifier = Modifier.size((10 * sc).dp),
                                    )
                                    Text(
                                        "加密",
                                        color = Color(0xFFD97706),
                                        fontSize = (9 * fs).sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(start = 3.dp),
                                    )
                                }
                            }
                        }
                        Text(
                            when {
                                metaError != null -> metaError!!
                                meta == null -> "正在读取压缩包…"
                                else -> "${allFiles.size} 个文件 · ${Fmt.bytes(file.size)}"
                            },
                            color = colors.textSecondary,
                            fontSize = (11 * fs).sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    if (!extracting && !closing) {
                        Box(
                            Modifier
                                .size((32 * sc).dp)
                                .clip(CircleShape)
                                .background(colors.surfaceContainerHigh)
                                .clickable { slideOutAndClose() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = LucideIcons.close,
                                contentDescription = "关闭",
                                tint = colors.textSecondary,
                                modifier = Modifier.size((15 * sc).dp),
                            )
                        }
                    }
                }

                if (extracting || closing) {
                    // ===== 解压进行中（样品图②） =====
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = 16.dp),
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(colors.surfaceContainerHigh)
                                .padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size((58 * sc).dp), contentAlignment = Alignment.Center) {
                                Canvas(Modifier.fillMaxSize()) {
                                    val stroke = 5.dp.toPx()
                                    drawArc(
                                        color = colors.primary.copy(alpha = 0.16f),
                                        startAngle = 0f,
                                        sweepAngle = 360f,
                                        useCenter = false,
                                        style = Stroke(width = stroke),
                                    )
                                    drawArc(
                                        color = colors.primary,
                                        startAngle = -90f,
                                        sweepAngle = 360f * extractFraction,
                                        useCenter = false,
                                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                                    )
                                }
                                Text(
                                    "${(extractFraction * 100).toInt()}%",
                                    color = colors.textPrimary,
                                    fontSize = (11 * fs).sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                Text(
                                    "解压中 $extractDone / $extractTotal",
                                    color = colors.textPrimary,
                                    fontSize = (13 * fs).sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    if (extractCurrent.isNotBlank()) {
                                        "正在解压 ${extractCurrent.substringAfterLast('/')} · ${Fmt.bytes(extractCurrentSize)}"
                                    } else {
                                        "正在准备解压…"
                                    },
                                    color = colors.textSecondary,
                                    fontSize = (10.5f * fs).sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(top = 8.dp)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(colors.textSecondary.copy(alpha = 0.18f)),
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth(extractFraction.coerceIn(0f, 1f))
                                            .fillMaxHeight()
                                            .clip(RoundedCornerShape(50))
                                            .background(colors.primary),
                                    )
                                }
                            }
                        }
                        // 三格统计：已完成 / 剩余 / 总大小
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ExtractStatCell("$extractDone", "已完成", fs, Modifier.weight(1f))
                            ExtractStatCell("${(extractTotal - extractDone).coerceAtLeast(0)}", "剩余", fs, Modifier.weight(1f))
                            ExtractStatCell(Fmt.bytes(totalBytes), "总大小", fs, Modifier.weight(1f))
                        }
                        // 解压完成说明（虚线卡）
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.primary.copy(alpha = 0.06f))
                                .dashedBorder(colors.primary.copy(alpha = 0.35f), 12.dp)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = LucideIcons.check,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size((14 * sc).dp),
                            )
                            Text(
                                "解压完成后自动关闭抽屉并打开新作品文件夹",
                                color = colors.textSecondary,
                                fontSize = (10.5f * fs).sp,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        // 解压中按钮（不可点）
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(50))
                                .background(colors.surfaceContainerHigh)
                                .padding(vertical = (13 * sc).dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppSpinner(size = (16 * sc).dp, color = colors.textSecondary, strokeWidth = 2.dp)
                            Text(
                                "解压中，请稍候…",
                                color = colors.textSecondary,
                                fontSize = (13 * fs).sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                        Spacer(Modifier.height(if (isTablet) 12.dp else 8.dp))
                    }
                } else {
                    // ===== 分类筛选条 =====
                    if (meta != null) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp, bottom = 2.dp)
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            val chips = listOf(
                                0 to "全部 ${allFiles.size}",
                                1 to "图片 $imageCount",
                                2 to "视频 $videoCount",
                                3 to "其他 $otherCount",
                            )
                            chips.forEach { (value, label) ->
                                val active = filter == value
                                Text(
                                    label,
                                    color = if (active) Color.White else colors.textSecondary,
                                    fontSize = (11.5f * fs).sp,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(if (active) colors.primary else colors.surfaceContainerHigh)
                                        .clickable { filter = value }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }

                    // ===== 条目列表 =====
                    LazyColumn(
                        Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(top = 8.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (meta == null && metaError == null) {
                            item {
                                Row(
                                    Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    AppSpinner(size = 24.dp, strokeWidth = 2.dp, color = colors.primary)
                                }
                            }
                        } else if (metaError != null) {
                            item {
                                Text(
                                    metaError!!,
                                    color = colors.textSecondary,
                                    fontSize = (12 * fs).sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                )
                            }
                        } else if (shownEntries.isEmpty()) {
                            item {
                                Text(
                                    "该分类下没有文件",
                                    color = colors.textSecondary,
                                    fontSize = (12 * fs).sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                                )
                            }
                        }
                        items(shownEntries.size, key = { shownEntries[it].name + it }) { i ->
                            val entry = shownEntries[i]
                            val kind = fileKind(entry.name)
                            val previewable = kind == KIND_IMAGE || kind == KIND_VIDEO
                            val checked = entry.name in selected
                            val toggle = {
                                selected = if (checked) selected - entry.name else selected + entry.name
                            }
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.surfaceContainerHigh)
                                    .clickable(onClick = toggle)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier
                                        .size((34 * sc).dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(
                                            when (kind) {
                                                KIND_IMAGE -> colors.primary.copy(alpha = 0.15f)
                                                KIND_VIDEO -> Color(0x1A9B8CFF)
                                                else -> colors.textSecondary.copy(alpha = 0.12f)
                                            },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = when (kind) {
                                            KIND_IMAGE -> LucideIcons.image
                                            KIND_VIDEO -> LucideIcons.play
                                            else -> LucideIcons.folder
                                        },
                                        contentDescription = null,
                                        tint = when (kind) {
                                            KIND_IMAGE -> colors.primary
                                            KIND_VIDEO -> Color(0xFF9B8CFF)
                                            else -> colors.textSecondary
                                        },
                                        modifier = Modifier.size((16 * sc).dp),
                                    )
                                }
                                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                    Text(
                                        entry.name.substringAfterLast('/'),
                                        color = colors.textPrimary,
                                        fontSize = (12.5f * fs).sp,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        zipKindLabel(kind) + " · " + Fmt.bytes(entry.size),
                                        color = colors.textSecondary,
                                        fontSize = (10 * fs).sp,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                // 包内预览（图片 / 视频）：点眼睛进入包内滑动预览
                                if (previewable) {
                                    Box(
                                        Modifier
                                            .size((32 * sc).dp)
                                            .clip(CircleShape)
                                            .clickable { onEntryPreview(entry.name, entry.size) },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = LucideIcons.eye,
                                            contentDescription = "预览",
                                            tint = colors.primary.copy(alpha = 0.85f),
                                            modifier = Modifier.size((16 * sc).dp),
                                        )
                                    }
                                }
                                // 勾选圈：决定部分解压的条目
                                Box(
                                    Modifier
                                        .padding(start = 4.dp)
                                        .size((22 * sc).dp)
                                        .clip(CircleShape)
                                        .background(if (checked) colors.primary else Color.Transparent)
                                        .border(
                                            width = 1.5.dp,
                                            color = if (checked) colors.primary
                                            else colors.textSecondary.copy(alpha = 0.45f),
                                            shape = CircleShape,
                                        )
                                        .clickable(onClick = toggle),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (checked) {
                                        Icon(
                                            imageVector = LucideIcons.check,
                                            contentDescription = null,
                                            tint = Color.White,
                                            modifier = Modifier.size((13 * sc).dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // ===== 底部：已选提示 + 解压说明 + 主按钮 =====
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .padding(top = 8.dp),
                    ) {
                        if (meta != null && allFiles.isNotEmpty()) {
                            Text(
                                if (selected.isEmpty()) {
                                    "点击条目勾选，可只解压所选"
                                } else {
                                    "已选 ${selected.size} 个 · 解压所选 / 全部解压均可"
                                },
                                color = colors.textSecondary,
                                fontSize = (10.5f * fs).sp,
                            )
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(colors.primary.copy(alpha = 0.06f))
                                    .dashedBorder(colors.primary.copy(alpha = 0.35f), 12.dp)
                                    .padding(horizontal = 11.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = LucideIcons.folder,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size((14 * sc).dp),
                                )
                                Text(
                                    "解压到下载目录/解压文件夹/「$folderName」（首次解压自动创建「解压文件夹」），重名自动加编号",
                                    color = colors.textSecondary,
                                    fontSize = (10.5f * fs).sp,
                                    lineHeight = (15 * fs).sp,
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                        val canExtract = meta != null && allFiles.isNotEmpty()
                        val label = when {
                            !canExtract -> "全部解压"
                            selected.isNotEmpty() -> "解压所选（${selected.size}）"
                            else -> "全部解压（${allFiles.size}）"
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 12.dp)
                                .clip(RoundedCornerShape(50))
                                .background(if (canExtract) colors.primary else colors.surfaceContainerHigh)
                                .clickable(enabled = canExtract) {
                                    onExtract(if (selected.isNotEmpty()) selected else null)
                                }
                                .padding(vertical = (13 * sc).dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                label,
                                color = if (canExtract) Color.White else colors.textSecondary,
                                fontSize = (13.5f * fs).sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(top = 2.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (selected.isNotEmpty()) {
                                Text(
                                    "全部解压",
                                    color = colors.textSecondary,
                                    fontSize = (11.5f * fs).sp,
                                    modifier = Modifier
                                        .clickable(enabled = canExtract) { onExtract(null) }
                                        .padding(horizontal = 6.dp, vertical = 8.dp),
                                )
                                Text(
                                    "·",
                                    color = colors.textSecondary.copy(alpha = 0.6f),
                                    fontSize = (11.5f * fs).sp,
                                )
                            }
                            Text(
                                "关闭抽屉下滑即可",
                                color = colors.textSecondary.copy(alpha = 0.8f),
                                fontSize = (11.5f * fs).sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                            )
                        }
                        Spacer(Modifier.height(if (isTablet) 10.dp else 6.dp))
                    }
                }
            }
        }
    }
}
