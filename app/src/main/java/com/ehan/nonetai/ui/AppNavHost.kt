package com.ehan.nonetai.ui

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.ehan.nonetai.ui.chat.ChatScreen
import com.ehan.nonetai.ui.documents.DocumentsScreen
import com.ehan.nonetai.ui.models.ModelsScreen
import com.ehan.nonetai.ui.settings.SettingsScreen

@Composable
fun AppNavHost() {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = "chat") {
        composable("chat") {
            ChatScreen(
                onOpenModels = { navController.navigate("models") },
                onOpenDocuments = { navController.navigate("documents") },
                onOpenSettings = { navController.navigate("settings") },
            )
        }
        composable("models") {
            ModelsScreen(onBack = { navController.popBackStack() })
        }
        composable("documents") {
            DocumentsScreen(onBack = { navController.popBackStack() })
        }
        composable("settings") {
            SettingsScreen(onBack = { navController.popBackStack() })
        }
    }
}
