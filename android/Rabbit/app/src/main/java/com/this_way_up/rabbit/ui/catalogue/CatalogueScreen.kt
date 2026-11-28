package com.this_way_up.rabbit.ui.catalogue

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons as MaterialIcons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.food.Food
import com.this_way_up.rabbit.food.MealEntry
import com.this_way_up.rabbit.food.Nutrient
import com.this_way_up.rabbit.food.NutritionTotals
import com.this_way_up.rabbit.food.QuantityUnit
import com.this_way_up.rabbit.food.SavedMeal
import com.this_way_up.rabbit.food.SavedMealItem
import com.this_way_up.rabbit.food.amountText
import com.this_way_up.rabbit.food.number
import com.this_way_up.rabbit.ui.components.CardScrollList
import com.this_way_up.rabbit.ui.components.DashedSeparator
import com.this_way_up.rabbit.ui.components.ListRow
import com.this_way_up.rabbit.ui.components.NoticeBox
import com.this_way_up.rabbit.ui.components.RabbitCard
import com.this_way_up.rabbit.ui.components.RabbitScreen
import com.this_way_up.rabbit.ui.components.RabbitSheet
import com.this_way_up.rabbit.ui.components.RowValue
import com.this_way_up.rabbit.ui.components.SheetFrame
import com.this_way_up.rabbit.ui.log.AmountFields
import com.this_way_up.rabbit.ui.log.BasketLine
import com.this_way_up.rabbit.ui.log.CatalogueRow
import com.this_way_up.rabbit.ui.log.CatalogueSection
import com.this_way_up.rabbit.ui.log.CompactField
import com.this_way_up.rabbit.ui.log.EmptyText
import com.this_way_up.rabbit.ui.log.FoodEditor
import com.this_way_up.rabbit.ui.log.MealLogRequest
import com.this_way_up.rabbit.ui.log.MealLogViewModel
import com.this_way_up.rabbit.ui.log.NutritionSummary
import com.this_way_up.rabbit.ui.log.PrimarySmallButton
import com.this_way_up.rabbit.ui.log.SecondaryButton
import com.this_way_up.rabbit.ui.log.SheetHintText
import com.this_way_up.rabbit.ui.log.SheetScroll
import com.this_way_up.rabbit.ui.log.SheetSection
import com.this_way_up.rabbit.ui.log.SmallIconButton
import com.this_way_up.rabbit.ui.log.amount
import com.this_way_up.rabbit.ui.log.caption
import com.this_way_up.rabbit.ui.log.factsTotals
import com.this_way_up.rabbit.ui.log.field
import com.this_way_up.rabbit.ui.log.perServing
import com.this_way_up.rabbit.ui.log.sourceText
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitMotion
import com.this_way_up.rabbit.ui.theme.RabbitShapes
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.settings.LocalAppSettings
import com.this_way_up.rabbit.text.resolve
import androidx.compose.ui.res.pluralStringResource
import com.this_way_up.rabbit.text.UiText
import com.this_way_up.rabbit.ui.log.carbsText
import com.this_way_up.rabbit.data.remote.ReferenceFoodMatch
import com.this_way_up.rabbit.food.ReferenceFoods
import com.this_way_up.rabbit.food.ReferencePreview
import com.this_way_up.rabbit.food.ReferenceProblem
import com.this_way_up.rabbit.food.ReferenceSearch
import com.this_way_up.rabbit.food.Serving
import com.this_way_up.rabbit.food.isFrom
import com.this_way_up.rabbit.food.BarcodeResult
import com.this_way_up.rabbit.food.Nutrients
import com.this_way_up.rabbit.food.NutritionFacts
import com.this_way_up.rabbit.food.PanelReading
import com.this_way_up.rabbit.food.FoodSource
import com.this_way_up.rabbit.food.FoodSourceType
import kotlin.coroutines.cancellation.CancellationException

/** Which Snacks popup is showing. (Ingredients are foods, recipes saved meals, in the data model.) */
private sealed interface CatalogueSheet {
    data class FoodDetail(val id: String) : CatalogueSheet
    /** A null [id] adds an ingredient ([draft]: from a scanned barcode or nutrition panel). */
    data class FoodEdit(val id: String?, val draft: FoodDraft? = null) : CatalogueSheet
    data class MealDetail(val id: String) : CatalogueSheet
    /** A null [id] creates a recipe. */
    data class MealEdit(val id: String?) : CatalogueSheet
    /** A food from the Australian Food Database, not added yet. */
    data class ReferenceDetail(val match: ReferenceFoodMatch) : CatalogueSheet
    /**
     * A scanned barcode, looked up in Open Food Facts: [code] normalised (null when what was read isn't a product
     * barcode), and [scanned] as read (null when the scanner couldn't start).
     */
    data class BarcodeDetail(val code: String?, val scanned: String?) : CatalogueSheet
}

/**
 * A new ingredient started from a scan: the barcode it keeps (if one was scanned), the name and brand if Open Food Facts
 * knew them, and what its nutrition panel said (if that was scanned).
 */
internal data class FoodDraft(val barcode: String?, val name: String?, val brand: String?, val reading: PanelReading? = null)

/** A panel reading as the editor's starting values: per 100 g (or mL), with the label's serving. */
internal fun PanelReading.facts() = NutritionFacts(100.0, perUnit, Nutrients(values.mapKeys { it.key.code }), carbBasis)

internal fun PanelReading.servings(label: String): List<Serving> = serving?.let { listOf(Serving(label, it, perUnit)) }.orEmpty()

