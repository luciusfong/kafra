package com.zlhng.kafra

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.room.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import okhttp3.OkHttpClient
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(30, TimeUnit.SECONDS).followSslRedirects(false).build()
val Malaysia: ZoneId = ZoneId.of("Asia/Kuala_Lumpur")
fun today(): LocalDate = LocalDate.now(Malaysia)

@Entity(tableName = "documents", primaryKeys = ["name","part"])
data class Document(val name: String, val part: Int, val body: ByteArray)

// Keep large statement histories below Android's SQLite cursor window, including multibyte text.
internal fun chunks(name: String, text: String): List<Document> {
    val bytes = text.toByteArray()
    val size = 256 * 1024
    return (0..(bytes.size - 1).coerceAtLeast(0) / size).map { i ->
        Document(name, i, bytes.copyOfRange(i * size, minOf((i + 1) * size, bytes.size)))
    }
}
internal fun reassemble(pages: List<Document>) = java.io.ByteArrayOutputStream().apply {
    pages.forEachIndexed { part, page -> check(page.part == part); write(page.body) }
}.toByteArray().decodeToString()

@Dao
interface Documents {
    @Query("SELECT * FROM documents ORDER BY name, part")
    fun load(): List<Document>
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun save(vararg records: Document)
    @Query("DELETE FROM documents WHERE name = :key")
    fun remove(key:String)
    @Query("DELETE FROM documents")
    fun clear()
}

@Database(entities = [Document::class], version = 1, exportSchema = true)
abstract class LocalDb : RoomDatabase() {
    abstract fun documents(): Documents
}

// The random SQLCipher passphrase is wrapped by a non-exportable key. No backup includes it.
private fun databaseKey(context: Context): ByteArray {
    val alias = "kafra.database.1"
    val wrapped = File(context.noBackupFilesDir, "wrapped.key")
    val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    val existing = keys.getKey(alias, null)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    if (wrapped.exists()) {
        val bytes = wrapped.readBytes()
        cipher.init(Cipher.DECRYPT_MODE, requireNotNull(existing), GCMParameterSpec(128, bytes, 0, 12))
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }
    check(!context.getDatabasePath("kafra.db").exists())
    val key = existing ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
        init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        generateKey()
    }
    cipher.init(Cipher.ENCRYPT_MODE, key)
    val password = ByteArray(32).also(SecureRandom()::nextBytes)
    val staging = File(context.noBackupFilesDir, "pending.key")
    staging.writeBytes(cipher.iv + cipher.doFinal(password))
    check(staging.renameTo(wrapped))
    return password
}

class Vault private constructor(context: Context) {
    private val db: LocalDb
    private val writer = Executors.newSingleThreadExecutor()
    @PublishedApi internal val data: MutableStateFlow<Map<String,String>>
    val writeFailed = MutableStateFlow(false)

    init {
        System.loadLibrary("sqlcipher")
        db = Room.databaseBuilder(context, LocalDb::class.java, "kafra.db")
            .openHelperFactory(SupportOpenHelperFactory(databaseKey(context))).build()
        data = MutableStateFlow(db.documents().load().groupBy { it.name }.mapValues { reassemble(it.value) })
    }

    companion object {
        @Volatile private var instance: Vault? = null
        fun get(context: Context): Vault = instance ?: synchronized(this) {
            instance ?: Vault(context.applicationContext).also { instance = it }
        }
    }

    inline fun <reified T> read(key: String, default: T): T =
        data.value[key]?.let { json.decodeFromString<T>(it) } ?: default

    inline fun <reified T> put(key: String, value: T) = save(key, json.encodeToString(value))

    inline fun <reified T> update(key: String, default: T, change: (T) -> T) =
        synchronized(this) { put(key, change(read(key, default))) }

    @Composable inline fun <reified T> observe(key: String, default: T): T {
        val map by data.collectAsState()
        val raw = map[key] ?: return default
        return remember(key, raw) { json.decodeFromString<T>(raw) }
    }

    fun secret(key: String) = data.value["secret/$key"].orEmpty()
    fun setSecret(key: String, value: String) = save("secret/$key", value)

    @PublishedApi @Synchronized internal fun save(key: String, raw: String) {
        if (data.value[key] == raw) return
        data.value = data.value + (key to raw)
        writer.execute {
            try {
                val parts = chunks(key,raw)
                db.runInTransaction {
                    db.documents().remove(key)
                    db.documents().save(*parts.toTypedArray())
                }
            }
            catch (_: Exception) { writeFailed.value = true }
        }
    }

    fun flush() { writer.submit {}.get() }

    fun export(password: CharArray): ByteArray = Backup.seal(
        json.encodeToString(Archive(documents = data.value.filterKeys(::portable))).toByteArray(), password
    )

    @Synchronized fun restore(bytes: ByteArray, password: CharArray) {
        val archive = json.decodeFromString<Archive>(Backup.open(bytes, password).decodeToString())
        require(archive.version == 1 && archive.documents.keys.all(::portable))
        archive.documents.forEach { (_, body) -> json.parseToJsonElement(body) }
        archive.documents["ledger"]?.let { json.decodeFromString<Ledger>(it) }
        archive.documents["planner"]?.let { json.decodeFromString<DayPlanner>(it) }
        archive.documents[PLAN_KEY]?.let { json.decodeFromString<MoneyPlan>(it) }
        archive.documents[JOURNAL_KEY]?.let { json.decodeFromString<Journal>(it) }
        archive.documents[CLAIMS]?.let { json.decodeFromString<ClaimBook>(it) }
        archive.documents["ai"]?.let { json.decodeFromString<AiHistory>(it) }
        archive.documents[DISCOVER_SAVED]?.let { json.decodeFromString<List<Story>>(it) }
        archive.documents[DISCOVER_FEEDS]?.let { json.decodeFromString<List<Channel>>(it) }
        archive.documents[COMMUTE]?.let { json.decodeFromString<Commute>(it) }
        archive.documents[LISTEN]?.let { json.decodeFromString<Listening>(it) }
        val replacement = data.value.filterKeys { !portable(it) } + archive.documents
        writer.submit {
            db.runInTransaction {
                db.documents().clear()
                db.documents().save(*replacement.flatMap { chunks(it.key,it.value) }.toTypedArray())
            }
        }.get()
        data.value = replacement
        writeFailed.value = false
    }
}

@Serializable private data class Archive(val version: Int = 1, val documents: Map<String,String>)
private fun portable(key: String) = key in setOf("ledger", "planner", PLAN_KEY, JOURNAL_KEY, CLAIMS, "ai", "library", "discover.preferences", "discover.listening", COMMUTE)
