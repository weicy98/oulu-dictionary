package com.oulu.app.input

/**
 * Reads the current text selection.
 *
 * UI Automation only: the clipboard approach is gone on purpose. Simulating
 * Ctrl+C meant the clipboard was read and rewritten on every lookup, which
 * destroyed whatever the user had copied — a copied screenshot was replaced by
 * the selected word and could not be pasted afterwards.
 *
 * The trade-off is coverage. Controls that expose no text pattern (a canvas, a
 * terminal, some legacy apps) yield nothing, where the clipboard trick would
 * have worked. That is the intended behaviour here: a lookup that does not
 * happen is better than silently eating the clipboard.
 */
object SelectionSource {

    /** Outcome of a read, with the reason so the UI can explain a miss. */
    data class Result(
        val text: String?,
        /** Non-null when the read failed or found nothing, for display. */
        val diagnostic: String? = null,
    )

    /**
     * Reads the selection on the calling thread.
     *
     * UI Automation is COM, so this must run on a thread that has initialised
     * COM; [UiaSelectionReader] handles that itself. Call it from a worker, not
     * from the composition thread, because a cross-process read can take tens
     * of milliseconds.
     */
    fun read(): Result {
        val detailed = UiaSelectionReader.readDetailed()
        return when (detailed.status) {
            UiaSelectionReader.Status.OK -> Result(detailed.text)
            UiaSelectionReader.Status.EMPTY_SELECTION ->
                Result(null, "没有选中文字")
            UiaSelectionReader.Status.NO_TEXT_PATTERN ->
                Result(null, "这个程序不支持读取选中文字")
            UiaSelectionReader.Status.NO_FOCUS ->
                Result(null, "没有获得焦点的窗口")
            UiaSelectionReader.Status.COM_FAILED,
            UiaSelectionReader.Status.CALL_FAILED ->
                Result(null, "读取选中文字失败")
        }
    }
}
