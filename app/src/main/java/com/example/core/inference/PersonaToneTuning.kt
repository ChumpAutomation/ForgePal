package com.example.core.inference

import com.example.data.local.entity.PersonaEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import kotlin.math.roundToInt

data class PersonaToneValues(
    val sarcasm: Float,
    val verbosity: Float,
    val chaos: Float,
) {
    fun clamped(): PersonaToneValues = copy(
        sarcasm = if (sarcasm.isNaN()) PersonaToneTuning.DEFAULT_SARCASM else sarcasm.coerceIn(0f, 1f),
        verbosity = if (verbosity.isNaN()) PersonaToneTuning.DEFAULT_VERBOSITY else verbosity.coerceIn(0f, 1f),
        chaos = if (chaos.isNaN()) PersonaToneTuning.DEFAULT_CHAOS else chaos.coerceIn(0f, 1f),
    )
}

/**
 * Pure tone mapping helpers converting the Sarcasm / Length / Chaos sliders
 * into per-turn generation parameters without reloading the GGUF model.
 */
object PersonaToneTuning {
    const val DEFAULT_SARCASM = 0f
    const val DEFAULT_VERBOSITY = 0.5f
    const val DEFAULT_CHAOS = 0f

    fun isNeutral(persona: PersonaEntity): Boolean =
        abs(persona.toneSarcasm - DEFAULT_SARCASM) < 0.01f &&
            abs(persona.toneVerbosity - DEFAULT_VERBOSITY) < 0.01f &&
            abs(persona.toneChaos - DEFAULT_CHAOS) < 0.01f

    fun effectiveTemperature(persona: PersonaEntity): Float {
        val base = if (persona.temperature.isNaN()) 0.6f else persona.temperature
        val chaos = if (persona.toneChaos.isNaN()) 0f else persona.toneChaos.coerceIn(0f, 1f)
        return (base + chaos * 0.45f).coerceIn(0.1f, 1.35f)
    }

    fun effectiveMaxTokens(persona: PersonaEntity): Int {
        val v = if (persona.toneVerbosity.isNaN()) DEFAULT_VERBOSITY else persona.toneVerbosity.coerceIn(0f, 1f)
        val rawTarget = if (v <= 0.5f) {
            256f + (v / 0.5f) * (1024f - 256f)
        } else {
            1024f + ((v - 0.5f) / 0.5f) * (2048f - 1024f)
        }
        val cap = persona.contextLength.coerceAtMost(2048).coerceAtLeast(192)
        return rawTarget.roundToInt().coerceIn(192, cap)
    }

    fun buildToneDirective(persona: PersonaEntity): String {
        if (isNeutral(persona)) return ""
        val sarcasm = if (persona.toneSarcasm.isNaN()) DEFAULT_SARCASM else persona.toneSarcasm.coerceIn(0f, 1f)
        val verbosity = if (persona.toneVerbosity.isNaN()) DEFAULT_VERBOSITY else persona.toneVerbosity.coerceIn(0f, 1f)
        val chaos = if (persona.toneChaos.isNaN()) DEFAULT_CHAOS else persona.toneChaos.coerceIn(0f, 1f)

        val sarcasmNote = when {
            sarcasm < 0.2f -> "straightforward and earnest"
            sarcasm < 0.5f -> "lightly wry"
            sarcasm < 0.8f -> "noticeably sarcastic and deadpan"
            else -> "sharply sarcastic and roasting (stay Play-safe)"
        }
        val lengthNote = when {
            verbosity < 0.25f -> "ultra-concise (1-3 tight sentences or bullets)"
            verbosity < 0.65f -> "balanced and clear"
            else -> "detailed and thorough"
        }
        val chaosNote = when {
            chaos < 0.25f -> "grounded and methodical"
            chaos < 0.6f -> "playful and inventive"
            else -> "wildly imaginative and tangential while remaining useful"
        }
        return "Tone calibration (live override): Sarcasm ${(sarcasm * 100).roundToInt()}% ($sarcasmNote); " +
            "Length ${(verbosity * 100).roundToInt()}% ($lengthNote); " +
            "Chaos ${(chaos * 100).roundToInt()}% ($chaosNote)."
    }