/** What to tell the person about a reading: check it against the pack, which values to look at twice, what's missing. */
@Composable
internal fun PanelReading.notes(): List<String> {
    val check = unsure.sortedBy { it.ordinal }.map { stringResource(it.label) }
    val missed = missing.map { stringResource(it.label) }
    return listOfNotNull(
        stringResource(R.string.food_panel_read),
        if (check.isNotEmpty()) stringResource(R.string.food_panel_check, check.joinToString(", ")) else null,
        if (missed.isNotEmpty()) stringResource(R.string.food_panel_missing, missed.joinToString(", ")) else null,
    )
}

/**
 * The Snacks tab: your ingredients (foods) and recipes (saved meals), to browse and manage. It opens on the
 * Catalogue page, whose rows lead to the Ingredients and Recipes pages (each has a + in its card header, search,
 * and a list that scrolls inside the card) and open the barcode scanner. Tapping an item opens its details in a popup, where it can be pinned (kept
 * at the top of its list) or edited; adding and editing happen in popups too.
 *
 * Snacks is also where ingredients and recipes are logged from: each popup's Log it button hands the item to
 * [onLog] (the amount step), and the meal form's "Log from Snacks" link comes here. Editing a definition never
 * changes meals already logged, since they keep their own copies. [active] is whether this tab is showing, so Back
 * from an Ingredients or Recipes page returns to the Catalogue page only then.
 */
