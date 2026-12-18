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
    BackHandler(enabled = state.screen != Screen.CAPTURE) {
        when (state.screen) {
            Screen.CREDITS -> viewModel.closeCredits()
            Screen.RECORDER -> viewModel.closeRecorder()
            else -> viewModel.newCapture()
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        when (state.screen) {
            Screen.CAPTURE -> CaptureScreen(viewModel)
            Screen.RESULT -> ResultScreen(viewModel)
            Screen.CREDITS -> CreditsScreen(onBack = viewModel::closeCredits)
            Screen.RECORDER -> RecorderScreen(onBack = viewModel::closeRecorder)
        }
    }
}
