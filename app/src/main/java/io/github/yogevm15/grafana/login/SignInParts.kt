package io.github.yogevm15.grafana.login

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Fingerprint
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Window
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.ui.LoginState
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.problemText

/** Whose page it is, and whether others on the way could read along. */
@Composable
internal fun ServerLine(name: String, isEncrypted: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (isEncrypted) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
            contentDescription = stringResource(if (isEncrypted) R.string.login_encrypted else R.string.login_unencrypted),
            modifier = Modifier.size(14.dp),
            tint = if (isEncrypted) LocalContentColor.current else MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.width(6.dp))
        val site = name.substringBefore('/')
        val style = LocalTextStyle.current.copy(textDirection = TextDirection.Ltr)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.clearAndSetSemantics { text = AnnotatedString(name) }) {
                // The end of a name says whose it is. A long path must not push it out.
                Text(site, maxLines = 1, overflow = TextOverflow.StartEllipsis, style = style)
                if (site != name) {
                    Text(name.removePrefix(site), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = style)
                }
            }
        }
    }
}

@Composable
internal fun OverflowMenu(items: List<StateAction>) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { isOpen = true }) {
            Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.action_more))
        }
        DropdownMenu(expanded = isOpen, onDismissRequest = { isOpen = false }) {
            items.forEach { item ->
                DropdownMenuItem(text = { Text(item.label) }, onClick = {
                    isOpen = false
                    item.run()
                })
            }
        }
    }
}

/** What happened, above the page or form it is about. */
@Composable
internal fun LoginNote(text: String, modifier: Modifier = Modifier, isError: Boolean = false, action: StateAction? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = if (isError) colors.errorContainer else colors.secondaryContainer,
        contentColor = if (isError) colors.onErrorContainer else colors.onSecondaryContainer,
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(if (isError) Icons.Rounded.ErrorOutline else Icons.Rounded.Info, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(12.dp))
            if (action != null) {
                TextButton(onClick = action.run) {
                    Text(action.label, color = if (isError) colors.onErrorContainer else colors.onSecondaryContainer)
                }
            }
        }
    }
}

@Composable
internal fun reasonText(reason: LoginState.Reason): String = stringResource(
    when (reason) {
        LoginState.Reason.SESSION_EXPIRED -> R.string.login_expired
        LoginState.Reason.NOT_SIGNED_IN_YET -> R.string.login_not_yet
        LoginState.Reason.UNREACHABLE -> R.string.login_unreachable
        LoginState.Reason.SIGN_OUT_INCOMPLETE -> R.string.login_sign_out_incomplete
        LoginState.Reason.SESSION_NOT_KEPT -> R.string.login_session_not_kept
    },
)

@Composable
internal fun signInProblemText(problem: SignInProblem): String = when (problem) {
    is SignInProblem.WrongPassword ->
        stringResource(if (problem.isMaybeBlocked) R.string.login_wrong_password_often else R.string.login_wrong_password)
    SignInProblem.Blocked -> stringResource(R.string.login_blocked)
    SignInProblem.Disabled -> stringResource(R.string.login_disabled)
    SignInProblem.NoPasswords -> stringResource(R.string.login_no_passwords)
    is SignInProblem.Unreachable -> problemText(problem.problem)
    is SignInProblem.Refused -> stringResource(R.string.problem_refused_by_grafana, problem.message.isolated())
    is SignInProblem.Provider -> when (problem.message) {
        null -> stringResource(R.string.login_provider_unfinished, problem.name)
        // What newer and older versions say when the service turned the user away.
        "oauth.login.error", "login provider denied login request" -> stringResource(R.string.login_provider_denied, problem.name)
        else -> stringResource(R.string.login_provider_refused, problem.name.isolated(), problem.message.isolated())
    }
    SignInProblem.NoMail -> stringResource(R.string.login_reset_no_mail)
    SignInProblem.ForeignPassword -> stringResource(R.string.login_reset_foreign)
    SignInProblem.PasswordTooShort -> stringResource(R.string.login_new_password_short)
    SignInProblem.PasswordTooWeak -> stringResource(R.string.login_new_password_weak)
}

/** Plain symbols: the services' own logos aren't the app's to show. */
internal fun iconOf(provider: SignInProvider): ImageVector = when (provider.id) {
    "google" -> Icons.Rounded.AccountCircle
    "azuread" -> Icons.Rounded.Window
    "github" -> Icons.Rounded.Code
    "gitlab" -> Icons.Rounded.AccountTree
    "grafana_com" -> Icons.Rounded.Cloud
    "okta" -> Icons.Rounded.Fingerprint
    "saml" -> Icons.Rounded.Shield
    else -> Icons.Rounded.Key
}
