package id.churma.maganghubcompanion.widget

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import id.churma.maganghubcompanion.R
import id.churma.maganghubcompanion.ui.MainActivity
import id.churma.maganghubcompanion.ui.MonevWebRedirectActivity

class MagangHubWidget : GlanceAppWidget() {

    companion object {
        private val SIZE_1X3 = DpSize(180.dp, 56.dp)
        private val SIZE_1X5 = DpSize(320.dp, 56.dp)
        val KEY_FROM_WIDGET = ActionParameters.Key<Boolean>(MainActivity.EXTRA_FROM_WIDGET)
    }

    override val sizeMode: SizeMode = SizeMode.Responsive(setOf(SIZE_1X3, SIZE_1X5))

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = WidgetDataSnapshot.fromPreferences(context)
        val colors = WidgetColors.getTokens(snapshot.status, snapshot.themeMode, context)

        // Use explicit Activity PendingIntents to comply with Android 14+ (API 34+) security rules
        val openMonevAction = actionStartActivity<MonevWebRedirectActivity>()
        val openAppAction = actionStartActivity<MainActivity>(
            parameters = actionParametersOf(KEY_FROM_WIDGET to true)
        )

        // When SESI_BERAKHIR, tapping quick action should open the app to login to SSO, not the web browser
        val actionButtonAction = if (snapshot.status == WidgetStatus.SESI_BERAKHIR) {
            openAppAction
        } else {
            openMonevAction
        }

        val hasActionButton = snapshot.showActionButton()

        provideContent {
            val currentSize = LocalSize.current
            val isFullWidth = currentSize.width >= 250.dp

            val innerCardModifier = if (hasActionButton) {
                // When action button is present, clicks are delegated to discrete non-nested zones
                GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(colors.cardBackground))
                    .cornerRadius(21.dp)
            } else {
                // When no action button exists, entire card opens the app
                GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(colors.cardBackground))
                    .cornerRadius(21.dp)
                    .clickable(openAppAction)
            }

            // Outer container: Card border + background + 22dp corner radius
            Box(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(ColorProvider(colors.cardBorder))
                    .cornerRadius(22.dp)
                    .padding(1.dp)
            ) {
                Box(
                    modifier = innerCardModifier
                ) {
                    if (isFullWidth) {
                        WidgetLayout1x5(snapshot, colors, actionButtonAction, openAppAction)
                    } else {
                        WidgetLayout1x3(snapshot, colors, actionButtonAction, openAppAction)
                    }
                }
            }
        }
    }
}

// =========================================================================
// Unified Widget Primitives
// =========================================================================

@androidx.compose.runtime.Composable
private fun WidgetAccentBar(color: Color, isFullWidth: Boolean) {
    Box(
        modifier = GlanceModifier
            .width(if (isFullWidth) 4.dp else 3.5.dp)
            .height(if (isFullWidth) 28.dp else 26.dp)
            .background(ColorProvider(color))
            .cornerRadius(2.dp)
    ) {}
}

@androidx.compose.runtime.Composable
private fun WidgetDivider(color: Color) {
    Box(
        modifier = GlanceModifier
            .fillMaxWidth()
            .height(1.dp)
            .background(ColorProvider(color))
    ) {}
}

@androidx.compose.runtime.Composable
private fun WidgetFooter(
    leftText: String,
    rightText: String,
    textColor: Color,
    isFullWidth: Boolean
) {
    Row(
        modifier = GlanceModifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = leftText,
            style = TextStyle(
                color = ColorProvider(textColor),
                fontSize = if (isFullWidth) 9.5.sp else 9.sp,
                fontWeight = FontWeight.Normal
            ),
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight()
        )

        if (rightText.isNotEmpty()) {
            Spacer(modifier = GlanceModifier.width(if (isFullWidth) 6.dp else 4.dp))
            Text(
                text = rightText,
                style = TextStyle(
                    color = ColorProvider(textColor),
                    fontSize = if (isFullWidth) 9.5.sp else 9.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
    }
}

@androidx.compose.runtime.Composable
private fun WidgetActionButton(
    colors: WidgetColorTokens,
    isSesiBerakhir: Boolean,
    action: Action,
    isFullWidth: Boolean
) {
    Box(
        modifier = GlanceModifier
            .size(if (isFullWidth) 48.dp else 44.dp)
            .clickable(action),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = GlanceModifier
                .size(if (isFullWidth) 32.dp else 30.dp)
                .background(ColorProvider(colors.actionButtonBg))
                .cornerRadius(10.dp),
            contentAlignment = Alignment.Center
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_arrow_outward),
                contentDescription = if (isSesiBerakhir) "Buka Aplikasi" else "Buka Monev Web",
                modifier = GlanceModifier.size(if (isFullWidth) 16.dp else 15.dp),
                colorFilter = ColorFilter.tint(ColorProvider(colors.actionButtonIcon))
            )
        }
    }
}

