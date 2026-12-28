package selfchat

import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.os.PowerManager
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPair
import java.util.UUID

/** Everything the phone knows. Each function is synchronized, so requests take turns. */
object Core {
    private const val FRESH = 2 * 60 * 1000L // don't deliver something copied ages ago
    private const val KEEP = 10 * 60 * 1000L // give up on undelivered notifications
    private const val MAX_CLIP = 200_000

    private class Clip(val id: String, val text: String, val from: String) {
        val at = System.currentTimeMillis()
    }

    private lateinit var context: Context
    lateinit var store: Store
        private set
    private val settings get() = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private var key: ByteArray? = null
    private var lastContact = 0L

    fun init(app: Context) {
        context = app
        store = Store(app.filesDir)
        Files.init(app)
        key = settings.getString("key", null)?.let(Crypto::fromBase64)
        if (key == null) startPairing()
    }

    val connected get() = System.currentTimeMillis() - lastContact < 8000

    // ---- Pairing ----
    private var pairing: Pair<String, KeyPair>? = null // code shown on screen, one-time keys

    @Synchronized fun startPairing() { pairing = Crypto.newCode() to Crypto.newKeyPair() }

    @Synchronized fun pairingHello(): JSONObject? =
        pairing?.let { JSONObject().put("publicKey", Crypto.toBase64(it.second.public.encoded)) }

    @Synchronized fun finishPairing(body: JSONObject): Boolean {
        val (code, keys) = pairing ?: return false
        try {
            val once = Crypto.pairingKey(keys, Crypto.fromBase64(body.getString("publicKey")), code)
            val message = Crypto.unseal(once, "pair", Crypto.fromBase64(body.getString("sealed")))
            val newKey = message.getString("key").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            require(newKey.size == 32)
            settings.edit().putString("key", Crypto.toBase64(newKey)).commit()
            key = newKey
            pairing = null
            return true
        } catch (e: Exception) {
            startPairing() // one guess per code
            return false
        }
    }

    // ---- Answering the laptop ----
    fun answer(body: ByteArray): ByteArray {
        val key = checkNotNull(key) { "Not paired" }
        val request = Crypto.unseal(key, "request", body)
        val reply = respond(request)
        // Repeating the nonce proves this answers this exact request.
        return Crypto.seal(key, "reply", reply.put("nonce", request.getString("nonce")))
    }

    /** One piece of a file. Returns null if the file is gone. */
    fun answerFile(body: ByteArray): ByteArray? {
        val key = checkNotNull(key) { "Not paired" }
        val head = java.nio.ByteBuffer.wrap(body).int
        require(head in 1..body.size - 4)
        val request = Crypto.unseal(key, "file", body.copyOfRange(4, 4 + head))
        lastContact = System.currentTimeMillis()
        val id = request.getString("id")
        val offset = request.getLong("offset")
        if (request.getString("type") == "get") {
            return Files.read(id, offset)?.let { Crypto.sealBytes(key, "down:$id:$offset", it) }
        }
        val data = Crypto.unsealBytes(key, "up:$id:$offset", body.copyOfRange(4 + head, body.size))
        return if (Files.write(id, offset, data)) ByteArray(0) else null
    }

    @Synchronized private fun respond(request: JSONObject): JSONObject {
        lastContact = System.currentTimeMillis()
        when (request.optString("type")) {
            "getImage" -> return JSONObject().put(
                "data", store.readImage(request.optString("name"))?.let(Crypto::toBase64) ?: JSONObject.NULL)
            "putImage" -> {
                store.writeImage(request.getString("name"), Crypto.fromBase64(request.getString("data")))
                return JSONObject()
            }
        }
        when (request.optString("type")) {
            "fileStart" -> return Files.start(request.getString("id"), request.getString("name"), request.getLong("size"))
            "fileDone" -> { Files.delivered(request.getString("id")); return JSONObject() }
            "fileCancel" -> { Files.cancel(request.getString("id")); return JSONObject() }
        }
        store.merge(request.optJSONArray("notes"))
        if (waiting?.id == request.optString("clipGot")) waiting = null
        request.optJSONObject("clip")?.let { receiveClip(it.optString("id"), it.optString("text")) }
        // After a reinstall, the laptop's bookmark belongs to the old copy.
        val since = if (request.optString("storeId") == store.storeId) request.optLong("since") else 0
        val reply = JSONObject()
            .put("storeId", store.storeId).put("rev", store.rev)
            .put("notes", store.changedSince(since))
            .put("missing", JSONArray(store.missingImages()))
            .put("clip", outgoingClip() ?: JSONObject.NULL)
            .put("files", Files.offers())
        return addNotifications(request, reply)
    }

