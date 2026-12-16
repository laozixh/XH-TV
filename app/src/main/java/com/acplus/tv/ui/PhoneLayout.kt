package com.acplus.tv.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.acplus.tv.ProductTraits

/**
 * PHONE-SEAM: the layout facts the phone shell needs.
 *
 * The TV UI is designed on a fixed 960x540dp canvas that MainActivity scales to the screen. The
 * phone shell keeps the system density and the real window size instead, so the few places that
 * place things by absolute dp ask this object for a phone value. Every TV constant stays exactly
 * as it is; a `standard` / `guard` build never reads anything here at runtime (the call sites
 * branch on [ProductTraits.isPhone] first).
 *
 * The phone home follows the iPad's home-screen look: fixed square icons, wide outer margins and
 * evenly distributed gutters. The base icon size follows the window's shorter side, so rotating
 * the device never resizes the icons; columns follow the width. The actual gutter is whatever
 * width is left over, so a row always spans exactly [gridMargin] to `width - gridMargin`.
 */
object PhoneLayout {
    val isPhone: Boolean get() = ProductTraits.isPhone

    /** Corner radius of a phone icon, as a fraction of its edge (the squircle convention). */
    const val iconCornerFraction = 0.225f

    /** How much of the square edge the foreground logo fills. */
    const val logoFraction = 0.60f

    /** Vertical room reserved under an icon for its name. */
    val nameRoom: Dp = 34.dp

    /**
     * Narrowest gutter allowed before [iconSize] starts shrinking a base size to fit. Real phone
     * and tablet widths never hit it; it only keeps a pathologically narrow window from
     * overflowing instead of silently drawing past the edge.
     */
    private val MinIconGap: Dp = 8.dp

    /**
     * Left and right margin. The glass plate drawn under the first row extends `PlatePadH` (26dp)
     * outwards on each side, so the margin has to stay clear of it: 32dp keeps 6dp of visual
     * inset on phones, 40dp gives tablets 14dp.
     */
    fun gridMargin(width: Dp): Dp = if (width >= 600.dp) 40.dp else 32.dp

    /** A row's app count for a window [width] wide. TVs keep the user's setting. */
    fun homeColumns(width: Dp): Int = when {
        width >= 900.dp -> 6
        width >= 600.dp -> 5
        width >= 340.dp -> 4
        else -> 3
    }

    /**
     * The base (unshrunk) square icon edge, keyed on the window's shorter side: a rotated phone
     * or tablet keeps its portrait and landscape icons the same size (`shortSide < 600`, so a
     * short landscape window is a phone, not a tablet).
     */
    private fun baseIconSize(shortSide: Dp): Dp = when {
        shortSide >= 600.dp -> 68.dp
        shortSide >= 340.dp -> 56.dp
        else -> 52.dp
    }

    /**
     * Square icon edge. The base size from [baseIconSize] is used unless the window is too narrow
     * to keep at least [MinIconGap] between icons, in which case it shrinks to fit.
     */
    fun iconSize(width: Dp, height: Dp, columns: Int): Dp {
        val base = baseIconSize(minOf(width, height))
        if (columns <= 0) return base
        val available = width - gridMargin(width) * 2 - MinIconGap * (columns - 1)
        return minOf(base, (available / columns).coerceAtLeast(0.dp))
    }

    /** Evenly distributed gutter between icons; together with [iconSize] it fills the row. */
    fun iconGap(width: Dp, height: Dp, columns: Int): Dp {
        if (columns <= 1) return 0.dp
        val leftover = width - gridMargin(width) * 2 - iconSize(width, height, columns) * columns
        return (leftover / (columns - 1)).coerceAtLeast(0.dp)
    }

    /**
     * PHONE-SEAM: the dock plate's distance from the window's bottom edge. A short landscape
     * window has no navigation bar under it (the system keys sit on a side) and little height to
     * spare, so its dock tucks closer to the edge than the portrait one above the bar.
     */
    fun dockMarginBottom(width: Dp, height: Dp): Dp = if (width > height && height < 540.dp) 18.dp else 30.dp

    /**
     * PHONE-SEAM: the large clock's scale on a short landscape window. The reference clock is
     * taller than the space a landscape phone has above its one-row dock; at this scale the
     * weather line clears the plate. TV and portrait windows keep 1.0.
     */
    const val shortLandscapeClockScale = 0.8f

    /**
     * PHONE-SEAM: the large clock's scale on a portrait phone. At the reference 104sp the time
     * is about 242dp wide; the 80dp member face anchored 16dp after it then ends flush with a
     * 360dp window's right edge (owner report, 2026-12-09), clamping part of the face off screen.
     * 0.9 keeps the face fully visible with a 16dp outer margin at that width. Tablets keep 1.0.
     */
    const val portraitClockScale = 0.9f

    /** Air between one icon row and the next, on top of [nameRoom]. */
    fun rowGap(width: Dp): Dp = if (width >= 600.dp) 32.dp else 24.dp

