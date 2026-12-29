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
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.spicyfood2.framepick.analysis.SelectionValidator
import io.github.spicyfood2.framepick.analysis.SharpnessAnalyzer
import io.github.spicyfood2.framepick.databinding.ActivityMainBinding
import io.github.spicyfood2.framepick.imaging.ImageLoader
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

class MainActivity : AppCompatActivity() {

    private class LocalOpenMultipleDocuments : ActivityResultContracts.OpenMultipleDocuments() {
        override fun createIntent(context: Context, input: Array<String>): Intent {
            return super.createIntent(context, input).apply {
                putExtra(Intent.EXTRA_LOCAL_ONLY, true)
            }
        }
    }

    private lateinit var binding: ActivityMainBinding
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val activeRequestId = AtomicLong(0L)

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

        binding.btnTrySample.setOnClickListener { runBuiltInSample() }
        binding.btnChoosePhotos.setOnClickListener { launchPhotoSelection() }
        binding.btnCompareAgain.setOnClickListener { resetComparison() }
    }

    override fun onDestroy() {
        super.onDestroy()
        activeRequestId.incrementAndGet()
        worker.shutdownNow()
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
            binding.resultContainer.visibility = View.GONE
            binding.statusCard.visibility = View.VISIBLE
            binding.statusText.text = getString(R.string.status_no_picker)
        }
    }

    @VisibleForTesting
    internal fun handleSelectedUris(uris: List<Uri>) {
        when (val outcome = SelectionValidator.validate(uris)) {
            SelectionValidator.Outcome.Canceled -> {
                activeRequestId.incrementAndGet()
                binding.resultContainer.visibility = View.GONE
                binding.statusCard.visibility = View.VISIBLE
                binding.statusText.text = getString(R.string.status_canceled)
            }
            is SelectionValidator.Outcome.WrongCount -> {
                activeRequestId.incrementAndGet()
                binding.resultContainer.visibility = View.GONE
                binding.statusCard.visibility = View.VISIBLE
                binding.statusText.text = getString(R.string.status_wrong_count, outcome.actualCount)
            }
            is SelectionValidator.Outcome.ValidPair -> {
                analyzePair(
                    loader = {
                        val first = ImageLoader.loadFromUri(contentResolver, outcome.first)
                        val second = try {
                            ImageLoader.loadFromUri(contentResolver, outcome.second)
                        } catch (err: Exception) {
                            if (!first.previewBitmap.isRecycled) first.previewBitmap.recycle()
                            throw err
                        }
                        first to second
                    },
                )
            }
        }
    }

    private fun runBuiltInSample() {
        analyzePair(
            loader = {
                val sharp = ImageLoader.loadFromDrawable(resources, R.drawable.sample_sharp)
                val soft = try {
                    ImageLoader.loadFromDrawable(resources, R.drawable.sample_soft)
                } catch (err: Exception) {
                    if (!sharp.previewBitmap.isRecycled) sharp.previewBitmap.recycle()
                    throw err
                }
                sharp to soft
            },
        )
    }

    private fun analyzePair(
        loader: () -> Pair<ImageLoader.PreparedCandidate, ImageLoader.PreparedCandidate>,
    ) {
        if (worker.isShutdown) return
        val requestId = activeRequestId.incrementAndGet()
        setBusy(true)
        binding.resultContainer.visibility = View.GONE
        binding.statusText.text = getString(R.string.status_analyzing)

        worker.execute {
            try {
                val (first, second) = loader()
                if (activeRequestId.get() != requestId) {
                    if (!first.previewBitmap.isRecycled) first.previewBitmap.recycle()
                    if (!second.previewBitmap.isRecycled) second.previewBitmap.recycle()
                    return@execute
                }
                val comparison = SharpnessAnalyzer.compare(first.analysisImage, second.analysisImage)
                runOnUiThread {
                    if (isDestroyed || isFinishing || activeRequestId.get() != requestId) {
                        if (!first.previewBitmap.isRecycled) first.previewBitmap.recycle()
                        if (!second.previewBitmap.isRecycled) second.previewBitmap.recycle()
                        return@runOnUiThread
                    }
                    setBusy(false)
                    renderResult(first, second, comparison)
                }
            } catch (err: Exception) {
                val safeReason = when (err) {
                    is IOException -> err.message ?: getString(R.string.reason_unreadable_file)
                    else -> getString(R.string.reason_unreadable_file)
                }
                runOnUiThread {
                    if (isDestroyed || isFinishing || activeRequestId.get() != requestId) {
                        return@runOnUiThread
                    }
                    setBusy(false)
                    binding.resultContainer.visibility = View.GONE
                    binding.statusCard.visibility = View.VISIBLE
                    binding.statusText.text = getString(R.string.status_decode_error, safeReason)
                }
            }
        }
    }

    private fun renderResult(
        first: ImageLoader.PreparedCandidate,
        second: ImageLoader.PreparedCandidate,
        result: SharpnessAnalyzer.ComparisonResult,
    ) {
        binding.imageA.setImageBitmap(first.previewBitmap)
        binding.imageB.setImageBitmap(second.previewBitmap)
        binding.scoreAText.text = getString(R.string.score_format, result.scoreA)
        binding.scoreBText.text = getString(R.string.score_format, result.scoreB)

        when (result.winner) {
            SharpnessAnalyzer.Winner.FIRST -> {
                binding.verdictText.text = getString(R.string.verdict_a_sharper)
                binding.explanationText.text =
                    getString(R.string.explanation_a_sharper, result.scoreA, result.scoreB)
            }
            SharpnessAnalyzer.Winner.SECOND -> {
                binding.verdictText.text = getString(R.string.verdict_b_sharper)
                binding.explanationText.text =
                    getString(R.string.explanation_b_sharper, result.scoreB, result.scoreA)
            }
            SharpnessAnalyzer.Winner.TIE -> {
                binding.verdictText.text = getString(R.string.verdict_tie)
                binding.explanationText.text =
                    getString(R.string.explanation_tie, result.scoreA, result.scoreB)
            }
        }

        binding.statusCard.visibility = View.GONE
        binding.resultContainer.visibility = View.VISIBLE
    }

    private fun resetComparison() {
        activeRequestId.incrementAndGet()
        setBusy(false)
        binding.imageA.setImageDrawable(null)
        binding.imageB.setImageDrawable(null)
        binding.resultContainer.visibility = View.GONE
        binding.statusCard.visibility = View.VISIBLE
        binding.statusText.text = getString(R.string.status_ready)
    }

    private fun setBusy(busy: Boolean) {
        binding.btnTrySample.isEnabled = !busy
        binding.btnChoosePhotos.isEnabled = !busy
        binding.btnCompareAgain.isEnabled = !busy
        binding.statusCard.visibility = View.VISIBLE
    }
}