    fun applyValues(persona: PersonaEntity, values: PersonaToneValues): PersonaEntity {
        val c = values.clamped()
        return persona.copy(
            toneSarcasm = c.sarcasm,
            toneVerbosity = c.verbosity,
            toneChaos = c.chaos,
        )
    }
}

/**
 * Per-persona debouncer ensuring rapid slider drags coalesce cleanly into a single DB write,
 * commits are serialized per personaId, and switching personas mid-debounce commits to the original ID.
 */
class PersonaToneDebouncer(
    private val scope: CoroutineScope,
    private val debounceMs: Long = 250L,
    private val onCommit: suspend (personaId: String, values: PersonaToneValues) -> Unit,
) {
    private val _pendingByPersona = MutableStateFlow<Map<String, PersonaToneValues>>(emptyMap())
    val pendingByPersona: StateFlow<Map<String, PersonaToneValues>> = _pendingByPersona.asStateFlow()

    private val jobs = mutableMapOf<String, Job>()
    private val mutexes = mutableMapOf<String, Mutex>()
    private val lock = Any()

    fun schedule(personaId: String, sarcasm: Float, verbosity: Float, chaos: Float) {
        val clamped = PersonaToneValues(sarcasm, verbosity, chaos).clamped()
        synchronized(lock) {
            _pendingByPersona.update { it + (personaId to clamped) }
            jobs.remove(personaId)?.cancel()
            jobs[personaId] = scope.launch {
                delay(debounceMs)
                commitPendingInternal(personaId, clamped)
            }
        }
    }

    fun flushNow(personaId: String? = null) {
        synchronized(lock) {
            val ids = if (personaId != null) {
                listOfNotNull(personaId.takeIf { _pendingByPersona.value.containsKey(it) })
            } else {
                _pendingByPersona.value.keys.toList()
            }
            ids.forEach { id ->
                jobs.remove(id)?.cancel()
                val vals = _pendingByPersona.value[id] ?: return@forEach
                jobs[id] = scope.launch {
                    commitPendingInternal(id, vals)
                }
            }
        }
    }

    suspend fun flushAndAwait(personaId: String? = null) {
        val toFlush: List<Pair<String, PersonaToneValues>> = synchronized(lock) {
            val ids = if (personaId != null) {
                listOfNotNull(personaId.takeIf { _pendingByPersona.value.containsKey(it) })
            } else {
                _pendingByPersona.value.keys.toList()
            }
            ids.mapNotNull { id ->
                jobs.remove(id)?.cancel()
                val vals = _pendingByPersona.value[id] ?: return@mapNotNull null
                id to vals
            }
        }
        toFlush.forEach { (id, vals) ->
            commitPendingInternal(id, vals)
        }
    }

    fun effectivePersona(persona: PersonaEntity): PersonaEntity {
        val pending = _pendingByPersona.value[persona.id] ?: return persona
        return PersonaToneTuning.applyValues(persona, pending)
    }

    private suspend fun commitPendingInternal(personaId: String, values: PersonaToneValues) {
        val mutex = synchronized(lock) { mutexes.getOrPut(personaId) { Mutex() } }
        mutex.withLock {
            val latest = synchronized(lock) { _pendingByPersona.value[personaId] } ?: return
            if (latest != values) return
            onCommit(personaId, latest)
            synchronized(lock) {
                if (_pendingByPersona.value[personaId] == latest) {
                    _pendingByPersona.update { it - personaId }
                }
                if (jobs[personaId]?.isCompleted == true) {
                    jobs.remove(personaId)
                }
            }
        }
    }
}
