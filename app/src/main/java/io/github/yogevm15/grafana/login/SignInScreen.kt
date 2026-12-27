package io.github.yogevm15.grafana.login

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LockReset
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.MarkEmailRead
import androidx.compose.material.icons.rounded.Password
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalAutofillManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import io.github.yogevm15.grafana.R
import io.github.yogevm15.grafana.dashboard.ui.isolated
import io.github.yogevm15.grafana.ui.LoginState
import io.github.yogevm15.grafana.ui.components.Loading
import io.github.yogevm15.grafana.ui.components.StateAction
import io.github.yogevm15.grafana.ui.components.StateMessage
import io.github.yogevm15.grafana.ui.components.isLowWindow
import io.github.yogevm15.grafana.ui.components.problemText
import io.github.yogevm15.grafana.ui.nav.Motion
import io.github.yogevm15.grafana.util.GrafanaUrls
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop

class SignInActions(
    val onSignIn: (user: String, password: String) -> Unit = { _, _ -> },
    val onCancel: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onCheckAgain: () -> Unit = {},
    val onProvider: (SignInProvider) -> Unit = {},
    val onSignUp: () -> Unit = {},
    val onWebPage: () -> Unit = {},
    val onForgotPassword: () -> Unit = {},
    val onSendResetMail: (user: String) -> Unit = {},
    val onNewPassword: (password: String) -> Unit = {},
    val onBack: () -> Unit = {},
    val onChangeServer: () -> Unit = {},
)

/** The app's own form for signing in to Grafana, and what goes with it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignInScreen(
    urls: GrafanaUrls,
    state: SignInState,
    login: LoginState,
    user: TextFieldState,
    actions: SignInActions,
    modifier: Modifier = Modifier,
) {
    val password = rememberSecret()
    val isBusy = state.isBusy || (login.isChecking && login.byUser)
    val isFirst = state.step == SignInState.Step.SIGN_IN
    val autofill = LocalAutofillManager.current
    LaunchedEffect(state.isAccepted, state.step) {
        // Password managers offer to save what was right, and only that.
        if (state.isAccepted) autofill?.commit()
        if (state.isAccepted || state.step == SignInState.Step.NEW_PASSWORD) password.forget()
    }
    BackHandler(enabled = isBusy || !isFirst) { if (isBusy) actions.onCancel() else actions.onBack() }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            TopAppBar(
                title = {},
                navigationIcon = {
                    if (state.step != SignInState.Step.NEW_PASSWORD) {
                        IconButton(onClick = if (isFirst) actions.onChangeServer else actions.onBack) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.action_back))
                        }
                    }
                },
                actions = {
                    if (isFirst) {
                        OverflowMenu(
                            listOf(
                                StateAction(stringResource(R.string.login_use_web_page), actions.onWebPage),
                                StateAction(stringResource(R.string.action_change_server), actions.onChangeServer),
                            ),
                        )
                    }
                },
            )
        },
    ) { inner ->
        val direction = LocalLayoutDirection.current
        AnimatedContent(
            state.step,
            Modifier.fillMaxSize().padding(inner),
            transitionSpec = { if (targetState > initialState) Motion.forward(direction) else Motion.backward(direction) },
            label = "sign-in step",
        ) { step ->
            val offer = state.offer
            when (step) {
                SignInState.Step.SIGN_IN -> if (offer is Offer.Unreachable) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        StateMessage(
                            Icons.Rounded.CloudOff, stringResource(R.string.offline_title),
                            text = problemText(offer.problem), isError = true,
                            action = StateAction(stringResource(R.string.action_retry), actions.onRetry),
                            secondAction = StateAction(stringResource(R.string.action_change_server), actions.onChangeServer),
                            modifier = Modifier.verticalScroll(rememberScrollState()),
                        )
                    }
                } else {
                    Page(null, stringResource(R.string.login_title), null, urls) {
                        AnimatedContent(offer is Offer.Loading, transitionSpec = { Motion.fadeThrough() }, label = "ways to sign in") { isLoading ->
                            if (isLoading) Waiting() else SignInForm(state, login, isBusy, user, password, actions)
                        }
                    }
                }
                SignInState.Step.RESET -> Page(
                    Icons.Rounded.LockReset, stringResource(R.string.login_reset_title), stringResource(R.string.login_reset_text), urls,
                ) { ResetForm(state, user, actions) }
                SignInState.Step.RESET_SENT -> Page(
                    Icons.Rounded.MarkEmailRead, stringResource(R.string.login_reset_sent_title),
                    stringResource(R.string.login_reset_sent_text, user.text.toString().trim()), urls = null,
                ) { BigButton(stringResource(R.string.login_back_to_form), actions.onBack) }
                SignInState.Step.NEW_PASSWORD -> Page(
                    Icons.Rounded.Password, stringResource(R.string.login_new_password_title),
                    stringResource(R.string.login_new_password_text), urls,
                ) { NewPasswordForm(state, isBusy, user, actions) }
            }
        }
    }
}

/** One step: what it is about, with the form below it or, where there is little height, next to it. */
@Composable
private fun Page(icon: ImageVector?, title: String, text: String?, urls: GrafanaUrls?, form: @Composable ColumnScope.() -> Unit) {
    val window = LocalWindowInfo.current.containerDpSize
    if (window.width >= 840.dp || (isLowWindow() && window.width >= 600.dp)) {
        Row(
            Modifier.fillMaxSize().padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(48.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BoxWithConstraints(Modifier.weight(1f, fill = false).widthIn(max = 400.dp)) {
                // The keyboard may leave room for little more than the name of the server.
                val hasSign = maxHeight > 240.dp
                Column(
                    Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp), horizontalAlignment = Alignment.CenterHorizontally,
                ) { Heading(icon, title, text, urls, hasSign) }
            }
            Column(
                Modifier.weight(1f, fill = false).widthIn(max = 440.dp).verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, content = form,
            )
        }
    } else {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).widthIn(max = 480.dp).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Heading(icon, title, text, urls)
                Spacer(Modifier.height(32.dp))
                form()
            }
        }
    }
}

