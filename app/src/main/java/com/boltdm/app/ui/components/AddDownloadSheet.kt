package com.boltdm.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.boltdm.app.data.model.DownloadCategory
import com.boltdm.app.data.model.DownloadSourceType
import com.boltdm.app.data.model.UserSettings
import com.boltdm.app.data.model.VideoQualityPreset
import com.boltdm.app.engine.UrlClassifier
import kotlin.math.roundToInt

/**
 * Format & Quality Picker Bottom Sheet:
 * - Video | Audio Apple Segmented Control
 * - Inset Grouped Quality Selection Rows with crisp checkmarks
 * - Parallel Threads slider & full-width Apple Blue Start Download CTA
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddDownloadSheet(
    initialUrl: String,
    settings: UserSettings,
    onDismiss: () -> Unit,
    onOpenInBrowser: ((String) -> Unit)? = null,
    onConfirm: (
        url: String,
        customFileName: String?,
        threads: Int,
        category: DownloadCategory?,
        quality: VideoQualityPreset
    ) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var url by remember(initialUrl) { mutableStateOf(initialUrl) }
    var customName by remember { mutableStateOf("") }
    var threads by remember { mutableFloatStateOf(settings.defaultThreads.toFloat()) }
    var mediaMode by remember {
        mutableIntStateOf(if (UrlClassifier.isAudioFirstUrl(initialUrl)) 1 else 0)
    } // 0 = Video, 1 = Audio
    var selectedVideoQuality by remember {
        mutableStateOf(
            if (settings.defaultQuality.isAudioOnly) VideoQualityPreset.BEST
            else settings.defaultQuality
        )
    }
    var selectedAudioQuality by remember {
        mutableStateOf(
            if (settings.defaultQuality.isAudioOnly) settings.defaultQuality
            else VideoQualityPreset.AUDIO_BEST_ORIGINAL
        )
    }

    val isValid = UrlClassifier.isValidHttpUrl(url)
    val isAudioFirst = isValid && UrlClassifier.isAudioFirstUrl(url)
    val detectedSource = if (isValid) UrlClassifier.classifySource(url) else null
    val isMediaSite = detectedSource == DownloadSourceType.SOCIAL_MEDIA || detectedSource == DownloadSourceType.HLS

    androidx.compose.runtime.LaunchedEffect(isAudioFirst) {
        if (isAudioFirst) mediaMode = 1
    }

    val videoPresets = listOf(
        VideoQualityPreset.BEST to "Highest resolution · MP4",
        VideoQualityPreset.P1080 to "Full HD 1080p · MP4",
        VideoQualityPreset.P720 to "HD 720p · Smaller size",
        VideoQualityPreset.P480 to "SD 480p · Data saver"
    )
    val audioPresets = listOf(
        VideoQualityPreset.AUDIO_BEST_ORIGINAL to "Keeps true lossless (FLAC/WAV) if available · zero re-encoding",
        VideoQualityPreset.AUDIO_LOSSLESS to "Lossless FLAC container · Cover art & ID3 tags",
        VideoQualityPreset.AUDIO_ONLY to "320 kbps MP3 · Maximum device compatibility"
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.background
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Format & Quality",
                    style = MaterialTheme.typography.headlineSmall
                )
                if (detectedSource != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = detectedSource.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            OutlinedTextField(
                value = url,
                onValueChange = { input ->
                    url = UrlClassifier.extractUrlFromText(input) ?: input
                },
                label = { Text("Link URL") },
                placeholder = { Text("https://…") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                trailingIcon = {
                    IconButton(onClick = {
                        val text = clipboard.getText()?.text
                        val extracted = UrlClassifier.extractUrlFromText(text) ?: text
                        if (!extracted.isNullOrBlank()) url = extracted
                    }) {
                        Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste")
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )

            // Video | Audio Segmented Switch
            if (isMediaSite) {
                AppleSegmentedControl(
                    options = listOf("Video", "Audio Only"),
                    selectedIndex = mediaMode,
                    onSelect = { mediaMode = it }
                )

                if (mediaMode == 0) {
                    AppleInsetGroup {
                        videoPresets.forEachIndexed { idx, (preset, desc) ->
                            val selected = selectedVideoQuality == preset
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .bounceClick(0.985f) { selectedVideoQuality = preset }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            if (idx < videoPresets.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 14.dp),
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                } else {
                    AppleInsetGroup {
                        audioPresets.forEachIndexed { idx, (preset, desc) ->
                            val selected = selectedAudioQuality == preset
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .bounceClick(0.985f) { selectedAudioQuality = preset }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = preset.label,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                            if (idx < audioPresets.lastIndex) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(start = 14.dp),
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outline
                                )
                            }
                        }
                    }
                }
            }

            // Optional custom filename & threads inside clean grouped card
            AppleInsetGroup {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = customName,
                        onValueChange = { customName = it },
                        label = { Text("Custom filename (optional)") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Parallel Threads", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            "${threads.roundToInt()} connections",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Slider(
                        value = threads,
                        onValueChange = { threads = it },
                        valueRange = 1f..16f,
                        steps = 14
                    )
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            // Primary Full-Width Download CTA
            Button(
                onClick = {
                    if (isValid) {
                        val finalQuality = if (isMediaSite && mediaMode == 1) {
                            selectedAudioQuality
                        } else {
                            selectedVideoQuality
                        }
                        val categoryOverride = if (isMediaSite && mediaMode == 1) DownloadCategory.AUDIO else null
                        onConfirm(
                            url.trim(),
                            customName.trim().takeIf { it.isNotBlank() },
                            threads.roundToInt(),
                            categoryOverride,
                            finalQuality
                        )
                    }
                },
                enabled = isValid,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(
                    text = "Start Download",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                )
            }

            if (onOpenInBrowser != null && isValid) {
                androidx.compose.material3.OutlinedButton(
                    onClick = { onOpenInBrowser(url.trim()) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(
                        text = "Open in Ad-Free Browser",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }
        }
    }
}
