package app.metanotes.ui.common

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.Dp
import app.metanotes.data.AppIcon

/** The icon chosen in Settings; null until the settings are read, a few milliseconds. */
val LocalAppIcon = staticCompositionLocalOf<AppIcon?> { null }

/** The app's logo as a rounded square (never a circle), in the colour of the icon in use, or [icon]'s. */
@Composable
fun AppLogo(size: Dp, modifier: Modifier = Modifier, icon: AppIcon? = LocalAppIcon.current) {
    if (icon == null) {
        Spacer(modifier.size(size))
        return
    }
    val picture = ImageBitmap.imageResource(icon.logo)
    // The picture is made for the launch screen; smaller copies keep it smooth when it is drawn small.
    remember(picture) { picture.asAndroidBitmap().setHasMipMap(true) }
    Image(picture, contentDescription = null, modifier = modifier.size(size))
}
