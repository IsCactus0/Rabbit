package com.this_way_up.rabbit.ui.log

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons as MaterialIcons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.components.DashedSeparator
import com.this_way_up.rabbit.food.number
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.food.CarbBasis
import com.this_way_up.rabbit.food.Food
import com.this_way_up.rabbit.food.MealCategory
import com.this_way_up.rabbit.food.MealDraft
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.MealItem
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.Nutrients
import com.this_way_up.rabbit.food.NutritionFacts
import com.this_way_up.rabbit.food.NutritionTotals
import com.this_way_up.rabbit.food.Quantity
import com.this_way_up.rabbit.food.QuantityUnit
import com.this_way_up.rabbit.food.SavedMeal
import com.this_way_up.rabbit.food.Serving
import com.this_way_up.rabbit.food.adjustedCarbohydrate
import com.this_way_up.rabbit.food.amountText
import com.this_way_up.rabbit.settings.LocalAppSettings
import com.this_way_up.rabbit.text.resolve
import com.this_way_up.rabbit.ui.components.RabbitCard
import com.this_way_up.rabbit.ui.catalogue.BarcodeScannerDialog
import com.this_way_up.rabbit.ui.catalogue.FoodDraft
import com.this_way_up.rabbit.ui.catalogue.PanelScannerDialog
import com.this_way_up.rabbit.ui.catalogue.ScanOutcome
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Native translation of rabbit_real_app_meal_drafts_v14.html:
 * draftView(), modalBody('picker'), modalBody('foodAmount'), modalBody('recipeAmount')
 * and modalBody('manualItem'). Unlike the browser demo, this uses real food snapshots,
 * preserves non-gram quantities and saves through Rabbit's existing draft session.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DraftMealStep(
    meals: MealLogViewModel,
    requestKey: String,
    onDone: () -> Unit,
    initialFood: Food? = null,
    initialRecipe: SavedMeal? = null,
    existingEntry: MealEntry? = null,
) {
    val foods by meals.foods.collectAsState()
    val savedMeals by meals.savedMeals.collectAsState()
    val foodMap by meals.foodsById.collectAsState()
    val recent by meals.recentFoodIds.collectAsState()
    val rank = remember(recent) { recent.withIndex().associate { (i, id) -> id to i } }
    val session = remember(meals, requestKey) {
        meals.draftSession(requestKey, existingEntry, initialRecipe?.name ?: initialFood?.name.orEmpty())
    }
    val lines = session.lines
    val details = session.details
    var selection by session::selection
    var query by session::query
    var selectedRecipe by session::selectedRecipe
    var servings by session::servings
    var error by session::error
    var showNutrition by session::showNutrition
    var seeded by session::seeded
    var seedError by session::seedError
    var saving by session::saving
    var saveError by session::saveError

    // Only picker presentation is local. The meal contents and details remain in
    // the ViewModel's draft session even when the popup is dismissed.
    var selectedFoodLine by remember(meals, requestKey) { mutableStateOf<BasketLine?>(null) }
    var manualEntry by remember(meals, requestKey) { mutableStateOf(false) }
    var manualName by remember(meals, requestKey) { mutableStateOf("") }
    var manualCarbs by remember(meals, requestKey) { mutableStateOf("") }
    var manualProtein by remember(meals, requestKey) { mutableStateOf("") }
    var manualFat by remember(meals, requestKey) { mutableStateOf("") }
    var manualFibre by remember(meals, requestKey) { mutableStateOf("") }
    var chosenTime by remember(meals, requestKey) { mutableStateOf<Instant?>(null) }
    val scan = remember(meals, requestKey) { MealScanState() }

    fun closePicker() {
        selection = null
        selectedRecipe = null
        selectedFoodLine = null
        manualEntry = false
        error = false
        query = ""
        scan.clear()
    }

    fun openPicker() {
        selection = DraftSelection.FOODS
        selectedRecipe = null
        selectedFoodLine = null
        manualEntry = false
        error = false
        query = ""
        scan.clear()
    }

    // Scanning: the camera opens over the meal, and what it finds carries on in the Add to meal popup.
    fun showScanStep(step: ScanStep) {
        selection = DraftSelection.FOODS
        selectedRecipe = null
        selectedFoodLine = null
        manualEntry = false
        error = false
        scan.food = null
        scan.step = step
    }

    /** A scanned [food] at its first serving (packs are usually eaten by the serving). [saved]: already in Ingredients. */
    fun chooseScannedFood(food: Food, saved: Boolean) {
        val options = food.quantityOptions()
        val item = (options.firstOrNull { it.unit == QuantityUnit.SERVING } ?: options.firstOrNull())?.let(food::snapshot)
        selection = DraftSelection.FOODS
        selectedRecipe = null
        manualEntry = false
        scan.step = null
        scan.food = if (saved || item == null) null else food
        selectedFoodLine = item?.let(::BasketLine)
        error = item == null
    }

    fun startScan(kind: ScanKind) {
        scan.chain = kind
        if (kind == ScanKind.PANEL) scan.panelDraft = FoodDraft(null, null, null)
        scan.scanner = kind
    }

    /** A barcode already in Ingredients goes straight to its amount; any other is looked up. */
    fun onBarcode(outcome: ScanOutcome) {
        scan.scanner = null
        when (outcome) {
            ScanOutcome.Failed -> showScanStep(ScanStep.Lookup(null, null))
            is ScanOutcome.Scanned -> outcome.code?.let(meals::foodWithBarcode)?.let { chooseScannedFood(it, saved = true) }
                ?: showScanStep(ScanStep.Lookup(outcome.code, outcome.raw))
        }
    }

    /**
     * Adds the food on the amount step. One that isn't in Ingredients is saved there first if "Save to Ingredients"
     * is on, else added as a one-off copy (no food ID). [scanNext] opens the same scanner again.
     */
    fun addSelectedFood(scanNext: Boolean) {
        val line = selectedFoodLine ?: return
        if (!line.valid) return
        val unsaved = scan.food
        val save = unsaved != null && meals.saveScannedFoods
        if (save) meals.saveFood(unsaved!!)
        lines.add(BasketLine(if (unsaved != null && !save) line.item.copy(foodId = null) else line.item))
        val next = scan.chain
        closePicker()
        if (scanNext && next != null) startScan(next)
    }

    // Saved recipes resolve only when all ingredient snapshots are available.
    // Never silently omit an unresolved ingredient from a logged meal.
    LaunchedEffect(existingEntry?.id, initialFood?.id, initialRecipe?.id, foodMap) {
        if (seeded) return@LaunchedEffect
        when {
            initialFood != null -> {
                val options = initialFood.quantityOptions()
                val option = options.firstOrNull { it.unit == QuantityUnit.GRAM }
                    ?: options.firstOrNull { it.unit == QuantityUnit.SERVING }
                    ?: options.firstOrNull()
                val item = option?.let(initialFood::snapshot)
                if (item != null) lines.add(BasketLine(item)) else seedError = true
                seeded = true
            }
            initialRecipe != null -> {
                val fromRecipe = MealDraft().addSavedMeal(initialRecipe, 1.0, foodMap)
                if (fromRecipe != null) {
                    lines.addAll(fromRecipe.items.map(::BasketLine))
                    seedError = false
                    seeded = true
                } else seedError = true
            }
            else -> seeded = true
        }
    }

    val draft = MealDraft(lines.map { it.item })
    val canLog = !seedError && !saving && lines.isNotEmpty() && lines.all { it.valid }

    // v14 draftView(): a single #fff card with a 20 dp radius and 20 dp inset.
    // The timeline action sits inside the white card, directly below notes.
    Column(
        Modifier.fillMaxWidth().clip(RabbitShapes.Card)
            .background(RabbitColors.BackgroundSecondary).padding(20.dp),
    ) {
        Text(
            stringResource(if (existingEntry == null) R.string.prototype_meal_contents else R.string.log_edit_meal),
            style = RabbitType.CardLabel.copy(fontSize = 16.sp, fontWeight = FontWeight.Medium),
            color = Color.Black,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            pluralStringResource(R.plurals.recipe_food_count, lines.size, lines.size) +
                " · " + stringResource(R.string.prototype_not_saved_recipe),
            style = RabbitType.RowSubtitle.copy(fontSize = 12.sp),
            color = RabbitColors.ForegroundMiddleGrey,
        )
        if (seedError) SheetHintText(stringResource(
            if (initialRecipe == null) R.string.draft_cannot_add_food else R.string.draft_incomplete_recipe,
        ))
        if (lines.isEmpty() && !seedError) {
            Text(
                stringResource(R.string.prototype_empty_meal),
                modifier = Modifier.padding(start = 6.dp, top = 22.dp, bottom = 23.dp),
                style = RabbitType.RowSubtitle.copy(fontSize = 14.sp),
                color = RabbitColors.ForegroundMiddleGrey,
            )
        }
        lines.toList().forEach { line ->
            Spacer(Modifier.height(9.dp))
            PrototypeIngredientCard(line, onRemove = { lines.remove(line) })
        }
        Spacer(Modifier.height(if (lines.isEmpty()) 8.dp else 12.dp))
        PrototypeOutlineButton(
            label = stringResource(R.string.prototype_add_food_recipe),
            onClick = ::openPicker,
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            PrototypeMacroTile(Nutrient.CARBOHYDRATE, draft.totals, Modifier.weight(1f))
            PrototypeMacroTile(Nutrient.PROTEIN, draft.totals, Modifier.weight(1f))
            PrototypeMacroTile(Nutrient.FAT, draft.totals, Modifier.weight(1f))
        }
        Spacer(Modifier.height(12.dp))
        PrototypeMealDetails(
            details = details,
            displayedTime = chosenTime ?: existingEntry?.time,
            onTimeSelected = { chosenTime = it },
        )
        if (saveError) SheetHintText(stringResource(R.string.draft_save_failed))
        Spacer(Modifier.height(13.dp))
        PrototypeLogButton(
        label = stringResource(if (existingEntry == null) R.string.prototype_log_to_timeline else R.string.meal_save_changes),
        enabled = canLog,
    ) {
        if (saving) return@PrototypeLogButton
        saving = true
        saveError = false
        val now = Instant.now()
        val entry = draft.toMealEntry(
            time = chosenTime ?: details.time(now),
            category = details.category,
            name = details.trimmedName,
            notes = details.trimmedNotes,
            now = now,
            existing = existingEntry,
        )
        meals.saveDraftMeal(entry) { success ->
            saving = false
            if (success) {
                meals.discardDraft(requestKey)
                onDone()
            } else saveError = true
        }
        }
    }
    Spacer(Modifier.height(18.dp))

    // Prototype: the same modal moves between search, food quantity, recipe quantity
    // and one-off manual food. The draft underneath never goes away.
    if (selection != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = ::closePicker,
            sheetState = sheetState,
            containerColor = RabbitColors.BackgroundSecondary,
            contentColor = RabbitColors.ForegroundSecondary,
            shape = RabbitShapes.Sheet,
            dragHandle = {
                Box(Modifier.fillMaxWidth().padding(top = 15.dp, bottom = 18.dp),
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(width = 45.dp, height = 4.dp)
                        .clip(RabbitShapes.Pill).background(RabbitColors.ForegroundLightGrey))
                }
            },
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 29.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        stringResource(when {
                            scan.step is ScanStep.Lookup -> R.string.draft_scan_title
                            scan.step is ScanStep.Label -> R.string.draft_label_title
                            manualEntry -> R.string.prototype_manual_food
                            selectedFoodLine != null -> R.string.prototype_add_food_title
                            selectedRecipe != null -> R.string.prototype_add_recipe_title
                            else -> R.string.draft_select_title
                        }),
                        style = RabbitType.CardLabel.copy(fontSize = 19.sp, fontWeight = FontWeight.Medium),
                        color = RabbitColors.ForegroundSecondary,
                        modifier = Modifier.weight(1f),
                    )
                    SmallIconButton(
                        MaterialIcons.Rounded.Close,
                        stringResource(R.string.action_close),
                        ::closePicker,
                    )
                }
                val scanStep = scan.step
                when {
                    scanStep is ScanStep.Lookup -> ScannedBarcodeStep(
                        scanStep, meals,
                        onFound = { food, saved -> chooseScannedFood(food, saved) },
                        onScanPanel = { draft -> scan.panelDraft = draft; scan.scanner = ScanKind.PANEL },
                        onTypeIn = { draft -> showScanStep(ScanStep.Label(draft, null)) },
                        onScanAgain = { scan.scanner = ScanKind.BARCODE },
                    )
                    scanStep is ScanStep.Label -> LabelStep(
                        scanStep,
                        onBack = { scan.clear() },
                        onContinue = { food -> chooseScannedFood(food, saved = false) },
                    )
                    manualEntry -> {
                        Text(
                            stringResource(R.string.prototype_manual_note),
                            style = RabbitType.RowSubtitle,
                            color = RabbitColors.ForegroundMiddleGrey,
                        )
                        MealPrototypeInput(
                            stringResource(R.string.food_name), manualName, { manualName = it },
                            placeholder = stringResource(R.string.prototype_manual_placeholder),
                        )
                        MealPrototypeInput(stringResource(R.string.nutrient_field_grams, stringResource(R.string.nutrient_carbohydrate)), manualCarbs, { manualCarbs = it }, numeric = true)
                        MealPrototypeInput(stringResource(R.string.nutrient_field_grams, stringResource(R.string.nutrient_protein)), manualProtein, { manualProtein = it }, numeric = true)
                        MealPrototypeInput(stringResource(R.string.nutrient_field_grams, stringResource(R.string.nutrient_fat)), manualFat, { manualFat = it }, numeric = true)
                        MealPrototypeInput(stringResource(R.string.nutrient_field_grams, stringResource(R.string.nutrient_fibre)), manualFibre, { manualFibre = it }, numeric = true)
                        if (error) SheetHintText(stringResource(R.string.prototype_manual_invalid))
                        PrototypeDarkButton(
                            stringResource(R.string.prototype_confirm_add),
                            enabled = manualName.isNotBlank(),
                        ) {
                            val source = listOf(
                                Nutrient.CARBOHYDRATE to manualCarbs,
                                Nutrient.PROTEIN to manualProtein,
                                Nutrient.FAT to manualFat,
                                Nutrient.FIBRE to manualFibre,
                            )
                            val invalid = source.any { (_, value) ->
                                value.isNotBlank() && value.amount() == null
                            }
                            if (invalid) {
                                error = true
                            } else {
                                val nutrients = Nutrients(source.mapNotNull { (nutrient, value) ->
                                    value.amount()?.let { nutrient.code to it }
                                }.toMap())
                                val portion = Serving("portion")
                                val quantity = Quantity(1.0, QuantityUnit.SERVING, portion)
                                val facts = NutritionFacts(1.0, QuantityUnit.SERVING, nutrients, CarbBasis.UNSPECIFIED, portion)
                                val item = MealItem(
                                    id = UUID.randomUUID().toString(),
                                    foodId = null,
                                    name = manualName.trim(),
                                    brand = null,
                                    quantity = quantity,
                                    facts = facts,
                                    servings = listOf(portion),
                                    nutrients = nutrients,
                                )
                                lines.add(BasketLine(item))
                                closePicker()
                            }
                        }
                    }
                    selectedFoodLine != null -> {
                        val line = selectedFoodLine ?: return@Column
                        Text(
                            line.item.name,
                            style = RabbitType.SummaryValue,
                            color = RabbitColors.ForegroundSecondary,
                        )
                        Text(
                            stringResource(R.string.prototype_food_amount_subtitle,
                                line.item.facts.nutrients[Nutrient.CARBOHYDRATE]?.let { number(it) }
                                    ?: stringResource(R.string.nutrient_unknown),
                                number(line.item.facts.perAmount),
                                stringResource(line.item.facts.perUnit.short)),
                            style = RabbitType.RowSubtitle,
                            color = RabbitColors.ForegroundMiddleGrey,
                        )
                        MealPrototypeInput(
                            stringResource(R.string.prototype_quantity_unit, line.item.quantity.unitLabel()),
                            line.amount, line::updateAmount, numeric = true,
                        )
                        if (line.options.size > 1) {
                            ChoicePills(line.options, line.selectedOption, { it.unitLabel() }, line::selectUnit)
                        }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RabbitShapes.IconTile)
                                .background(RabbitColors.BackgroundMiddleGrey)
                                .padding(16.dp),
                        ) {
                            Text(
                                (amountText(line.item.nutrients[Nutrient.CARBOHYDRATE], Nutrient.CARBOHYDRATE)?.resolve()
                                    ?: stringResource(R.string.prototype_missing_value)) + " " +
                                    stringResource(R.string.prototype_calculated_carbs),
                                style = RabbitType.RowTitle.copy(fontSize = 16.sp),
                                color = RabbitColors.ForegroundSecondary,
                            )
                        }
                        // From Open Food Facts or a label: where it came from, and whether to keep it in Ingredients.
                        scan.food?.let { unsaved ->
                            unsaved.source.provider?.let { SheetHintText(stringResource(R.string.draft_scan_from, it)) }
                            Pill(stringResource(R.string.draft_save_to_ingredients), meals.saveScannedFoods) {
                                meals.updateSaveScannedFoods(!meals.saveScannedFoods)
                            }
                        }
                        PrototypeDarkButton(
                            stringResource(R.string.prototype_confirm_add),
                            enabled = line.valid,
                        ) { addSelectedFood(scanNext = false) }
                        if (scan.chain != null) PrototypeOutlineButton(
                            stringResource(R.string.draft_add_and_scan),
                            enabled = line.valid,
                        ) { addSelectedFood(scanNext = true) }
                    }
                    selectedRecipe != null -> {
                        val recipe = selectedRecipe ?: return@Column
                        Text(recipe.name, style = RabbitType.RowSubtitle.copy(fontSize = 13.sp),
                            color = RabbitColors.ForegroundMiddleGrey)
                        Text(
                            pluralStringResource(R.plurals.recipe_food_count, recipe.items.size, recipe.items.size) +
                                " · " + stringResource(R.string.prototype_saved_recipe),
                            style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey,
                        )
                        MealPrototypeInput(
                            stringResource(R.string.prototype_recipe_servings), servings, { servings = it },
                            placeholder = "1", numeric = true,
                        )
                        Box(
                            Modifier.fillMaxWidth().clip(RabbitShapes.Small)
                                .background(RabbitColors.BackgroundMiddleGrey)
                                .padding(13.dp),
                        ) {
                            Text(recipe.items.mapNotNull { foodMap[it.foodId]?.name }.joinToString(" · "),
                                style = RabbitType.RowTitle.copy(fontSize = 15.sp), color = Color.Black)
                        }
                        Text(stringResource(R.string.prototype_recipe_edit_note),
                            style = RabbitType.RowSubtitle.copy(fontSize = 12.sp),
                            color = RabbitColors.ForegroundMiddleGrey)
                        if (error) SheetHintText(stringResource(R.string.draft_incomplete_recipe))
                        PrototypeDarkButton(
                            stringResource(R.string.prototype_confirm_add),
                            enabled = (servings.amount() ?: 0.0) > 0.0,
                        ) {
                            val combined = MealDraft(lines.map { it.item })
                                .addSavedMeal(recipe, servings.amount() ?: 0.0, foodMap)
                            if (combined == null) {
                                error = true
                            } else {
                                combined.items.drop(lines.size).forEach { lines.add(BasketLine(it)) }
                                closePicker()
                            }
                        }
                    }
                    else -> {
                        PrototypePickerTabs(
                            current = selection ?: DraftSelection.FOODS,
                            onSelect = { tab ->
                                selection = tab
                                query = ""
                                error = false
                            },
                        )
                        PrototypeSearchField(
                            value = query, onValueChange = { query = it },
                            placeholder = stringResource(if (selection == DraftSelection.FOODS)
                                R.string.prototype_search_foods else R.string.prototype_search_recipes),
                        )
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.5f).dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            val search = query.trim()
                            if (selection == DraftSelection.FOODS) {
                                val matches = foods.filter {
                                    it.name.contains(search, ignoreCase = true) ||
                                        it.brand?.contains(search, ignoreCase = true) == true
                                }.sortedWith(
                                    // As in Snacks: pinned, then most recently eaten, then by name.
                                    compareByDescending<Food> { it.pinned }
                                        .thenBy { rank[it.id] ?: Int.MAX_VALUE }
                                        .thenBy { it.name.lowercase() })
                                if (matches.isEmpty()) EmptyText(stringResource(
                                    if (foods.isEmpty()) R.string.draft_empty_catalogue else R.string.draft_no_foods,
                                ))
                                matches.forEachIndexed { index, food ->
                                    if (index > 0) DashedSeparator()
                                    PrototypePickerRow(food.name,
                                        stringResource(R.string.prototype_food_per_reference,
                                            food.facts.nutrients[Nutrient.CARBOHYDRATE]?.let(::number)
                                                ?: stringResource(R.string.nutrient_unknown),
                                            number(food.facts.perAmount),
                                            stringResource(food.facts.perUnit.short)),
                                        Icons.Carrot) {
                                        val options = food.quantityOptions()
                                        val option = options.firstOrNull { it.unit == QuantityUnit.GRAM }
                                            ?: options.firstOrNull { it.unit == QuantityUnit.SERVING }
                                            ?: options.firstOrNull()
                                        val item = option?.let(food::snapshot)
                                        if (item == null) {
                                            error = true
                                        } else {
                                            selectedFoodLine = BasketLine(item)
                                            error = false
                                        }
                                    }
                                }
                                if (error) SheetHintText(stringResource(R.string.draft_cannot_add_food))
                            } else {
                                val matches = savedMeals.filter { it.name.contains(search, ignoreCase = true) }
                                    .sortedWith(compareByDescending<SavedMeal> { it.pinned }.thenBy { it.name.lowercase() })
                                if (matches.isEmpty()) EmptyText(stringResource(
                                    if (savedMeals.isEmpty()) R.string.draft_empty_recipes else R.string.draft_no_recipes,
                                ))
                                matches.forEachIndexed { index, recipe ->
                                    if (index > 0) DashedSeparator()
                                    PrototypePickerRow(recipe.name,
                                        pluralStringResource(R.plurals.recipe_food_count, recipe.items.size, recipe.items.size) +
                                            " · " + stringResource(
                                                if (recipe.yieldServings == 1.0) R.string.prototype_one_serving
                                                else R.string.prototype_serving_count,
                                                number(recipe.yieldServings)),
                                        Icons.Meal) {
                                        selectedRecipe = recipe
                                        servings = "1"
                                        error = false
                                    }
                                }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrototypeOutlineButton(stringResource(R.string.draft_scan_barcode), Modifier.weight(1f)) {
                                startScan(ScanKind.BARCODE)
                            }
                            PrototypeOutlineButton(stringResource(R.string.draft_scan_label), Modifier.weight(1f)) {
                                startScan(ScanKind.PANEL)
                            }
                        }
                        PrototypeOutlineButton(
                            stringResource(R.string.prototype_manual_food_action),
                        ) {
                            manualEntry = true
                            manualName = ""
                            manualCarbs = ""
                            manualProtein = ""
                            manualFat = ""
                            manualFibre = ""
                            error = false
                        }
                    }
                }
            }
        }
    }

    // The scanners open over the meal (and the popup, when it's showing).
    when (scan.scanner) {
        ScanKind.BARCODE -> BarcodeScannerDialog(onResult = ::onBarcode, onDismiss = { scan.scanner = null })
        ScanKind.PANEL -> PanelScannerDialog(
            onRead = { reading -> scan.scanner = null; showScanStep(ScanStep.Label(scan.panelDraft, reading)) },
            onTypeInstead = { scan.scanner = null; showScanStep(ScanStep.Label(scan.panelDraft, null)) },
            onDismiss = { scan.scanner = null },
        )
        null -> Unit
    }
}

