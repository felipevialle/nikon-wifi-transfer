package com.dslrsync.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.dslrsync.app.camera.CameraError

/** Error message in the current app language. */
@Composable
fun CameraError.text(): String = message(LocalContext.current)
