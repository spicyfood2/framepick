package io.github.spicyfood2.framepick

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.spicyfood2.framepick.analysis.SharpnessAnalyzer
import io.github.spicyfood2.framepick.databinding.ActivityMainBinding

class MainActivity : AppCompatActivity() {

    private class LocalOpenMultipleDocuments : ActivityResultContracts.OpenMultipleDocuments() {
        override fun createIntent(context: Context, input: Array<String>): Intent {
            return super.createIntent(context, input).apply {
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }
        }
    }

    private lateinit var binding: ActivityMainBinding
    private val viewModel: ComparisonViewModel by viewModels()

    private val photoPickerLauncher =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(2)) { uris ->
            handleSelectedUris(uris)
        }

    private val documentPickerLauncher =
        registerForActivityResult(LocalOpenMultipleDocuments()) { uris ->
            handleSelectedUris(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val baseLeft = binding.contentContainer.paddingLeft
        val baseTop = binding.contentContainer.paddingTop
        val baseRight = binding.contentContainer.paddingRight
        val baseBottom = binding.contentContainer.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
            )
            binding.contentContainer.setPadding(
                baseLeft + bars.left,
                baseTop + bars.top,
                baseRight + bars.right,
                baseBottom + bars.bottom,
            )
            insets
        }

        ViewCompat.setAccessibilityHeading(binding.titleText, true)
        ViewCompat.setAccessibilityHeading(binding.verdictText, true)
        ViewCompat.setAccessibilityHeading(binding.cautionHeading, true)

        binding.btnTrySample.setOnClickListener {
            viewModel.runBuiltInSample(
                resources = applicationContext.resources,
                sharpResId = R.drawable.sample_sharp,
                softResId = R.drawable.sample_soft,
            )
        }
        binding.btnChoosePhotos.setOnClickListener { launchPhotoSelection() }
        binding.btnSwapCandidates.setOnClickListener { viewModel.swapCandidates() }
        binding.btnCompareAgain.setOnClickListener { viewModel.reset() }
        binding.btnResetRoi.setOnClickListener { viewModel.selectRoi(null) }
        binding.imageA.onRoiSelected = { roi -> viewModel.selectRoi(roi) }
        binding.imageB.onRoiSelected = { roi -> viewModel.selectRoi(roi) }

        viewModel.uiState.observe(this) { state ->
            renderState(state)
        }
    }

    private fun launchPhotoSelection() {
        try {
            if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
                photoPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
            } else {
                documentPickerLauncher.launch(arrayOf("image/*"))
            }
        } catch (_: ActivityNotFoundException) {
            viewModel.showNoPickerError()
        }
    }

    @VisibleForTesting
    internal fun handleSelectedUris(uris: List<Uri>) {
        viewModel.handleSelectedUris(applicationContext.contentResolver, uris)
    }

    @VisibleForTesting
    internal fun selectRoiForTest(roi: SharpnessAnalyzer.RoiSelection?) {
        viewModel.selectRoi(roi)
    }

    private fun renderState(state: ComparisonUiState) {
        when (state) {
            ComparisonUiState.Idle -> {
                setActionButtonsEnabled(enabled = true)
                clearPreviewBitmaps()
                binding.resultContainer.visibility = View.GONE
                binding.loadingProgress.visibility = View.GONE
                binding.statusCard.visibility = View.VISIBLE
                applyStatusStyle(isError = false)
                binding.statusText.text = getString(R.string.status_ready)
            }
            ComparisonUiState.Loading -> {
                setActionButtonsEnabled(enabled = false)
                clearPreviewBitmaps()
                binding.resultContainer.visibility = View.GONE
                binding.loadingProgress.visibility = View.VISIBLE
                binding.statusCard.visibility = View.VISIBLE
                applyStatusStyle(isError = false)
                binding.statusText.text = getString(R.string.status_analyzing)
            }
            is ComparisonUiState.Error -> {
                setActionButtonsEnabled(enabled = true)
                clearPreviewBitmaps()
                binding.resultContainer.visibility = View.GONE
                binding.loadingProgress.visibility = View.GONE
                binding.statusCard.visibility = View.VISIBLE
                applyStatusStyle(isError = true)
                binding.statusText.text = formatErrorMessage(state.kind)
            }
            is ComparisonUiState.Success -> {
                setActionButtonsEnabled(enabled = true)
                binding.loadingProgress.visibility = View.GONE
                binding.statusCard.visibility = View.GONE
                renderResult(state)
            }
        }
    }

    private fun formatErrorMessage(kind: ErrorKind): String = when (kind) {
        ErrorKind.Canceled -> getString(R.string.status_canceled)
        is ErrorKind.WrongCount -> getString(R.string.status_wrong_count, kind.actualCount)
        ErrorKind.NoPicker -> getString(R.string.status_no_picker)
        is ErrorKind.DecodeFailed -> {
            val safeReason = kind.reason?.takeIf { it.isNotBlank() }
                ?: getString(R.string.reason_unreadable_file)
            getString(R.string.status_decode_error, safeReason)
        }
    }

    private fun applyStatusStyle(isError: Boolean) {
        val strokeColor = ContextCompat.getColor(
            this,
            if (isError) R.color.accent_amber else R.color.stroke_subtle,
        )
        val textColor = ContextCompat.getColor(
            this,
            if (isError) R.color.accent_amber else R.color.text_secondary,
        )
        binding.statusCard.strokeColor = strokeColor
        binding.statusText.setTextColor(textColor)
    }

    private fun renderResult(state: ComparisonUiState.Success) {
        val result = state.result
        binding.imageA.setImageBitmap(state.first.previewBitmap)
        binding.imageB.setImageBitmap(state.second.previewBitmap)
        binding.imageA.setRoi(state.roi)
        binding.imageB.setRoi(state.roi)
        binding.btnResetRoi.visibility = if (state.roi != null) View.VISIBLE else View.GONE
        binding.roiHintText.text = if (state.roi != null) {
            getString(R.string.roi_active_hint)
        } else {
            getString(R.string.roi_default_hint)
        }
        binding.scoreAText.text = getString(R.string.score_format, result.scoreA)
        binding.scoreBText.text = getString(R.string.score_format, result.scoreB)

        val regionLabel = if (state.roi != null) {
            getString(R.string.region_selected_roi)
        } else {
            getString(R.string.region_center_square)
        }

        when (result.winner) {
            SharpnessAnalyzer.Winner.FIRST -> {
                binding.verdictText.text = getString(R.string.verdict_a_sharper)
                binding.explanationText.text =
                    getString(R.string.explanation_a_sharper, result.scoreA, result.scoreB, regionLabel)
            }
            SharpnessAnalyzer.Winner.SECOND -> {
                binding.verdictText.text = getString(R.string.verdict_b_sharper)
                binding.explanationText.text =
                    getString(R.string.explanation_b_sharper, result.scoreB, result.scoreA, regionLabel)
            }
            SharpnessAnalyzer.Winner.TIE -> {
                binding.verdictText.text = getString(R.string.verdict_tie)
                binding.explanationText.text =
                    getString(R.string.explanation_tie, result.scoreA, result.scoreB)
            }
        }

        binding.resultContainer.visibility = View.VISIBLE
    }

    private fun clearPreviewBitmaps() {
        binding.imageA.setRoi(null)
        binding.imageB.setRoi(null)
        binding.imageA.setImageDrawable(null)
        binding.imageB.setImageDrawable(null)
    }

    private fun setActionButtonsEnabled(enabled: Boolean) {
        binding.btnTrySample.isEnabled = enabled
        binding.btnChoosePhotos.isEnabled = enabled
        binding.btnSwapCandidates.isEnabled = enabled
        binding.btnCompareAgain.isEnabled = enabled
        binding.btnResetRoi.isEnabled = enabled
    }
}
