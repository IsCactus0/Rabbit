package com.this_way_up.rabbit.ui.log

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.SavedMeal

/** In-memory editing session: retained when the composer is removed from composition. */
internal class MealDraftSession(existing: MealEntry?, initialName: String) {
    val lines = mutableStateListOf<BasketLine>().apply {
        existing?.items?.forEach { add(BasketLine(it)) }
    }
    val details = MealDetails(existing).apply {
        if (existing == null) name = initialName
    }
    var selection by mutableStateOf<DraftSelection?>(null)
    var query by mutableStateOf("")
    var selectedRecipe by mutableStateOf<SavedMeal?>(null)
    var servings by mutableStateOf("1")
    var error by mutableStateOf(false)
    var showNutrition by mutableStateOf(false)
    var seeded by mutableStateOf(existing != null)
    var seedError by mutableStateOf(false)
    var saving by mutableStateOf(false)
    var saveError by mutableStateOf(false)
}
