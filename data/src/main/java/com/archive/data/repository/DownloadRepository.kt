package com.archive.data.repository

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import com.archive.core.store.SettingsManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 统一下载仓库（P1；ARCH-003：已迁移至 Hilt 构造函数注入）。
 *
 * 解决问题：此前下载逻辑硬编码到系统 Pictures/Movies 下的 Pawchive 目录，
 * 用户在设置页选择的 SAF 目录完全不生效。
 *
 * 策略：
 * 1. 优先使用 SettingsManager 中已授权的 SAF 树 URI，通过 DocumentFile 写入；
 * 2. 未配置 SAF 目录时回退到 MediaStore 默认路径（行为与原实现一致）；
 * 3. 提供 MIME 类型与显示名称，由仓库统一决定写入位置。
 */
@Singleton
class DownloadRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsManager: SettingsManager
) {

    enum class DownloadType(val mediaCollection: Uri?, val defaultRelativeDir: String) {
        IMAGE(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_PICTURES + "/Pawchive"),
        VIDEO(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_MOVIES + "/Pawchive"),
        /** Non-media files must use Downloads, otherwise MediaStore rejects or hides them. */
        ATTACHMENT(null, Environment.DIRECTORY_DOWNLOADS + "/Pawchive");

        fun contentUriForVolume(): Uri {
            return when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this == IMAGE ->
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this == VIDEO ->
                    MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                // MediaStore.Downloads 仅存在于 API 29+，必须在此守卫内访问，
                // 否则枚举初始化会直接在低版本设备上 NoClassDefFoundError 闪退。
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && this == ATTACHMENT ->
                    MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                // API < 29 无 MediaStore.Downloads；Files 集合自 API 1 即存在。
                this == ATTACHMENT -> MediaStore.Files.getContentUri("external")
                else -> mediaCollection!!
            }
        }
    }

    data class DownloadTarget(
        val type: DownloadType,
        val displayName: String,
        val mimeType: String
    )

    /** The saved URI is retained for both SAF and MediaStore so completed files can be opened. */
    data class OpenedDownloadStream(
        val outputStream: OutputStream,
        val uri: Uri,
        val requiresFinalize: Boolean,
        /** true 表示写入的是 SAF 文档（DocumentFile 自管理，无需 IS_PENDING 收尾）。 */
        val isSaf: Boolean
    )

    /**
     * 净化显示名。
     *
     * MediaStore 的 DISPLAY_NAME 与 DocumentsProvider 的 createDocument 都拒绝路径
     * 分隔符与控制字符。服务端返回的文件名可能形如 `sub/dir/图 片.jpg`，直接写入
     * MediaStore 会抛 IllegalArgumentException，表现为"保存失败"且没有任何文件产出。
     */
    fun sanitizeDisplayName(name: String): String {
        val cleaned = ILLEGAL_NAME_CHARS.replace(name.trim(), "_")
        return cleaned.ifEmpty { "download" }
    }

    /**
     * 「按作品分文件夹存放」：解析一个**当前不存在**的子目录名。
     *
     * 与下载目录（SAF 树）现存子目录名比对：无重名直接用净化后的作品名；
     * 重名依次加括号数字 `作品名(1)`、`作品名(2)`……直到没有冲突。
     * SAF 目录不可用时返回净化后的名字本身（写入时降级，不做编号）。
     */
    fun resolveUniqueSubfolderName(base: String): String {
        val cleaned = sanitizeDirectoryName(base)
        val treeUri = settingsManager.getDownloadTreeUri() ?: return cleaned
        return try {
            val tree = DocumentFile.fromTreeUri(context, treeUri) ?: return cleaned
            val existing = tree.listFiles().mapNotNull { it.name }.toHashSet()
            if (!existing.contains(cleaned)) return cleaned
            var i = 1
            while (existing.contains("$cleaned($i)")) i++
            "$cleaned($i)"
        } catch (e: Exception) {
            Log.w(TAG, "resolveUniqueSubfolderName failed: $base", e)
            cleaned
        }
    }

    /** 目录名净化：与文件名同一套非法字符清理，另截断到 120 字符（避免文件系统长度限制）。 */
    fun sanitizeDirectoryName(name: String): String {
        return sanitizeDisplayName(name).take(120)
    }

    /**
     * 按设置「文件命名格式」把原始文件名转换成最终保存名。
     *
     * - ORIGINAL：文件本来的名字，不做加工；
     * - TIMESTAMP（界面文案「文件顺序」）：按作品名 + 网站内排序编号命名，`作品名(1).jpg`、
     *   `作品名(2).jpg`……；缺作品名或序号时回退原始文件名；
     * - TITLE_TIME（「标题_时间」）：`作品名_20251225-0742.jpg`，时间取**下载时刻**；
     *   缺作品名时回退原始文件名。
     *
     * @param original 原始文件名（保留扩展名）
     * @param postTitle 作品标题（可为 null）
     * @param orderIndex 该文件在作品内的网站排序（1 起算；null 表示未知）
     */
    fun formatFileName(original: String, postTitle: String?, orderIndex: Int?): String {
        return when (settingsManager.getFilenameFormat()) {
            SettingsManager.FilenameFormat.ORIGINAL -> original
            SettingsManager.FilenameFormat.TIMESTAMP -> {
                val title = postTitle?.takeIf { it.isNotBlank() }
                val idx = orderIndex?.takeIf { it >= 1 }
                if (title == null || idx == null) original
                else "${sanitizeDirectoryName(title)}($idx)${extensionOf(original)}"
            }
            SettingsManager.FilenameFormat.TITLE_TIME -> {
                val title = postTitle?.takeIf { it.isNotBlank() }
                if (title == null) original
                else "${sanitizeDirectoryName(title)}_" +
                    java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")
                        .format(java.time.LocalDateTime.now()) + extensionOf(original)
            }
        }
    }

    /** 取原始文件名的扩展名（含点；无扩展名返回空串）。 */
    private fun extensionOf(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return if (ext.isBlank()) "" else ".$ext"
    }

    /**
     * 直接写入系统相册（MediaStore，Pictures/Pawchive 或 Movies/Pawchive），
     * 供「保存到相册」相关功能使用。图片进 Images 集合，视频进 Videos 集合。
     *
     * 与 [openDownloadStream] 的区别：**不走** SAF 下载目录与「是否建子文件夹」设置，
     * 无论用户下载目录配成什么，文件都进系统相册（照片 App 可见）。
     */
    fun openGalleryStream(displayName: String, mimeType: String): OpenedDownloadStream {
        val resolver = context.contentResolver
        val isVideo = mimeType.startsWith("video/")
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, sanitizeDisplayName(displayName))
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val baseDir = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$baseDir/Pawchive")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val collection = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            isVideo -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val uri = resolver.insert(collection, contentValues)
            ?: throw Exception("Failed to create gallery entry")
        try {
            val os = resolver.openOutputStream(uri) ?: throw Exception("Failed to open output stream")
            return OpenedDownloadStream(os, uri, requiresFinalize = true, isSaf = false)
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /**
     * 打开一个输出流用于写入下载内容。
     *
     * 返回 [OpenedDownloadStream]：
     * - SAF 路径：uri 为文档 URI，requiresFinalize=false（DocumentFile 自管理）；
     * - MediaStore 路径：uri 为媒体条目 URI，requiresFinalize=true（需 [finalizeDownload] 收尾）。
     *
     * @param subfolder 「按作品分文件夹存放」的子目录名（null = 直接放下载目录/默认路径）。
     *                  SAF 下先找/建子目录再写文件；MediaStore 下拼进 RELATIVE_PATH。
     *
     * 失败时抛出 Exception，调用方负责提示用户。
     */
    fun openDownloadStream(target: DownloadTarget, subfolder: String? = null): OpenedDownloadStream {
        val displayName = sanitizeDisplayName(target.displayName)
        val treeUri = settingsManager.getDownloadTreeUri()

        // 1) 优先使用 SAF 树 URI
        if (treeUri != null) {
            try {
                val tree = DocumentFile.fromTreeUri(context, treeUri)
                    ?: throw Exception("SAF directory unavailable")
                // 不预先用 tree.canWrite() 判定：部分 DocumentsProvider 对树 URI 恒返回
                // false，会让用户已授权并持久化的目录被误判为不可写，导致设置页里
                // 选定的下载位置永远不生效、文件偷偷落到 MediaStore 默认目录。
                // 直接尝试创建，失败再由下面的 catch 统一降级。
                val dir = if (subfolder != null) {
                    // 支持多级相对路径（如「解压/作品名」）：逐级查找/创建
                    var cur = tree
                    subfolder.split('/')
                        .filter { it.isNotBlank() }
                        .forEach { part -> cur = findOrCreateSubfolder(cur, part) }
                    cur
                } else {
                    tree
                }
                val file = dir.createFile(target.mimeType, displayName)
                    ?: throw Exception("Failed to create file in SAF directory")
                val os = try {
                    context.contentResolver.openOutputStream(file.uri)
                } catch (e: Exception) {
                    runCatching { file.delete() }
                    throw e
                }
                if (os == null) {
                    runCatching { file.delete() }
                    throw Exception("Failed to open output stream")
                }
                return OpenedDownloadStream(os, file.uri, requiresFinalize = false, isSaf = true)
            } catch (e: Exception) {
                // SAF 不可用时降级到 MediaStore（不中断下载流程）
                Log.w(TAG, "SAF write unavailable, falling back to MediaStore", e)
            }
        }

        // 2) 回退到 MediaStore
        val resolver = context.contentResolver
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, target.mimeType)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    if (subfolder != null) "${target.type.defaultRelativeDir}/$subfolder"
                    else target.type.defaultRelativeDir,
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }
        val collection = target.type.contentUriForVolume()
        val uri = resolver.insert(collection, contentValues) ?: throw Exception("Failed to create media entry")
        try {
            val os = resolver.openOutputStream(uri) ?: throw Exception("Failed to open output stream")
            return OpenedDownloadStream(os, uri, requiresFinalize = true, isSaf = false)
        } catch (e: Exception) {
            // The row is still hidden (IS_PENDING=1); delete it to avoid orphaned files.
            runCatching { resolver.delete(uri, null, null) }
            throw e
        }
    }

    /**
     * 找到或创建 SAF 树下的子目录。
     * 进程内串行（synchronized）：同一批文件并发下载时都走这里，若并发 createDirectory
     * 同名目录，DocumentsProvider 会给后到的自动改名成 `name (1)`，凭空多出重复文件夹。
     */
    private fun findOrCreateSubfolder(tree: DocumentFile, name: String): DocumentFile {
        synchronized(subfolderLock) {
            tree.listFiles().firstOrNull { it.isDirectory && it.name == name }?.let { return it }
            return tree.createDirectory(name)
                ?: throw Exception("Failed to create subfolder: $name")
        }
    }

    private val subfolderLock = Any()

    /**
     * 放弃一次未完成的写入，删除半截文件。
     *
     * MediaStore 下条目处于 IS_PENDING=1（对系统不可见但占用存储），
     * SAF 下则是一个 0 字节空文档。此前下载失败/取消从不清理，反复重试会在
     * 用户目录里堆出一堆看不见的垃圾文件。
     */
    fun abandonDownload(uri: Uri?, isSaf: Boolean) {
        if (uri == null) return
        try {
            if (isSaf) {
                DocumentsContract.deleteDocument(context.contentResolver, uri)
            } else {
                context.contentResolver.delete(uri, null, null)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to abandon download: $uri", e)
        }
    }

    /**
     * 下载完成后调用，标记 MediaStore 条目为已完成（IS_PENDING=0）。
     * SAF 路径下 uri 为 null，此方法为空操作。
     */
    fun finalizeDownload(uri: Uri?) {
        if (uri == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        try {
            val contentValues = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(uri, contentValues, null, null)
        } catch (e: Exception) {
            // ARCH-008：IS_PENDING 标记失败会导致 MediaStore 条目不可见，记录日志
            Log.w(TAG, "finalizeDownload failed: $uri", e)
        }
    }

    // ===== 下载中心 · 文件浏览（下载管理器）=====

    /** 已下载的单个文件（浏览模型）。 */
    data class DownloadedFile(
        val uri: Uri,
        val name: String,
        val size: Long,
        val lastModified: Long,
        val mimeType: String,
    )

    /** 作品文件夹；name 形如「未整理」表示散落在下载根目录的文件。 */
    data class DownloadWorkFolder(
        val name: String,
        /** 文件夹自身在 SAF 树中的文档 URI（MediaStore 分组下为 null，删除时只删文件）。 */
        val dirUri: Uri?,
        val files: List<DownloadedFile>,
    )

    /**
     * 枚举下载目录，按作品子文件夹分组（下载管理器主页）。
     * - SAF 树可用：根目录子文件夹 = 作品文件夹，根目录散落文件归入「未整理」；
     * - SAF 不可用（回退 MediaStore）：按 RELATIVE_PATH 分组（Q+），<Q 返回空。
     */
    fun listDownloadedFolders(): List<DownloadWorkFolder> {
        val treeUri = settingsManager.getDownloadTreeUri()
        if (treeUri != null) {
            val tree = DocumentFile.fromTreeUri(context, treeUri)
            if (tree != null) {
                return try {
                    val folders = mutableListOf<DownloadWorkFolder>()
                    val loose = mutableListOf<DownloadedFile>()
                    for (entry in tree.listFiles()) {
                        val name = entry.name ?: continue
                        if (entry.isDirectory) {
                            val directFiles = entry.listFiles()
                                .filter { !it.isDirectory }
                                .mapNotNull { toDownloadedFile(it) }
                                .sortedBy { it.name.lowercase() }
                            if (directFiles.isNotEmpty()) {
                                folders.add(DownloadWorkFolder(name, entry.uri, directFiles))
                            }
                            // 「解压文件夹」（兼容旧版「解压」）：把里面的作品子文件夹展开成
                            // 作品卡片（显示名「解压文件夹/作品名」），这样解压后仍能在下载中心
                            // 直接点开、左右滑动返回主页。
                            if (isExtractDirName(name)) {
                                for (child in entry.listFiles()) {
                                    if (!child.isDirectory) continue
                                    val childName = child.name ?: continue
                                    val childFiles = child.listFiles()
                                        .filter { !it.isDirectory }
                                        .mapNotNull { toDownloadedFile(it) }
                                        .sortedBy { it.name.lowercase() }
                                    if (childFiles.isEmpty()) continue
                                    folders.add(
                                        DownloadWorkFolder(
                                            name = "$name/$childName",
                                            dirUri = child.uri,
                                            files = childFiles,
                                        ),
                                    )
                                }
                            }
                        } else {
                            toDownloadedFile(entry)?.let { loose.add(it) }
                        }
                    }
                    // 作品文件夹按名字排序，「未整理」固定排最后
                    folders.sortBy { it.name.lowercase() }
                    if (loose.isNotEmpty()) {
                        folders.add(
                            DownloadWorkFolder("未整理", null, loose.sortedBy { it.name.lowercase() }),
                        )
                    }
                    folders
                } catch (e: Exception) {
                    Log.w(TAG, "listDownloadedFolders: SAF enumeration failed", e)
                    emptyList()
                }
            }
        }
        return listMediaStoreFolders()
    }

    private fun toDownloadedFile(doc: DocumentFile): DownloadedFile? {
        val name = doc.name ?: return null
        val lastModified = doc.lastModified()
        return DownloadedFile(
            uri = doc.uri,
            name = name,
            size = resolveDocumentSize(doc, lastModified),
            lastModified = lastModified,
            mimeType = doc.type ?: guessMime(name),
        )
    }

    private val documentSizeCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Long>>()

    /**
     * 可靠地取 SAF 文档大小。
     *
     * 部分 DocumentsProvider（以及通过 ACTION_CREATE_DOCUMENT 新建后刚写完的文档）对
     * `DocumentFile.length()` 返回 0（尤其是压缩包），导致下载中心里显示 0 B。
     * 依次回退：DocumentsContract.COLUMN_SIZE 查询 → 文件描述符 length →
     * 兜底读流统计字节数（结果按 URI + 修改时间缓存，避免每次刷新重复读大文件）。
     */
    private fun resolveDocumentSize(doc: DocumentFile, lastModified: Long): Long {
        val key = doc.uri.toString()
        documentSizeCache[key]?.let { (cachedModified, cachedSize) ->
            if (cachedModified == lastModified && cachedSize > 0L) return cachedSize
        }
        var size = runCatching { doc.length() }.getOrDefault(0L)
        if (size <= 0L) {
            size = runCatching {
                context.contentResolver.query(
                    doc.uri,
                    arrayOf(DocumentsContract.Document.COLUMN_SIZE),
                    null,
                    null,
                    null,
                )?.use { c -> if (c.moveToFirst()) c.getLong(0).coerceAtLeast(0L) else 0L } ?: 0L
            }.getOrDefault(0L)
        }
        if (size <= 0L) {
            size = runCatching {
                context.contentResolver.openAssetFileDescriptor(doc.uri, "r")?.use { afd ->
                    if (afd.length > 0L) afd.length else 0L
                } ?: 0L
            }.getOrDefault(0L)
        }
        if (size <= 0L) {
            size = runCatching {
                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                    var total = 0L
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                    }
                    total
                } ?: 0L
            }.getOrDefault(0L)
        }
        if (size > 0L) documentSizeCache[key] = lastModified to size
        return size
    }

    /** SAF 不可用时的 MediaStore 回退枚举（API 29+）：按 RELATIVE_PATH 分组。 */
    private fun listMediaStoreFolders(): List<DownloadWorkFolder> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return emptyList()
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.RELATIVE_PATH,
        )
        val selection = "(" +
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR " +
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR " +
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?)"
        val args = arrayOf("Pictures/Pawchive%", "Movies/Pawchive%", "Download/%")
        return try {
            val grouped = linkedMapOf<String, MutableList<DownloadedFile>>()
            resolver.query(collection, projection, selection, args, null)?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val dateIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val mimeIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val pathIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)
                while (cursor.moveToNext()) {
                    val name = cursor.getString(nameIdx) ?: continue
                    val relPath = cursor.getString(pathIdx) ?: ""
                    val trimmedPath = relPath.trimEnd('/')
                    val folderName = trimmedPath.substringAfterLast('/', "")
                    // 根目录（Pictures/Pawchive、Movies/Pawchive、Download）→「未整理」
                    val isRoot = trimmedPath in
                        setOf("Pictures/Pawchive", "Movies/Pawchive", "Download") || folderName == ""
                    // 解压目录下的子文件夹：与 SAF 列表保持同一显示名「解压文件夹/作品名」
                    val parentName = trimmedPath.substringBeforeLast('/', "")
                        .substringAfterLast('/')
                    val extractParent = isExtractDirName(parentName)
                    val key = when {
                        isRoot -> "未整理"
                        extractParent && !isExtractDirName(folderName) -> "$parentName/$folderName"
                        else -> folderName
                    }
                    val file = DownloadedFile(
                        uri = ContentUris.withAppendedId(collection, cursor.getLong(idIdx)),
                        name = name,
                        size = cursor.getLong(sizeIdx),
                        lastModified = cursor.getLong(dateIdx) * 1000L,
                        mimeType = cursor.getString(mimeIdx) ?: guessMime(name),
                    )
                    grouped.getOrPut(key) { mutableListOf() }.add(file)
                }
            }
            grouped.map { (name, files) ->
                DownloadWorkFolder(name, null, files.sortedBy { it.name.lowercase() })
            }.sortedBy { if (it.name == "未整理") "\uFFFF" else it.name.lowercase() }
        } catch (e: Exception) {
            Log.w(TAG, "listMediaStoreFolders failed", e)
            emptyList()
        }
    }

    /** 删除单个已下载文件（SAF 文档 URI 与 MediaStore URI 都走 provider delete）。 */
    fun deleteFile(uri: Uri): Boolean = try {
        if (DocumentsContract.isDocumentUri(context, uri)) {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } else {
            try {
                context.contentResolver.delete(uri, null, null) > 0
            } catch (e: Exception) {
                Log.w(TAG, "deleteFile (media) failed: $uri", e)
                false
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "deleteFile failed: $uri", e)
        false
    }

    /** 删除 SAF 文件夹（先由调用方清空内容；此方法删除空目录本身）。 */
    fun deleteDirectory(uri: Uri?): Boolean {
        if (uri == null) return false
        return try {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        } catch (e: Exception) {
            Log.w(TAG, "deleteDirectory failed: $uri", e)
            false
        }
    }

    // ===== 下载中心 · 压缩包预览 / 解压（zip4j，支持密码 zip）=====

    data class ZipEntryInfo(
        val name: String,
        val size: Long,
        val isDirectory: Boolean,
    )

    /** 压缩包元信息：条目列表 + 是否加密。 */
    data class ZipMeta(
        val entries: List<ZipEntryInfo>,
        val encrypted: Boolean,
    )

    /** 密码错误信号：解压/预览时密码不对，由调用方提示重新输入。 */
    class ZipWrongPasswordException(message: String) : Exception(message)

    /** 把压缩包复制到 cache（预览/解压共用），已缓存则直接复用。 */
    private fun cacheZipFile(zipUri: Uri): java.io.File {
        val dir = java.io.File(context.cacheDir, "zip_preview").apply { mkdirs() }
        val file = java.io.File(dir, Integer.toHexString(zipUri.toString().hashCode()) + ".zip")
        if (file.exists() && file.length() > 0L) return file
        val input = context.contentResolver.openInputStream(zipUri)
            ?: throw Exception("无法读取压缩包")
        try {
            java.io.FileOutputStream(file).use { input.copyTo(it) }
        } catch (e: Exception) {
            file.delete()
            throw e
        }
        return file
    }

    /** 列出压缩包内条目（预览）。仅 zip；其余格式抛异常由调用方提示。 */
    fun zipMeta(zipUri: Uri): ZipMeta {
        val f = cacheZipFile(zipUri)
        val zip = net.lingala.zip4j.ZipFile(f)
        val headers = zip.fileHeaders
        return ZipMeta(
            entries = headers
                .sortedBy { it.fileName.lowercase() }
                .map { ZipEntryInfo(it.fileName, it.uncompressedSize, it.isDirectory) },
            encrypted = zip.isEncrypted,
        )
    }

    /**
     * 解压单个条目到 cache 临时文件（压缩包内图片/视频预览用）。
     * 返回的临时文件由调用方预览结束后删除（[deleteTempZipEntry]）。
     * 加密包密码不对时抛 [ZipWrongPasswordException]。
     */
    fun zipEntryToTempFile(zipUri: Uri, entryName: String, password: String?): java.io.File {
        val f = cacheZipFile(zipUri)
        val zip = net.lingala.zip4j.ZipFile(f)
        if (password != null) zip.setPassword(password.toCharArray())
        val header = zip.fileHeaders.firstOrNull { it.fileName == entryName && !it.isDirectory }
            ?: throw Exception("压缩包内找不到该文件")
        val outDir = java.io.File(context.cacheDir, "zip_entry_temp").apply { mkdirs() }
        val safeName = sanitizeDisplayName(entryName.substringAfterLast('/')).ifBlank { "entry" }
        val out = java.io.File(outDir, Integer.toHexString(zipUri.toString().hashCode()) + "_" +
            Integer.toHexString(entryName.hashCode()) + "_" + safeName)
        try {
            zip.getInputStream(header).use { input ->
                java.io.FileOutputStream(out).use { input.copyTo(it) }
            }
        } catch (e: net.lingala.zip4j.exception.ZipException) {
            out.delete()
            if (e.type == net.lingala.zip4j.exception.ZipException.Type.WRONG_PASSWORD) {
                throw ZipWrongPasswordException("密码错误")
            }
            throw e
        } catch (e: Exception) {
            out.delete()
            throw e
        }
        return out
    }

    /** 预览结束后清理临时文件（文件本体 + 空的临时目录）。 */
    fun deleteTempZipEntry(file: java.io.File) {
        runCatching {
            file.delete()
            file.parentFile?.takeIf { it.name == "zip_entry_temp" && it.isDirectory }
                ?.takeIf { it.listFiles()?.isEmpty() == true }
                ?.delete()
        }
    }

    /**
     * 解压 zip 到下载目录的**唯一**子文件夹：调用方先用 [resolveZipTargetFolder]
     * 解析出不重名的作品名再传入（openDownloadStream 会自动建目录）。
     * entryNames 为 null 时解压全部条目，非 null 时只解压其中的条目（按压缩包内完整条目名匹配）。
     * 返回解压出的文件数；onFile 上报当前处理的文件名与大小；onProgress 上报 (done, total)。
     * 加密包：password 为 null 或错误时抛 [ZipWrongPasswordException]。
     */
    fun extractZip(
        zipUri: Uri,
        targetSubfolder: String?,
        password: String? = null,
        entryNames: Set<String>? = null,
        onFile: (name: String, size: Long) -> Unit = { _, _ -> },
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Int {
        val f = cacheZipFile(zipUri)
        val zip = net.lingala.zip4j.ZipFile(f)
        if (password != null) zip.setPassword(password.toCharArray())
        val entries = zip.fileHeaders
            .filter { !it.isDirectory }
            .filter { entryNames == null || it.fileName in entryNames }
        if (entries.isEmpty()) throw Exception("压缩包内没有文件")
        var done = 0
        for (header in entries) {
            // 条目名拍平取最后一段（跳过 zip 内部目录层级）
            val name = header.fileName.trim().substringAfterLast('/')
            if (name.isBlank()) continue
            onFile(name, header.uncompressedSize)
            val target = DownloadTarget(DownloadType.ATTACHMENT, name, guessMime(name))
            val opened = openDownloadStream(target, targetSubfolder)
            try {
                zip.getInputStream(header).use { input ->
                    opened.outputStream.use { input.copyTo(it) }
                }
                if (opened.requiresFinalize) finalizeDownload(opened.uri)
            } catch (e: net.lingala.zip4j.exception.ZipException) {
                abandonDownload(opened.uri, opened.isSaf)
                if (e.type == net.lingala.zip4j.exception.ZipException.Type.WRONG_PASSWORD) {
                    throw ZipWrongPasswordException("密码错误")
                }
                throw e
            } catch (e: Exception) {
                abandonDownload(opened.uri, opened.isSaf)
                throw e
            }
            done++
            onProgress(done, entries.size)
        }
        return done
    }

    /**
     * 解压目标子文件夹名：取压缩包文件名（去扩展名）净化后作为作品名，
     * 与下载目录现存文件夹重名时依次加括号编号 `作品名(1)`、`作品名(2)`……
     */
    fun resolveZipTargetFolder(zipName: String): String {
        val base = sanitizeDirectoryName(zipName.substringBeforeLast('.'))
        val unique = resolveUniqueInExtractDir(base)
        return "$EXTRACT_DIR/$unique"
    }

    /**
     * 在下载目录的「解压文件夹」子文件夹内解析不重名目录名（不存在则直接用 base）。
     * 只跟「解压文件夹」目录内的现有子文件夹比对，不会和下载目录根部的作品文件夹冲突。
     */
    private fun resolveUniqueInExtractDir(base: String): String {
        val treeUri = settingsManager.getDownloadTreeUri() ?: return base
        return try {
            val tree = DocumentFile.fromTreeUri(context, treeUri) ?: return base
            val extractDir = tree.listFiles()
                .firstOrNull { it.isDirectory && it.name == EXTRACT_DIR }
            val existing = extractDir?.listFiles()
                ?.mapNotNull { it.name }
                ?.toHashSet()
                ?: emptySet()
            if (!existing.contains(base)) return base
            var i = 1
            while (existing.contains("$base($i)")) i++
            "$base($i)"
        } catch (e: Exception) {
            Log.w(TAG, "resolveUniqueInExtractDir failed: $base", e)
            base
        }
    }

    /** 按扩展名猜 MIME（压缩包解压/枚举兜底用）。 */
    fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "gif" -> "image/gif"
            "webp" -> "image/webp"
            "bmp" -> "image/bmp"
            "svg" -> "image/svg+xml"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "mp3" -> "audio/mpeg"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "pdf" -> "application/pdf"
            "zip" -> "application/zip"
            "rar" -> "application/vnd.rar"
            "7z" -> "application/x-7z-compressed"
            "txt" -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    private companion object {
        const val TAG = "DownloadRepository"

        /** 解压输出统一放在下载目录下的这个子文件夹里（首次解压时自动创建）。 */
        const val EXTRACT_DIR = "解压文件夹"

        /** 旧版使用的解压目录名，仅用于兼容已解压过的旧文件，新解压一律进 EXTRACT_DIR。 */
        const val LEGACY_EXTRACT_DIR = "解压"

        fun isExtractDirName(name: String): Boolean =
            name == EXTRACT_DIR || name == LEGACY_EXTRACT_DIR
        /** MediaStore / DocumentsProvider 均不接受的文件名字符（路径分隔符、控制字符等）。 */
        val ILLEGAL_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]")
    }
}
