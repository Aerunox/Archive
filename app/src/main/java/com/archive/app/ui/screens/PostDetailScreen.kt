package com.archive.app.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavHostController
import com.archive.core.model.Post
import com.archive.core.model.PostRevision
import com.archive.core.store.SettingsManager
import com.archive.data.repository.AuthRepository
import com.archive.data.repository.BookmarkManager
import com.archive.data.repository.CreatorSubscriptionRepository
import com.archive.data.repository.DownloadEnqueuer
import com.archive.app.data.FavoriteRecord
import com.archive.app.data.HistoryRecord
import com.archive.app.data.SettingsRepository
import com.archive.app.data.remote.UrlProvider
import com.archive.app.data.repo.LocalStore
import com.archive.app.data.repo.PostRepository
import com.archive.app.domain.Attachment
import com.archive.app.domain.MediaKind
import com.archive.app.domain.kind
import com.archive.app.domain.PostComment
import com.archive.app.domain.PostDetail
import com.archive.app.ui.components.AudioPlayer
import com.archive.app.ui.components.HtmlText
import com.archive.app.ui.components.CreatorAvatar
import com.archive.app.ui.components.ThumbImage
import com.archive.app.ui.components.VideoPosterCell
import com.archive.app.ui.components.indexOfAttachment
import com.archive.app.ui.components.viewerMedia
import com.archive.app.ui.design.AppButton
import com.archive.app.ui.design.AppCard
import com.archive.app.ui.design.AppErrorState
import com.archive.app.ui.design.AppIconButton
import com.archive.app.ui.design.AppLoading
import com.archive.app.ui.design.AppListItem
import com.archive.app.ui.design.AppText
import com.archive.app.ui.design.AppTextStyle
import com.archive.app.ui.design.AppTopBar
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.archive.app.ui.design.AppDialog
import com.archive.app.ui.theme.LocalPurrColors
import com.archive.app.ui.theme.onServiceBrandColor
import com.archive.app.ui.theme.serviceBrandColor
import com.archive.app.util.ExternalLinks
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.shape.CircleShape
import com.archive.app.ui.design.AppDivider
import com.archive.app.ui.LocalAppSettings
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlin.math.abs
import com.archive.app.ui.components.ImageAction
import com.archive.app.ui.components.ImageActionsDialog
import com.archive.app.ui.design.AppScaffold
import com.archive.app.ui.design.lucide.LucideIcons
import com.archive.app.ui.navigation.Routes
import com.archive.app.util.Fmt
import com.archive.app.util.PageText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 领域模型 → Pawchive core 模型（供 BookmarkManager 使用）。 */
fun PostDetail.toTheirPost(): Post = Post(
    id = postId,
    user = creatorId,
    userName = creatorId,
    service = service,
    title = title,
    content = contentHtml,
    added = added,
    published = published,
    edited = edited,
    file = file?.let { com.archive.core.model.PostFile(it.name, it.path, previewOnly) },
    attachments = attachments.map {
        com.archive.core.model.Attachment(it.name, it.path, previewOnly = false)
    },
    sharedFile = false,
)

