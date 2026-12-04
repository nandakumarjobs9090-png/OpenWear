package com.openwear.viewmodel

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.openwear.ble.BleManager
import com.openwear.ble.WatchFaceBuilder
import com.openwear.ble.WatchFaceStyle
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class WatchFaceUiState(
    val selectedStyle: WatchFaceStyle = WatchFaceStyle.NEON_PULSE,
    val accentColor: Int = AndroidColor.parseColor("#00BFA5"),
    val previewFrames: List<Bitmap> = emptyList(),
    val isBuilding: Boolean = false
)

@HiltViewModel
class WatchFaceViewModel @Inject constructor(
    private val bleManager: BleManager,
    @ApplicationContext private val context: Context
) : ViewModel() {

    private val _uiState = MutableStateFlow(WatchFaceUiState())
    val uiState: StateFlow<WatchFaceUiState> = _uiState.asStateFlow()

    val uploadProgress: StateFlow<Float?> = bleManager.dialUploadProgress
    val uploadStatus: StateFlow<String?> = bleManager.dialUploadStatus

    private var customFrames: List<Bitmap> = emptyList()

    init {
        refreshPreview()
    }

    fun selectStyle(style: WatchFaceStyle) {
        _uiState.value = _uiState.value.copy(selectedStyle = style)
        refreshPreview()
    }

    fun selectAccentColor(color: Int) {
        _uiState.value = _uiState.value.copy(accentColor = color)
        refreshPreview()
    }

    fun setCustomImageUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val frames = WatchFaceBuilder.decodeUriFrames(context, uri, maxFrames = 8)
            if (frames.isNotEmpty()) {
                customFrames = frames
                _uiState.value = _uiState.value.copy(
                    selectedStyle = WatchFaceStyle.PHOTO,
                    previewFrames = frames
                )
            }
        }
    }

    private fun refreshPreview() {
        val st = _uiState.value
        if (st.selectedStyle == WatchFaceStyle.PHOTO) {
            _uiState.value = st.copy(previewFrames = customFrames)
            return
        }
        viewModelScope.launch(Dispatchers.Default) {
            val frames = WatchFaceBuilder.generateAnimatedPresetFrames(st.selectedStyle, st.accentColor, frameCount = 8)
            _uiState.value = _uiState.value.copy(previewFrames = frames)
        }
    }

    fun uploadToWatch() {
        val st = _uiState.value
        viewModelScope.launch(Dispatchers.Default) {
            _uiState.value = _uiState.value.copy(isBuilding = true)
            val bin = when {
                st.selectedStyle == WatchFaceStyle.PHOTO && customFrames.size > 1 ->
                    WatchFaceBuilder.buildAnimatedDial(customFrames, frameDelayMs = 150, accentColor = st.accentColor)
                st.selectedStyle == WatchFaceStyle.PHOTO && customFrames.size == 1 ->
                    WatchFaceBuilder.buildPhotoDial(customFrames.first(), accentColor = st.accentColor)
                st.selectedStyle == WatchFaceStyle.PHOTO ->
                    WatchFaceBuilder.buildAnimatedDial(
                        WatchFaceBuilder.generateAnimatedPresetFrames(WatchFaceStyle.NEON_PULSE, st.accentColor),
                        accentColor = st.accentColor
                    )
                else -> {
                    val frames = WatchFaceBuilder.generateAnimatedPresetFrames(st.selectedStyle, st.accentColor, frameCount = 8)
                    WatchFaceBuilder.buildAnimatedDial(frames, frameDelayMs = 150, accentColor = st.accentColor)
                }
            }
            _uiState.value = _uiState.value.copy(isBuilding = false)
            bleManager.uploadWatchFace(bin)
        }
    }
}
