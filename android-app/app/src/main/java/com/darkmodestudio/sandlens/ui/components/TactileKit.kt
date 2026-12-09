package com.darkmodestudio.sandlens.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.darkmodestudio.sandlens.ui.theme.SandTokens

enum class TactileElevation { BASE, RAISED, INSET, PRESSED }

@Composable
fun TactileSurface(
    modifier: Modifier = Modifier,
    elevation: TactileElevation = TactileElevation.RAISED,
    radius: Dp = SandTokens.RadiusLg,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(radius)
    val bg = when (elevation) {
        TactileElevation.BASE -> SandTokens.BaseLayer
        TactileElevation.RAISED -> SandTokens.RaisedLayer
        TactileElevation.INSET -> SandTokens.InsetLayer
        TactileElevation.PRESSED -> SandTokens.PressedLayer
    }
    val mod = when (elevation) {
        TactileElevation.RAISED -> modifier
            .shadow(8.dp, shape, ambientColor = SandTokens.DarkShadow, spotColor = SandTokens.DarkShadow)
            .clip(shape)
            .background(bg)
            .border(SandTokens.BorderThin, SandTokens.LightHighlight.copy(alpha = 0.7f), shape)
        TactileElevation.BASE -> modifier
            .shadow(3.dp, shape, ambientColor = SandTokens.DarkShadow, spotColor = SandTokens.DarkShadow)
            .clip(shape)
            .background(bg)
            .border(SandTokens.BorderThin, SandTokens.BorderHairline, shape)
        TactileElevation.INSET, TactileElevation.PRESSED -> modifier
            .clip(shape)
            .background(bg)
            .border(SandTokens.BorderThin, SandTokens.DarkShadow, shape)
    }
    Box(modifier = mod, content = content)
}

@Composable
fun TactilePrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    enabled: Boolean = true
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val bg by animateColorAsState(
        when {
            !enabled -> SandTokens.DisabledBg
            pressed -> SandTokens.TealPressed
            else -> SandTokens.TealPrimary
        },
        label = "btnBg"
    )
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .shadow(if (enabled && !pressed) 6.dp else 1.dp, RoundedCornerShape(SandTokens.RadiusXl))
            .clip(RoundedCornerShape(SandTokens.RadiusXl))
            .background(bg)
            .clickable(enabled = enabled && !loading, interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (loading) {
                CircularProgressIndicator(modifier = Modifier.size(16.dp), color = Color.White, strokeWidth = 2.dp)
            }
            Text(text = if (loading) "Loading..." else text, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
        }
    }
}

@Composable
fun TactileTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    errorText: String? = null,
    onSearch: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val borderColor = when {
        errorText != null -> SandTokens.ErrorTerracotta
        focused -> SandTokens.TealPrimary
        else -> SandTokens.DarkShadow
    }
    Column(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(SandTokens.RadiusMd))
                .background(SandTokens.InsetLayer)
                .drawBehind {
                    if (focused) {
                        drawRoundRect(
                            color = SandTokens.TealGlow,
                            cornerRadius = CornerRadius(12.dp.toPx()),
                            style = Stroke(width = 4.dp.toPx())
                        )
                    }
                }
                .border(SandTokens.BorderRegular, borderColor, RoundedCornerShape(SandTokens.RadiusMd))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (leadingIcon != null) {
                    Icon(leadingIcon, contentDescription = null, tint = SandTokens.TealPrimary, modifier = Modifier.size(20.dp))
                }
                Box(modifier = Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(placeholder, color = SandTokens.InkSecondary, fontSize = 15.sp)
                    }
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            imeAction = if (onSearch != null) ImeAction.Search else ImeAction.Done
                        ),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                keyboard?.hide()
                                onSearch?.invoke()
                            },
                            onDone = { keyboard?.hide() }
                        ),
                        textStyle = TextStyle(color = SandTokens.InkPrimary, fontSize = 15.sp),
                        cursorBrush = SolidColor(SandTokens.TealPrimary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .onFocusChanged { focused = it.isFocused }
                    )
                }
            }
        }
        if (errorText != null) {
            Spacer(Modifier.height(4.dp))
            Text(errorText, color = SandTokens.ErrorTerracotta, fontSize = 12.sp)
        }
    }
}

@Composable
fun TactileBadge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(SandTokens.RadiusXl))
            .background(SandTokens.TealPrimary)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(text, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun TactileToast(text: String, isError: Boolean, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    TactileSurface(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onDismiss() },
        elevation = TactileElevation.RAISED,
        radius = SandTokens.RadiusMd
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(if (isError) SandTokens.ErrorTerracotta else SandTokens.TealPrimary)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text, color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text("Dismiss", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
fun TactileTabRow(
    tabs: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    TactileSurface(
        modifier = modifier.fillMaxWidth(),
        elevation = TactileElevation.BASE,
        radius = SandTokens.RadiusLg
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            tabs.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(SandTokens.RadiusMd))
                        .clickable { onSelect(idx) }
                        .padding(vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = label,
                        color = if (selected) SandTokens.TealPrimary else SandTokens.InkSecondary,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        modifier = Modifier
                            .width(28.dp)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(if (selected) SandTokens.TealPrimary else Color.Transparent)
                    )
                }
            }
        }
    }
}

@Composable
fun TactileEmptyState(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .border(SandTokens.BorderThin, SandTokens.DarkShadow, RoundedCornerShape(SandTokens.RadiusLg))
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, color = SandTokens.InkPrimary, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            TactilePrimaryButton(text = actionLabel, onClick = onAction)
        }
    }
}