    // ---- Clipboard. Kept in memory only: people copy passwords and OTPs. ----
    private var latest: Clip? = null
    private var waiting: Clip? = null // copied here, not on the laptop yet
    private val seen = HashSet<String>()
    var clipOn: Boolean
        get() = settings.getBoolean("clipOn", true)
        @Synchronized set(on) {
            settings.edit().putBoolean("clipOn", on).apply()
            if (!on) { latest = null; waiting = null }
        }
    private val clipboard get() = context.getSystemService(ClipboardManager::class.java)

    @Synchronized fun sendClip(text: String, again: Boolean): Boolean {
        if (!clipOn || text.isEmpty() || text.length > MAX_CLIP) return false
        if (!again && latest?.text == text) return false
        latest = Clip(UUID.randomUUID().toString(), text, "phone")
        waiting = latest
        return true
    }

    private fun outgoingClip(): JSONObject? = waiting
        ?.takeIf { clipOn && System.currentTimeMillis() - it.at < FRESH }
        ?.let { JSONObject().put("id", it.id).put("text", it.text) }

    private fun receiveClip(id: String, text: String) {
        if (!clipOn || text.isEmpty() || !seen.add(id)) return
        waiting = null
        latest = Clip(id, text, "laptop")
        putOnClipboard(text)
    }

    fun putOnClipboard(text: String) =
        clipboard.setPrimaryClip(ClipData.newPlainText(OUR_LABEL, text))

    /** Works only while the app is on screen: that is Android's rule. */
    fun readClipboard(): String =
        clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString() ?: ""

    /** Called when the app opens: shares text copied in another app, once. */
    fun shareNewClipboard() {
        val about = clipboard.primaryClipDescription ?: return
        if (!clipOn || key == null || about.label == OUR_LABEL) return
        if (!about.hasMimeType("text/*")) return
        if (about.timestamp == settings.getLong("clipTime", 0)) return
        settings.edit().putLong("clipTime", about.timestamp).apply()
        // Password managers mark what they copy as private. Respect that.
        if (about.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
        sendClip(readClipboard(), false)
    }

    private const val OUR_LABEL = "Self Chat"

    // ---- Phone notifications, also in memory only ----
    private class Alert(val app: String, val title: String, val text: String) {
        val id = UUID.randomUUID().toString()
        val at = System.currentTimeMillis()
    }

    private var alerts = listOf<Alert>()
    private var wantedAt = 0L

    @Synchronized fun addAlert(app: String, title: String, text: String) {
        // Skip these while no laptop is asking, so old ones don't arrive in a pile.
        if (System.currentTimeMillis() - wantedAt < 30_000) alerts = alerts + Alert(app, title, text)
    }

    private fun addNotifications(request: JSONObject, reply: JSONObject): JSONObject {
        if (!request.optBoolean("notifyOn")) { alerts = listOf(); wantedAt = 0; return reply }
        val now = System.currentTimeMillis()
        wantedAt = now
        val got = request.optJSONArray("notifyGot").let { a -> (0 until (a?.length() ?: 0)).map { a!!.optString(it) } }
        alerts = alerts.filter { it.id !in got && now - it.at < KEEP }
        val list = alerts.take(20).map {
            JSONObject().put("id", it.id).put("app", it.app).put("title", it.title).put("text", it.text)
        }
        return reply.put("notifications", JSONArray(list))
            .put("notifyProblem", if (canReadNotifications()) JSONObject.NULL else "no-access")
    }

    private fun canReadNotifications() = context.getSystemService(NotificationManager::class.java)
        .isNotificationListenerAccessGranted(ComponentName(context, PhoneNotifications::class.java))

    private fun canStayAwake() = context.getSystemService(PowerManager::class.java)
        .isIgnoringBatteryOptimizations(context.packageName)

    // ---- What the page shows ----
    @Synchronized fun state(knownRev: String?): JSONObject {
        val clip = latest?.let { JSONObject().put("text", it.text).put("from", it.from).put("at", it.at) }
        val todo = when {
            !canStayAwake() -> "battery"
            !canReadNotifications() -> "notifications"
            else -> null
        }
        return JSONObject()
            .put("rev", store.rev)
            // Skip the notes when the page already has this version.
            .put("notes", if (knownRev == store.rev.toString()) JSONObject.NULL else JSONArray(store.visible().map { it.toJson() }))
            .put("role", "phone").put("connected", connected)
            .put("clipOn", clipOn).put("clip", clip ?: JSONObject.NULL).put("clipWaiting", waiting != null)
            .put("pairCode", pairing?.first ?: JSONObject.NULL)
            .put("todo", todo ?: JSONObject.NULL)
            .put("files", Files.list())
    }

    @Synchronized fun addNote(text: String, images: List<String>) = store.add(text, images)
    @Synchronized fun changeNote(id: String, edit: (Note) -> Note) = store.change(id, edit)
}
