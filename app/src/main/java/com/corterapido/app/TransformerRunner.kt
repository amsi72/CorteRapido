package com.corterapido.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

@UnstableApi
internal object TransformerRunner {

    suspend fun run(
        context: Context,
        plan: ResolvedCompressionPlan?,
        outputPath: String,
        onProgress: ((Int) -> Unit)? = null,
        startBlock: (Transformer) -> Unit
    ): Result<String> = suspendCancellableCoroutine { cont ->
        val mainHandler = Handler(Looper.getMainLooper())
        val finished = AtomicBoolean(false)
        val transformerRef = AtomicReference<Transformer?>()

        val progressHolder = ProgressHolder()
        val pollRunnable = object : Runnable {
            override fun run() {
                if (finished.get()) return
                val transformer = transformerRef.get() ?: return
                try {
                    if (transformer.getProgress(progressHolder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress?.invoke(progressHolder.progress.coerceIn(0, 99))
                    }
                } catch (_: Exception) {
                }
                if (!finished.get()) {
                    mainHandler.postDelayed(this, 120L)
                }
            }
        }

        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.removeCallbacks(pollRunnable)
                onProgress?.invoke(100)
                if (cont.isActive) cont.resume(Result.success(outputPath))
            }

            override fun onError(
                composition: Composition,
                exportResult: ExportResult,
                exportException: ExportException
            ) {
                if (!finished.compareAndSet(false, true)) return
                mainHandler.removeCallbacks(pollRunnable)
                if (cont.isActive) cont.resume(Result.failure(exportException))
            }
        }

        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) {
                mainHandler.post {
                    mainHandler.removeCallbacks(pollRunnable)
                    runCatching { transformerRef.get()?.cancel() }
                }
            }
        }

        mainHandler.post {
            if (finished.get()) return@post
            try {
                val transformer = VideoCompressor.buildTransformer(context, plan, listener)
                transformerRef.set(transformer)
                startBlock(transformer)
                mainHandler.postDelayed(pollRunnable, 120L)
            } catch (t: Throwable) {
                if (finished.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(pollRunnable)
                    if (cont.isActive) cont.resume(Result.failure(t))
                }
            }
        }
    }
}
