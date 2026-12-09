package it.lorenzo.unraidmanager

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/**
 * Trascina per aggiornare. La rotella compare solo quando è l'utente a trascinare:
 * per gli altri caricamenti basta la riga arancione dell'intestazione.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PullBox(vm: MainVM, onRefresh: () -> Unit, modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    var pulled by remember { mutableStateOf(false) }
    val state = rememberPullToRefreshState()
    LaunchedEffect(pulled) {
        if (pulled) {
            delay(600) // anche un aggiornamento istantaneo deve farsi vedere
            snapshotFlow { vm.loading }.first { !it }
            pulled = false
        }
    }
    PullToRefreshBox(
        pulled, { pulled = true; onRefresh() }, modifier, state,
        indicator = {
            PullToRefreshDefaults.Indicator(
                state, pulled, Modifier.align(Alignment.TopCenter),
                containerColor = MaterialTheme.colorScheme.surface, color = UnraidOrange,
            )
        },
        content = content,
    )
}
