package com.mediaviewer.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import com.mediaviewer.data.UiMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Shows [AppViewModel.errors]' messages in [snackbar]. */
@Composable
fun ShowMessages(vm: AppViewModel, snackbar: SnackbarHostState) {
    // README §2.1: auto-dismissing, grouped, never steals focus. One at a time: the newest replaces the one showing
    // instead of waiting behind it, except that only another important one replaces an important one (the rest are dropped).
    LaunchedEffect(vm) {
        var showing: UiMessage? = null
        var job: Job? = null
        launch {
            vm.undoRequests.collect {
                val shown = snackbar.currentSnackbarData ?: return@collect
                if (shown.visuals.actionLabel == "Undo") shown.performAction()
            }
        }
        vm.errors.messages.collect { m ->
            if (job?.isActive == true) {
                if (showing?.important == true && !m.important) return@collect m.onDismiss?.invoke() ?: Unit
                job?.cancelAndJoin()
            }
            showing = m
            job = launch {
                var result: SnackbarResult? = null
                try {
                    result = withTimeoutOrNull(m.durationMs) {
                        snackbar.showSnackbar(m.text, actionLabel = m.actionLabel, duration = SnackbarDuration.Indefinite)
                    }
                    if (result == null) snackbar.currentSnackbarData?.dismiss()
                } finally {
                    // Also when replaced: a delete is only made final here, so its trash entry must not be left behind.
                    when {
                        result == SnackbarResult.ActionPerformed && m.opensErrorLog -> vm.showOverlay(Overlay.ERROR_LOG)
                        result == SnackbarResult.ActionPerformed -> m.onAction?.invoke()
                        else -> m.onDismiss?.invoke()
                    }
                }
            }
        }
    }
}
