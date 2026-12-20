package io.github.abhik9.caffeinedose.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.abhik9.caffeinedose.R
import io.github.abhik9.caffeinedose.core.DurationDraft
import io.github.abhik9.caffeinedose.core.DurationSetting
import io.github.abhik9.caffeinedose.core.Timer
import io.github.abhik9.caffeinedose.core.ceilMinutes
import io.github.abhik9.caffeinedose.core.formatCountdown
import io.github.abhik9.caffeinedose.system.endTime
import kotlinx.coroutines.delay
import java.time.ZoneId
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val PRESETS_MINUTES = listOf(5, 15, 30, 60, 120, 240)

/**
 * Remaining time of [timer], ticking every second, aligned on its deadline so that the displayed seconds are exact.
 * @param elapsedNow the `elapsedRealtime` clock.
 */
@Composable
private fun rememberRemaining(timer: Timer, elapsedNow: () -> Long): Duration {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val remaining by produceState((timer.deadline - elapsedNow()).milliseconds, timer.deadline, lifecycle) {
        // The service owns expiration. Only the visible countdown needs one-second ticks.
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                value = (timer.deadline - elapsedNow()).coerceAtLeast(0).milliseconds
                if (value == Duration.ZERO) break
                val untilNextSecond = value.inWholeMilliseconds % 1_000
                delay(if (untilNextSecond > 0) untilNextSecond.milliseconds else 1.seconds)
            }
        }
    }
    return remaining
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TimerCard(state: MainUiState, actions: MainActions, elapsedNow: () -> Long, modifier: Modifier = Modifier) = Card(
    modifier = modifier,
    colors = if (state.timer != null) {
        CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    } else {
        CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
    },
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val timer = state.timer
        if (timer == null) {
            Text(stringResource(R.string.timer_idle_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.timer_idle_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            return@Column
        }
        if (timer.untilUnplugged) {
            Text(stringResource(R.string.timer_while_charging_title), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.until_unplugged), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = actions::stop) { Text(stringResource(R.string.action_stop)) }
            return@Column
        }
        val remaining = rememberRemaining(timer, elapsedNow)
        val remainingDescription =
            stringResource(R.string.timer_remaining_description, formatMinutes(if (remaining.isPositive()) ceilMinutes(remaining) else 0))
        val context = LocalContext.current
        // Changing zones updates the local label even if the UTC end timestamp stays the same.
        val endsAt = remember(timer.endsAt, ZoneId.systemDefault()) { context.endTime(timer) }
        val increment = state.settings.minutes(DurationSetting.INCREMENT)
        val decrement = state.settings.minutes(DurationSetting.DECREMENT)

        Text(stringResource(R.string.timer_remaining), style = MaterialTheme.typography.labelLarge)
        Text(
            text = formatCountdown(remaining),
            // A full-day countdown must stay together on narrow screens and with large system fonts.
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = MaterialTheme.typography.displayLarge.fontSize),
            style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
            // Expose a minute-based description to accessibility services while the visible text counts seconds.
            modifier = Modifier.clearAndSetSemantics { contentDescription = remainingDescription },
        )
        Text(stringResource(R.string.until, endsAt), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(16.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AdjustmentButton(
                label = stringResource(R.string.action_reduce, decrement),
                description = stringResource(R.string.reduce_description, formatMinutes(decrement)),
                onClick = actions::reduce,
                enabled = remaining > decrement.minutes,
            )
            AdjustmentButton(
                label = stringResource(R.string.action_extend, increment),
                description = stringResource(R.string.extend_description, formatMinutes(increment)),
                onClick = actions::extend,
            )
            OutlinedButton(onClick = actions::stop) { Text(stringResource(R.string.action_stop)) }
        }
    }
}

/** Keep compact signs on screen and spell out the operation for screen readers that skip punctuation. */
@Composable
private fun AdjustmentButton(label: String, description: String, onClick: () -> Unit, enabled: Boolean = true) {
    FilledTonalButton(onClick = onClick, enabled = enabled) {
        Text(label, modifier = Modifier.clearAndSetSemantics { contentDescription = description })
    }
}

@Composable
internal fun StartTimerCard(state: MainUiState, actions: MainActions, elapsedNow: () -> Long, modifier: Modifier = Modifier) = Card(
    modifier = modifier,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val running = state.timer != null
        Text(
            text = stringResource(if (running) R.string.start_timer_title_running else R.string.start_timer_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        // A different deadline or idle default starts a fresh draft. Edits survive rotation and ordinary state updates.
        val timed = state.timer?.takeUnless { it.untilUnplugged }
        val default = state.settings.minutes(DurationSetting.INITIAL)
        key(state.timer?.deadline, default.takeIf { timed == null }) {
            val initial = remember { timed?.let { ceilMinutes((it.deadline - elapsedNow()).milliseconds) } ?: default }
            DurationEditor(initial, running, actions::start)
        }
        if (state.timer?.untilUnplugged != true) {
            OutlinedButton(onClick = actions::startWhileCharging, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.action_start_while_charging))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DurationEditor(initial: Int, running: Boolean, onStart: (Int) -> Unit) {
    var hours by rememberSaveable { mutableStateOf((initial / 60).toString()) }
    var minutes by rememberSaveable { mutableStateOf((initial % 60).toString()) }
    val focus = LocalFocusManager.current
    val draft = remember(hours, minutes) { DurationDraft(hours, minutes) }
    val total = draft.totalMinutes
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PRESETS_MINUTES.forEach { preset ->
            val chipFocus = remember { FocusRequester() }
            FilterChip(
                modifier = Modifier.focusProperties { canFocus = true }.focusRequester(chipFocus),
                selected = total == preset,
                onClick = {
                    // Android 8 can refocus the first editor when focus is cleared. Let the selected
                    // preset take focus even in touch mode so the keyboard stays out of the way.
                    if (!chipFocus.requestFocus()) focus.clearFocus()
                    hours = (preset / 60).toString()
                    minutes = (preset % 60).toString()
                },
                label = { Text(formatMinutes(preset)) },
            )
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        DurationField(
            hours,
            { hours = it },
            stringResource(R.string.hours_label),
            ImeAction.Next,
            isError = draft.hoursError,
            modifier = Modifier.weight(1f),
        )
        DurationField(
            minutes,
            { minutes = it },
            stringResource(R.string.minutes_label),
            ImeAction.Done,
            isError = draft.minutesError,
            modifier = Modifier.weight(1f),
        )
    }
    if (total == null) {
        Text(stringResource(R.string.duration_range), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    Button(
        onClick = {
            focus.clearFocus()
            total?.let(onStart)
        },
        enabled = total != null,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            if (total == null) {
                stringResource(R.string.start_timer_title)
            } else {
                stringResource(if (running) R.string.action_set else R.string.action_start, formatMinutes(total))
            },
        )
    }
}

@Composable
private fun DurationField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    imeAction: ImeAction,
    isError: Boolean,
    modifier: Modifier,
) = OutlinedTextField(
    value = value,
    onValueChange = onValueChange,
    isError = isError,
    label = { Text(label) },
    singleLine = true,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = imeAction),
    modifier = modifier,
)
