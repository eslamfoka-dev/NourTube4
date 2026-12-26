package com.nourtube.app.feature.downloads.ytdlp.tool

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel شاشة أداة التنزيل بالتبويبات الخمسة (حصة Claude).
 *
 * الربط: يُحقن [DownloaderToolGateway] (تنفيذه [DownloaderToolGatewayImpl] في نفس الحزمة).
 */
@HiltViewModel
class DownloaderToolViewModel @Inject constructor(
    private val gateway: DownloaderToolGateway,
) : ViewModel() {

    private val _state = MutableStateFlow(DownloaderToolState())
    val state: StateFlow<DownloaderToolState> = _state.asStateFlow()

    fun onUrlChange(url: String) {
        _state.update {
            // تغيير الرابط يلغي أي تحليل سابق حتى لا تُرسل طلبات على وسائط قديمة.
            if (url == it.url) it else it.copy(
                url = url,
                media = null,
                qualities = emptyList(),
                selectedQualityId = null,
                errorMessage = null,
                successMessage = null,
            )
        }
    }

    fun selectTab(tab: DownloaderTab) {
        _state.update { it.copy(tab = tab, errorMessage = null, successMessage = null) }
    }

    fun selectQuality(qualityId: String) {
        _state.update { it.copy(selectedQualityId = qualityId, errorMessage = null) }
    }

    fun analyze() {
        val url = _state.value.url.trim()
        if (url.isEmpty()) {
            _state.update { it.copy(errorMessage = "الصق رابط الأول.") }
            return
        }
        if (_state.value.busy) return
        _state.update { it.copy(isAnalyzing = true, errorMessage = null, successMessage = null) }
        viewModelScope.launch {
            try {
                val analysis = gateway.analyze(url)
                _state.update {
                    it.copy(
                        isAnalyzing = false,
                        media = analysis.media,
                        qualities = analysis.qualities,
                        // اختيار افتراضي: أول جودة فيديو، وإلا أول جودة متاحة.
                        selectedQualityId = analysis.qualities.firstOrNull { q -> !q.isAudioOnly }?.id
                            ?: analysis.qualities.firstOrNull()?.id,
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isAnalyzing = false,
                        errorMessage = e.message ?: "التحليل فشل — جرّب تاني أو بدّل الشبكة.",
                    )
                }
            }
        }
    }

    // --- اللقطات ---
    fun addClip() {
        _state.update {
            if (it.clips.size >= MAX_CLIPS_PER_REQUEST) it
            else it.copy(clips = it.clips + ClipRangeInput(), errorMessage = null)
        }
    }

    fun removeClip(index: Int) {
        _state.update {
            val remaining = it.clips.filterIndexed { i, _ -> i != index }
            it.copy(
                clips = remaining.ifEmpty { listOf(ClipRangeInput()) },
                errorMessage = null,
            )
        }
    }

    fun updateClip(index: Int, startText: String? = null, endText: String? = null) {
        _state.update { state ->
            state.copy(
                clips = state.clips.mapIndexed { i, clip ->
                    if (i != index) clip else clip.copy(
                        startText = startText ?: clip.startText,
                        endText = endText ?: clip.endText,
                    )
                },
                errorMessage = null,
            )
        }
    }

    fun selectClipOutputMode(mode: ClipOutputModeUi) {
        _state.update { it.copy(clipOutputMode = mode, errorMessage = null) }
    }

    // --- الصورة والفريمات ---
    fun onFrameAtChange(text: String) {
        _state.update { it.copy(frameAtText = text, errorMessage = null) }
    }

    fun onFramesIntervalChange(text: String) {
        _state.update { it.copy(framesIntervalText = text, errorMessage = null) }
    }

    fun onFramesMaxChange(text: String) {
        _state.update { it.copy(framesMaxText = text, errorMessage = null) }
    }

    fun clearMessages() {
        _state.update { it.copy(errorMessage = null, successMessage = null) }
    }

    /** زر التنفيذ الرئيسي — يتصرف حسب التبويب الحالي. */
    fun submit() {
        val state = _state.value
        if (state.busy) return
        val media = state.media
        if (media == null) {
            _state.update { it.copy(errorMessage = "حلّل الرابط الأول عشان نعرف الفيديو ومدته.") }
            return
        }
        when (state.tab) {
            DownloaderTab.FULL_VIDEO -> {
                val quality = state.selectedQuality?.takeIf { !it.isAudioOnly }
                    ?: state.videoQualities.firstOrNull()
                if (quality == null) {
                    _state.update { it.copy(errorMessage = "مفيش جودة فيديو متاحة للرابط ده.") }
                    return
                }
                runSubmit("بدأ تنزيل الفيديو كامل — هتلاقيه في «ملفاتي».") {
                    gateway.enqueueFullVideo(media, quality)
                }
            }
            DownloaderTab.AUDIO -> {
                val quality = state.selectedQuality?.takeIf { it.isAudioOnly }
                    ?: state.audioQualities.firstOrNull()
                if (quality == null) {
                    _state.update { it.copy(errorMessage = "مفيش صوت منفصل متاح للرابط ده.") }
                    return
                }
                runSubmit("بدأ تنزيل الصوت — هتلاقيه في «ملفاتي».") {
                    gateway.enqueueAudio(media, quality)
                }
            }
            DownloaderTab.CLIPS -> {
                when (val validation = validateClips(state.clips, media.durationMs)) {
                    is ClipValidation.Error ->
                        _state.update { it.copy(errorMessage = validation.messageAr) }
                    is ClipValidation.Ok -> runSubmit(
                        "بدأ تنزيل ${validation.ranges.size} لقطة من غير تنزيل الفيديو كله — في «ملفاتي»."
                    ) {
                        gateway.downloadClips(
                            media = media,
                            quality = state.selectedQuality?.takeIf { !it.isAudioOnly },
                            ranges = validation.ranges,
                            mode = state.clipOutputMode,
                        )
                    }
                }
            }
            DownloaderTab.FRAME_IMAGE -> {
                val atMs = parseTimestampMs(state.frameAtText)
                when {
                    atMs == null -> _state.update {
                        it.copy(errorMessage = "اكتب لحظة الصورة زي 0:45 أو 90.")
                    }
                    media.durationMs != null && atMs > media.durationMs -> _state.update {
                        it.copy(
                            errorMessage = "اللحظة دي بعد نهاية الفيديو " +
                                "(${formatTimestampMs(media.durationMs)})."
                        )
                    }
                    else -> runSubmit("بدأ استخراج الصورة — هتلاقيها في «ملفاتي».") {
                        gateway.extractFrameAt(media, atMs)
                    }
                }
            }
            DownloaderTab.FRAMES -> {
                val intervalSeconds = state.framesIntervalText.trim().toDoubleOrNull()
                val maxFrames = state.framesMaxText.trim().toIntOrNull()
                when {
                    intervalSeconds == null || intervalSeconds < 0.5 -> _state.update {
                        it.copy(errorMessage = "الفاصل بين الفريمات لازم يكون نصف ثانية على الأقل.")
                    }
                    maxFrames == null || maxFrames !in 1..500 -> _state.update {
                        it.copy(errorMessage = "عدد الفريمات الأقصى من 1 لـ 500.")
                    }
                    else -> runSubmit("بدأ استخراج الفريمات — هتلاقيها في «ملفاتي».") {
                        gateway.extractFramesEvery(
                            media = media,
                            intervalMs = (intervalSeconds * 1000).toLong(),
                            maxFrames = maxFrames,
                        )
                    }
                }
            }
        }
    }

    private fun runSubmit(successMessage: String, block: suspend () -> String) {
        _state.update { it.copy(isSubmitting = true, errorMessage = null, successMessage = null) }
        viewModelScope.launch {
            try {
                block()
                _state.update { it.copy(isSubmitting = false, successMessage = successMessage) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isSubmitting = false,
                        errorMessage = e.message ?: "التنفيذ فشل — جرّب تاني.",
                    )
                }
            }
        }
    }
}
