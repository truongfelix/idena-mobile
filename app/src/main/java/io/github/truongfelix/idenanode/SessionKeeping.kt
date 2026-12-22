package io.github.truongfelix.idenanode

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors

/*
 * The answers of a running session, kept in a small file so that they survive the app: a phone that closes it in the
 * middle of a session opens on the same answers. Keeping them never holds the session back: files are read and written
 * off the main thread, and one that cannot be read or written is left alone.
 */

/** The session some answers belong to: they are never shown in another one. */
data class SessionKey(val epoch: Int, val short: Boolean, val address: String)

/** What a session keeps: the answers, whether the keyword check began, and the flip on screen (its hash). */
data class KeptSession(
    val choices: Map<String, Choice> = emptyMap(),
    val marks: Map<String, Relevance> = emptyMap(),
    val best: String? = null,
    val checkingKeywords: Boolean = false,
    val flip: String? = null,
) {
    constructor(answers: Answers, checkingKeywords: Boolean, flip: String?) :
        this(answers.choiceByHash, answers.relevanceByHash, answers.best, checkingKeywords, flip)

    /** The file's text; it names its session. */
    fun toJson(key: SessionKey): String {
        val json = JSONObject().put("epoch", key.epoch).put("short", key.short).put("address", key.address)
            .put("choices", JSONObject().also { o -> choices.forEach { (hash, choice) -> o.put(hash, choice.name) } })
            .put("marks", JSONObject().also { o -> marks.forEach { (hash, mark) -> o.put(hash, mark.name) } })
            .put("checkingKeywords", checkingKeywords)
        best?.let { json.put("best", it) }
        flip?.let { json.put("flip", it) }
        return json.toString()
    }

    companion object {
        /** The answers in [text] when they are those of [key]; null for another session's, or a file that cannot be read. */
        fun fromJson(text: String, key: SessionKey): KeptSession? = runCatching {
            val json = JSONObject(text)
            val of = SessionKey(json.getInt("epoch"), json.getBoolean("short"), json.getString("address"))
            if (of != key) return null
            KeptSession(
                entries(json.getJSONObject("choices")) { name -> Choice.entries.find { it.name == name && it != Choice.None } },
                entries(json.getJSONObject("marks")) { name -> Relevance.entries.find { it.name == name && it != Relevance.None } },
                json.optString("best").ifEmpty { null },
                json.optBoolean("checkingKeywords"),
                json.optString("flip").ifEmpty { null },
            )
        }.getOrNull()

        private fun <T : Any> entries(json: JSONObject, read: (String) -> T?): Map<String, T> =
            json.keys().asSequence().mapNotNull { hash -> read(json.optString(hash))?.let { hash to it } }.toMap()
    }
}

/**
 * These answers with the [kept] ones of the session's flips ([hashes]) put back as if they were tapped again. A flip
 * answered here already keeps its answer, and other flips are ignored.
 */
fun Answers.withKept(kept: KeptSession, hashes: Set<String>): Answers {
    var result = this
    for ((hash, choice) in kept.choices) {
        if (hash in hashes && this.choice(hash) == Choice.None) result = result.choose(hash, choice)
    }
    for ((hash, mark) in kept.marks) {
        if (hash !in hashes || relevance(hash) != Relevance.None) continue
        result = if (mark == Relevance.Reported) result.report(hash) else result.approve(hash)
    }
    val star = kept.best
    if (best == null && star != null && star in hashes && result.relevance(star) == Relevance.Approved) result = result.toggleBest(star)
    return result
}

/** The files of the kept sessions, in [dir], one per session. Blocks: not on the main thread. */
class SessionFiles(private val dir: File) {
    private fun file(key: SessionKey) = File(dir, "${key.epoch}_${if (key.short) "short" else "long"}_${key.address}.json")

    fun read(key: SessionKey): KeptSession? = runCatching { KeptSession.fromJson(file(key).readText(), key) }.getOrNull()

    /** Written whole to another file, then renamed: a phone that stops meanwhile leaves the last one. */
    fun write(key: SessionKey, kept: KeptSession) {
        dir.mkdirs()
        val tmp = File(dir, file(key).name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(kept.toJson(key).toByteArray())
            it.fd.sync()
        }
        tmp.renameTo(file(key))
    }

    /** Deletes the files of the epochs before [epoch]. */
    fun clean(epoch: Int) {
        dir.listFiles().orEmpty().filter { (it.name.substringBefore('_').toIntOrNull() ?: epoch) < epoch }.forEach { it.delete() }
    }
}

/** Keeps the answers of the session [key]: [kept] are the last ones, from the file or since. */
class SessionKeeper(private val files: SessionFiles, val key: SessionKey) {
    @Volatile
    var kept: KeptSession? = files.read(key)
        private set

    /** Keeps [session] in place of the one before. Returns at once: the file is written in its turn, or not at all. */
    fun keep(session: KeptSession) {
        if (session == kept) return
        kept = session
        runCatching { writer.execute { runCatching { files.write(key, session) } } }
    }

    companion object {
        /** One thread for all writes: the last answers are written last. */
        private val writer = Executors.newSingleThreadExecutor { Thread(it, "session-answers").apply { isDaemon = true } }

        /** The keepers of both sessions of [epoch] for [address], their files read. Blocks: not on the main thread. */
        fun open(context: Context, epoch: Int, address: String): List<SessionKeeper> {
            val files = SessionFiles(File(context.filesDir, "answers"))
            files.clean(epoch)
            return listOf(true, false).map { SessionKeeper(files, SessionKey(epoch, it, address.lowercase())) }
        }
    }
}
