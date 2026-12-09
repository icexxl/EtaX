package io.github.mangi.eta.agent.model.provider

import io.github.mangi.eta.agent.runtime.AgentRunController
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader

/** 只处理 SSE 分帧；各协议自行解释事件并在终态返回 false，不等待服务端关闭连接。 */
internal fun readProviderSse(
    stream: InputStream,
    runController: AgentRunController,
    dispatchPartialFrameAtEof: Boolean = true,
    stallTimeoutMs: Long = AgentHttpClient.MODEL_READ_TIMEOUT_MS,
    onEvent: (event: String, data: String) -> Boolean,
) {
    var event = ""
    val dataLines = mutableListOf<String>()

    fun dispatch(): Boolean {
        val name = event
        val payload = dataLines.joinToString("\n")
        event = ""
        dataLines.clear()
        if (payload.isBlank()) return true
        runController.throwIfCancelled()
        return onEvent(name, payload)
    }

    val stallWatch = io.github.icexxl.etax.enhance.net.SseStallWatch(
        stallTimeoutMs = stallTimeoutMs,
        onStall = { runCatching { stream.close() } },
    )
    stallWatch.use {
        try {
            BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                while (true) {
                    runController.throwIfCancelled()
                    val line = reader.readLine()
                    if (line == null) {
                        if (stallWatch.didStall && !runController.isCancelled) {
                            throw AgentModelFailure(
                                "SSE_STALLED",
                                true,
                                "模型流式响应长时间无数据更新，已中断并准备重试。",
                            )
                        }
                        if (dispatchPartialFrameAtEof) dispatch()
                        break
                    }
                    when {
                        line.isEmpty() -> if (!dispatch()) break
                        line.startsWith("event:") -> event = line.removePrefix("event:").trim()
                        line.startsWith("data:") -> {
                            stallWatch.touch()
                            dataLines += line.removePrefix("data:").removePrefix(" ")
                        }
                    }
                }
            }
        } catch (ioe: IOException) {
            if (stallWatch.didStall && !runController.isCancelled) {
                throw AgentModelFailure(
                    "SSE_STALLED",
                    true,
                    "模型流式响应长时间无数据更新，已中断并准备重试。",
                    ioe,
                )
            }
            throw ioe
        }
    }
}
