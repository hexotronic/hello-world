package androidx.compose.ui.text.font

import io.github.hexotronic.lauscher.R

/** Android's Font(R.font.x): the same TTF files, read from the app's resources. */
fun Font(resId: Int, weight: FontWeight = FontWeight.Normal, style: FontStyle = FontStyle.Normal): Font =
    androidx.compose.ui.text.platform.Font(resource = R.fontPath(resId), weight = weight, style = style)
