package top.hyperpad.touch.ui.onboarding

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import top.hyperpad.touch.R
import top.hyperpad.touch.ui.theme.isDarkTheme
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.CheckboxDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Text

private data class AgreementPalette(
    val base: Color,
    val glowBlue: Color,
    val glowBlueAlpha: Float,
    val glowPurple: Color,
    val glowPurpleAlpha: Float,
    val glowCyan: Color,
    val glowCyanAlpha: Float,
    val cardBg: Color,
    val cardBorder: Color,
    val divider: Color,
    val codeBg: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val secondaryButtonBg: Color,
    val secondaryButtonContent: Color,
    val primaryButtonBg: Color,
    val primaryButtonContent: Color,
    val primaryButtonDisabledBg: Color,
    val primaryButtonDisabledContent: Color,
    val checkboxCheckedBg: Color,
    val checkboxCheckedFg: Color,
    val checkboxUncheckedBg: Color,
    val checkboxUncheckedFg: Color,
)

private val DarkPalette = AgreementPalette(
    base = Color(0xFF090C12),
    glowBlue = Color(0xFF1A3A6E),
    glowBlueAlpha = 0.34f,
    glowPurple = Color(0xFF2E2258),
    glowPurpleAlpha = 0.30f,
    glowCyan = Color(0xFF0F4C5C),
    glowCyanAlpha = 0.26f,
    cardBg = Color(0xFF1C1C1E).copy(alpha = 0.80f),
    cardBorder = Color.White.copy(alpha = 0.08f),
    divider = Color.White.copy(alpha = 0.10f),
    codeBg = Color.White.copy(alpha = 0.07f),
    textPrimary = Color(0xFFF2F2F7),
    textSecondary = Color(0xFFB0B0B5),
    secondaryButtonBg = Color(0xFF2C2C2E),
    secondaryButtonContent = Color(0xFFF2F2F7),
    primaryButtonBg = Color(0xFF3482FF),
    primaryButtonContent = Color.White,
    primaryButtonDisabledBg = Color(0xFF2A2C31),
    primaryButtonDisabledContent = Color(0xFF7C7F87),
    checkboxCheckedBg = Color(0xFF3482FF),
    checkboxCheckedFg = Color.White,
    checkboxUncheckedBg = Color(0xFF3A3A3C),
    checkboxUncheckedFg = Color(0xFF8E8E93),
)

private val LightPalette = AgreementPalette(
    base = Color(0xFFF4F6FA),
    glowBlue = Color(0xFF7FB0E8),
    glowBlueAlpha = 0.34f,
    glowPurple = Color(0xFFB7A6EA),
    glowPurpleAlpha = 0.30f,
    glowCyan = Color(0xFF86D6C6),
    glowCyanAlpha = 0.28f,
    cardBg = Color(0xFFFDFDFF).copy(alpha = 0.86f),
    cardBorder = Color.Black.copy(alpha = 0.06f),
    divider = Color.Black.copy(alpha = 0.08f),
    codeBg = Color.Black.copy(alpha = 0.05f),
    textPrimary = Color(0xFF1B1D22),
    textSecondary = Color(0xFF5E626B),
    secondaryButtonBg = Color(0xFFE6E8EF),
    secondaryButtonContent = Color(0xFF1B1D22),
    primaryButtonBg = Color(0xFF2F6FE4),
    primaryButtonContent = Color.White,
    primaryButtonDisabledBg = Color(0xFFE2E5EC),
    primaryButtonDisabledContent = Color(0xFFA2A6AF),
    checkboxCheckedBg = Color(0xFF2F6FE4),
    checkboxCheckedFg = Color.White,
    checkboxUncheckedBg = Color(0xFFD3D7E0),
    checkboxUncheckedFg = Color.White,
)

