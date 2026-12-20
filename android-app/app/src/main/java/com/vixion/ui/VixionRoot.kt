package com.vixion.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.vixion.recorder.RecorderScreen

@Composable
fun VixionRoot(viewModel: VixionViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.screen != Screen.CAPTURE || state.phase != Phase.IDLE) {
        when (state.screen) {
            Screen.CAPTURE -> viewModel.cancelSweep()
            Screen.RESULT -> viewModel.requestNewCapture()
            Screen.SETTINGS -> viewModel.closeSettings()
            Screen.ONBOARDING -> viewModel.finishOnboarding()
            Screen.CREDITS -> viewModel.closeCredits()
            Screen.RECORDER -> viewModel.closeRecorder()
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (state.screen) {
            Screen.CAPTURE -> CaptureScreen(viewModel)
            Screen.RESULT -> ResultScreen(viewModel)
            Screen.SETTINGS -> SettingsScreen(viewModel)
            Screen.ONBOARDING -> OnboardingScreen(viewModel::finishOnboarding)
            Screen.CREDITS -> CreditsScreen(onBack = viewModel::closeCredits)
            Screen.RECORDER -> RecorderScreen(onBack = viewModel::closeRecorder)
        }
    }
}