/** The prototype's thin-outlined, 13 px-radius item card and compact amount row. */
@Composable
private fun PrototypeIngredientCard(line: BasketLine, onRemove: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(13.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .border(1.dp, Color(0xFFEEEEEE), shape)
            .clip(shape)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                line.item.name,
                style = RabbitType.RowTitle.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                color = RabbitColors.ForegroundSecondary,
                modifier = Modifier.weight(1f),
            )
            Icon(
                MaterialIcons.Rounded.Close,
                contentDescription = stringResource(R.string.meal_remove_item, line.item.name),
                tint = RabbitColors.ForegroundMiddleGrey,
                modifier = Modifier.size(22.dp).clickable(role = Role.Button, onClick = onRemove),
            )
        }
        Text(
            (line.item.brand ?: stringResource(R.string.prototype_food_fallback)) + " · " +
                (amountText(line.item.nutrients[Nutrient.CARBOHYDRATE], Nutrient.CARBOHYDRATE)?.resolve()
                    ?: stringResource(R.string.nutrient_unknown)) + " " +
                    stringResource(R.string.prototype_carbohydrates_word),
            style = RabbitType.RowSubtitle.copy(fontSize = 12.sp),
            color = RabbitColors.ForegroundMiddleGrey,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                Modifier
                    .width(74.dp)
                    .height(39.dp)
                    .clip(RabbitShapes.Small)
                    .background(RabbitColors.BackgroundMiddleGrey)
                    .padding(horizontal = 9.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = line.amount,
                    onValueChange = line::updateAmount,
                    singleLine = true,
                    textStyle = RabbitType.RowTitle.copy(color = RabbitColors.ForegroundSecondary),
                    cursorBrush = SolidColor(RabbitColors.ForegroundSecondary),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Text(
                line.item.quantity.unitLabel(),
                style = RabbitType.RowSubtitle,
                color = RabbitColors.ForegroundDarkGrey,
                modifier = Modifier.weight(1f),
                maxLines = 1,
            )
            val step = if (line.item.quantity.unit == QuantityUnit.SERVING) 1.0 else 10.0
            val stepLabel = if (line.item.quantity.unit == QuantityUnit.SERVING) "" else " " + line.item.quantity.unitLabel()
            PrototypeDeltaButton("− " + step.field() + stepLabel) {
                val now = line.amount.amount() ?: line.item.quantity.amount
                line.updateAmount((now - step).coerceAtLeast(if (step == 1.0) 0.1 else 1.0).field())
            }
            PrototypeDeltaButton("+ " + step.field() + stepLabel) {
                val now = line.amount.amount() ?: line.item.quantity.amount
                line.updateAmount((now + step).field())
            }
        }
        if (line.options.size > 1) {
            ChoicePills(line.options, line.selectedOption, { it.unitLabel() }, line::selectUnit)
        }
        if (!line.valid) SheetHintText(stringResource(R.string.meal_amount_invalid))
    }
}