/** 首次启动使用与声明页：勾选同意后才启用主按钮。 */
@Composable
fun AgreementScreen(
    onAgree: () -> Unit,
    onCancel: () -> Unit,
) {
    var agreed by rememberSaveable { mutableStateOf(false) }

    val palette = if (isDarkTheme()) DarkPalette else LightPalette

    val glow = rememberInfiniteTransition(label = "agreement_glow")
    val drift by glow.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 26000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "drift",
    )
    val breath by glow.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 17000, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "breath",
    )

    val cardShape = RoundedCornerShape(24.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.base)
            .drawBehind { drawSoftGlow(palette, drift, breath) },
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 16.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            val maxCardHeight = maxHeight
            Column(
                modifier = Modifier
                    .widthIn(max = 560.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxCardHeight)
                    .clip(cardShape)
                    .background(palette.cardBg)
                    .border(width = 1.dp, color = palette.cardBorder, shape = cardShape),
            ) {
                Text(
                    text = stringResource(R.string.disclaimer_title),
                    fontSize = 26.sp,
                    fontWeight = FontWeight.Medium,
                    color = palette.textPrimary,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 28.dp, bottom = 10.dp),
                )

                // weight(fill = false)：短内容按内容包裹居中，超长时内部滚动
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp)
                        .padding(bottom = 18.dp),
                ) {
                    SectionHeading(stringResource(R.string.terms_section_grounding), palette)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.terms_grounding_intro),
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    LabeledItem(
                        title = stringResource(R.string.terms_grounding_1_title),
                        body = stringResource(R.string.terms_grounding_1_body),
                        palette = palette,
                    )
                    Spacer(Modifier.height(10.dp))
                    LabeledItem(
                        title = stringResource(R.string.terms_grounding_2_title),
                        body = stringResource(R.string.terms_grounding_2_body),
                        palette = palette,
                    )
                    Spacer(Modifier.height(10.dp))
                    LabeledItem(
                        title = stringResource(R.string.terms_grounding_3_title),
                        body = stringResource(R.string.terms_grounding_3_body),
                        palette = palette,
                    )
                    Spacer(Modifier.height(10.dp))
                    LabeledItem(
                        title = stringResource(R.string.terms_grounding_4_title),
                        body = stringResource(R.string.terms_grounding_4_body),
                        palette = palette,
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 18.dp),
                        color = palette.divider,
                    )

                    SectionHeading(stringResource(R.string.terms_section_disclaimer), palette)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.terms_disclaimer_body),
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.terms_recovery_body),
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = palette.textSecondary,
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.disclaimer_emergency_cmd),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                        color = palette.textPrimary,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(palette.codeBg)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )

                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 18.dp),
                        color = palette.divider,
                    )

                    SectionHeading(stringResource(R.string.terms_section_faq), palette)
                    Spacer(Modifier.height(10.dp))
                    LabeledItem(
                        title = stringResource(R.string.terms_faq_1_q),
                        body = stringResource(R.string.terms_faq_1_a),
                        palette = palette,
                    )
                    Spacer(Modifier.height(12.dp))
                    LabeledItem(
                        title = stringResource(R.string.terms_faq_2_q),
                        body = stringResource(R.string.terms_faq_2_a),
                        palette = palette,
                    )
                    Spacer(Modifier.height(12.dp))
                    LabeledItem(
                        title = stringResource(R.string.terms_faq_3_q),
                        body = stringResource(R.string.terms_faq_3_a),
                        palette = palette,
                    )
                }

                Column(
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 26.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .toggleable(
                                value = agreed,
                                role = Role.Checkbox,
                                onValueChange = { agreed = it },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            state = if (agreed) ToggleableState.On else ToggleableState.Off,
                            onClick = null,
                            colors = CheckboxDefaults.checkboxColors(
                                checkedForegroundColor = palette.checkboxCheckedFg,
                                uncheckedForegroundColor = palette.checkboxUncheckedFg,
                                disabledCheckedForegroundColor = palette.checkboxCheckedFg,
                                disabledUncheckedForegroundColor = palette.checkboxUncheckedFg,
                                checkedBackgroundColor = palette.checkboxCheckedBg,
                                uncheckedBackgroundColor = palette.checkboxUncheckedBg,
                                disabledCheckedBackgroundColor = palette.checkboxCheckedBg,
                                disabledUncheckedBackgroundColor = palette.checkboxUncheckedBg,
                            ),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = stringResource(R.string.agreement_checkbox),
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            color = palette.textPrimary,
                        )
                    }
                    Spacer(Modifier.height(16.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Button(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                color = palette.secondaryButtonBg,
                                disabledColor = palette.secondaryButtonBg,
                                contentColor = palette.secondaryButtonContent,
                                disabledContentColor = palette.secondaryButtonContent,
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.disclaimer_cancel),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = palette.secondaryButtonContent,
                            )
                        }
                        Button(
                            onClick = onAgree,
                            modifier = Modifier.weight(1f),
                            enabled = agreed,
                            colors = ButtonDefaults.buttonColorsPrimary(
                                color = palette.primaryButtonBg,
                                disabledColor = palette.primaryButtonDisabledBg,
                                contentColor = palette.primaryButtonContent,
                                disabledContentColor = palette.primaryButtonDisabledContent,
                            ),
                        ) {
                            Text(
                                text = stringResource(R.string.disclaimer_confirm),
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                                color = if (agreed) palette.primaryButtonContent else palette.primaryButtonDisabledContent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(text: String, palette: AgreementPalette) {
    Text(
        text = text,
        fontSize = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = palette.textPrimary,
    )
}

@Composable
private fun LabeledItem(title: String, body: String, palette: AgreementPalette) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            lineHeight = 20.sp,
            color = palette.textPrimary,
        )
        Spacer(Modifier.height(3.dp))
        Text(
            text = body,
            fontSize = 14.sp,
            lineHeight = 22.sp,
            color = palette.textSecondary,
        )
    }
}

private fun DrawScope.drawSoftGlow(palette: AgreementPalette, drift: Float, breath: Float) {
    val w = size.width
    val h = size.height
    val maxDim = max(w, h)

    drawRect(
        softGlow(
            color = palette.glowBlue,
            alpha = palette.glowBlueAlpha + 0.04f * breath,
            center = Offset(w * (0.20f + 0.05f * drift), h * (0.14f + 0.05f * drift)),
            radius = maxDim * 0.62f,
        ),
    )
    drawRect(
        softGlow(
            color = palette.glowPurple,
            alpha = palette.glowPurpleAlpha + 0.04f * (1f - breath),
            center = Offset(w * (0.84f - 0.05f * drift), h * (0.86f - 0.05f * drift)),
            radius = maxDim * 0.58f,
        ),
    )
    drawRect(
        softGlow(
            color = palette.glowCyan,
            alpha = palette.glowCyanAlpha + 0.03f * breath,
            center = Offset(w * (0.78f - 0.03f * drift), h * (0.22f + 0.05f * (1f - breath))),
            radius = maxDim * 0.46f,
        ),
    )
}

private fun softGlow(color: Color, alpha: Float, center: Offset, radius: Float): Brush =
    Brush.radialGradient(
        colorStops = arrayOf(
            0f to color.copy(alpha = alpha),
            0.45f to color.copy(alpha = alpha * 0.55f),
            1f to color.copy(alpha = 0f),
        ),
        center = center,
        radius = radius,
    )
