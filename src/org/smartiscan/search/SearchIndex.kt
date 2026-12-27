package org.smartiscan.search

import android.Manifest
import android.content.*
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.Process
import android.provider.*
import org.smartiscan.contacts.common.ContactMatcher
import org.smartiscan.contacts.common.Pinyin
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

internal enum class Source(val title: String) {
    APPS("应用程序"), PEOPLE("联系人"), SETTINGS("设置项"), EVENTS("日历"), NOTES("便签"), SMS("短信"), MAIL("邮件")
}
internal val settingsItems: Uri = Uri.parse("content://org.smartiscan.settings.search/items")
internal fun settingIntent(id: String) = Intent(Intent.ACTION_VIEW)
    .setClassName("org.smartiscan.settings", "org.smartiscan.settings.search.SearchTargetActivity").putExtra("id", id)
internal object Native {
    val ready = try { System.loadLibrary("smartiscan_search_index"); true } catch (_: UnsatisfiedLinkError) { false }
    external fun build(data: ByteArray, mask: Int): Int
    external fun find(id: Int, query: ByteArray): IntArray?
    external fun release(id: Int)
}
internal data class Entry(val source: Source, val id: String, val title: String, val detail: String,
    val intent: Intent, val icon: String? = null, val toggle: Int = -1, val alias: String = "") {
    val key get() = source.name + ":" + id
}
internal data class Hit(val item: Entry, val start: Int = -1, val end: Int = -1)
internal data class Preferences(val order: List<Source>, val enabled: Int, val fuzzy: Boolean,
    val mask: Int, val suggestions: Boolean, val history: Boolean) {
    fun allows(s: Source) = enabled and (1 shl s.ordinal) != 0
    companion object {
        fun read(c: Context): Preferences {
            val prefs = c.getSharedPreferences("scope", 0)
            val all = Source.values().toList()
            val order = prefs.getString("order", null)?.take(96)?.split(',')?.mapNotNull { key -> all.find { it.name == key } }.orEmpty()
            fun on(key: String, default: Int = 1) = Settings.Secure.getInt(c.contentResolver, "smartiscan_search_$key", default) == 1
            return Preferences((order + all).distinct(), prefs.getInt("enabled", 127), on("fuzzy_enabled", 0),
                prefs.getInt("rules", 775) and 4095, on("app_suggestions"), on("history"))
        }
    }
}

private class Corpus(val rows: List<Entry>, private val handle: Int) {
    fun release() { if (handle >= 0) Native.release(handle) }
    fun match(q: String): List<Hit> {
        val matches = if (handle < 0) null else Native.find(handle, q.toByteArray())
        val hits = ArrayList<Hit>()
        if (matches != null) for (i in matches.indices step 3) {
            hits += Hit(rows[matches[i]], matches[i + 1], matches[i + 2])
        }
        if (matches == null || (q.all(Char::isDigit) && rows.firstOrNull()?.source == Source.PEOPLE)) {
            val seen = hits.mapTo(HashSet()) { it.item.id }
            for (row in rows) {
                if (hits.size >= 200) break
                if (row.id in seen) continue
                val offset = row.title.length + 1
                val at = (row.title + " " + row.detail).indexOf(q, ignoreCase = true)
                if (at >= 0) hits += Hit(row, at, at + q.length)
                else if (row.source == Source.PEOPLE && q.all(Char::isDigit)) {
                    ContactMatcher.numberSpan(row.detail, q)?.let { hits += Hit(row, offset + it[0], offset + it[1]) }
                }
            }
        }
        return hits
    }
}

