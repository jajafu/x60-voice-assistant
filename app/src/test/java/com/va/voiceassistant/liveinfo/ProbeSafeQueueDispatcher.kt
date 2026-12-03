package com.va.voiceassistant.liveinfo

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.QueueDispatcher
import okhttp3.mockwebserver.RecordedRequest
import java.util.concurrent.TimeUnit

/**
 * 過濾本機背景探測對 `127.0.0.1` 新開埠送出的 `GET /`，避免搶走測試佇列中的 MockResponse。
 */
internal class ProbeSafeQueueDispatcher : QueueDispatcher() {
    override fun dispatch(request: RecordedRequest): MockResponse {
        if (request.path == "/" || request.path == "/favicon.ico") {
            return MockResponse().setResponseCode(404)
        }
        return super.dispatch(request)
    }
}

internal fun MockWebServer.takeRealRequest(): RecordedRequest {
    while (true) {
        val req = takeRequest(5, TimeUnit.SECONDS) ?: error("Timed out waiting for test request")
        if (req.path != "/" && req.path != "/favicon.ico") return req
    }
}