@Composable
fun CatalogueScreen(
    meals: MealLogViewModel,
    today: LocalDate,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    /** Log it, from an item's popup. */
    onLog: (MealLogRequest) -> Unit = {},
) {
    val foods by meals.foods.collectAsState()
    val recent by meals.recentFoodIds.collectAsState()
    val savedMeals by meals.savedMeals.collectAsState()
    val foodMap by meals.foodsById.collectAsState()
    val referenceSearch by meals.referenceSearch.collectAsState()
    val packagedSearch by meals.packagedSearch.collectAsState()

    /** Null on the Catalogue page. */
    var page by rememberSaveable { mutableStateOf<CatalogueSection?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var sheet by remember { mutableStateOf<CatalogueSheet?>(null) }
    // Just saved, so its details can show before the catalogue has reloaded.
    var savedFood by remember { mutableStateOf<Food?>(null) }
    var savedMeal by remember { mutableStateOf<SavedMeal?>(null) }

    val open: (CatalogueSection?) -> Unit = {
        page = it
        query = ""
    }
    BackHandler(enabled = active && page != null && sheet == null) { open(null) }

    // A scanned barcode opens the ingredient already saved with it, else looks it up.
    var scanning by remember { mutableStateOf(false) }
    val scan = { sheet = null; scanning = true }
    if (scanning) BarcodeScannerDialog(
        onResult = { outcome ->
            scanning = false
            sheet = when (outcome) {
                ScanOutcome.Failed -> CatalogueSheet.BarcodeDetail(null, null)
                is ScanOutcome.Scanned -> outcome.code?.let { code -> meals.foodWithBarcode(code)?.let { CatalogueSheet.FoodDetail(it.id) } }
                    ?: CatalogueSheet.BarcodeDetail(outcome.code, outcome.raw)
            }
        },
        onDismiss = { scanning = false })

    // A nutrition panel, for a new ingredient (from the Catalogue page) or for a barcode Open Food Facts couldn't fill
    // in: the editor opens with what it read.
    var panelFor by remember { mutableStateOf<FoodDraft?>(null) }
    val scanPanel: (FoodDraft) -> Unit = { draft -> sheet = null; panelFor = draft }
    panelFor?.let { draft ->
        PanelScannerDialog(
            onRead = { reading -> panelFor = null; sheet = CatalogueSheet.FoodEdit(null, draft.copy(reading = reading)) },
            onTypeInstead = { panelFor = null; sheet = CatalogueSheet.FoodEdit(null, draft) },
            onDismiss = { panelFor = null })
    }

    // The popup keeps showing its last content while it slides away.
    var shown by remember { mutableStateOf<CatalogueSheet?>(null) }
    SideEffect { if (sheet != null) shown = sheet }
    RabbitSheet(visible = sheet != null, onDismiss = { sheet = null }) {
        val close = { sheet = null }
        val current = sheet ?: shown
        // Each item gets fresh popup state (an editor for one ingredient never carries over to the next).
        key(current) {
            when (current) {
                is CatalogueSheet.FoodDetail -> {
                    val food = foods.firstOrNull { it.id == current.id } ?: savedFood?.takeIf { it.id == current.id }
                    if (food != null) FoodDetailSheet(food, close,
                        onPin = { meals.setPinned(food, !food.pinned) },
                        onEdit = { sheet = CatalogueSheet.FoodEdit(food.id) },
                        onLog = { sheet = null; onLog(MealLogRequest.Ingredient(food.id)) })
                }
                is CatalogueSheet.FoodEdit -> {
                    val food = current.id?.let { id -> foods.firstOrNull { it.id == id } }
                    SheetFrame(stringResource(if (food == null) R.string.catalogue_add_ingredient_title else R.string.catalogue_edit_ingredient_title), onClose = close) {
                        SheetScroll {
                            FoodEditor(
                                food = food,
                                initialName = current.draft?.name.orEmpty(),
                                initialBrand = current.draft?.brand.orEmpty(),
                                // Kept, so scanning it again finds this ingredient.
                                initialSource = current.draft?.barcode?.let { FoodSource(FoodSourceType.PACKAGING, externalId = it) },
                                initialFacts = current.draft?.reading?.facts(),
                                initialServings = current.draft?.reading?.servings(stringResource(R.string.food_default_serving)).orEmpty(),
                                notes = current.draft?.reading?.notes().orEmpty(),
                                onCancel = { sheet = food?.let { CatalogueSheet.FoodDetail(it.id) } },
                                onSave = { built ->
                                    savedFood = built
                                    meals.saveFood(built)
                                    sheet = CatalogueSheet.FoodDetail(built.id)
                                },
                                onDelete = food?.let { f -> { meals.deleteFood(f.id); sheet = null } },
                            )
                        }
                    }
                }
                is CatalogueSheet.MealDetail -> {
                    val meal = savedMeals.firstOrNull { it.id == current.id } ?: savedMeal?.takeIf { it.id == current.id }
                    if (meal != null) SavedMealDetailSheet(meal, foodMap, close,
                        onPin = { meals.setPinned(meal, !meal.pinned) },
                        onEdit = { sheet = CatalogueSheet.MealEdit(meal.id) },
                        onLog = { sheet = null; onLog(MealLogRequest.Recipe(meal.id)) })
                }
                is CatalogueSheet.MealEdit -> {
                    val meal = current.id?.let { id -> savedMeals.firstOrNull { it.id == id } }

                    SheetFrame(
                        stringResource(
                            if (meal == null)
                                R.string.catalogue_new_recipe_title
                            else R.string.catalogue_edit_recipe_title),
                        onClose = close) {

                        SavedMealEditor(
                            meal, foods, foodMap,
                            onCancel = { sheet = meal?.let { CatalogueSheet.MealDetail(it.id) } },
                            onSave = { built ->
                                savedMeal = built
                                meals.saveSavedMeal(built)
                                sheet = CatalogueSheet.MealDetail(built.id)
                            },
                            onDelete = meal?.let { m -> { meals.deleteSavedMeal(m.id); sheet = null } },
                        )
                    }
                }
                is CatalogueSheet.ReferenceDetail -> ReferenceFoodSheet(current.match, meals, close,
                    onAdded = { added ->
                        savedFood = added
                        sheet = CatalogueSheet.FoodDetail(added.id)
                    },
                    onLog = { added ->
                        sheet = null
                        onLog(MealLogRequest.Ingredient(added.id))
                    })
                is CatalogueSheet.BarcodeDetail -> BarcodeSheet(current.code, current.scanned, meals, close,
                    onAdded = { added ->
                        savedFood = added
                        sheet = CatalogueSheet.FoodDetail(added.id)
                    },
                    onLog = { added ->
                        sheet = null
                        onLog(MealLogRequest.Ingredient(added.id))
                    },
                    onAddYourself = { draft -> sheet = CatalogueSheet.FoodEdit(null, draft) },
                    onScanPanel = scanPanel,
                    onScanAgain = scan)
                null -> Unit
            }
        }
    }

    // The heading, date and buttons stay where they are; only the page below them changes, sliding in from the side
    // it's going to (a quarter of the way) as it fades, over the navigation timing. Each page starts at the top.
    val scroll = rememberScrollState()
    LaunchedEffect(page) { scroll.scrollTo(0) }
    RabbitScreen(
        stringResource(R.string.screen_snacks),
        today,
        modifier,
        onOpenSettings = onOpenSettings,
        scrollState = scroll) {

        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val forward = targetState != null
                val slide = tween<androidx.compose.ui.unit.IntOffset>(RabbitMotion.NAV, easing = RabbitMotion.ContentEase)
                val fade = tween<Float>(RabbitMotion.CONTENT, easing = RabbitMotion.Standard)
                (slideInHorizontally(slide) { if (forward) it / 4 else -it / 4 } + fadeIn(fade)) togetherWith
                    (slideOutHorizontally(slide) { if (forward) -it / 4 else it / 4 } + fadeOut(fade)) using
                    SizeTransform(clip = false)
            },
            label = "snacksPage",
        ) { shownPage ->
        Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        if (shownPage != null) BackToCatalogue { open(null) }

        when (shownPage) {
            null -> CataloguePage(
                ingredients = foods.size,
                recipes = savedMeals.size,
                onOpen = open,
                onScan = scan,
                onScanPanel = { scanPanel(FoodDraft(null, null, null)) })

            CatalogueSection.FOODS -> RabbitCard(
                stringResource(R.string.catalogue_ingredients_title),
                spacing = 5.dp,
                headerAction = { AddButton(stringResource(R.string.catalogue_add_ingredient)) { sheet = CatalogueSheet.FoodEdit(null) } }) {

                CardAbout(stringResource(R.string.catalogue_ingredients_about))

                // The search shows even before there are ingredients: the Australian Food Database and Open Food Facts'
                // packaged foods (through the Rabbit server) are searched too, below your own.
                val q = query.trim()
                LaunchedEffect(q) { meals.searchReference(q) }
                val searchingReference = referenceSearch != ReferenceSearch.Idle && q.length >= ReferenceFoods.MIN_QUERY

                CompactField(
                    "",
                    query,
                    { query = it },
                    placeholder = stringResource(R.string.catalogue_search_ingredients),
                    numeric = false)

                if (foods.isEmpty()) {
                    if (q.isEmpty()) {
                        // With a server, a first-time empty list points at Restore from Server (e.g. on a new phone).
                        if (LocalAppSettings.current.serverConfigured)
                            Box(Modifier.clickable(role = Role.Button, onClick = onOpenSettings)) {
                                EmptyText(stringResource(R.string.catalogue_no_ingredients_restore))
                            }
                        else EmptyText(stringResource(R.string.catalogue_no_ingredients))
                    }
                    else if (!searchingReference) EmptyText(stringResource(R.string.catalogue_no_match, q))
                } else {
                    // Pinned first, then the ones eaten most recently, then by name.
                    val rank = recent.withIndex().associate { (i, id) -> id to i }
                    val results = foods.filter {
                        q.isEmpty() ||
                        it.name.contains(q, ignoreCase = true) ||
                        it.brand?.contains(q, ignoreCase = true) == true
                    }.sortedWith(
                        compareByDescending<Food> { it.pinned }
                            .thenBy { rank[it.id] ?: Int.MAX_VALUE }
                            .thenBy { it.name.lowercase() })

                    if (results.isEmpty())
                        EmptyText(stringResource(if (searchingReference) R.string.catalogue_no_local_match else R.string.catalogue_no_match, q))

                    if (results.isNotEmpty()) CardScrollList {
                        results.forEachIndexed { i, food ->
                            if (i > 0)
                                DashedSeparator()

                            CatalogueRow(
                                food.name,
                                food.caption(),
                                food.pinned) {
                                    sheet = CatalogueSheet.FoodDetail(food.id)
                            }
                        }
                    }
                }

                // A food already added opens as the ingredient it became, not a second copy.
                val openReference: (ReferenceFoodMatch) -> Unit = { match ->
                    sheet = foods.firstOrNull { it.isFrom(match) }?.let { CatalogueSheet.FoodDetail(it.id) }
                        ?: CatalogueSheet.ReferenceDetail(match)
                }
                ReferenceResults(referenceSearch, q, foods, ReferenceSource.DATABASE, openReference)
                ReferenceResults(packagedSearch, q, foods, ReferenceSource.PACKAGED, openReference)
            }

            CatalogueSection.SAVED_MEALS -> RabbitCard(
                stringResource(R.string.catalogue_recipes_title),
                spacing = 5.dp,
                headerAction = { AddButton(stringResource(R.string.catalogue_add_recipe)) { sheet = CatalogueSheet.MealEdit(null) } }) {

                CardAbout(stringResource(R.string.catalogue_recipes_about))

                if (savedMeals.isEmpty()) {
                    EmptyText(
                        stringResource(
                            if (foods.isEmpty())
                                R.string.catalogue_no_recipes_no_ingredients
                            else R.string.catalogue_no_recipes)
                    )
                } else {
                    val q = query.trim()

                    CompactField(
                        "",
                        query,
                        { query = it },
                        placeholder = stringResource(R.string.catalogue_search_recipes),
                        numeric = false)

                    val results = savedMeals.filter {
                        q.isEmpty() ||
                        it.name.contains(q, ignoreCase = true)
                    }

                    if (results.isEmpty())
                        EmptyText(stringResource(R.string.catalogue_no_match, q))

                    CardScrollList {
                        results.forEachIndexed { i, meal ->
                            if (i > 0)
                                DashedSeparator()

                            CatalogueRow(
                                meal.name,
                                meal.caption(foodMap),
                                meal.pinned) {
                                    sheet = CatalogueSheet.MealDetail(meal.id)
                            }
                        }
                    }
                }
            }
        }

        NoticeBox(
            stringResource(R.string.catalogue_copies_title),
            stringResource(R.string.catalogue_copies_text),
        )
        }
        }
    }
}