// A session owns its JNI slots. Publish and release are serialized with queries on one worker.
internal class Session(private val ctx: Context, private val display: (Preferences, List<Hit>, List<Entry>, Boolean) -> Unit) {
    private val loader = Executors.newFixedThreadPool(3)
    private val worker = Executors.newSingleThreadExecutor()
    private val cancel = CancellationSignal()
    private val version = AtomicInteger()
    private val corpora = mutableMapOf<Source, Corpus>()
    private var prefs: Preferences? = null
    private var query = ""
    private var queryVersion = 0
    private var remaining = 0
    private var shortcuts = emptyList<String>()
    @Volatile private var closed = false
    fun start() = worker.execute {
        val p = Preferences.read(ctx)
        prefs = p
        shortcuts = ctx.getSharedPreferences("recent", 0).getString("keys", "").orEmpty().take(4096).lines().filter { it.isNotEmpty() }.take(12)
        val sources = p.order.filter(p::allows)
        remaining = sources.size
        for (source in sources) loader.execute {
            val corpus = try { load(source, if (p.fuzzy) p.mask else 0) } catch (e: Exception) {
                if (!closed) android.util.Log.w("SearchIndex", "Unavailable: $source (" + e.javaClass.simpleName + ")")
                Corpus(emptyList(), -1)
            }
            synchronized(this) {
                if (closed) corpus.release() else worker.execute {
                    corpora[source] = corpus
                    remaining--
                    refresh(queryVersion)
                }
            }
        }
        if (sources.isEmpty()) refresh(queryVersion)
    }
    fun search(text: String) {
        val n = version.incrementAndGet()
        worker.execute { if (n == version.get()) { query = text.trim().take(64); queryVersion = n; refresh(n) } }
    }
    fun history(add: Entry? = null, remove: Entry? = null) = worker.execute {
        if (prefs?.history != true) return@execute
        shortcuts = when {
            add != null -> (listOf(add.key) + shortcuts).distinct().take(12)
            remove != null -> shortcuts - remove.key
            else -> emptyList()
        }
        ctx.getSharedPreferences("recent", 0).edit().putString("keys", shortcuts.joinToString("\n")).apply()
        if (query.isEmpty()) refresh(queryVersion)
    }
    private fun refresh(n: Int) {
        val p = prefs ?: return
        if (closed || version.get() != n) return
        val hits = if (query.isEmpty()) emptyList() else p.order.flatMap {
            if (closed || version.get() != n) return
            corpora[it]?.match(query).orEmpty()
        }
        val recent = if (query.isEmpty() && p.history) shortcuts.mapNotNull { k ->
            corpora.values.firstNotNullOfOrNull { it.rows.firstOrNull { e -> e.key == k } }
        } else emptyList()
        val suggestions = if (query.isEmpty() && p.suggestions) {
            val apps = corpora[Source.APPS]?.rows.orEmpty()
            val defaults = listOf("calendar", "gallery", "recorder", "notes", "filemanager")
            val preferred = defaults.mapNotNull { name ->
                apps.find { it.icon == "org.smartiscan.$name" } ?: when (name) {
                    "gallery" -> apps.find { it.icon in setOf("com.android.gallery3d", "org.lineageos.glimpse") }
                    "recorder" -> apps.find { it.icon == "org.lineageos.recorder" }
                    else -> null
                }
            }
            (preferred + apps).distinctBy { it.icon }.distinctBy { it.title }.take(5).map { Hit(it) }
        } else hits
        val done = remaining == 0
        val empty = query.isEmpty()
        ctx.mainExecutor.execute { if (!closed && version.get() == n && (empty || done || hits.isNotEmpty())) display(p, suggestions, recent, done) }
    }
    @Synchronized fun close() {
        closed = true
        worker.execute {
            cancel.cancel()
            loader.shutdownNow()
            corpora.values.forEach { it.release() }
            corpora.clear()
        }
        worker.shutdown()
    }
    private fun load(s: Source, mask: Int): Corpus {
        val rows = ArrayList<Entry>()
        val data = ByteArrayOutputStream()
        fun append(item: Entry): Boolean {
            if (closed || rows.size >= 5000) return false
            val text = (item.title + " " + item.detail + " " + item.alias).take(1024)
                .replace('\u0000', ' ').replace('\n', ' ').replace('\r', ' ')
            val py = Pinyin.syllables(text)
            val tokens = text.indices.joinToString(" ") { i ->
                val syllable = py[i]
                when {
                    syllable.length !in 1..7 || !syllable.all { it in 'a'..'z' || it in '0'..'9' } -> "_"
                    Pinyin.isHan(text[i]) -> "+$syllable"
                    else -> syllable
                }
            }
            val bytes = (text + '\u0000' + tokens + '\n').toByteArray()
            if (data.size() + bytes.size > 4 * 1024 * 1024) return false
            data.write(bytes); rows += item
            return true
        }
        fun read(uri: Uri, columns: String, where: String? = null, sort: String? = null, make: Cursor.() -> Entry?) {
            val projection = columns.takeIf { it.isNotEmpty() }?.split(',')?.toTypedArray()
            ctx.contentResolver.query(uri, projection, where, null, sort, cancel)?.use { cursor ->
                var scanned = 0
                while (!closed && scanned++ < 10000 && cursor.moveToNext()) {
                    val item = cursor.make() ?: continue
                    if (!append(item)) break
                }
            }
        }
        fun Cursor.str(i: Int, max: Int = 768) = getString(i).orEmpty().take(max).trim()
        fun granted(permission: String) = ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        when (s) {
            Source.APPS -> {
                val apps = ctx.getSystemService(LauncherApps::class.java) ?: return Corpus(emptyList(), -1)
                for (a in apps.getActivityList(null, Process.myUserHandle()).take(5000)) {
                    if (a.componentName.packageName == ctx.packageName) continue
                    if (!append(Entry(s, a.componentName.flattenToShortString(), a.label.toString().take(160), "",
                            Intent.makeMainActivity(a.componentName), a.componentName.packageName))) break
                }
            }
            Source.PEOPLE -> if (granted(Manifest.permission.READ_CONTACTS)) {
                val phones = HashMap<Long, String>()
                read(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, "contact_id,data1") {
                    val id = getLong(0)
                    phones[id] = (phones[id].orEmpty() + " " + str(1, 64)).trim().take(256)
                    null
                }
                read(ContactsContract.Contacts.CONTENT_URI, "_id,display_name", sort = "sort_key ASC") {
                    Entry(s, str(0), str(1, 160), phones[getLong(0)].orEmpty(),
                        Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, getLong(0))))
                }
            }
            Source.SETTINGS -> read(settingsItems, "") {
                Entry(s, str(0), str(1, 160), str(2), settingIntent(str(0)), getString(4), getInt(5), str(3, 256))
            }
            Source.EVENTS -> if (granted(Manifest.permission.READ_CALENDAR)) read(CalendarContract.Events.CONTENT_URI,
                "_id,title,description,eventLocation", "deleted=0 AND visible=1", "dtstart DESC") {
                Entry(s, str(0), str(1, 160), str(3, 120) + " " + str(2, 610),
                    Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, getLong(0)))
                        .setClassName("org.smartiscan.calendar", "org.smartiscan.calendar.CalendarActivity"))
            }
            Source.NOTES -> read(Uri.parse("content://org.smartiscan.notes.provider/notes_file_no_pos"),
                "_id,title,detail", "deleted != 1 AND folder_type != 3", "modify_time DESC") {
                val body = str(2)
                Entry(s, str(0), str(1, 160).ifBlank { body.lineSequence().first().take(64) }, body,
                    Intent("org.smartiscan.action.SEARCH").setPackage("org.smartiscan.notes").putExtra("notes_id", getLong(0)))
            }
            Source.SMS -> if (granted(Manifest.permission.READ_SMS)) read(Telephony.Sms.CONTENT_URI,
                "_id,address,body,thread_id", "type IN (1,2)", "date DESC") {
                Entry(s, str(0), str(1, 160), str(2), Intent(Intent.ACTION_VIEW)
                    .setClassName("org.smartiscan.mms", "org.smartiscan.mms.compose.ComposeActivity").putExtra("thread_id", getLong(3)))
            }
            Source.MAIL -> if (granted("org.smartiscan.permission.READ_EMAIL_SEARCH")) {
                read(Uri.parse("content://org.smartiscan.email.search/messages"), "_id,subject,sender") {
                    Entry(s, str(0), str(1, 160).ifBlank { "(无主题)" }, str(2, 254),
                        Intent(Intent.ACTION_VIEW).setClassName("org.smartiscan.email", "org.smartiscan.email.SearchResult")
                            .putExtra("message", getLong(0)))
                }
            }
        }
        return Corpus(rows, if (rows.isEmpty() || !Native.ready || closed) -1 else Native.build(data.toByteArray(), mask))
    }
}
