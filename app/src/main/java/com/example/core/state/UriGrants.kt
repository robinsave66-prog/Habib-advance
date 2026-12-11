package com.example.core.state

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Takes a persistable read grant for a picker URI where one was offered,
 * so state restored after process death / reboot can still open it.
 * Silently no-ops for URIs that do not support persistable grants
 * (file://, photo-picker, intent URIs).
 */
fun Context.takePersistableReadGrant(uri: Uri) {
    if (uri.scheme != "content") return
    runCatching {
        contentResolver.takePersistableUriPermission(
            uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    }
}
