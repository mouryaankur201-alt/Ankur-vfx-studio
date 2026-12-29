package com.antigem.vfxstudio.core

import com.antigem.vfxstudio.data.ExternalMcpServer
import com.antigem.vfxstudio.data.McpToolSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Live JSON-RPC 2.0 HTTP/SSE client for user-configured external MCP servers
 * (e.g., OmniRoute MCP, GitHub MCP, custom remote HTTP MCP endpoints with Bearer keys).
 */
class ExternalMcpClient {

    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    suspend fun listTools(server: ExternalMcpServer): List<McpToolSpec> = withContext(Dispatchers.IO) {
        val rpcBody = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", UUID.randomUUID().toString())
            .put("method", "tools/list")
            .put("params", JSONObject())

        val respJson = sendJsonRpc(server, rpcBody)
        val resultObj = respJson.optJSONObject("result") ?: return@withContext emptyList()
        val toolsArr = resultObj.optJSONArray("tools") ?: JSONArray()
        val serverKey = "ext_${server.id}"

        buildList {
            for (i in 0 until toolsArr.length()) {
                val t = toolsArr.getJSONObject(i)
                val name = t.optString("name")
                if (name.isBlank()) continue
                add(
                    McpToolSpec(
                        server = serverKey,
                        name = name,
                        qualifiedName = "$serverKey.$name",
                        description = "[${server.name}] ${t.optString("description")}",
                        parametersJson = t.optJSONObject("inputSchema")
                            ?: t.optJSONObject("parameters")
                            ?: JSONObject().put("type", "object").put("properties", JSONObject()),
                        isLocalBrowserTool = false
                    )
                )
            }
        }
    }

    suspend fun callTool(
        server: ExternalMcpServer,
        toolName: String,
        arguments: JSONObject
    ): JSONObject = withContext(Dispatchers.IO) {
        val rpcBody = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", UUID.randomUUID().toString())
            .put("method", "tools/call")
            .put(
                "params",
                JSONObject()
                    .put("name", toolName)
                    .put("arguments", arguments)
            )
        sendJsonRpc(server, rpcBody)
    }

    private fun sendJsonRpc(server: ExternalMcpServer, body: JSONObject): JSONObject {
        val reqBuilder = Request.Builder()
            .url(server.url.trim())
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody(jsonMedia))
        if (server.apiKey.isNotBlank()) {
            reqBuilder.header("Authorization", "Bearer ${server.apiKey.trim()}")
        }

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty().trim()
            if (!resp.isSuccessful) {
                throw IllegalStateException("External MCP '${server.name}' HTTP ${resp.code}: ${raw.take(400)}")
            }
            if (raw.startsWith("{")) {
                return JSONObject(raw)
            }
            // Handle Streamable-HTTP SSE response (`data: {...}`)
            val dataLine = raw.lineSequence()
                .map { it.trim() }
                .lastOrNull { it.startsWith("data:") && it.length > 5 }
                ?.removePrefix("data:")
                ?.trim()
                ?: throw IllegalStateException("Unexpected non-JSON MCP response from ${server.name}")
            return JSONObject(dataLine)
        }
    }
}