    /**
     * PHONE-SEAM: the gutter between icons inside the folder popup's card. The home gutter fills
     * the window; the card is narrower and keeps the home icon size and column count, so its
     * gutter is whatever [contentWidth] leaves over (never negative).
     */
    fun folderGap(contentWidth: Dp, tile: Dp, columns: Int): Dp {
        if (columns <= 1) return 0.dp
        return ((contentWidth - tile * columns) / (columns - 1)).coerceAtLeast(0.dp)
    }

    /** Distance from one row's icon top to the next row's icon top. */
    fun rowPitch(tile: Dp, width: Dp): Dp = tile + nameRoom + rowGap(width)

    /** Phone overlay sheets keep this much air between the sheet and the screen edge. */
    val sheetMargin: Dp = 10.dp

    /** Air between a centered modal card and the window edges, wider than a sheet's margin. */
    val overlayMargin: Dp = 24.dp

    /** The widest a centered modal card grows; narrower windows keep [overlayMargin] instead. */
    val dialogMaxWidth: Dp = 560.dp

    /** Share of the window height a modal card may take before its body scrolls. */
    const val overlayMaxHeightFraction = 0.88f

    /** Top room inside a modal card for the 40dp close button in its top-right corner. */
    val overlayTitleRoom: Dp = 50.dp

    /**
     * How far outside a tile's drop area a fingertip may land and still count as being on it.
     * The gutters between phone icons stay wider than twice this, so a release between two
     * icons is still a move rather than a folder.
     */
    val mergeSlop: Dp = 4.dp

    /**
     * PHONE-SEAM: the scale the picked-up icon is drawn at ([HomeScreen]'s tile and the folder
     * drag's ghost both read it). A fingertip aims the icon it sees, so the Home fold judges
     * overlap at this size rather than on the 1.0 tile the slots are laid out from.
     */
    const val dragLiftScale = 1.08f

    /**
     * PHONE-SEAM: how much of the target icon the lifted icon must cover for the drag to aim at
     * it and arm a fold. A phone Home drag holds every other tile in its slot for the whole
     * gesture (owner report, 2026-12-06, matching the reference launcher's recording), so the
     * target never slides away and the aim is judged on the tile exactly as displayed.
     *
     * Half is the owner's vivo rule (2026-12-06) and is the rule for a drag out of a folder and
     * for the lock desktop. The Home drag judges the drawn icon instead
     * ([homeMergeEntryFraction]) because the drawn icon is what the fingertip aims. Releasing
     * anywhere on a tile's cell (icon and name) used to group the two, which made dragging an
     * app out of a folder fold it into a neighbour by accident (owner report, 2026-12-05), so
     * the name under the icon, the gutters and the row gaps stay outside this band.
     */
    const val mergeOverlapFraction = 0.5f

    /**
     * PHONE-SEAM: how much of the target icon the drawn lifted icon must cover to arm a Home
     * fold at once. 0.45, not 0.5: the drawn icon is [dragLiftScale] larger, and an owner
     * aiming "onto the app" landed at 0.4996 of the drawn icon — a hair under half — so a
     * rounded thumb on the icon's edge must still arm (owner report, 2026-12-06, "合并能成功，
     * 但是操作很困难"). The owner's 0.4996 landing clears this by about 3dp of icon travel;
     * [homeMergeHoverFraction] catches the rest.
     */
    const val homeMergeEntryFraction = 0.45f

    /**
     * PHONE-SEAM: the lower aim that still arms a Home fold once the drawn icon has rested on
     * the tile for [mergeHoverMillis]. It sits above the drawn overlap at the centre of every
     * phone gutter — the narrowest, a 340dp-wide four-column window's 17.3dp gutter, puts the
     * drawn icon at about 0.385 of the target there — so a release aimed into the gap stays a
     * move; the hover only catches a fingertip that stopped a little short of the instant aim
     * and held still.
     */
    const val homeMergeHoverFraction = 0.42f

    /**
     * PHONE-SEAM: how much of the armed target's icon the drawn icon must keep covering to stay
     * armed. Entering a fold needs [homeMergeEntryFraction] (0.45) or the hover (0.42), but once
     * armed the icon may drift down to this share without the fold flickering off; below it the
     * fold disarms, so a release in a gutter is still a move. It stays above the drawn
     * gutter-centre overlap on every phone width (see [homeMergeHoverFraction]).
     */
    const val homeMergeReleaseFraction = 0.40f

    /**
     * PHONE-SEAM: how long the drawn icon may rest on a tile at [homeMergeHoverFraction] before
     * a fold arms. Long enough that a release in the gutter never holds that long (a move lets
     * go as the hole appears), short enough that aiming onto an app does not feel delayed; the
     * owner's own merge holds ran past a second.
     */
    const val mergeHoverMillis = 180L

    /** PHONE-SEAM: fingertip drift that still counts as resting on a tile for [mergeHoverMillis]. */
    val mergeHoverSlop: Dp = 8.dp

