package com.va.voiceassistant.liveinfo

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal suspend fun OkHttpClient.awaitGetText(
    url: HttpUrl,
    acceptHeader: String,
    maxBytes: Long = DEFAULT_MAX_RESPONSE_BYTES,
): String {
    val request = Request.Builder()
        .url(url)
        .header("Accept", acceptHeader)
        .header("User-Agent", USER_AGENT)
        .get()
        .build()
    val call = newCall(request)
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { res ->
                    if (!res.isSuccessful) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(IOException("HTTP ${res.code}"))
                        }
                        return
                    }
                    val body = res.body
                    if (body == null) {
                        if (continuation.isActive) continuation.resume("")
                        return
                    }
                    try {
                        val limited = okio.Buffer()
                        val source = body.source()
                        var total = 0L
                        while (total < maxBytes) {
                            val read = source.read(limited, minOf(8_192L, maxBytes - total))
                            if (read <= 0L) break
                            total += read
                        }
                        if (continuation.isActive) continuation.resume(limited.readUtf8())
                    } catch (error: Throwable) {
                        if (continuation.isActive) continuation.resumeWithException(error)
                    }
                }
            }
        })
    }
}

private const val DEFAULT_MAX_RESPONSE_BYTES = 512L * 1024L
private const val USER_AGENT = "VoiceAssistantAndroid/1.1"
