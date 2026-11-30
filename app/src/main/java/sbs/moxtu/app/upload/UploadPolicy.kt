package sbs.moxtu.app.upload

object UploadPolicy {
    fun canRun(
        taskSite: String,
        taskScope: String,
        activeSite: String,
        activeScope: String?,
        taskAllowHttp: Boolean = false,
        activeAllowHttp: Boolean = false,
    ): Boolean =
        taskSite == activeSite && taskAllowHttp == activeAllowHttp &&
            (taskScope == "guest" || taskScope == activeScope)

    fun interruptedState(bytesSent: Long): String = if (bytesSent > 0) "UNCERTAIN" else "PAUSED"

    fun canRetryAutomatically(bytesSent: Long, attempts: Int, httpCode: Int): Boolean =
        bytesSent == 0L && attempts < 3 && httpCode == 0

    fun failedState(bytesSent: Long, httpCode: Int): String =
        if (bytesSent > 0 && httpCode !in setOf(400, 401, 403, 404, 405, 413, 415, 422, 429)) "UNCERTAIN" else "FAILED"
}
