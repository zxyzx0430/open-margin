package com.qingheng.app.backup

import com.qingheng.app.data.tag.TagBackupEntry
import com.qingheng.app.data.tag.TagNames
import com.qingheng.app.data.tag.TransactionTagBackupEntry
import org.json.JSONArray
import org.json.JSONObject

/**
 * Encodes the tag catalog and transaction-tag links inside a full backup.
 *
 * The archive is the only place a tag link can survive a reinstall: tags live
 * in their own tables, so the transaction records alone cannot reconstruct
 * them. Entries are optional so a backup written before tags existed restores
 * without touching the local catalog.
 */
internal object BackupTagRecords {

    fun encode(
        tags: List<TagBackupEntry>,
        links: List<TransactionTagBackupEntry>,
    ): ByteArray {
        val tagsJson = JSONArray()
        tags.sortedWith(compareBy({ it.name.lowercase() }, { it.id })).forEach { tag ->
            tagsJson.put(
                JSONObject().apply {
                    put("id", tag.id)
                    put("name", tag.name)
                    tag.colorArgb?.let { put("colorArgb", it) }
                    put("createdAtMs", tag.createdAtMs)
                    put("updatedAtMs", tag.updatedAtMs)
                },
            )
        }
        val linksJson = JSONArray()
        links.sortedWith(compareBy({ it.transactionId }, { it.tagId })).forEach { link ->
            linksJson.put(
                JSONObject().apply {
                    put("transactionId", link.transactionId)
                    put("tagId", link.tagId)
                },
            )
        }
        return JSONObject().apply {
            put("tags", tagsJson)
            put("transactionTags", linksJson)
        }.toString(2).toByteArray(Charsets.UTF_8)
    }

    fun decode(bytes: ByteArray): Pair<List<TagBackupEntry>, List<TransactionTagBackupEntry>> {
        val root = runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }
            .getOrElse { throw IllegalArgumentException("无法解析备份标签文件") }
        val tagsJson = root.optJSONArray("tags") ?: JSONArray()
        require(tagsJson.length() <= MAX_TAGS) { "备份标签数量超过限制" }
        val tags = buildList {
            val seenNames = mutableSetOf<String>()
            for (index in 0 until tagsJson.length()) {
                val obj = tagsJson.optJSONObject(index) ?: continue
                val id = obj.optLong("id", 0L)
                val name = runCatching { TagNames.normalizeName(obj.optString("name")) }
                    .getOrNull() ?: continue
                if (id <= 0L) continue
                if (!seenNames.add(name.lowercase())) continue
                add(
                    TagBackupEntry(
                        id = id,
                        name = name,
                        colorArgb = if (obj.isNull("colorArgb")) null else obj.optLong("colorArgb"),
                        createdAtMs = obj.optLong("createdAtMs", 0L),
                        updatedAtMs = obj.optLong("updatedAtMs", 0L),
                    ),
                )
            }
        }
        val knownTagIds = tags.mapTo(HashSet()) { it.id }
        val linksJson = root.optJSONArray("transactionTags") ?: JSONArray()
        require(linksJson.length() <= MAX_LINKS) { "备份标签关联数量超过限制" }
        val links = buildList {
            val seen = mutableSetOf<Pair<Long, Long>>()
            for (index in 0 until linksJson.length()) {
                val obj = linksJson.optJSONObject(index) ?: continue
                val transactionId = obj.optLong("transactionId", 0L)
                val tagId = obj.optLong("tagId", 0L)
                if (transactionId <= 0L || tagId !in knownTagIds) continue
                if (!seen.add(transactionId to tagId)) continue
                add(TransactionTagBackupEntry(transactionId = transactionId, tagId = tagId))
            }
        }
        return tags to links
    }

    private const val MAX_TAGS = 10_000
    private const val MAX_LINKS = 500_000
}