@androidx.compose.runtime.Composable
private fun WidgetHeader(
    data: WidgetDataSnapshot,
    colors: WidgetColorTokens,
    isFullWidth: Boolean,
    modifier: GlanceModifier = GlanceModifier
) {
    val subtextColor = if (data.isSubtextWarning()) colors.subtextWarning else colors.subtextNormal

    Column(modifier = modifier) {
        if (isFullWidth) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val iconRes = data.getInlineIconResId()
                if (iconRes != null) {
                    Image(
                        provider = ImageProvider(iconRes),
                        contentDescription = null,
                        modifier = GlanceModifier.size(13.5.dp),
                        colorFilter = ColorFilter.tint(ColorProvider(colors.inlineIcon))
                    )
                    Spacer(modifier = GlanceModifier.width(6.dp))
                }
                Text(
                    text = data.getTitle1x5(),
                    style = TextStyle(
                        color = ColorProvider(colors.titleText),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    maxLines = 1
                )
            }
            Spacer(modifier = GlanceModifier.height(2.dp))
            Text(
                text = data.getSubtext1x5(),
                style = TextStyle(
                    color = ColorProvider(subtextColor),
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        } else {
            Text(
                text = data.getTitle1x3(),
                style = TextStyle(
                    color = ColorProvider(colors.titleText),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1
            )
            Spacer(modifier = GlanceModifier.height(2.dp))
            Text(
                text = data.getSubtext1x3(),
                style = TextStyle(
                    color = ColorProvider(subtextColor),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium
                ),
                maxLines = 1
            )
        }
    }
}

@androidx.compose.runtime.Composable
private fun WidgetStatusRight(
    data: WidgetDataSnapshot,
    colors: WidgetColorTokens
) {
    when {
        data.status == WidgetStatus.BELUM_ABSEN || data.status == WidgetStatus.MENDESAK -> {
            Spacer(modifier = GlanceModifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = data.remainingTimeText,
                    style = TextStyle(
                        color = ColorProvider(colors.rightValue),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                Text(
                    text = data.getRightLabel1x5(),
                    style = TextStyle(
                        color = ColorProvider(colors.rightLabel),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium
                    )
                )
            }
        }
        data.showBadge1x5() -> {
            Spacer(modifier = GlanceModifier.width(8.dp))
            Box(
                modifier = GlanceModifier
                    .background(ColorProvider(colors.badgeBorder))
                    .cornerRadius(8.dp)
                    .padding(1.dp)
            ) {
                Box(
                    modifier = GlanceModifier
                        .background(ColorProvider(colors.badgeBg))
                        .cornerRadius(7.dp)
                        .padding(horizontal = 7.dp, vertical = 3.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = data.getBadgeText1x5(),
                        style = TextStyle(
                            color = ColorProvider(colors.badgeText),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                }
            }
        }
        data.status != WidgetStatus.SESI_BERAKHIR -> {
            Spacer(modifier = GlanceModifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = data.getRightValue1x5(),
                    style = TextStyle(
                        color = ColorProvider(colors.rightValue),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                )
                val label = data.getRightLabel1x5()
                if (label.isNotEmpty()) {
                    Text(
                        text = label,
                        style = TextStyle(
                            color = ColorProvider(colors.rightLabel),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Medium
                        )
                    )
                }
            }
        }
    }
}

// =========================================================================
// Layout Responsive Containers
// =========================================================================

@androidx.compose.runtime.Composable
private fun WidgetLayout1x5(
    data: WidgetDataSnapshot,
    colors: WidgetColorTokens,
    actionButtonAction: Action,
    openAppAction: Action
) {
    val hasActionButton = data.showActionButton()
    val contentModifier = if (hasActionButton) {
        GlanceModifier
            .defaultWeight()
            .fillMaxHeight()
            .clickable(openAppAction)
    } else {
        GlanceModifier.fillMaxWidth()
    }

    if (hasActionButton) {
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = contentModifier,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WidgetAccentBar(color = colors.accentBar, isFullWidth = true)
                    Spacer(modifier = GlanceModifier.width(10.dp))
                    WidgetHeader(
                        data = data,
                        colors = colors,
                        isFullWidth = true,
                        modifier = GlanceModifier.defaultWeight()
                    )
                    WidgetStatusRight(data = data, colors = colors)
                }

                Spacer(modifier = GlanceModifier.height(6.dp))
                WidgetDivider(color = colors.footerDivider)
                Spacer(modifier = GlanceModifier.height(5.dp))

                WidgetFooter(
                    leftText = data.getFooterLeft1x5(),
                    rightText = data.getFooterRight1x5(),
                    textColor = colors.footerText,
                    isFullWidth = true
                )
            }

            Spacer(modifier = GlanceModifier.width(8.dp))

            WidgetActionButton(
                colors = colors,
                isSesiBerakhir = data.status == WidgetStatus.SESI_BERAKHIR,
                action = actionButtonAction,
                isFullWidth = true
            )
        }
    } else {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WidgetAccentBar(color = colors.accentBar, isFullWidth = true)
                Spacer(modifier = GlanceModifier.width(10.dp))
                WidgetHeader(
                    data = data,
                    colors = colors,
                    isFullWidth = true,
                    modifier = GlanceModifier.defaultWeight()
                )
                WidgetStatusRight(data = data, colors = colors)
            }

            Spacer(modifier = GlanceModifier.height(6.dp))
            WidgetDivider(color = colors.footerDivider)
            Spacer(modifier = GlanceModifier.height(5.dp))

            WidgetFooter(
                leftText = data.getFooterLeft1x5(),
                rightText = data.getFooterRight1x5(),
                textColor = colors.footerText,
                isFullWidth = true
            )
        }
    }
}

