package dev.mediacenter.jf.ui.screens

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import java.util.Calendar
import java.util.Locale
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.sin
import kotlin.random.Random

/** What drifts over the screensaver for a season or holiday. */
enum class SeasonEffect { None, Snow, LightSnow, AutumnLeaves, HalloweenLeaves, Petals, Fireflies, Hearts, GoldLights, Confetti }

/**
 * The titles a holiday brings to the screensaver, any of: those in a collection named for it (like
 * "Christmas Movies"), with one of [names] in the title, in [genres], or tagged with [tags]. Where
 * [tagsNeed] is given, a tag counts only on a title also in one of those genres or named for the
 * holiday: films get tagged "christmas" for a single scene.
 */
class HolidayTitles(
    val collection: String? = null,
    val names: List<String> = emptyList(),
    val genres: String? = null,
    val tags: String? = null,
    val tagsNeed: Set<String>? = null,
)

/**
 * A season or holiday on the screensaver: what drifts over it, a greeting under the date, a glow
 * at the bottom of the screen, and for holidays, the titles it shows (where the library has them).
 */
class SaverSeason(
    val effect: SeasonEffect,
    val greeting: String? = null,
    val glow: Color? = null,
    val titles: HolidayTitles? = null,
) {
    companion object {
        val None = SaverSeason(SeasonEffect.None)
    }
}

// No "holiday" tag: on most titles it means a vacation.
private val Christmas = HolidayTitles(
    collection = "christmas", names = listOf("christmas", "xmas"), genres = "Christmas",
    tags = "christmas|xmas|christmas movie", tagsNeed = setOf("christmas", "holiday"),
)
private val Halloween = HolidayTitles(tags = "halloween", genres = "Horror")
private val Valentines = HolidayTitles(genres = "Romance")

private fun christmas(south: Boolean) =
    SaverSeason(if (south) SeasonEffect.GoldLights else SeasonEffect.Snow, "merry christmas", Color(0x332A6BFF), Christmas)
private val halloween = SaverSeason(SeasonEffect.HalloweenLeaves, "happy halloween", Color(0x44FF6A00), Halloween)
private val valentines = SaverSeason(SeasonEffect.Hearts, "happy valentine's day", Color(0x33FF3D7A), Valentines)
private val newYear = SaverSeason(SeasonEffect.Confetti, "happy new year", Color(0x33FFD36B))
private val winter = SaverSeason(SeasonEffect.LightSnow)
private val spring = SaverSeason(SeasonEffect.Petals)
private val summer = SaverSeason(SeasonEffect.Fireflies)
private val autumn = SaverSeason(SeasonEffect.AutumnLeaves)

/** Countries mostly south of the equator, where the seasons run the other way round. */
private val Southern = setOf("AU", "NZ", "ZA", "AR", "CL", "UY", "PY", "BO", "PE", "BR", "NA", "BW", "LS", "SZ", "MZ", "MG", "ZW", "ZM", "MW", "AO")

/**
 * The season for the screensaver setting [choice]: "auto" follows the calendar (holidays, and the
 * season in between), "holidays" only the holidays, "off" none; anything else is that one by hand.
 */
fun saverSeason(choice: String, now: Calendar = Calendar.getInstance(), country: String = Locale.getDefault().country): SaverSeason {
    val south = country.uppercase() in Southern
    return when (choice) {
        "off" -> SaverSeason.None
        "christmas" -> christmas(south)
        "halloween" -> halloween
        "valentines" -> valentines
        "newyear" -> newYear
        "winter" -> winter
        "spring" -> spring
        "summer" -> summer
        "autumn" -> autumn
        else -> holiday(now, south) ?: if (choice == "holidays") SaverSeason.None else season(now, south)
    }
}

private fun holiday(now: Calendar, south: Boolean): SaverSeason? {
    val month = now.get(Calendar.MONTH)
    val day = now.get(Calendar.DAY_OF_MONTH)
    return when {
        month == Calendar.DECEMBER && day == 31 || month == Calendar.JANUARY && day == 1 -> newYear
        month == Calendar.DECEMBER && day <= 26 -> christmas(south)
        month == Calendar.OCTOBER && day >= 17 -> halloween
        month == Calendar.FEBRUARY && day in 8..14 -> valentines
        else -> null
    }
}

private fun season(now: Calendar, south: Boolean): SaverSeason {
    val month = (now.get(Calendar.MONTH) + if (south) 6 else 0) % 12
    return when (month) {
        Calendar.DECEMBER, Calendar.JANUARY, Calendar.FEBRUARY -> winter
        Calendar.MARCH, Calendar.APRIL, Calendar.MAY -> spring
        Calendar.JUNE, Calendar.JULY, Calendar.AUGUST -> summer
        else -> autumn
    }
}

/** One drifting thing: where it starts, how fast it goes, how big it is, its colour. */
private class Mote(val x: Float, val phase: Float, val speed: Float, val size: Float, val sway: Float, val spin: Float, val colour: Color, val alpha: Float)

