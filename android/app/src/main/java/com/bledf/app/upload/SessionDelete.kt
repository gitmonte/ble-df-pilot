package com.bledf.app.upload

import java.io.File

object SessionDelete {
    data class DeletePlan(
        val dirsToDelete: List<File>,
        val skippedActiveId: String?,
        val deleteCount: Int,
        val notUploadedAmongDelete: Int,
    )

    fun buildPlan(
        saved: List<LeftoverSessions.SavedSession>,
        selectedIds: Set<String>,
        deleteAll: Boolean,
    ): DeletePlan {
        val activeId = saved.firstOrNull { it.isCurrent }?.id
        val candidates = if (deleteAll) saved.map { it.id }.toSet() else selectedIds
        val dirs = ArrayList<File>()
        var notUploaded = 0
        var skippedActive: String? = null
        for (s in saved) {
            if (!candidates.contains(s.id)) continue
            if (s.isCurrent) {
                skippedActive = s.id
                continue
            }
            dirs.add(s.dir)
            if (!s.uploaded) notUploaded++
        }
        return DeletePlan(
            dirsToDelete = dirs,
            skippedActiveId = skippedActive,
            deleteCount = dirs.size,
            notUploadedAmongDelete = notUploaded,
        )
    }

    fun confirmationText(plan: DeletePlan): String {
        val n = plan.deleteCount
        val m = plan.notUploadedAmongDelete
        return "$n sessions, $m not uploaded yet. Delete permanently?"
    }

    fun deleteSessionDirs(dirs: List<File>): Int {
        var deleted = 0
        for (dir in dirs) {
            if (!dir.isDirectory) continue
            if (dir.deleteRecursively()) deleted++
        }
        return deleted
    }
}