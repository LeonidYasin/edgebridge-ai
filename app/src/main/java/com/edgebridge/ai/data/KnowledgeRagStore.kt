package com.edgebridge.ai.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.edgebridge.ai.core.BackendCoordinator
import com.edgebridge.ai.core.RegisteredModel
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
data class KnowledgeDocument(
    val id: Long,
    val title: String,
    val sourceUrl: String = "",
    val docType: String = "note",
    val totalChars: Int = 0,
    val chunkCount: Int = 0,
    val embeddedCount: Int = 0,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class KnowledgeChunkRecord(
    val id: Long,
    val docId: Long,
    val docTitle: String,
    val sourceUrl: String,
    val chunkIndex: Int,
    val content: String,
    val hasEmbedding: Boolean,
)

@Serializable
data class KnowledgeSearchHit(
    val chunkId: Long,
    val docId: Long,
    val docTitle: String,
    val sourceUrl: String,
    val chunkIndex: Int,
    val score: Double,
    val content: String,
)

@Serializable
data class KnowledgeIngestResult(
    val document: KnowledgeDocument,
    val chunksCreated: Int,
    val vectorsComputed: Int,
    val embeddingModelId: String? = null,
    val durationMs: Long = 0,
)

@Serializable
data class KnowledgeSearchResponse(
    val query: String,
    val searchMode: String,
    val embeddingModelId: String? = null,
    val hits: List<KnowledgeSearchHit>,
)

@Serializable
data class KnowledgeLesson(
    val id: Long,
    val triggerText: String,
    val ruleText: String,
    val source: String = "agent",
    val usesCount: Int = 0,
    val hasEmbedding: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class KnowledgeSkill(
    val name: String,
    val summary: String,
    val instructions: String,
    val isBuiltIn: Boolean = false,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

@Serializable
data class KnowledgeStats(
    val documentsCount: Int = 0,
    val chunksCount: Int = 0,
    val vectorizedChunksCount: Int = 0,
    val lessonsCount: Int = 0,
    val skillsCount: Int = 0,
    val activeEmbeddingModelId: String? = null,
)

/**
 * Pure-Kotlin vector, chunking, and lexical scoring primitives shared between SQLite storage and JVM tests.
 */
object KnowledgeMath {
    private val TOKEN_SPLIT = Regex("[^a-zA-Zа-яА-ЯёЁ0-9]+")

    fun chunkText(text: String, chunkSize: Int = 700, overlap: Int = 100, maxChunks: Int = 320): List<String> {
        val clean = text.replace("\r\n", "\n").trim()
        if (clean.isEmpty()) return emptyList()
        if (clean.length <= chunkSize) return listOf(clean)

        val chunks = mutableListOf<String>()
        var start = 0
        val safeStepMin = (chunkSize - overlap).coerceAtLeast(120)
        while (start < clean.length && chunks.size < maxChunks) {
            var end = (start + chunkSize).coerceAtMost(clean.length)
            if (end < clean.length) {
                val searchFrom = (start + (chunkSize * 0.55).toInt()).coerceAtLeast(start + 1)
                val breakPos = findNaturalBreak(clean, searchFrom, end)
                if (breakPos > start) {
                    end = breakPos
                }
            }
            val piece = clean.substring(start, end).trim()
            if (piece.isNotEmpty()) {
                chunks.add(piece)
            }
            if (end >= clean.length) break
            val nextStart = (end - overlap).coerceAtLeast(start + safeStepMin)
            start = nextStart.coerceAtMost(end)
        }
        return chunks
    }

    private fun findNaturalBreak(text: String, from: Int, to: Int): Int {
        for (i in to - 1 downTo from) {
            val ch = text[i]
            if (ch == '\n' || ch == '.' || ch == '!' || ch == '?') {
                return i + 1
            }
        }
        for (i in to - 1 downTo from) {
            if (text[i].isWhitespace()) {
                return i
            }
        }
        return to
    }

    fun encodeFloatArray(vector: FloatArray): ByteArray {
        val buf = ByteBuffer.allocate(vector.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in vector) buf.putFloat(v)
        return buf.array()
    }

    fun decodeFloatArray(bytes: ByteArray): FloatArray {
        if (bytes.isEmpty() || bytes.size % 4 != 0) return FloatArray(0)
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(bytes.size / 4) { buf.float }
    }

    fun cosineSimilarity(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || a.size != b.size) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val va = a[i].toDouble()
            val vb = b[i].toDouble()
            dot += va * vb
            normA += va * va
            normB += vb * vb
        }
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom <= 1e-12) 0.0 else dot / denom
    }

    fun lexicalScore(query: String, candidate: String): Double {
        val qTokens = tokenize(query)
        val cTokens = tokenize(candidate)
        if (qTokens.isEmpty() || cTokens.isEmpty()) return 0.0
        var hits = 0
        for (t in qTokens) {
            if (t in cTokens) hits++
        }
        return hits.toDouble() / qTokens.size.toDouble()
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .split(TOKEN_SPLIT)
            .filter { it.length >= 2 }
            .toSet()
}

internal data class StoredChunkRow(
    val id: Long,
    val docId: Long,
    val docTitle: String,
    val sourceUrl: String,
    val chunkIndex: Int,
    val content: String,
    val embedding: FloatArray?,
)

internal data class StoredLessonRow(
    val id: Long,
    val triggerText: String,
    val ruleText: String,
    val source: String,
    val usesCount: Int,
    val createdAtMs: Long,
    val embedding: FloatArray?,
)

interface KnowledgeStorage {
    fun listDocuments(): List<KnowledgeDocument>
    fun insertDocumentWithChunks(
        title: String,
        sourceUrl: String,
        docType: String,
        totalChars: Int,
        chunks: List<Pair<String, FloatArray?>>,
    ): KnowledgeDocument
    fun deleteDocument(docId: Long): Boolean
    fun loadChunks(docId: Long?): List<KnowledgeChunkRowInternal>
    fun listLessons(): List<KnowledgeLesson>
    fun insertLesson(triggerText: String, ruleText: String, source: String, embedding: FloatArray?): KnowledgeLesson
    fun incrementLessonUse(lessonId: Long)
    fun deleteLesson(lessonId: Long): Boolean
    fun loadLessonsInternal(): List<KnowledgeLessonRowInternal>
    fun listCustomSkills(): List<KnowledgeSkill>
    fun upsertCustomSkill(skill: KnowledgeSkill)
    fun deleteCustomSkill(name: String): Boolean
}

data class KnowledgeChunkRowInternal(
    val id: Long,
    val docId: Long,
    val docTitle: String,
    val sourceUrl: String,
    val chunkIndex: Int,
    val content: String,
    val embedding: FloatArray?,
)

data class KnowledgeLessonRowInternal(
    val id: Long,
    val triggerText: String,
    val ruleText: String,
    val source: String,
    val usesCount: Int,
    val createdAtMs: Long,
    val embedding: FloatArray?,
)

class InMemoryKnowledgeStorage : KnowledgeStorage {
    private var nextDocId = 1L
    private var nextChunkId = 1L
    private var nextLessonId = 1L
    private val docs = mutableListOf<KnowledgeDocument>()
    private val chunks = mutableListOf<KnowledgeChunkRowInternal>()
    private val lessons = mutableListOf<KnowledgeLessonRowInternal>()
    private val customSkills = linkedMapOf<String, KnowledgeSkill>()

    override fun listDocuments(): List<KnowledgeDocument> = docs.sortedByDescending { it.createdAtMs }

    override fun insertDocumentWithChunks(
        title: String,
        sourceUrl: String,
        docType: String,
        totalChars: Int,
        chunks: List<Pair<String, FloatArray?>>,
    ): KnowledgeDocument {
        if (sourceUrl.isNotBlank()) {
            val existingIds = docs.filter { it.sourceUrl == sourceUrl && it.title == title }.map { it.id }.toSet()
            if (existingIds.isNotEmpty()) {
                docs.removeAll { it.id in existingIds }
                this.chunks.removeAll { it.docId in existingIds }
            }
        }
        val docId = nextDocId++
        val embedded = chunks.count { it.second != null }
        val doc = KnowledgeDocument(
            id = docId,
            title = title,
            sourceUrl = sourceUrl,
            docType = docType,
            totalChars = totalChars,
            chunkCount = chunks.size,
            embeddedCount = embedded,
            createdAtMs = System.currentTimeMillis(),
        )
        docs.add(doc)
        chunks.forEachIndexed { idx, (text, vec) ->
            this.chunks.add(
                KnowledgeChunkRowInternal(
                    id = nextChunkId++,
                    docId = docId,
                    docTitle = title,
                    sourceUrl = sourceUrl,
                    chunkIndex = idx,
                    content = text,
                    embedding = vec,
                )
            )
        }
        return doc
    }

    override fun deleteDocument(docId: Long): Boolean {
        val removed = docs.removeAll { it.id == docId }
        chunks.removeAll { it.docId == docId }
        return removed
    }

    override fun loadChunks(docId: Long?): List<KnowledgeChunkRowInternal> =
        if (docId == null) chunks.toList() else chunks.filter { it.docId == docId }

    override fun listLessons(): List<KnowledgeLesson> = lessons
        .sortedByDescending { it.createdAtMs }
        .map {
            KnowledgeLesson(
                id = it.id,
                triggerText = it.triggerText,
                ruleText = it.ruleText,
                source = it.source,
                usesCount = it.usesCount,
                hasEmbedding = it.embedding != null,
                createdAtMs = it.createdAtMs,
            )
        }

    override fun insertLesson(
        triggerText: String,
        ruleText: String,
        source: String,
        embedding: FloatArray?,
    ): KnowledgeLesson {
        val existingIdx = lessons.indexOfFirst {
            it.triggerText.equals(triggerText, ignoreCase = true) && it.ruleText.equals(ruleText, ignoreCase = true)
        }
        if (existingIdx >= 0) {
            val prev = lessons[existingIdx]
            val updated = prev.copy(embedding = embedding ?: prev.embedding, source = source)
            lessons[existingIdx] = updated
            return KnowledgeLesson(
                id = updated.id,
                triggerText = updated.triggerText,
                ruleText = updated.ruleText,
                source = updated.source,
                usesCount = updated.usesCount,
                hasEmbedding = updated.embedding != null,
                createdAtMs = updated.createdAtMs,
            )
        }
        val row = KnowledgeLessonRowInternal(
            id = nextLessonId++,
            triggerText = triggerText,
            ruleText = ruleText,
            source = source,
            usesCount = 0,
            createdAtMs = System.currentTimeMillis(),
            embedding = embedding,
        )
        lessons.add(row)
        return KnowledgeLesson(
            id = row.id,
            triggerText = row.triggerText,
            ruleText = row.ruleText,
            source = row.source,
            usesCount = row.usesCount,
            hasEmbedding = row.embedding != null,
            createdAtMs = row.createdAtMs,
        )
    }

    override fun incrementLessonUse(lessonId: Long) {
        val idx = lessons.indexOfFirst { it.id == lessonId }
        if (idx >= 0) {
            lessons[idx] = lessons[idx].copy(usesCount = lessons[idx].usesCount + 1)
        }
    }

    override fun deleteLesson(lessonId: Long): Boolean = lessons.removeAll { it.id == lessonId }

    override fun loadLessonsInternal(): List<KnowledgeLessonRowInternal> = lessons.toList()

    override fun listCustomSkills(): List<KnowledgeSkill> = customSkills.values.toList()

    override fun upsertCustomSkill(skill: KnowledgeSkill) {
        customSkills[skill.name] = skill
    }

    override fun deleteCustomSkill(name: String): Boolean = customSkills.remove(name) != null
}

class AndroidSqliteKnowledgeStorage(context: Context) :
    SQLiteOpenHelper(context, "edgebridge_knowledge.db", null, 1), KnowledgeStorage {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE documents (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                source_url TEXT NOT NULL DEFAULT '',
                doc_type TEXT NOT NULL DEFAULT 'note',
                total_chars INTEGER NOT NULL DEFAULT 0,
                chunk_count INTEGER NOT NULL DEFAULT 0,
                embedded_count INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE chunks (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                doc_id INTEGER NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
                chunk_index INTEGER NOT NULL,
                content TEXT NOT NULL,
                embedding_blob BLOB
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_chunks_doc ON chunks(doc_id)")
        db.execSQL(
            """
            CREATE TABLE lessons (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                trigger_text TEXT NOT NULL,
                rule_text TEXT NOT NULL,
                source TEXT NOT NULL DEFAULT 'agent',
                uses_count INTEGER NOT NULL DEFAULT 0,
                created_at_ms INTEGER NOT NULL,
                embedding_blob BLOB
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE skills (
                name TEXT PRIMARY KEY,
                summary TEXT NOT NULL,
                instructions TEXT NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun listDocuments(): List<KnowledgeDocument> {
        val db = readableDatabase
        val out = mutableListOf<KnowledgeDocument>()
        db.rawQuery(
            "SELECT id, title, source_url, doc_type, total_chars, chunk_count, embedded_count, created_at_ms FROM documents ORDER BY created_at_ms DESC",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                out.add(
                    KnowledgeDocument(
                        id = c.getLong(0),
                        title = c.getString(1),
                        sourceUrl = c.getString(2),
                        docType = c.getString(3),
                        totalChars = c.getInt(4),
                        chunkCount = c.getInt(5),
                        embeddedCount = c.getInt(6),
                        createdAtMs = c.getLong(7),
                    )
                )
            }
        }
        return out
    }

    override fun insertDocumentWithChunks(
        title: String,
        sourceUrl: String,
        docType: String,
        totalChars: Int,
        chunks: List<Pair<String, FloatArray?>>,
    ): KnowledgeDocument {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        val embeddedCount = chunks.count { it.second != null }
        db.beginTransaction()
        try {
            if (sourceUrl.isNotBlank()) {
                db.delete("documents", "source_url = ? AND title = ?", arrayOf(sourceUrl, title))
            }
            val docValues = ContentValues().apply {
                put("title", title)
                put("source_url", sourceUrl)
                put("doc_type", docType)
                put("total_chars", totalChars)
                put("chunk_count", chunks.size)
                put("embedded_count", embeddedCount)
                put("created_at_ms", now)
            }
            val docId = db.insertOrThrow("documents", null, docValues)
            chunks.forEachIndexed { idx, (text, vec) ->
                val cv = ContentValues().apply {
                    put("doc_id", docId)
                    put("chunk_index", idx)
                    put("content", text)
                    if (vec != null) {
                        put("embedding_blob", KnowledgeMath.encodeFloatArray(vec))
                    } else {
                        putNull("embedding_blob")
                    }
                }
                db.insertOrThrow("chunks", null, cv)
            }
            db.setTransactionSuccessful()
            return KnowledgeDocument(
                id = docId,
                title = title,
                sourceUrl = sourceUrl,
                docType = docType,
                totalChars = totalChars,
                chunkCount = chunks.size,
                embeddedCount = embeddedCount,
                createdAtMs = now,
            )
        } finally {
            db.endTransaction()
        }
    }

    override fun deleteDocument(docId: Long): Boolean {
        val deleted = writableDatabase.delete("documents", "id = ?", arrayOf(docId.toString()))
        return deleted > 0
    }

    override fun loadChunks(docId: Long?): List<KnowledgeChunkRowInternal> {
        val db = readableDatabase
        val out = mutableListOf<KnowledgeChunkRowInternal>()
        val sql = if (docId != null) {
            "SELECT c.id, c.doc_id, d.title, d.source_url, c.chunk_index, c.content, c.embedding_blob FROM chunks c JOIN documents d ON d.id = c.doc_id WHERE c.doc_id = ?"
        } else {
            "SELECT c.id, c.doc_id, d.title, d.source_url, c.chunk_index, c.content, c.embedding_blob FROM chunks c JOIN documents d ON d.id = c.doc_id"
        }
        val args = if (docId != null) arrayOf(docId.toString()) else null
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val blob = if (c.isNull(6)) null else c.getBlob(6)
                out.add(
                    KnowledgeChunkRowInternal(
                        id = c.getLong(0),
                        docId = c.getLong(1),
                        docTitle = c.getString(2),
                        sourceUrl = c.getString(3),
                        chunkIndex = c.getInt(4),
                        content = c.getString(5),
                        embedding = blob?.let(KnowledgeMath::decodeFloatArray),
                    )
                )
            }
        }
        return out
    }

    override fun listLessons(): List<KnowledgeLesson> = loadLessonsInternal()
        .sortedByDescending { it.createdAtMs }
        .map {
            KnowledgeLesson(
                id = it.id,
                triggerText = it.triggerText,
                ruleText = it.ruleText,
                source = it.source,
                usesCount = it.usesCount,
                hasEmbedding = it.embedding != null,
                createdAtMs = it.createdAtMs,
            )
        }

    override fun insertLesson(
        triggerText: String,
        ruleText: String,
        source: String,
        embedding: FloatArray?,
    ): KnowledgeLesson {
        val db = writableDatabase
        val now = System.currentTimeMillis()
        val existing = loadLessonsInternal().firstOrNull {
            it.triggerText.equals(triggerText, ignoreCase = true) && it.ruleText.equals(ruleText, ignoreCase = true)
        }
        if (existing != null) {
            val cv = ContentValues().apply {
                put("source", source)
                if (embedding != null) put("embedding_blob", KnowledgeMath.encodeFloatArray(embedding))
            }
            db.update("lessons", cv, "id = ?", arrayOf(existing.id.toString()))
            return KnowledgeLesson(
                id = existing.id,
                triggerText = existing.triggerText,
                ruleText = existing.ruleText,
                source = source,
                usesCount = existing.usesCount,
                hasEmbedding = embedding != null || existing.embedding != null,
                createdAtMs = existing.createdAtMs,
            )
        }
        val cv = ContentValues().apply {
            put("trigger_text", triggerText)
            put("rule_text", ruleText)
            put("source", source)
            put("uses_count", 0)
            put("created_at_ms", now)
            if (embedding != null) put("embedding_blob", KnowledgeMath.encodeFloatArray(embedding)) else putNull("embedding_blob")
        }
        val id = db.insertOrThrow("lessons", null, cv)
        return KnowledgeLesson(
            id = id,
            triggerText = triggerText,
            ruleText = ruleText,
            source = source,
            usesCount = 0,
            hasEmbedding = embedding != null,
            createdAtMs = now,
        )
    }

    override fun incrementLessonUse(lessonId: Long) {
        writableDatabase.execSQL("UPDATE lessons SET uses_count = uses_count + 1 WHERE id = ?", arrayOf(lessonId.toString()))
    }

    override fun deleteLesson(lessonId: Long): Boolean {
        return writableDatabase.delete("lessons", "id = ?", arrayOf(lessonId.toString())) > 0
    }

    override fun loadLessonsInternal(): List<KnowledgeLessonRowInternal> {
        val out = mutableListOf<KnowledgeLessonRowInternal>()
        readableDatabase.rawQuery(
            "SELECT id, trigger_text, rule_text, source, uses_count, created_at_ms, embedding_blob FROM lessons",
            null,
        ).use { c ->
            while (c.moveToNext()) {
                val blob = if (c.isNull(6)) null else c.getBlob(6)
                out.add(
                    KnowledgeLessonRowInternal(
                        id = c.getLong(0),
                        triggerText = c.getString(1),
                        ruleText = c.getString(2),
                        source = c.getString(3),
                        usesCount = c.getInt(4),
                        createdAtMs = c.getLong(5),
                        embedding = blob?.let(KnowledgeMath::decodeFloatArray),
                    )
                )
            }
        }
        return out
    }

    override fun listCustomSkills(): List<KnowledgeSkill> {
        val out = mutableListOf<KnowledgeSkill>()
        readableDatabase.rawQuery("SELECT name, summary, instructions, updated_at_ms FROM skills ORDER BY name ASC", null).use { c ->
            while (c.moveToNext()) {
                out.add(
                    KnowledgeSkill(
                        name = c.getString(0),
                        summary = c.getString(1),
                        instructions = c.getString(2),
                        isBuiltIn = false,
                        updatedAtMs = c.getLong(3),
                    )
                )
            }
        }
        return out
    }

    override fun upsertCustomSkill(skill: KnowledgeSkill) {
        val cv = ContentValues().apply {
            put("name", skill.name)
            put("summary", skill.summary)
            put("instructions", skill.instructions)
            put("updated_at_ms", skill.updatedAtMs)
        }
        writableDatabase.insertWithOnConflict("skills", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteCustomSkill(name: String): Boolean {
        return writableDatabase.delete("skills", "name = ?", arrayOf(name)) > 0
    }
}

/**
 * Local SQLite RAG, Agent Experience Lessons, and On-Demand Skills Registry powered by EmbeddingGemma.
 */
class KnowledgeRagStore(
    private val storage: KnowledgeStorage,
    private val coordinator: BackendCoordinator,
    private val modelsProvider: () -> List<RegisteredModel>,
) {
    constructor(
        context: Context,
        coordinator: BackendCoordinator,
        modelsProvider: () -> List<RegisteredModel>,
    ) : this(AndroidSqliteKnowledgeStorage(context), coordinator, modelsProvider)

    private val mutex = Mutex()

    private val _documents = MutableStateFlow<List<KnowledgeDocument>>(emptyList())
    val documents: StateFlow<List<KnowledgeDocument>> = _documents.asStateFlow()

    private val _lessons = MutableStateFlow<List<KnowledgeLesson>>(emptyList())
    val lessons: StateFlow<List<KnowledgeLesson>> = _lessons.asStateFlow()

    private val _skills = MutableStateFlow<List<KnowledgeSkill>>(BUILT_IN_SKILLS)
    val skills: StateFlow<List<KnowledgeSkill>> = _skills.asStateFlow()

    private val _stats = MutableStateFlow(KnowledgeStats())
    val stats: StateFlow<KnowledgeStats> = _stats.asStateFlow()

    suspend fun refreshFromDisk() = withContext(Dispatchers.IO) {
        mutex.withLock {
            refreshStateLocked()
        }
    }

    fun resolveEmbeddingModel(): RegisteredModel? {
        val loadedEmbId = coordinator.state.value.loadedEmbeddingModelId
        val models = modelsProvider()
        if (!loadedEmbId.isNullOrBlank()) {
            models.firstOrNull { it.id == loadedEmbId }?.let { return it }
        }
        return models.firstOrNull { it.capabilities.isEmbeddingModel }
    }

    suspend fun ingestDocument(
        title: String,
        sourceUrl: String = "",
        docType: String = "note",
        content: String,
    ): KnowledgeIngestResult = withContext(Dispatchers.IO) {
        val startedMs = System.currentTimeMillis()
        val pieces = KnowledgeMath.chunkText(content)
        val embModel = resolveEmbeddingModel()
        val paired = mutableListOf<Pair<String, FloatArray?>>()
        var vectorsComputed = 0

        if (pieces.isNotEmpty() && embModel != null) {
            for (batch in pieces.chunked(12)) {
                val vecs = runCatching {
                    coordinator.computeEmbeddings(embModel, batch, null).vectors
                }.getOrNull()
                if (vecs != null && vecs.size == batch.size) {
                    batch.forEachIndexed { idx, txt ->
                        paired.add(txt to vecs[idx].toFloatArray())
                        vectorsComputed++
                    }
                } else {
                    batch.forEach { paired.add(it to null) }
                }
            }
        } else {
            pieces.forEach { paired.add(it to null) }
        }

        val doc = mutex.withLock {
            val saved = storage.insertDocumentWithChunks(
                title = title.trim().ifBlank { "Untitled Document" },
                sourceUrl = sourceUrl.trim(),
                docType = docType.trim().ifBlank { "note" },
                totalChars = content.length,
                chunks = paired,
            )
            refreshStateLocked()
            saved
        }
        KnowledgeIngestResult(
            document = doc,
            chunksCreated = pieces.size,
            vectorsComputed = vectorsComputed,
            embeddingModelId = embModel?.id,
            durationMs = System.currentTimeMillis() - startedMs,
        )
    }

    suspend fun searchChunks(
        query: String,
        topK: Int = 5,
        docId: Long? = null,
    ): KnowledgeSearchResponse = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        val limit = topK.coerceIn(1, 15)
        val rows = mutex.withLock { storage.loadChunks(docId) }
        if (cleanQuery.isEmpty() || rows.isEmpty()) {
            return@withContext KnowledgeSearchResponse(cleanQuery, "empty", null, emptyList())
        }

        val embModel = resolveEmbeddingModel()
        val queryVec = if (embModel != null && rows.any { it.embedding != null }) {
            runCatching {
                coordinator.computeEmbeddings(embModel, listOf(cleanQuery), null).vectors.firstOrNull()?.toFloatArray()
            }.getOrNull()
        } else {
            null
        }

        val usedVector = queryVec != null
        val scored = rows.map { row ->
            val score = if (queryVec != null && row.embedding != null && row.embedding.size == queryVec.size) {
                KnowledgeMath.cosineSimilarity(queryVec, row.embedding)
            } else {
                KnowledgeMath.lexicalScore(cleanQuery, "${row.docTitle} ${row.content}")
            }
            KnowledgeSearchHit(
                chunkId = row.id,
                docId = row.docId,
                docTitle = row.docTitle,
                sourceUrl = row.sourceUrl,
                chunkIndex = row.chunkIndex,
                score = score,
                content = row.content,
            )
        }.filter { it.score > 0.05 }
            .sortedByDescending { it.score }
            .take(limit)

        KnowledgeSearchResponse(
            query = cleanQuery,
            searchMode = if (usedVector) "vector" else "lexical",
            embeddingModelId = if (usedVector) embModel?.id else null,
            hits = scored,
        )
    }

    suspend fun deleteDocument(docId: Long): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val ok = storage.deleteDocument(docId)
            refreshStateLocked()
            ok
        }
    }

    suspend fun saveLesson(
        triggerText: String,
        ruleText: String,
        source: String = "agent",
    ): KnowledgeLesson = withContext(Dispatchers.IO) {
        val cleanTrigger = triggerText.trim().take(240)
        val cleanRule = ruleText.trim().take(500)
        require(cleanRule.isNotEmpty()) { "ruleText must not be empty" }

        val embModel = resolveEmbeddingModel()
        val vec = if (embModel != null) {
            runCatching {
                coordinator.computeEmbeddings(embModel, listOf("$cleanTrigger\n$cleanRule"), null)
                    .vectors.firstOrNull()?.toFloatArray()
            }.getOrNull()
        } else {
            null
        }

        mutex.withLock {
            val saved = storage.insertLesson(
                triggerText = cleanTrigger.ifBlank { cleanRule.take(80) },
                ruleText = cleanRule,
                source = source.trim().ifBlank { "agent" },
                embedding = vec,
            )
            refreshStateLocked()
            saved
        }
    }

    suspend fun matchLessons(query: String, limit: Int = 2): List<KnowledgeLesson> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        val rows = mutex.withLock { storage.loadLessonsInternal() }
        if (cleanQuery.isEmpty() || rows.isEmpty()) return@withContext emptyList()

        val embModel = resolveEmbeddingModel()
        val queryVec = if (embModel != null && rows.any { it.embedding != null }) {
            runCatching {
                coordinator.computeEmbeddings(embModel, listOf(cleanQuery), null).vectors.firstOrNull()?.toFloatArray()
            }.getOrNull()
        } else {
            null
        }

        val matches = rows.map { row ->
            val score = if (queryVec != null && row.embedding != null && row.embedding.size == queryVec.size) {
                KnowledgeMath.cosineSimilarity(queryVec, row.embedding)
            } else {
                KnowledgeMath.lexicalScore(cleanQuery, "${row.triggerText} ${row.ruleText}")
            }
            val minThreshold = if (queryVec != null && row.embedding != null) 0.42 else 0.20
            Triple(row, score, minThreshold)
        }.filter { (_, score, threshold) -> score >= threshold }
            .sortedByDescending { it.second }
            .take(limit.coerceIn(1, 5))

        if (matches.isNotEmpty()) {
            mutex.withLock {
                matches.forEach { (row, _, _) -> storage.incrementLessonUse(row.id) }
                refreshStateLocked()
            }
        }

        matches.map { (row, _, _) ->
            KnowledgeLesson(
                id = row.id,
                triggerText = row.triggerText,
                ruleText = row.ruleText,
                source = row.source,
                usesCount = row.usesCount + 1,
                hasEmbedding = row.embedding != null,
                createdAtMs = row.createdAtMs,
            )
        }
    }

    suspend fun deleteLesson(lessonId: Long): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val ok = storage.deleteLesson(lessonId)
            refreshStateLocked()
            ok
        }
    }

    suspend fun saveSkill(name: String, summary: String, instructions: String): KnowledgeSkill =
        withContext(Dispatchers.IO) {
            val cleanName = name.trim().lowercase().replace(Regex("[^a-z0-9_-]+"), "_").trim('_')
            require(cleanName.isNotEmpty()) { "Skill name must contain letters or digits" }
            val skill = KnowledgeSkill(
                name = cleanName.take(48),
                summary = summary.trim().take(200),
                instructions = instructions.trim().take(2500),
                isBuiltIn = false,
                updatedAtMs = System.currentTimeMillis(),
            )
            mutex.withLock {
                storage.upsertCustomSkill(skill)
                refreshStateLocked()
            }
            skill
        }

    suspend fun deleteSkill(name: String): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val ok = storage.deleteCustomSkill(name)
            refreshStateLocked()
            ok
        }
    }

    fun getSkill(name: String): KnowledgeSkill? =
        _skills.value.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    private fun refreshStateLocked() {
        val docs = storage.listDocuments()
        val chunks = storage.loadChunks(null)
        val lessonsList = storage.listLessons()
        val mergedSkills = mergeSkills(storage.listCustomSkills())
        _documents.value = docs
        _lessons.value = lessonsList
        _skills.value = mergedSkills
        _stats.value = KnowledgeStats(
            documentsCount = docs.size,
            chunksCount = chunks.size,
            vectorizedChunksCount = chunks.count { it.embedding != null },
            lessonsCount = lessonsList.size,
            skillsCount = mergedSkills.size,
            activeEmbeddingModelId = resolveEmbeddingModel()?.id,
        )
    }

    private fun mergeSkills(custom: List<KnowledgeSkill>): List<KnowledgeSkill> {
        val map = linkedMapOf<String, KnowledgeSkill>()
        BUILT_IN_SKILLS.forEach { map[it.name] = it }
        custom.forEach { map[it.name] = it }
        return map.values.toList()
    }

    companion object {
        val BUILT_IN_SKILLS: List<KnowledgeSkill> = listOf(
            KnowledgeSkill(
                name = "youtube_transcript_rag",
                summary = "Полный анализ длинных YouTube-видео через расшифровку и SQLite RAG",
                instructions = """
                    1. Для видео на YouTube вызови `browser_get_transcript`: на мобильном m.youtube.com инструмент сам переключит вкладку в ПК-версию (`app=desktop`) и раскроет панель расшифровки.
                    2. Длинный транскрипт (>6000 симв.) автоматически индексируется в локальную базу EdgeBridge SQLite RAG — не пытайся вывести весь текст в чат.
                    3. Для поиска конкретных тем, цитат и аргументов по всему часовому видео вызывай `rag_search(query=...)` вместо повторного чтения начала с `offset=0`.
                    4. Если пользователь просит файл — сохраняй конспект или транскрипт в Загрузки через `browser_save_file` / `save_to_downloads`.
                """.trimIndent(),
                isBuiltIn = true,
            ),
            KnowledgeSkill(
                name = "save_report_downloads",
                summary = "Сохранение транскриптов, таблиц и конспектов в папку Download/EdgeBridgeAI",
                instructions = """
                    1. Подготовь структурированный Markdown-файл с заголовком `# Тема`, ключевыми выводами и фактами.
                    2. Используй `save_to_downloads(filename=..., content=...)` (или `browser_save_file` в браузерном плагине).
                    3. Укажи пользователю точное имя сохранённого файла из результата инструмента.
                """.trimIndent(),
                isBuiltIn = true,
            ),
            KnowledgeSkill(
                name = "learn_from_experience",
                summary = "Запоминание рабочих правил, селекторов сайтов и поправок пользователя",
                instructions = """
                    1. Когда пользователь поправил твой подход или ты нашёл рабочий приём для сложного сайта/задачи, сохрани короткое правило через `rag_save_lesson(trigger=..., rule=...)`.
                    2. Пиши в `trigger` ключевые слова ситуации (например, "YouTube расшифровка" или "экспорт таблицы"), а в `rule` — 1–2 конкретных действия.
                    3. На будущих запросах подходящие уроки автоматически подтянутся по векторному поиску.
                """.trimIndent(),
                isBuiltIn = true,
            ),
            KnowledgeSkill(
                name = "web_fact_check",
                summary = "Поиск свежих данных и проверка фактов в интернете через DuckDuckGo Lite / RSS",
                instructions = """
                    1. Используй `fetch_webpage("https://lite.duckduckgo.com/lite/?q=...")` или Google News RSS.
                    2. Открывай 1–2 лучших результата напрямую по найденной ссылке, не выдумывая цифры и даты.
                    3. Если на странице нужен интерактив (вход, клик, прокрутка), используй инструменты браузера.
                """.trimIndent(),
                isBuiltIn = true,
            ),
        )
    }
}