private class EffectStyle(val count: Int, val colours: List<Color>, val size: ClosedFloatingPointRange<Float>, val speed: ClosedFloatingPointRange<Float>, val sway: Float, val alpha: ClosedFloatingPointRange<Float>)

private fun styleOf(effect: SeasonEffect): EffectStyle? = when (effect) {
    SeasonEffect.None -> null
    SeasonEffect.Snow -> EffectStyle(110, listOf(Color.White), 1.6f..4.2f, 28f..70f, 22f, 0.45f..0.95f)
    SeasonEffect.LightSnow -> EffectStyle(45, listOf(Color.White), 1.4f..3.2f, 22f..50f, 18f, 0.35f..0.75f)
    SeasonEffect.AutumnLeaves -> EffectStyle(
        26, listOf(Color(0xFFE07B28), Color(0xFFC2451E), Color(0xFFE8B03A), Color(0xFF9C5A2B)), 16f..30f, 34f..62f, 46f, 0.8f..0.95f,
    )
    SeasonEffect.HalloweenLeaves -> EffectStyle(
        32, listOf(Color(0xFFFF7A1A), Color(0xFFB8330F), Color(0xFF6B2A0E), Color(0xFFFFB13B)), 16f..32f, 38f..70f, 50f, 0.8f..0.95f,
    )
    SeasonEffect.Petals -> EffectStyle(36, listOf(Color(0xFFFFC7DA), Color(0xFFFFE4EE), Color(0xFFF7A8C4)), 11f..19f, 26f..48f, 60f, 0.7f..0.95f)
    SeasonEffect.Fireflies -> EffectStyle(34, listOf(Color(0xFFF0FA8C), Color(0xFFFFE27A)), 3.2f..5f, 0.15f..0.35f, 70f, 0.7f..1f)
    SeasonEffect.Hearts -> EffectStyle(18, listOf(Color(0xFFFF5C8A), Color(0xFFFF8FB1), Color(0xFFE8335F)), 18f..34f, 18f..34f, 30f, 0.4f..0.7f)
    SeasonEffect.GoldLights -> EffectStyle(46, listOf(Color(0xFFFFD27A), Color(0xFFFFF1C2), Color(0xFFFFB347)), 3f..7f, 0.25f..0.6f, 0f, 0.6f..1f)
    SeasonEffect.Confetti -> EffectStyle(
        52, listOf(Color(0xFFFFD36B), Color(0xFF8FD0FF), Color(0xFFFF8FB1), Color(0xFFB9F27C), Color.White), 6f..11f, 40f..80f, 34f, 0.7f..1f,
    )
}

private fun ClosedFloatingPointRange<Float>.pick(r: Random) = start + (endInclusive - start) * r.nextFloat()

/**
 * The season's drift over the whole screen. [seconds] is the screensaver's running time, read only
 * while drawing, so the motion costs a redraw a frame and never a recomposition.
 */
@Composable
fun SeasonalEffect(effect: SeasonEffect, seconds: State<Float>, modifier: Modifier = Modifier) {
    val style = styleOf(effect) ?: return
    val motes = remember(effect) {
        val r = Random(effect.ordinal * 7919 + 17)
        List(style.count) {
            Mote(
                x = r.nextFloat(), phase = r.nextFloat() * 1000f, speed = style.speed.pick(r), size = style.size.pick(r),
                sway = style.sway * (0.5f + r.nextFloat()), spin = (r.nextFloat() - 0.5f) * 140f,
                colour = style.colours[r.nextInt(style.colours.size)], alpha = style.alpha.pick(r),
            )
        }
    }
    Box(
        modifier.fillMaxSize().drawWithCache {
            val leaf = leafPath()
            val heart = heartPath()
            val star = starPath()
            // A soft glow one unit across for each colour, made once and scaled to each light.
            val glows = style.colours.associateWith { c ->
                Brush.radialGradient(0f to c, 0.18f to c.copy(alpha = 0.55f), 0.45f to c.copy(alpha = 0.16f), 1f to Color.Transparent, center = Offset.Zero, radius = 1f)
            }
            onDrawBehind {
                val t = seconds.value
                val dp = density
                motes.forEach { m ->
                    when (effect) {
                        SeasonEffect.Snow, SeasonEffect.LightSnow -> falling(m, t, dp) { x, y ->
                            drawCircle(m.colour, m.size * dp, Offset(x, y), alpha = m.alpha)
                        }
                        SeasonEffect.AutumnLeaves, SeasonEffect.HalloweenLeaves, SeasonEffect.Petals, SeasonEffect.Confetti -> falling(m, t, dp) { x, y ->
                            val shape = if (effect == SeasonEffect.Confetti) null else leaf
                            translate(x, y) {
                                rotate(m.phase + t * m.spin, Offset.Zero) {
                                    // Turning over as it falls: squashed one way, then the other, never to nothing.
                                    val turn = sin(t * 1.3f + m.phase)
                                    val across = if (turn >= 0f) maxOf(turn, 0.15f) else minOf(turn, -0.15f)
                                    scale(m.size * dp * across, m.size * dp, Offset.Zero) {
                                        if (shape != null) drawPath(shape, m.colour, alpha = m.alpha)
                                        else drawRect(m.colour, Offset(-0.5f, -0.3f), androidx.compose.ui.geometry.Size(1f, 0.6f), alpha = m.alpha)
                                    }
                                }
                            }
                        }
                        SeasonEffect.Hearts -> rising(m, t, dp) { x, y ->
                            translate(x, y) { scale(m.size * dp, m.size * dp, Offset.Zero) { drawPath(heart, m.colour, alpha = m.alpha) } }
                        }
                        SeasonEffect.Fireflies -> {
                            // Wandering slowly, glowing up and dimming.
                            val x = (m.x + 0.06f * sin(t * m.speed + m.phase)) * size.width
                            val y = ((m.phase % 1f) * 0.8f + 0.15f + 0.05f * sin(t * m.speed * 1.3f + m.phase * 2)) * size.height
                            val glow = ((sin(t * (0.6f + m.speed) + m.phase) + 1f) / 2f).let { it * it }
                            translate(x, y) {
                                scale(m.size * dp * 6f, m.size * dp * 6f, Offset.Zero) { drawCircle(glows.getValue(m.colour), 1f, Offset.Zero, alpha = glow * m.alpha) }
                            }
                            drawCircle(Color.White, m.size * dp * 0.5f, Offset(x, y), alpha = glow * m.alpha)
                        }
                        SeasonEffect.GoldLights -> twinkle(m, t) { x, y, a ->
                            translate(x * size.width, y * size.height) {
                                scale(m.size * dp * 4f, m.size * dp * 4f, Offset.Zero) { drawCircle(glows.getValue(m.colour), 1f, Offset.Zero, alpha = 0.5f * a) }
                                scale(m.size * dp * 1.6f, m.size * dp * 1.6f, Offset.Zero) { drawPath(star, m.colour, alpha = a) }
                            }
                        }
                        SeasonEffect.None -> Unit
                    }
                }
            }
        },
    )
}

