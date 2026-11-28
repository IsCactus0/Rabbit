package com.this_way_up.rabbit.food

import com.this_way_up.rabbit.data.remote.BarcodeAnswer
import com.this_way_up.rabbit.data.remote.RabbitApiClient
import com.this_way_up.rabbit.data.remote.RabbitHttpException
import com.this_way_up.rabbit.data.remote.ReferenceFoodDocument
import com.this_way_up.rabbit.data.remote.ReferenceFoodMatch
import com.this_way_up.rabbit.settings.AppSettings
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject
import java.io.IOException
import java.time.Instant
import java.util.UUID

/**
 * A reference food ready to add: [food] is a new catalogue Food built from the server's document (not saved yet),
 * with the dataset's [description] of it and the credit the data must carry.
 */
data class ReferencePreview(val match: ReferenceFoodMatch, val food: Food, val description: String?, val attribution: String)

/** Why a reference search or fetch didn't work, for the one line shown instead. */
enum class ReferenceProblem {
    /** The server couldn't be reached (no network, off the VPN). */
    OFFLINE,
    /** The server is there but hasn't built its reference database yet (503). */
    NOT_BUILT,
    /** The server couldn't reach Open Food Facts (502). */
    UPSTREAM,
    FAILED,
}

/** What the Australian Food Database search under the Ingredients list shows. */
sealed interface ReferenceSearch {
    /** No server set up, or fewer than [ReferenceFoods.MIN_QUERY] characters typed: nothing is shown. */
    data object Idle : ReferenceSearch
    data class Searching(val query: String) : ReferenceSearch
    data class Found(val query: String, val matches: List<ReferenceFoodMatch>) : ReferenceSearch
    data class Failed(val query: String, val problem: ReferenceProblem) : ReferenceSearch
}

/** A scanned barcode, looked up in Open Food Facts through the Rabbit server. */
sealed interface BarcodeResult {
    data class Found(val preview: ReferencePreview) : BarcodeResult
    /** Not there, or there without nutrition ([name] and [brand] then, to start the ingredient from). */
    data class NotFound(val name: String?, val brand: String?) : BarcodeResult
    data object Invalid : BarcodeResult
}

/**
 * Published nutrition data on the Rabbit server (AUSNUT 2023 and AFCD, and packaged foods from Open Food Facts by
 * barcode), using the address and key from Settings → Rabbit Server: search it, and turn a match into a catalogue
 * [Food]. Adding saves that Food like any other, so it is the person's own copy from then on: editable, and never
 * changed by later releases of the data.
 */
class ReferenceFoods(private val settings: StateFlow<AppSettings>) {
    val configured: Boolean get() = settings.value.serverConfigured

    private fun api(): RabbitApiClient = settings.value.let { RabbitApiClient(baseUrl = it.serverUrl, apiKey = it.serverKey) }

    suspend fun search(query: String): List<ReferenceFoodMatch> = api().searchReferenceFoods(query, LIMIT)

    /** Packaged foods from Open Food Facts whose names match [query] (at least [MIN_PACKAGED_QUERY] characters). */
    suspend fun searchPackaged(query: String): List<ReferenceFoodMatch> = api().searchPackagedFoods(query, PACKAGED_LIMIT)

    /** The full food behind [match], as a new Food with its own ID. */
    suspend fun preview(match: ReferenceFoodMatch): ReferencePreview =
        preview(match, api().getReferenceFood(match.provider, match.key))

    /** [code] (normalised, see [Barcodes]) looked up in Open Food Facts. Throws when the server or Open Food Facts can't be reached. */
    suspend fun lookupBarcode(code: String): BarcodeResult = when (val answer = api().lookupBarcode(code)) {
        is BarcodeAnswer.Found -> {
            val document = answer.document
            val facts = document.food.optJSONObject("facts")
            val match = ReferenceFoodMatch(
                provider = OPEN_FOOD_FACTS,
                key = code,
                name = document.name,
                foodGroup = document.foodGroup,
                carbohydratePer100 = facts?.optJSONObject("values")?.optDouble("carbohydrate")?.takeIf { it.isFinite() },
                referenceUnit = if (facts?.optString("perUnit") == "ml") "ml" else "g",
                providerLabel = OPEN_FOOD_FACTS_LABEL,
            )
            BarcodeResult.Found(preview(match, document))
        }
        is BarcodeAnswer.NotFound -> BarcodeResult.NotFound(answer.name, answer.brand)
        BarcodeAnswer.Invalid -> BarcodeResult.Invalid
    }

    private fun preview(match: ReferenceFoodMatch, document: ReferenceFoodDocument): ReferencePreview {
        val o = document.food
        val source = o.optJSONObject("source")
        val now = Instant.now()
        val food = Food(
            id = UUID.randomUUID().toString(),
            name = o.text("name") ?: document.name,
            brand = o.text("brand"),
            facts = FoodJson.facts(o.optJSONObject("facts") ?: throw IOException("The server sent a food without nutrition.")),
            servings = FoodJson.servings(o.optJSONArray("servings")),
            source = FoodSource(
                type = FoodSourceType.IMPORT,
                provider = source?.text("provider") ?: match.providerLabel,
                externalId = source?.text("externalId") ?: match.key,
                note = source?.text("note"),
            ),
            createdAt = now,
            updatedAt = now,
        )
        return ReferencePreview(match, food, document.description, document.attribution)
    }

    companion object {
        const val LIMIT = 25
        const val MIN_QUERY = 2
        /** Open Food Facts is searched over the internet, so only once a few letters are typed (and typing pauses). */
        const val MIN_PACKAGED_QUERY = 3
        const val PACKAGED_LIMIT = 20
        const val OPEN_FOOD_FACTS = "off"
        const val OPEN_FOOD_FACTS_LABEL = "Open Food Facts"

        fun problem(e: Throwable): ReferenceProblem = when {
            e is RabbitHttpException && e.code == 503 -> ReferenceProblem.NOT_BUILT
            e is RabbitHttpException && e.code == 502 -> ReferenceProblem.UPSTREAM
            e is RabbitHttpException -> ReferenceProblem.FAILED
            e is IOException -> ReferenceProblem.OFFLINE
            else -> ReferenceProblem.FAILED
        }
    }
}

/**
 * Whether this catalogue food was added from [match]: the same published food (its key) from the same dataset, in
 * any release of it ("AUSNUT 2023" and a later "AUSNUT 2027" are the same dataset). A packaged food also counts when
 * an ingredient has its barcode (e.g. one added from its label).
 */
fun Food.isFrom(match: ReferenceFoodMatch): Boolean =
    source.type == FoodSourceType.IMPORT && source.externalId == match.key &&
        source.provider?.substringBefore(' ').equals(match.providerLabel.substringBefore(' '), ignoreCase = true) ||
        match.provider == ReferenceFoods.OPEN_FOOD_FACTS && barcode == match.key

private fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).takeIf { it.isNotBlank() }
