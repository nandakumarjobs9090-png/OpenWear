package com.openwear.ui.device

import android.graphics.Color as AndroidColor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.openwear.ble.WatchFaceStyle
import com.openwear.ui.components.StatCard
import com.openwear.ui.theme.*
import com.openwear.viewmodel.WatchFaceViewModel
import kotlinx.coroutines.delay

@Composable
fun WatchFaceScreen(
    viewModel: WatchFaceViewModel = hiltViewModel(),
    onBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val uploadProgress by viewModel.uploadProgress.collectAsState()
    val uploadStatus by viewModel.uploadStatus.collectAsState()

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        uri?.let { viewModel.setCustomImageUri(it) }
    }

    var frameIdx by remember { mutableIntStateOf(0) }
    LaunchedEffect(uiState.previewFrames) {
        frameIdx = 0
        while (uiState.previewFrames.size > 1) {
            delay(150)
            frameIdx = (frameIdx + 1) % uiState.previewFrames.size
        }
    }

    val accentOptions = listOf(
        AndroidColor.parseColor("#00BFA5"),
        AndroidColor.WHITE,
        AndroidColor.parseColor("#FF5252"),
        AndroidColor.parseColor("#FFD54F"),
        AndroidColor.parseColor("#448AFF")
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .background(MaterialTheme.colorScheme.background),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 100.dp, top = 8.dp)
    ) {
        item {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                Text(
                    "Watch Face Studio (360×360)",
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
                )
            }
        }

        // Live circular dial preview
        item {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .size(210.dp)
                        .clip(CircleShape)
                        .background(Color.Black)
                        .border(4.dp, TealPrimary.copy(alpha = 0.6f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    val bmp = uiState.previewFrames.getOrNull(frameIdx)
                    if (bmp != null) {
                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "Watch Face Preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("Pick a photo or preset", color = Color.White.copy(alpha = 0.7f), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        // Photo / GIF picker
        item {
            StatCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text("Custom Photo / Animated GIF", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = BluePrimary),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Choose Picture or GIF from Phone")
                }
            }
        }

        // Animated presets
        item {
            StatCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text("Animated Watch Faces", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WatchFaceStyle.entries.filter { it.isAnimated }.forEach { style ->
                        val selected = uiState.selectedStyle == style
                        OutlinedButton(
                            onClick = { viewModel.selectStyle(style) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = if (selected) TealPrimary.copy(alpha = 0.14f) else Color.Transparent
                            )
                        ) {
                            Text(style.label, color = if (selected) TealPrimary else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
            }
        }

        // Accent color
        item {
            StatCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Text("Hands & Accent Color", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    accentOptions.forEach { c ->
                        val selected = uiState.accentColor == c
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(Color(c))
                                .border(
                                    width = if (selected) 3.dp else 1.dp,
                                    color = if (selected) TealPrimary else Color.Gray,
                                    shape = CircleShape
                                )
                                .clickable { viewModel.selectAccentColor(c) }
                        )
                    }
                }
            }
        }

        // Upload button & progress
        item {
            StatCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                Button(
                    onClick = viewModel::uploadToWatch,
                    enabled = !uiState.isBuilding && (uploadProgress == null || uploadProgress == 1f),
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = TealPrimary),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(if (uiState.isBuilding) "Building .bin..." else "Upload to Watch")
                }
                uploadProgress?.let { p ->
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
                }
                uploadStatus?.let { st ->
                    Spacer(Modifier.height(6.dp))
                    Text(st, style = MaterialTheme.typography.bodySmall, color = TealPrimary)
                }
            }
        }
    }
}
