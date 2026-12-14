package app.metanotes.ui.editor

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.metanotes.R
import java.io.File
import java.util.UUID

/**
 * "Add image" (mockup): Take photo (the phone's camera app; the camera permission first, as the app declares it
 * for QR codes), Choose from gallery (Android's photo picker: no permission), and "Make smaller before upload",
 * remembered. On a server whose Notes app is too old, a message instead.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddImage(vm: EditorViewModel, open: Boolean, onClose: () -> Unit) {
    val context = LocalContext.current
    val shrink by vm.shrinkPictures.collectAsStateWithLifecycle()
    val onServer by vm.onServer.collectAsStateWithLifecycle()
    val allowed by vm.picturesAllowed.collectAsStateWithLifecycle()
    // The camera app writes into this file; kept across Android stopping the app while the camera is open.
    var photoPath by rememberSaveable { mutableStateOf<String?>(null) }

    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            val resolver = context.contentResolver
            vm.addPicture(resolver.getType(uri), { resolver.openInputStream(uri) })
        }
    }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val path = photoPath ?: return@rememberLauncherForActivityResult
        photoPath = null
        val file = File(path)
        if (taken && file.length() > 0) vm.addPicture("image/jpeg", { file.inputStream() }) { file.delete() } else file.delete()
    }
    fun startCamera() {
        val dir = File(context.cacheDir, "camera").apply { mkdirs() }
        val file = File(dir, "photo-${UUID.randomUUID()}.jpg")
        photoPath = file.path
        try {
            camera.launch(FileProvider.getUriForFile(context, context.packageName + ".files", file))
        } catch (e: ActivityNotFoundException) {
            photoPath = null
            Toast.makeText(context, R.string.no_camera_app, Toast.LENGTH_SHORT).show()
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startCamera() else Toast.makeText(context, R.string.camera_permission_needed, Toast.LENGTH_LONG).show()
    }

    if (!open) return
    if (!allowed) {
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text(stringResource(R.string.pictures_too_old_title)) },
            text = { Text(stringResource(R.string.pictures_too_old)) },
            confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.ok)) } },
        )
        return
    }
    val c = MaterialTheme.colorScheme
    ModalBottomSheet(onDismissRequest = onClose) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            Text(stringResource(R.string.add_image), fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp))
            SheetRow(R.drawable.ic_camera, stringResource(R.string.take_photo)) {
                onClose()
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera()
                else permission.launch(Manifest.permission.CAMERA)
            }
            SheetRow(R.drawable.ic_gallery, stringResource(R.string.choose_from_gallery)) {
                onClose()
                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            HorizontalDivider(Modifier.padding(top = 6.dp), color = c.outlineVariant)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Switch) { vm.setShrinkPictures(!shrink) }
                    .padding(start = 8.dp, end = 8.dp, top = 10.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.make_smaller), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.make_smaller_detail), fontSize = 13.sp, color = c.onSurfaceVariant)
                }
                Switch(checked = shrink, onCheckedChange = { vm.setShrinkPictures(it) })
            }
            Text(
                stringResource(if (onServer) R.string.add_image_note_server else R.string.add_image_note_local),
                fontSize = 13.sp,
                lineHeight = 19.sp,
                color = c.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 10.dp),
            )
        }
    }
}

@Composable
private fun SheetRow(icon: Int, label: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(56.dp).clickable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(painterResource(icon), null)
        Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    }
}
