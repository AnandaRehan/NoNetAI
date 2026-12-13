package com.ehan.nonetai.ui

import androidx.compose.runtime.Composable
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.ehan.nonetai.ui.chat.ChatScreen
import com.ehan.nonetai.ui.documents.DocumentsScreen
import com.ehan.nonetai.ui.models.ModelsScreen
import com.ehan.nonetai.ui.settings.SettingsScreen

private const val ROUTE_CHAT = "chat"
private const val ROUTE_MODELS = "models"
private const val ROUTE_DOCUMENTS = "documents"
private const val ROUTE_SETTINGS = "settings"

@Composable
fun AppNavHost() {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = ROUTE_CHAT) {
        composable(ROUTE_CHAT) {
            ChatScreen(
                onOpenModels = { navController.open(ROUTE_MODELS) },
                onOpenDocuments = { navController.open(ROUTE_DOCUMENTS) },
                onOpenSettings = { navController.open(ROUTE_SETTINGS) },
            )
        }
        composable(ROUTE_MODELS) {
            ModelsScreen(onBack = navController::backToChat)
        }
        composable(ROUTE_DOCUMENTS) {
            DocumentsScreen(onBack = navController::backToChat)
        }
        composable(ROUTE_SETTINGS) {
            SettingsScreen(onBack = navController::backToChat)
        }
    }
}

/** Opens a top-level screen without stacking duplicates on fast repeated taps. */
private fun NavHostController.open(route: String) {
    navigate(route) { launchSingleTop = true }
}

/**
 * Returns to the chat screen safely.
 *
 * Tapping back twice while Navigation is still animating used to call
 * `popBackStack()` twice, which also removed the start destination and left the
 * NavHost with no content (a black screen). Ignore taps during a transition and
 * pop straight to chat so the start destination can never be removed.
 */
private fun NavHostController.backToChat() {
    if (currentDestination?.route == ROUTE_CHAT) return
    if (currentBackStackEntry?.lifecycle?.currentState != Lifecycle.State.RESUMED) return

    if (!popBackStack(ROUTE_CHAT, inclusive = false)) {
        // Defensive fallback: never leave an empty NavHost on screen.
        navigate(ROUTE_CHAT) {
            launchSingleTop = true
            popUpTo(graph.id) { inclusive = true }
        }
    }
}
