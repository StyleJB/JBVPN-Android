package com.jbvpn.app.ui.icons

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

/** Local Material icon vectors — generated, replaces material-icons-extended (40k classes) to keep
 *  the build light on a low-memory builder. Built lazily, tinted by Compose Icon(). */
object JbIcons {

    val Android: ImageVector by lazy {
        icon("Android", listOf(
            VectorPath("""m17.6 9.48 1.84-3.18c.16-.31.04-.69-.26-.85a.637.637 0 0 0-.83.22l-1.88 3.24a11.463 11.463 0 0 0-8.94 0L5.65 5.67a.643.643 0 0 0-.87-.2c-.28.18-.37.54-.22.83L6.4 9.48A10.78 10.78 0 0 0 1 18h22a10.78 10.78 0 0 0-5.4-8.52zM7 15.25a1.25 1.25 0 1 1 0-2.5 1.25 1.25 0 0 1 0 2.5zm10 0a1.25 1.25 0 1 1 0-2.5 1.25 1.25 0 0 1 0 2.5z""", PathFillType.NonZero),
        ))
    }

    val ArrowDownward: ImageVector by lazy {
        icon("ArrowDownward", listOf(
            VectorPath("""m20 12-1.41-1.41L13 16.17V4h-2v12.17l-5.58-5.59L4 12l8 8 8-8z""", PathFillType.NonZero),
        ))
    }

    val ArrowUpward: ImageVector by lazy {
        icon("ArrowUpward", listOf(
            VectorPath("""m4 12 1.41 1.41L11 7.83V20h2V7.83l5.58 5.59L20 12l-8-8-8 8z""", PathFillType.NonZero),
        ))
    }

    val Bolt: ImageVector by lazy {
        icon("Bolt", listOf(
            VectorPath("""M11 21h-1l1-7H7.5c-.58 0-.57-.32-.38-.66.19-.34.05-.08.07-.12C8.48 10.94 10.42 7.54 13 3h1l-1 7h3.5c.49 0 .56.33.47.51l-.07.15C12.96 17.55 11 21 11 21z""", PathFillType.NonZero),
        ))
    }

    val ChevronRight: ImageVector by lazy {
        icon("ChevronRight", listOf(
            VectorPath("""M10 6 8.59 7.41 13.17 12l-4.58 4.59L10 18l6-6z""", PathFillType.NonZero),
        ))
    }

    val Check: ImageVector by lazy {
        icon("Check", listOf(
            VectorPath("""M9 16.17 4.83 12l-1.42 1.41L9 19 21 7l-1.41-1.41z""", PathFillType.NonZero),
        ))
    }

    val ContentCopy: ImageVector by lazy {
        icon("ContentCopy", listOf(
            VectorPath("""M16 1H4c-1.1 0-2 .9-2 2v14h2V3h12V1zm3 4H8c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h11c1.1 0 2-.9 2-2V7c0-1.1-.9-2-2-2zm0 16H8V7h11v14z""", PathFillType.NonZero),
        ))
    }

    val Description: ImageVector by lazy {
        icon("Description", listOf(
            VectorPath("""M14 2H6c-1.1 0-1.99.9-1.99 2L4 20c0 1.1.89 2 1.99 2H18c1.1 0 2-.9 2-2V8l-6-6zm2 16H8v-2h8v2zm0-4H8v-2h8v2zm-3-5V3.5L18.5 9H13z""", PathFillType.NonZero),
        ))
    }

    val Dns: ImageVector by lazy {
        icon("Dns", listOf(
            VectorPath("""M20 13H4c-.55 0-1 .45-1 1v6c0 .55.45 1 1 1h16c.55 0 1-.45 1-1v-6c0-.55-.45-1-1-1zM7 19c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2zM20 3H4c-.55 0-1 .45-1 1v6c0 .55.45 1 1 1h16c.55 0 1-.45 1-1V4c0-.55-.45-1-1-1zM7 9c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2z""", PathFillType.NonZero),
        ))
    }

    val Key: ImageVector by lazy {
        icon("Key", listOf(
            VectorPath("""M21 10h-8.35A5.99 5.99 0 0 0 7 6c-3.31 0-6 2.69-6 6s2.69 6 6 6a5.99 5.99 0 0 0 5.65-4H13l2 2 2-2 2 2 4-4.04L21 10zM7 15c-1.65 0-3-1.35-3-3s1.35-3 3-3 3 1.35 3 3-1.35 3-3 3z""", PathFillType.NonZero),
        ))
    }

    val Payments: ImageVector by lazy {
        icon("Payments", listOf(
            VectorPath("""M19 14V6c0-1.1-.9-2-2-2H3c-1.1 0-2 .9-2 2v8c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2zm-9-1c-1.66 0-3-1.34-3-3s1.34-3 3-3 3 1.34 3 3-1.34 3-3 3zm13-6v11c0 1.1-.9 2-2 2H4v-2h17V7h2z""", PathFillType.NonZero),
        ))
    }

    val PersonAdd: ImageVector by lazy {
        icon("PersonAdd", listOf(
            VectorPath("""M15 12c2.21 0 4-1.79 4-4s-1.79-4-4-4-4 1.79-4 4 1.79 4 4 4zm-9-2V7H4v3H1v2h3v3h2v-3h3v-2H6zm9 4c-2.67 0-8 1.34-8 4v2h16v-2c0-2.66-5.33-4-8-4z""", PathFillType.NonZero),
        ))
    }

