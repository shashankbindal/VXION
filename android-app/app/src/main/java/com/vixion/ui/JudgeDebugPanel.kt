package com.vixion.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.vixion.R
import com.vixion.pipeline.DebugArtifacts

/** Keyframe with ROI and flow vectors, depth heatmap, and measured stats, for judges to inspect the pipeline. */
@Composable
fun JudgeDebugPanel(debug: DebugArtifacts) {
    val keyframe = remember(debug) { debug.keyframe.asImageBitmap() }
    val stats = debug.stats
    val missing = stringResource(R.string.not_computed)
    val roiColor = MaterialTheme.colorScheme.tertiary
    val flowColor = MaterialTheme.colorScheme.error

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.label_judge_debug), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.debug_keyframe), style = MaterialTheme.typography.labelMedium)
        Box(Modifier.fillMaxWidth().aspectRatio(debug.keyframe.width.toFloat() / debug.keyframe.height)) {
            Image(keyframe, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.matchParentSize())
            Canvas(Modifier.matchParentSize()) {
                val sx = size.width / debug.keyframe.width
                val sy = size.height / debug.keyframe.height
                drawRect(
                    roiColor,
                    Offset(debug.roi.left * sx, debug.roi.top * sy),
                    Size(debug.roi.width * sx, debug.roi.height * sy),
                    style = Stroke(2.dp.toPx()),
                )
                debug.flow.forEach { v ->
                    drawLine(flowColor, Offset(v.x0 * sx, v.y0 * sy), Offset((v.x0 + v.dx) * sx, (v.y0 + v.dy) * sy), strokeWidth = 1.5.dp.toPx())
                }
            }
        }
        debug.heatmap?.let {
            val heatmap = remember(it) { it.asImageBitmap() }
            Text(stringResource(R.string.debug_heatmap), style = MaterialTheme.typography.labelMedium)
            Image(
                heatmap,
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxWidth().aspectRatio(it.width.toFloat() / it.height),
            )
        }
        Text(
            stringResource(
                R.string.debug_stats,
                stats.totalLatencyMs,
                stats.depthInferenceMs?.toString() ?: missing,
                stats.frameCount,
                stats.measuredFps,
                stats.borderResidualPx?.let { "%.2f".format(it) } ?: missing,
                stats.lateralTranslationPx,
                stats.quadrantsCovered,
                stats.javaHeapMb,
                stats.nativeHeapMb,
            ),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