/** "‹ Catalogue", at the top of the Ingredients and Recipes pages (it moves with the page). */
@Composable
private fun BackToCatalogue(onClick: () -> Unit) {
    Row(
        Modifier
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.catalogue_back), onClick = onClick)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(Icons.NavigateLeft, contentDescription = null, tint = RabbitColors.ForegroundMiddleGrey, modifier = Modifier.size(18.dp))
        Text(stringResource(R.string.catalogue_link), style = RabbitType.Date, color = RabbitColors.ForegroundMiddleGrey)
    }
}

/** The Catalogue page: Ingredients and Recipes, each with how many there are, opening their pages. */
@Composable
private fun CataloguePage(ingredients: Int, recipes: Int, onOpen: (CatalogueSection) -> Unit, onScan: () -> Unit, onScanPanel: () -> Unit) {
    RabbitCard(stringResource(R.string.catalogue_title), spacing = 5.dp) {
        CatalogueLink(Icons.Snack, stringResource(CatalogueSection.FOODS.label), stringResource(R.string.catalogue_ingredients_subtitle), ingredients) { onOpen(CatalogueSection.FOODS) }
        DashedSeparator()
        CatalogueLink(Icons.Meal, stringResource(CatalogueSection.SAVED_MEALS.label), stringResource(R.string.catalogue_recipes_subtitle), recipes) { onOpen(CatalogueSection.SAVED_MEALS) }
        DashedSeparator()
        // Opens the scanner; a pack you've saved opens as your ingredient, others are looked up in Open Food Facts.
        CatalogueLink(Icons.Barcode, stringResource(R.string.barcode_scan), stringResource(R.string.catalogue_scan_subtitle), 0, onScan)
        DashedSeparator()
        // Reads a pack's nutrition information panel into a new ingredient, to check and save.
        CatalogueLink(Icons.Scan, stringResource(R.string.panel_scan), stringResource(R.string.catalogue_panel_subtitle), 0, onScanPanel)
    }
}

/** A Catalogue page row: its icon tile, name and description, how many there are, and a chevron. */
@Composable
private fun CatalogueLink(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    count: Int,
    onClick: () -> Unit,
) {
    ListRow(
        icon,
        title,
        subtitle,
        modifier = Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.action_open_item, title), onClick = onClick),
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (count > 0) RowValue(count.toString())
                Icon(
                    Icons.NavigateRight,
                    contentDescription = null,
                    tint = RabbitColors.ForegroundMiddleGrey,
                    modifier = Modifier.padding(end = 10.dp).size(18.dp))
            }
        },
    )
}

