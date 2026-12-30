package com.sultan.aiaagent.ai

import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.sultan.aiaagent.App
import com.sultan.aiaagent.Channels
import com.sultan.aiaagent.R
import com.sultan.aiaagent.data.tr
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** A model offered for download. Files come straight from the publisher's repository and are checked by SHA-256. */
data class CatalogModel(
    val name: String, val file: String, val url: String, val sizeBytes: Long, val sha256: String, val license: String,
    val noteEn: String, val noteBn: String,
)

object Downloads {
    private const val TAG = "model-download"

    fun start(context: Context, url: String, file: String, sha256: String?, wifiOnly: Boolean) {
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf("url" to url, "file" to file, "sha256" to sha256))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
            .addTag(TAG).addTag("file:$file").build()
        WorkManager.getInstance(context).enqueueUniqueWork("model:$file", ExistingWorkPolicy.KEEP, request)
    }

    fun cancel(context: Context, file: String) {
        WorkManager.getInstance(context).cancelUniqueWork("model:$file")
        File((context.applicationContext as App).container.models.dir, "$file.part").delete()
    }

    fun observe(context: Context): Flow<List<WorkInfo>> = WorkManager.getInstance(context).getWorkInfosByTagFlow(TAG)

    fun isValidUrl(url: String) = url.toHttpUrlOrNull()?.let { it.isHttps && it.encodedPath.endsWith(".gguf", true) } == true
}

class ModelDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val file = inputData.getString("file").orEmpty()

    override suspend fun getForegroundInfo() = info(0f)

    private fun info(progress: Float): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, Channels.DOWNLOADS)
            .setSmallIcon(R.drawable.ic_agent).setContentTitle(tr("Downloading AI model", "AI মডেল ডাউনলোড হচ্ছে")).setContentText(file)
            .setProgress(100, (progress * 100).toInt(), progress <= 0f).setOngoing(true).setOnlyAlertOnce(true).build()
        return ForegroundInfo(file.hashCode(), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString("url").orEmpty()
        val store = (applicationContext as App).container.models
        if (!Downloads.isValidUrl(url) || ModelStore.safeName(file) != file) return@withContext fail("Invalid download address")
        runCatching { setForeground(info(0f)) } // not allowed when started from the background; the download still runs
        val target = File(store.dir, file)
        if (target.exists()) return@withContext Result.success()
        val part = File(store.dir, "$file.part")
        try {
            download(url, part, store)
            inputData.getString("sha256")?.let { expected ->
                if (!sha256(part).equals(expected, ignoreCase = true)) {
                    part.delete()
                    return@withContext fail(tr("The downloaded file is damaged. Please try again.", "ডাউনলোড করা ফাইলটি ত্রুটিপূর্ণ। আবার চেষ্টা করুন।"))
                }
            }
            store.finish(part, target)
            Result.success()
        } catch (e: PermanentFailure) {
            part.delete()
            fail(e.message.orEmpty())
        } catch (e: com.sultan.aiaagent.core.local.InvalidModelException) {
            part.delete()
            fail(e.message.orEmpty())
        } catch (e: IOException) {
            if (runAttemptCount < 5) Result.retry() else fail(e.message ?: "Download failed")
        }
    }

    private class PermanentFailure(message: String) : Exception(message)

    private suspend fun download(url: String, part: File, store: ModelStore) {
        val have = part.length()
        val request = Request.Builder().url(url).apply { if (have > 0) header("Range", "bytes=$have-") }.build()
        client.newCall(request).execute().use { r ->
            if (r.code == 416) return // already complete
            if (!r.isSuccessful) {
                if (r.code in 400..499 && r.code != 429) throw PermanentFailure("The server refused the download (HTTP ${r.code})")
                throw IOException("HTTP ${r.code}")
            }
            val resumed = r.code == 206
            val body = r.body!!
            val total = if (body.contentLength() > 0) body.contentLength() + (if (resumed) have else 0) else -1
            if (body.contentLength() > 0 && body.contentLength() + ModelStore.RESERVE > store.freeSpace()) {
                throw PermanentFailure(tr("Not enough free storage", "পর্যাপ্ত জায়গা নেই"))
            }
            FileOutputStream(part, resumed).use { out ->
                val buffer = ByteArray(1 shl 18)
                var done = if (resumed) have else 0L
                var shown = 0L
                val input = body.byteStream()
                while (true) {
                    if (isStopped) throw IOException("Stopped")
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    done += n
                    if (total > 0 && System.currentTimeMillis() - shown > 1000) {
                        shown = System.currentTimeMillis()
                        val p = done.toFloat() / total
                        setProgress(workDataOf("progress" to p))
                        applicationContext.getSystemService(NotificationManager::class.java).notify(file.hashCode(), info(p).notification)
                    }
                }
                if (total > 0 && done != total) throw IOException("Incomplete download")
            }
        }
    }

    private fun sha256(f: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buffer = ByteArray(1 shl 20)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun fail(message: String) = Result.failure(workDataOf("error" to message))

    companion object {
        // Model hosts redirect to a CDN; no credentials are attached to these requests.
        private val client = OkHttpClient.Builder().connectTimeout(30, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS)
            .followSslRedirects(false).build()
    }
}
