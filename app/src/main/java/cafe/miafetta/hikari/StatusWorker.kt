package cafe.miafetta.hikari

import android.content.Context
import androidx.work.Data
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.workDataOf

class StatusWorker(context: Context, params: WorkerParameters) : Worker(context, params) {

    private val cancellationToken = UploadCancellationToken()

    override fun onStopped() {
        cancellationToken.cancel()
        super.onStopped()
    }

    override fun doWork(): Result {
        if (isStopped) {
            cancellationToken.cancel()
            return Result.failure(buildOutputData("上传已取消", UploadFailureCategory.CANCELLED))
        }

        val expectedConnectionVersion = inputData.getLong(KEY_ENQUEUED_CONNECTION_VERSION, -1L)
        if (expectedConnectionVersion < 0L) {
            return Result.failure(buildOutputData("旧任务无法确认上传目标，请重新提交", UploadFailureCategory.SUPERSEDED))
        }
        if (runAttemptCount > MAX_RETRY_ATTEMPTS) {
            return Result.failure(buildOutputData("重试次数已达上限", UploadFailureCategory.RETRY_EXHAUSTED))
        }

        val result = StatusUploader.upload(
            context = applicationContext,
            expectedConnectionVersion = expectedConnectionVersion,
            cancellationToken = cancellationToken
        )

        return when {
            result.success -> Result.success(buildOutputData(result.message, result.category))
            isStopped || result.category == UploadFailureCategory.CANCELLED -> {
                Result.failure(buildOutputData("上传已取消", UploadFailureCategory.CANCELLED))
            }

            result.retryable && runAttemptCount < MAX_RETRY_ATTEMPTS -> Result.retry()
            result.retryable -> Result.failure(
                buildOutputData(
                    "重试次数已达上限（${result.message}）",
                    result.category
                )
            )

            else -> Result.failure(buildOutputData(result.message, result.category))
        }
    }

    private fun buildOutputData(message: String, category: UploadFailureCategory): Data {
        return workDataOf(
            KEY_RESULT_MESSAGE to message,
            KEY_RESULT_CATEGORY to category.name,
            KEY_FINISHED_AT_MILLIS to System.currentTimeMillis()
        )
    }

    companion object {
        const val UPLOAD_NOW_WORK_NAME = "PhoneStatusUploadNow"
        const val RECURRING_WORK_NAME = "PhoneStatusUpdate"
        const val KEY_ENQUEUED_CONNECTION_VERSION = "enqueued_connection_version"
        const val KEY_RESULT_MESSAGE = "result_message"
        const val KEY_RESULT_CATEGORY = "result_category"
        const val KEY_FINISHED_AT_MILLIS = "finished_at_millis"
        const val MAX_RETRY_ATTEMPTS = 2
        const val INITIAL_BACKOFF_SECONDS = 30L
    }
}