/** The grey line under an Ingredients or Recipes card title saying what they are. */
@Composable
private fun CardAbout(text: String) {
    Text(
        text,
        style = RabbitType.RowSubtitle,
        color = RabbitColors.ForegroundMiddleGrey,
        modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 5.dp))
}

/** The + in an Ingredients or Recipes card's header (a 48 dp target around the 24 dp icon). */
@Composable
private fun AddButton(label: String, onClick: () -> Unit) = HeaderIconButton(MaterialIcons.Rounded.Add, label, onClick)

/** A card header's icon button: the icon at the end of a comfortable tap target. */
@Composable
private fun HeaderIconButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = 48.dp, height = 30.dp)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.CenterEnd) {

        Icon(
            icon,
            contentDescription = label,
            tint = RabbitColors.ForegroundSecondary,
            modifier = Modifier.size(24.dp))
    }
}

/** "Per 100 g", "Per 1 bar (30 g)". */
@Composable
private fun Food.perLabel(): String {
    val serving = facts.perServing
    return if (facts.perUnit == QuantityUnit.SERVING && serving != null) {
        serving.amount?.let {
            stringResource(R.string.catalogue_per_serving_weight, serving.label,
                stringResource(R.string.quantity_measure, number(it), stringResource(serving.unit?.short ?: R.string.unit_grams)))
        } ?: stringResource(R.string.catalogue_per, serving.label)
    } else stringResource(R.string.catalogue_per,
        stringResource(R.string.quantity_measure, number(facts.perAmount), stringResource(facts.perUnit.short)))
}

/** The black "Log it" button, then Pin (or Unpin) and Edit side by side. */
@Composable
private fun DetailActions(pinned: Boolean, onPin: () -> Unit, onEdit: () -> Unit, onLog: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PinButton(pinned, onPin, Modifier.weight(1f))
            SecondaryButton(stringResource(R.string.action_edit), onEdit, Modifier.weight(1f))
        }
        PrimarySmallButton(stringResource(R.string.catalogue_log_it), onClick = onLog)
    }
}

/** The grey 48 dp "Pin" / "Unpin" button, with the pin icon. Pinned items stay at the top of their lists. */
@Composable
private fun PinButton(pinned: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .height(48.dp)
            .clip(RabbitShapes.IconTile)
            .background(RabbitColors.BackgroundMiddleGrey)
            .toggleable(value = pinned, role = Role.Switch, onValueChange = { onClick() }),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Pinned, contentDescription = null, tint = RabbitColors.ForegroundSecondary, modifier = Modifier.size(18.dp))
        Text(stringResource(if (pinned) R.string.catalogue_unpin else R.string.catalogue_pin), style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
    }
}

/** An ingredient's definition: where its values came from, its nutrition as given, its servings, and Log it / Pin / Edit. */
@Composable
private fun FoodDetailSheet(food: Food, onClose: () -> Unit, onPin: () -> Unit, onEdit: () -> Unit, onLog: () -> Unit) {
    SheetFrame(stringResource(R.string.catalogue_ingredient_title), onClose = onClose) {
        SheetScroll {
            Text(food.name, style = RabbitType.SummaryValue, color = RabbitColors.ForegroundSecondary)
            listOfNotNull(food.brand, food.sourceText()).takeIf { it.isNotEmpty() }?.let { SheetHintText(it.joinToString(UiText.SEPARATOR)) }
            SheetSection(food.perLabel().uppercase())
            NutritionSummary(food.factsTotals(), showDetails = true)
            ServingRows(food.servings)
            DetailActions(food.pinned, onPin, onEdit, onLog)
            SheetHintText(stringResource(R.string.catalogue_ingredient_log_note))
        }
    }
}

/** A recipe: its ingredients per serving, the nutrition of one serving, and Log it / Pin / Edit. */
@Composable
private fun SavedMealDetailSheet(
    meal: SavedMeal, foods: Map<String, Food>, onClose: () -> Unit, onPin: () -> Unit, onEdit: () -> Unit, onLog: () -> Unit,
) {
    val perServing = meal.itemsFor(1.0, foods)
    SheetFrame(stringResource(R.string.catalogue_recipe_title), onClose = onClose) {
        SheetScroll {
            Text(meal.name, style = RabbitType.SummaryValue, color = RabbitColors.ForegroundSecondary)
            SheetHintText(
                pluralStringResource(R.plurals.recipe_ingredient_count, meal.items.size, meal.items.size) + UiText.SEPARATOR +
                    pluralStringResource(R.plurals.recipe_makes_servings, if (meal.yieldServings == 1.0) 1 else 2, meal.yieldServings.field())
            )
            SheetSection(stringResource(R.string.recipe_per_serving))
            NutritionSummary(meal.perServing(foods), showDetails = true)
            SheetSection(stringResource(R.string.recipe_ingredients_one_serving))
            for (item in perServing) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
                        Text(listOfNotNull(item.brand, item.quantity.describe().resolve()).joinToString(UiText.SEPARATOR),
                            style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
                    }
                    Text(carbsText(item.nutrients[Nutrient.CARBOHYDRATE]),
                        style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundSecondary)
                }
            }
            if (perServing.size < meal.items.size) {
                SheetHintText(pluralStringResource(R.plurals.recipe_missing_ingredients, meal.items.size - perServing.size, meal.items.size - perServing.size))
            }
            meal.notes?.takeIf { it.isNotBlank() }?.let { SheetHintText(it) }
            DetailActions(meal.pinned, onPin, onEdit, onLog)
            SheetHintText(stringResource(R.string.catalogue_recipe_log_note))
        }
    }
}

