package selfchat

import android.content.Context
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/** A small web server: the page for this app, and /sync and /pair for the laptop. */
class Server(private val context: Context) {
    companion object {
        const val PORT = 4321
        const val HOME = "http://localhost:$PORT"
        private const val MB = 1024 * 1024
        private val TYPES = mapOf("png" to "image/png", "jpg" to "image/jpeg", "webp" to "image/webp", "gif" to "image/gif")

        /** Only our own screen has this, so other apps on the phone can't read the notes. */
        val secret: String = UUID.randomUUID().toString()
    }

    private class HttpError(val status: Int, message: String) : Exception(message)
    private class Request(
        val method: String, val path: String, val query: String,
        val headers: Map<String, String>, val body: ByteArray, val socket: Socket,
    ) {
        fun json() = try { JSONObject(String(body)) } catch (e: JSONException) { throw HttpError(400, "Invalid JSON") }
    }
    private class Response(val status: Int, val type: String, val body: ByteArray, val cache: Boolean = false)

    private val workers = Executors.newCachedThreadPool()
    private val listener = ServerSocket(PORT) // throws if another app has the port

    fun start() {
        thread(name = "server") {
            while (!listener.isClosed) {
                val socket = try { listener.accept() } catch (e: Exception) { continue }
                workers.execute { socket.use(::serve) }
            }
        }
    }

    fun stop() {
        listener.close()
        workers.shutdown()
    }

    private fun serve(socket: Socket) {
        try {
            socket.soTimeout = 30_000
            val response = try {
                handle(read(socket) ?: return)
            } catch (e: HttpError) {
                json(JSONObject().put("error", e.message), e.status)
            } catch (e: Exception) {
                android.util.Log.e("SelfChat", "Request failed", e)
                json(JSONObject().put("error", "Something went wrong"), 500)
            }
            val head = "HTTP/1.1 ${response.status} OK\r\nContent-Type: ${response.type}\r\n" +
                "Content-Length: ${response.body.size}\r\nConnection: close\r\nX-Content-Type-Options: nosniff\r\n" +
                "Cache-Control: ${if (response.cache) "private, max-age=31536000, immutable" else "no-store"}\r\n\r\n"
            socket.getOutputStream().apply { write(head.toByteArray()); write(response.body); flush() }
        } catch (e: java.io.IOException) {
            // The other side went away.
        }
    }

    private fun read(socket: Socket): Request? {
        val input = BufferedInputStream(socket.getInputStream())
        val first = line(input)?.split(" ") ?: return null
        if (first.size != 3) return null
        val headers = HashMap<String, String>()
        while (true) {
            val text = line(input) ?: return null
            if (text.isEmpty()) break
            if (headers.size > 100) throw HttpError(431, "Too many headers")
            headers[text.substringBefore(':').trim().lowercase()] = text.substringAfter(':').trim()
        }
        val path = first[1].substringBefore('?')
        val limit = when (path) { "/sync" -> 40 * MB; "/file" -> 5 * MB; "/api/images" -> 25 * MB; "/pair" -> 10_000; else -> 2 * MB }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        if (length > limit || length < 0) throw HttpError(413, "That is too large")
        val body = ByteArray(length)
        var done = 0
        while (done < length) {
            val count = input.read(body, done, length - done)
            if (count < 0) return null
            done += count
        }
        return Request(first[0], path, first[1].substringAfter('?', ""), headers, body, socket)
    }

