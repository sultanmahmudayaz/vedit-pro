package com.veditpro.editor

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

enum class FilterType(val labelRes: Int) {
    NONE(R.string.f_none),
    GRAY(R.string.f_gray),
    BRIGHT(R.string.f_bright),
    CONTRAST(R.string.f_contrast),
    DARK(R.string.f_dark)
}

const val IMAGE_CLIP_MS = 3000L

data class Clip(
    val id: Long,
    val uri: Uri,
    val isImage: Boolean,
    val durationMs: Long,
    val startMs: Long,
    val endMs: Long,
    val filter: FilterType = FilterType.NONE
) {
    val lengthMs: Long get() = endMs - startMs
}

data class Project(
    val clips: List<Clip> = emptyList(),
    val text: String = "",
    val musicUri: Uri? = null,
    val musicName: String = "",
    val ratioIndex: Int = 0
)

val Ratios: List<Pair<String, Float>> = listOf(
    "16:9" to 16f / 9f,
    "9:16" to 9f / 16f,
    "1:1" to 1f,
    "4:5" to 4f / 5f,
    "3:4" to 3f / 4f,
    "21:9" to 21f / 9f
)

/** Holds the non-destructive project plus undo/redo history. Source files are never modified. */
class EditorState {
    var project by mutableStateOf(Project())
        private set
    var selectedId by mutableStateOf<Long?>(null)
    private val undoStack = mutableStateListOf<Project>()
    private val redoStack = mutableStateListOf<Project>()
    private var nextId = 1L

    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val selected: Clip? get() = project.clips.firstOrNull { it.id == selectedId }

    fun newId(): Long = nextId++

    fun commit(p: Project) {
        undoStack.add(project)
        if (undoStack.size > 50) undoStack.removeAt(0)
        redoStack.clear()
        project = p
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        redoStack.add(project)
        project = undoStack.removeAt(undoStack.lastIndex)
        fixSelection()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        undoStack.add(project)
        project = redoStack.removeAt(redoStack.lastIndex)
        fixSelection()
    }

    private fun fixSelection() {
        if (project.clips.none { it.id == selectedId }) selectedId = project.clips.firstOrNull()?.id
    }

    fun addClips(new: List<Clip>) {
        if (new.isEmpty()) return
        commit(project.copy(clips = project.clips + new))
        if (selectedId == null) selectedId = new.first().id
    }

    fun updateClip(c: Clip) =
        commit(project.copy(clips = project.clips.map { if (it.id == c.id) c else it }))

    fun delete(id: Long) {
        commit(project.copy(clips = project.clips.filter { it.id != id }))
        fixSelection()
    }

    fun duplicate(id: Long) {
        val i = project.clips.indexOfFirst { it.id == id }
        if (i < 0) return
        val copy = project.clips[i].copy(id = newId())
        val list = project.clips.toMutableList().also { it.add(i + 1, copy) }
        commit(project.copy(clips = list))
        selectedId = copy.id
    }

    fun move(id: Long, delta: Int) {
        val i = project.clips.indexOfFirst { it.id == id }
        val j = i + delta
        if (i < 0 || j !in project.clips.indices) return
        val list = project.clips.toMutableList()
        val c = list.removeAt(i)
        list.add(j, c)
        commit(project.copy(clips = list))
    }

    /** Splits the clip at an absolute position inside the source file. Returns false if too close to an edge. */
    fun split(id: Long, atSourceMs: Long): Boolean {
        val i = project.clips.indexOfFirst { it.id == id }
        if (i < 0) return false
        val c = project.clips[i]
        if (c.isImage || atSourceMs <= c.startMs + 200 || atSourceMs >= c.endMs - 200) return false
        val a = c.copy(endMs = atSourceMs)
        val b = c.copy(id = newId(), startMs = atSourceMs)
        val list = project.clips.toMutableList()
        list[i] = a
        list.add(i + 1, b)
        commit(project.copy(clips = list))
        return true
    }

    fun setText(t: String) = commit(project.copy(text = t))
    fun setMusic(uri: Uri?, name: String) = commit(project.copy(musicUri = uri, musicName = name))
    fun setRatio(i: Int) = commit(project.copy(ratioIndex = i))
}