/**
 * Creates or edits a recipe (a saved meal): its name, how many servings it makes, then a search to add ingredients
 * and, under it, the ingredients chosen with their amounts for the whole recipe (so the search stays put as the list
 * grows). Shows one serving's nutrition. Saving changes the definition only; nothing is logged.
 */
@Composable
private fun SavedMealEditor(
    meal: SavedMeal?,
    foods: List<Food>,
    foodMap: Map<String, Food>,
    onCancel: () -> Unit,
    onSave: (SavedMeal) -> Unit,
    onDelete: (() -> Unit)?,
) {
    var name by remember { mutableStateOf(meal?.name.orEmpty()) }
    var yieldText by remember { mutableStateOf(meal?.yieldServings?.field() ?: "1") }
    val lines = remember {
        mutableStateListOf<BasketLine>().apply {
            meal?.items?.forEach { i -> foodMap[i.foodId]?.snapshot(i.quantity)?.let { add(BasketLine(it)) } }
        }
    }
    // Ingredients that can't be shown (their food can't be measured that way any more) are kept as they were.
    val unresolved = remember { meal?.items?.filter { i -> foodMap[i.foodId]?.snapshot(i.quantity) == null }.orEmpty() }
    var query by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf(false) }

    val servings = yieldText.amount()?.takeIf { it > 0 && it <= 100 }
    val valid = name.isNotBlank() && servings != null && (lines.isNotEmpty() || unresolved.isNotEmpty()) && lines.all { it.valid }

    fun build(): SavedMeal {
        val now = Instant.now()
        return SavedMeal(
            id = meal?.id ?: UUID.randomUUID().toString(),
            name = name.trim(),
            notes = meal?.notes,
            pinned = meal?.pinned ?: false,
            yieldServings = servings ?: 1.0,
            items = lines.mapNotNull { l -> l.item.foodId?.let { SavedMealItem(it, l.item.quantity) } } + unresolved,
            lastUsedAt = meal?.lastUsedAt,
            createdAt = meal?.createdAt ?: now,
            updatedAt = now,
        )
    }

    SheetScroll {
        CompactField(stringResource(R.string.food_name), name, { name = it }, placeholder = stringResource(R.string.recipe_name_placeholder), numeric = false)
        CompactField(stringResource(R.string.recipe_yield), yieldText, { yieldText = it }, placeholder = "1")
        if (servings == null) SheetHintText(stringResource(R.string.recipe_yield_invalid))

        SheetSection(stringResource(R.string.recipe_add_ingredients))
        if (foods.isEmpty()) {
            SheetHintText(stringResource(R.string.recipe_needs_ingredients))
        } else {
            CompactField("", query, { query = it }, placeholder = stringResource(R.string.catalogue_search_ingredients), numeric = false)
            val q = query.trim()
            val results = foods
                .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) || it.brand?.contains(q, ignoreCase = true) == true }
                .take(if (q.isEmpty()) 6 else 12)
            if (results.isEmpty()) SheetHintText(stringResource(R.string.catalogue_no_match, q))
            for (food in results) {
                val start = food.quantityOptions().let { o -> o.firstOrNull { it.unit == QuantityUnit.SERVING } ?: o.firstOrNull() }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(enabled = start != null, role = Role.Button, onClickLabel = stringResource(R.string.recipe_add_item, food.name)) {
                            start?.let(food::snapshot)?.let { lines.add(BasketLine(it)) }
                            query = ""
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(food.name, style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
                        Text(food.caption(), style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
                    }
                    if (start != null) SmallIconButton(MaterialIcons.Rounded.Add, stringResource(R.string.recipe_add_item, food.name), {
                        food.snapshot(start)?.let { lines.add(BasketLine(it)) }
                        query = ""
                    })
                }
            }
        }

        SheetSection(stringResource(R.string.recipe_whole)) {
            Text(pluralStringResource(R.plurals.recipe_item_count, lines.size + unresolved.size, lines.size + unresolved.size),
                style = RabbitType.SheetHint, color = RabbitColors.ForegroundMiddleGrey)
        }
        if (lines.isEmpty() && unresolved.isEmpty()) SheetHintText(stringResource(R.string.recipe_empty))
        for (line in lines.toList()) {
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(line.item.name, style = RabbitType.RowTitle, color = RabbitColors.ForegroundSecondary)
                    Text(carbsText(line.item.nutrients[Nutrient.CARBOHYDRATE]),
                        style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
                }
                SmallIconButton(MaterialIcons.Rounded.Close, stringResource(R.string.meal_remove_item, line.item.name), { lines.remove(line) })
            }
            AmountFields(line)
        }
        if (unresolved.isNotEmpty()) {
            SheetHintText(pluralStringResource(R.plurals.recipe_unresolved, unresolved.size, unresolved.size))
        }

        if (servings != null && lines.isNotEmpty()) {
            SheetSection(stringResource(R.string.recipe_one_serving))
            val whole = MealEntry.totalsOf(lines.map { it.item })
            NutritionSummary(NutritionTotals(whole.nutrients.scaled(1 / servings), whole.incomplete, whole.carbBasis), showDetails = false)
        }
        SheetHintText(stringResource(R.string.recipe_amounts_note))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            SecondaryButton(stringResource(R.string.action_cancel), onCancel, Modifier.weight(1f))
            PrimarySmallButton(stringResource(R.string.recipe_save), enabled = valid, modifier = Modifier.weight(1f)) { onSave(build()) }
        }
        if (onDelete != null) {
            SecondaryButton(stringResource(if (confirmDelete) R.string.recipe_tap_again_to_remove else R.string.recipe_remove), {
                if (confirmDelete) onDelete() else confirmDelete = true
            })
            SheetHintText(stringResource(R.string.recipe_copies_note))
        }
    }
}

