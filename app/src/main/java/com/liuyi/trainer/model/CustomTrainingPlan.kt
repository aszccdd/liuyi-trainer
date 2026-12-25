package com.liuyi.trainer.model

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

const val CUSTOM_MIN_REPS = 1
const val CUSTOM_MAX_REPS = 999
const val CUSTOM_MIN_REST_SECONDS = 0
const val CUSTOM_MAX_REST_SECONDS = 600
const val CUSTOM_MAX_SETS = 30

@Immutable
data class CustomTrainingSetConfig(
    val id: Long,
    val targetReps: Int,
    val restAfterSeconds: Int,
)

@Immutable
data class CustomTrainingPlan(
    val sets: List<CustomTrainingSetConfig>,
) {
    val totalSets: Int
        get() = sets.size

    val totalTargetReps: Int
        get() = sets.sumOf { it.targetReps }

    fun normalized(): CustomTrainingPlan {
        val safeSets = sets.ifEmpty { defaultCustomTrainingPlan().sets }
            .take(CUSTOM_MAX_SETS)
            .mapIndexed { index, set ->
                set.copy(
                    id = if (set.id > 0L) set.id else (index + 1).toLong(),
                    targetReps = set.targetReps.coerceIn(CUSTOM_MIN_REPS, CUSTOM_MAX_REPS),
                    restAfterSeconds = set.restAfterSeconds.coerceIn(
                        CUSTOM_MIN_REST_SECONDS,
                        CUSTOM_MAX_REST_SECONDS,
                    ),
                )
            }
        return CustomTrainingPlan(sets = safeSets)
    }

    fun estimatedDurationSeconds(cycleSeconds: Int): Int {
        val safeCycle = cycleSeconds.coerceAtLeast(1)
        val workSeconds = sets.sumOf { it.targetReps * safeCycle }
        val restSeconds = if (sets.size > 1) {
            sets.dropLast(1).sumOf { it.restAfterSeconds }
        } else {
            0
        }
        return workSeconds + restSeconds
    }
}

fun defaultCustomTrainingPlan(): CustomTrainingPlan = CustomTrainingPlan(
    sets = listOf(
        CustomTrainingSetConfig(id = 1L, targetReps = 20, restAfterSeconds = 30),
        CustomTrainingSetConfig(id = 2L, targetReps = 15, restAfterSeconds = 30),
    ),
)

object CustomTrainingPlanCodec {
    fun encode(plan: CustomTrainingPlan): String {
        val array = JSONArray()
        plan.normalized().sets.forEach { set ->
            array.put(
                JSONObject().apply {
                    put("id", set.id)
                    put("targetReps", set.targetReps)
                    put("restAfterSeconds", set.restAfterSeconds)
                },
            )
        }
        return array.toString()
    }

    fun decode(rawJson: String?): CustomTrainingPlan {
        if (rawJson.isNullOrBlank()) {
            return defaultCustomTrainingPlan()
        }
        return runCatching {
            val array = JSONArray(rawJson)
            val parsed = buildList {
                for (index in 0 until array.length()) {
                    val obj = array.optJSONObject(index) ?: continue
                    val id = obj.optLong("id", (index + 1).toLong())
                    val targetReps = obj.optInt("targetReps", 15)
                        .coerceIn(CUSTOM_MIN_REPS, CUSTOM_MAX_REPS)
                    val restAfterSeconds = obj.optInt("restAfterSeconds", 30)
                        .coerceIn(CUSTOM_MIN_REST_SECONDS, CUSTOM_MAX_REST_SECONDS)
                    add(
                        CustomTrainingSetConfig(
                            id = id,
                            targetReps = targetReps,
                            restAfterSeconds = restAfterSeconds,
                        ),
                    )
                }
            }
            if (parsed.isEmpty()) {
                defaultCustomTrainingPlan()
            } else {
                CustomTrainingPlan(sets = parsed).normalized()
            }
        }.getOrElse { defaultCustomTrainingPlan() }
    }
}
