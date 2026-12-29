package io.github.spicyfood2.framepick

import android.net.Uri
import android.os.Bundle
import android.view.View
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AppCompatActivity
import io.github.spicyfood2.framepick.analysis.SelectionValidator
import io.github.spicyfood2.framepick.analysis.SharpnessAnalyzer
import io.github.spicyfood2.framepick.databinding.ActivityMainBinding
import io.github.spicyfood2.framepick.imaging.ImageLoader
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    private val photoPickerLauncher =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(2)) { uris ->
            handleSelectedUris(uris)
        }

    private val documentPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            handleSelectedUris(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnTrySample.setOnClickListener { runBuiltInSample() }
        binding.btnChoosePhotos.setOnClickListener { launchPhotoSelection() }
        binding.btnCompareAgain.setOnClickListener { resetComparison() }
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
    }

    private fun launchPhotoSelection() {
        if (ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        } else {
            documentPickerLauncher.launch(arrayOf("image/*"))
        }
    }

    @VisibleForTesting
    internal fun handleSelectedUris(uris: List<Uri>) {
        when (val outcome = SelectionValidator.validate(uris)) {
            SelectionValidator.Outcome.Canceled -> {
                binding.resultContainer.visibility = View.GONE
                binding.statusText.visibility = View.VISIBLE
                binding.statusText.text = getString(R.string.status_canceled)
            }
            is SelectionValidator.Outcome.WrongCount -> {
                binding.resultContainer.visibility = View.GONE
                binding.statusText.visibility = View.VISIBLE
                binding.statusText.text = getString(R.string.status_wrong_count, outcome.actualCount)
            }
            is SelectionValidator.Outcome.ValidPair -> {
                analyzePair(
                    loader = {
                        val first = ImageLoader.loadFromUri(contentResolver, outcome.first)
                        val second = ImageLoader.loadFromUri(contentResolver, outcome.second)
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
                val soft = ImageLoader.loadFromDrawable(resources, R.drawable.sample_soft)
                sharp to soft
            },
        )
    }

    private fun analyzePair(
        loader: () -> Pair<ImageLoader.PreparedCandidate, ImageLoader.PreparedCandidate>,
    ) {
        setBusy(true)
        binding.statusText.text = getString(R.string.status_analyzing)

        worker.execute {
            try {
                val (first, second) = loader()
                val comparison = SharpnessAnalyzer.compare(first.analysisImage, second.analysisImage)
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    setBusy(false)
                    renderResult(first, second, comparison)
                }
            } catch (err: Exception) {
                val reason = err.localizedMessage ?: err.javaClass.simpleName
                runOnUiThread {
                    if (isDestroyed || isFinishing) return@runOnUiThread
                    setBusy(false)
                    binding.resultContainer.visibility = View.GONE
                    binding.statusText.text = getString(R.string.status_decode_error, reason)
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

        binding.statusText.visibility = View.GONE
        binding.resultContainer.visibility = View.VISIBLE
    }

    private fun resetComparison() {
        binding.imageA.setImageDrawable(null)
        binding.imageB.setImageDrawable(null)
        binding.resultContainer.visibility = View.GONE
        binding.statusText.visibility = View.VISIBLE
        binding.statusText.text = getString(R.string.status_ready)
    }

    private fun setBusy(busy: Boolean) {
        binding.btnTrySample.isEnabled = !busy
        binding.btnChoosePhotos.isEnabled = !busy
        binding.statusText.visibility = View.VISIBLE
    }
}