/** A food's servings with their weights, under a SERVINGS heading; nothing when it has none. */
@Composable
private fun ServingRows(servings: List<Serving>) {
    if (servings.isEmpty()) return
    SheetSection(stringResource(R.string.food_servings))
    for (s in servings) {
        Row {
            Text(s.label, style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundSecondary, modifier = Modifier.weight(1f))
            Text(s.amount?.let { a -> s.unit?.let { stringResource(R.string.quantity_measure, number(a), stringResource(it.short)) } ?: number(a) }
                ?: stringResource(R.string.catalogue_weight_unknown),
                style = RabbitType.RowSubtitle, color = RabbitColors.ForegroundMiddleGrey)
        }
    }
}

/**
 * Under the Ingredients list: matches from the Australian Food Database (AUSNUT 2023, on the Rabbit server) for
 * what's typed, each opening its details to add or log. Hidden without a server or with fewer than two characters.
 */
@Composable
private fun ReferenceResults(
    state: ReferenceSearch,
    query: String,
    foods: List<Food>,
    source: ReferenceSource,
    onOpen: (ReferenceFoodMatch) -> Unit,
) {
    if (state == ReferenceSearch.Idle || query.length < source.minQuery) return
    // An answer for what was typed before counts as still searching.
    val shown = when (state) {
        is ReferenceSearch.Found -> state.takeIf { it.query == query }
        is ReferenceSearch.Failed -> state.takeIf { it.query == query }
        else -> null
    } ?: ReferenceSearch.Searching(query)

    SheetSection(stringResource(source.title))
    when (shown) {
        is ReferenceSearch.Found ->
            if (shown.matches.isEmpty()) EmptyText(stringResource(source.noMatch, query))
            else CardScrollList(maxHeight = 320.dp) {
                shown.matches.forEachIndexed { i, match ->
                    if (i > 0) DashedSeparator()
                    CatalogueRow(match.name, match.caption(foods.any { it.isFrom(match) }), pinned = false) { onOpen(match) }
                }
            }
        is ReferenceSearch.Failed -> EmptyText(stringResource(
            if (source == ReferenceSource.PACKAGED) shown.problem.packagedMessage() else shown.problem.message()))
        else -> EmptyText(stringResource(R.string.reference_searching))
    }
    Text(
        stringResource(source.attribution),
        style = RabbitType.SheetHint,
        color = RabbitColors.ForegroundMiddleGrey,
        modifier = Modifier.padding(horizontal = 4.dp))
}

/** The two searches under the Ingredients list: the Australian Food Database, and Open Food Facts' packaged foods. */
private enum class ReferenceSource(
    val minQuery: Int,
    @androidx.annotation.StringRes val title: Int,
    @androidx.annotation.StringRes val noMatch: Int,
    @androidx.annotation.StringRes val attribution: Int,
) {
    DATABASE(ReferenceFoods.MIN_QUERY, R.string.reference_section_title, R.string.reference_no_match, R.string.reference_attribution_short),
    PACKAGED(ReferenceFoods.MIN_PACKAGED_QUERY, R.string.packaged_section_title, R.string.packaged_no_match, R.string.packaged_attribution_short),
}

/**
 * "46g carbs per 100 g · AUSNUT 2023" (a packaged food gives its brand instead, under its own heading), and "In your
 * ingredients" once it's been added.
 */
@Composable
private fun ReferenceFoodMatch.caption(added: Boolean): String = listOfNotNull(
    carbohydratePer100?.let {
        stringResource(R.string.reference_carbs_per_100, amountText(it, Nutrient.CARBOHYDRATE)!!.resolve(), referenceUnit)
    },
    if (provider == ReferenceFoods.OPEN_FOOD_FACTS) brand else providerLabel,
    if (added) stringResource(R.string.reference_added) else null,
).joinToString(UiText.SEPARATOR)

/**
 * A food from the Australian Food Database: its nutrition per 100 g and servings, fetched from the Rabbit server,
 * with Add to ingredients and Log it. Both save it as your own ingredient first (a copy that later releases of the
 * database never change), so a logged meal records where it came from.
 */
