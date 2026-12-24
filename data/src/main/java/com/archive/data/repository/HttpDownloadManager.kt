package com.archive.data.repository

import android.content.Context
import android.util.Log
import com.archive.core.api.ApiClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * HTTP 流式下载管理器（BUG-005：替换 okdownload 1.0.7）。
 *
 * 为什么移除 okdownload（源码逐行取证，见 .tmp-okdownload-src 与 2026-09-12 工作日志）：
 * 1. 断点续传从未生效——旧实现每次尝试前都清断点 + 删临时文件，okdownload 的核心价值
 *    被自己的调用方禁用，留下的是全套风险：多块下载（块数由服务器 Accept-Ranges 决定，
 *    1–5 块）、sync 线程、breakpoint store、offset 校验。
 * 2. [com.liulishuo.okdownload.core.file.MultiPointOutputStream.ensureSync] 在等待落盘
 *    同步时调用无超时的 `LockSupport.park()`；sync 线程一旦因异常退出（异常还被吞掉），
 *    fetch 线程永久阻塞，okdownload 永不派发 taskEnd → 上层协程永不 resume →
 *    记录永久停在最后一个进度值（表现为"卡在 99%"），并泄漏 Semaphore 许可与并发槽。
 * 3. [com.liulishuo.okdownload.core.file.MultiPointOutputStream.inspectComplete] 的
 *    "The current offset on block-info isn't update correct" 校验在落盘进度与总长度
 *    不一致（响应被截断/增量未提交）时直接抛 IOException。
 * 4. 多块下载会对同一文件并发发起多个 Range 请求，与文件服务器运维方
 *    "不要每秒对同一文件发起超过 1 次请求"的要求直接冲突。
 *
 * 替代实现的行为约定：
 * - 单连接单请求，直接流式写临时文件；成功后由 [download] 分块拷贝到目标输出流
 *   （保留"下载阶段不碰目标流"的既有正确性设计，重试不会污染已写出的字节）。
 * - 进度取实际已读字节数（旧实现用 file.length()，而 okdownload 预分配会让文件长度
 *   在下载开始前就等于总长度，导致进度一开局就被 coerce 成 99%）。
 * - 读循环每 64KB 检查一次协程活跃性：取消可即时打断下载与写出两个阶段。
 * - OkHttp readTimeout(60s) 保证连接停滞会超时失败，而不是无限等待。
 * - 校验 Content-Length 与实际读取字节数：响应被截断时快速失败并进入重试，
 *   不再产出"半截文件 + 隐晦报错"。
 */
