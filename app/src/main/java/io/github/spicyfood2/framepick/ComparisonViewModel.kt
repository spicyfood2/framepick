package io.github.spicyfood2.framepick

import android.content.ContentResolver
import android.content.res.Resources
import android.net.Uri
import androidx.annotation.DrawableRes
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModel
import io.github.spicyfood2.framepick.analysis.SelectionValidator
import io.github.spicyfood2.framepick.analysis.SharpnessAnalyzer
import io.github.spicyfood2.framepick.imaging.ImageLoader
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Immutable UI state for a photo sharpness comparison.
 *
 * Explicitly models all four screen states (`Idle`, `Loading`, `Success`, `Error`)
 * so the Activity renders every transition exhaustively.
 */
sealed interface ComparisonUiState {
    data object Idle : ComparisonUiState

    data object Loading : ComparisonUiState

    data class Success(
        val first: ImageLoader.PreparedCandidate,
        val second: ImageLoader.PreparedCandidate,
        val result: SharpnessAnalyzer.ComparisonResult,
        val roi: SharpnessAnalyzer.RoiSelection? = null,
    ) : ComparisonUiState

    data class Error(val kind: ErrorKind) : ComparisonUiState
}

sealed interface ErrorKind {
    data object Canceled : ErrorKind
    data class WrongCount(val actualCount: Int) : ErrorKind
    data object NoPicker : ErrorKind
    data class DecodeFailed(val reason: String?) : ErrorKind
}

/**
 * Pure algebraic helpers for A/B candidate swapping, separated from Android
 * framework types so JVM unit tests can verify antisymmetry and involution directly.
 */
object ComparisonSwap {

    fun invertWinner(winner: SharpnessAnalyzer.Winner): SharpnessAnalyzer.Winner = when (winner) {
        SharpnessAnalyzer.Winner.FIRST -> SharpnessAnalyzer.Winner.SECOND
        SharpnessAnalyzer.Winner.SECOND -> SharpnessAnalyzer.Winner.FIRST
        SharpnessAnalyzer.Winner.TIE -> SharpnessAnalyzer.Winner.TIE
    }

    fun swapResult(result: SharpnessAnalyzer.ComparisonResult): SharpnessAnalyzer.ComparisonResult {
        return SharpnessAnalyzer.ComparisonResult(
            scoreA = result.scoreB,
            scoreB = result.scoreA,
            winner = invertWinner(result.winner),
            relativeDelta = result.relativeDelta,
        )
    }
}

/**
 * Retains comparison state and off-UI-thread analysis across configuration changes
 * (e.g., screen rotation) without holding any reference to an Activity.
 */
class ComparisonViewModel : ViewModel() {

    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val activeRequestId = AtomicLong(0L)
    private val _uiState = MutableLiveData<ComparisonUiState>(ComparisonUiState.Idle)

    val uiState: LiveData<ComparisonUiState> = _uiState

    fun showNoPickerError() {
        activeRequestId.incrementAndGet()
        _uiState.value = ComparisonUiState.Error(ErrorKind.NoPicker)
    }

    fun handleSelectedUris(resolver: ContentResolver, uris: List<Uri>) {
        when (val outcome = SelectionValidator.validate(uris)) {
            SelectionValidator.Outcome.Canceled -> {
                activeRequestId.incrementAndGet()
                _uiState.value = ComparisonUiState.Error(ErrorKind.Canceled)
            }
            is SelectionValidator.Outcome.WrongCount -> {
                activeRequestId.incrementAndGet()
                _uiState.value = ComparisonUiState.Error(ErrorKind.WrongCount(outcome.actualCount))
            }
            is SelectionValidator.Outcome.ValidPair -> {
                analyzePair {
                    val first = ImageLoader.loadFromUri(resolver, outcome.first)
                    val second = try {
                        ImageLoader.loadFromUri(resolver, outcome.second)
                    } catch (err: Exception) {
                        recycleSafely(first)
                        throw err
                    }
                    first to second
                }
            }
        }
    }

    fun runBuiltInSample(
        resources: Resources,
        @DrawableRes sharpResId: Int,
        @DrawableRes softResId: Int,
    ) {
        analyzePair {
            val sharp = ImageLoader.loadFromDrawable(resources, sharpResId)
            val soft = try {
                ImageLoader.loadFromDrawable(resources, softResId)
            } catch (err: Exception) {
                recycleSafely(sharp)
                throw err
            }
            sharp to soft
        }
    }

    fun swapCandidates() {
        val current = _uiState.value as? ComparisonUiState.Success ?: return
        _uiState.value = ComparisonUiState.Success(
            first = current.second,
            second = current.first,
            result = ComparisonSwap.swapResult(current.result),
            roi = current.roi,
        )
    }

    fun selectRoi(roi: SharpnessAnalyzer.RoiSelection?) {
        val current = _uiState.value as? ComparisonUiState.Success ?: return
        val updated = SharpnessAnalyzer.compare(
            current.first.analysisImage,
            current.second.analysisImage,
            roi = roi,
        )
        _uiState.value = current.copy(result = updated, roi = roi)
    }

    fun reset() {
        activeRequestId.incrementAndGet()
        _uiState.value = ComparisonUiState.Idle
    }

    private fun analyzePair(
        loader: () -> Pair<ImageLoader.PreparedCandidate, ImageLoader.PreparedCandidate>,
    ) {
        if (worker.isShutdown) return
        val requestId = activeRequestId.incrementAndGet()
        _uiState.value = ComparisonUiState.Loading

        worker.execute {
            try {
                val (first, second) = loader()
                if (activeRequestId.get() != requestId) {
                    recycleSafely(first)
                    recycleSafely(second)
                    return@execute
                }
                val comparison = SharpnessAnalyzer.compare(first.analysisImage, second.analysisImage)
                if (activeRequestId.get() != requestId) {
                    recycleSafely(first)
                    recycleSafely(second)
                    return@execute
                }
                _uiState.postValue(ComparisonUiState.Success(first, second, comparison))
            } catch (err: Exception) {
                if (activeRequestId.get() != requestId) {
                    return@execute
                }
                val reason = (err as? IOException)?.message
                _uiState.postValue(ComparisonUiState.Error(ErrorKind.DecodeFailed(reason)))
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        activeRequestId.incrementAndGet()
        worker.shutdownNow()
        val current = _uiState.value
        if (current is ComparisonUiState.Success) {
            recycleSafely(current.first)
            recycleSafely(current.second)
        }
    }

    private fun recycleSafely(candidate: ImageLoader.PreparedCandidate) {
        if (!candidate.previewBitmap.isRecycled) {
            candidate.previewBitmap.recycle()
        }
    }
}
