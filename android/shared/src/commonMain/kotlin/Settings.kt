package com.seanti.gphotosfreer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** What applies to everything the app does, for every account. */
@Composable
internal fun SettingsScreen(state: HomeState, actions: Actions, onScreen: (Screen) -> Unit) = Column(
    Modifier.widthIn(max = 560.dp).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp, 8.dp, 20.dp, 20.dp), Arrangement.spacedBy(20.dp),
) {
    BackButton { onScreen(Screen.Home) }
    Heading("Settings", "For uploads, automatic backup and freeing up space, in all your accounts.")
    Panel { AtOnce(state, actions.setOptions) }
}

@Composable
internal fun AtOnce(state: HomeState, onChange: (Options) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Choices("Files at once", Options.AT_ONCE, state.options.atOnce, { it?.toString() ?: "Recommended (${state.advice.atOnce})" }) { onChange(state.options.copy(atOnce = it)) }
    Text("${state.advice.atOnce} is recommended because ${state.advice.why}. More at once can be faster for photos. Big videos still go one at a time.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
