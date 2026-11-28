package com.this_way_up.rabbit

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.this_way_up.rabbit.ui.theme.RabbitTheme
import androidx.compose.ui.res.stringResource

class PermissionsRationaleActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            RabbitTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.permissions_rationale_title),
                            style = MaterialTheme.typography.headlineMedium
                        )
    
                        Spacer(Modifier.height(16.dp))
    
                        Text(
                            stringResource(R.string.permissions_rationale_text)
                        )
                    }
                }
            }
        }
    }
}
