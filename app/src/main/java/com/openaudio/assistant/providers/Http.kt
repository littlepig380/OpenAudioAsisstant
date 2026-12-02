package com.openaudio.assistant.providers

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Call
import okhttp3.Callback
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * HTTP 工具：OkHttp 单例 + 便捷构造。
 */
object Http {

    val JSON_TYPE = "application/json; charset=utf-8".toMediaType()

    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)   // LLM 长回答 / TTS 合成可能较慢
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun execute(request: Request): Response = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }
            override fun onResponse(call: Call, response: Response) {
                continuation.resume(response) { _, value, _ -> value.close() }
            }
        })
    }

    /** POST JSON，返回成功响应体字符串；失败抛 [HttpException]（含状态码与响应片段） */
    suspend fun postJson(
        url: String,
        headers: Map<String, String>,
        json: JSONObject
    ): String {
        val body = json.toString().toRequestBody(JSON_TYPE)
        val builder = Request.Builder().url(url).post(body)
        headers.forEach { (k, v) -> builder.addHeader(k, v) }
        execute(builder.build()).use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw HttpException(resp.code, text.take(600))
            return text
        }
    }

    suspend fun postBody(
        url: String,
        headers: Map<String, String>,
        contentType: okhttp3.MediaType?,
        bytes: ByteArray
    ): ByteArray {
        val body: RequestBody = bytes.toRequestBody(contentType)
        val builder = Request.Builder().url(url).post(body)
        headers.forEach { (k, v) -> builder.addHeader(k, v) }
        execute(builder.build()).use { resp ->
            val bytesOut = resp.body?.bytes() ?: ByteArray(0)
            if (!resp.isSuccessful) {
                val msg = String(bytesOut, Charsets.UTF_8).take(600)
                throw HttpException(resp.code, msg)
            }
            return bytesOut
        }
    }

    suspend fun get(
        url: String,
        headers: Map<String, String>
    ): String {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.addHeader(k, v) }
        execute(builder.build()).use { resp ->
            val text = resp.body?.string() ?: ""
            if (!resp.isSuccessful) throw HttpException(resp.code, text.take(600))
            return text
        }
    }
}

class HttpException(val code: Int, val body: String) :
    Exception("HTTP $code: $body")
