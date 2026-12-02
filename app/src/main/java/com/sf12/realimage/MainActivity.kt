package com.sf12.realimage

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            RealImageApp(
                fileName = { uri -> displayName(uri) },
                persistPermission = { uri ->
                    try {
                        contentResolver.takePersistableUriPermission(
                            uri,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    } catch (_: SecurityException) {
                        // Some document providers do not grant persistable permissions.
                    }
                }
            )
        }
    }

    private fun displayName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && cursor.moveToFirst()) return cursor.getString(column)
        }
        return uri.lastPathSegment ?: "Selected file"
    }
}

@Composable
private fun RealImageApp(
    fileName: (Uri) -> String,
    persistPermission: (Uri) -> Unit
) {
    var originalImage by remember { mutableStateOf<Uri?>(null) }
    var cameraJpeg by remember { mutableStateOf<Uri?>(null) }
    var processedImage by remember { mutableStateOf<Uri?>(null) }

    val originalPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            persistPermission(uri)
            originalImage = uri
        }
    }
    val cameraJpegPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            persistPermission(uri)
            cameraJpeg = uri
        }
    }
    val processedPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            persistPermission(uri)
            processedImage = uri
        }
    }



    MaterialTheme(
        colorScheme = androidx.compose.material3.darkColorScheme(
            primary = Color(0xFF8ABEFF),
            secondary = Color(0xFFF2C36B),
            background = Color(0xFF071426),
            surface = Color(0xFF10243D)
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Icon(
                        imageVector = Icons.Outlined.CameraAlt,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "REAL IMAGE",
                        modifier = Modifier.padding(start = 10.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        letterSpacing = 2.sp
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Understand what your camera sees.",
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Compare an original capture with your own developed version. Real Image will use the pair to learn how images are rendered.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                UploadCard(
                    title = "Original / Unedited",
                    description = "Choose the source image. DNG is preferred when available; an original JPEG is also accepted.",
                    firstLabel = "Original image (DNG / JPEG)",
                    firstValue = originalImage?.let(fileName),
                    firstAction = {
                        originalPicker.launch(
                            arrayOf("image/x-adobe-dng", "image/dng", "application/octet-stream", "image/*")
                        )
                    }
                )

                UploadCard(
                    title = "Camera Reference (Optional)",
                    description = "Add the matching in-camera JPEG when the original is a DNG. This gives the model a camera-rendered reference.",
                    firstLabel = "Matching camera JPEG",
                    firstValue = cameraJpeg?.let(fileName),
                    firstAction = { cameraJpegPicker.launch(arrayOf("image/jpeg")) }
                )

                UploadCard(
                    title = "Post-Processed",
                    description = "Add the edited version exported from your image editor.",
                    firstLabel = "Edited image",
                    firstValue = processedImage?.let(fileName),
                    firstAction = { processedPicker.launch(arrayOf("image/*")) }
                )

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            androidx.compose.material3.Icon(
                                imageVector = Icons.Outlined.CompareArrows,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.secondary
                            )
                            Text(
                                text = "Automatic comparison",
                                modifier = Modifier.padding(start = 8.dp),
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Text(
                            text = "The comparison and learning engine is not implemented yet. This first build establishes the paired-upload workflow.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val ready = originalImage != null && processedImage != null
                        Text(
                            text = if (ready) {
                                if (cameraJpeg != null) "Original and edited images selected; camera reference included."
                                else "Original and edited images selected. Camera reference is optional."
                            } else {
                                "Select the original and edited images. A matching camera JPEG is optional."
                            },
                            color = if (ready) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "REAL IMAGE  •  EARLY DEVELOPMENT",
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    letterSpacing = 1.sp
                )
            }
        }
    }
}

@Composable
private fun UploadCard(
    title: String,
    description: String,
    firstLabel: String,
    firstValue: String?,
    firstAction: () -> Unit,
    secondLabel: String? = null,
    secondValue: String? = null,
    secondAction: (() -> Unit)? = null
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            UploadButton(firstLabel, firstValue, firstAction)
            if (secondLabel != null && secondAction != null) {
                UploadButton(secondLabel, secondValue, secondAction)
            }
        }
    }
}

@Composable
private fun UploadButton(label: String, value: String?, action: () -> Unit) {
    OutlinedButton(
        onClick = action,
        modifier = Modifier.fillMaxWidth()
    ) {
        androidx.compose.material3.Icon(
            imageVector = Icons.Outlined.AddPhotoAlternate,
            contentDescription = null
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(label)
            Text(
                text = value ?: "Tap to choose a file",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
