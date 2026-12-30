package com.anmusic.player.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anmusic.player.ui.theme.AnMusicColors
import com.anmusic.player.security.AuthResult
import com.anmusic.player.security.LockStatus
import com.anmusic.player.viewmodel.SystemAuthOutcome
import com.anmusic.player.viewmodel.SystemAuthPurpose
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class LockStage(val title: String) {
    SETUP_PIN("设置 4 位应用密码"),
    CONFIRM_PIN("再次确认 4 位密码"),
    SETUP_RECOVERY("设置密保问题"),
    UNLOCK("解锁 AnMusic"),
    RECOVERY_CHOICE("选择验证方式"),
    RECOVERY_ANSWER("回答密保问题"),
    NEW_PIN("设置新的 4 位密码"),
    CONFIRM_NEW_PIN("确认新的 4 位密码")
}

@Composable
internal fun SecureInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean = true,
    numeric: Boolean = false,
    imeAction: ImeAction = ImeAction.Done
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (numeric) KeyboardType.NumberPassword else KeyboardType.Password,
            imeAction = imeAction
        )
    )
}

@Composable
internal fun remainingLockSeconds(untilMs: Long): Long {
    val seconds by produceState(remainingSeconds(untilMs, System.currentTimeMillis()), untilMs) {
        while (true) {
            value = remainingSeconds(untilMs, System.currentTimeMillis())
            if (value == 0L) break
            delay(250)
        }
    }
    return seconds
}

internal fun remainingSeconds(untilMs: Long, nowMs: Long) =
    ((untilMs - nowMs).coerceAtLeast(0) + 999L) / 1000L

internal fun authError(result: AuthResult?, invalid: String): String? = when (result) {
    AuthResult.Invalid -> invalid
    AuthResult.Unavailable -> "暂时无法读取或保存密码，请稍后重试"
    else -> null
}

@Composable
internal fun AuthFeedback(error: String?, busy: Boolean, cooldown: Long) {
    val announcement = when {
        busy -> "正在验证或保存…"
        cooldown > 0 -> "尝试次数过多，请稍后再试"
        else -> error
    }
    announcement?.let {
        Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.semantics {
            liveRegion = LiveRegionMode.Polite
        })
    }
    if (cooldown > 0) Text("⏳ ${cooldown} 秒后可重试")
}

