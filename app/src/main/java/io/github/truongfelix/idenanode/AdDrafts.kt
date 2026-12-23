package io.github.truongfelix.idenanode

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * The ads made on this phone ([AdDraft]), one folder each under [root] (files/ads/): ad.json, thumb.webp and
 * media.webp. Each file is written next to it first, then renamed over it, so that a write cut short leaves the last
 * one whole. The writes go one at a time, whichever store asks. The calls touch files: use them off the main thread.
 */
class AdDraftStore(private val root: File) {
    private fun dir(id: String): File {
        // The id names a folder: letters, digits and hyphens only.
        require(Regex("^[A-Za-z0-9-]{1,64}$").matches(id)) { "bad ad id" }
        return File(root, id)
    }

    /** The ads, the newest first; a folder that cannot be read is left out. */
    fun list(): List<AdDraft> = root.listFiles { f -> f.isDirectory }.orEmpty()
        .mapNotNull { runCatching { load(it.name) }.getOrNull() }
        .sortedByDescending { it.created }

    fun load(id: String): AdDraft {
        val json = JSONObject(File(dir(id), "ad.json").readText())
        return AdDraft(
            id = id,
            title = json.optString("title"),
            desc = json.optString("desc"),
            url = json.optString("url"),
            created = json.optLong("created"),
            cid = json.optString("cid"),
            contract = json.optString("contract"),
        )
    }

    /** Saves [draft]; a picture given replaces the saved one, null keeps it. */
    fun save(draft: AdDraft, thumb: ByteArray? = null, media: ByteArray? = null) = synchronized(WRITES) {
        val dir = dir(draft.id).also { it.mkdirs() }
        thumb?.let { write(File(dir, THUMB), it) }
        media?.let { write(File(dir, MEDIA), it) }
        val json = JSONObject()
            .put("title", draft.title)
            .put("desc", draft.desc)
            .put("url", draft.url)
            .put("created", draft.created)
            .put("cid", draft.cid)
            .put("contract", draft.contract)
        write(File(dir, "ad.json"), json.toString().toByteArray())
    }

    /**
     * Saves the form's texts (and pictures, null keeping the saved ones) of [draft], whose cid and voting stay those of
     * the file. An ad that went to review meanwhile is not touched: it can no longer be changed.
     */
    fun edit(draft: AdDraft, thumb: ByteArray? = null, media: ByteArray? = null) = synchronized(WRITES) {
        val saved = runCatching { load(draft.id) }.getOrNull()
        if (saved?.contract.isNullOrEmpty()) save(draft.copy(cid = saved?.cid.orEmpty(), contract = ""), thumb, media)
    }

    /** The draft [id] as it is now, to be sent to review; throws when it was deleted or has its voting already: nothing is paid for it then. */
    fun forReview(id: String): AdDraft = synchronized(WRITES) {
        val saved = runCatching { load(id) }.getOrNull() ?: throw IOException(t(R.string.ads_draft_gone))
        if (saved.contract.isNotEmpty()) throw IOException(t(R.string.ads_draft_reviewed))
        saved
    }

    /** Keeps the [cid] the draft [id] was stored under for its review; throws as [forReview], and then writes nothing. */
    fun keepCid(id: String, cid: String) = synchronized(WRITES) { save(forReview(id).copy(cid = cid)) }

    fun thumb(id: String): ByteArray? = File(dir(id), THUMB).takeIf { it.exists() }?.readBytes()

    fun media(id: String): ByteArray? = File(dir(id), MEDIA).takeIf { it.exists() }?.readBytes()

    fun delete(id: String) = synchronized(WRITES) { dir(id).deleteRecursively() }

    private fun write(file: File, bytes: ByteArray) {
        val next = File(file.parentFile, file.name + ".tmp")
        next.writeBytes(bytes)
        if (!next.renameTo(file)) throw IOException("cannot save ${file.name}")
    }

    companion object {
        private val WRITES = Any()
        private const val THUMB = "thumb.webp"
        private const val MEDIA = "media.webp"

        /** A new draft's id. */
        fun newId(): String = UUID.randomUUID().toString()
    }
}