    /**
     * PHONE-SEAM: the share of [target]'s icon rectangle covered by [moving]'s, both anchored at
     * their top-left corners (content px). With [movingScale] the moving icon is drawn that much
     * larger, still about the same centre (as AppTile's pick-up zoom does): 1.0 is on top, 0.0
     * is clear of it.
     */
    fun iconOverlapFraction(
        moving: Offset,
        target: Offset,
        tileW: Float,
        tileH: Float,
        movingScale: Float = 1f,
    ): Float {
        if (tileW <= 0f || tileH <= 0f) return 0f
        val growW = tileW * (movingScale - 1f) / 2f
        val growH = tileH * (movingScale - 1f) / 2f
        val overlapW = (tileW + growW - kotlin.math.abs(moving.x - target.x)).coerceIn(0f, tileW)
        val overlapH = (tileH + growH - kotlin.math.abs(moving.y - target.y)).coerceIn(0f, tileH)
        return overlapW * overlapH / (tileW * tileH)
    }

    /**
     * Whether a finger at [point] is on the tile whose top-left corner is [slot] (both in content
     * px): its icon and the name under it, one unit as in AOSP Launcher3 (the item view spans the
     * whole cell). The return-to-folder checks use it — an app dragged back over its own folder
     * tile, under the finger or the lifted icon, goes home rather than next to it. Folding two
     * icons into a folder is judged by icon overlap instead ([iconOverlapFraction]).
     */
    fun fingerOnTile(point: Offset, slot: Offset, tileWidth: Float, tileHeight: Float, slopPx: Float): Boolean =
        point.x >= slot.x - slopPx && point.x <= slot.x + tileWidth + slopPx &&
            point.y >= slot.y - slopPx && point.y <= slot.y + tileHeight + slopPx
}

/**
 * The phone window's size in dp. The TV UI uses its 960x540 canvas instead; call this only when
 * [ProductTraits.isPhone] is true.
 */
@Composable
fun phoneWindowSize(): Pair<Dp, Dp> {
    val configuration = LocalConfiguration.current
    return configuration.screenWidthDp.dp to configuration.screenHeightDp.dp
}

/**
 * PHONE-SEAM: a rotated phone or tablet window is wide enough for the TV face geometry, so a
 * screen that already fits side by side on a TV keeps that geometry instead of stacking into a
 * portrait column. The TV build never calls this: its layouts are already the reference.
 */
@Composable
fun phoneIsWide(): Boolean {
    if (!ProductTraits.isPhone) return false
    val (width, height) = phoneWindowSize()
    return width > height && width >= 600.dp
}

/**
 * PHONE-SEAM: a landscape phone window is wide but short. The TV exam geometry stacks every
 * answer in one scrollable column, which needs ~250dp for four answers and ~376dp for six —
 * more than these windows have. The quiz page wraps its answer list into a grid when this is
 * true. Tablets keep the TV geometry even when rotated, because their landscape height starts
 * where a phone's ends, so the check is the real window height, not just the orientation.
 */
@Composable
fun phoneShortLandscape(): Boolean {
    if (!ProductTraits.isPhone) return false
    val (width, height) = phoneWindowSize()
    return width > height && height < 540.dp
}

/**
 * PHONE-SEAM: the tablet share of the phone shell. A tablet keeps the TV exam geometry when
 * rotated — its landscape height leaves room for the full-height figure — while a phone's
 * short landscape window takes the compact grid instead. Keyed on the shorter side so both
 * orientations agree; a phone (775x411dp landscape) stays below the line, a tablet
 * (1152x720dp) above it. The TV build never calls this.
 */
@Composable
fun phoneIsTablet(): Boolean {
    if (!ProductTraits.isPhone) return false
    val (width, height) = phoneWindowSize()
    return minOf(width, height) >= 600.dp
}

/**
 * PHONE-SEAM: the large clock's scale for the window in front (see `ShelfClock`). The phone
 * home and the child lock desktop both draw the same clock and the same member face beside it,
 * so they read this one function: a short landscape phone keeps
 * [PhoneLayout.shortLandscapeClockScale], a portrait phone takes
 * [PhoneLayout.portraitClockScale] so the face stays clear of the screen edge, and TV / tablets
 * keep the reference size.
 */
@Composable
fun phoneClockScale(): Float = when {
    !ProductTraits.isPhone -> 1f
    phoneShortLandscape() -> PhoneLayout.shortLandscapeClockScale
    phoneIsTablet() -> 1f
    else -> PhoneLayout.portraitClockScale
}

/**
 * The tallest a phone panel may get once [reserved] is kept for the chrome around it (the
 * window's own margins and the panel's padding). A short landscape window scrolls instead of
 * drawing past the bottom edge; the floor keeps the panel usable on very small screens.
 */
@Composable
fun phoneContentMaxHeight(reserved: Dp): Dp =
    (phoneWindowSize().second - reserved).coerceAtLeast(240.dp)