package app.bilibilisave.core.net

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Builds the single [OkHttpClient] used by both the JSON API and media3's data source.
 *
 * Headers (UA / Referer / Origin) are injected here once; the CDN rejects requests without
 * `Referer: https://www.bilibili.com/`.
 */
object BiliHttp {

    fun createClient(cookieJar: BiliCookieJar): OkHttpClient =
        OkHttpClient.Builder()
            .cookieJar(cookieJar)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .addInterceptor { chain ->
                val original = chain.request()
                val host = original.url.host
                val ua = if (host.startsWith("app.")) BiliConstants.UA_APP else BiliConstants.UA_WEB
                val request = original.newBuilder()
                    .header("User-Agent", ua)
                    .header("Referer", BiliConstants.REFERER)
                    .header("Origin", BiliConstants.ORIGIN)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .build()
                chain.proceed(request)
            }
            .build()
}

/** Suspending wrapper around OkHttp's enqueue, cancellable from coroutines. */
suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            // Direct evidence that the network is unusable right now. The system's connectivity
            // callbacks are not reliable for this on every OEM (MIUI never reported flight mode).
            NetworkMonitor.reportFailure()
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            NetworkMonitor.reportSuccess()
            if (cont.isActive) cont.resume(response) else response.close()
        }
    })
    cont.invokeOnCancellation { runCatching { cancel() } }
}

suspend fun OkHttpClient.execute(request: Request): Response = newCall(request).await()
