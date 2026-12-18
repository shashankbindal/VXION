package com.vixion.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vixion.R

@Composable
fun CreditsScreen(onBack: () -> Unit) {
    val entries = listOf(R.string.credits_opencv, R.string.credits_onnx, R.string.credits_depth, R.string.credits_camerax, R.string.credits_kotlin)
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Wordmark()
        Text(stringResource(R.string.credits_title), style = MaterialTheme.typography.headlineSmall)
        entries.forEach { Text(stringResource(it), style = MaterialTheme.typography.bodyLarge) }
        TextButton(onClick = onBack, shape = MaterialTheme.shapes.small) { Text(stringResource(R.string.action_back)) }
        Tagline()
    }
}