    private fun line(input: InputStream): String? {
        val text = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return null
            if (c == '\n'.code) return text.toString().trimEnd('\r')
            if (text.length > 8000) throw HttpError(431, "Line too long")
            text.append(c.toChar())
        }
    }

    private fun json(value: JSONObject, status: Int = 200) = Response(status, "application/json", value.toString().toByteArray())

    /** The page and its API are for this app's own screen, nobody else. */
    private fun requireOwnPage(r: Request) {
        val cookies = (r.headers["cookie"] ?: "").split(";").map { it.trim() }
        val origin = r.headers["origin"]
        if (!r.socket.inetAddress.isLoopbackAddress || "key=$secret" !in cookies ||
            r.headers["host"] != "localhost:$PORT" || (origin != null && origin != HOME)) {
            throw HttpError(403, "Forbidden")
        }
    }

    private fun handle(r: Request): Response {
        when ("${r.method} ${r.path}") {
            "POST /sync" -> {
                val reply = try { Core.answer(r.body) } catch (e: Exception) { throw HttpError(403, "Forbidden") }
                SyncService.keepAwake()
                return Response(200, "application/octet-stream", reply)
            }
            "POST /file" -> {
                val reply = try { Core.answerFile(r.body) } catch (e: Exception) { throw HttpError(403, "Forbidden") }
                SyncService.keepAwake()
                return Response(200, "application/octet-stream", reply ?: throw HttpError(404, "File is gone"))
            }
            "GET /pair" -> return json(Core.pairingHello() ?: throw HttpError(404, "Not pairing"))
            "POST /pair" -> {
                if (Core.finishPairing(r.json())) return json(JSONObject())
                Thread.sleep(1000)
                throw HttpError(403, "Wrong code")
            }
        }

        requireOwnPage(r)
        when ("${r.method} ${r.path}") {
            "GET /" -> return Response(200, "text/html; charset=utf-8", context.assets.open("index.html").use { it.readBytes() })
            "GET /api/state" -> return json(Core.state(r.query.removePrefix("rev=")))
            "POST /api/images" -> {
                val ext = TYPES.entries.find { it.value == r.headers["content-type"] }?.key
                    ?: throw HttpError(415, "Only PNG, JPG, WebP and GIF images work")
                val name = "${UUID.randomUUID()}.$ext"
                Core.store.writeImage(name, r.body)
                return json(JSONObject().put("name", name), 201)
            }
            "POST /api/notes" -> {
                val input = r.json()
                val text = input.optString("text").trim()
                val images = Note.images(input.optJSONArray("images"))
                if (text.isEmpty() && images.isEmpty()) throw HttpError(400, "Note is empty")
                return json(Core.addNote(text, images).toJson(), 201)
            }
            "POST /api/clip" -> {
                val input = r.json()
                val sent = Core.sendClip(input.optString("text"), input.optBoolean("again"))
                return json(JSONObject().put("sent", sent))
            }
            "POST /api/settings" -> {
                val input = r.json()
                if (input.has("clipOn")) Core.clipOn = input.getBoolean("clipOn")
                return json(JSONObject())
            }
            "POST /api/files/clear" -> { Files.clear(); return json(JSONObject()) }
            "POST /api/pair" -> { Core.startPairing(); return json(JSONObject()) }
        }
        if (r.method == "PATCH" && r.path.startsWith("/api/notes/")) {
            val input = r.json()
            val note = Core.changeNote(r.path.substringAfterLast('/')) { old ->
                old.copy(
                    text = if (input.has("text")) input.getString("text").trim() else old.text,
                    pinned = input.optBoolean("pinned", old.pinned),
                    deleted = input.optBoolean("deleted", old.deleted),
                )
            } ?: throw HttpError(404, "Note not found")
            return json(note.toJson())
        }
        if (r.method == "POST" && r.path.startsWith("/api/files/")) {
            val (id, action) = r.path.removePrefix("/api/files/").split("/").takeIf { it.size == 2 } ?: throw HttpError(404, "Not found")
            if (action == "cancel") Files.cancel(id)
            else if (!Files.open(id)) throw HttpError(404, "No app on this phone can open that file")
            return json(JSONObject())
        }
        if (r.method == "GET" && r.path.startsWith("/images/")) {
            val name = r.path.substringAfterLast('/')
            val data = Core.store.readImage(name) ?: throw HttpError(404, "Still syncing")
            return Response(200, TYPES.getValue(name.substringAfterLast('.')), data, cache = true)
        }
        throw HttpError(404, "Not found")
    }
}
