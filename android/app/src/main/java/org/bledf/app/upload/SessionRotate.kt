package org.bledf.app.upload

/**
 * Serializes close -> upload-if-content -> start so a live session is never
 * abandoned by startSession() overwriting current without a snapshot.
 */
class SessionRotate<T>(
    private val snapshotAndClose: (done: (T?) -> Unit) -> Unit,
    private val start: (id: String, linkedPageId: String?) -> Unit,
    private val upload: (T) -> Unit,
    private val hasContent: (T) -> Boolean,
    private val newIdleId: () -> String
) {
    fun rotateTo(newId: String, linkedPageId: String) {
        snapshotAndClose { closed ->
            if (closed != null && hasContent(closed)) upload(closed)
            start(newId, linkedPageId)
        }
    }

    fun closeAndUploadThenIdle() {
        snapshotAndClose { closed ->
            if (closed != null && hasContent(closed)) upload(closed)
            start(newIdleId(), null)
        }
    }

    fun closeAndUpload() {
        snapshotAndClose { closed ->
            if (closed != null && hasContent(closed)) upload(closed)
        }
    }
}
