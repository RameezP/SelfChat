package selfchat

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

data class Note(
    val id: String, val text: String, val images: List<String>,
    val pinned: Boolean, val deleted: Boolean,
    val createdAt: Long, val updatedAt: Long,
    val rev: Long = 0, // this phone's own change number, never sent
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("text", text).put("images", JSONArray(images))
        .put("pinned", pinned).put("deleted", deleted)
        .put("createdAt", createdAt).put("updatedAt", updatedAt)

    fun isNewerThan(other: Note): Boolean {
        if (updatedAt != other.updatedAt) return updatedAt > other.updatedAt
        // Same millisecond: phone and laptop must still pick the same winner.
        return tieBreak() > other.tieBreak()
    }

    /** Matches JSON.stringify([text, pinned, deleted]) in store.js. */
    private fun tieBreak() = buildString {
        append("[\"")
        for (c in text) when (c) {
            '"' -> append("\\\""); '\\' -> append("\\\\")
            '\n' -> append("\\n"); '\r' -> append("\\r"); '\t' -> append("\\t")
            '\b' -> append("\\b"); '\u000C' -> append("\\f")
            else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
        }
        append("\",$pinned,$deleted]")
    }

    companion object {
        private val ID = Regex("[0-9a-f-]{36}")
        val IMAGE = Regex("[0-9a-f-]{36}\\.(png|jpg|webp|gif)")

        fun images(list: JSONArray?): List<String> =
            (0 until (list?.length() ?: 0)).map { list!!.optString(it) }.filter(IMAGE::matches)

        /** Returns null for anything that isn't a proper note. */
        fun from(json: JSONObject?): Note? {
            if (json == null || !ID.matches(json.optString("id")) || json.opt("text") !is String) return null
            if (json.opt("createdAt") !is Number || json.opt("updatedAt") !is Number) return null
            return Note(
                json.getString("id"), json.getString("text"), images(json.optJSONArray("images")),
                json.optBoolean("pinned"), json.optBoolean("deleted"),
                json.getLong("createdAt"), json.getLong("updatedAt"), json.optLong("rev"),
            )
        }
    }
}

/** Notes and images on the phone. Works like store.js on the laptop. */
class Store(folder: File) {
    private val file = File(folder, "notes.json")
    private val imageFolder = File(folder, "images").apply { mkdirs() }
    private val notes = LinkedHashMap<String, Note>()
    val storeId: String
    var rev = 0L
        private set

    init {
        if (file.exists()) {
            // A damaged file throws here, so it is never replaced by an empty one.
            val saved = JSONObject(file.readText())
            storeId = saved.getString("storeId")
            rev = saved.getLong("rev")
            val list = saved.getJSONArray("notes")
            for (i in 0 until list.length()) Note.from(list.getJSONObject(i))?.let { notes[it.id] = it }
        } else {
            storeId = UUID.randomUUID().toString()
            save()
        }
    }

    private fun save() {
        val list = JSONArray()
        notes.values.forEach { list.put(it.toJson().put("rev", it.rev)) }
        val json = JSONObject().put("storeId", storeId).put("rev", rev).put("notes", list)
        // Write to a temp file, then swap it in, so a crash can't leave half a file.
        val temp = File(file.path + ".tmp")
        temp.writeText(json.toString())
        check(temp.renameTo(file)) { "Could not save notes" }
    }

    fun visible() = notes.values.filter { !it.deleted }

    fun add(text: String, images: List<String>): Note {
        val now = System.currentTimeMillis()
        val note = Note(UUID.randomUUID().toString(), text, images, false, false, now, now, ++rev)
        notes[note.id] = note
        save()
        return note
    }

    fun change(id: String, edit: (Note) -> Note): Note? {
        val old = notes[id] ?: return null
        // Always later than the version being replaced, even if a clock is wrong.
        val time = maxOf(System.currentTimeMillis(), old.updatedAt + 1)
        val note = edit(old).copy(updatedAt = time, rev = ++rev)
        notes[id] = note
        save()
        return note
    }

    fun changedSince(since: Long) = JSONArray(notes.values.filter { it.rev > since }.map { it.toJson() })

    /** Merge notes from the laptop. The latest edit wins. */
    fun merge(incoming: JSONArray?) {
        var changed = false
        for (i in 0 until (incoming?.length() ?: 0)) {
            val note = Note.from(incoming!!.optJSONObject(i)) ?: continue
            val mine = notes[note.id]
            if (mine != null && !note.isNewerThan(mine)) continue
            notes[note.id] = note.copy(rev = ++rev)
            changed = true
        }
        if (changed) save()
    }

    fun missingImages() = visible().flatMap { it.images }.distinct().filter { !File(imageFolder, it).exists() }

    fun writeImage(name: String, data: ByteArray) {
        require(Note.IMAGE.matches(name)) { "Bad image name" }
        val temp = File(imageFolder, "$name.tmp")
        temp.writeBytes(data)
        check(temp.renameTo(File(imageFolder, name))) { "Could not save image" }
    }

    fun readImage(name: String): ByteArray? =
        File(imageFolder, name).takeIf { Note.IMAGE.matches(name) && it.exists() }?.readBytes()
}
