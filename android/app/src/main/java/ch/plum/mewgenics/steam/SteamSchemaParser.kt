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
    val hidden: Boolean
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
            if (!ok) return EMPTY
            return parseKeyValue(kv)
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

                        val def = AchievementDef(
                            apiName = apiName,
                            statId = statId,
                            bitIndex = bitIdx,
                            displayName = dispName,
                            description = dispDesc,
                            hidden = hidden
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
            val eng = findChildIgnoreCase(node, "english")?.value
            if (!eng.isNullOrEmpty()) return eng
            return node.children.firstOrNull { !it.value.isNullOrEmpty() }?.value
        }
    }
}
