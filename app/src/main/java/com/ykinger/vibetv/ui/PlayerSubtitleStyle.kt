package com.ykinger.vibetv.ui

import android.graphics.Color
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView

/** Use a transparent caption background even when text cues specify their own styling. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun PlayerView.useTransparentSubtitles() {
    subtitleView?.apply {
        setApplyEmbeddedStyles(false)
        setStyle(CaptionStyleCompat(
            Color.WHITE, Color.TRANSPARENT, Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW, Color.BLACK, null))
    }
}