@Composable
private fun PrototypeDeltaButton(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RabbitShapes.Small)
            .background(RabbitColors.BackgroundMiddleGrey)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
    ) {
        Text(label, style = RabbitType.Segment, color = RabbitColors.ForegroundDarkGrey)
    }
}

/** The 3 side-by-side grey boxes in the prototype's .drafttotal grid. */
@Composable
private fun PrototypeMacroTile(nutrient: Nutrient, totals: NutritionTotals, modifier: Modifier = Modifier) {
    Column(
        modifier
            .clip(RabbitShapes.Small)
            .background(RabbitColors.BackgroundMiddleGrey)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            stringResource(nutrient.label).let {
                if (nutrient == Nutrient.CARBOHYDRATE) "CARBS" else it.uppercase()
            },
            style = RabbitType.Segment.copy(fontSize = 10.sp),
            color = RabbitColors.ForegroundMiddleGrey,
        )
        Text(
            amountText(totals[nutrient], nutrient, totals.isIncomplete(nutrient))?.resolve()
                ?: stringResource(R.string.prototype_missing_value),
            style = RabbitType.SummaryValue.copy(fontSize = 21.sp, fontWeight = FontWeight.Bold),
            color = RabbitColors.ForegroundSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun PrototypeAdditionalNutrition(totals: NutritionTotals) {
    val extra = Nutrient.extra.filter { (totals[it] ?: 0.0) > 0.0 }
    (Nutrient.details + extra).forEach { nutrient ->
        Row(Modifier.fillMaxWidth()) {
            Text(
                stringResource(nutrient.label),
                style = RabbitType.RowSubtitle,
                color = RabbitColors.ForegroundDarkGrey,
                modifier = Modifier.weight(1f),
            )
            Text(
                amountText(totals[nutrient], nutrient, totals.isIncomplete(nutrient))?.resolve()
                    ?: stringResource(R.string.nutrient_unknown),
                style = RabbitType.RowSubtitle,
                color = RabbitColors.ForegroundSecondary,
            )
        }
    }
    val adjusted = totals.adjustedCarbohydrate(LocalAppSettings.current.sugarAlcoholAdjustment)
    if (adjusted != null) {
        Text(
            stringResource(
                R.string.adjusted_carbs_line,
                amountText(adjusted.grams, Nutrient.CARBOHYDRATE)!!.resolve(),
                amountText(adjusted.subtracted, Nutrient.CARBOHYDRATE)!!.resolve(),
            ),
            style = RabbitType.SheetHint,
            color = RabbitColors.ForegroundDarkGrey,
        )
        if (adjusted.incomplete) SheetHintText(stringResource(R.string.adjusted_carbs_incomplete_note))
    }
    if (totals.incomplete.isNotEmpty()) SheetHintText(stringResource(R.string.nutrition_incomplete_note))
    when (totals.carbBasis) {
        CarbBasis.AVAILABLE -> SheetHintText(stringResource(R.string.carb_basis_available_note))
        CarbBasis.TOTAL -> SheetHintText(stringResource(R.string.carb_basis_total_note))
        CarbBasis.MIXED -> SheetHintText(stringResource(R.string.carb_basis_mixed_note))
        else -> Unit
    }
}

/** v14 field-label spacing and text, preserving the existing meal details state. */
@Composable
private fun PrototypeMealDetails(
    details: MealDetails,
    displayedTime: Instant?,
    onTimeSelected: (Instant) -> Unit,
) {
    MealPrototypeInput(
        stringResource(R.string.prototype_meal_name_optional),
        details.name, { details.name = it },
        placeholder = stringResource(R.string.prototype_meal_name_placeholder),
    )
    Spacer(Modifier.height(13.dp))
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(stringResource(R.string.meal_category).uppercase(),
            style = RabbitType.SheetHint.copy(fontSize = 11.sp, fontWeight = FontWeight.Normal),
            color = Color(0xFF777777))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            MealCategory.entries.forEach { category ->
                val active = details.category == category
                Box(
                    Modifier.clip(RabbitShapes.Pill)
                        .background(if (active) Color.Black else RabbitColors.BackgroundMiddleGrey)
                        .clickable(role = Role.Button) { details.category = category }
                        .padding(horizontal = 17.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(category.label),
                        style = RabbitType.Segment.copy(fontSize = 13.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Normal),
                        color = if (active) Color.White else Color(0xFF777777))
                }
            }
        }
    }
    Spacer(Modifier.height(13.dp))
    MealPrototypeTimeField(displayedTime ?: Instant.now(), onTimeSelected)
    Spacer(Modifier.height(13.dp))
    MealPrototypeInput(
        stringResource(R.string.prototype_notes_optional),
        details.notes, { details.notes = it },
        placeholder = stringResource(R.string.prototype_note_placeholder),
    )
}

