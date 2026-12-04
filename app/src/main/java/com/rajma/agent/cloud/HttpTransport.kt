package com.rajma.agent.cloud

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp plumbing. Streaming requests get a zero read-timeout (SSE can idle for
 * minutes between tokens); writes are short so the connect timeout dominates.
 */
object HttpTransport {

    val json: Json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        isLenient = true
    }

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun newClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // streaming
        .retryOnConnectionFailure(true)
        .pingInterval(0, TimeUnit.SECONDS)
        .build()

    fun postJson(url: String, headers: Map<String, String>, body: String): Request =
        Request.Builder()
            .url(url)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .header("Accept", "text/event-stream, application/json")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody(jsonMediaType))
            .build()

    /**
     * Execute [request] and stream its SSE body as [StreamEvent]s. The flow emits errors as
     * events so callers never wrap the stream in try/catch; the OkHttp call is always closed.
     */
    fun stream(client: OkHttpClient, request: Request): Flow<StreamEvent> = flow {
        val call = client.newCall(request)
        try {
            val response = withContext(Dispatchers.IO) { call.execute() }
            response.use { resp ->
                if (!resp.isSuccessful) {
                    val body = resp.body?.string().orEmpty()
                    emit(StreamEvent.HttpError(resp.code, body))
                    return@use
                }
                val source = resp.body?.source() ?: run {
                    emit(StreamEvent.Failed("Empty response body"))
                    return@use
                }
                while (true) {
                    val line = try {
                        source.readUtf8Line()
                    } catch (io: IOException) {
                        if (call.isCanceled()) {
                            emit(StreamEvent.Failed("cancelled"))
                            return@use
                        }
                        emit(StreamEvent.Failed(io.message ?: "stream error"))
                        return@use
                    } ?: break
                    emit(StreamEvent.Line(line))
                    yield()
                }
                emit(StreamEvent.Done)
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            call.cancel()
            emit(StreamEvent.Failed("cancelled"))
            throw ce
        } catch (t: Throwable) {
            emit(StreamEvent.Failed(t.message ?: t.javaClass.simpleName))
        }
    }.flowOn(Dispatchers.IO)

    sealed interface StreamEvent {
        data class Line(val text: String) : StreamEvent
        data class HttpError(val code: Int, val body: String) : StreamEvent
        data class Failed(val message: String) : StreamEvent
        data object Done : StreamEvent
    }
}

/** Small JSON helpers shared by the provider adapters. */
object J {
    fun parseObject(text: String): JsonObject? =
        runCatching { HttpTransport.json.parseToJsonElement(text).jsonObject }.getOrNull()

    fun string(obj: JsonObject, key: String): String? =
        runCatching { (obj[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content }.getOrNull()

    fun int(obj: JsonObject, key: String): Int? =
        runCatching {
            (obj[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toDouble()?.toInt()
        }.getOrNull()

    fun double(obj: JsonObject, key: String): Double? =
        runCatching { (obj[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.toDouble() }.getOrNull()

    fun array(obj: JsonObject, key: String): kotlinx.serialization.json.JsonArray? =
        runCatching { obj[key] as? kotlinx.serialization.json.JsonArray }.getOrNull()

    fun objectAt(obj: JsonObject, key: String): JsonObject? =
        runCatching { (obj[key] as? JsonObject) }.getOrNull()

    fun obj(el: JsonElement?): JsonObject? = el as? JsonObject

    fun arr(el: JsonElement?): JsonArray? = el as? JsonArray

    fun firstObject(arr: JsonArray): JsonObject? = arr.firstOrNull() as? JsonObject
}