/** @param icon in place of the app's own sign */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Heading(icon: ImageVector?, title: String, text: String?, urls: GrafanaUrls?, hasSign: Boolean = true) {
    val colors = MaterialTheme.colorScheme
    if (hasSign) Box(
        Modifier.padding(bottom = 24.dp).size(if (isLowWindow()) 80.dp else 112.dp)
            .clip(MaterialShapes.Cookie12Sided.toShape()).background(colors.primaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (icon == null) {
            Image(
                painterResource(R.drawable.ic_logo), contentDescription = null, modifier = Modifier.fillMaxSize(0.57f),
                colorFilter = ColorFilter.tint(colors.onPrimaryContainer),
            )
        } else {
            Icon(icon, contentDescription = null, modifier = Modifier.fillMaxSize(0.43f), tint = colors.onPrimaryContainer)
        }
    }
    Text(
        title, style = MaterialTheme.typography.headlineMediumEmphasized, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() },
    )
    if (text != null) {
        Spacer(Modifier.height(8.dp))
        Text(
            text, style = MaterialTheme.typography.bodyLarge.copy(lineBreak = LineBreak.Heading), color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
    if (urls != null) {
        Spacer(Modifier.height(16.dp))
        Surface(shape = CircleShape, color = colors.surfaceContainerHigh, contentColor = colors.onSurfaceVariant) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) {
                ServerLine(urls.label, urls.base.isHttps, Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
        if (!urls.base.isHttps) {
            Text(
                stringResource(R.string.login_unencrypted_hint),
                style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Heading), color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp).widthIn(max = 320.dp),
            )
        }
    }
}

/** A fast server answers before anyone notices that there was a wait. */
@Composable
private fun Waiting() {
    val isLong by produceState(false) {
        delay(400)
        value = true
    }
    Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) { if (isLong) Loading() }
}

private enum class Missing { USER, PASSWORD }

