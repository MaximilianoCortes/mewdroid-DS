package ch.plum.mewgenics.steam

import android.content.Context
import android.util.Log
import `in`.dragonbra.javasteam.types.KeyValue
import java.io.ByteArrayInputStream
import java.io.File

data class AchievementDef(
    val apiName: String,
    val statId: Int,
    val bitIndex: Int,
    val displayName: String,
    val description: String,
    val hidden: Boolean,
    val progressStat: String = "",
    val progressMin: Int = 0,
    val progressMax: Int = 0,
    val icon: String = "",
    val iconGray: String = ""
)

data class StatDef(
    val apiName: String,
    val statId: Int,
    val isFloat: Boolean,
    val defaultInt: Int,
    val defaultFloat: Float
)

/**
 * Parses Steam's binary VDF `UserGameStatsSchema_686060.bin` into achievement bitmask coordinates
 * (`statId`, `bitIndex`) and typed stats. Unknown achievements (e.g., from a Beta build not yet
 * present in the published Steam schema) are excluded from `achievementsByName` so they are never
 * written into Steam's bitmasks.
 */
class SteamStatsSchema(
    val achievementsByName: Map<String, AchievementDef>,
    val achievementsByStatId: Map<Int, List<AchievementDef>>,
    val statsByName: Map<String, StatDef>,
    val statsById: Map<Int, StatDef>
) {
    val isEmpty: Boolean
        get() = achievementsByName.isEmpty() && statsByName.isEmpty()

    companion object {
        private const val TAG = "MewSteamSchema"
        private const val SCHEMA_FILENAME = "UserGameStatsSchema_${SteamSessionStore.APP_ID}.bin"

        val EMPTY = SteamStatsSchema(emptyMap(), emptyMap(), emptyMap(), emptyMap())

        fun schemaFile(ctx: Context): File = File(SteamSessionStore.steamDir(ctx), SCHEMA_FILENAME)

        fun saveRaw(ctx: Context, rawBytes: ByteArray) {
            if (rawBytes.isEmpty()) return
            try {
                val dst = schemaFile(ctx)
                val tmp = File(dst.parentFile, "$SCHEMA_FILENAME.tmp")
                tmp.writeBytes(rawBytes)
                if (!tmp.renameTo(dst)) {
                    dst.delete()
                    tmp.renameTo(dst)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed saving schema cache: ${e.message}")
            }
        }

        fun loadCached(ctx: Context): SteamStatsSchema {
            val f = schemaFile(ctx)
            if (!f.isFile || f.length() == 0L) return EMPTY
            return try {
                parseBinary(f.readBytes())
            } catch (e: Exception) {
                Log.w(TAG, "Failed loading cached schema: ${e.message}")
                EMPTY
            }
        }

        fun parseBinary(rawBytes: ByteArray): SteamStatsSchema {
            if (rawBytes.isEmpty()) return EMPTY
            val kv = KeyValue()
            val ok = try {
                kv.tryReadAsBinary(ByteArrayInputStream(rawBytes))
            } catch (e: Exception) {
                Log.w(TAG, "Binary VDF parse error: ${e.message}")
                false
            }
            if (ok) {
                val parsed = parseKeyValue(kv)
                if (parsed.achievementsByName.isNotEmpty() || parsed.statsByName.isNotEmpty()) {
                    return parsed
                }
            }
            // Fallback direct binary KeyValues walker (handles Steam binary VDF quirks that KeyValue.tryReadAsBinary may reject)
            return parseBinaryDirect(rawBytes)
        }

        private fun preferredSteamLangs(): List<String> {
            val lang = java.util.Locale.getDefault().language.lowercase(java.util.Locale.ROOT)
            return when (lang) {
                "es" -> listOf("latam", "spanish", "english")
                "de" -> listOf("german", "english")
                "fr" -> listOf("french", "english")
                "it" -> listOf("italian", "english")
                "pt" -> listOf("brazilian", "portuguese", "english")
                "ru" -> listOf("russian", "english")
                else -> listOf("english")
            }
        }

        /** Direct binary KeyValues walker matching Steam's UserGameStatsSchema binary format. */
        private fun parseBinaryDirect(raw: ByteArray): SteamStatsSchema {
            val achByName = LinkedHashMap<String, AchievementDef>()
            val achByStat = LinkedHashMap<Int, MutableList<AchievementDef>>()
            val stByName = LinkedHashMap<String, StatDef>()
            val stById = LinkedHashMap<Int, StatDef>()
            val langs = preferredSteamLangs()

            var pos = 0
            fun readCString(): String? {
                val start = pos
                while (pos < raw.size && raw[pos].toInt() != 0) pos++
                if (pos >= raw.size) return null
                val s = String(raw, start, pos - start, Charsets.UTF_8)
                pos++
                return s
            }
            fun readI32(): Int {
                if (pos + 4 > raw.size) return 0
                val v = (raw[pos].toInt() and 0xff) or
                    ((raw[pos + 1].toInt() and 0xff) shl 8) or
                    ((raw[pos + 2].toInt() and 0xff) shl 16) or
                    ((raw[pos + 3].toInt() and 0xff) shl 24)
                pos += 4
                return v
            }
            fun skipNode(depth: Int) {
                if (depth > 16) { pos = raw.size; return }
                while (pos < raw.size) {
                    val t = raw[pos++].toInt() and 0xff
                    if (t == 8) break
                    if (readCString() == null) { pos = raw.size; break }
                    when (t) {
                        0 -> skipNode(depth + 1)
                        1 -> if (readCString() == null) { pos = raw.size; break }
                        2, 3, 4, 6 -> pos += 4
                        7, 10 -> pos += 8
                        else -> { pos = raw.size; break }
                    }
                }
            }
            fun readLangMap(): Map<String, String> {
                val out = LinkedHashMap<String, String>()
                while (pos < raw.size) {
                    val t = raw[pos++].toInt() and 0xff
                    if (t == 8) break
                    val k = readCString() ?: break
                    when (t) {
                        0 -> { skipNode(1) }
                        1 -> {
                            val v = readCString() ?: break
                            out[k.lowercase(java.util.Locale.ROOT)] = v
                        }
                        2, 3, 4, 6 -> pos += 4
                        7, 10 -> pos += 8
                        else -> return out
                    }
                }
                return out
            }
            fun pickMap(m: Map<String, String>): String? {
                for (l in langs) {
                    val v = m[l]
                    if (!v.isNullOrEmpty()) return v
                }
                return m.values.firstOrNull { it.isNotEmpty() }
            }
            fun readBit(statId: Int, bitIdx: Int) {
                var apiName = ""
                var dispName = ""
                var dispDesc = ""
                var hidden = false
                var icon = ""
                var iconGray = ""
                var progStat = ""
                var progMin = 0
                var progMax = 0
                while (pos < raw.size) {
                    val t = raw[pos++].toInt() and 0xff
                    if (t == 8) break
                    val k = readCString() ?: break
                    val kl = k.lowercase(java.util.Locale.ROOT)
                    when (t) {
                        0 -> if (kl == "display") {
                            while (pos < raw.size) {
                                val dt = raw[pos++].toInt() and 0xff
                                if (dt == 8) break
                                val dk = readCString() ?: break
                                val dkl = dk.lowercase(java.util.Locale.ROOT)
                                when (dt) {
                                    0 -> when (dkl) {
                                        "name" -> dispName = pickMap(readLangMap()) ?: dispName
                                        "desc" -> dispDesc = pickMap(readLangMap()) ?: dispDesc
                                        else -> skipNode(1)
                                    }
                                    1 -> {
                                        val v = readCString() ?: break
                                        when (dkl) {
                                            "name" -> if (dispName.isEmpty()) dispName = v
                                            "desc" -> if (dispDesc.isEmpty()) dispDesc = v
                                            "hidden" -> hidden = v != "0" && v.isNotEmpty()
                                            "icon" -> icon = v.trim()
                                            "icon_gray" -> iconGray = v.trim()
                                        }
                                    }
                                    2, 3, 4, 6 -> {
                                        val iv = readI32()
                                        if (dkl == "hidden") hidden = iv != 0
                                    }
                                    7, 10 -> pos += 8
                                    else -> { pos = raw.size; break }
                                }
                            }
                        } else if (kl == "progress") {
                            while (pos < raw.size) {
                                val pt = raw[pos++].toInt() and 0xff
                                if (pt == 8) break
                                val pk = readCString() ?: break
                                val pkl = pk.lowercase(java.util.Locale.ROOT)
                                when (pt) {
                                    0 -> if (pkl == "value") {
                                        var op = ""
                                        var operand1 = ""
                                        while (pos < raw.size) {
                                            val vt = raw[pos++].toInt() and 0xff
                                            if (vt == 8) break
                                            val vk = readCString() ?: break
                                            val vkl = vk.lowercase(java.util.Locale.ROOT)
                                            when (vt) {
                                                0 -> skipNode(1)
                                                1 -> {
                                                    val vv = readCString() ?: break
                                                    if (vkl == "operation") op = vv.trim().lowercase(java.util.Locale.ROOT)
                                                    else if (vkl == "operand1") operand1 = vv.trim()
                                                }
                                                2, 3, 4, 6 -> pos += 4
                                                7, 10 -> pos += 8
                                                else -> { pos = raw.size; break }
                                            }
                                        }
                                        if (operand1.isNotEmpty() && (op.isEmpty() || op == "statvalue")) {
                                            progStat = operand1
                                        }
                                    } else skipNode(1)
                                    1 -> {
                                        val pv = readCString() ?: break
                                        if (pkl == "min_val") progMin = pv.trim().toDoubleOrNull()?.toInt() ?: progMin
                                        else if (pkl == "max_val") progMax = pv.trim().toDoubleOrNull()?.toInt() ?: progMax
                                    }
                                    2 -> {
                                        val iv = readI32()
                                        if (pkl == "min_val") progMin = iv
                                        else if (pkl == "max_val") progMax = iv
                                    }
                                    3 -> {
                                        val fv = java.lang.Float.intBitsToFloat(readI32()).toInt()
                                        if (pkl == "min_val") progMin = fv
                                        else if (pkl == "max_val") progMax = fv
                                    }
                                    4, 6 -> pos += 4
                                    7, 10 -> pos += 8
                                    else -> { pos = raw.size; break }
                                }
                            }
                        } else skipNode(1)
                        1 -> {
                            val v = readCString() ?: break
                            if (kl == "name") apiName = v.trim()
                        }
                        2, 3, 4, 6 -> pos += 4
                        7, 10 -> pos += 8
                        else -> { pos = raw.size; break }
                    }
                }
                if (apiName.isNotEmpty() && bitIdx in 0..31) {
                    val def = AchievementDef(
                        apiName = apiName,
                        statId = statId,
                        bitIndex = bitIdx,
                        displayName = dispName.ifEmpty { apiName },
                        description = dispDesc,
                        hidden = hidden,
                        progressStat = progStat,
                        progressMin = progMin,
                        progressMax = progMax,
                        icon = icon,
                        iconGray = iconGray
                    )
                    achByName[apiName] = def
                    achByStat.getOrPut(statId) { mutableListOf() } += def
                }
            }
            fun readStat(statId: Int) {
                var apiName = ""
                var typeInt = -1
                var hasBits = false
                var defInt = 0
                var defFloat = 0f
                while (pos < raw.size) {
                    val t = raw[pos++].toInt() and 0xff
                    if (t == 8) break
                    val k = readCString() ?: break
                    val kl = k.lowercase(java.util.Locale.ROOT)
                    when (t) {
                        0 -> if (kl == "bits") {
                            hasBits = true
                            while (pos < raw.size) {
                                val bt = raw[pos++].toInt() and 0xff
                                if (bt == 8) break
                                val bk = readCString() ?: break
                                val bIdx = bk.toIntOrNull()
                                if (bt == 0 && bIdx != null) readBit(statId, bIdx)
                                else if (bt == 0) skipNode(1)
                                else if (bt == 1) readCString()
                                else if (bt == 2 || bt == 3 || bt == 4 || bt == 6) pos += 4
                                else if (bt == 7 || bt == 10) pos += 8
                                else { pos = raw.size; break }
                            }
                        } else skipNode(1)
                        1 -> {
                            val v = readCString() ?: break
                            when (kl) {
                                "name" -> apiName = v.trim()
                                "type" -> typeInt = v.trim().toIntOrNull() ?: if (v.equals("BITS", true)) 4 else if (v.equals("FLOAT", true)) 2 else typeInt
                                "default" -> {
                                    defInt = v.toIntOrNull() ?: 0
                                    defFloat = v.toFloatOrNull() ?: 0f
                                }
                            }
                        }
                        2 -> {
                            val iv = readI32()
                            if (kl == "type") typeInt = iv
                            else if (kl == "default") defInt = iv
                        }
                        3 -> {
                            val iv = readI32()
                            if (kl == "default") defFloat = java.lang.Float.intBitsToFloat(iv)
                        }
                        4, 6 -> pos += 4
                        7, 10 -> pos += 8
                        else -> { pos = raw.size; break }
                    }
                }
                if (!hasBits && typeInt != 4 && apiName.isNotEmpty()) {
                    val isFloat = typeInt == 2 || typeInt == 3
                    val def = StatDef(apiName, statId, isFloat, if (isFloat) 0 else defInt, if (isFloat) defFloat else 0f)
                    stByName[apiName] = def
                    stById[statId] = def
                }
            }
            fun walkTop(depth: Int) {
                if (depth > 4) { skipNode(depth); return }
                while (pos < raw.size) {
                    val t = raw[pos++].toInt() and 0xff
                    if (t == 8) break
                    val k = readCString() ?: break
                    if (t == 0) {
                        if (k.equals("stats", ignoreCase = true)) {
                            while (pos < raw.size) {
                                val st = raw[pos++].toInt() and 0xff
                                if (st == 8) break
                                val sk = readCString() ?: break
                                val sId = sk.toIntOrNull()
                                if (st == 0 && sId != null) readStat(sId)
                                else if (st == 0) skipNode(1)
                                else if (st == 1) readCString()
                                else if (st == 2 || st == 3 || st == 4 || st == 6) pos += 4
                                else if (st == 7 || st == 10) pos += 8
                                else { pos = raw.size; break }
                            }
                        } else {
                            walkTop(depth + 1)
                        }
                    } else if (t == 1) readCString()
                    else if (t == 2 || t == 3 || t == 4 || t == 6) pos += 4
                    else if (t == 7 || t == 10) pos += 8
                    else break
                }
            }
            try {
                walkTop(0)
            } catch (e: Exception) {
                Log.w(TAG, "Direct binary VDF fallback error: ${e.message}")
            }
            Log.i(TAG, "Direct binary VDF parsed: ${achByName.size} achievements across ${achByStat.size} bitfields, ${stByName.size} stats")
            return SteamStatsSchema(achByName, achByStat, stByName, stById)
        }

        fun parseKeyValue(root: KeyValue?): SteamStatsSchema {
            if (root == null || root === KeyValue.INVALID) return EMPTY

            // Steam binary schema may have "stats" directly under root or under "<appId>"
            val statsNode = findChildIgnoreCase(root, "stats")
                ?: root.children.firstNotNullOfOrNull { findChildIgnoreCase(it, "stats") }
                ?: return EMPTY

            val achByName = LinkedHashMap<String, AchievementDef>()
            val achByStat = LinkedHashMap<Int, MutableList<AchievementDef>>()
            val stByName = LinkedHashMap<String, StatDef>()
            val stById = LinkedHashMap<Int, StatDef>()

            for (entry in statsNode.children) {
                val statId = entry.name?.toIntOrNull() ?: continue
                val typeNode = findChildIgnoreCase(entry, "type")
                val typeStr = typeNode?.value?.trim()?.uppercase() ?: ""
                val typeInt = typeStr.toIntOrNull()

                val isBits = typeInt == 4 || typeStr == "BITS" || typeStr == "ACHIEVEMENTS" ||
                    findChildIgnoreCase(entry, "bits") != null

                if (isBits) {
                    val bitsNode = findChildIgnoreCase(entry, "bits") ?: continue
                    val list = achByStat.getOrPut(statId) { mutableListOf() }
                    for (bitEntry in bitsNode.children) {
                        val bitIdx = bitEntry.name?.toIntOrNull() ?: continue
                        if (bitIdx !in 0..31) continue
                        val apiName = findChildIgnoreCase(bitEntry, "name")?.value?.trim()
                        if (apiName.isNullOrEmpty()) continue

                        val display = findChildIgnoreCase(bitEntry, "display")
                        val dispNameNode = display?.let { findChildIgnoreCase(it, "name") }
                        val dispDescNode = display?.let { findChildIgnoreCase(it, "desc") }
                        val dispName = pickLocalized(dispNameNode) ?: apiName
                        val dispDesc = pickLocalized(dispDescNode) ?: ""
                        val hidden = (display?.let { findChildIgnoreCase(it, "hidden")?.asInteger(0) } ?: 0) != 0
                        val icon = display?.let { findChildIgnoreCase(it, "icon")?.value?.trim() } ?: ""
                        val iconGray = display?.let { findChildIgnoreCase(it, "icon_gray")?.value?.trim() } ?: ""

                        val progressNode = findChildIgnoreCase(bitEntry, "progress")
                        val progMin = progressNode?.let { findChildIgnoreCase(it, "min_val")?.value?.trim()?.toDoubleOrNull()?.toInt() } ?: 0
                        val progMax = progressNode?.let { findChildIgnoreCase(it, "max_val")?.value?.trim()?.toDoubleOrNull()?.toInt() } ?: 0
                        val valNode = progressNode?.let { findChildIgnoreCase(it, "value") }
                        val progOp = valNode?.let { findChildIgnoreCase(it, "operation")?.value?.trim()?.lowercase(java.util.Locale.ROOT) } ?: ""
                        val progOp1 = valNode?.let { findChildIgnoreCase(it, "operand1")?.value?.trim() } ?: ""
                        val progStat = if (progOp1.isNotEmpty() && (progOp.isEmpty() || progOp == "statvalue")) progOp1 else ""

                        val def = AchievementDef(
                            apiName = apiName,
                            statId = statId,
                            bitIndex = bitIdx,
                            displayName = dispName,
                            description = dispDesc,
                            hidden = hidden,
                            progressStat = progStat,
                            progressMin = progMin,
                            progressMax = progMax,
                            icon = icon,
                            iconGray = iconGray
                        )
                        achByName[apiName] = def
                        list += def
                    }
                } else {
                    val apiName = findChildIgnoreCase(entry, "name")?.value?.trim()
                    if (apiName.isNullOrEmpty()) continue
                    val isFloat = typeInt == 2 || typeInt == 3 || typeStr == "FLOAT" || typeStr == "AVGRATE"
                    val defNode = findChildIgnoreCase(entry, "default")
                    val def = StatDef(
                        apiName = apiName,
                        statId = statId,
                        isFloat = isFloat,
                        defaultInt = if (isFloat) 0 else (defNode?.asInteger(0) ?: 0),
                        defaultFloat = if (isFloat) (defNode?.asFloat(0f) ?: 0f) else 0f
                    )
                    stByName[apiName] = def
                    stById[statId] = def
                }
            }

            Log.i(TAG, "Parsed schema: ${achByName.size} achievements across ${achByStat.size} bitfields, ${stByName.size} stats")
            return SteamStatsSchema(achByName, achByStat, stByName, stById)
        }

        private fun findChildIgnoreCase(parent: KeyValue, key: String): KeyValue? {
            for (c in parent.children) {
                if (c.name != null && c.name.equals(key, ignoreCase = true)) return c
            }
            return null
        }

        private fun pickLocalized(node: KeyValue?): String? {
            if (node == null) return null
            if (!node.value.isNullOrEmpty()) return node.value
            for (lang in preferredSteamLangs()) {
                val v = findChildIgnoreCase(node, lang)?.value
                if (!v.isNullOrEmpty()) return v
            }
            return node.children.firstOrNull { !it.value.isNullOrEmpty() }?.value
        }
    }
}
