package com.this_way_up.rabbit.ui.sources

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.components.DashedSeparator
import com.this_way_up.rabbit.ui.components.ListRow
import com.this_way_up.rabbit.ui.components.NoticeBox
import com.this_way_up.rabbit.ui.components.RabbitCard
import com.this_way_up.rabbit.ui.components.RabbitScreen
import com.this_way_up.rabbit.ui.components.RowValue
import com.this_way_up.rabbit.ui.theme.Icons
import com.this_way_up.rabbit.ui.theme.RabbitColors
import com.this_way_up.rabbit.ui.theme.RabbitType
import java.time.LocalDate
import androidx.compose.ui.res.stringResource
import com.this_way_up.rabbit.R

/**
 * Sources, from the Figma "Sources" frame: the Connections card, the Food data card (the nutrition databases foods
 * can be added from, with the credit their licence asks for) and the dashed "Local-first by design" note.
 * Health Connect connects when tapped and says so once it is; the other sources aren't built yet. Since the v12
 * layout it slides over the tabs from Today's Connections button, with a Back link, instead of being a tab.
 */
@Composable
fun SourcesScreen(
    today: LocalDate,
    healthConnected: Boolean,
    connecting: Boolean,
    onConnectHealth: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RabbitScreen(stringResource(R.string.screen_sources), today, modifier, onBack = onBack) {
        RabbitCard(stringResource(R.string.sources_connections)) {
            ListRow(Icons.Vitals, stringResource(R.string.sources_libre), stringResource(R.string.sources_libre_subtitle))
            DashedSeparator()
            ListRow(
                Icons.Heart,
                stringResource(R.string.settings_health_connect),
                stringResource(R.string.sources_health_connect_subtitle),
                modifier = if (healthConnected || connecting) Modifier
                    else Modifier.clickable(role = Role.Button, onClickLabel = stringResource(R.string.sources_connect_health_connect), onClick = onConnectHealth),
                trailing = { if (!healthConnected) RowValue(stringResource(if (connecting) R.string.home_connecting else R.string.home_connect)) },
            )
            DashedSeparator()
            ListRow(Icons.Database, stringResource(R.string.sources_room), stringResource(R.string.sources_room_subtitle))
            DashedSeparator()
            ListRow(Icons.RabbitApi, stringResource(R.string.sources_api), stringResource(R.string.sources_api_subtitle))
            DashedSeparator()
            ListRow(Icons.Intelligence, stringResource(R.string.sources_intelligence), stringResource(R.string.sources_intelligence_subtitle))
        }

        // Where ingredients can come from besides typing them in. Added foods are copies, so these never change
        // what's already in Snacks or logged.
        RabbitCard(stringResource(R.string.sources_food_data)) {
            ListRow(Icons.Snack, stringResource(R.string.sources_ausnut), stringResource(R.string.sources_ausnut_subtitle))
            DashedSeparator()
            ListRow(Icons.Snack, stringResource(R.string.sources_afcd), stringResource(R.string.sources_afcd_subtitle))
            DashedSeparator()
            ListRow(Icons.Meal, stringResource(R.string.sources_open_food_facts), stringResource(R.string.sources_open_food_facts_subtitle))
            Text(
                stringResource(R.string.sources_food_data_credit),
                style = RabbitType.SheetHint,
                color = RabbitColors.ForegroundMiddleGrey,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }

        // The design's note: a dashed middle grey outline (1 dp, 4 dp dashes) on black.
        NoticeBox(
            stringResource(R.string.sources_local_first),
            stringResource(R.string.sources_local_first_text),
        )
    }
}
