package io.github.solcott.countries.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.application
import androidx.compose.ui.window.v2.Window
import androidx.compose.ui.window.v2.WindowBoundsProvider
import androidx.compose.ui.window.v2.WindowPositionProvider
import androidx.compose.ui.window.v2.WindowSizeProvider
import androidx.compose.ui.window.v2.rememberWindowState
import com.slack.circuit.backstack.rememberSaveableBackStack
import dev.zacsweers.metro.createGraph
import io.github.solcott.countries.presenter.CountryListScreen
import io.github.solcott.countries.shared.compose.ComposeGraph
import io.github.solcott.countries.ui.CountriesApp
import io.github.solcott.countries.ui.LocalFlagFontFamily
import io.github.solcott.countries.ui.theme.DesktopSkin
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

/**
 * `:ui` generates its `Res` class privately, so the window title cannot come from `strings.xml`.
 */
private const val WINDOW_TITLE = "Countries"

private val INITIAL_SIZE = DpSize(1100.dp, 800.dp)

/** Narrower or shorter than this and the list rows start truncating. */
private val MINIMUM_SIZE = DpSize(480.dp, 600.dp)

/**
 * True only inside the training run that `packageReleaseDistributionForCurrentOS` makes for the AOT
 * cache (see `buildTypes.release` in build.gradle.kts). The Compose plugin launches the packaged
 * app with this property and waits for it to exit, recording every class it loads — and a desktop
 * window never exits on its own, so without [AOT_TRAINING_RUN_LENGTH] the package task hangs.
 */
private val isAotTrainingRun = System.getProperty("compose.aot.training-run") == "true"

/**
 * Long enough to build the graph, compose the first frame and settle the first country query, which
 * is the startup path the cache is for. Anything after that is not startup.
 */
private val AOT_TRAINING_RUN_LENGTH = 15.seconds

/**
 * The desktop entry point, and the jvm counterpart to `:app`'s `MainActivity` and `:web`'s
 * `main()`. All three do the same two things: read the registries out of [ComposeGraph], and hand
 * them to `CountriesApp`.
 *
 * The backstack is hoisted for the same reason `:web` hoists it — something outside `CountriesApp`
 * needs to drive it. There it is `window.history`; here it is the keyboard, which also drives the
 * list-pane collapse.
 */
fun main() {
  // Order matters, and nothing enforces it: `apple.awt.application.name` is read once when AWT
  // starts, and [applyTaskbarIcon] is the thing that starts it.
  applyApplicationName()
  applyTaskbarIcon()
  startApplication()
}

/**
 * Names the app for macOS.
 *
 * Without it the menu bar reads `MainKt`. A JVM launched outside an app bundle has no identity of
 * its own — LaunchServices registers this process as `net.java.openjdk.java` with the `java` binary
 * as its bundle path — so the main class name is the best macOS can do, and it is the same reason
 * the dock icon needed [applyTaskbarIcon]. Ignored off macOS.
 *
 * The packaged build does not rely on this: jpackage writes a real bundle whose `Info.plist` names
 * it.
 */
private fun applyApplicationName() {
  System.setProperty("apple.awt.application.name", WINDOW_TITLE)
}

// `androidx.compose.ui.window.v2`, new in Compose Multiplatform 1.12, and worth the opt-in for one
// reason: `minSize` is a parameter of [Window], so the window's floor is declared alongside its
// initial size instead of being reached through AWT in a LaunchedEffect after the fact. The v1
// WindowState could not express a minimum at all.
//
// The API's own KDoc warns it "may be moved to `androidx.compose.ui.window` before stabilization",
// so expect the imports above to churn once. Only this file is affected. It already churns between
// releases: 1.13 renamed `WindowPositionProvider.CenteredOnScreen` to `CenteredInScreenBounds`.
@OptIn(ExperimentalComposeUiApi::class)
private fun startApplication() = application {
  val graph = remember { createGraph<ComposeGraph>() }
  ExitAfterAotTrainingRun()
  // Hoisted out of CountriesApp so Window's onKeyEvent below can pop it, which is also why the
  // saver has to be named: built here, the stack is outside the CircuitCompositionLocals that
  // CountriesApp mounts, so LocalCircuitSaver is not in scope yet.
  val backStack =
    rememberSaveableBackStack(root = CountryListScreen, circuitSaver = graph.circuitSaver)
  var listCollapsed by rememberSaveable { mutableStateOf(false) }
  val windowState =
    rememberWindowState(
      initialBoundsProvider =
        WindowBoundsProvider(
          sizeProvider = WindowSizeProvider.Fixed(INITIAL_SIZE),
          positionProvider = WindowPositionProvider.CenteredInScreenBounds,
        ),
    )

  Window(
    onCloseRequest = ::exitApplication,
    state = windowState,
    title = WINDOW_TITLE,
    icon = appIcon,
    minSize = MINIMUM_SIZE,
    // Returning true consumes the event; false lets it reach the focused composable — which is why
    // each branch has to be tried in turn rather than combined.
    onKeyEvent = { event ->
      when {
        isBackShortcut(
          key = event.key,
          type = event.type,
          isMetaPressed = event.isMetaPressed,
          isAltPressed = event.isAltPressed,
          canPop = backStack.size > 1,
        ) -> {
          backStack.pop()
          true
        }
        isToggleListShortcut(
          key = event.key,
          type = event.type,
          isMetaPressed = event.isMetaPressed,
          isCtrlPressed = event.isCtrlPressed,
        ) -> {
          listCollapsed = !listCollapsed
          true
        }
        else -> false
      }
    },
  ) {
    // onRootPop is left at its default no-op: on desktop the window's close button is how you
    // leave, and popping past the list should not quit the app out from under the user.
    CompositionLocalProvider(LocalFlagFontFamily provides flagFontFamily) {
      // The one line that makes this a desktop app rather than an Android app in a window. Every
      // number behind it lives in `:ui`, so it is previewable there — see `AppSkin`.
      CountriesApp(
        circuit = graph.circuit,
        subCircuit = graph.subCircuit,
        listCollapsed = listCollapsed,
        onListCollapsedChange = { listCollapsed = it },
        skin = DesktopSkin,
        backStack = backStack,
      )
    }
  }
}

/**
 * Quits after [AOT_TRAINING_RUN_LENGTH] inside the AOT training run, and does nothing otherwise.
 */
@Composable
private fun ApplicationScope.ExitAfterAotTrainingRun() {
  if (!isAotTrainingRun) return
  LaunchedEffect(Unit) {
    delay(AOT_TRAINING_RUN_LENGTH)
    exitApplication()
  }
}