@androidx.compose.runtime.Composable
private fun WidgetLayout1x3(
    data: WidgetDataSnapshot,
    colors: WidgetColorTokens,
    actionButtonAction: Action,
    openAppAction: Action
) {
    val hasActionButton = data.showActionButton()
    val contentModifier = if (hasActionButton) {
        GlanceModifier
            .defaultWeight()
            .fillMaxHeight()
            .clickable(openAppAction)
    } else {
        GlanceModifier.fillMaxWidth()
    }

    if (hasActionButton) {
        Row(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = contentModifier,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WidgetAccentBar(color = colors.accentBar, isFullWidth = false)
                    Spacer(modifier = GlanceModifier.width(7.dp))
                    WidgetHeader(
                        data = data,
                        colors = colors,
                        isFullWidth = false,
                        modifier = GlanceModifier.defaultWeight()
                    )
                }

                Spacer(modifier = GlanceModifier.height(5.dp))
                WidgetDivider(color = colors.footerDivider)
                Spacer(modifier = GlanceModifier.height(4.dp))

                WidgetFooter(
                    leftText = data.getFooterLeft1x3(),
                    rightText = data.getFooterRight1x3(),
                    textColor = colors.footerText,
                    isFullWidth = false
                )
            }

            Spacer(modifier = GlanceModifier.width(4.dp))

            WidgetActionButton(
                colors = colors,
                isSesiBerakhir = data.status == WidgetStatus.SESI_BERAKHIR,
                action = actionButtonAction,
                isFullWidth = false
            )
        }
    } else {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WidgetAccentBar(color = colors.accentBar, isFullWidth = false)
                Spacer(modifier = GlanceModifier.width(7.dp))
                WidgetHeader(
                    data = data,
                    colors = colors,
                    isFullWidth = false,
                    modifier = GlanceModifier.defaultWeight()
                )
            }

            Spacer(modifier = GlanceModifier.height(5.dp))
            WidgetDivider(color = colors.footerDivider)
            Spacer(modifier = GlanceModifier.height(4.dp))

            WidgetFooter(
                leftText = data.getFooterLeft1x3(),
                rightText = data.getFooterRight1x3(),
                textColor = colors.footerText,
                isFullWidth = false
            )
        }
    }
}
