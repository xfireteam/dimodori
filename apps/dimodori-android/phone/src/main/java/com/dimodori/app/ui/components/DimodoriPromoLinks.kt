package com.dimodori.app.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jellycine.shared.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.sign

internal const val DimodoriWhatsAppBaseUrl = "https://wa.me/17869365291"
internal const val DimodoriPromotionsMessage = "¿Hay promociones?"
internal const val DimodoriRouletteMessage = "Me gustaría jugar a la ruleta."
internal const val DimodoriRequestsUrl = "https://dimodori.com/solicitudes"

private const val PromoPrefsName = "dimodori_promo_prefs"
private const val KeyRouletteLastShownMonth = "roulette_last_shown_month"

private fun currentYearMonthKey(): Int {
    val calendar = Calendar.getInstance()
    return calendar.get(Calendar.YEAR) * 100 + (calendar.get(Calendar.MONTH) + 1)
}

private fun shouldShowRouletteBannerThisMonth(context: Context): Boolean {
    val prefs = context.getSharedPreferences(PromoPrefsName, Context.MODE_PRIVATE)
    val currentMonth = currentYearMonthKey()
    val lastShownMonth = prefs.getInt(KeyRouletteLastShownMonth, -1)
    if (lastShownMonth == currentMonth) return false
    prefs.edit().putInt(KeyRouletteLastShownMonth, currentMonth).apply()
    return true
}

internal fun buildDimodoriWhatsAppUrl(message: String): String =
    "$DimodoriWhatsAppBaseUrl?text=${Uri.encode(message)}"

internal fun openDimodoriExternalUrl(context: Context, url: String) {
    try {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.auth_support_open_failed, Toast.LENGTH_LONG).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, R.string.auth_support_open_failed, Toast.LENGTH_LONG).show()
    }
}

@Composable
fun RouletteFloatingBanner(
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissThresholdPx = remember(density) { with(density) { 84.dp.toPx() } }
    val flingTargetPx = remember(density) { with(density) { 420.dp.toPx() } }

    var visible by rememberSaveable {
        mutableStateOf(shouldShowRouletteBannerThisMonth(context))
    }
    val offsetX = remember { Animatable(0f) }

    LaunchedEffect(visible) {
        if (visible) {
            delay(10_000L)
            visible = false
        }
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        enter = slideInVertically(
            initialOffsetY = { -it },
            animationSpec = tween(260)
        ) + fadeIn(animationSpec = tween(260)),
        exit = slideOutVertically(
            targetOffsetY = { -it },
            animationSpec = tween(220)
        ) + fadeOut(animationSpec = tween(220))
    ) {
        val swipeAlpha = (1f - (abs(offsetX.value) / flingTargetPx).coerceIn(0f, 0.85f))

        Surface(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .graphicsLayer {
                    translationX = offsetX.value
                    alpha = swipeAlpha
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            scope.launch {
                                offsetX.snapTo(offsetX.value + dragAmount)
                            }
                        },
                        onDragEnd = {
                            scope.launch {
                                if (abs(offsetX.value) >= dismissThresholdPx) {
                                    val direction = if (offsetX.value == 0f) 1f else sign(offsetX.value)
                                    offsetX.animateTo(
                                        targetValue = direction * flingTargetPx,
                                        animationSpec = tween(180)
                                    )
                                    visible = false
                                } else {
                                    offsetX.animateTo(
                                        targetValue = 0f,
                                        animationSpec = spring(
                                            dampingRatio = Spring.DampingRatioMediumBouncy,
                                            stiffness = Spring.StiffnessMedium
                                        )
                                    )
                                }
                            }
                        },
                        onDragCancel = {
                            scope.launch {
                                offsetX.animateTo(0f, animationSpec = tween(180))
                            }
                        }
                    )
                },
            shape = RoundedCornerShape(18.dp),
            color = Color(0xEE141824),
            border = BorderStroke(
                width = 1.dp,
                brush = Brush.horizontalGradient(
                    colors = listOf(Color(0xFFF5C518), Color(0xFF25D366))
                )
            ),
            shadowElevation = 10.dp
        ) {
            Row(
                modifier = Modifier
                    .clickable {
                        visible = false
                        openDimodoriExternalUrl(
                            context = context,
                            url = buildDimodoriWhatsAppUrl(DimodoriRouletteMessage)
                        )
                    }
                    .padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .background(
                            color = Color(0xFFF5C518).copy(alpha = 0.16f),
                            shape = CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Casino,
                        contentDescription = null,
                        tint = Color(0xFFF5C518),
                        modifier = Modifier.size(22.dp)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Juega nuestra ruleta",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "Toca para participar por WhatsApp",
                        color = Color.White.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                IconButton(
                    onClick = { visible = false },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Cerrar",
                        tint = Color.White.copy(alpha = 0.8f),
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
