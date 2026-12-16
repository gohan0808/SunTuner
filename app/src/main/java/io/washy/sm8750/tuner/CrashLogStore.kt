package io.washy.sm8750.tuner

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

internal data class CrashLogHistory(
    val clearedAt: Long = 0,
    val entries: List<CrashEntry> = emptyList(),
    val clearedKernelIds: List<String> = emptyList(),
) {
    fun withScan(scan: CrashScan): CrashLogHistory {
        val alreadyCleared = scan.entries.filter { entry ->
            entry.time <= clearedAt || (entry.bootId != null && scan.bootStartedAt <= clearedAt)
        }
        val suppressed = suppressKernelLogs(alreadyCleared)
        val imported = scan.entries.filter { it !in alreadyCleared && it.id !in suppressed }
        val merged = imported.map { entry ->
            val previous = entries.firstOrNull { it.matches(entry) }
            when {
                previous == null -> entry
                entry.kind == CrashKind.UNKNOWN && previous.kind != CrashKind.UNKNOWN ->
                    previous.copy(
                        id = entry.id,
                        bootId = entry.bootId ?: previous.bootId,
                        evidence = (entry.evidence + previous.evidence).distinctBy { it.label },
                    )
                else -> entry.copy(
                    bootId = entry.bootId ?: previous.bootId,
                    thread = entry.thread ?: previous.thread,
                    frame = entry.frame ?: previous.frame,
                    cpu = entry.cpu ?: previous.cpu,
                    detail = entry.detail ?: previous.detail,
                    evidence = (entry.evidence + previous.evidence).distinctBy { it.label },
                )
            }
        }
        val currentBootHasCrash = scan.bootId != null && scan.entries.any { it.bootId == scan.bootId }
        val retained = entries.filterNot { previous ->
            imported.any { previous.matches(it) } ||
                (scan.bootId != null && !currentBootHasCrash &&
                    previous.id == "$BOOT_LOG_ID_PREFIX${scan.bootId}")
        }
        return copy(
            entries = (merged + retained).sortedByDescending { it.time }.take(CRASH_LOG_LIMIT),
            clearedKernelIds = suppressed,
        )
    }

    private fun suppressKernelLogs(logs: List<CrashEntry>): List<String> =
        (logs.map { it.id }.filter { it.startsWith(KERNEL_LOG_ID_PREFIX) } + clearedKernelIds)
            .distinct().take(CRASH_LOG_LIMIT)

    private fun CrashEntry.matches(other: CrashEntry): Boolean =
        id == other.id || (bootId != null && bootId == other.bootId)
}

internal fun parseCrashLogHistory(raw: String): CrashLogHistory {
    val json = JSONObject(raw)
    val rows = json.optJSONArray("entries") ?: JSONArray()
    val entries = buildList {
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val id = row.optString("id", "").ifBlank { continue }
            val time = row.optLong("time", -1L)
            if (time < 0L) continue
            val kind = runCatching { CrashKind.valueOf(row.optString("kind", "")) }.getOrDefault(CrashKind.UNKNOWN)
            val source = row.optString("source", "")
            val evidence = buildList {
                val records = row.optJSONArray("evidence")
                if (records != null) {
                    for (i in 0 until records.length()) {
                        val record = records.optJSONObject(i) ?: continue
                        val argsArr = record.optJSONArray("deleteArgs")
                        val deleteArgs = if (argsArr != null) {
                            List(argsArr.length()) { argsArr.optString(it, "") }.filter { it.isNotEmpty() }
                        } else emptyList()
                        add(CrashEvidence(record.optString("label", ""), record.optString("text", ""), deleteArgs))
                    }
                }
            }
            add(
                CrashEntry(
                    id = id,
                    time = time,
                    kind = kind,
                    source = source,
                    thread = if (row.isNull("thread")) null else row.optString("thread").ifBlank { null },
                    frame = if (row.isNull("frame")) null else row.optString("frame").ifBlank { null },
                    cpu = if (row.has("cpu") && !row.isNull("cpu")) row.optInt("cpu") else null,
                    detail = if (row.isNull("detail")) null else row.optString("detail").ifBlank { null },
                    bootId = if (row.isNull("bootId")) null else row.optString("bootId").ifBlank { null },
                    evidence = evidence,
                ),
            )
        }
    }
    val clearedArr = json.optJSONArray("clearedKernelIds")
    val cleared = if (clearedArr != null) {
        List(clearedArr.length()) { clearedArr.optString(it, "") }.filter { it.isNotEmpty() }
    } else emptyList()
    return CrashLogHistory(json.optLong("clearedAt", 0L), entries, cleared)
}

internal class CrashLogStore(context: Context) {
    private val file = AtomicFile(File(context.filesDir, "crash-log-history.json"))

    fun read(): CrashLogHistory {
        val raw = try {
            file.readFully().decodeToString()
        } catch (_: FileNotFoundException) {
            return CrashLogHistory()
        } catch (_: IOException) {
            runCatching { file.delete() }
            return CrashLogHistory()
        }
        return try {
            parseCrashLogHistory(raw)
        } catch (_: JSONException) {
            runCatching { file.delete() }
            CrashLogHistory()
        } catch (_: IllegalArgumentException) {
            runCatching { file.delete() }
            CrashLogHistory()
        }
    }

    fun write(history: CrashLogHistory) {
        val rows = JSONArray()
        for (entry in history.entries) {
            rows.put(
                JSONObject().put("id", entry.id).put("time", entry.time)
                    .put("kind", entry.kind.name).put("source", entry.source)
                    .put("thread", entry.thread).put("frame", entry.frame).put("cpu", entry.cpu)
                    .put("detail", entry.detail).put("bootId", entry.bootId)
                    .put("evidence", JSONArray().apply {
                        for (record in entry.evidence) {
                            put(JSONObject().put("label", record.label).put("text", record.text)
                                .put("deleteArgs", JSONArray(record.deleteArgs)))
                        }
                    }),
            )
        }
        val data = JSONObject().put("clearedAt", history.clearedAt).put("entries", rows)
            .put("clearedKernelIds", JSONArray(history.clearedKernelIds))
        val output = file.startWrite()
        try {
            output.write(data.toString().encodeToByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }
}