    val Public: ImageVector by lazy {
        icon("Public", listOf(
            VectorPath("""M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-1 17.93c-3.95-.49-7-3.85-7-7.93 0-.62.08-1.21.21-1.79L9 15v1c0 1.1.9 2 2 2v1.93zm6.9-2.54c-.26-.81-1-1.39-1.9-1.39h-1v-3c0-.55-.45-1-1-1H8v-2h2c.55 0 1-.45 1-1V7h2c1.1 0 2-.9 2-2v-.41c2.93 1.19 5 4.06 5 7.41 0 2.08-.8 3.97-2.1 5.39z""", PathFillType.NonZero),
        ))
    }

    val Schedule: ImageVector by lazy {
        icon("Schedule", listOf(
            VectorPath("""M11.99 2C6.47 2 2 6.48 2 12s4.47 10 9.99 10C17.52 22 22 17.52 22 12S17.52 2 11.99 2zM12 20c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z""", PathFillType.NonZero),
            VectorPath("""M12.5 7H11v6l5.25 3.15.75-1.23-4.5-2.67z""", PathFillType.NonZero),
        ))
    }

    val Speed: ImageVector by lazy {
        icon("Speed", listOf(
            VectorPath("""M20.38 8.57l-1.23 1.85a8 8 0 0 1-.22 7.58H5.07A8 8 0 0 1 15.58 6.85l1.85-1.23A10 10 0 0 0 3.35 19a2 2 0 0 0 1.72 1h13.85a2 2 0 0 0 1.74-1 10 10 0 0 0-.27-10.44zm-9.79 6.84a2 2 0 0 0 2.83 0l5.66-8.49-8.49 5.66a2 2 0 0 0 0 2.83z""", PathFillType.NonZero),
        ))
    }

    val Shield: ImageVector by lazy {
        icon("Shield", listOf(
            VectorPath("""M12 1 3 5v6c0 5.55 3.84 10.74 9 12 5.16-1.26 9-6.45 9-12V5l-9-4z""", PathFillType.NonZero),
        ))
    }

    val Tune: ImageVector by lazy {
        icon("Tune", listOf(
            VectorPath("""M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4h2V7h4V5h-4V3h-2v6z""", PathFillType.NonZero),
        ))
    }

    val VpnKey: ImageVector by lazy {
        icon("VpnKey", listOf(
            VectorPath("""M12.65 10A5.99 5.99 0 0 0 7 6c-3.31 0-6 2.69-6 6s2.69 6 6 6a5.99 5.99 0 0 0 5.65-4H17v4h4v-4h2v-4H12.65zM7 14c-1.1 0-2-.9-2-2s.9-2 2-2 2 .9 2 2-.9 2-2 2z""", PathFillType.NonZero),
        ))
    }

    val Eye: ImageVector by lazy {
        icon("Eye", listOf(
            VectorPath("""M12 4.5C7 4.5 2.73 7.61 1 12c1.73 4.39 6 7.5 11 7.5s9.27-3.11 11-7.5c-1.73-4.39-6-7.5-11-7.5zM12 17a5 5 0 1 1 0-10 5 5 0 0 1 0 10zm0-8a3 3 0 1 0 0 6 3 3 0 0 0 0-6z""", PathFillType.NonZero),
        ))
    }

    val EyeOff: ImageVector by lazy {
        icon("EyeOff", listOf(
            VectorPath("""M12 7c2.76 0 5 2.24 5 5 0 .65-.13 1.26-.36 1.83l2.92 2.92c1.51-1.26 2.7-2.89 3.43-4.75-1.73-4.39-6-7.5-11-7.5-1.4 0-2.74.25-3.98.7l2.16 2.16C10.74 7.13 11.35 7 12 7zM2 4.27l2.28 2.28.46.46C3.08 8.3 1.78 10.02 1 12c1.73 4.39 6 7.5 11 7.5 1.55 0 3.03-.3 4.38-.84l.42.42L19.73 22 21 20.73 3.27 3 2 4.27zM7.53 9.8l1.55 1.55c-.05.21-.08.43-.08.65 0 1.66 1.34 3 3 3 .22 0 .44-.03.65-.08l1.55 1.55c-.67.33-1.41.53-2.2.53-2.76 0-5-2.24-5-5 0-.79.2-1.53.53-2.2zm4.31-.78 3.15 3.15.02-.16c0-1.66-1.34-3-3-3l-.17.01z""", PathFillType.NonZero),
        ))
    }

    private data class VectorPath(val data: String, val fillType: PathFillType)

    private fun icon(name: String, paths: List<VectorPath>): ImageVector {
        val builder = ImageVector.Builder(
            name = name, defaultWidth = 24.dp, defaultHeight = 24.dp,
            viewportWidth = 24f, viewportHeight = 24f,
        )
        paths.forEach { p ->
            builder.addPath(
                pathData = addPathNodes(p.data),
                pathFillType = p.fillType,
                fill = SolidColor(Color.Black),
            )
        }
        return builder.build()
    }
}
