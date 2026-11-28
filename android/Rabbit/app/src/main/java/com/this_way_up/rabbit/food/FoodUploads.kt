package com.this_way_up.rabbit.food

import org.json.JSONObject
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * The documents uploaded to Rabbit.Api (/api/foods, /api/saved-meals, /api/meal-entries): each record whole,
 * deletions included (deletedAt), with nutrition and items in the FoodJson shape. The server keeps the newest by
 * updatedAt, so a retry or an older copy never overwrites a newer one.
 */
object FoodUploads {
    private fun iso(t: Instant): String = DateTimeFormatter.ISO_INSTANT.format(t.truncatedTo(ChronoUnit.MILLIS))
    private fun JSONObject.time(key: String, t: Instant?) = put(key, t?.let(::iso) ?: JSONObject.NULL)
    private fun JSONObject.text(key: String, s: String?) = put(key, s ?: JSONObject.NULL)

    fun food(f: Food): JSONObject = JSONObject()
        .put("id", f.id)
        .put("name", f.name)
        .text("brand", f.brand)
        .put("facts", FoodJson.facts(f.facts))
        .put("servings", FoodJson.servings(f.servings))
        .put("source", JSONObject().put("type", f.source.type.code).text("provider", f.source.provider)
            .text("externalId", f.source.externalId).text("note", f.source.note))
        .put("favourite", f.pinned) // Pinned; the server's field keeps the original name.
        .time("createdAt", f.createdAt).time("updatedAt", f.updatedAt).time("deletedAt", f.deletedAt)

    fun savedMeal(m: SavedMeal): JSONObject = JSONObject()
        .put("id", m.id)
        .put("name", m.name)
        .text("notes", m.notes)
        .put("favourite", m.pinned)
        .put("yieldServings", m.yieldServings)
        .put("items", FoodJson.savedItems(m.items))
        .time("lastUsedAt", m.lastUsedAt)
        .time("createdAt", m.createdAt).time("updatedAt", m.updatedAt).time("deletedAt", m.deletedAt)

    fun mealEntry(e: MealEntry): JSONObject = JSONObject()
        .put("id", e.id)
        .time("timestamp", e.time)
        .put("category", e.category.code)
        .text("name", e.name)
        .text("notes", e.notes)
        .put("method", e.method.code)
        .put("items", FoodJson.items(e.items))
        .put("totals", FoodJson.totals(e.totals))
        .text("savedMealId", e.savedMealId)
        .put("servings", e.servings ?: JSONObject.NULL)
        .put("revision", e.revision)
        .time("createdAt", e.createdAt).time("updatedAt", e.updatedAt).time("deletedAt", e.deletedAt)
}
