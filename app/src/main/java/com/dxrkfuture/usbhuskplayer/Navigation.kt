package com.dxrkfuture.usbhuskplayer

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import com.dxrkfuture.usbhuskplayer.SettingsPages.BackupSettingsScreen
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile

/**
 * Bottom content padding provided by MainScaffold so scrollable screens
 * never get clipped behind the floating MiniPlayer.
 */
val LocalBottomContentPadding = compositionLocalOf<Dp> { 16.dp }

object Routes {
    const val SETUP = "setup"
    const val MAIN = "main"
    const val LIBRARY = "library"
    const val SEARCH = "search"
    const val RECOMMENDATIONS = "recommendations"
    const val SETTINGS_GRAPH = "settings_graph"
    const val SETTINGS = "settings"
    const val SETTINGS_PLAYER = "settings/player"
    const val SETTINGS_CONTENT = "settings/content"
    const val SETTINGS_PERSONALIZATION = "settings/personalization"
    const val SETTINGS_ABOUT = "settings/about"
    const val SETTINGS_DEBUG = "settings/debug"
    const val SETTINGS_BACKUP = "settings/backup"
    const val PROCESSING_GRAPH = "processing_graph"
    const val PROCESSING = "processing"
    const val PROCESSING_AUTOEQ = "processing/autoeq"
}

enum class NavTab(val route: String, val rootRoute: String) {
    LIBRARY(Routes.LIBRARY, Routes.LIBRARY),
    SEARCH(Routes.SEARCH, Routes.SEARCH),
    RECOMMENDATIONS(Routes.RECOMMENDATIONS, Routes.RECOMMENDATIONS),
    PROCESSING(Routes.PROCESSING_GRAPH, Routes.PROCESSING),
    SETTINGS(Routes.SETTINGS_GRAPH, Routes.SETTINGS);

    companion object {
        fun fromRoute(route: String?): NavTab = when {
            route == null -> LIBRARY
            route == Routes.SEARCH -> SEARCH
            route == Routes.RECOMMENDATIONS -> RECOMMENDATIONS
            route.startsWith("processing") -> PROCESSING
            route.startsWith(Routes.SETTINGS) -> SETTINGS
            else -> LIBRARY
        }
    }
}

@Composable
fun AppNavHost(
    navController: NavHostController,
    startDestination: String,
    deviceId: String,
    onSetupComplete: () -> Unit,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit,
    modifier: Modifier = Modifier
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        enterTransition = { fadeIn(tween(180)) },
        exitTransition = { fadeOut(tween(150)) },
        popEnterTransition = { fadeIn(tween(180)) },
        popExitTransition = { fadeOut(tween(150)) }
    ) {
        composable(Routes.SETUP) {
            SetupScreen(onComplete = onSetupComplete)
        }

        navigation(
            startDestination = Routes.LIBRARY,
            route = Routes.MAIN
        ) {
            composable(Routes.LIBRARY) {
                LibraryScreen(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
            }
            composable(Routes.SEARCH) {
                SearchScreen(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
            }
            composable(Routes.RECOMMENDATIONS) {
                RecommendationsScreen(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
            }

            navigation(
                startDestination = Routes.SETTINGS,
                route = Routes.SETTINGS_GRAPH
            ) {
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        onNavigatePlayer = { navController.navigate(Routes.SETTINGS_PLAYER) },
                        onNavigateContent = { navController.navigate(Routes.SETTINGS_CONTENT) },
                        onNavigatePersonalization = { navController.navigate(Routes.SETTINGS_PERSONALIZATION) },
                        onNavigateAbout = { navController.navigate(Routes.SETTINGS_ABOUT) },
                        onNavigateDebug = { navController.navigate(Routes.SETTINGS_DEBUG) },
                        onNavigateBackup = { navController.navigate(Routes.SETTINGS_BACKUP) }
                    )
                }
                composable(
                    route = Routes.SETTINGS_PERSONALIZATION,
                    enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(200)) },
                    exitTransition = { fadeOut(tween(150)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                    popExitTransition = { slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(180)) }
                ) {
                    PersonalizationSettings(onBack = { navController.popBackStack() })
                }
                composable(
                    route = Routes.SETTINGS_PLAYER,
                    enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(200)) },
                    exitTransition = { fadeOut(tween(150)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                    popExitTransition = { slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(180)) }
                ) {
                    PlayerAudioSettings(onBack = { navController.popBackStack() })
                }
                composable(
                    route = Routes.SETTINGS_CONTENT,
                    enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(200)) },
                    exitTransition = { fadeOut(tween(150)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                    popExitTransition = { slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(180)) }
                ) {
                    ContentSettings(onBack = { navController.popBackStack() })
                }
                composable(
                    route = Routes.SETTINGS_ABOUT,
                    enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(200)) },
                    exitTransition = { fadeOut(tween(150)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                    popExitTransition = { slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(180)) }
                ) {
                    AboutPage(onBack = { navController.popBackStack() })
                }
                composable(
                    route = Routes.SETTINGS_DEBUG,
                    enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(200)) },
                    exitTransition = { fadeOut(tween(150)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                    popExitTransition = { slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(180)) }
                ) {
                    DebugSettings(onBack = { navController.popBackStack() })
                }
                composable(
                    route = Routes.SETTINGS_BACKUP,
                    enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(200)) },
                    exitTransition = { fadeOut(tween(150)) },
                    popEnterTransition = { fadeIn(tween(180)) },
                    popExitTransition = { slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(180)) }
                ) {
                    BackupSettingsScreen(onBack = { navController.popBackStack() })
                }
            }
        }

        navigation(
            startDestination = Routes.PROCESSING,
            route = Routes.PROCESSING_GRAPH
        ) {
            composable(Routes.PROCESSING) {
                ProcessingScreen(
                    onNavigateAutoEq = { navController.navigate(Routes.PROCESSING_AUTOEQ) }
                )
            }
            composable(
                route = Routes.PROCESSING_AUTOEQ,
                enterTransition = { slideInHorizontally(tween(240)) { it / 3 } + fadeIn(tween(200)) },
                exitTransition = { fadeOut(tween(150)) },
                popEnterTransition = { fadeIn(tween(180)) },
                popExitTransition = { slideOutHorizontally(tween(220)) { it / 3 } + fadeOut(tween(180)) }
            ) {
                AutoEqScreen(onBack = { navController.popBackStack() })
            }
        }
    }
}