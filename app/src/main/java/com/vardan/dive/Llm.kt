package com.vardan.dive

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// ---------- provider-neutral conversation ----------

data class ToolCall(val id: String, val name: String, val args: JSONObject)

sealed class Part {
    class Text(var text: String) : Part()
    class Call(val call: ToolCall) : Part()
    class Result(val id: String, val name: String, var text: String, var imageB64: String? = null) : Part()
}

class Turn(val role: String, val parts: MutableList<Part>, val geminiRaw: JSONObject? = null)

class Reply(val text: String, val calls: List<ToolCall>, val geminiRaw: JSONObject?)

class ToolSpec(val name: String, val desc: String, val params: JSONObject)

interface Llm {
    suspend fun send(system: String, tools: List<ToolSpec>, history: List<Turn>): Reply
}

// ---------- HTTP ----------

object Http {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val JSON = "application/json".toMediaType()

    /** Cancellable POST: pressing Stop aborts the in-flight request. */
    suspend fun post(url: String, headers: Map<String, String>, body: JSONObject): JSONObject =
        suspendCancellableCoroutine { cont ->
            val rb = Request.Builder().url(url).post(body.toString().toRequestBody(JSON))
            try { headers.forEach { (k, v) -> rb.header(k, v) } } catch (_: IllegalArgumentException) {
                // OkHttp's own message would contain the key.
                throw IOException("The API key has an invalid character. Paste it again in the Dive app.")
            }
            val call = client.newCall(rb.build())
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    response.use {
                        val txt = try { it.body?.string().orEmpty() } catch (e: IOException) {
                            if (cont.isActive) cont.resumeWithException(e)
                            return
                        }
                        if (!it.isSuccessful) {
                            val msg = try {
                                JSONObject(txt).optJSONObject("error")?.optString("message") ?: txt
                            } catch (_: Exception) { txt }
                            if (cont.isActive) cont.resumeWithException(HttpError(it.code, msg.take(300)))
                            return
                        }
                        try { if (cont.isActive) cont.resume(JSONObject(txt)) } catch (e: Exception) {
                            if (cont.isActive) cont.resumeWithException(e)
                        }
                    }
                }
            })
        }

    /** Opens the TLS connection early so the first real call is faster. */
    fun warm(url: String) {
        try { client.newCall(Request.Builder().url(url).head().build()).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {}
            override fun onResponse(call: Call, response: Response) { response.close() }
        }) } catch (_: Exception) {}
    }
}

class HttpError(val code: Int, msg: String) : IOException("HTTP $code: $msg")

// ---------- Claude ----------

class ClaudeLlm(private val key: String, private val model: String) : Llm {
    override suspend fun send(system: String, tools: List<ToolSpec>, history: List<Turn>): Reply {
        val eph = JSONObject().put("type", "ephemeral")
        val toolArr = JSONArray()
        tools.forEachIndexed { i, t ->
            val o = JSONObject().put("name", t.name).put("description", t.desc).put("input_schema", t.params)
            if (i == tools.lastIndex) o.put("cache_control", eph) // cache tools + system
            toolArr.put(o)
        }
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 1024)
            .put("system", JSONArray().put(JSONObject().put("type", "text").put("text", system).put("cache_control", eph)))
            .put("tools", toolArr)
            .put("messages", messages(history))

        val res = Http.post(
            "https://api.anthropic.com/v1/messages",
            mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"),
            body
        )
        val content = res.optJSONArray("content") ?: JSONArray()
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        for (i in 0 until content.length()) {
            val b = content.getJSONObject(i)
            when (b.optString("type")) {
                "text" -> text.append(b.optString("text"))
                "tool_use" -> calls += ToolCall(b.getString("id"), b.getString("name"), b.optJSONObject("input") ?: JSONObject())
            }
        }
        return Reply(text.toString().trim(), calls, null)
    }

    private fun messages(history: List<Turn>): JSONArray {
        val arr = JSONArray()
        for (t in history) {
            val content = JSONArray()
            for (p in t.parts) when (p) {
                is Part.Text -> if (p.text.isNotBlank()) content.put(JSONObject().put("type", "text").put("text", p.text))
                is Part.Call -> content.put(
                    JSONObject().put("type", "tool_use").put("id", p.call.id).put("name", p.call.name).put("input", p.call.args)
                )
                is Part.Result -> {
                    val inner = JSONArray().put(JSONObject().put("type", "text").put("text", p.text.ifBlank { "ok" }))
                    p.imageB64?.let {
                        inner.put(
                            JSONObject().put("type", "image").put(
                                "source",
                                JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", it)
                            )
                        )
                    }
                    content.put(JSONObject().put("type", "tool_result").put("tool_use_id", p.id).put("content", inner))
                }
            }
            if (content.length() == 0) continue
            arr.put(JSONObject().put("role", if (t.role == "assistant") "assistant" else "user").put("content", content))
        }
        return arr
    }
}

