package com.vixion.ui

import android.content.Context
import androidx.camera.view.PreviewView

/**
 * PreviewView for Compose screens. COMPATIBLE forces a TextureView: the default PERFORMANCE mode uses a SurfaceView,
 * which composites behind the window and can stay black under Compose's opaque Surface and inside scrolling columns.
 */
fun compatiblePreviewView(context: Context): PreviewView = PreviewView(context).apply {
    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
    scaleType = PreviewView.ScaleType.FILL_CENTER
}