@Composable
fun AppLockScreen(
    status: LockStatus,
    canUseSystemAuth: Boolean,
    systemAuthPending: Boolean,
    systemAuthOutcome: SystemAuthOutcome?,
    onAuthenticateSystem: (SystemAuthPurpose, Boolean) -> Unit,
    onConsumeSystemAuthOutcome: (Long) -> Unit,
    onSetupComplete: suspend (String, String, String) -> AuthResult,
    onVerifyPin: suspend (String) -> AuthResult,
    onVerifySecurityAnswer: suspend (String) -> AuthResult,
    onResetPin: suspend (String, String) -> AuthResult
) {
    val colors = AnMusicColors.current
    val scope = rememberCoroutineScope()
    var stage by remember { mutableStateOf(if (status.configured) LockStage.UNLOCK else LockStage.SETUP_PIN) }
    var enteredPin by remember { mutableStateOf("") }
    var firstPin by remember { mutableStateOf("") }
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var token by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var resultUntil by remember { mutableStateOf(0L) }
    val cooldown = remainingLockSeconds(maxOf(status.lockedUntilMs, resultUntil))
    val inAuthorizedReset = token != null && (stage == LockStage.NEW_PIN || stage == LockStage.CONFIRM_NEW_PIN)
    val effectiveCooldown = if (inAuthorizedReset) 0L else cooldown
    val idle = !busy && !systemAuthPending && !status.unavailable

    LaunchedEffect(canUseSystemAuth) {
        if (stage == LockStage.UNLOCK && canUseSystemAuth && !status.unavailable) {
            onAuthenticateSystem(SystemAuthPurpose.UNLOCK, true)
        }
    }

    fun clearDrafts() {
        enteredPin = ""
        firstPin = ""
        question = ""
        answer = ""
        token = null
        error = null
    }

    LaunchedEffect(status.configured, busy) {
        if (status.configured && !busy && stage in setOf(LockStage.SETUP_PIN, LockStage.CONFIRM_PIN, LockStage.SETUP_RECOVERY)) {
            clearDrafts()
            stage = LockStage.UNLOCK
        }
    }

    fun goBack() {
        val previous = stage
        clearDrafts()
        stage = when (previous) {
            LockStage.CONFIRM_PIN, LockStage.SETUP_RECOVERY -> LockStage.SETUP_PIN
            LockStage.RECOVERY_ANSWER, LockStage.NEW_PIN, LockStage.CONFIRM_NEW_PIN -> LockStage.RECOVERY_CHOICE
            else -> LockStage.UNLOCK
        }
    }

    fun authResult(result: AuthResult, invalid: String) {
        error = authError(result, invalid)
        if (result is AuthResult.LockedUntil) resultUntil = result.epochMs
        if (result is AuthResult.Recovery) {
            clearDrafts()
            token = result.token
            stage = LockStage.NEW_PIN
        }
    }

    LaunchedEffect(systemAuthOutcome?.operation?.id) {
        val outcome = systemAuthOutcome ?: return@LaunchedEffect
        when (outcome.operation.purpose) {
            SystemAuthPurpose.SETTINGS_RECOVERY -> return@LaunchedEffect
            SystemAuthPurpose.UNLOCK -> if (stage == LockStage.UNLOCK) error = outcome.error
            SystemAuthPurpose.LOCK_RECOVERY -> if (stage == LockStage.RECOVERY_CHOICE || stage == LockStage.UNLOCK) {
                error = outcome.error
                outcome.result?.let { authResult(it, "系统验证已失效，请重新验证") }
                if (stage == LockStage.UNLOCK && outcome.result !is AuthResult.Recovery) stage = LockStage.RECOVERY_CHOICE
            }
        }
        onConsumeSystemAuthOutcome(outcome.operation.id)
    }

    fun submit(invalid: String, action: suspend () -> AuthResult) {
        if (!idle || effectiveCooldown > 0) return
        busy = true
        error = null
        scope.launch {
            try { authResult(action(), invalid) } finally { busy = false }
        }
    }

    fun enterDigit(digit: String) {
        if (!idle || effectiveCooldown > 0) return
        error = null
        val pin = enteredPin + digit
        if (pin.length < 4) {
            enteredPin = pin
            return
        }
        enteredPin = ""
        when (stage) {
            LockStage.SETUP_PIN, LockStage.NEW_PIN -> {
                firstPin = pin
                stage = if (stage == LockStage.SETUP_PIN) LockStage.CONFIRM_PIN else LockStage.CONFIRM_NEW_PIN
            }
            LockStage.CONFIRM_PIN, LockStage.CONFIRM_NEW_PIN -> {
                val enrolling = stage == LockStage.CONFIRM_PIN
                if (firstPin != pin) {
                    firstPin = ""
                    stage = if (enrolling) LockStage.SETUP_PIN else LockStage.NEW_PIN
                    error = "两次输入不一致，请重新输入"
                } else if (enrolling) {
                    stage = LockStage.SETUP_RECOVERY
                } else {
                    val grant = token ?: return
                    firstPin = ""
                    submit("重置授权已失效，请重新验证") {
                        val result = onResetPin(grant, pin)
                        if (result == AuthResult.Invalid || result == AuthResult.Unavailable) {
                            clearDrafts()
                            stage = LockStage.RECOVERY_CHOICE
                        }
                        result
                    }
                }
            }
            LockStage.UNLOCK -> submit("密码错误，请重试") { onVerifyPin(pin) }
            else -> Unit
        }
    }

    val canGoBack = stage != LockStage.UNLOCK && stage != LockStage.SETUP_PIN
    BackHandler(enabled = canGoBack) { if (idle) goBack() }

    Column(
        modifier = Modifier.fillMaxSize().background(colors.background).statusBarsPadding()
            .navigationBarsPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
    ) {
        Icon(Icons.Rounded.Lock, contentDescription = null, modifier = Modifier.size(32.dp), tint = colors.textPrimary)
        Text(stage.title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
        if (status.unavailable) {
            AuthFeedback("应用锁暂时无法读取。请重新打开应用后重试。", false, 0)
            return@Column
        }
        AuthFeedback(error, busy || systemAuthPending, effectiveCooldown)
        when (stage) {
            LockStage.SETUP_RECOVERY -> {
                Text("密保问题用于验证身份和重置密码。")
                OutlinedTextField(question, { question = it }, enabled = idle, singleLine = true,
                    label = { Text("密保问题") }, modifier = Modifier.fillMaxWidth())
                SecureInput(answer, { answer = it }, "密保答案", enabled = idle)
                TextButton(enabled = idle && question.isNotBlank() && answer.isNotBlank(), onClick = {
                    submit("请填写密保问题与答案") { onSetupComplete(firstPin, question, answer) }
                }) { Text("完成设置") }
            }
            LockStage.RECOVERY_CHOICE -> {
                if (canUseSystemAuth) TextButton(enabled = idle, onClick = {
                    onAuthenticateSystem(SystemAuthPurpose.LOCK_RECOVERY, false)
                }) { Text("使用生物识别或设备锁屏凭据") }
                TextButton(enabled = idle, onClick = {
                    error = null
                    stage = LockStage.RECOVERY_ANSWER
                }) { Text("回答密保问题") }
            }
            LockStage.RECOVERY_ANSWER -> {
                Text(status.question)
                SecureInput(answer, { answer = it }, "密保答案", enabled = idle)
                TextButton(enabled = idle && cooldown == 0L && answer.isNotBlank(), onClick = {
                    val supplied = answer
                    answer = ""
                    submit("密保答案不正确") { onVerifySecurityAnswer(supplied) }
                }) { Text("验证身份") }
            }
            else -> {
                if (stage == LockStage.SETUP_PIN) Text("若设置中断，请从这里重新输入。")
                if (stage == LockStage.UNLOCK) Text(
                    if (canUseSystemAuth) "输入 PIN，或使用生物识别或设备锁屏凭据。"
                    else "此设备仅支持 PIN 解锁。"
                )
                if (stage == LockStage.NEW_PIN) Text("请在 60 秒内完成密码重置。")
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(8.dp).semantics { contentDescription = "已输入 ${enteredPin.length} / 4 位密码" }
                ) {
                    repeat(4) { index ->
                        Box(Modifier.size(12.dp).clip(CircleShape)
                            .background(if (index < enteredPin.length) colors.accent else colors.background)
                            .border(BorderStroke(1.dp, colors.accent), CircleShape))
                    }
                }
                val keyEnabled = idle && effectiveCooldown == 0L
                for (row in listOf("123", "456", "789")) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { digit -> KeypadButton(digit.toString(), keyEnabled) { enterDigit(digit.toString()) } }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Spacer(Modifier.size(68.dp))
                    KeypadButton("0", keyEnabled) { enterDigit("0") }
                    Box(
                        Modifier.size(68.dp).clickable(enabled = keyEnabled && enteredPin.isNotEmpty(), role = Role.Button) {
                            enteredPin = enteredPin.dropLast(1)
                        }, contentAlignment = Alignment.Center
                    ) { Icon(Icons.AutoMirrored.Rounded.Backspace, contentDescription = "删除一位密码") }
                }
                if (stage == LockStage.UNLOCK) {
                    if (canUseSystemAuth) TextButton(enabled = idle, onClick = {
                        onAuthenticateSystem(SystemAuthPurpose.UNLOCK, false)
                    }) { Text("使用系统验证解锁") }
                    TextButton(enabled = idle, onClick = {
                        clearDrafts()
                        stage = LockStage.RECOVERY_CHOICE
                    }) { Text("忘记密码") }
                }
            }
        }
        if (canGoBack) TextButton(enabled = idle, onClick = ::goBack) {
            Text(when (stage) {
                LockStage.CONFIRM_PIN, LockStage.SETUP_RECOVERY -> "返回并重新输入密码"
                LockStage.RECOVERY_CHOICE -> "取消重置"
                else -> "返回验证方式"
            })
        }
    }
}

@Composable
private fun KeypadButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = AnMusicColors.current
    Box(
        modifier = Modifier
            .size(68.dp)
            .clip(CircleShape)
            .background(colors.surface)
            .border(BorderStroke(1.dp, colors.divider), CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "数字 $label", onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 24.sp,
            fontWeight = FontWeight.Medium,
            color = colors.textPrimary
        )
    }
}