@Composable
private fun ReferenceFoodSheet(
    match: ReferenceFoodMatch,
    meals: MealLogViewModel,
    onClose: () -> Unit,
    onAdded: (Food) -> Unit,
    onLog: (Food) -> Unit,
) {
    var preview by remember { mutableStateOf<ReferencePreview?>(null) }
    var problem by remember { mutableStateOf<ReferenceProblem?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(match, attempt) {
        problem = null
        try {
            preview = meals.previewReference(match)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = ReferenceFoods.problem(e)
        }
    }

    val packaged = match.provider == ReferenceFoods.OPEN_FOOD_FACTS
    SheetFrame(stringResource(if (packaged) R.string.barcode_title else R.string.reference_food_title), onClose = onClose) {
        SheetScroll {
            ReferenceHeading(match.name, listOf(match.brand, match.providerLabel, match.foodGroup))
            val shown = preview
            val failed = problem
            when {
                shown != null -> ReferencePreviewDetails(shown, meals, onAdded, onLog)
                failed != null -> {
                    SheetHintText(stringResource(failed.message()))
                    SecondaryButton(stringResource(R.string.reference_retry), { attempt++ })
                }
                else -> SheetHintText(stringResource(R.string.reference_loading))
            }
        }
    }
}

/** A reference food's name, and what it is ("AUSNUT 2023 · Dairy milk"). */
@Composable
private fun ReferenceHeading(name: String, about: List<String?>) {
    Text(name, style = RabbitType.SummaryValue, color = RabbitColors.ForegroundSecondary)
    val details = about.filterNotNull()
    if (details.isNotEmpty()) SheetHintText(details.joinToString(UiText.SEPARATOR))
}

/** A fetched reference food's nutrition and servings, with Add to ingredients and Log it, and its credit. */
@Composable
private fun ReferencePreviewDetails(shown: ReferencePreview, meals: MealLogViewModel, onAdded: (Food) -> Unit, onLog: (Food) -> Unit) {
    var busy by remember { mutableStateOf(false) }
    SheetSection(shown.food.perLabel().uppercase())
    NutritionSummary(shown.food.factsTotals(), showDetails = true)
    ServingRows(shown.food.servings)
    shown.description?.let { SheetHintText(it) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
        SecondaryButton(stringResource(R.string.reference_add), {
            busy = true
            meals.addReference(shown, onAdded)
        }, enabled = !busy)
        PrimarySmallButton(stringResource(R.string.catalogue_log_it), enabled = !busy) {
            busy = true
            meals.addReference(shown, onLog)
        }
    }
    SheetHintText(stringResource(R.string.reference_copy_note))
    if (shown.attribution.isNotBlank()) SheetHintText(shown.attribution)
}

/**
 * A scanned barcode (one not already in Ingredients), looked up in Open Food Facts through the Rabbit server: found,
 * it shows like a database food, to add or log; not there (or there without nutrition), it offers to add the
 * ingredient from the pack's label, keeping the barcode (and the name and brand, if Open Food Facts had them).
 * [code] is null when what was scanned isn't a product barcode, and [scanned] when the scanner couldn't start.
 */
@Composable
private fun BarcodeSheet(
    code: String?,
    scanned: String?,
    meals: MealLogViewModel,
    onClose: () -> Unit,
    onAdded: (Food) -> Unit,
    onLog: (Food) -> Unit,
    onAddYourself: (FoodDraft) -> Unit,
    onScanPanel: (FoodDraft) -> Unit,
    onScanAgain: () -> Unit,
) {
    val available = meals.barcodeLookupAvailable
    var result by remember { mutableStateOf<BarcodeResult?>(null) }
    var problem by remember { mutableStateOf<ReferenceProblem?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(code, attempt) {
        if (code == null || !available) return@LaunchedEffect
        problem = null
        try {
            result = meals.lookupBarcode(code)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = ReferenceFoods.problem(e)
        }
    }

    SheetFrame(stringResource(R.string.barcode_title), onClose = onClose) {
        SheetScroll {
            val found = result as? BarcodeResult.Found
            if (scanned == null) {
                SheetHintText(stringResource(R.string.barcode_scanner_failed))
                SecondaryButton(stringResource(R.string.reference_retry), onScanAgain)
            } else if (code == null || result == BarcodeResult.Invalid) {
                SheetHintText(stringResource(R.string.barcode_invalid, scanned))
                SecondaryButton(stringResource(R.string.barcode_scan_again), onScanAgain)
            } else if (found != null) {
                val preview = found.preview
                ReferenceHeading(preview.food.name, listOf(preview.food.brand, preview.match.providerLabel, preview.match.foodGroup))
                ReferencePreviewDetails(preview, meals, onAdded, onLog)
            } else {
                val missing = result as? BarcodeResult.NotFound
                val failed = problem
                ReferenceHeading(missing?.name ?: stringResource(R.string.barcode_label, code), listOf(missing?.brand))
                when {
                    !available -> SheetHintText(stringResource(R.string.barcode_no_server))
                    missing != null -> SheetHintText(
                        if (missing.name != null) stringResource(R.string.barcode_no_nutrition, missing.name)
                        else stringResource(R.string.barcode_not_found))
                    failed != null -> {
                        SheetHintText(stringResource(failed.barcodeMessage()))
                        SecondaryButton(stringResource(R.string.reference_retry), { attempt++ })
                    }
                    else -> SheetHintText(stringResource(R.string.barcode_looking_up))
                }
                // The fallback, even while Open Food Facts is still being asked: read the pack's nutrition panel (or
                // type it in), keeping the barcode.
                val draft = FoodDraft(code, missing?.name, missing?.brand)
                PrimarySmallButton(stringResource(R.string.barcode_scan_panel)) { onScanPanel(draft) }
                SecondaryButton(stringResource(R.string.barcode_add_yourself), { onAddYourself(draft) })
            }
        }
    }
}

/** The one line shown when a reference search or fetch didn't work. */
private fun ReferenceProblem.message(): Int = when (this) {
    ReferenceProblem.OFFLINE -> R.string.reference_offline
    ReferenceProblem.NOT_BUILT -> R.string.reference_not_built
    ReferenceProblem.UPSTREAM -> R.string.reference_upstream
    ReferenceProblem.FAILED -> R.string.reference_failed
}

/** The same, for the packaged-food search. */
private fun ReferenceProblem.packagedMessage(): Int = when (this) {
    ReferenceProblem.OFFLINE -> R.string.packaged_offline
    ReferenceProblem.UPSTREAM -> R.string.reference_upstream
    ReferenceProblem.NOT_BUILT, ReferenceProblem.FAILED -> R.string.packaged_failed
}

/** The same, for a barcode lookup. */
internal fun ReferenceProblem.barcodeMessage(): Int = when (this) {
    ReferenceProblem.OFFLINE -> R.string.barcode_offline
    ReferenceProblem.UPSTREAM -> R.string.reference_upstream
    ReferenceProblem.NOT_BUILT, ReferenceProblem.FAILED -> R.string.barcode_failed
}
