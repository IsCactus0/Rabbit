package com.this_way_up.rabbit.ui.log

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.R
import com.this_way_up.rabbit.food.BarcodeResult
import com.this_way_up.rabbit.food.Food
import com.this_way_up.rabbit.food.FoodSource
import com.this_way_up.rabbit.food.FoodSourceType
import com.this_way_up.rabbit.food.PanelReading
import com.this_way_up.rabbit.food.ReferenceFoods
import com.this_way_up.rabbit.food.ReferenceProblem
import com.this_way_up.rabbit.ui.catalogue.FoodDraft
import com.this_way_up.rabbit.ui.catalogue.barcodeMessage
import com.this_way_up.rabbit.ui.catalogue.facts
import com.this_way_up.rabbit.ui.catalogue.notes
import com.this_way_up.rabbit.ui.catalogue.servings
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import kotlin.coroutines.cancellation.CancellationException

/**
 * Scanning packs straight into a meal, from the Add to meal popup: the barcode scanner (or the nutrition panel
 * scanner) opens over the meal, and what it finds goes on to the usual amount step. A product doesn't have to be
 * saved to Ingredients first: it's added as a one-off copy unless "Save to Ingredients" is on. "Add and scan another"
 * adds it and opens the camera again, for a meal of several packs.
 */
internal enum class ScanKind { BARCODE, PANEL }

/** Where a scan has got to, inside the Add to meal popup. */
internal sealed interface ScanStep {
    /** A barcode not in Ingredients, looked up in Open Food Facts. [code] null: not a product barcode; [raw] null: the scanner failed. */
    data class Lookup(val code: String?, val raw: String?) : ScanStep

    /** What a nutrition panel said (or nothing, to type it in), to check before it's added; [draft] keeps the barcode and name. */
    data class Label(val draft: FoodDraft, val reading: PanelReading?) : ScanStep
}

/** The popup's scan state. The meal itself stays in the draft session. */
internal class MealScanState {
    /** The camera showing over the meal, if any. */
    var scanner by mutableStateOf<ScanKind?>(null)
    /** The scanner the current item started from, for "Add and scan another" (null when it wasn't scanned). */
    var chain by mutableStateOf<ScanKind?>(null)
    var step by mutableStateOf<ScanStep?>(null)
    /** What the panel scanner is for: a barcode Open Food Facts couldn't fill in, or nothing yet. */
    var panelDraft by mutableStateOf(FoodDraft(null, null, null))
    /** The food behind the amount step when it isn't in Ingredients (from Open Food Facts or a label). */
    var food by mutableStateOf<Food?>(null)

    fun clear() {
        step = null
        food = null
        chain = null
    }
}

/**
 * A scanned barcode that isn't in Ingredients. Found in Open Food Facts (or already added from there), it moves straight
 * on to [onFound]; otherwise it offers the nutrition panel, typing it in, or trying again.
 */
@Composable
internal fun ScannedBarcodeStep(
    step: ScanStep.Lookup,
    meals: MealLogViewModel,
    onFound: (food: Food, saved: Boolean) -> Unit,
    onScanPanel: (FoodDraft) -> Unit,
    onTypeIn: (FoodDraft) -> Unit,
    onScanAgain: () -> Unit,
) {
    val code = step.code
    val available = meals.barcodeLookupAvailable
    val found by rememberUpdatedState(onFound)
    var result by remember(step) { mutableStateOf<BarcodeResult?>(null) }
    var problem by remember(step) { mutableStateOf<ReferenceProblem?>(null) }
    var attempt by remember(step) { mutableIntStateOf(0) }
    LaunchedEffect(step, attempt) {
        if (code == null || !available) return@LaunchedEffect
        problem = null
        try {
            val answer = meals.lookupBarcode(code)
            result = answer
            if (answer is BarcodeResult.Found) {
                val preview = answer.preview
                meals.addedFrom(preview.match)?.let { found(it, true) } ?: found(preview.food, false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = ReferenceFoods.problem(e)
        }
    }

    val current = result
    when {
        step.raw == null -> {
            SheetHintText(stringResource(R.string.barcode_scanner_failed))
            PrototypeOutlineButton(stringResource(R.string.reference_retry), onClick = onScanAgain)
        }
        code == null || current == BarcodeResult.Invalid -> {
            SheetHintText(stringResource(R.string.barcode_invalid, step.raw))
            PrototypeOutlineButton(stringResource(R.string.barcode_scan_again), onClick = onScanAgain)
        }
        current is BarcodeResult.Found -> SheetHintText(stringResource(R.string.barcode_looking_up))
        else -> {
            val missing = current as? BarcodeResult.NotFound
            val failed = problem
            Text(missing?.name ?: stringResource(R.string.barcode_label, code), style = RabbitType.SummaryValue,
                color = RabbitColors.ForegroundSecondary)
            missing?.brand?.let { SheetHintText(it) }
            when {
                !available -> SheetHintText(stringResource(R.string.barcode_no_server))
                missing != null -> SheetHintText(
                    if (missing.name != null) stringResource(R.string.draft_scan_no_nutrition, missing.name)
                    else stringResource(R.string.draft_scan_not_found))
                failed != null -> SheetHintText(stringResource(failed.barcodeMessage()))
                else -> SheetHintText(stringResource(R.string.barcode_looking_up))
            }
            // The label works whatever Open Food Facts says, so it's offered while it's still being asked too.
            val draft = FoodDraft(code, missing?.name, missing?.brand)
            PrototypeDarkButton(stringResource(R.string.barcode_scan_panel)) { onScanPanel(draft) }
            PrototypeOutlineButton(stringResource(R.string.barcode_add_yourself)) { onTypeIn(draft) }
            if (failed != null) PrototypeOutlineButton(stringResource(R.string.reference_retry)) { attempt++ }
        }
    }
}

/**
 * What a nutrition panel said, in the ingredient editor, to check against the pack (or typed in) before it goes on to
 * the amount step. Nothing is saved here: [onContinue] gets the food as built.
 */
@Composable
internal fun LabelStep(step: ScanStep.Label, onBack: () -> Unit, onContinue: (Food) -> Unit) {
    val draft = step.draft
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.7f).dp)
            .verticalScroll(rememberScrollState()),
    ) {
        key(step) {
            FoodEditor(
                food = null,
                initialName = draft.name.orEmpty(),
                initialBrand = draft.brand.orEmpty(),
                // Kept, so the barcode finds it again if it's saved to Ingredients.
                initialSource = draft.barcode?.let { FoodSource(FoodSourceType.PACKAGING, externalId = it) }
                    ?: step.reading?.let { FoodSource(FoodSourceType.PACKAGING) },
                initialFacts = step.reading?.facts(),
                initialServings = step.reading?.servings(stringResource(R.string.food_default_serving)).orEmpty(),
                notes = step.reading?.notes().orEmpty(),
                onCancel = onBack,
                onSave = onContinue,
                onDelete = null,
                saveLabel = stringResource(R.string.draft_label_continue),
            )
        }
    }
}