@Singleton
class HttpDownloadManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settingsManager: com.archive.core.store.SettingsManager
) {
    companion object {
        private const val TAG = "HttpDownloadManager"

        /** 旧硬编码重试次数，现为 SettingsManager 默认值（3），保留作文档。 */
        private const val MAX_RETRY = 3
        private const val TEMP_DIR_NAME = "download_tmp"

        /**
         * 网络读缓冲区（64KB）。分块读取的目的：
         * 1. 每块之间插入协程活跃性检查，取消可即时打断；
         * 2. 进度按实际读取字节数推进，弱网下也能看到平滑进度。
         */
        private const val READ_BUFFER_SIZE = 64 * 1024

        /**
         * 同一文件两次请求的最小间隔（毫秒）。
         * 文件服务器运维方要求：不要每秒对同一文件发起超过 1 次请求。
         * 重试时至少等待 1 秒再发起下一次请求。
         */
        private const val MIN_RETRY_INTERVAL_MS = 1000L

        /**
         * 临时文件 → 目标输出流的拷贝缓冲区大小（64KB）。
         * 分块拷贝的目的是在每块之间插入协程活跃性检查：
         * 整段 copyTo() 是不可中断的阻塞 IO，下载完成后若用户取消
         * （或调用方协程被取消），旧实现无法打断写出阶段。
         */
        private const val COPY_BUFFER_SIZE = 64 * 1024
    }

    /** 正在执行的请求（临时文件 key -> Call），用于外部取消。key 默认是 url，DownloadCenter 传 record.id。 */
    private val runningCalls = ConcurrentHashMap<String, okhttp3.Call>()

    /**
     * 已暂停（临时文件保留待续传）的临时文件 key 集合。
     * 语义：标志在 pause() 时写入、在下一次 downloadToFile() 开始时消费——
     * 消费后以临时文件长度作为 HTTP Range 续传起点。
     * cancel() 会移除标志并删除临时文件（取消 = 放弃续传）。
     */
    private val pausedKeys: MutableSet<String> =
        java.util.Collections.newSetFromMap(ConcurrentHashMap())

    /**
     * 内部协程作用域，专用于进度 Channel 消费。
     * @Singleton + SupervisorJob 保证整个 App 生命周期内存活，不会因 Activity/Fragment 销毁被取消。
     */
    private val progressScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 旧 okdownload 引擎遗留临时目录的一次性清理标记。 */
    @Volatile private var legacyCleaned = false    /**
     * 临时文件目录。
     *
     * 优先外部私有目录（空间随设备存储，通常数 GB），回退内部 cache。
     * 此前固定使用 context.cacheDir（内部缓存，配额通常仅数十 MB 且与 Coil 图片
     * 缓存争用），下载大附件时极易 ENOSPC。
     */
    private fun tempDir(): File {
        if (!legacyCleaned) {
            legacyCleaned = true
            // 一次性清理旧 okdownload 引擎遗留的临时目录（均为本应用私有缓存，可安全删除）
            runCatching {
                context.getExternalFilesDir(null)?.let { File(it, "okdownload").deleteRecursively() }
                File(context.cacheDir, "okdownload").deleteRecursively()
            }
        }
        val dir = context.getExternalFilesDir(TEMP_DIR_NAME)
            ?: File(context.cacheDir, TEMP_DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) {
            Log.w(TAG, "Failed to create temp dir: ${dir.absolutePath}")
        }
        return dir
    }

    /** 稳定且无碰撞的临时文件名（SHA-256 截断，此前用 url.hashCode() 会撞名）。 */
    private fun tempFileName(tempKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(tempKey.toByteArray())
        return "dl_" + digest.joinToString("") { "%02x".format(it) }.take(32) + ".tmp"
    }

    /**
     * 下载并写入 [outputStream]，返回写入字节数。
     * 输出流由调用方负责关闭；本方法保证临时文件被清理。
     *
     * 进度回调解耦：
     * - 下载协程只做 channel.trySend，不阻塞下载读循环
     * - 独立协程消费 Channel，串行回调 onProgress
     * - download() 在返回前 await 最后一个进度处理完毕
     *   → 调用方继续执行时，所有进度 UPDATE 已落盘，不会再覆盖后续的 COMPLETED
     *
     * @param tempKey 临时文件/在飞请求/暂停标志的隔离 key。默认沿用 url 兼容旧调用；
     *   DownloadCenter 传 record.id，避免同 URL 的不同下载记录共用同一个临时文件。
     */
    suspend fun download(
        url: String,
        outputStream: java.io.OutputStream,
        resumeOffset: Long = 0L,
        expectedTotal: Long = 0L,
        tempKey: String = url,
        onProgress: (currentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Long {
        // Channel.CONFLATED：只保留最新进度，读循环密集回调时不会堆队列阻塞
        val progressChannel = Channel<Pair<Long, Long>>(capacity = Channel.CONFLATED)

        // 启动独立协程消费进度 Channel，串行回调 onProgress
        val progressJob = progressScope.launch {
            for ((current, total) in progressChannel) {
                onProgress(current, total)
            }
        }

        var tempFileRef: File? = null
        var copyOutFinished = false
        try {
            val file = downloadToFile(
                url,
                persistedResumeOffset = resumeOffset,
                persistedExpectedTotal = expectedTotal,
                tempKey = tempKey
            ) { current, total ->
                progressChannel.trySend(current to total)
            }
            tempFileRef = file

            // 下载完成 → 关闭 Channel → progressJob 消费完积压的最后一个进度后退出
            progressChannel.close()
            progressJob.join()  // 关键：等所有进度写 Room 完成再继续

            // 分块拷贝：每块之间检查协程活跃性。整段 copyTo() 是不可中断的阻塞 IO，
            // 写出阶段（大文件可达分钟级）无法被取消，记录会永远停在"下载中 99%"。
            file.inputStream().use { input ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    outputStream.write(buffer, 0, read)
                }
            }
            outputStream.flush()
            copyOutFinished = true
            return file.length()
        } finally {
            // 异常路径也要收尾
            if (!progressChannel.isClosedForSend) progressChannel.close()
            if (!progressJob.isCompleted) { progressJob.cancel(); progressJob.join() }
            // 仅在**正常完成**（拷贝写出已结束）后删除临时文件。下载阶段被暂停/取消
            // 时必须保留临时文件与 tempOffset 检查点，下次才能断点续传；原实现 finally
            // 无条件删除，取消发生在拷贝写出阶段时（tempFileRef 已非空）几十 MB 的
            // 半成品被删掉，恢复只能从 0 重下。
            if (copyOutFinished) {
                tempFileRef?.let { if (!it.delete()) Log.w(TAG, "Failed to delete temp file: ${it.absolutePath}") }
            }
        }
    }

    /**
     * 下载到临时文件，带重试。
     *
     * 设计要点：**下载阶段不碰目标输出流**。若直接写目标流，某次尝试在写出中途失败后，
     * 已写入的字节仍留在流里，重试会从头再写一遍并追加，最终产出体积翻倍、内容损坏的
     * 文件。先落到临时文件、成功后一次性写出，重试只影响临时文件。
     *
     * @param tempKey 临时文件/在飞请求/暂停标志的隔离 key；DownloadCenter 传 record.id。
     * @return 下载完成的临时文件；调用方负责在使用后删除。
     */
    suspend fun downloadToFile(
        url: String,
        persistedResumeOffset: Long = 0L,
        persistedExpectedTotal: Long = 0L,
        tempKey: String = url,
        onProgress: (currentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): File {
        // 续传起点（FEAT-RESUME-RESTART）：
        // - 本次会话内暂停 → pausedKeys 标志还在，用磁盘临时文件实际长度（最新鲜）；
        // - 跨应用重启恢复 → 内存标志已丢，退回调用方传入的 Room 持久化断点
        //   （doDownloadToFile 会先校验临时文件长度与服务端总长，不一致自动从头下载）。
        var resumeOffset = if (pausedKeys.remove(tempKey)) currentTempSize(tempKey) else persistedResumeOffset
        var expectedTotal = persistedExpectedTotal

        // 临时文件在“下载完成、尚未复制到目标输出流”阶段被暂停/取消或进程被杀时，
        // 文件其实已经完整：长度等于记录里的总长就直接复用，不再对 EOF 位置发 Range
        // （那会得到 416，也会在无 Range 的临时直链上多打一次无意义请求）。
        val reusable = File(tempDir(), tempFileName(tempKey))
        if (expectedTotal > 0L && reusable.exists() && reusable.length() == expectedTotal) {
            Log.i(TAG, "Reuse complete temp file key=$tempKey bytes=$expectedTotal")
            onProgress(expectedTotal, expectedTotal)
            return reusable
        }
        if (resumeOffset <= 0L) deleteTempFile(tempKey)

        // 自动重试次数可在设置页调整（1–3；1 = 不自动重试）
        val maxRetry = settingsManager.getDownloadMaxRetry()
        var retryAttempts = 0
        var didRangeFallback = false

        while (true) {
            // 每次尝试前取消可能残留的旧请求
            runningCalls.remove(tempKey)?.cancel()

            try {
                return doDownloadToFile(url, resumeOffset, expectedTotal, tempKey, onProgress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpDownloadException) {
                // 416：Range 起点无效（典型：服务器不支持 Range，或临时文件已到 EOF）。
                // 删除不可用临时文件、清零检查点，至少等待最小请求间隔后立即从头下载；
                // 这次 Range 回退不消耗 maxRetry（maxRetry=1 也必须能重新从头下）。
                if (e.code == 416 && resumeOffset > 0L && !didRangeFallback) {
                    Log.w(TAG, "Range not satisfiable key=$tempKey, restarting from zero", e)
                    didRangeFallback = true
                    deleteTempFile(tempKey)
                    resumeOffset = 0L
                    expectedTotal = 0L
                    retryAttempts = 0
                    delay(MIN_RETRY_INTERVAL_MS)
                    continue
                }
                if (!isRetryable(e)) throw e
                retryAttempts++
                if (retryAttempts >= maxRetry) throw e
                Log.w(TAG, "Retry attempt ${retryAttempts + 1} for $url (last error: ${e.message})")
                // 同一文件两次请求至少间隔 1 秒（文件服务器运维方要求），
                // 并随重试次数线性退避，避免瞬时密集重试。
                delay(MIN_RETRY_INTERVAL_MS * (retryAttempts + 1))
                // 失败重试一律从头开始：失败路径已删除临时文件，
                // 且无 ETag 校验的续传对"服务端文件已变更"场景不安全
                resumeOffset = 0L
                expectedTotal = 0L
            } catch (e: Exception) {
                if (!isRetryable(e)) throw e
                retryAttempts++
                if (retryAttempts >= maxRetry) throw e
                Log.w(TAG, "Retry attempt ${retryAttempts + 1} for $url (last error: ${e.message})")
                delay(MIN_RETRY_INTERVAL_MS * (retryAttempts + 1))
                resumeOffset = 0L
                expectedTotal = 0L
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("download retry loop exited unexpectedly")
    }

    /** 临时文件当前大小（不存在为 0），作为续传起点。 */
    private fun currentTempSize(tempKey: String): Long =
        File(tempDir(), tempFileName(tempKey)).takeIf { it.exists() }?.length() ?: 0L

    /** 网络层 IO 错误与服务端 5xx 可重试；4xx（鉴权/不存在/CF 拦截）重试无意义，直接失败。 */
    private fun isRetryable(e: Exception): Boolean {
        if (e is HttpDownloadException) return e.code >= 500
        return e is IOException
    }

    /**
     * 单次下载执行（不含重试逻辑）。
     *
     * @param resumeOffset 续传起点（字节）。>0 且临时文件长度一致时携带
     *   `Range: bytes=N-` 请求头做断点续传；否则从头下载。
     * @param expectedTotal 持久化断点对应的完整文件总长（0 = 未知）。
     *   跨会话续传的服务端校验：206 响应推算出的总长与记录不一致，
     *   说明服务端文件已变更，抛可重试 IO 异常放弃续传（临时文件随之删除，
     *   downloadToFile 的重试循环会把 resumeOffset 归零从头下载）。
     * @param tempKey 临时文件/在飞请求/暂停标志的隔离 key。
     */
    private suspend fun doDownloadToFile(
        url: String,
        resumeOffset: Long,
        expectedTotal: Long,
        tempKey: String,
        onProgress: (currentBytes: Long, totalBytes: Long) -> Unit
    ): File = withContext(Dispatchers.IO) {
        val tempFile = File(tempDir(), tempFileName(tempKey))

        // 续传前提：临时文件存在且长度与偏移一致。
        // 不一致（被系统清理/损坏/服务端文件已变更）时放弃续传，从头下载。
        val canResume = resumeOffset > 0L && tempFile.exists() && tempFile.length() == resumeOffset
        val offset = if (canResume) resumeOffset else 0L
        if (resumeOffset > 0L && !canResume && tempFile.exists() && !tempFile.delete()) {
            Log.w(TAG, "Failed to delete unusable temp file: ${tempFile.absolutePath}")
        }

        val request = Request.Builder().url(url).get()
            .apply { if (offset > 0L) header("Range", "bytes=$offset-") }
            .build()
        val call = ApiClient.downloadOkHttpClient.newCall(request)
        runningCalls[tempKey] = call

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    // 416 由 downloadToFile 外层识别并转为“清零后立即从头下载”。
                    throw HttpDownloadException(response.code, url)
                }
                val body = response.body ?: throw IOException("Empty response body: $url")

                // 206 Partial Content → 追加续传；200（服务器忽略 Range 返回全量）→ 从头写。
                // 服务器不支持 Range 时静默降级为全量下载，不报错。
                val resumed = offset > 0L && response.code == 206
                val startOffset = if (resumed) offset else 0L
                if (!resumed && tempFile.exists() && !tempFile.delete()) {
                    Log.w(TAG, "Failed to delete temp file before fresh write: ${tempFile.absolutePath}")
                }

                // 续传时 Content-Length 是"剩余字节数"，总大小 = 起点偏移 + 剩余长度；
                // chunked 响应（Content-Length 缺失）时 total = -1，进度走不确定模式。
                val declared = body.contentLength()
                val total = if (declared > 0) declared + startOffset else -1L

                // 跨会话续传的服务端校验（FEAT-RESUME-RESTART）：
                // 总长对不上 = 服务端文件已变更，续传只会拼出损坏文件，放弃续传从头下载。
                if (resumed && expectedTotal > 0L && total > 0L && total != expectedTotal) {
                    throw IOException(
                        "Server file changed during resume: expected total $expectedTotal, got $total"
                    )
                }

                var read = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile, resumed).use { out ->
                        val buffer = ByteArray(READ_BUFFER_SIZE)
                        while (true) {
                            // 每块之间检查协程活跃性：取消/暂停可即时打断
                            currentCoroutineContext().ensureActive()
                            val n = input.read(buffer)
                            if (n == -1) break
                            out.write(buffer, 0, n)
                            read += n
                            onProgress(startOffset + read, total)
                        }
                        out.flush()
                    }
                }

                // 截断检测（续传时按"剩余长度"比对）。
                // 旧 okdownload 实现对这种情况只能在最后抛出
                // "block-info isn't update correct" 这类隐晦错误。
                if (declared > 0 && read != declared) {
                    throw IOException("Connection closed prematurely: ${startOffset + read} != $total")
                }
            }
            tempFile
        } catch (e: IOException) {
            // 暂停请求（pause() 已把 key 写入 pausedKeys）：保留临时文件供续传；
            // 其余失败路径删除残片，避免与重试写入混叠。
            if (!pausedKeys.contains(tempKey)) {
                runCatching { tempFile.delete() }
            }
            // 外部 cancel(key)/pause(key) 或协程取消导致的中断 → 统一走 CancellationException，
            // 让 DownloadCenter 标 CANCELLED/PAUSED 而不是 FAILED。
            if (call.isCanceled() || !currentCoroutineContext().isActive) {
                throw CancellationException("Download cancelled")
            }
            throw e
        } catch (e: Exception) {
            if (!pausedKeys.contains(tempKey)) {
                runCatching { tempFile.delete() }
            }
            throw e
        } finally {
            runningCalls.remove(tempKey, call)
        }
    }

    private fun deleteTempFile(tempKey: String) {
        val tempFile = File(tempDir(), tempFileName(tempKey))
        if (tempFile.exists() && !tempFile.delete()) {
            Log.w(TAG, "Failed to delete temp file: ${tempFile.absolutePath}")
        }
    }

    /**
     * 取消指定临时文件 key 的下载（DownloadCenter 传入 record.id；默认兼容 url）。
     * Call.cancel() 会让阻塞中的 socket 读立即抛 IOException，
     * doDownloadToFile 捕获后映射为 CancellationException。
     * 取消 = 放弃续传：清除暂停标志并删除临时文件。
     */
    fun cancel(key: String) {
        pausedKeys.remove(key)
        runningCalls.remove(key)?.cancel()
        deleteTempFile(key)
    }

    /**
     * 暂停指定临时文件 key 的下载（区别于取消：保留临时文件待续传）。
     * 先写入暂停标志再 cancel 在飞请求——doDownloadToFile 的异常路径
     * 检测到 pausedKeys 含 key 时会跳过临时文件删除；下次 downloadToFile
     * 消费该标志后以临时文件长度作为 Range 续传起点。
     */
    fun pause(key: String) {
        pausedKeys.add(key)
        runningCalls.remove(key)?.cancel()
    }

    /** 服务端返回非 2xx 时抛出；用于区分"可重试的 5xx"与"重试无意义的 4xx"。 */
    private class HttpDownloadException(val code: Int, url: String) :
        IOException("HTTP $code for $url")
}
