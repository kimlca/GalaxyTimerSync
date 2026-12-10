package de.timersync.common

import android.app.Activity
import android.view.View
import android.view.WindowManager
import android.widget.ProgressBar

/**
 * Shows [progress] in a horizontal [bar], or hides it for `null`.
 *
 * While a download runs the screen is kept on, so the watch does not drop
 * into ambient mode and the user can follow the progress.
 */
fun Activity.showUpdateProgress(bar: ProgressBar, progress: DownloadProgress?) {
    if (progress == null) {
        bar.visibility = View.GONE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        return
    }
    val percent = progress.percent
    bar.isIndeterminate = percent == null
    if (percent != null) bar.progress = percent
    bar.visibility = View.VISIBLE
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}
