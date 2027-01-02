package com.modlab.sandbox.core.designsystem.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.modlab.sandbox.core.designsystem.icon.ModLabIcons
import com.modlab.sandbox.core.designsystem.theme.ModLabSpacing

/**
 * Lightweight zero-dependency Markdown renderer styled with Material 3 Expressive tokens.
 * Supports headings, GitHub Alerts, blockquotes, nested bullet/ordered lists, dividers, and
 * inline bold, italic, code, and clickable links.
 */
@Composable
fun ModLabMarkdownText(markdown: String, modifier: Modifier = Modifier, onLinkClick: ((String) -> Unit)? = null) {
    val blocks = remember(markdown) { ModLabMarkdownParser.parseBlocks(markdown) }
    val palette = rememberMarkdownPalette()
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
    ) {
        blocks.forEach { block ->
            MarkdownBlockItem(
                block = block,
                palette = palette,
                onLinkClick = onLinkClick,
            )
        }
    }
}

private data class MarkdownInlinePalette(
    val codeBackground: Color,
    val codeText: Color,
    val boldText: Color,
    val linkText: Color,
)

@Composable
private fun rememberMarkdownPalette(): MarkdownInlinePalette {
    val scheme = MaterialTheme.colorScheme
    return MarkdownInlinePalette(
        codeBackground = scheme.surfaceContainerHighest,
        codeText = scheme.onSurface,
        boldText = scheme.onSurface,
        linkText = scheme.primary,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MarkdownBlockItem(block: MarkdownBlock, palette: MarkdownInlinePalette, onLinkClick: ((String) -> Unit)?) {
    val bodyStyle = MaterialTheme.typography.bodySmall.copy(lineHeight = BODY_LINE_HEIGHT)
    val bodyColor = MaterialTheme.colorScheme.onSurfaceVariant
    when (block) {
        is MarkdownBlock.Heading -> MarkdownHeadingBlock(block, palette, onLinkClick)

        is MarkdownBlock.Alert -> MarkdownAlertBlock(block, palette, onLinkClick)

        is MarkdownBlock.BlockQuote -> MarkdownQuoteBlock(block.lines, palette, onLinkClick)

        is MarkdownBlock.BulletItem -> MarkdownListRow(
            marker = if (block.indentLevel > 0) "◦" else "•",
            indentLevel = block.indentLevel,
            text = block.text,
            style = bodyStyle,
            color = bodyColor,
            palette = palette,
            onLinkClick = onLinkClick,
        )

        is MarkdownBlock.OrderedItem -> MarkdownListRow(
            marker = "${block.number}.",
            indentLevel = block.indentLevel,
            text = block.text,
            style = bodyStyle,
            color = bodyColor,
            palette = palette,
            onLinkClick = onLinkClick,
        )

        MarkdownBlock.Divider -> HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant,
            modifier = Modifier.padding(vertical = ModLabSpacing.ExtraSmall),
        )

        is MarkdownBlock.Paragraph -> Text(
            text = buildMarkdownAnnotatedString(block.text, palette, onLinkClick),
            style = bodyStyle,
            color = bodyColor,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MarkdownHeadingBlock(
    block: MarkdownBlock.Heading,
    palette: MarkdownInlinePalette,
    onLinkClick: ((String) -> Unit)?,
) {
    val (style, color) = when {
        block.level <= 2 -> MaterialTheme.typography.titleMediumEmphasized to MaterialTheme.colorScheme.onSurface
        block.level == 3 -> MaterialTheme.typography.titleSmallEmphasized to MaterialTheme.colorScheme.primary
        else -> MaterialTheme.typography.labelLargeEmphasized to MaterialTheme.colorScheme.onSurface
    }
    Text(
        text = buildMarkdownAnnotatedString(block.text, palette, onLinkClick),
        style = style,
        color = color,
        modifier = Modifier.padding(top = ModLabSpacing.ExtraSmall),
    )
}

@Composable
private fun MarkdownAlertBlock(
    block: MarkdownBlock.Alert,
    palette: MarkdownInlinePalette,
    onLinkClick: ((String) -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    val (containerColor, contentColor, icon) = when (block.type) {
        MarkdownAlertType.NOTE -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, ModLabIcons.Info)
        MarkdownAlertType.TIP -> Triple(scheme.secondaryContainer, scheme.onSecondaryContainer, ModLabIcons.LightMode)
        MarkdownAlertType.IMPORTANT -> Triple(scheme.tertiaryContainer, scheme.onTertiaryContainer, ModLabIcons.Bolt)
        MarkdownAlertType.WARNING -> Triple(scheme.errorContainer, scheme.onErrorContainer, ModLabIcons.WarningAmber)
        MarkdownAlertType.CAUTION -> Triple(scheme.errorContainer, scheme.onErrorContainer, ModLabIcons.Warning)
    }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        contentColor = contentColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Small + ModLabSpacing.ExtraSmall),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(16.dp))
                Text(
                    text = block.type.label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                )
            }
            block.lines.filter { it.isNotBlank() }.forEach { line ->
                Text(
                    text = buildMarkdownAnnotatedString(line, palette, onLinkClick),
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = BODY_LINE_HEIGHT),
                    color = contentColor,
                )
            }
        }
    }
}