@HiltViewModel
class PostDetailViewModel @Inject constructor(
    /** 错误消息需要本地化，这里只要一个 Context 用来取字符串。 */
    @dagger.hilt.android.qualifiers.ApplicationContext
    private val context: android.content.Context,
    private val savedStateHandle: SavedStateHandle,
    private val postRepository: PostRepository,
    private val localStore: LocalStore,
    settingsRepository: SettingsRepository,
    private val authRepository: AuthRepository,
    private val bookmarkManager: BookmarkManager,
    private val creatorSubscriptionRepository: CreatorSubscriptionRepository,
    private val settingsManager: SettingsManager,
    private val downloadEnqueuer: DownloadEnqueuer,
    private val downloadRepository: com.archive.data.repository.DownloadRepository,
    private val favoriteActions: com.archive.app.data.repo.FavoriteActions,
    private val displayNames: com.archive.app.data.repo.DisplayNames,
    private val postSequenceStore: com.archive.app.data.PostSequenceStore,
    private val postDetailPrefetcher: com.archive.app.data.PostDetailPrefetcher,
) : ViewModel() {

    /** 作者显示名（本地作者库命中时用真实名字，否则用 id）与订阅状态。 */
    val creatorName = MutableStateFlow<String?>(null)
    val isSubscribed = MutableStateFlow(false)
    private val subscriptions = creatorSubscriptionRepository


    fun toggleSubscribe() {
        viewModelScope.launch {
            if (isSubscribed.value) {
                subscriptions.unsubscribe(service, creatorId)
                isSubscribed.value = false
            } else {
                subscriptions.subscribe(service, creatorId, creatorName.value, null)
                isSubscribed.value = true
            }
        }
    }

    val service: String = savedStateHandle.get<String>("service") ?: ""
    val creatorId: String = savedStateHandle.get<String>("creatorId") ?: ""
    val postId: String = savedStateHandle.get<String>("postId") ?: ""

    // ── 列表顺序切篇上下文（从首页信息流 / 搜索结果打开时才有）──
    // 打开时来源列表把「帖子顺序快照 + 点击下标」存进 PostSequenceStore 并通过路由
    // 传 seq/pos；有上下文时左右滑动与前后篇按钮沿该顺序切篇，否则沿用站点返回的
    // 作者前后篇（作者页打开的场景，正是用户想要的作者顺序）。
    private val sequenceKey: String = savedStateHandle.get<String>("seq") ?: ""
    private val sequencePos: Int = savedStateHandle.get<Int>("pos") ?: -1
    private val sequence: List<com.archive.app.data.PostRef>? =
        if (sequenceKey.isBlank()) null else postSequenceStore.get(sequenceKey)

    /** 是否处于列表顺序切篇上下文。 */
    val feedContext: Boolean get() = sequence != null && sequencePos >= 0

    /**
     * 沿列表顺序的相邻篇完整路由；[direction] -1 = 上一篇，+1 = 下一篇。
     * 不在列表上下文 / 已到序列边界时返回 null（滑动原地弹回，不会跳去作者的其他帖子）。
     */
    fun feedNeighborRoute(direction: Int): String? {
        if (!feedContext) return null
        val target = sequencePos + direction
        val ref = sequence!!.getOrNull(target) ?: return null
        return com.archive.app.ui.navigation.Routes.post(
            ref.service, ref.creatorId, ref.postId, sequenceKey, target,
        )
    }

    /**
     * 预取相邻篇详情（沿列表顺序或作者前后篇）写入缓存：
     * 滑动切过去时新页命中缓存直接渲染，全程无加载动画。
     */
    fun prefetchNeighbor(direction: Int) {
        val seq = sequence
        val pos = sequencePos
        val ref = if (seq != null && pos >= 0) {
            seq.getOrNull(pos + direction)
        } else {
            detail.value?.getOrNull()?.let { p ->
                (if (direction < 0) p.prev else p.next)?.let {
                    com.archive.app.data.PostRef(service, creatorId, it)
                }
            }
        } ?: return
        prefetchRef(ref)
    }

    private fun prefetchRef(ref: com.archive.app.data.PostRef) {
        viewModelScope.launch {
            val key = "${ref.service}/${ref.creatorId}/${ref.postId}"
            if (postDetailPrefetcher.hasFresh(key)) return@launch
            runCatching { postRepository.detail(ref.service, ref.creatorId, ref.postId) }
                .onSuccess { postDetailPrefetcher.put(key, it) }
        }
    }

    val detail = MutableStateFlow<Result<PostDetail>?>(null)
    val comments = MutableStateFlow<List<PostComment>>(emptyList())

    /** 评论加载失败标记：与"0 条评论"区分（此前失败被 getOrDefault 折叠成空列表）。 */
    val commentsError = MutableStateFlow(false)
    val revisions = MutableStateFlow<List<PostRevision>>(emptyList())
    val loading = MutableStateFlow(true)

    /** 当前展示的是**离线归档副本**（网络加载失败时回退本地收藏全文缓存），界面出提示条。 */
    val showingArchived = MutableStateFlow(false)

    /** 一次性提示（下载不可用等），由界面弹 Toast 后清空。 */
    val message = MutableStateFlow<String?>(null)

    fun clearMessage() {
        message.value = null
    }

    val isFavorite: StateFlow<Boolean> = localStore
        .isFavorite(service, creatorId, postId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** 云端收藏可用（已登录）。 */
    val loggedIn: StateFlow<Boolean> = MutableStateFlow(authRepository.isLoggedIn())

    val baseUrl: StateFlow<String> = settingsRepository.settings
        .map { it.baseUrl }
        .stateIn(viewModelScope, SharingStarted.Eagerly, UrlProvider.DEFAULT_BASE_URL)

    init {
        load()
    }

    fun load() {
        val cacheKey = "$service/$creatorId/$postId"
        // 预取缓存命中（滑动切篇的常见路径）→ **同步**上屏：首帧即内容，
        // 无任何加载态；评论区等副资源随后独立补上。
        val cached = postDetailPrefetcher.get(cacheKey)
        if (cached != null) {
            showingArchived.value = false
            detail.value = Result.success(cached)
            loading.value = false
            viewModelScope.launch {
                recordPostSideEffects(cached)
                prefetchNeighbor(-1)
                prefetchNeighbor(+1)
            }
            loadCommentsAndMeta()
            return
        }
        viewModelScope.launch {
            loading.value = true
            showingArchived.value = false
            var result = runCatching { postRepository.detail(service, creatorId, postId) }
            if (result.isFailure) {
                // 网络加载失败（断网 / 限流 / 站点不可达）→ 回退本地收藏全文缓存离线阅读。
                // 回退成功时把原失败吞掉：用户要的是"能看"，失败原因进 logcat 即可。
                val archived = runCatching { archivedDetail() }.getOrNull()
                if (archived != null) {
                    android.util.Log.i(
                        "PostDetail",
                        "network load failed, showing archived copy: $service/$creatorId/$postId",
                    )
                    result = Result.success(archived)
                    showingArchived.value = true
                }
            }
            detail.value = result
            result.getOrNull()?.let { recordPostSideEffects(it) }
            loading.value = false
            // 本帖就绪后预取相邻篇：滑动切过去时直接显示下一页
            prefetchNeighbor(-1)
            prefetchNeighbor(+1)
        }
        loadCommentsAndMeta()
    }

    /** 打开 / 切换到一篇帖子后的记录动作：离线归档补建 + 浏览历史。 */
    private fun recordPostSideEffects(post: PostDetail) {
        viewModelScope.launch {
            runCatching {
                favoriteActions.ensureArchived(
                    FavoriteRecord(
                        service = post.service,
                        creatorId = post.creatorId,
                        creatorName = creatorName.value ?: post.creatorId,
                        postId = post.postId,
                        title = post.title,
                        thumbPath = post.file?.path ?: post.attachments.firstOrNull()?.path,
                    ),
                    post.toTheirPost(),
                )
            }
            runCatching {
                localStore.recordHistory(
                    HistoryRecord(
                        service = post.service,
                        creatorId = post.creatorId,
                        creatorName = post.creatorId,
                        postId = post.postId,
                        title = post.title,
                        thumbPath = post.file?.path ?: post.attachments.firstOrNull()?.path,
                    ),
                )
            }
        }
    }

    /** 评论区 / 作者名 / 订阅状态 / 修订历史：独立加载，不拖住正文首帧。 */
    private fun loadCommentsAndMeta() {
        viewModelScope.launch {
            runCatching {
                postRepository.comments(service, creatorId, postId)
            }.onSuccess { comments.value = it }
                .onFailure { e ->
                    android.util.Log.w("PostDetail", "评论加载失败 $service/$creatorId/$postId", e)
                    commentsError.value = true
                }
        }
        viewModelScope.launch {
            creatorName.value = displayNames.resolve(service, creatorId)
        }
        viewModelScope.launch {
            isSubscribed.value = runCatching { subscriptions.isSubscribed(service, creatorId) }.getOrDefault(false)
        }
        viewModelScope.launch {
            revisions.value = runCatching {
                com.archive.core.api.ApiClient.publicApi.getPostRevisions(service, creatorId, postId)
            }.getOrDefault(emptyList())
        }
    }

    /**
     * 本地收藏全文缓存（BookmarkManager 的 DataStore post_object JSON）→ 离线阅读用的
     * PostDetail。与在线详情同构：正文/附件/上下篇齐全；标签缓存里没有，置空表即可
     * （离线场景下 UI 对空标签不渲染区块）。缓存不存在（未收藏或从未打开过详情）返回 null。
     */
    private fun archivedDetail(): PostDetail? {
        val post = bookmarkManager.getBookmarkedPost(service, creatorId, postId) ?: return null
        return PostDetail(
            service = post.service,
            creatorId = post.user,
            postId = post.id,
            title = post.title?.ifBlank { null } ?: "(无标题)",
            contentHtml = post.content ?: "",
            added = post.added,
            published = post.published,
            edited = post.edited,
            file = post.file?.let {
                com.archive.app.domain.Attachment(it.name, it.path, it.previewOnly ?: false)
            },
            attachments = post.attachments.orEmpty().map {
                com.archive.app.domain.Attachment(it.name, it.path, it.previewOnly ?: false)
            },
            tags = emptyList(),
            prev = post.prev,
            next = post.next,
            previewOnly = post.file?.previewOnly ?: false,
        )
    }

    /**
     * 收藏 / 取消收藏（Pawchive 行为对齐）：
     * - 本地收藏
     * - 已登录时同步云端收藏；离线时由待补写队列兜底
     * - 「收藏即订阅」开启时自动订阅作者
     */
    fun toggleFavorite(post: PostDetail) {
        viewModelScope.launch {
            favoriteActions.toggle(
                FavoriteRecord(
                    service = post.service,
                    creatorId = post.creatorId,
                    creatorName = creatorName.value ?: post.creatorId,
                    postId = post.postId,
                    title = post.title,
                    thumbPath = post.file?.path ?: post.attachments.firstOrNull()?.path,
                ),
                fullPost = post.toTheirPost(),
            )
        }
    }

    fun download(attachment: Attachment) = enqueue(attachment)

    /**
     * 全部保存到相册（顶栏相册图标）：帖子内全部图片/视频取原图原文件，
     * 按「文件命名格式」设置先命名，再逐个直接写入系统相册
     * （MediaStore，Pictures/Pawchive 或 Movies/Pawchive）。
     * 不走下载目录与「是否建子文件夹」设置；逐个串行下载，结束弹结果提示。
     */
    fun saveAllToGallery() {
        val post = detail.value?.getOrNull() ?: return
        val files = listOfNotNull(post.file) + post.attachments
        if (files.isEmpty()) {
            message.value = context.getString(com.archive.app.R.string.unknown_error)
            return
        }
        viewModelScope.launch {
            var ok = 0
            var fail = 0
            for ((index, attachment) in files.withIndex()) {
                val url = UrlProvider.downloadUrl(baseUrl.value, attachment.path, attachment.tempDownloadUrl)
                if (url == null) { fail++; continue }
                val name = attachment.displayName()
                val ext = name.substringAfterLast('.', "").lowercase()
                val mime = when {
                    ext in GALLERY_IMAGE_EXTS -> "image/$ext"
                    ext in GALLERY_VIDEO_EXTS -> "video/$ext"
                    else -> null // 非图片/视频附件不进相册，跳过
                }
                if (mime == null) continue
                runCatching {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.archive.core.api.ApiClient.sharedOkHttpClient.newCall(
                            okhttp3.Request.Builder().url(url).build()
                        ).execute().use { resp ->
                            if (!resp.isSuccessful) throw Exception("HTTP ${resp.code}")
                            // 「文件命名格式」：先命名，再保存到相册
                            val finalName = downloadRepository.formatFileName(
                                name,
                                post.title.takeIf { it.isNotBlank() },
                                index + 1,
                            )
                            val target = downloadRepository.openGalleryStream(finalName, mime)
                            try {
                                resp.body?.byteStream()?.use { input ->
                                    target.outputStream.use { output -> input.copyTo(output, 64 * 1024) }
                                } ?: throw Exception("empty body")
                            } catch (e: Exception) {
                                downloadRepository.abandonDownload(target.uri, target.isSaf)
                                throw e
                            }
                            downloadRepository.finalizeDownload(target.uri)
                        }
                    }
                }.onSuccess { ok++ }.onFailure { fail++ }
            }
            message.value = when {
                fail == 0 && ok > 0 -> "已全部保存到相册（$ok 个）"
                ok == 0 -> "保存到相册失败"
                else -> "保存到相册：$ok 个成功、$fail 个失败"
            }
        }
    }

    private val GALLERY_IMAGE_EXTS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    private val GALLERY_VIDEO_EXTS = setOf("mp4", "webm", "mov", "mkv", "m4v")

    /**
     * 下载全部文件（顶栏下载图标）：不再只挑图片 —— 图片、视频、压缩包、其他附件
     * 只要是文件全部入队。下载不了的（无地址 / 临时链接已过期）静默跳过，避免逐个弹提示。
     */
    fun downloadAllFiles(post: PostDetail) {
        (listOfNotNull(post.file) + post.attachments)
            .filter { att ->
                !att.tempLinkExpired() &&
                    UrlProvider.downloadUrl(baseUrl.value, att.path, att.tempDownloadUrl) != null
            }
            .forEach { enqueue(it) }
    }

    private fun enqueue(attachment: Attachment) {
        // 站点未导入原文件的附件（deferred 视频）只有临时直链可下；
        // 两者都没有时不能拼出一个必然 404 的地址去入队
        val url = UrlProvider.downloadUrl(baseUrl.value, attachment.path, attachment.tempDownloadUrl)
        if (url == null || attachment.tempLinkExpired()) {
            message.value = if (attachment.tempLinkExpired()) {
                context.getString(com.archive.app.R.string.link_expired_short)
            } else {
                context.getString(com.archive.app.R.string.no_original_short)
            }
            return
        }
        val name = attachment.displayName()
        val ext = name.substringAfterLast('.', "").lowercase()
        val imageExts = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
        val videoExts = setOf("mp4", "webm", "mov", "mkv", "m4v")
        val mime = when {
            ext in imageExts -> "image/$ext"
            ext in videoExts -> "video/*"
            ext in setOf("mp3", "m4a", "wav", "ogg", "flac", "aac", "opus") -> "audio/*"
            else -> "application/octet-stream"
        }
        viewModelScope.launch {
            runCatching {
                val post = detail.value?.getOrNull()
                // 「按作品分文件夹存放」：以作品标题归档；统一目录存放时由 DownloadCenter 忽略
                val subfolder = post?.title?.takeIf { it.isNotBlank() }
                // 「文件顺序」命名格式：该文件在作品内的网站排序（主文件 + 附件，1 起算）
                val ordered = post?.let { listOfNotNull(it.file) + it.attachments } ?: emptyList()
                val orderIndex = ordered.indexOfFirst { it.path != null && it.path == attachment.path }
                    .takeIf { it >= 0 }?.plus(1)
                when {
                    ext in imageExts -> downloadEnqueuer.enqueueImageDownload(url, name, mime, subfolder, orderIndex)
                    ext in videoExts -> downloadEnqueuer.enqueueVideoDownload(url, name, mime, subfolder, orderIndex)
                    else -> downloadEnqueuer.enqueueAttachmentDownload(url, name, mime, subfolder, orderIndex)
                }
            }.onFailure {
                message.value = context.getString(
                    com.archive.app.R.string.download_add_failed,
                    it.message ?: context.getString(com.archive.app.R.string.unknown_error),
                )
            }
        }
    }
}

