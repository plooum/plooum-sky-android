// Rocket launches from Launch Library 2 (The Space Devs), normalised like the Plooum website's backend
// (backend/plooum/sky.py, normalize_launch): the app keeps only these fields, never the raw response.
package fr.plooum.sky.launches

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

@Serializable
data class Mission(
    val name: String? = null,
    val orbit: String? = null,
    val description: String? = null,
)

@Serializable
data class Launch(
    val id: String? = null,
    val name: String? = null,
    /** UTC, ISO 8601. */
    val net: String? = null,
    /** second, minute, hour, day, month… */
    @SerialName("net_precision") val netPrecision: String? = null,
    @SerialName("window_start") val windowStart: String? = null,
    @SerialName("window_end") val windowEnd: String? = null,
    /** go, tbc, tbd, hold, in_flight, success, failure, partial_failure. */
    val status: String = "tbd",
    val rocket: String? = null,
    val provider: String? = null,
    val pad: String? = null,
    val location: String? = null,
    val country: String? = null,
    val mission: Mission = Mission(),
    val image: String? = null,
    val webcast: String? = null,
    val url: String? = null,
)

/** What the app keeps between two fetches. */
@Serializable
data class LaunchCache(
    /** UTC, ISO 8601; null until a fetch succeeded. */
    @SerialName("fetched_at") val fetchedAt: String? = null,
    val upcoming: List<Launch> = emptyList(),
    val recent: List<Launch> = emptyList(),
    /** Epoch milliseconds of the last attempt, successful or not (rate limiting). */
    @SerialName("attempted_at") val attemptedAt: Long = 0,
    /** Whether the last attempt failed. */
    val failed: Boolean = false,
)

private val STATUSES = setOf("go", "tbc", "tbd", "hold", "in_flight", "success", "failure", "partial_failure")
private const val DESCRIPTION_MAX = 400

private fun JsonElement?.obj(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())
private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

private fun https(value: JsonElement?): String? = value.str()?.takeIf { it.startsWith("https://") }

/** The `name` of an LL2 object, or a plain string. */
private fun name(value: JsonElement?): String? {
    val v = if (value is JsonObject) value["name"] else value
    return v.str()?.trim()?.ifEmpty { null }
}

private fun status(raw: JsonElement?): String {
    val key = (raw as? JsonObject)?.get("abbrev").str()?.trim()?.lowercase()?.replace(" ", "_") ?: ""
    return if (key in STATUSES) key else "tbd"
}

private fun image(raw: JsonElement?): String? = https(if (raw is JsonObject) raw["image_url"] else raw)

private fun webcast(raw: JsonObject): String? {
    val mission = raw["mission"].obj()
    for (vids in listOf(raw["vid_urls"], mission["vid_urls"])) {
        for (vid in (vids as? JsonArray).orEmpty()) {
            https((vid as? JsonObject)?.get("url"))?.let { return it }
        }
    }
    return null
}

/** The fields the app keeps from an LL2 launch (normal mode); a missing field is null. Never throws. */
fun normalizeLaunch(raw: JsonObject): Launch {
    val mission = raw["mission"].obj()
    val pad = raw["pad"].obj()
    val precision = raw["net_precision"].let { if (it is JsonObject) it["name"] else it }.str()
    val description = mission["description"].str()?.trim()?.take(DESCRIPTION_MAX)?.ifEmpty { null }
    val config = raw["rocket"].obj()["configuration"].obj()
    val location = pad["location"].obj()
    val country = pad["country"]?.takeIf { it !is JsonNull } ?: location["country"]
    val id = (raw["id"] as? JsonPrimitive)?.contentOrNull
    return Launch(
        id = id,
        name = raw["name"].str(),
        net = raw["net"].str(),
        netPrecision = precision?.trim()?.lowercase(),
        windowStart = raw["window_start"].str(),
        windowEnd = raw["window_end"].str(),
        status = status(raw["status"]),
        rocket = name(config["full_name"]) ?: name(config),
        provider = name(raw["launch_service_provider"]),
        pad = name(pad),
        location = name(location),
        country = name(country),
        mission = Mission(name = name(mission), orbit = name(mission["orbit"]), description = description),
        image = image(raw["image"]),
        webcast = webcast(raw),
        url = https(raw["url"]),
    )
}

/** The normalised launches of an LL2 list response (`results`). */
fun normalizeResults(payload: JsonElement): List<Launch> =
    ((payload as? JsonObject)?.get("results") as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonObject)?.let(::normalizeLaunch) }