// ---------- Gemini ----------

class GeminiLlm(private val key: String, private val model: String) : Llm {
    private var useThinkingCfg = true
    private var n = 0

    override suspend fun send(system: String, tools: List<ToolSpec>, history: List<Turn>): Reply {
        val decls = JSONArray()
        tools.forEach { decls.put(JSONObject().put("name", it.name).put("description", it.desc).put("parameters", it.params)) }
        val body = JSONObject()
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            .put("tools", JSONArray().put(JSONObject().put("functionDeclarations", decls)))
            .put("contents", contents(history))
        if (useThinkingCfg) {
            // Low thinking = faster turns. Dropped automatically if the model rejects it.
            body.put("generationConfig", JSONObject().put("thinkingConfig", JSONObject().put("thinkingLevel", "low")))
        }
        val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent"
        val headers = mapOf("x-goog-api-key" to key)
        val res = try {
            Http.post(url, headers, body)
        } catch (e: HttpError) {
            if (e.code == 400 && useThinkingCfg) {
                useThinkingCfg = false
                body.remove("generationConfig")
                Http.post(url, headers, body)
            } else throw e
        }

        val cand = res.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw IOException("Gemini returned no answer: " + res.toString().take(200))
        val content = cand.optJSONObject("content") ?: JSONObject().put("role", "model").put("parts", JSONArray())
        if (!content.has("role")) content.put("role", "model")
        val parts = content.optJSONArray("parts") ?: JSONArray()
        val text = StringBuilder()
        val calls = mutableListOf<ToolCall>()
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            if (p.optBoolean("thought")) continue
            if (p.has("text")) text.append(p.optString("text"))
            p.optJSONObject("functionCall")?.let { fc ->
                val id = fc.optString("id").ifBlank { "gen-${++n}" }
                calls += ToolCall(id, fc.getString("name"), fc.optJSONObject("args") ?: JSONObject())
            }
        }
        // Keep the raw model turn: Gemini needs its thought signatures echoed back.
        return Reply(text.toString().trim(), calls, content)
    }

    private fun contents(history: List<Turn>): JSONArray {
        val arr = JSONArray()
        for (t in history) {
            if (t.role == "assistant") {
                if (t.geminiRaw != null) { arr.put(t.geminiRaw); continue }
                val ps = JSONArray()
                t.parts.forEach { p ->
                    when (p) {
                        is Part.Text -> if (p.text.isNotBlank()) ps.put(JSONObject().put("text", p.text))
                        is Part.Call -> ps.put(JSONObject().put("functionCall", JSONObject().put("name", p.call.name).put("args", p.call.args)))
                        else -> {}
                    }
                }
                if (ps.length() > 0) arr.put(JSONObject().put("role", "model").put("parts", ps))
                continue
            }
            val ps = JSONArray()
            val images = mutableListOf<String>()
            for (p in t.parts) when (p) {
                is Part.Text -> if (p.text.isNotBlank()) ps.put(JSONObject().put("text", p.text))
                is Part.Result -> {
                    val fr = JSONObject().put("name", p.name).put("response", JSONObject().put("output", p.text))
                    if (!p.id.startsWith("gen-")) fr.put("id", p.id)
                    ps.put(JSONObject().put("functionResponse", fr))
                    p.imageB64?.let { images += it }
                }
                is Part.Call -> {}
            }
            images.forEach { ps.put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg").put("data", it))) }
            if (ps.length() > 0) arr.put(JSONObject().put("role", "user").put("parts", ps))
        }
        return arr
    }
}