/** Falls from above the top to below the bottom, swaying, then comes round again. */
private inline fun DrawScope.falling(m: Mote, t: Float, dp: Float, draw: DrawScope.(Float, Float) -> Unit) {
    val travel = size.height + 80f * dp
    val y = ((m.phase * 37f + t * m.speed * dp) % travel) - 40f * dp
    val x = m.x * size.width + sin(t * 0.7f + m.phase) * m.sway * dp
    draw(x, y)
}

/** Rises from below the bottom to above the top, swaying. */
private inline fun DrawScope.rising(m: Mote, t: Float, dp: Float, draw: DrawScope.(Float, Float) -> Unit) {
    val travel = size.height + 80f * dp
    val y = size.height + 40f * dp - ((m.phase * 37f + t * m.speed * dp) % travel)
    val x = m.x * size.width + sin(t * 0.5f + m.phase) * m.sway * dp
    draw(x, y)
}

/** Fades in and out in one place, then shows up somewhere else. */
private inline fun twinkle(m: Mote, t: Float, draw: (Float, Float, Float) -> Unit) {
    val cycle = t * m.speed + m.phase
    val round = floor(cycle / (2 * PI.toFloat()))
    val r = Random((m.phase * 1000).toInt() + round.toInt() * 31)
    val a = sin(cycle).coerceAtLeast(0f).let { it * it * it } * m.alpha
    if (a > 0.01f) draw(r.nextFloat(), r.nextFloat() * 0.92f + 0.04f, a)
}

/** A leaf (or petal), one unit long, pointing up, centred on the origin. */
private fun leafPath() = Path().apply {
    moveTo(0f, -0.5f)
    quadraticTo(0.42f, -0.15f, 0f, 0.5f)
    quadraticTo(-0.42f, -0.15f, 0f, -0.5f)
    close()
}

/** A heart one unit across, centred on the origin. */
private fun heartPath() = Path().apply {
    moveTo(0f, 0.35f)
    cubicTo(-0.55f, -0.05f, -0.4f, -0.55f, 0f, -0.25f)
    cubicTo(0.4f, -0.55f, 0.55f, -0.05f, 0f, 0.35f)
    close()
}

/** A four-pointed twinkle one unit across. */
private fun starPath() = Path().apply {
    moveTo(0f, -0.5f)
    quadraticTo(0.06f, -0.06f, 0.5f, 0f)
    quadraticTo(0.06f, 0.06f, 0f, 0.5f)
    quadraticTo(-0.06f, 0.06f, -0.5f, 0f)
    quadraticTo(-0.06f, -0.06f, 0f, -0.5f)
    close()
}

/** The holiday's glow along the bottom of the screen. */
fun Modifier.seasonGlow(colour: Color?): Modifier = if (colour == null) this else drawWithCache {
    val brush = Brush.verticalGradient(0.55f to Color.Transparent, 1f to colour, startY = 0f, endY = size.height)
    // Clear above 55% of the way down, so only the part below is drawn.
    val from = kotlin.math.floor(size.height * 0.55f)
    onDrawBehind { drawRect(brush, androidx.compose.ui.geometry.Offset(0f, from), androidx.compose.ui.geometry.Size(size.width, size.height - from)) }
}
