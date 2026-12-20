package com.example.shipwidget

import android.os.SystemClock
import android.util.Log
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * 「全部」模式的船舶数据请求。
 *
 * 针对蜂窝网络下偶发的 ERR_CONNECTION_ABORTED（连接被运营商 / 中间设备掐断）做了加固：
 *  1. 每次请求都新建连接（连接池容量 0）：刷新是低频操作，不复用连接，
 *     避免复用到已被运营商 NAT 丢弃的旧连接；
 *  2. 强制 HTTP/1.1：避免所有请求共用一条"半死"的 HTTP/2 连接；
 *  3. IPv4 优先：IPv6 那条路不通时，不必先等它失败；
 *  4. callTimeout 8 秒硬上限 + 协程取消时立刻 call.cancel()；
 *  5. "被掐断 / 连不上"这类快速失败最多重试 2 次（每次都是新连接），总时长仍受调用方 9 秒限制；
 *  6. 失败原因分类，存入 [lastFailure]，widget 据此显示"被中断 / 超时 / DNS …"和提示。
 */
object ShipRepository {

    /** 现场作业接口的 uuId（原在 ShipWidget 中，插件退役后移到这里）。 */
    const val API_UUID = "911ccce93cd2462f8c7e2e721ec8fa2e"

    private const val TAG = "ShipRepo"
    private const val URL =
        "https://khpt1.haitongauto.com/tos/api/mafiLoadUnloadManage/shipLoadingUnloadingStatistics"

    private const val MAX_ATTEMPTS = 3

    /** 失败耗时小于该值才认为是"快速失败"，值得重试。 */
    private const val FAST_FAIL_MS = 3_000L

    /** 失败原因：label 显示在顶栏（≤4 个字），hint 用于 Toast。 */
    enum class FailureKind(val label: String, val hint: String, val retryable: Boolean) {
        ABORTED("被中断", "连接被中断，请切换网络或稍后重试", true),
        TIMEOUT("超时", "请求超时，网络较差，请稍后重试", false),
        DNS("DNS", "无法解析服务器地址，请检查网络", false),
        CONNECT("连不上", "无法连接服务器，请检查网络", true),
        SSL("证书", "安全连接失败，请检查网络或手机时间", false),
        SERVER("服务器", "服务器返回异常，请稍后重试", false),
        DATA("数据错", "返回数据异常，请稍后重试", false),
        OTHER("失败", "刷新失败，请稍后重试", true)
    }

    class Failure(val kind: FailureKind, val detail: String)

    /** 最近一次 [fetchData] 的失败原因；成功或开始新请求时清空。 */
    @Volatile
    var lastFailure: Failure? = null
        private set

    private class HttpStatusException(code: Int) : IOException("Unexpected code $code")
    private class EmptyDataException : IOException("Parse result is null")

    /** IPv4 地址排在前面（sortedBy 是稳定排序，false < true）。 */
    private val ipv4First = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            Dns.SYSTEM.lookup(hostname).sortedBy { it is Inet6Address }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)                    // 整个请求的硬上限（含 DNS、握手、读完 body）
        .protocols(listOf(Protocol.HTTP_1_1))                // 不走 HTTP/2，避免共用一条半死连接
        .connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)) // 不复用连接：每次请求都新建
        .dns(ipv4First)
        .retryOnConnectionFailure(true)
        .build()

    private val gson = Gson()

    /**
     * 拉取船舶装卸数据。失败返回 null（调用方保留旧数据），原因见 [lastFailure]。
     * 协程被取消时会立刻中断底层网络请求并抛出 CancellationException。
     */
    suspend fun fetchData(uuId: String): ShipApiResponse? {
        lastFailure = null
        for (attempt in 1..MAX_ATTEMPTS) {
            val start = SystemClock.elapsedRealtime()
            try {
                val json = newCall(uuId).awaitString()
                val result = withContext(Dispatchers.IO) {
                    gson.fromJson(json, ShipApiResponse::class.java)
                } ?: throw EmptyDataException()
                lastFailure = null
                Log.d(TAG, "第${attempt}次成功，耗时 ${SystemClock.elapsedRealtime() - start}ms")
                return result
            } catch (e: CancellationException) {
                // 多半是调用方的总超时触发；用户点「停止」时不会显示失败原因，所以这里记成超时无妨
                lastFailure = Failure(FailureKind.TIMEOUT, "cancelled")
                Log.d(TAG, "第${attempt}次被取消，已运行 ${SystemClock.elapsedRealtime() - start}ms")
                throw e
            } catch (e: Exception) {
                val cost = SystemClock.elapsedRealtime() - start
                val kind = classify(e)
                lastFailure = Failure(kind, "${e.javaClass.simpleName}: ${e.message}")
                Log.w(TAG, "第${attempt}次失败 [${kind.name}]，耗时 ${cost}ms：${e.javaClass.simpleName}: ${e.message}")

                // 丢弃旧连接，避免下次复用到已经"假死"的连接
                client.connectionPool.evictAll()

                if (kind.retryable && attempt < MAX_ATTEMPTS && cost < FAST_FAIL_MS) {
                    delay(500L * attempt)       // 快速失败：退避后用新连接重试（delay 可被取消）
                } else {
                    return null                 // 慢失败（超时等）/ 重试也没用的错误：尽快反馈失败
                }
            }
        }
        return null
    }

    private fun looksAborted(e: Throwable): Boolean {
        if (e.cause is SocketException || e.cause is EOFException) return true
        val m = e.message.orEmpty()
        return m.contains("abort", true) || m.contains("reset", true) ||
            m.contains("broken pipe", true) || m.contains("unexpected end of stream", true)
    }

    private fun classify(e: Throwable): FailureKind = when (e) {
        is HttpStatusException -> FailureKind.SERVER
        is EmptyDataException -> FailureKind.DATA
        is UnknownHostException -> FailureKind.DNS
        is SSLException -> if (looksAborted(e)) FailureKind.ABORTED else FailureKind.SSL
        is InterruptedIOException -> FailureKind.TIMEOUT            // 含 SocketTimeoutException / callTimeout
        is ConnectException, is NoRouteToHostException -> FailureKind.CONNECT
        is SocketException, is EOFException -> FailureKind.ABORTED
        else -> if (looksAborted(e)) FailureKind.ABORTED else FailureKind.OTHER
    }

    private fun newCall(uuId: String): Call {
        val body = """{"uuId":"$uuId"}""".toRequestBody("application/json".toMediaType())
        val request = Request.Builder()
            .url(URL)
            .post(body)
            .addHeader("accept", "*/*")
            .addHeader("content-type", "application/json")
            .addHeader("Cache-Control", "no-cache")
            .addHeader("Pragma", "no-cache")
            .build()
        return client.newCall(request)
    }

    /**
     * 可取消的异步请求：协程取消 -> call.cancel()。
     * body 在 OkHttp 的回调线程里读完，读取过程同样受 callTimeout 和 cancel 约束。
     */
    private suspend fun Call.awaitString(): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    response.use { resp ->
                        if (!resp.isSuccessful) throw HttpStatusException(resp.code)
                        val text = resp.body?.string() ?: throw IOException("Empty body")
                        if (cont.isActive) cont.resume(text)
                    }
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e)
                }
            }
        })
    }
}
