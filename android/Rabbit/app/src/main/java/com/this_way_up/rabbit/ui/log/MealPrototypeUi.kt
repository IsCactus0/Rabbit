package com.this_way_up.rabbit.ui.log

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType

/** Meal prototype's .solid and .outline: 10 dp radius, with 19/15 sp labels. */
@Composable
internal fun MealPrototypeButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    outlined: Boolean = false,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = if (outlined) 49.dp else 57.dp)
            .clip(shape)
            .background(if (outlined) Color.White else Color.Black)
            .then(if (outlined) Modifier.border(1.dp, Color(0xFFDDDDDD), shape) else Modifier)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = RabbitType.RowTitle.copy(fontSize = if (outlined) 16.sp else 21.sp,
                fontWeight = FontWeight.Normal),
            color = if (outlined) Color.Black else if (enabled) Color.White else Color(0xFFAAAAAA),
        )
    }
}

/** v14 .fieldlabel and .sheetinput/.field: no extra Material text-field padding. */
@Composable
internal fun MealPrototypeInput(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    numeric: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (label.isNotBlank()) {
            Text(
                label.uppercase(),
                style = RabbitType.SheetHint.copy(fontSize = 11.sp, fontWeight = FontWeight.Normal),
                color = Color(0xFF777777),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = RabbitType.RowTitle.copy(fontSize = 16.sp, color = Color.Black),
            cursorBrush = SolidColor(Color.Black),
            keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 45.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(RabbitColors.BackgroundMiddleGrey)
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        Text(placeholder, style = RabbitType.RowTitle.copy(fontSize = 16.sp),
                            color = RabbitColors.ForegroundMiddleGrey)
                    }
                    inner()
                }
            },
        )
    }
}