@Composable
private fun MarkdownQuoteBlock(lines: List<String>, palette: MarkdownInlinePalette, onLinkClick: ((String) -> Unit)?) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(ModLabSpacing.Small + ModLabSpacing.ExtraSmall),
            verticalArrangement = Arrangement.spacedBy(ModLabSpacing.ExtraSmall),
        ) {
            lines.filter { it.isNotBlank() }.forEach { line ->
                Text(
                    text = buildMarkdownAnnotatedString(line, palette, onLinkClick),
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = BODY_LINE_HEIGHT),
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun MarkdownListRow(
    marker: String,
    indentLevel: Int,
    text: String,
    style: TextStyle,
    color: Color,
    palette: MarkdownInlinePalette,
    onLinkClick: ((String) -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (indentLevel * INDENT_STEP_DP).dp),
        horizontalArrangement = Arrangement.spacedBy(ModLabSpacing.Small),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            text = marker,
            style = style,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.widthIn(min = MARKER_MIN_WIDTH),
        )
        Text(
            text = buildMarkdownAnnotatedString(text, palette, onLinkClick),
            style = style,
            color = color,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun buildMarkdownAnnotatedString(
    text: String,
    palette: MarkdownInlinePalette,
    onLinkClick: ((String) -> Unit)?,
): AnnotatedString {
    val tokens = ModLabMarkdownParser.parseInline(text)
    val linkStyles = TextLinkStyles(
        style = SpanStyle(
            color = palette.linkText,
            textDecoration = TextDecoration.Underline,
            fontWeight = FontWeight.Medium,
        ),
    )
    return buildAnnotatedString {
        tokens.forEach { token ->
            when (token) {
                is MarkdownInlineToken.Plain -> append(token.text)

                is MarkdownInlineToken.Bold -> withStyle(
                    SpanStyle(fontWeight = FontWeight.SemiBold, color = palette.boldText),
                ) {
                    append(token.text)
                }

                is MarkdownInlineToken.Italic -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) {
                    append(token.text)
                }

                is MarkdownInlineToken.Code -> withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        fontSize = CODE_FONT_SIZE,
                        color = palette.codeText,
                        background = palette.codeBackground,
                    ),
                ) {
                    append("\u2009${token.text}\u2009")
                }

                is MarkdownInlineToken.Link -> appendMarkdownLink(token, linkStyles, onLinkClick)
            }
        }
    }
}

private fun AnnotatedString.Builder.appendMarkdownLink(
    token: MarkdownInlineToken.Link,
    linkStyles: TextLinkStyles,
    onLinkClick: ((String) -> Unit)?,
) {
    if (!isSafeMarkdownLinkUrl(token.url)) {
        append(token.label)
        return
    }
    val annotation = if (onLinkClick != null) {
        LinkAnnotation.Clickable(
            tag = token.url,
            styles = linkStyles,
            linkInteractionListener = { onLinkClick(token.url) },
        )
    } else {
        LinkAnnotation.Url(url = token.url, styles = linkStyles)
    }
    withLink(annotation) { append(token.label) }
}

internal fun isSafeMarkdownLinkUrl(url: String): Boolean {
    val trimmed = url.trim().lowercase()
    return trimmed.startsWith("http://") || trimmed.startsWith("https://")
}

private val BODY_LINE_HEIGHT = 18.sp
private val CODE_FONT_SIZE = 11.5.sp
private val MARKER_MIN_WIDTH = 12.dp
private const val INDENT_STEP_DP = 14
