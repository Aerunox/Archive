package com.archive.data.repository

import android.util.Log
import com.archive.core.model.DownloadRecord
import com.archive.core.model.DownloadStatus
import com.archive.core.model.DownloadType
import com.archive.data.download.DownloadFeedback
import com.archive.data.download.DownloadNotificationController
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 下载中心统一入口（协程版，彻底移除 WorkManager 依赖）。
 *
 * 职责：
 * - 统一图片/视频/附件下载队列管理
 * - 通过协程直接执行下载任务，无 WorkManager 初始化/调度问题
 * - 下载记录通过 DownloadHistoryManager（Room）持久化
 * - 去重指纹防止重复下载
 */
@Singleton
class DownloadCenter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val historyManager: DownloadHistoryManager,
    private val downloadRepository: DownloadRepository,
    private val httpDownloadManager: HttpDownloadManager,
    private val notificationController: DownloadNotificationController,
    private val feedback: DownloadFeedback,
    private val settingsManager: com.archive.core.store.SettingsManager
) : DownloadEnqueuer {

    companion object {
        private const val TAG = "DownloadCenter"
        private const val BUFFER_SIZE = 8192
        private const val PROGRESS_STEP = 5

        /**
         * 同时进行的下载任务上限（默认值）。
         * 文件服务器运维方要求：不要同时进行超过 5 个下载任务，避免占用过多带宽。
         * 超过上限的任务会挂起等待，直至有下载完成释放许可。
         * 实际上限以设置页配置为准（SettingsManager 钳制 1–5），见 [withDownloadPermit]。
         */
        private const val MAX_CONCURRENT_DOWNLOADS = 5

        /** 仅 Wi-Fi 下载时轮询网络状态的间隔（毫秒）。 */
        private const val WIFI_WAIT_POLL_MS = 30_000L

        fun dedupFingerprint(
            url: String,
            fileName: String,
            mimeType: String,
            type: DownloadType,
            account: String = ""
        ): String {
            val raw = "$account|$url|$fileName|$mimeType|${type.name}"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }
        }
    }

    /**
     * 并发下载信号量（可动态调整，FEATURE：设置页"最大并发下载数"）。
     * kotlinx.coroutines.Semaphore 不支持运行中扩容，故在队列完全空闲
     * （[permitHoldCount] == 0）时按新配置重建，进行中的任务不受影响。
     * 任意时刻并发数都不超过设置值，且设置值被钳制在 5 以内（服务器合规）。
     */
    private val semaphoreLock = Any()
    private var configuredPermits = MAX_CONCURRENT_DOWNLOADS
    private var downloadSemaphore = Semaphore(MAX_CONCURRENT_DOWNLOADS)
    private var permitHoldCount = 0

    init {
        // 初始许可数按用户设置（钳制 1–5），而非固定默认值
        configuredPermits = settingsManager.getMaxConcurrentDownloads()
        downloadSemaphore = Semaphore(configuredPermits)
    }

    /**
     * enqueue 串行化锁。防止快速连续点击下载按钮时两个并发的
     * enqueueDownload 因 Room upsert 尚未 commit 而互相漏查，
     * 导致同 URL 生成两条独立记录（id 不同但 dedupKey 相同）。
     */
    private val enqueueMutex = Mutex()

    // 下载协程作用域
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // 正在执行的下载任务（dedupKey -> true）
    private val activeDownloads = ConcurrentHashMap<String, Boolean>()

    /** 活跃下载条目：job 用于取消/等待；dedupKey 用于在最后一个同指纹任务退出时释放去重标记。 */
    private data class ActiveDownload(val job: Job, val dedupKey: String)

    /**
     * 正在执行的下载协程（recordId -> ActiveDownload）。
     *
     * 启动、取消、等待和清理都以 record.id 为粒度；同一 record.id 同时只允许一个
     * 活跃 job。协程级取消（Job.cancel）覆盖任务全生命周期（Wi-Fi/许可等待 + 下载 +
     * 临时文件→目标流写出阶段），清理在统一 finally 中按 Job 身份条件执行。
     */
    private val activeJobs = ConcurrentHashMap<String, ActiveDownload>()

    /** 保护 activeJobs / activeDownloads 的“检查并启动”和“按身份清理”原子性。 */
    private val launchLock = Any()

    /** cancelAll 执行期间拒绝新 job 启动，避免清理循环结束后仍有刚启动的任务漏网。 */
    @Volatile
    private var cancelAllInProgress = false

    /**
     * 已请求暂停的记录 ID（pause() 写入、协程 CancellationException 处理路径消费）。
     * 用于把"暂停导致的协程取消"与"用户取消"区分开：前者标 PAUSED，后者标 CANCELLED。
     */
    private val pausedRecordIds: MutableSet<String> =
        java.util.Collections.newSetFromMap(ConcurrentHashMap())

    /**
     * 各记录最近一次上报的进度百分比（recordId -> percent）。
     * 暂停时 Room 内存缓存可能尚未反映最后一次进度 UPDATE，用该表取准确值落 PAUSED 状态。
     */
    private val lastProgress = ConcurrentHashMap<String, Int>()

    /**
     * 各记录最近一次上报的字节位置与总长（recordId -> (currentBytes, totalBytes)）。
     * 暂停落库时随 PAUSED 状态一并写入断点检查点（FEAT-RESUME-RESTART）。
     */
    private val lastBytes = ConcurrentHashMap<String, Pair<Long, Long>>()

    // 取消语义：取消协程 + 取消在飞 HTTP Call，HttpDownloadManager 将 Call 中断映射为
    // CancellationException 走协程结构化并发，catch 块据此标 CANCELLED 而非 FAILED。

    override suspend fun enqueueImageDownload(
        url: String, fileName: String, mimeType: String, subfolderName: String?, orderIndex: Int?
    ): String = enqueueDownload(url, fileName, mimeType, DownloadType.IMAGE, subfolderName, orderIndex)

    override suspend fun enqueueVideoDownload(
        url: String, fileName: String, mimeType: String, subfolderName: String?, orderIndex: Int?
    ): String = enqueueDownload(url, fileName, mimeType, DownloadType.VIDEO, subfolderName, orderIndex)

    override suspend fun enqueueAttachmentDownload(
        url: String, fileName: String, mimeType: String, subfolderName: String?, orderIndex: Int?
    ): String = enqueueDownload(url, fileName, mimeType, DownloadType.ATTACHMENT, subfolderName, orderIndex)

    /**
     * preview_only 文件（站点仅收录预览、原图未导入，直接下载必 404）不发起下载，
     * 落一条带原因的 FAILED 记录（FEAT-PREVIEW-ONLY-SKIP）；
     * 站点补齐后在下载中心"失败"分类重试即可走正常下载。
     */
    override suspend fun enqueuePreviewOnlySkipped(
        url: String,
        fileName: String,
        mimeType: String,
        type: DownloadType
    ): String = enqueueMutex.withLock {
        // 站点只有预览、没有原图：直接告知用户，而不是让它看起来"点了在下载"
        feedback.skippedPreviewOnly(fileName)
        val key = dedupFingerprint(url, fileName, mimeType, type)
        // 同指纹已有任意状态记录（此前真实下载过/失败过）时不重复落"跳过"记录
        historyManager.findByDedupKey(key)?.let { existing ->
            Log.d(TAG, "enqueuePreviewOnlySkipped: dedup hit, returning existing record ${existing.id}")
            return@withLock existing.id
        }
        val record = DownloadRecord(
            id = UUID.randomUUID().toString(),
            url = url,
            fileName = fileName,
            mimeType = mimeType,
            type = type,
            dedupKey = key,
            status = DownloadStatus.FAILED,
            errorMessage = DownloadRecord.ERROR_PREVIEW_ONLY,
            createdAt = System.currentTimeMillis()
        )
        historyManager.upsert(record)
        Log.i(TAG, "enqueuePreviewOnlySkipped: record=${record.id} url=$url file=$fileName")
        record.id
    }

    private suspend fun enqueueDownload(
        url: String,
        fileName: String,
        mimeType: String,
        type: DownloadType,
        subfolderName: String? = null,
        orderIndex: Int? = null
    ): String = enqueueMutex.withLock {
        // 加锁保证 find → create → upsert 三段为原子操作。
        // 否则快速连续点击时，两个 enqueueDownload 交错执行，
        // 第二个在第一个 upsert 完成前就查 findActiveByDedupKey，
        // 会互相漏查，生成两条 dedupKey 相同但 id 不同的记录。
        val key = dedupFingerprint(url, fileName, mimeType, type)

        // 去重：相同指纹且正在下载的任务不重复入队
        historyManager.findActiveByDedupKey(key)?.let { record ->
            if (activeDownloads.containsKey(key) || activeJobs.containsKey(record.id)) {
                Log.d(TAG, "enqueueDownload: dedup hit, returning existing record ${record.id}")
                feedback.alreadyQueued(record.fileName)
                return@withLock record.id
            }
            // 记录存在但没有活跃下载 → 重新启动下载（沿用记录上已解析的子目录，不新建）
            Log.i(TAG, "enqueueDownload: restarting stale record ${record.id}")
            feedback.started(record.fileName)
            launchDownload(record)
            return@withLock record.id
        }

        // 「按作品分文件夹存放」：入队时解析唯一子目录名（同批同作品复用同一个）
        val subfolder = resolveBatchSubfolder(subfolderName)

        // 「文件命名格式」：按设置把原始文件名转换成最终保存名
        // （原始文件名 / 文件顺序「作品名(1)」/ 标题_时间「作品名_20251225-0742」）。
        // 去重指纹仍用原始文件名：改命名格式不会让同一文件重复下载。
        val finalFileName = downloadRepository.formatFileName(fileName, subfolderName, orderIndex)

        // 创建新下载记录
        val record = DownloadRecord(
            id = UUID.randomUUID().toString(),
            url = url,
            fileName = finalFileName,
            mimeType = mimeType,
            type = type,
            dedupKey = key,
            status = DownloadStatus.PENDING,
            createdAt = System.currentTimeMillis(),
            subfolder = subfolder
        )
        historyManager.upsert(record)
        Log.i(TAG, "enqueueDownload: new record=${record.id} url=$url file=$fileName subfolder=$subfolder")
        // 用户点下载后的即时反馈（连续入队会在 DownloadFeedback 里合并成一条）
        feedback.started(record.fileName)

        launchDownload(record)
        record.id
    }

    /**
     * 「按作品分文件夹存放」：把作品名解析成下载目录下的唯一子目录名。
     *
     * - 统一目录存放（设置关闭）或作品名为空 → null，行为与原版完全一致；
     * - 同一次下载动作（同一作品的一批文件，短时间连续入队）复用同一个已解析目录，
     *   避免一批文件被逐个编号成 `作品名`、`作品名(1)`、`作品名(2)`……；
     * - 重新下载同一作品（新的下载动作）→ 再次查现存目录解析出新编号，
     *   即「下载一个作品创建一个，重名加 (1)(2)(3)……」。
     */
    private suspend fun resolveBatchSubfolder(title: String?): String? {
        if (!settingsManager.isPerPostSubfolderEnabled()) return null
        if (title.isNullOrBlank()) return null
        return withContext(Dispatchers.IO) {
            subfolderResolveMutex.withLock {
                val now = System.currentTimeMillis()
                recentSubfolders.entries.removeAll { now - it.value.second > SUBFOLDER_BATCH_REUSE_MS }
                recentSubfolders[title]?.let { (name, ts) ->
                    recentSubfolders[title] = name to now
                    return@withContext name
                }
                val unique = downloadRepository.resolveUniqueSubfolderName(title)
                recentSubfolders[title] = unique to now
                unique
            }
        }
    }

    /** 同批入队复用窗口：同一作品名在该时间内连续入队视为同一次下载动作。 */
    private val SUBFOLDER_BATCH_REUSE_MS = 10_000L

    /** 同批复用表：作品名 → (已解析目录名, 最近入队时间)。 */
    private val recentSubfolders = ConcurrentHashMap<String, Pair<String, Long>>()
    private val subfolderResolveMutex = Mutex()

    /**
     * 原子启动一个下载协程：同一 record.id 同时只允许一个活跃 job。
     *
     * 用 UNDISPATCHED 启动 + 启动闸门：在 launchLock 内先让协程进入 try/finally
     * 并挂在闸门上，再登记 activeJobs、放行；cancel/pause 读取 activeJobs 也在
     * launchLock 内，因此不可能出现“job 已取消但协程未进入 try/finally”的清理盲区。
     * 同时避免 enqueue、retry、requestResume 竞争时重复启动。
     *
     * @return true = 本次启动了新 job；false = 该记录已有活跃 job，本次未启动。
     */
    private fun launchDownload(record: DownloadRecord): Boolean {
        // 旧版本迁移记录 dedupKey 可能为 null：用 record.id 构造仅本进程使用的键，
        // 让 retry/自愈仍能工作，不因缺少指纹直接静默失败。
        val key = record.dedupKey ?: "legacy:${record.id}"
        synchronized(launchLock) {
            if (cancelAllInProgress) {
                Log.d(TAG, "launchDownload: rejected during cancelAll: ${record.id}")
                return false
            }
            if (activeJobs.containsKey(record.id)) {
                Log.d(TAG, "launchDownload: record already active: ${record.id}")
                return false
            }
            val startGate = CompletableDeferred<Unit>()
            // UNDISPATCHED：立即在当前线程运行到 startGate.await()，确保 try/finally
            // 已经建立；随后才登记 activeJobs 并放行。
            val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                runDownloadJob(record, startGate)
            }
            activeDownloads[key] = true
            activeJobs[record.id] = ActiveDownload(job, key)
            startGate.complete(Unit)
        }
        return true
    }

    /**
     * 单个下载任务完整生命周期：Wi-Fi 等待、并发许可等待、实际下载都在同一个
     * try/catch/finally 内；任何阶段被 pause/cancel 取消，都统一落终态并清理。
     */
    private suspend fun runDownloadJob(record: DownloadRecord, startGate: CompletableDeferred<Unit>) {
        try {
            startGate.await()
            waitUntilWifiIfConfigured()
            // 并发上限：可配置（1–5，默认 5）。超过上限的任务在此挂起等待；
            // 等待许可期间被取消/暂停也会进入下面的 catch（此前这是清理盲区）。
            withDownloadPermit {
                executeDownload(record)
            }
        } catch (e: CancellationException) {
            // 协程取消路径分两支：
            // - 暂停（pause 写入 pausedRecordIds）→ 标 PAUSED，临时文件保留待续传
            // - 取消 → 标 CANCELLED，临时文件已由 HttpDownloadManager.cancel 删除
            // 状态写入用 NonCancellable 包裹：协程已处于取消态，
            // 不包裹的话 Room suspend UPDATE 会在第一个挂起点被取消吞掉。
            withContext(NonCancellable) {
                finishCancelled(record)
            }
            throw e
        } catch (e: Exception) {
            val progress = lastProgress.remove(record.id) ?: 0
            lastBytes.remove(record.id)
            Log.e(TAG, "Download failed: record=${record.id}", e)
            historyManager.updateStatus(
                record.id,
                DownloadStatus.FAILED,
                progress = progress,
                errorMessage = e.message ?: "Download failed"
            )
            notificationController.taskEnded(
                record.copy(
                    status = DownloadStatus.FAILED,
                    progress = progress,
                    errorMessage = e.message ?: "Download failed"
                )
            )
            // 失败也要有反馈（站点 404 / 链接过期 / 网络中断等）
            feedback.failed(record.fileName)
        } finally {
            // 唯一清理点：无论正常/失败/取消，都按 Job 身份移除。
            cleanupActive(record.id, currentCoroutineContext().job)
        }
    }

    /** 取消路径统一收尾：用暂停标志区分 PAUSED/CANCELLED，并清理内存进度。 */
    private suspend fun finishCancelled(record: DownloadRecord) {
        if (pausedRecordIds.remove(record.id)) {
            val progress = lastProgress.remove(record.id) ?: 0
            val (bytes, total) = lastBytes.remove(record.id) ?: (0L to 0L)
            Log.d(TAG, "Download paused: record=${record.id} progress=$progress bytes=$bytes")
            historyManager.updateStatusAndCheckpoint(
                record.id, DownloadStatus.PAUSED, progress, bytes, total
            )
            notificationController.taskEnded(
                record.copy(status = DownloadStatus.PAUSED, progress = progress)
            )
        } else {
            lastProgress.remove(record.id)
            lastBytes.remove(record.id)
            Log.d(TAG, "Download cancelled: record=${record.id}")
            historyManager.updateStatusAndCheckpoint(
                record.id, DownloadStatus.CANCELLED, 0, 0, 0
            )
            notificationController.taskEnded(record.copy(status = DownloadStatus.CANCELLED))
        }
    }

    /**
     * 清理活跃标记：只有 activeJobs 仍指向当前 job 才移除；同一 dedupKey 还有其它
     * 活跃记录时不释放 activeDownloads。全部操作在 launchLock 内，保证“清理/启动”原子。
     */
    private fun cleanupActive(recordId: String, job: Job) {
        synchronized(launchLock) {
            val active = activeJobs[recordId] ?: return
            if (active.job !== job) return
            activeJobs.remove(recordId, active)
            if (activeJobs.values.none { it.dedupKey == active.dedupKey }) {
                activeDownloads.remove(active.dedupKey, true)
            }
        }
    }

    /**
     * 以可动态调整的并发许可执行下载（FEATURE：设置页"最大并发下载数"）。
     * kotlinx.coroutines.Semaphore 不支持运行中扩容/缩容，故仅在队列完全空闲
     * （[permitHoldCount] == 0）时按新配置重建信号量；进行中的任务全部排空后才生效。
     * 设置值由 SettingsManager 钳制在 1–5，保证不突破文件服务器运维方要求的并发上限。
     */
    private suspend fun <T> withDownloadPermit(block: suspend () -> T): T {
        val semaphore = synchronized(semaphoreLock) {
            val desired = settingsManager.getMaxConcurrentDownloads()
            if (permitHoldCount == 0 && desired != configuredPermits) {
                configuredPermits = desired
                downloadSemaphore = Semaphore(desired)
            }
            downloadSemaphore
        }
        synchronized(semaphoreLock) { permitHoldCount++ }
        try {
            return semaphore.withPermit { block() }
        } finally {
            synchronized(semaphoreLock) { permitHoldCount-- }
        }
    }

    /**
     * 仅 Wi-Fi 下载（FEATURE）：开启"仅 Wi-Fi 下载"且当前不在 Wi-Fi 时挂起等待，
     * 网络就绪后继续。未开启该设置时立即返回。
     *
     * 等待用 NetworkCallback **即时唤醒**（旧实现 30s 轮询，Wi-Fi 恢复最多迟 30s
     * 才开下）。注册的 NetworkRequest 限定 WIFI transport + INTERNET capability，
     * 回调触发后仍以 [NetworkUtils.isOnWifi]（当前活跃网络判定）复核一次，
     * 与轮询口径一致；系统服务拿不到时退回轮询兜底。
     * 等待期间可被取消/暂停（挂起点抛 CancellationException 走既有处理路径）。
     */
    private suspend fun waitUntilWifiIfConfigured() {
        if (!settingsManager.isWifiOnlyDownloadEnabled()) return
        while (!com.archive.core.util.NetworkUtils.isOnWifi(context)) {
            Log.d(TAG, "Wifi-only download: waiting for Wi-Fi, record pending")
            if (!awaitWifiAvailable()) {
                // 无法注册监听（极旧 ROM / 服务异常）：退回轮询
                kotlinx.coroutines.delay(WIFI_WAIT_POLL_MS)
            }
            // 回调返回后 while 条件再复核：活跃网络切换完成才放行
        }
    }

    /**
     * 挂起直到 Wi-Fi 网络可用（或协程被取消）。
     * @return true = 收到 Wi-Fi 可用回调；false = 无法注册监听（调用方自行兜底）。
     */
    private suspend fun awaitWifiAvailable(): Boolean {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
            ?: return false
        return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            val resumed = java.util.concurrent.atomic.AtomicBoolean(false)
            var registered: android.net.ConnectivityManager.NetworkCallback? = null

            fun complete() {
                if (resumed.compareAndSet(false, true)) {
                    registered?.let { cb -> runCatching { cm.unregisterNetworkCallback(cb) } }
                    if (cont.isActive) cont.resumeWith(Result.success(true))
                }
            }

            val callback = object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    // 请求虽只注册了 WIFI transport，活跃网络切换有延迟：
                    // 仍按 isOnWifi（活跃网络判定）复核，与旧轮询口径一致
                    if (com.archive.core.util.NetworkUtils.isOnWifi(context)) complete()
                }
            }
            registered = callback
            cont.invokeOnCancellation {
                runCatching { cm.unregisterNetworkCallback(callback) }
            }
            val request = android.net.NetworkRequest.Builder()
                .addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
                .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val ok = runCatching { cm.registerNetworkCallback(request, callback) }.isSuccess
            // 注册后兜底复查：注册前瞬间可能恰好连上 Wi-Fi（事件已错过）
            if (!ok || com.archive.core.util.NetworkUtils.isOnWifi(context)) complete()
        }
    }

    private suspend fun executeDownload(record: DownloadRecord) {
        val recordId = record.id
        val url = record.url
        val fileName = record.fileName

        Log.i(TAG, "executeDownload START: record=$recordId url=$url")

        // 标记为运行中
        historyManager.updateStatus(recordId, DownloadStatus.RUNNING, progress = 0)
        // 通知栏：发出初始通知并确保持有前台服务（dataSync）保活
        notificationController.taskStarted(record)

        // 准备输出流
        val mimeType = record.mimeType.ifEmpty { guessMimeType(fileName) }
        val repoType = when (record.type) {
            DownloadType.IMAGE -> DownloadRepository.DownloadType.IMAGE
            DownloadType.VIDEO -> DownloadRepository.DownloadType.VIDEO
            else -> DownloadRepository.DownloadType.ATTACHMENT
        }
        val target = DownloadRepository.DownloadTarget(repoType, fileName, mimeType)
        // 「按作品分文件夹存放」：写入记录解析出的子目录（重试沿用同一目录，不重复编号）
        val opened = downloadRepository.openDownloadStream(target, record.subfolder)

        try {
            // 使用 HttpDownloadManager 流式下载（BUG-005：已替换 okdownload）。
            // 断点续传（FEAT-RESUME-RESTART）：传入记录上的持久化检查点，
            // 跨应用重启的 PAUSED / 崩溃遗留记录据此恢复 HTTP Range 续传；
            // 本次会话内暂停则由 HttpDownloadManager 的内存标志优先（用磁盘实际长度）。
            var lastReported = -1
            val totalRead = httpDownloadManager.download(
                url,
                opened.outputStream,
                resumeOffset = record.tempOffset,
                expectedTotal = record.tempTotal,
                tempKey = recordId
            ) { currentBytes, totalBytes ->
                // 通知栏进度（控制器内部自带 500ms 节流与 EMA 测速）：
                // 每次 64KB 读块都上报，不受下方 5% Room 写入步长限制，
                // 保证通知栏速度/进度平滑。
                notificationController.taskProgress(recordId, fileName, currentBytes, totalBytes)
                lastBytes[recordId] = currentBytes to totalBytes
                if (totalBytes > 0) {
                    val percent = (currentBytes * 100 / totalBytes).toInt().coerceIn(0, 99)
                    if (percent - lastReported >= PROGRESS_STEP) {
                        lastReported = percent
                        lastProgress[recordId] = percent
                        Log.d(TAG, "Download progress: $recordId $percent% / $totalBytes")
                        // 用 runBlocking 直接写 Room。
                        // 此 lambda 在 HttpDownloadManager.progressScope（Dispatchers.IO）执行，
                        // 不会阻塞 UI。HttpDownloadManager.download() 在返回前会先 join
                        // progressJob（即等此 lambda 执行完毕），保证 COMPLETED 写入前
                        // 所有进度 UPDATE 已落盘，彻底消除"COMPLETED 被 RUNNING 覆盖"的竞态。
                        // 检查点（FEAT-RESUME-RESTART）：字节位置与总长随进度一并落库，
                        // 进程被杀后重试也能从最近的 5% 检查点续传。
                        runBlocking {
                            historyManager.updateStatusAndCheckpoint(
                                recordId, DownloadStatus.RUNNING, percent, currentBytes, totalBytes
                            )
                        }
                    }
                }
            }

            // 完成。顺序不可颠倒：必须先 flush + close 输出流，再把 IS_PENDING 置 0。
            // IS_PENDING 归零的瞬间文件立刻对系统/图库/文件管理器可见，若此时数据
            // 还留在缓冲区未落盘，用户看到的就是 0 字节或损坏文件。
            opened.outputStream.flush()
            opened.outputStream.close()

            if (opened.requiresFinalize) downloadRepository.finalizeDownload(opened.uri)
            historyManager.updateStatus(
                recordId,
                DownloadStatus.COMPLETED,
                progress = 100,
                filePath = opened.uri.toString(),
                fileSize = totalRead
            )
            lastProgress.remove(recordId)
            notificationController.taskEnded(
                record.copy(
                    status = DownloadStatus.COMPLETED,
                    progress = 100,
                    filePath = opened.uri.toString(),
                    fileSize = totalRead
                )
            )
            Log.i(TAG, "executeDownload SUCCESS: record=$recordId size=$totalRead")
            // 完成提示（跟随设置页「下载完成通知」开关；批量下载会合并成一条）
            feedback.finished(fileName)
        } catch (e: Throwable) {
            // 失败/取消：先关流，再删掉半截文件（MediaStore 的 IS_PENDING=1 孤儿行
            // 或 SAF 目录里的 0 字节空文档），避免反复重试堆积垃圾。
            runCatching { opened.outputStream.close() }
            downloadRepository.abandonDownload(opened.uri, opened.isSaf)
            throw e
        }
    }

    private fun guessMimeType(fileName: String): String = when {
        fileName.endsWith(".jpg", true) || fileName.endsWith(".jpeg", true) -> "image/jpeg"
        fileName.endsWith(".png", true) -> "image/png"
        fileName.endsWith(".gif", true) -> "image/gif"
        fileName.endsWith(".webp", true) -> "image/webp"
        fileName.endsWith(".mp4", true) -> "video/mp4"
        fileName.endsWith(".webm", true) -> "video/webm"
        else -> "application/octet-stream"
    }

    /**
     * 取消指定下载任务。
     *
     * 取消语义：协程级取消（Job.cancel）覆盖包括"临时文件→目标流写出阶段"在内的
     * 所有执行阶段；同时取消在飞 HTTP Call，解除阻塞中的 socket 读，
     * HttpDownloadManager 会将其映射为 CancellationException → 记录标 CANCELLED。
     * 不在调用方提前清 activeDownloads/activeJobs：清理统一由协程 finally 按身份执行，
     * 避免"点了取消但协程尚未退出"的窗口放行同记录二次入队。
     *
     * 若记录没有活跃协程（暂停中 / 待自愈的 PENDING），直接落 CANCELLED 终态，
     * 避免状态滞留；同时按 record.id 清除暂停标志/临时文件并通知栏落终态。
     */
    fun cancel(id: String) {
        val task = synchronized(launchLock) { activeJobs[id] }
        // 先清暂停标志并取消 HTTP 调用/删除临时文件：catch 路径读取不到标志才会标 CANCELLED
        pausedRecordIds.remove(id)
        httpDownloadManager.cancel(id)
        if (task != null) {
            task.job.cancel()
        } else {
            lastProgress.remove(id)
            lastBytes.remove(id)
            scope.launch {
                // 内存快照可能尚未就绪（冷启动早期）：从 DB 兜底取记录发终态通知
                val record = historyManager.getRecord(id)
                    ?: historyManager.getRecordFromDb(id)
                historyManager.updateStatusAndCheckpoint(
                    id, DownloadStatus.CANCELLED, 0, 0, 0
                )
                record?.let {
                    notificationController.taskEnded(it.copy(status = DownloadStatus.CANCELLED))
                }
            }
        }
        Log.i(TAG, "cancel: record=$id")
    }

    /**
     * 暂停指定下载任务。
     *
     * 语义：协程取消 + HTTP Call 取消，但**保留临时文件**——pause 先写入
     * pausedRecordIds（区分暂停/取消）与 HttpDownloadManager 的暂停标志，
     * doDownloadToFile 的异常路径据此跳过临时文件删除；
     * [requestResume] 时以临时文件长度为起点走 HTTP Range 断点续传。
     * 协程 catch 路径负责落 PAUSED 状态并更新通知栏。
     */
    fun pause(id: String) {
        val task = synchronized(launchLock) { activeJobs[id] } ?: run {
            Log.w(TAG, "pause: no active job for record=$id")
            return
        }
        if (!task.job.isActive) {
            Log.w(TAG, "pause: job already finishing for record=$id")
            return
        }
        pausedRecordIds.add(id)
        // 暂停标志必须在 cancel 之前写入：否则 doDownloadToFile 的异常路径可能
        // 先看到“未暂停”而把临时文件删掉（尤其慢 IO / 冷启动时）。
        // HttpDownloadManager 按 record.id 管理，无需查内存快照/DB 取 url。
        httpDownloadManager.pause(id)
        task.job.cancel()
        Log.i(TAG, "pause: record=$id")
    }

    /**
     * 继续（恢复）暂停中的下载任务。
     * 只处理数据库状态为 PAUSED 的记录；PENDING/RUNNING 不重复启动，
     * CANCELLED/COMPLETED/FAILED 不在这里复活（FAILED 走显式 [retry]）。
     *
     * 若 HttpDownloadManager 仍持有该记录 ID 的暂停标志（本次会话内暂停），
     * downloadToFile 会消费标志并从临时文件长度处 Range 续传；
     * 跨应用重启的暂停记录（内存标志丢失）退回 Room 持久化断点
     * （tempOffset/tempTotal，FEAT-RESUME-RESTART）：服务端校验（206/416/总长比对）
     * 全部通过才续传，任一不满足自动从头下载，不会产出损坏文件。
     *
     * 非挂起实现（fire-and-forget）：调用方是通知栏服务 onStartCommand（非协程上下文），
     * 状态写入在 DownloadCenter 自有 scope 上执行。
     */
    fun requestResume(id: String) {
        scope.launch {
            // 以 DB 状态为准，避免内存 StateFlow 尚未刷新时把刚取消的记录再次拉起。
            val record = historyManager.getRecordFromDb(id)
                ?: historyManager.getRecord(id)
                ?: return@launch
            if (record.status != DownloadStatus.PAUSED) {
                Log.i(TAG, "requestResume: ignore record=$id status=${record.status}")
                return@launch
            }
            if (activeJobs.containsKey(id)) {
                Log.d(TAG, "requestResume: record already active: $id")
                return@launch
            }
            historyManager.updateStatus(
                id,
                DownloadStatus.PENDING,
                progress = record.progress,
                errorMessage = null
            )
            if (launchDownload(record)) {
                Log.i(TAG, "requestResume: record=$id")
            } else {
                Log.d(TAG, "requestResume: launch skipped, already active: $id")
            }
        }
    }

    /**
     * 重试下载任务：允许 FAILED / CANCELLED / PAUSED 显式重启；
     * PENDING / RUNNING / COMPLETED 不改状态也不启动新 job。
     * 已有活跃 job（含竞争启动）时直接返回，不会重复下载同一记录。
     */
    suspend fun retry(id: String): String? {
        val record = historyManager.getRecordFromDb(id)
            ?: historyManager.getRecord(id)
            ?: return null
        if (record.status != DownloadStatus.FAILED &&
            record.status != DownloadStatus.CANCELLED &&
            record.status != DownloadStatus.PAUSED
        ) {
            Log.i(TAG, "retry: ignore record=$id status=${record.status}")
            return id
        }
        if (activeJobs.containsKey(id)) {
            Log.d(TAG, "retry: record already active: $id")
            return id
        }
        historyManager.updateStatus(id, DownloadStatus.PENDING, progress = 0, errorMessage = null)
        if (!launchDownload(record)) {
            Log.d(TAG, "retry: launch skipped, already active: $id")
        }
        return id
    }

    /** 获取所有下载历史记录的 StateFlow。 */
    fun observeHistory() = historyManager.records

    /** 移除下载历史记录。 */
    suspend fun removeHistory(id: String) {
        cancel(id)
        historyManager.remove(id)
    }

    /** 清空所有下载历史。 */
    suspend fun clearAllHistory() {
        historyManager.clearAll()
    }

    /**
     * 取消并等待所有活跃下载任务完成收尾（登出/切换账号前调用）。
     *
     * 覆盖两种“活跃”：
     * 1. 内存中有 job 的任务（含等待 Wi-Fi / 并发许可 / 下载 / 写出）——取消并 join，
     *    等协程 catch/finally 写完 CANCELLED、撤销通知、清理 active 标记和临时文件；
     * 2. 数据库仍为 PENDING/RUNNING/PAUSED 但没有 job 的遗留记录（例如暂停后重启）——
     *    清暂停标志与临时文件，写 CANCELLED、撤销暂停通知。
     *
     * 完成后所有原活跃记录均为 CANCELLED；不删除任何下载历史记录（由调用方清理）。
     * 使用 NonCancellable：即使调用方随后被取消，也要把状态写入和 join 做完再返回。
     */
    suspend fun cancelAll() = withContext(NonCancellable) {
        synchronized(launchLock) { cancelAllInProgress = true }
        try {
            while (true) {
                val tasks = synchronized(launchLock) { activeJobs.toMap() }
                if (tasks.isNotEmpty()) {
                    for ((id, task) in tasks) {
                        pausedRecordIds.remove(id)
                        httpDownloadManager.cancel(id)
                        task.job.cancel()
                    }
                    tasks.values.forEach { it.job.join() }
                    continue
                }

                val activeRecords = historyManager.getAllRecordsFromDb().filter {
                    it.status == DownloadStatus.PENDING ||
                        it.status == DownloadStatus.RUNNING ||
                        it.status == DownloadStatus.PAUSED
                }
                if (activeRecords.isEmpty()) {
                    // 防竞态复检：清记录期间可能恰有新 job 启动，回到循环顶部再取消/join 一轮。
                    if (synchronized(launchLock) { activeJobs.isEmpty() }) break else continue
                }
                for (record in activeRecords) {
                    pausedRecordIds.remove(record.id)
                    httpDownloadManager.cancel(record.id)
                    historyManager.updateStatusAndCheckpoint(
                        record.id, DownloadStatus.CANCELLED, 0, 0, 0
                    )
                    lastProgress.remove(record.id)
                    lastBytes.remove(record.id)
                    notificationController.taskEnded(record.copy(status = DownloadStatus.CANCELLED))
                }
            }
        } finally {
            synchronized(launchLock) { cancelAllInProgress = false }
        }
    }

    /** 自愈：重启卡在 PENDING/RUNNING 的记录。 */
    suspend fun selfHealPending() {
        val pending = historyManager.getPendingRecords()
        for (record in pending) {
            // 以 record.id 判断是否已有活跃 job（不再用 dedupKey：legacy 记录可能为 null）；
            // launchDownload 内部还有原子检查，自愈与用户点击竞争时也只会启动一个 job。
            if (!activeJobs.containsKey(record.id)) {
                Log.i(TAG, "selfHeal: restarting record=${record.id}")
                launchDownload(record)
            }
        }
    }
}
