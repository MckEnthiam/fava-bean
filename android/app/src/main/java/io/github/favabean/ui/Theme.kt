package io.github.favabean.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import android.graphics.BitmapFactory
import java.io.File

/** Couleurs façon iMessage, contrastes vérifiés (texte >= 4.5:1). */
@Immutable
data class ChatColors(
    val blue: Color, // bulles envoyées (texte blanc 5:1)
    val blueText: Color, // texte bleu sur le fond
    val grey: Color, // bulles reçues
    val onGrey: Color,
    val soft: Color, // textes secondaires
    val draft: Color,
)

private val Light = ChatColors(Color(0xFF0B6BDE), Color(0xFF0064D2), Color(0xFFE9E9EB), Color(0xFF111111),
    Color(0xFF6C6C70), Color(0xFFC01C28))
private val Dark = ChatColors(Color(0xFF0B6BDE), Color(0xFF3A9BFF), Color(0xFF3A3A3C), Color(0xFFFFFFFF),
    Color(0xFFA1A1A6), Color(0xFFFF7B7B))

val LocalChatColors = staticCompositionLocalOf { Light }

@Composable
fun FavaTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFF3A9BFF), onPrimary = Color.White, background = Color.Black, surface = Color.Black,
        surfaceContainer = Color(0xFF1C1C1E), surfaceContainerHigh = Color(0xFF2C2C2E), surfaceContainerLow = Color(0xFF111112),
    ) else lightColorScheme(
        primary = Color(0xFF0B6BDE), onPrimary = Color.White, background = Color.White, surface = Color.White,
        surfaceContainer = Color(0xFFF2F2F7), surfaceContainerHigh = Color(0xFFE9E9EB), surfaceContainerLow = Color(0xFFF7F7FA),
    )
    androidx.compose.runtime.CompositionLocalProvider(LocalChatColors provides if (dark) Dark else Light) {
        MaterialTheme(colorScheme = scheme) {
            // Couleur de texte par défaut lisible sur le fond (sinon noir sur noir en thème sombre)
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.material3.LocalContentColor provides scheme.onBackground, content = content)
        }
    }
}

private val avatarColors = listOf(0xFFE57373, 0xFFF06292, 0xFFBA68C8, 0xFF7986CB, 0xFF4FC3F7, 0xFF4DB6AC,
    0xFF81C784, 0xFFFFB74D, 0xFFA1887F)

/** Photo ronde, ou initiale sur fond coloré. */
@Composable
fun Avatar(file: File?, name: String, size: Dp, modifier: Modifier = Modifier) {
    val stamp = file?.lastModified() ?: 0L
    val bitmap = remember(file?.path, stamp) {
        file?.let { f ->
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            runCatching { BitmapFactory.decodeFile(f.path, opts)?.asImageBitmap() }.getOrNull()
        }
    }
    if (bitmap != null) {
        Image(bitmap, contentDescription = name, contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(CircleShape))
    } else {
        val c = Color(avatarColors[(name.hashCode() and 0x7fffffff) % avatarColors.size])
        Box(modifier.size(size).clip(CircleShape).background(Brush.verticalGradient(listOf(c.copy(alpha = 0.85f), c))),
            contentAlignment = Alignment.Center) {
            Text(name.take(1).uppercase(), color = Color.White, fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.42f).sp)
        }
    }
}