@Composable
private fun SignInForm(
    state: SignInState, login: LoginState, isBusy: Boolean, user: TextFieldState, password: TextFieldState, actions: SignInActions,
) {
    val options = state.options
    val focus = LocalFocusManager.current
    val userFocus = remember { FocusRequester() }
    val passwordFocus = remember { FocusRequester() }
    var missing by remember { mutableStateOf<Missing?>(null) }
    // What went wrong is about what was sent, not about what is being typed.
    val problem = rememberUntilEdited(state.problem, user, password) { missing = null }
    val problemShake = shakeOn(problem) { it is SignInProblem.WrongPassword || it is SignInProblem.Blocked }
    LaunchedEffect(problem) {
        if (problem is SignInProblem.WrongPassword) {
            password.edit { selectAll() }
            passwordFocus.requestFocus()
        }
    }
    fun submit() {
        missing = if (user.text.isBlank()) Missing.USER else if (password.text.isEmpty()) Missing.PASSWORD else null
        when (missing) {
            Missing.USER -> userFocus.requestFocus()
            Missing.PASSWORD -> passwordFocus.requestFocus()
            null -> if (!isBusy) {
                focus.clearFocus()
                actions.onSignIn(user.text.toString().trim(), password.text.toString())
            }
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Notes(state, login, problem, isBusy, onRetry = ::submit, actions)
        if (options.hasForm) {
            UserField(
                user, stringResource(R.string.login_user), !isBusy, userFocus, hint = options.userHint,
                error = when {
                    missing == Missing.USER -> stringResource(R.string.login_user_missing)
                    problem == SignInProblem.Disabled -> signInProblemText(problem)
                    else -> null
                },
                // Grafana doesn't tell which of the two is wrong.
                isError = problem is SignInProblem.WrongPassword,
                imeAction = ImeAction.Next, onKeyboardAction = { passwordFocus.requestFocus() },
                Modifier.graphicsLayer { translationX = problemShake.value * density },
            )
            Spacer(Modifier.height(8.dp))
            PasswordField(
                password, stringResource(R.string.login_password), ContentType.Password, !isBusy, passwordFocus, hint = options.passwordHint,
                error = when {
                    missing == Missing.PASSWORD -> stringResource(R.string.login_password_missing)
                    problem is SignInProblem.WrongPassword || problem == SignInProblem.Blocked -> signInProblemText(problem)
                    else -> null
                },
                ImeAction.Go, ::submit,
                Modifier.graphicsLayer { translationX = problemShake.value * density },
            )
            Spacer(Modifier.height(16.dp))
            BigButton(stringResource(R.string.login_title), ::submit, isBusy, stringResource(R.string.login_busy))
            when {
                isBusy -> TextButton(onClick = actions.onCancel) { Text(stringResource(R.string.action_cancel)) }
                options.canResetPassword -> TextButton(onClick = actions.onForgotPassword) { Text(stringResource(R.string.login_forgot)) }
            }
        }
        if (options.hasForm && options.providers.isNotEmpty()) Or()
        if (!options.hasForm && isBusy) Loading(Modifier.padding(bottom = 24.dp), stringResource(R.string.login_busy))
        Services(options, isBusy, actions)
        if (state.offer == Offer.Unknown || options.isEmpty) {
            if (options.hasForm) Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.login_unknown), style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Heading),
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
            )
            TextButton(onClick = actions.onWebPage, enabled = !isBusy) { Text(stringResource(R.string.login_use_web_page)) }
        }
        if (options.canSignUp) {
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = actions.onSignUp, enabled = !isBusy) { Text(stringResource(R.string.login_sign_up)) }
        }
    }
}

/** What isn't about one of the fields. */
@Composable
private fun Notes(
    state: SignInState, login: LoginState, problem: SignInProblem?, isBusy: Boolean, onRetry: () -> Unit, actions: SignInActions,
) {
    val reason = login.reason
    val retry = stringResource(R.string.action_retry)
    val space = Modifier.padding(bottom = 24.dp)
    when {
        problem is SignInProblem.Unreachable -> LoginNote(signInProblemText(problem), space, isError = true, StateAction(retry, onRetry))
        problem is SignInProblem.Refused || problem is SignInProblem.Provider || problem == SignInProblem.NoPasswords ->
            LoginNote(signInProblemText(problem), space, isError = true)
        isBusy || problem != null || reason == null -> Unit
        reason == LoginState.Reason.UNREACHABLE -> LoginNote(reasonText(reason), space, isError = true, StateAction(retry, actions.onCheckAgain))
        else -> LoginNote(reasonText(reason), space, isError = reason == LoginState.Reason.SESSION_NOT_KEPT)
    }
}

@Composable
private fun Or() = Row(
    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    HorizontalDivider(Modifier.weight(1f))
    Text(stringResource(R.string.login_or), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    HorizontalDivider(Modifier.weight(1f))
}

/** The ways that lead through a page of someone else. */
@Composable
private fun Services(options: SignInOptions, isBusy: Boolean, actions: SignInActions) = Column(
    Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp),
) {
    val isOnly = !options.hasForm && options.providers.size + (if (options.hasEmailCode) 1 else 0) == 1
    if (options.hasEmailCode) {
        ServiceButton(Icons.Rounded.Mail, stringResource(R.string.login_email_code), isOnly, options.hasForm, !isBusy, actions.onWebPage)
    }
    options.providers.forEach { provider ->
        ServiceButton(iconOf(provider), stringResource(R.string.login_with, provider.name.isolated()), isOnly, options.hasForm, !isBusy) {
            actions.onProvider(provider)
        }
    }
}

