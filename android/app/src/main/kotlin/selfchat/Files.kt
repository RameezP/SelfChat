package selfchat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.concurrent.Executors

/** Files going to and coming from the laptop. The laptop asks for each piece; see files.js. */
object Files {
    private const val CHUNK = 4 * 1024 * 1024
    private const val DAY = 24 * 60 * 60 * 1000L
    private val ID = Regex("[0-9a-f-]{36}")

    private class Item(val id: String, val name: String, val size: Long, val incoming: Boolean) {
        var done = 0L
        var status = "waiting"
        var error: String? = null
        var uri: Uri? = null
    }

    private lateinit var context: Context
    private lateinit var outbox: File // copies waiting for the laptop
    private lateinit var incoming: File // half-received files
    private val items = LinkedHashMap<String, Item>()
    private val worker = Executors.newSingleThreadExecutor()

    fun init(app: Context) {
        context = app
        outbox = File(app.filesDir, "outbox").apply { mkdirs() }
        incoming = File(app.filesDir, "incoming").apply { mkdirs() }
        incoming.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY }?.forEach { it.delete() }
        // Files that were still waiting when the app closed. A copy without details never finished.
        for (file in outbox.listFiles().orEmpty().filter { !it.name.endsWith(".json") }) {
            val about = File(outbox, "${file.name}.json")
            if (about.exists()) {
                items[file.name] = Item(file.name, JSONObject(about.readText()).getString("name"), file.length(), false)
            } else file.delete()
        }
        app.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("files", "Received files", NotificationManager.IMPORTANCE_DEFAULT))
    }

    // ---- Phone to laptop ----

    /** Open the file now, while Android still lets us, then copy it in the background. */
    fun send(uri: Uri): Boolean {
        // Another app must not trick us into sending our own private files.
        if (uri.scheme != "content") return false
        val input = try { context.contentResolver.openInputStream(uri) } catch (e: Exception) { null } ?: return false
        val item = Item(UUID.randomUUID().toString(), nameOf(uri), 0, false).apply { status = "preparing" }
        synchronized(this) { items[item.id] = item }
        worker.execute { copyToOutbox(item, input) }
        return true
    }

    private fun copyToOutbox(item: Item, input: InputStream) {
        val file = File(outbox, item.id)
        try {
            input.use { from -> file.outputStream().use { from.copyTo(it, 1024 * 1024) } }
            synchronized(this) {
                if (items.remove(item.id) == null) { file.delete(); return } // cancelled meanwhile
                File(outbox, "${item.id}.json").writeText(JSONObject().put("name", item.name).toString())
                items[item.id] = Item(item.id, item.name, file.length(), false)
            }
        } catch (e: Exception) {
            file.delete()
            synchronized(this) { item.status = "waiting"; item.error = "Could not read this file" }
        }
    }

    private fun nameOf(uri: Uri): String {
        val name = try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (e: Exception) { null }
        return safeName(name ?: "file")
    }

    private fun safeName(name: String) = name.substringAfterLast('/').substringAfterLast('\\')
        .replace(Regex("[<>:\"|?*\\x00-\\x1f]"), "_").trim(' ', '.').takeLast(150).ifEmpty { "file" }

    @Synchronized fun offers() = JSONArray(items.values
        .filter { !it.incoming && it.error == null && it.status in listOf("waiting", "moving") }
        .map { JSONObject().put("id", it.id).put("name", it.name).put("size", it.size) })

    /** Returns null if the file was cancelled. */
    @Synchronized fun read(id: String, offset: Long): ByteArray? {
        val item = items[id]?.takeIf { !it.incoming && it.status != "done" } ?: return null
        return RandomAccessFile(File(outbox, id), "r").use { file ->
            require(offset in 0..file.length())
            ByteArray(minOf(CHUNK.toLong(), file.length() - offset).toInt()).also {
                file.seek(offset)
                file.readFully(it)
                item.status = "moving"
                item.done = offset + it.size
            }
        }
    }

    @Synchronized fun delivered(id: String) {
        val item = items[id]?.takeIf { !it.incoming } ?: return
        item.status = "done"
        item.done = item.size
        deleteOutgoing(id)
    }

    private fun deleteOutgoing(id: String) {
        File(outbox, id).delete()
        File(outbox, "$id.json").delete()
    }

    // ---- Laptop to phone ----

    /** The laptop asks how much we already have, and whether the file is safely saved. */
    @Synchronized fun start(id: String, name: String, size: Long): JSONObject {
        require(ID.matches(id) && size >= 0)
        val item = items.getOrPut(id) { Item(id, safeName(name), size, true) }
        require(item.incoming)
        val have = File(incoming, id).length()
        val error = item.error
        if (error != null && have == item.size) { // saving failed before: try again
            item.error = null
            finish(item)
        }
        return JSONObject().put("have", if (item.status == "done") item.size else have)
            .put("done", item.status == "done").put("error", error ?: JSONObject.NULL)
    }

    /** Returns false if this piece doesn't fit, so the laptop asks again where to continue. */
    @Synchronized fun write(id: String, offset: Long, data: ByteArray): Boolean {
        val item = items[id]?.takeIf { it.incoming && it.status in listOf("waiting", "moving") } ?: return false
        val part = File(incoming, id)
        if (part.length() != offset || offset + data.size > item.size) return false
        FileOutputStream(part, true).use { it.write(data) }
        item.status = "moving"
        item.done = offset + data.size
        if (item.done == item.size) finish(item)
        return true
    }

    private fun finish(item: Item) {
        item.status = "saving"
        worker.execute {
            val result = runCatching { saveToDownloads(item) }
            synchronized(this) {
                result.onSuccess {
                    item.uri = it
                    item.status = "done"
                    File(incoming, item.id).delete()
                }.onFailure { item.error = "Could not save on the phone. It may be full" }
            }
            if (result.isSuccess) notifyReceived(item)
        }
    }

    private fun saveToDownloads(item: Item): Uri {
        val files = context.contentResolver
        val about = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, item.name)
            put(MediaStore.Downloads.MIME_TYPE, typeOf(item.name))
            put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Self Chat")
            put(MediaStore.Downloads.IS_PENDING, 1) // hidden until complete
        }
        val uri = checkNotNull(files.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, about))
        try {
            File(incoming, item.id).inputStream().use { from ->
                checkNotNull(files.openOutputStream(uri)).use { from.copyTo(it, 1024 * 1024) }
            }
            files.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            files.delete(uri, null, null)
            throw e
        }
    }

    private fun typeOf(name: String) = MimeTypeMap.getSingleton()
        .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    private fun viewer(item: Item) = Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, typeOf(item.name))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun notifyReceived(item: Item) {
        val open = PendingIntent.getActivity(context, item.id.hashCode(), viewer(item), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(context, "files").setSmallIcon(R.drawable.bubble)
            .setContentTitle("File received").setContentText(item.name)
            .setContentIntent(open).setAutoCancel(true).build()
        context.getSystemService(NotificationManager::class.java).notify(item.id, 2, note)
    }

    // ---- Buttons on the page ----
    fun open(id: String): Boolean {
        val item = synchronized(this) { items[id]?.takeIf { it.uri != null } } ?: return false
        return try { context.startActivity(viewer(item)); true } catch (e: Exception) { false }
    }

    @Synchronized fun cancel(id: String) {
        val item = items[id] ?: return
        if (item.status == "done" || item.status == "saving") return
        items.remove(id)
        if (item.incoming) File(incoming, id).delete() else deleteOutgoing(id)
    }

    @Synchronized fun clear() { items.values.removeAll { it.status == "done" } }

    @Synchronized fun list() = JSONArray(items.values.map {
        JSONObject().put("id", it.id).put("name", it.name).put("size", it.size).put("incoming", it.incoming)
            .put("done", it.done).put("status", it.status).put("error", it.error ?: JSONObject.NULL)
    })
}
