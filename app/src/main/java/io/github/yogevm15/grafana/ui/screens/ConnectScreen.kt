package io.github.yogevm15.grafana.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.data.ConnectProblem
import io.github.yogevm15.grafana.ui.ConnectState
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.isLowWindow
import io.github.yogevm15.grafana.ui.components.problemText
import okhttp3.HttpUrl

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ConnectScreen(
    initialAddress: String,
    state: ConnectState,
    onConnect: (String) -> Unit,
    onConnectThrough: (HttpUrl) -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val address = rememberTextFieldState(initialAddress, TextRange(0, initialAddress.length))
    // What went wrong is about this address, not about the one being typed.
    var askedFor by rememberSaveable { mutableStateOf(initialAddress) }
    val focus = LocalFocusManager.current
    fun connect() {
        if (address.text.isBlank() || state.isConnecting) return
        focus.clearFocus()
        askedFor = address.text.toString()
        onConnect(address.text.toString())
    }
    BackHandler(enabled = state.returnTo != null || state.isConnecting, onBack = onCancel)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    if (state.returnTo != null) {
                        IconButton(onClick = onCancel) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
            )
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (!isLowWindow()) Box(
                    Modifier.padding(bottom = 24.dp).size(112.dp).clip(MaterialShapes.Cookie12Sided.toShape()).background(MaterialTheme.colorScheme.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painterResource(R.drawable.ic_logo), contentDescription = null, modifier = Modifier.size(64.dp),
                        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimaryContainer),
                    )
                }
                Text(
                    stringResource(R.string.connect_title), style = MaterialTheme.typography.headlineMediumEmphasized,
                    textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() },
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.connect_text), style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(32.dp))
                val problem = state.problem.takeIf { address.text.toString() == askedFor }
                val isUnencrypted = address.text.trim().startsWith("http://", ignoreCase = true)
                OutlinedTextField(
                    state = address,
                    label = { Text(stringResource(R.string.connect_field)) },
                    placeholder = { Text(stringResource(R.string.connect_placeholder)) },
                    leadingIcon = { Icon(Icons.Rounded.Dns, contentDescription = null) },
                    enabled = !state.isConnecting,
                    isError = problem != null,
                    supportingText = when {
                        problem != null -> {
                            { Text(problemText(problem), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                        }
                        isUnencrypted -> {
                            { Text(stringResource(R.string.connect_unencrypted)) }
                        }
                        else -> null
                    },
                    // Addresses read left to right in every language.
                    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                    lineLimits = TextFieldLineLimits.SingleLine,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go,
                    ),
                    onKeyboardAction = { connect() },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(16.dp))
                val connecting = stringResource(R.string.connect_connecting)
                Button(
                    onClick = ::connect,
                    enabled = !state.isConnecting && address.text.isNotBlank(),
                    contentPadding = ButtonDefaults.contentPaddingFor(56.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) {
                    if (state.isConnecting) {
                        CircularProgressIndicator(
                            Modifier.size(24.dp).semantics { contentDescription = connecting }, strokeWidth = 3.dp,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Text(stringResource(R.string.action_connect), style = MaterialTheme.typography.titleMedium)
                    }
                }
                if (state.isConnecting) TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                if (problem is ConnectProblem.Unencrypted) {
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(
                        onClick = {
                            address.setTextAndPlaceCursorAtEnd(problem.baseUrl.toString().trimEnd('/'))
                            connect()
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.connect_unencrypted_action), style = MaterialTheme.typography.titleMedium) }
                }
                if (problem is ConnectProblem.GuardedBy) {
                    Spacer(Modifier.height(8.dp))
                    FilledTonalButton(
                        onClick = { onConnectThrough(problem.baseUrl) },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) { Text(stringResource(R.string.connect_guarded_action), style = MaterialTheme.typography.titleMedium) }
                }
            }
        }
    }
}

/** The server is known, but nothing was saved to show while it can't be reached. */
@Composable
fun UnreachableScreen(message: String, onRetry: () -> Unit, onChangeServer: () -> Unit, modifier: Modifier = Modifier) {
    Scaffold(modifier.fillMaxSize(), contentWindowInsets = WindowInsets.safeDrawing) { inner ->
        Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
            StateMessage(
                Icons.Rounded.CloudOff, stringResource(R.string.offline_title), text = message, isError = true,
                action = StateAction(stringResource(R.string.action_retry), onRetry),
                secondAction = StateAction(stringResource(R.string.action_change_server), onChangeServer),
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        }
    }
}
