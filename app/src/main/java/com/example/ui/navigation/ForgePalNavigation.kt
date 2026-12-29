package com.example.ui.navigation

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import com.chumpautomation.forgepal.theforge.faq.ForgeFaqEntryPoint
import com.chumpautomation.forgepal.theforge.ui.TheForgeEntryPoint
import com.example.R
import kotlinx.serialization.Serializable

const val ROUTE_THE_FORGE: String = TheForgeEntryPoint.ROUTE
const val ROUTE_FORGE_FAQ: String = ForgeFaqEntryPoint.ROUTE

sealed interface ForgePalRoute {
    @Serializable
    data object Chat : ForgePalRoute

    @Serializable
    data object Models : ForgePalRoute

    @Serializable
    data object Personas : ForgePalRoute

    @Serializable
    data object Settings : ForgePalRoute

    @Serializable
    data object Providers : ForgePalRoute

    @Serializable
    data object VoiceApi : ForgePalRoute

    @Serializable
    data object Audit : ForgePalRoute

    @Serializable
    data object ToolBindings : ForgePalRoute
}

enum class ForgePalTopLevelTab(
    val route: ForgePalRoute,
    @StringRes val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
) {
    CHAT(
        route = ForgePalRoute.Chat,
        labelRes = R.string.nav_chat,
        selectedIcon = Icons.AutoMirrored.Filled.Chat,
        unselectedIcon = Icons.AutoMirrored.Outlined.Chat,
        testTag = "nav_tab_chat",
    ),
    MODELS(
        route = ForgePalRoute.Models,
        labelRes = R.string.nav_models,
        selectedIcon = Icons.Filled.Memory,
        unselectedIcon = Icons.Outlined.Memory,
        testTag = "nav_tab_models",
    ),
    PERSONAS(
        route = ForgePalRoute.Personas,
        labelRes = R.string.nav_personas,
        selectedIcon = Icons.Filled.Psychology,
        unselectedIcon = Icons.Outlined.Psychology,
        testTag = "nav_tab_personas",
    ),
    SETTINGS(
        route = ForgePalRoute.Settings,
        labelRes = R.string.nav_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
        testTag = "nav_tab_settings",
    ),
}