@Composable
fun PostDetailScreen(
    navController: NavHostController,
    service: String,
    creatorId: String,
    postId: String,
    viewModel: PostDetailViewModel = hiltViewModel(),
) {
    val detailResult by viewModel.detail.collectAsStateWithLifecycle()
    val comments by viewModel.comments.collectAsStateWithLifecycle()
    val commentsError by viewModel.commentsError.collectAsStateWithLifecycle()
    val revisions by viewModel.revisions.collectAsStateWithLifecycle()
    val loading by viewModel.loading.collectAsStateWithLifecycle()
    val isFavorite by viewModel.isFavorite.collectAsStateWithLifecycle()
    val baseUrl by viewModel.baseUrl.collectAsStateWithLifecycle()
    val creatorName by viewModel.creatorName.collectAsStateWithLifecycle()
    val isSubscribed by viewModel.isSubscribed.collectAsStateWithLifecycle()
    val message by viewModel.message.collectAsStateWithLifecycle()
    val showingArchived by viewModel.showingArchived.collectAsStateWithLifecycle()
    val context = LocalContext.current

    // 下载不可用等一次性提示
    LaunchedEffect(message) {
        message?.let {
            android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_SHORT).show()
            viewModel.clearMessage()
        }
    }

    AppScaffold(
        topBar = {
            AppTopBar(
                title = androidx.compose.ui.res.stringResource(com.archive.app.R.string.post_detail_title),
                onBack = { navController.popBackStack() },
                actions = {
                    AppIconButton(
                        onClick = { detailResult?.getOrNull()?.let { viewModel.downloadAllFiles(it) } },
                        icon = LucideIcons.downloads,
                        contentDescription = androidx.compose.ui.res.stringResource(com.archive.app.R.string.save_all_images),
                    )
                    AppIconButton(
                        onClick = { detailResult?.getOrNull()?.let { viewModel.toggleFavorite(it) } },
                        icon = if (isFavorite) LucideIcons.favoritesFill else LucideIcons.favorites,
                        contentDescription = androidx.compose.ui.res.stringResource(
                    if (isFavorite) com.archive.app.R.string.unfavorite
                    else com.archive.app.R.string.favorite,
                ),
                    )
                },
            )
        },
    ) { padding ->
        val result = detailResult
        when {
            loading -> AppLoading(
                Modifier.fillMaxSize().padding(bottom = padding.calculateBottomPadding()),
            )
            result == null -> Unit
            result.isFailure -> AppErrorState(
                message = context.getString(
                    com.archive.app.R.string.load_failed,
                    result.exceptionOrNull()?.message
                        ?: context.getString(com.archive.app.R.string.network_error),
                ),
                onRetry = { viewModel.load() },
            )
            else -> {
                val post = result.getOrThrow()
                DetailContent(
                    topPadding = padding.calculateTopPadding(),
                    post = post,
                    creatorName = creatorName,
                    isSubscribed = isSubscribed,
                    showingArchived = showingArchived,
                    onToggleSubscribe = viewModel::toggleSubscribe,
                    onDownloadAll = { viewModel.downloadAllFiles(post) },
                    onSaveAllToGallery = { viewModel.saveAllToGallery() },
                    comments = comments,
                    commentsError = commentsError,
                    revisions = revisions,
                    baseUrl = baseUrl,
                    // 图片与视频共用同一个查看器入口：index 是统一媒体列表里的下标
                    onOpenMedia = { index ->
                        navController.navigate(
                            Routes.viewer(post.service, post.creatorId, post.postId, index),
                        )
                    },
                    onDownload = viewModel::download,
                    onOpenCreator = {
                        navController.navigate(Routes.creator(post.service, post.creatorId))
                    },
                    onOpenPost = { targetId ->
                        navController.navigate(Routes.post(post.service, post.creatorId, targetId)) {
                            popUpTo(Routes.post(post.service, post.creatorId, post.postId)) {
                                inclusive = true
                            }
                        }
                    },
                    feedContext = viewModel.feedContext,
                    feedPrevRoute = viewModel.feedNeighborRoute(-1),
                    feedNextRoute = viewModel.feedNeighborRoute(+1),
                    onPrefetchNeighbor = { direction -> viewModel.prefetchNeighbor(direction) },
                    onSwipeNavigateTo = { targetRoute ->
                        // 滑动切篇的滑出已在本页播完（旧屏只剩底色）：给本次导航打标记，
                        // NavHost 用瞬时转场 + 新屏内容淡入，直接上屏、无加载帧
                        navController.currentBackStackEntry?.savedStateHandle
                            ?.set(Routes.KEY_SWIPE_NAVIGATED, true)
                        navController.navigate(targetRoute) {
                            popUpTo(Routes.post(post.service, post.creatorId, post.postId)) {
                                inclusive = true
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun DetailContent(
    topPadding: androidx.compose.ui.unit.Dp,
    post: PostDetail,
    creatorName: String?,
    isSubscribed: Boolean,
    showingArchived: Boolean,
    onToggleSubscribe: () -> Unit,
    onDownloadAll: () -> Unit,
    onSaveAllToGallery: () -> Unit,
    comments: List<PostComment>,
    commentsError: Boolean,
    revisions: List<PostRevision>,
    baseUrl: String,
    onOpenMedia: (Int) -> Unit,
    onDownload: (Attachment) -> Unit,
    onOpenCreator: () -> Unit,
    onOpenPost: (String) -> Unit,
    onSwipeNavigateTo: (String) -> Unit,
    onPrefetchNeighbor: (Int) -> Unit,
    /** 列表顺序切篇上下文：true 时滑动与前后篇按钮沿打开它的那个列表顺序切篇。 */
    feedContext: Boolean,
    feedPrevRoute: String?,
    feedNextRoute: String?,
) {
    val media = listOfNotNull(post.file) + post.attachments
    // 图片必须有 path 才能取缩略图与原图（站点未导入的 deferred 附件没有 path）
    val images = media.filter { it.kind() == MediaKind.IMAGE && !it.path.isNullOrBlank() }
    val imageItems = images.mapNotNull { attachment -> attachment.path?.let { attachment to it } }
    val videos = media.filter { it.kind() == MediaKind.VIDEO }
    // 视频列表：可播放的进 X 风格海报格，放不了的（未导入/链接过期）留成普通附件行并给提示
    val videoEntries = videos.mapIndexed { i, attachment ->
        VideoEntry(i, attachment, UrlProvider.playbackUrl(baseUrl, attachment.path, attachment.tempUrl))
    }
    val playableVideos = videoEntries.filter { it.url != null && !it.attachment.tempLinkExpired() }
    val nonImageMedia = media.filter { it.kind() == MediaKind.AUDIO } +
        videoEntries.filterNot { it in playableVideos }.map { it.attachment } +
        // 其他格式（zip/pdf/doc 等 MediaKind.FILE）：此前不在任何渲染列表，
        // 附件行完全不显示也无法点下载；与音频行同样用"文件名 + 下载按钮"行展示
        media.filter { it.kind() == MediaKind.FILE }
    val mainImage = post.file?.takeIf { it.kind() == MediaKind.IMAGE && !it.path.isNullOrBlank() }
    // 统一媒体查看器的页列表（图片 + 可播放视频混排）：缩略图/海报格都用它换算查看器下标，
    // 与查看器内部同源，保证「点哪张就从哪张开始左右滑」，且能连续滑到相邻的另一种媒体
    val viewerItems = remember(post, baseUrl) { viewerMedia(baseUrl, post) }
    // 列表 key：deferred 附件没有 path，用名称 + 序号保证唯一且在同一帖内稳定
    fun mediaKey(index: Int, attachment: Attachment): String =
        attachment.path ?: "deferred-${attachment.name ?: "file"}-$index"
    val externalLinks = remember(post.contentHtml) { ExternalLinks.extract(post.contentHtml) }
    var pendingLink by remember { mutableStateOf<ExternalLinks.Link?>(null) }
    // 长按图片：记录被长按的那张（缩略图菜单）
    var longPressed by remember { mutableStateOf<Attachment?>(null) }
    // 评论区只渲染前 50 条：「复制本页文字」也取同一批，保证复制到的就是页面上实际展示的内容
    val shownComments = remember(comments) { comments.take(50) }
    val context = LocalContext.current
    val colors = LocalPurrColors.current
    val settings = LocalAppSettings.current

    val localStore = com.archive.app.ui.LocalLocalStore.current
    val favoriteActions = com.archive.app.ui.LocalFavoriteActions.current
    val scope = rememberCoroutineScope()
    val favoriteState by remember(localStore, post.service, post.creatorId, post.postId) {
        localStore?.observeFavorite(post.service, post.creatorId, post.postId)
            ?: kotlinx.coroutines.flow.flowOf(false)
    }.collectAsStateWithLifecycle(initialValue = false)
    val favoriteRecord = com.archive.app.data.FavoriteRecord(
        service = post.service,
        creatorId = post.creatorId,
        creatorName = creatorName ?: post.creatorId,
        postId = post.postId,
        title = post.title,
        thumbPath = post.file?.path ?: post.attachments.firstOrNull()?.path,
    )

    // ── 左右滑动切换上一篇 / 下一篇（跟手过渡动画）──
    // 手指从右往左滑（向左）→ 下一篇；从左往右滑 → 上一篇。拖动时当前页实时跟随手指
    // 平移；松手超过阈值即切篇——旧屏停在滑动位置，新页（内容已预取）从相反侧滑入
    // 盖上来，全程无加载动画、无空白帧；不足则弹回原位。该方向没有相邻篇时橡皮筋
    // 阻尼跟随、不切换。屏幕左右边缘约 24dp 内开始的滑动让给系统返回手势。
    val swipeOffset = remember { Animatable(0f) }
    var swipeTotalDragX by remember { mutableStateOf(0f) }
    var swipeSide by remember { mutableStateOf(0) } // -1 = 下一篇方向，1 = 上一篇方向，0 = 未定
    var swipeStartInEdgeZone by remember { mutableStateOf(false) }
    var swipeSettling by remember { mutableStateOf(false) }
    var contentWidthPx by remember { mutableStateOf(0) }
    val swipeThresholdPx = with(LocalDensity.current) { 110.dp.toPx() }
    val swipeEdgeZonePx = with(LocalDensity.current) { 24.dp.toPx() }
    val swipeSpringSpec = spring<Float>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
    )
    val hapticFeedback = LocalHapticFeedback.current

    /**
     * 滑动方向的相邻篇**完整路由**：列表顺序上下文沿快照顺序（到边界即 null，
     * 滑动原地弹回，不会跳出当前列表）；否则沿站点返回的作者前后篇。
     */
    fun swipeNeighborFor(side: Int): String? = if (feedContext) {
        if (side < 0) feedNextRoute else feedPrevRoute
    } else {
        if (side < 0) {
            post.next?.let { Routes.post(post.service, post.creatorId, it) }
        } else {
            post.prev?.let { Routes.post(post.service, post.creatorId, it) }
        }
    }

    // 前后篇按钮的目标：与滑动同一个解析（列表顺序上下文沿列表，否则作者前后篇）
    val prevAction: (() -> Unit)? = if (feedContext) {
        feedPrevRoute?.let { { onSwipeNavigateTo(it) } }
    } else {
        post.prev?.let { { onOpenPost(it) } }
    }
    val nextAction: (() -> Unit)? = if (feedContext) {
        feedNextRoute?.let { { onSwipeNavigateTo(it) } }
    } else {
        post.next?.let { { onOpenPost(it) } }
    }

    fun share() {
        val link = settings.baseUrl.trimEnd('/') + "/" + post.service + "/user/" +
            post.creatorId + "/post/" + post.postId
        runCatching {
            context.startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, post.title + "\n" + link)
                    },
                    context.getString(com.archive.app.R.string.share_post),
                ),
            )
        }
    }

    /**
     * 一键复制本页文字（标题 + 正文 + 评论原文，见 [PageText.fullText]）。
     * 配合整页 SelectionContainer 的「自由选一段」，这里负责「懒得拖手柄、整页拿走」的场景：
     * 有的作者把网址写成正文/评论里的普通文字（拆行、夹全角符号），外链抽取识别不到，
     * 整页复制出去再自己清理比逐段挑选省事。
     */
    fun copyAllText() {
        val text = PageText.fullText(post, shownComments)
        if (text.isBlank()) return
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(
            ClipData.newPlainText(
                context.getString(com.archive.app.R.string.copy_page_text),
                text,
            ),
        )
        android.widget.Toast.makeText(
            context,
            context.getString(com.archive.app.R.string.page_text_copied),
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    // 长按任意文字即可自由选中复制（正文、标题、评论、链接文字……）：详情页此前没有
    // 任何可选文本，作者写歪了的网址既点不开也复制不了。SelectionContainer 包住整个列表后：
    // - 长按拉起选区手柄，拖动可跨段、跨评论选任意区间；点链接 / 点卡片 / 长按图片不受影响；
    // - 懒加载列表里尚未组合的项不参与「全选」（Compose 的已知边界），要整页文字用操作行的
    //   「复制本页文字」（copyAllText，不依赖组合状态，未滚到的评论也会带上）。
    SelectionContainer {
        Box(Modifier.fillMaxSize()) {
            // 滑动时只让当前页跟随手指平移：另一侧露出的是页面本身的底色。
            // 不渲染独立的「加载中」过渡页——相邻篇内容未加载，占位页在深色主题下
            // 底色偏浅，看起来就像中间多出一页空白；提交后新屏以加载态直接盖上来。
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { translationX = swipeOffset.value }
                    .onSizeChanged { contentWidthPx = it.width }
                    .pointerInput(post.postId, post.prev, post.next, swipeThresholdPx, swipeEdgeZonePx) {
                        detectHorizontalDragGestures(
                            onDragStart = { start ->
                                if (swipeSettling) return@detectHorizontalDragGestures
                                swipeStartInEdgeZone = contentWidthPx > 0 &&
                                    (start.x < swipeEdgeZonePx || start.x > contentWidthPx - swipeEdgeZonePx)
                                swipeTotalDragX = 0f
                                swipeSide = 0
                            },
                            onHorizontalDrag = { _, dragAmount ->
                                if (swipeSettling || swipeStartInEdgeZone) return@detectHorizontalDragGestures
                                swipeTotalDragX += dragAmount
                                // 移动超过一小段才锁定方向，避免抖动让方向来回翻转
                                if (swipeSide == 0 && abs(swipeTotalDragX) > 24f) {
                                    swipeSide = if (swipeTotalDragX < 0) -1 else 1
                                    // 方向一锁定就预取该方向的相邻篇：快速滑动也能直接出内容
                                    onPrefetchNeighbor(swipeSide)
                                }
                                if (swipeSide != 0) {
                                    val neighbor = swipeNeighborFor(swipeSide)
                                    // 有相邻篇 → 整页跟手（钳制在一屏内）；没有 → 橡皮筋阻尼
                                    val target = if (neighbor != null) {
                                        swipeTotalDragX.coerceIn(
                                            -contentWidthPx.toFloat(),
                                            contentWidthPx.toFloat(),
                                        )
                                    } else {
                                        swipeTotalDragX * 0.35f
                                    }
                                    scope.launch { swipeOffset.snapTo(target) }
                                }
                            },
                            onDragEnd = {
                                if (!swipeSettling && !swipeStartInEdgeZone && swipeSide != 0) {
                                    val neighbor = swipeNeighborFor(swipeSide)
                                    val sideSign = if (swipeSide < 0) -1f else 1f
                                    if (neighbor != null && abs(swipeOffset.value) >= swipeThresholdPx) {
                                        // 达到阈值：当前页顺势滑出（背后是页面底色），随后
                                        // 打开相邻篇——内容已预取，新页直接显示、无加载态
                                        swipeSettling = true
                                        hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                                        scope.launch {
                                            swipeOffset.animateTo(
                                                sideSign * contentWidthPx,
                                                tween(durationMillis = 150),
                                            )
                                            onSwipeNavigateTo(neighbor)
                                        }
                                    } else {
                                        // 未达阈值 / 无相邻篇：弹回原位
                                        swipeSettling = true
                                        scope.launch {
                                            swipeOffset.animateTo(0f, swipeSpringSpec)
                                            swipeSide = 0
                                            swipeSettling = false
                                        }
                                    }
                                }
                                swipeTotalDragX = 0f
                            },
                            onDragCancel = {
                                if (!swipeSettling) {
                                    swipeSettling = true
                                    scope.launch {
                                        swipeOffset.animateTo(0f, swipeSpringSpec)
                                        swipeSide = 0
                                        swipeSettling = false
                                    }
                                }
                                swipeTotalDragX = 0f
                            },
                        )
                    },
                contentPadding = PaddingValues(top = topPadding, bottom = 24.dp),
            ) {
            // ── 离线归档提示条：网络加载失败、正文来自本地收藏全文缓存时明确告知 ──
            if (showingArchived) {
                item(key = "archived-banner") {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = LucideIcons.folder,
                            contentDescription = null,
                            tint = colors.textTertiary,
                            modifier = Modifier.size(14.dp),
                        )
                        AppText(
                            "网络加载失败，当前显示离线归档副本（可能不是最新）",
                            style = AppTextStyle.SMALL,
                            color = colors.textTertiary,
                            modifier = Modifier.padding(start = 6.dp),
                        )
                    }
                }
            }
            // ── 作者头部（X 的帖子详情顶部：大头像 + 名字 + @handle + 关注按钮）──
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CreatorAvatar(
                        url = UrlProvider.iconUrl(baseUrl, post.service, post.creatorId),
                        modifier = Modifier
                            .size(48.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onOpenCreator),
                        contentDescription = androidx.compose.ui.res.stringResource(com.archive.app.R.string.author_avatar),
                    )
                    Column(
                        Modifier
                            .weight(1f)
                            .padding(start = 12.dp),
                    ) {
                        AppText(
                            creatorName ?: post.creatorId,
                            style = AppTextStyle.MAIN,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        AppText(
                            "@" + post.creatorId + " · " + post.service,
                            style = AppTextStyle.SECONDARY,
                            color = colors.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    // 关注按钮（对应本应用的订阅）
                    AppButton(
                        text = androidx.compose.ui.res.stringResource(
                            if (isSubscribed) com.archive.app.R.string.subscribed
                            else com.archive.app.R.string.subscribe,
                        ),
                        onClick = onToggleSubscribe,
                        primary = !isSubscribed,
                    )
                }
            }

            // 帖子翻译横幅（对照 X 译帖的「文A 翻译自英语 显示原文 ⚙」）：放在标题与正文上方，
            // 译文由下面的标题 / 正文原地替换渲染，段落结构与原文严格对齐。
            // 接口/提示词/采样参数在「我 → 设置 → 帖子翻译」里配。
            item {
                com.archive.app.ui.components.PostTranslationSection(
                    title = post.title,
                    contentHtml = post.contentHtml,
                )
            }

            // ── 标题 / 正文文本（全宽，不缩进）──
            item {
                // 翻译开启时标题**原地替换**为译文（与正文同一次请求返回，不多打接口）
                val translation: com.archive.app.ui.components.PostTranslationViewModel = hiltViewModel()
                val translatedTitle by translation.translatedTitle.collectAsStateWithLifecycle()
                Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                    AppText(
                        translatedTitle ?: post.title,
                        style = AppTextStyle.TITLE,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (post.tags.isNotEmpty()) {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = 8.dp),
                        ) {
                            items(post.tags.size) { i -> SimpleTag(post.tags[i], post.service) }
                        }
                    }
                }
            }

            // ── 主图（圆角全宽）──
            mainImage?.let { file ->
                val filePath = file.path ?: return@let
                item {
                    ThumbImage(
                        url = UrlProvider.thumbnailUrl(baseUrl, filePath),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .clickable { onOpenMedia(viewerItems.indexOfAttachment(file)) },
                        contentDescription = file.name ?: post.title,
                        blurredOverride = false,
                        cornerRadius = 16,
                        // 「详情页加载原图」开关（默认关）：开启时详情页直接取原图，
                        // 关闭时只用缩略图，点进大图查看器仍会下载原图。
                        originalUrl = if (settings.loadOriginalInDetail) {
                            UrlProvider.fileUrl(baseUrl, filePath)
                        } else null,
                    )
                }
            }

            // ── 正文 HTML ──
            if (post.contentHtml.isNotBlank()) {
                item {
                    // 翻译开启时正文**原地替换**为译文 HTML：与原文走同一个渲染器，
                    // 段落划分、标题层级、列表符号与编号、换行因此和原文严格对齐
                    // （不再在下方追加一段排版独立的纯文本）
                    val translation: com.archive.app.ui.components.PostTranslationViewModel = hiltViewModel()
                    val translatedHtml by translation.translatedHtml.collectAsStateWithLifecycle()
                    HtmlText(
                        html = translatedHtml ?: post.contentHtml,
                        baseUrl = baseUrl,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }

            if (post.previewOnly) {
                item {
                    AppText(
                        androidx.compose.ui.res.stringResource(com.archive.app.R.string.preview_only_notice),
                        style = AppTextStyle.SMALL,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }

            // ── 时间行（灰色，对应 X 的「时间 · 查看次数」）──
            item {
                AppText(
                    buildString {
                        append(Fmt.isoDate(post.published))
                        post.edited?.let { append(" · 编辑于 ").append(Fmt.isoDate(it)) }
                        if (media.isNotEmpty()) append(" · 附件 ").append(media.size).append(" 项")
                    },
                    style = AppTextStyle.SECONDARY,
                    color = colors.textTertiary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            // ── 操作行（对应 X 的回复/转发/喜欢/书签/分享，这里放真实可用的动作）──
            item {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    if (comments.isNotEmpty()) {
                        DetailAction(
                            icon = LucideIcons.messages,
                            text = comments.size.toString(),
                            contentDescription = androidx.compose.ui.res.stringResource(com.archive.app.R.string.cd_comments),
                            onClick = null,
                        )
                    }
                    DetailAction(
                        icon = LucideIcons.folder,
                        text = media.size.toString(),
                        contentDescription = androidx.compose.ui.res.stringResource(com.archive.app.R.string.cd_attachments),
                        onClick = null,
                    )
                    DetailAction(
                        icon = LucideIcons.downloads,
                        text = null,
                        contentDescription = androidx.compose.ui.res.stringResource(com.archive.app.R.string.save_all_images),
                        onClick = onDownloadAll,
                    )
                    DetailAction(
                        icon = if (favoriteState) LucideIcons.favoritesFill else LucideIcons.favorites,
                        text = null,
                        contentDescription = androidx.compose.ui.res.stringResource(
                        if (favoriteState) com.archive.app.R.string.unfavorite
                        else com.archive.app.R.string.favorite,
                    ),
                        tint = if (favoriteState) colors.primary else colors.textTertiary,
                        onClick = {
                            favoriteActions?.let { actions ->
                                scope.launch { actions.toggle(favoriteRecord, fullPost = post.toTheirPost()) }
                            }
                        },
                    )
                    // 一键复制本页文字（标题 + 正文 + 评论）：随手拿走整页原文，配合整页可自由选中
                    DetailAction(
                        icon = LucideIcons.copy,
                        text = null,
                        contentDescription = androidx.compose.ui.res.stringResource(
                            com.archive.app.R.string.copy_page_text,
                        ),
                        onClick = { copyAllText() },
                    )
                    DetailAction(
                        icon = LucideIcons.externalLink,
                        text = null,
                        contentDescription = androidx.compose.ui.res.stringResource(com.archive.app.R.string.cd_share),
                        onClick = { share() },
                    )
                    // 分享图标旁的相册图标：本帖全部图片/视频取原图原文件直接存进系统相册
                    DetailAction(
                        icon = LucideIcons.image,
                        text = null,
                        contentDescription = "全部保存到相册",
                        onClick = onSaveAllToGallery,
                    )
                }
                AppDivider()
            }

            // ── 附件 ──
            if (media.isNotEmpty()) {
                item {
                    SectionHeader(
                        androidx.compose.ui.res.stringResource(
                            com.archive.app.R.string.section_attachments,
                            media.size,
                        ),
                    )
                }
                // 视频：X 风格海报格（首帧 + 播放三角 + 时长角标），点开进统一媒体查看器
                if (playableVideos.isNotEmpty()) {
                    item {
                        Column(
                            Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            playableVideos.chunked(2).forEach { rowItems ->
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    rowItems.forEach { entry ->
                                        val url = entry.url ?: return@forEach
                                        VideoPosterCell(
                                            url = url,
                                            contentDescription = entry.attachment.displayName(),
                                            modifier = Modifier.weight(1f),
                                            defaultAspectRatio = if (playableVideos.size == 1) 16f / 9f else 1f,
                                        ) { onOpenMedia(viewerItems.indexOfAttachment(entry.attachment)) }
                                    }
                                    if (rowItems.size == 1 && playableVideos.size > 1) {
                                        Box(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
                if (imageItems.isNotEmpty()) {
                    item {
                        Column(Modifier.padding(horizontal = 16.dp)) {
                            imageItems.chunked(3).forEach { rowItems ->
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    rowItems.forEach { (attachment, imagePath) ->
                                        Box(
                                            Modifier
                                                .weight(1f)
                                                .aspectRatio(1f)
                                                .pointerInput(imagePath) {
                                                    detectTapGestures(
                                                        onLongPress = { longPressed = attachment },
                                                        onTap = { onOpenMedia(viewerItems.indexOfAttachment(attachment)) },
                                                    )
                                                },
                                        ) {
                                            ThumbImage(
                                                url = UrlProvider.thumbnailUrl(baseUrl, imagePath),
                                                modifier = Modifier.fillMaxSize(),
                                                contentDescription = attachment.name
                            ?: androidx.compose.ui.res.stringResource(com.archive.app.R.string.attachment_image),
                                                blurredOverride = false,
                                                originalUrl = if (settings.loadOriginalInDetail) {
                                                    UrlProvider.fileUrl(baseUrl, imagePath)
                                                } else null,
                                            )
                                        }
                                    }
                                    repeat(3 - rowItems.size) { Box(Modifier.weight(1f)) }
                                }
                            }
                        }
                    }
                }
                nonImageMedia.forEachIndexed { mediaIndex, attachment ->
                    item(key = mediaKey(mediaIndex, attachment)) {
                        val playbackUrl = UrlProvider.playbackUrl(baseUrl, attachment.path, attachment.tempUrl)
                        // 其他格式（zip/pdf）没有"播放"概念，能否取得直链才是它们的状态依据；
                        // 只按播放地址判会把"可下载但不可播放"的 deferred 附件误报成未导入
                        val downloadUrl = UrlProvider.downloadUrl(
                            baseUrl, attachment.path, attachment.tempDownloadUrl,
                        )
                        val expired = attachment.tempLinkExpired()
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                            if (attachment.kind() == MediaKind.AUDIO && playbackUrl != null && !expired) {
                                AudioPlayer(
                                    name = attachment.displayName("audio"),
                                    url = playbackUrl,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                AppText(
                                    attachment.displayName(),
                                    style = AppTextStyle.SMALL,
                                    modifier = Modifier.weight(1f),
                                )
                                AppIconButton(
                                    onClick = { onDownload(attachment) },
                                    icon = LucideIcons.download,
                                    contentDescription = androidx.compose.ui.res.stringResource(
                            com.archive.app.R.string.download_named,
                            attachment.displayName(),
                        ),
                                )
                            }
                            val mediaHint = when {
                                expired -> androidx.compose.ui.res.stringResource(
                                    com.archive.app.R.string.link_expired_long,
                                )

                                attachment.previewOnly -> androidx.compose.ui.res.stringResource(
                                    com.archive.app.R.string.link_preview_only_long,
                                )

                                attachment.kind() == MediaKind.FILE ->
                                    if (downloadUrl == null) androidx.compose.ui.res.stringResource(
                                        com.archive.app.R.string.link_deferred_long,
                                    ) else null

                                playbackUrl == null -> androidx.compose.ui.res.stringResource(
                                    com.archive.app.R.string.link_deferred_long,
                                )
                                else -> null
                            }
                            mediaHint?.let {
                                AppText(
                                    it,
                                    style = AppTextStyle.SMALL,
                                    color = LocalPurrColors.current.textTertiary,
                                    modifier = Modifier.padding(top = 4.dp),
                                )
                            }
                        }
                    }
                }
                if (externalLinks.isNotEmpty()) {
                    item {
                        AppText(
                            androidx.compose.ui.res.stringResource(com.archive.app.R.string.external_links),
                            style = AppTextStyle.SECONDARY,
                            color = colors.textTertiary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                    }
                    items(externalLinks.size, key = { "link-" + externalLinks[it].url }) { i ->
                        ExternalLinkCard(link = externalLinks[i]) { pendingLink = externalLinks[i] }
                    }
                }
            }

            // ── 评论（对应 X 的回复列表样式）──
            if (comments.isNotEmpty()) {
                item {
                    SectionHeader(
                        androidx.compose.ui.res.stringResource(
                            com.archive.app.R.string.section_comments,
                            comments.size,
                        ),
                    )
                }
                items(shownComments.size) { i ->
                    val comment = shownComments[i]
                    CommentRow(comment = comment, baseUrl = baseUrl)
                }
            } else if (commentsError) {
                item {
                    AppText(
                        text = "评论加载失败",
                        style = AppTextStyle.SECONDARY,
                    )
                }
            } else {
                // 站点对无评论的帖子返回 404（仓库层转成空列表），这里给个占位；
                // DetailContent 只在 loading 结束后渲染，此时空列表就是真的没有评论
                item {
                    AppText(
                        text = "暂无评论",
                        style = AppTextStyle.SECONDARY,
                        color = colors.textTertiary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }

            // ── 修订历史 ──
            if (revisions.isNotEmpty()) {
                item {
                    SectionHeader(
                        androidx.compose.ui.res.stringResource(
                            com.archive.app.R.string.section_revisions,
                            revisions.size,
                        ),
                    )
                }
                items(revisions.take(20).size) { i ->
                    val rev = revisions.take(20)[i]
                    AppListItem(
                        title = androidx.compose.ui.res.stringResource(
                            com.archive.app.R.string.revision_title,
                            rev.revisionId,
                            rev.title ?: androidx.compose.ui.res.stringResource(
                                com.archive.app.R.string.revision_no_title,
                            ),
                        ),
                        summary = listOfNotNull(
                            rev.edited?.let {
                                androidx.compose.ui.res.stringResource(
                                    com.archive.app.R.string.revision_edited,
                                    Fmt.isoDate(it),
                                )
                            },
                            rev.published?.let {
                                androidx.compose.ui.res.stringResource(
                                    com.archive.app.R.string.revision_published,
                                    Fmt.isoDate(it),
                                )
                            },
                        ).joinToString(" · ").ifBlank { null },
                        onClick = null,
                    )
                }
            }

            // ── 上一篇 / 下一篇（列表顺序上下文沿列表切，否则沿作者前后篇）──
            if (prevAction != null || nextAction != null) {
                item {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        prevAction?.let {
                            AppButton(
                            androidx.compose.ui.res.stringResource(com.archive.app.R.string.prev_post),
                            it,
                            Modifier.weight(1f),
                            primary = false,
                        )
                        }
                        nextAction?.let {
                            AppButton(
                            androidx.compose.ui.res.stringResource(com.archive.app.R.string.next_post),
                            it,
                            Modifier.weight(1f),
                            primary = false,
                        )
                        }
                    }
                }
            }
        }
        }
    }

    // 长按图片的操作窗口
    longPressed?.let { attachment ->
        val url = UrlProvider.downloadUrl(baseUrl, attachment.path, attachment.tempDownloadUrl).orEmpty()
        ImageActionsDialog(
            show = true,
            onDismiss = { longPressed = null },
            title = attachment.name,
            actions = listOf(
                ImageAction(
                    androidx.compose.ui.res.stringResource(com.archive.app.R.string.share_image),
                ) {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, url)
                    }
                    runCatching {
                        context.startActivity(
                            Intent.createChooser(
                                send,
                                context.getString(com.archive.app.R.string.share_image),
                            ),
                        )
                    }
                },
                ImageAction(
                    androidx.compose.ui.res.stringResource(com.archive.app.R.string.save_original),
                ) { onDownload(attachment) },
                ImageAction(
                    androidx.compose.ui.res.stringResource(com.archive.app.R.string.save_all_originals),
                ) { images.forEach(onDownload) },
                ImageAction(
                    androidx.compose.ui.res.stringResource(com.archive.app.R.string.copy_image_link),
                ) {
                    val clipboard = context.getSystemService(
                        android.content.Context.CLIPBOARD_SERVICE,
                    ) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(
                        android.content.ClipData.newPlainText(
                            // 剪贴板标签用应用名（系统提示里显示，属于元数据）
                            context.getString(com.archive.app.R.string.app_name),
                            url,
                        ),
                    )
                },
            ),
        )
    }

    // 外部链接确认（对照 Pawchive 的 external_link_warning 对话框）
    pendingLink?.let { link ->
        AppDialog(
            show = true,
            title = androidx.compose.ui.res.stringResource(com.archive.app.R.string.open_external_link),
            summary = androidx.compose.ui.res.stringResource(
                com.archive.app.R.string.open_link_prompt,
                link.url,
            ),
            onDismiss = { pendingLink = null },
            confirmLabel = androidx.compose.ui.res.stringResource(com.archive.app.R.string.action_open),
            onConfirm = {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link.url)))
                }
                pendingLink = null
            },
            dismissLabel = androidx.compose.ui.res.stringResource(com.archive.app.R.string.action_cancel),
        )
    }
}

/** X 式底部操作项：图标 + 可选计数。 */
@Composable
private fun DetailAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    text: String?,
    contentDescription: String,
    onClick: (() -> Unit)?,
    tint: androidx.compose.ui.graphics.Color? = null,
) {
    val colors = LocalPurrColors.current
    Row(
        Modifier
            .clip(RoundedCornerShape(50))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint ?: colors.textTertiary,
            modifier = Modifier.size(20.dp),
        )
        text?.let {
            AppText(it, style = AppTextStyle.SMALL, color = colors.textTertiary)
        }
    }
}

/** 评论行（对应 X 的回复样式：头像 + 名字 + 时间 + 正文）。 */
@Composable
private fun CommentRow(comment: PostComment, baseUrl: String) {
    val colors = LocalPurrColors.current
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                AppText(
                    comment.commenter.take(1).uppercase(),
                    style = AppTextStyle.SMALL,
                    color = colors.textSecondary,
                )
            }
            AppText(
                comment.commenter,
                style = AppTextStyle.MAIN,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(start = 10.dp),
            )
            AppText(
                " · " + Fmt.relativeIso(comment.published),
                style = AppTextStyle.SMALL,
                color = colors.textTertiary,
            )
        }
        HtmlText(
            html = comment.content,
            baseUrl = baseUrl,
            modifier = Modifier.padding(start = 42.dp, top = 4.dp),
        )
        AppDivider(Modifier.padding(start = 42.dp, top = 8.dp))
    }
}

/** 分区标题。 */
@Composable
private fun SectionHeader(text: String) {
    AppText(
        text,
        style = AppTextStyle.TITLE,
        fontSize = 18.sp,
        color = LocalPurrColors.current.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** 平台徽标（胶囊）：文字与底色取平台品牌色（Patreon 红 / Fanbox 蓝），未知平台回退主题色。 */
@Composable
private fun ServiceBadge(service: String) {
    val colors = LocalPurrColors.current
    val brand = com.archive.app.ui.theme.serviceBrandColor(service) ?: colors.primary
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(brand.copy(alpha = 0.20f))
            .padding(horizontal = 10.dp, vertical = 3.dp),
    ) {
        AppText(
            com.archive.app.ui.theme.servicePlatformLabel(service),
            style = AppTextStyle.SMALL,
            color = brand,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** 外部链接卡片：图标 + 标题 + 域名 + 外链图标。 */
@Composable
private fun ExternalLinkCard(link: ExternalLinks.Link, onClick: () -> Unit) {
    val colors = LocalPurrColors.current
    AppCard(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = LucideIcons.link,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(22.dp),
            )
            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                AppText(
                    link.title,
                    style = AppTextStyle.MAIN,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                AppText(link.host, style = AppTextStyle.SMALL, color = colors.textTertiary)
            }
            Icon(
                imageVector = LucideIcons.externalLink,
                contentDescription = androidx.compose.ui.res.stringResource(com.archive.app.R.string.cd_open_link),
                tint = colors.textTertiary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * 帖子标签：底色用内容平台的品牌色（Patreon 珊瑚橙 / Fanbox 蓝），
 * 让「这条帖子来自哪家」在标签上也一眼可辨；没有约定色的服务维持原来的中性卡片。
 */
@Composable
private fun SimpleTag(label: String, service: String) {
    val brand = serviceBrandColor(service)
    if (brand == null) {
        AppCard(onClick = null) {
            AppText(label, style = AppTextStyle.SMALL, modifier = Modifier.padding(horizontal = 4.dp))
        }
        return
    }
    Box(
        Modifier
            .clip(RoundedCornerShape(50))
            .background(brand)
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        AppText(label, style = AppTextStyle.SMALL, color = onServiceBrandColor(brand))
    }
}

/** 帖子里的一个视频：原始下标（决定全屏播放器的圆点位置）+ 可播放地址（站点未导入时为 null）。 */
private data class VideoEntry(
    val index: Int,
    val attachment: Attachment,
    val url: String?,
)
