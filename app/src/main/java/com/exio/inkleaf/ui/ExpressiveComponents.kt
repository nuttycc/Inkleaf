package com.exio.inkleaf.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Keeps Material 3 alpha list-item adoption behind an app-owned entry point. The new overloads own
 * click semantics and interaction shapes, so callers no longer attach a separate clickable modifier
 * that can drift from the component's visual state.
 */
@Composable
internal fun InkleafActionListItem(
    headline: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    leadingContent: @Composable (() -> Unit)? = null,
    trailingContent: @Composable (() -> Unit)? = null,
) {
    ListItem(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        supportingContent = supporting?.let { { Text(it) } },
    ) {
        Text(headline)
    }
}

/**
 * A non-interactive list item communicates information without implying that the whole row taps.
 */
@Composable
internal fun InkleafInfoListItem(
    headline: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    leadingContent: @Composable (() -> Unit)? = null,
    trailingContent: @Composable (() -> Unit)? = null,
) {
    ListItem(
        modifier = modifier,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        supportingContent = supporting?.let { { Text(it) } },
    ) {
        Text(headline)
    }
}

/** Trailing cue that a list item opens another screen. */
@Composable
internal fun ForwardIcon(modifier: Modifier = Modifier) {
    Icon(
        Icons.AutoMirrored.Filled.KeyboardArrowRight,
        contentDescription = null,
        modifier = modifier,
    )
}

/** Shared single-choice row backed by Material 3's selected list-item semantics. */
@Composable
internal fun InkleafChoiceListItem(
    headline: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    supportingContent: @Composable (() -> Unit)? = null,
    trailingContent: @Composable (() -> Unit)? = null,
) {
    ListItem(
        selected = selected,
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        supportingContent = supportingContent,
        trailingContent = trailingContent,
        leadingContent = {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
            )
        },
    ) {
        Text(headline)
    }
}

/** Expressive filled input for human-readable names and labels. */
@Composable
internal fun InkleafNameField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    isError: Boolean = false,
    enabled: Boolean = true,
    lineLimits: TextFieldLineLimits = TextFieldLineLimits.SingleLine,
    inputTransformation: InputTransformation? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
) {
    TextField(
        state = state,
        label = { Text(label) },
        supportingText = supporting?.let { { Text(it) } },
        isError = isError,
        enabled = enabled,
        lineLimits = lineLimits,
        inputTransformation = inputTransformation,
        shape = TextFieldDefaults.roundedShape,
        colors = TextFieldDefaults.tonalColors(),
        keyboardOptions = keyboardOptions,
        onKeyboardAction = onKeyboardAction,
        modifier = modifier,
    )
}

/** Outlined cutout input for exact values such as hexadecimal colors and numeric limits. */
@Composable
internal fun InkleafPrecisionField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true,
    isError: Boolean = false,
    inputTransformation: InputTransformation? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onKeyboardAction: KeyboardActionHandler? = null,
) {
    OutlinedTextField(
        state = state,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        enabled = enabled,
        isError = isError,
        lineLimits = TextFieldLineLimits.SingleLine,
        inputTransformation = inputTransformation,
        shape = OutlinedTextFieldDefaults.roundedShape,
        colors = OutlinedTextFieldDefaults.tonalColors(),
        keyboardOptions = keyboardOptions,
        onKeyboardAction = onKeyboardAction,
        modifier = modifier,
    )
}
