package com.skydive.assistant.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

class SessionManager {
    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private val _annotations = MutableStateFlow<List<AnnotationItem>>(emptyList())
    val annotations: StateFlow<List<AnnotationItem>> = _annotations.asStateFlow()

    private val nextId = AtomicLong(1L)
    private var latencySamples = 0L
    private var latencySum = 0L

    fun updateState(transform: (SessionUiState) -> SessionUiState) {
        _state.update(transform)
    }

    fun log(role: String, text: String) {
        if (text.isBlank()) return
        val entry = ActivityEntry(id = nextId.getAndIncrement(), role = role, text = text)
        _state.update { current ->
            val updated = (listOf(entry) + current.activities).take(60)
            current.copy(activities = updated)
        }
    }

    fun recordLatency(ms: Long) {
        latencySamples += 1
        latencySum += ms
        _state.update { it.copy(averageLatencyMs = latencySum / latencySamples) }
    }

    fun incrementStep() {
        _state.update { it.copy(stepsExecuted = it.stepsExecuted + 1) }
    }

    fun clearActivities() {
        _state.update { it.copy(activities = emptyList(), stepsExecuted = 0) }
    }

    fun addAnnotation(item: AnnotationItem) {
        _annotations.update { current ->
            val next = current + item
            _state.update { s -> s.copy(annotationCount = next.size) }
            next
        }
    }

    fun removeAnnotation(id: String) {
        _annotations.update { current ->
            val next = current.filterNot { it.id == id }
            _state.update { s -> s.copy(annotationCount = next.size) }
            next
        }
    }

    fun clearAnnotations() {
        _annotations.value = emptyList()
        _state.update { it.copy(annotationCount = 0) }
    }
}