@Composable
private fun ServiceButton(icon: ImageVector, label: String, isOnly: Boolean, isSecond: Boolean, isEnabled: Boolean, onClick: () -> Unit) {
    val modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
    val content: @Composable (RowScope.() -> Unit) = {
        Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
        Text(
            label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        // Keeps the text in the middle of the button.
        Spacer(Modifier.width(24.dp))
    }
    when {
        isOnly -> Button(onClick, modifier, isEnabled, content = content)
        isSecond -> OutlinedButton(onClick, modifier, isEnabled, content = content)
        else -> FilledTonalButton(onClick, modifier, isEnabled, content = content)
    }
}

@Composable
private fun ResetForm(state: SignInState, user: TextFieldState, actions: SignInActions) {
    val focus = LocalFocusManager.current
    val userFocus = remember { FocusRequester() }
    var isMissing by remember { mutableStateOf(false) }
    val problem = rememberUntilEdited(state.problem, user) { isMissing = false }
    fun submit() {
        isMissing = user.text.isBlank()
        if (isMissing) {
            userFocus.requestFocus()
        } else {
            focus.clearFocus()
            actions.onSendResetMail(user.text.toString().trim())
        }
    }
    if (problem != null) LoginNote(signInProblemText(problem), Modifier.padding(bottom = 24.dp), isError = true)
    UserField(
        user, stringResource(R.string.login_user), !state.isBusy, userFocus, hint = null,
        error = if (isMissing) stringResource(R.string.login_user_missing) else null, isError = false,
        imeAction = ImeAction.Send, onKeyboardAction = ::submit,
    )
    Spacer(Modifier.height(16.dp))
    BigButton(stringResource(R.string.login_reset_send), ::submit, state.isBusy, stringResource(R.string.login_reset_sending))
    if (state.isBusy) TextButton(onClick = actions.onCancel) { Text(stringResource(R.string.action_cancel)) }
    if (state.options.hasForeignPasswords) {
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.login_reset_foreign), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun NewPasswordForm(state: SignInState, isBusy: Boolean, user: TextFieldState, actions: SignInActions) {
    val password = rememberSecret()
    val repeated = rememberSecret()
    val focus = LocalFocusManager.current
    val passwordFocus = remember { FocusRequester() }
    val repeatedFocus = remember { FocusRequester() }
    var isDifferent by remember { mutableStateOf(false) }
    val problem = rememberUntilEdited(state.problem, password, repeated) { isDifferent = false }
    fun submit() {
        isDifferent = password.text.isNotEmpty() && !password.text.contentEquals(repeated.text)
        when {
            password.text.isEmpty() -> passwordFocus.requestFocus()
            isDifferent -> repeatedFocus.requestFocus()
            else -> {
                focus.clearFocus()
                actions.onNewPassword(password.text.toString())
            }
        }
    }
    val isAboutField = problem == SignInProblem.PasswordTooShort || problem == SignInProblem.PasswordTooWeak
    if (problem != null && !isAboutField) LoginNote(signInProblemText(problem), Modifier.padding(bottom = 24.dp), isError = true)
    PasswordField(
        password, stringResource(R.string.login_new_password), ContentType.NewPassword, !isBusy, passwordFocus, hint = null,
        error = if (problem != null && isAboutField) signInProblemText(problem) else null, ImeAction.Next, { repeatedFocus.requestFocus() },
    )
    Spacer(Modifier.height(8.dp))
    PasswordField(
        repeated, stringResource(R.string.login_new_password_again), ContentType.NewPassword, !isBusy, repeatedFocus, hint = null,
        error = if (isDifferent) stringResource(R.string.login_new_password_different) else null, ImeAction.Go, ::submit,
    )
    Spacer(Modifier.height(16.dp))
    BigButton(stringResource(R.string.login_new_password_save), ::submit, isBusy, stringResource(R.string.login_busy))
    TextButton(onClick = actions.onBack, enabled = !isBusy) { Text(stringResource(R.string.login_new_password_skip)) }
}

@Composable
private fun UserField(
    state: TextFieldState, label: String, isEnabled: Boolean, focus: FocusRequester, hint: String?, error: String?, isError: Boolean,
    imeAction: ImeAction, onKeyboardAction: () -> Unit, modifier: Modifier = Modifier,
) = OutlinedTextField(
    state = state,
    label = { Text(label) },
    placeholder = hint?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
    leadingIcon = { Icon(Icons.Rounded.Person, contentDescription = null) },
    enabled = isEnabled,
    isError = isError || error != null,
    supportingText = error?.let { { FieldError(it) } },
    // Names and addresses read left to right in every language.
    textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
    lineLimits = TextFieldLineLimits.SingleLine,
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Email, imeAction = imeAction),
    onKeyboardAction = { onKeyboardAction() },
    modifier = modifier.fillMaxWidth().focusRequester(focus).semantics {
        contentType = ContentType.Username + ContentType.EmailAddress
        if (error != null) error(error)
    },
)

@Composable
private fun PasswordField(
    state: TextFieldState, label: String, type: ContentType, isEnabled: Boolean, focus: FocusRequester, hint: String?, error: String?,
    imeAction: ImeAction, onKeyboardAction: () -> Unit, modifier: Modifier = Modifier,
) {
    var isVisible by remember { mutableStateOf(false) }
    // Not for longer than it takes to check the typing.
    LaunchedEffect(isEnabled) { if (!isEnabled) isVisible = false }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { isVisible = false }
    if (isVisible) KeepOffPictures()
    OutlinedSecureTextField(
        state = state,
        label = { Text(label) },
        placeholder = hint?.let { { Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        leadingIcon = { Icon(Icons.Rounded.Key, contentDescription = null) },
        trailingIcon = {
            IconButton(onClick = { isVisible = !isVisible }, enabled = isEnabled) {
                Icon(
                    if (isVisible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = stringResource(if (isVisible) R.string.login_password_hide else R.string.login_password_show),
                )
            }
        },
        enabled = isEnabled,
        isError = error != null,
        supportingText = error?.let { { FieldError(it) } },
        textStyle = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
        textObfuscationMode = if (isVisible) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = imeAction),
        onKeyboardAction = { onKeyboardAction() },
        modifier = modifier.fillMaxWidth().focusRequester(focus).semantics {
            contentType = type
            // Compose hides it from the eyes only. Password managers read another property.
            if (!isVisible) editableText = AnnotatedString("\u2022".repeat(state.text.length))
            if (error != null) error(error)
        },
    )
}

/** While a password can be read, the window stays out of screenshots, recordings and the pictures of the recent apps. */
@Composable
private fun KeepOffPictures() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        if (readable++ == 0) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (--readable == 0) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
}

/** How many passwords can be read just now: a new one is typed twice. Only for the main thread. */
private var readable = 0

@Composable
private fun FieldError(text: String) = Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite })

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BigButton(label: String, onClick: () -> Unit, isBusy: Boolean = false, busyLabel: String = "") = Button(
    onClick = onClick,
    enabled = !isBusy,
    contentPadding = ButtonDefaults.contentPaddingFor(56.dp),
    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
) {
    if (isBusy) {
        CircularProgressIndicator(
            Modifier.size(24.dp).semantics { contentDescription = busyLabel }, strokeWidth = 3.dp, color = MaterialTheme.colorScheme.primary,
        )
    } else {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}

/** [problem] until one of the [fields] changes, which also calls [onEdited]. */
@Composable
private fun rememberUntilEdited(problem: SignInProblem?, vararg fields: TextFieldState, onEdited: () -> Unit): SignInProblem? {
    var isCurrent by remember(problem) { mutableStateOf(true) }
    LaunchedEffect(problem) {
        snapshotFlow { fields.map { it.text.toString() } }.drop(1).collect {
            isCurrent = false
            onEdited()
        }
    }
    return problem.takeIf { isCurrent }
}

/** Shakes the head, once for every [problem] that [isRefusal] is true for. The value is in dp. */
@Composable
private fun shakeOn(problem: SignInProblem?, isRefusal: (SignInProblem) -> Boolean): Animatable<Float, *> {
    val offset = remember { Animatable(0f) }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(problem) {
        if (problem == null || !isRefusal(problem)) return@LaunchedEffect
        haptics.performHapticFeedback(HapticFeedbackType.Reject)
        offset.animateTo(0f, keyframes {
            durationMillis = 360
            -6f at 60
            6f at 140
            -3f at 220
            2f at 290
        })
    }
    return offset
}

/** Text that is in no saved state and gone when its field is. */
@Composable
private fun rememberSecret(): TextFieldState {
    val state = remember { TextFieldState() }
    DisposableEffect(state) { onDispose { state.forget() } }
    return state
}

private fun TextFieldState.forget() {
    clearText()
    undoState.clearHistory()
}
