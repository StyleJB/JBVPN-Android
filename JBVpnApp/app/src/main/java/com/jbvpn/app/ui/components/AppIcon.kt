package com.jbvpn.app.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.jbvpn.app.ui.icons.JbIcons
import com.jbvpn.app.ui.theme.JBBgCard
import com.jbvpn.app.ui.theme.JBTextSecondary

/** Иконка установленного приложения (для списка Split Tunneling). */
@Composable
fun AppIcon(drawable: Drawable?, size: Int = 40) {
    val bmp: Bitmap? = remember(drawable) {
        if (drawable == null) null
        else (drawable as? BitmapDrawable)?.bitmap ?: drawableToBitmap(drawable, size * 2)
    }
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .size(size.dp)
                .clip(RoundedCornerShape(10.dp))
        )
    } else {
        Box(
            modifier = Modifier
                .size(size.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(JBBgCard),
            contentAlignment = Alignment.Center
        ) {
            Icon(JbIcons.Android, contentDescription = null, tint = JBTextSecondary)
        }
    }
}

fun drawableToBitmap(drawable: Drawable, size: Int): Bitmap {
    val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    drawable.setBounds(0, 0, size, size)
    drawable.draw(canvas)
    return bmp
}
