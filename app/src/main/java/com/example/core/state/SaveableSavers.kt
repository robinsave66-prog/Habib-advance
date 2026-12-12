package com.example.core.state

import android.net.Uri
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import java.io.File

/** Saver for nullable document URIs held in `rememberSaveable` form state. */
val NullableUriSaver = Saver<Uri?, String>(
    save = { it?.toString() ?: "" },
    restore = { if (it.isEmpty()) null else Uri.parse(it) }
)

/** Saver for Compose [Color] form state (stored as unsigned ARGB). */
val ColorSaver = Saver<Color, Long>(
    save = { it.toArgb().toLong() and 0xFFFFFFFFL },
    restore = { Color(it) }
)

/** Saver for nullable generated-file references (stored as a path). */
val NullableFileSaver = Saver<File?, String>(
    save = { it?.absolutePath ?: "" },
    restore = { if (it.isEmpty()) null else File(it) }
)
