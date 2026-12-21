package com.trizon.sui.core.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

private const val REPOSITORY_URL = "https://github.com/ActuallyTrizon/Sui"

/** Opens Sui's public repository in the browser. */
fun openRepository(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPOSITORY_URL)))
    } catch (_: ActivityNotFoundException) {
        // No browser installed: the URL is shown on the card, so nothing else to do.
    }
}
