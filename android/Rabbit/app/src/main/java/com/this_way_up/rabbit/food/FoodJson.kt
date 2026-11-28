package com.this_way_up.rabbit.food

import org.json.JSONArray
import org.json.JSONObject

/**
 * The JSON shape of nutrition, servings, quantities, meal items and totals: how Room stores them and how they're
 * uploaded to Rabbit.Api, which keeps them as received. Every document carries "v": 1 so the shape can evolve.
 * Unknown nutrient codes are read and written back unchanged.
 */
object FoodJson {
    private const val VERSION = 1

    fun nutrients(n: Nutrients): JSONObject = JSONObject().apply { for ((k, v) in n.values) put(k, v) }

    fun nutrients(o: JSONObject?): Nutrients {
        o ?: return Nutrients()
        val values = mutableMapOf<String, Double>()
        for (key in o.keys()) {
            val v = o.optDouble(key)
            if (!v.isNaN() && v.isFinite()) values[key] = v
        }
        return Nutrients(values)
    }

    fun serving(s: Serving): JSONObject = JSONObject().apply {
        put("label", s.label)
        s.amount?.let { put("amount", it) }
        s.unit?.let { put("unit", it.code) }
    }

    fun serving(o: JSONObject?): Serving? {
        o ?: return null
        val label = o.optString("label").takeIf { it.isNotBlank() } ?: return null
        return Serving(label, o.optDouble("amount").takeIf { !it.isNaN() }, QuantityUnit.fromCode(o.optString("unit", "")))
    }

    fun servings(list: List<Serving>): JSONArray = JSONArray().apply { list.forEach { put(serving(it)) } }

    fun servings(a: JSONArray?): List<Serving> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { serving(a.optJSONObject(it)) }

    fun facts(f: NutritionFacts): JSONObject = JSONObject().apply {
        put("v", VERSION)
        put("perAmount", f.perAmount)
        put("perUnit", f.perUnit.code)
        f.perServing?.let { put("perServing", serving(it)) }
        put("carbBasis", f.carbBasis.code)
        put("values", nutrients(f.nutrients))
    }

    fun facts(o: JSONObject): NutritionFacts = NutritionFacts(
        perAmount = o.optDouble("perAmount", 100.0),
        perUnit = QuantityUnit.fromCode(o.optString("perUnit")) ?: QuantityUnit.GRAM,
        nutrients = nutrients(o.optJSONObject("values")),
        carbBasis = CarbBasis.fromCode(o.optString("carbBasis")),
        perServing = serving(o.optJSONObject("perServing")),
    )

    fun quantity(q: Quantity): JSONObject = JSONObject().apply {
        put("amount", q.amount)
        put("unit", q.unit.code)
        q.serving?.let { put("serving", serving(it)) }
    }

    fun quantity(o: JSONObject): Quantity? {
        val unit = QuantityUnit.fromCode(o.optString("unit")) ?: return null
        val serving = serving(o.optJSONObject("serving"))
        if (unit == QuantityUnit.SERVING && serving == null) return null
        return Quantity(o.optDouble("amount", 1.0), unit, serving)
    }

    fun item(i: MealItem): JSONObject = JSONObject().apply {
        put("id", i.id)
        i.foodId?.let { put("foodId", it) }
        put("name", i.name)
        i.brand?.let { put("brand", it) }
        put("quantity", quantity(i.quantity))
        put("facts", facts(i.facts))
        put("servings", servings(i.servings))
        put("nutrients", nutrients(i.nutrients))
    }

    fun item(o: JSONObject): MealItem? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        val amount = o.optJSONObject("quantity")?.let { quantity(it) } ?: return null
        val nutrition = o.optJSONObject("facts")?.let { facts(it) } ?: return null
        return MealItem(
            id = id,
            foodId = o.optString("foodId").takeIf { it.isNotBlank() },
            name = o.optString("name"),
            brand = o.optString("brand").takeIf { it.isNotBlank() },
            quantity = amount,
            facts = nutrition,
            servings = servings(o.optJSONArray("servings")),
            nutrients = nutrients(o.optJSONObject("nutrients")),
        )
    }

    fun items(list: List<MealItem>): JSONArray = JSONArray().apply { list.forEach { put(item(it)) } }

    fun items(a: JSONArray?): List<MealItem> =
        if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { o -> item(o) } }

    fun totals(t: NutritionTotals): JSONObject = JSONObject().apply {
        put("v", VERSION)
        put("values", nutrients(t.nutrients))
        put("incomplete", JSONArray(t.incomplete.sorted()))
        put("carbBasis", t.carbBasis.code)
    }

    fun totals(o: JSONObject?): NutritionTotals {
        o ?: return NutritionTotals()
        val incomplete = o.optJSONArray("incomplete")?.let { a -> (0 until a.length()).map { a.optString(it) }.toSet() }.orEmpty()
        return NutritionTotals(nutrients(o.optJSONObject("values")), incomplete, CarbBasis.fromCode(o.optString("carbBasis")))
    }

    fun savedItems(list: List<SavedMealItem>): JSONArray = JSONArray().apply {
        list.forEach { put(JSONObject().put("foodId", it.foodId).put("quantity", quantity(it.quantity))) }
    }

    fun savedItems(a: JSONArray?): List<SavedMealItem> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { i ->
        val o = a.optJSONObject(i) ?: return@mapNotNull null
        val foodId = o.optString("foodId").takeIf { it.isNotBlank() } ?: return@mapNotNull null
        SavedMealItem(foodId, quantity(o.optJSONObject("quantity") ?: return@mapNotNull null) ?: return@mapNotNull null)
    }
}
