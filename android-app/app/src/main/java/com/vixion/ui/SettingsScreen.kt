package com.vixion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vixion.BuildConfig
import com.vixion.R
import com.vixion.net.isVerifierAddress
import com.vixion.pipeline.CaptureLabel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(viewModel: VixionViewModel) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val depthStatus by viewModel.depthStatus.collectAsStateWithLifecycle()
    val validAddress = isVerifierAddress(state.baseUrl, BuildConfig.DEBUG)
    val validValue = (state.orderValue.toIntOrNull() ?: 0) > 0

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        TextButton(onClick = viewModel::closeSettings, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.action_back))
        }
        Text(stringResource(R.string.action_settings), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)

        VixionCard(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.settings_connection), style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                state.baseUrl,
                viewModel::setBaseUrl,
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.label_base_url)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                singleLine = true,
                isError = state.baseUrl.isNotBlank() && !validAddress,
                supportingText = if (validAddress) null else {
                    { Text(stringResource(R.string.server_address_needed)) }
                },
                colors = vixionFieldColors(),
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                ServerIndicator(state.serverStatus)
                TextButton(onClick = { viewModel.checkServer() }, enabled = validAddress, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.action_check_server))
                }
            }
            OutlinedTextField(
                state.orderValue,
                viewModel::setOrderValue,
                Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.label_order_value)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                isError = !validValue,
                supportingText = if (validValue) null else {
                    { Text(stringResource(R.string.order_value_invalid)) }
                },
                colors = vixionFieldColors(),
            )
        }

        OutlinedButton(onClick = viewModel::openHelp, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text(stringResource(R.string.action_how_it_works))
        }
        TextButton(onClick = viewModel::openCredits, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.action_credits))
        }
        if (BuildConfig.DEBUG) {
            VixionCard(Modifier.fillMaxWidth()) {
                SettingsSwitch(R.string.label_developer_mode, state.developerMode, viewModel::setDeveloperMode)
                if (state.developerMode) {
                    SettingsSwitch(R.string.label_judge_debug, state.debugEnabled, viewModel::setDebugEnabled)
                    DepthStatusLine(depthStatus)
                    OutlinedTextField(
                        state.claimIdOverride,
                        viewModel::setClaimIdOverride,
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.label_claim_id_override)) },
                        singleLine = true,
                        colors = vixionFieldColors(),
                    )
                    if (viewModel.labelsAvailable) {
                        Text(stringResource(R.string.label_capture_label), style = MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptureLabel.entries.forEach { label ->
                                FilterChip(
                                    selected = state.captureLabel == label,
                                    onClick = { viewModel.setCaptureLabel(label) },
                                    label = { Text(label.wireName) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                    OutlinedButton(onClick = viewModel::openRecorder, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                        Text(stringResource(R.string.action_open_recorder))
                    }
                }
            }
        }
        Tagline()
    }
}

@Composable
private fun SettingsSwitch(label: Int, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
fun ServerIndicator(status: ServerStatus) {
    val text = when (status) {
        ServerStatus.REACHABLE -> R.string.server_reachable
        ServerStatus.CHECKING -> R.string.server_checking
        ServerStatus.UNREACHABLE -> R.string.server_unreachable
        ServerStatus.UNCONFIGURED -> R.string.server_unconfigured
    }
    val tint = if (status == ServerStatus.REACHABLE) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(Modifier.size(7.dp)) { drawCircle(tint) }
        Text(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
fun OnboardingScreen(onFinish: () -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val titles = listOf(R.string.onboard_place_title, R.string.onboard_move_title, R.string.onboard_send_title)
    val descriptions = listOf(R.string.onboard_place_text, R.string.onboard_move_text, R.string.onboard_send_text)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Wordmark()
            VixionCard(Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.onboard_progress, step + 1, titles.size), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(titles[step]), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
                Text(stringResource(descriptions[step]), style = MaterialTheme.typography.bodyLarge)
            }
        }
        Button(
            onClick = { if (step < titles.lastIndex) step++ else onFinish() },
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
        ) { Text(stringResource(if (step < titles.lastIndex) R.string.action_next else R.string.action_get_started)) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { step-- }, enabled = step > 0, modifier = Modifier.heightIn(min = 56.dp)) {
                Text(stringResource(R.string.action_back))
            }
            TextButton(onClick = onFinish, modifier = Modifier.heightIn(min = 56.dp)) { Text(stringResource(R.string.action_skip)) }
        }
    }
}
