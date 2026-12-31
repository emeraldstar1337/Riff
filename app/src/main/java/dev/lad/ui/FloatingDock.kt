@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package dev.lad.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.lad.R
import dev.lad.i18n.rememberText

private fun tabMetadata(
    strings: dev.lad.i18n.TextResources
): Triple<Map<String, String>, Map<String, ImageVector>, Map<String, ImageVector>> {
    val names =
        mapOf(
            "home" to strings[R.string.home],
            "library" to strings[R.string.music],
            "playlists" to strings[R.string.collections],
            "stats" to strings[R.string.history],
        )
    val filled =
        mapOf(
            "home" to Icons.Filled.Home,
            "library" to Icons.Filled.LibraryMusic,
            "playlists" to Icons.AutoMirrored.Filled.QueueMusic,
            "stats" to Icons.Filled.Insights,
        )
    val outlined =
        mapOf(
            "home" to Icons.Outlined.Home,
            "library" to Icons.Outlined.LibraryMusic,
            "playlists" to Icons.AutoMirrored.Outlined.QueueMusic,
            "stats" to Icons.Outlined.Insights,
        )
    return Triple(names, filled, outlined)
}

@Composable
fun FloatingDock(
    tabs: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    navStyle: String = LocalLadSettings.current.navStyle,
    statsBadge: Boolean = false,
) {
    val strings = rememberText()
    val animations = LocalLadSettings.current.animations
    val (names, filledIcons, outlinedIcons) = tabMetadata(strings)
    val isDock = navStyle == "dock"

    if (isDock) {
        // M3 Expressive Floating Pill Dock: full-capsule surfaceContainerHigh with spring-animated
        // secondaryContainer active pill, filled/outlined icon transition & emphasized bold label.
        Box(
            Modifier.fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shadowElevation = 3.dp,
                tonalElevation = 0.dp,
            ) {
                Row(
                    Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    tabs.forEach { key ->
                        ExpressiveNavDestination(
                            key = key,
                            active = selected == key,
                            icon =
                                if (selected == key) filledIcons[key] ?: Icons.Filled.Home
                                else outlinedIcons[key] ?: Icons.Outlined.Home,
                            label = names[key] ?: key,
                            showBadge = key == "stats" && statsBadge && selected != key,
                            horizontal = false,
                            animations = animations,
                            onClick = { onSelect(key) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    } else {
        // Material 3 Expressive Flexible Navigation Bar (exact M3E May 2025 geometry):
        // 64dp full-width surfaceContainer bar, 56x32dp CornerFull secondaryContainer indicator
        // expanding from icon center, onSecondaryContainer filled icon, secondary bold label;
        // switches automatically to centered horizontal items on medium screens (>= 520dp).
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainer,
            tonalElevation = 0.dp,
        ) {
            BoxWithConstraints(
                Modifier.fillMaxWidth().navigationBarsPadding().height(64.dp)
            ) {
                val horizontalItems = maxWidth >= 520.dp
                Row(
                    Modifier.fillMaxSize().padding(horizontal = if (horizontalItems) 16.dp else 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        if (horizontalItems) Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)
                        else Arrangement.spacedBy(0.dp),
                ) {
                    tabs.forEach { key ->
                        val active = selected == key
                        ExpressiveNavDestination(
                            key = key,
                            active = active,
                            icon =
                                if (active) filledIcons[key] ?: Icons.Filled.Home
                                else outlinedIcons[key] ?: Icons.Outlined.Home,
                            label = names[key] ?: key,
                            showBadge = key == "stats" && statsBadge && !active,
                            horizontal = horizontalItems,
                            animations = animations,
                            onClick = { onSelect(key) },
                            modifier = if (horizontalItems) Modifier else Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpressiveNavDestination(
    key: String,
    active: Boolean,
    icon: ImageVector,
    label: String,
    showBadge: Boolean,
    horizontal: Boolean,
    animations: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = remember(key) { MutableInteractionSource() }
    val pillAlpha by
        animateFloatAsState(
            if (active) 1f else 0f,
            if (animations) MaterialTheme.motionScheme.fastEffectsSpec() else snap(),
            label = "nav pill alpha",
        )
    val pillScaleX by
        animateFloatAsState(
            if (active) 1f else 0.5f,
            if (animations) MaterialTheme.motionScheme.fastSpatialSpec() else snap(),
            label = "nav pill scale",
        )
    val iconScale by
        animateFloatAsState(
            if (active && animations) 1.06f else 1f,
            if (animations) MaterialTheme.motionScheme.fastSpatialSpec() else snap(),
            label = "nav icon scale",
        )
    val iconTint by
        animateColorAsState(
            if (active) MaterialTheme.colorScheme.onSecondaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
            if (animations) MaterialTheme.motionScheme.fastEffectsSpec() else snap(),
            label = "nav icon tint",
        )
    val labelTint by
        animateColorAsState(
            if (active) {
                if (horizontal) MaterialTheme.colorScheme.onSecondaryContainer
                else MaterialTheme.colorScheme.secondary
            } else MaterialTheme.colorScheme.onSurfaceVariant,
            if (animations) MaterialTheme.motionScheme.fastEffectsSpec() else snap(),
            label = "nav label tint",
        )

    if (horizontal) {
        val pillBg by
            animateColorAsState(
                if (active) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                if (animations) MaterialTheme.motionScheme.fastEffectsSpec() else snap(),
                label = "nav horiz pill",
            )
        Row(
            modifier
                .height(40.dp)
                .clip(CircleShape)
                .background(pillBg)
                .expressivePress(interaction, 0.95f)
                .semantics {
                    selected = active
                    role = Role.Tab
                }
                .clickable(
                    interactionSource = interaction,
                    indication = ripple(bounded = true),
                    onClick = onClick,
                )
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            NavDestinationIcon(icon, iconTint, iconScale, showBadge, sizeDp = 24)
            Text(
                label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                color = labelTint,
            )
        }
    } else {
        Column(
            modifier
                .fillMaxHeight()
                .clip(CircleShape)
                .expressivePress(interaction, 0.94f)
                .semantics {
                    selected = active
                    role = Role.Tab
                }
                .clickable(
                    interactionSource = interaction,
                    indication = ripple(bounded = true),
                    onClick = onClick,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.height(32.dp).width(56.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.width(56.dp)
                        .height(32.dp)
                        .graphicsLayer {
                            scaleX = pillScaleX
                            alpha = pillAlpha
                        }
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer)
                )
                NavDestinationIcon(icon, iconTint, iconScale, showBadge, sizeDp = 24)
            }
            Spacer(Modifier.height(3.dp))
            Text(
                label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                color = labelTint,
            )
        }
    }
}

@Composable
private fun NavDestinationIcon(
    icon: ImageVector,
    tint: Color,
    scale: Float,
    showBadge: Boolean,
    sizeDp: Int,
) {
    val mod =
        Modifier.size(sizeDp.dp).graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
    if (showBadge) {
        BadgedBox(badge = { Badge() }) { Icon(icon, null, mod, tint = tint) }
    } else {
        Icon(icon, null, mod, tint = tint)
    }
}

@Composable
internal fun AdaptiveNavRail(
    tabs: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    statsBadge: Boolean = false,
) {
    val strings = rememberText()
    val (names, filledIcons, outlinedIcons) = tabMetadata(strings)
    NavigationRail(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxHeight(),
    ) {
        Spacer(Modifier.weight(1f))
        tabs.forEach { key ->
            val active = selected == key
            val icon =
                if (active) filledIcons[key] ?: Icons.Filled.Home
                else outlinedIcons[key] ?: Icons.Outlined.Home
            val label = names[key] ?: key
            NavigationRailItem(
                selected = active,
                onClick = { onSelect(key) },
                icon = {
                    if (key == "stats" && statsBadge && !active) {
                        BadgedBox(badge = { Badge() }) {
                            Icon(icon, null, Modifier.size(24.dp))
                        }
                    } else {
                        Icon(icon, null, Modifier.size(24.dp))
                    }
                },
                label = {
                    Text(
                        label,
                        maxLines = 1,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    )
                },
                colors =
                    NavigationRailItemDefaults.colors(
                        selectedIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        selectedTextColor = MaterialTheme.colorScheme.secondary,
                        indicatorColor = MaterialTheme.colorScheme.secondaryContainer,
                        unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ),
            )
        }
        Spacer(Modifier.weight(1f))
    }
}
