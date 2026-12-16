package com.sui.recorder.core.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
private const val SHIZUKU_WEB_URL = "https://play.google.com/store/apps/details?id=$SHIZUKU_PACKAGE"
private const val REPOSITORY_URL = "https://github.com/ActuallyTrizon/Sui"

/** Opens Sui's public repository in the browser. */
fun openRepository(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPOSITORY_URL)))
    } catch (_: ActivityNotFoundException) {
        // No browser installed: the URL is shown on the card, so nothing else to do.
    }
}

/**
 * Opens Shizuku's store listing, falling back to the web when no market app
 * handles the market scheme (some de-Googled devices).
 */
fun openShizukuStore(context: Context) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$SHIZUKU_PACKAGE")))
    } catch (_: ActivityNotFoundException) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_WEB_URL)))
        } catch (_: ActivityNotFoundException) {
            // No market app and no browser installed: nothing else to open.
        }
    }
}