/** v14 modal search with its small search glyph, 12 dp corners and 48 dp track. */
@Composable
private fun PrototypeSearchField(value: String, onValueChange: (String) -> Unit, placeholder: String) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 49.dp)
            .clip(RabbitShapes.Small)
            .background(RabbitColors.BackgroundMiddleGrey)
            .padding(start = 12.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MaterialIcons.Rounded.Search, contentDescription = null,
            tint = Color.Black, modifier = Modifier.size(18.dp))
        BasicTextField(
            value = value, onValueChange = onValueChange, singleLine = true,
            textStyle = RabbitType.RowTitle.copy(fontSize = 14.sp, color = Color.Black),
            cursorBrush = SolidColor(Color.Black),
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp, vertical = 13.dp),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) Text(placeholder,
                        style = RabbitType.RowTitle.copy(fontSize = 14.sp),
                        color = RabbitColors.ForegroundMiddleGrey)
                    inner()
                }
            },
        )
    }
}

/** v14 .listrow: 40 dp black icon tile, two text lines, right chevron and dashed dividers. */
@Composable
private fun PrototypePickerRow(
    title: String, subtitle: String, image: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(RabbitShapes.IconTile)
            .background(Color.Black), contentAlignment = Alignment.Center) {
            Icon(image, contentDescription = null, tint = Color.White, modifier = Modifier.size(21.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = RabbitType.RowTitle.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                color = Color.Black)
            Text(subtitle, style = RabbitType.RowSubtitle.copy(fontSize = 12.sp),
                color = RabbitColors.ForegroundMiddleGrey)
        }
        Icon(Icons.NavigateRight, contentDescription = null,
            tint = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun PrototypePickerTabs(current: DraftSelection, onSelect: (DraftSelection) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RabbitShapes.Pill)
            .background(RabbitColors.BackgroundMiddleGrey)
            .padding(4.dp),
    ) {
        DraftSelection.entries.forEach { tab ->
            Box(
                Modifier
                    .weight(1f)
                    .clip(RabbitShapes.Pill)
                    .background(if (current == tab) RabbitColors.BackgroundSecondary else Color.Transparent)
                    .clickable(role = Role.Button) { onSelect(tab) }
                    .padding(vertical = 11.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(if (tab == DraftSelection.FOODS) R.string.catalogue_ingredients else R.string.catalogue_recipes),
                    style = RabbitType.Segment.copy(fontWeight = if (current == tab) FontWeight.Bold else FontWeight.Normal),
                    color = if (current == tab) RabbitColors.ForegroundSecondary else RabbitColors.ForegroundMiddleGrey,
                )
            }
        }
    }
}

@Composable
internal fun PrototypeOutlineButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .border(1.dp, Color(0xFFDDDDDD), RabbitShapes.Small)
            .clip(RabbitShapes.Small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RabbitType.RowTitle,
            color = if (enabled) RabbitColors.ForegroundSecondary else RabbitColors.ForegroundLightGrey)
    }
}

@Composable
internal fun PrototypeDarkButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RabbitShapes.Small)
            .background(if (enabled) RabbitColors.BackgroundPrimary else RabbitColors.ForegroundLightGrey)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RabbitType.SheetButton, color = RabbitColors.ForegroundPrimary)
    }
}

/** The v14 page action is WHITE on BLACK, outside the contents card. */
@Composable
private fun PrototypeLogButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    MealPrototypeButton(
        text = label,
        onClick = onClick,
        enabled = enabled,
    )
}

@Composable
private fun PrototypeDiscardButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
    }
}

internal enum class DraftSelection(val label: Int) {
    FOODS(R.string.draft_pick_foods),
    RECIPES(R.string.draft_pick_recipes),
}
