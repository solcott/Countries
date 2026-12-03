import io.github.solcott.countries.build.Versions
import org.jetbrains.kotlin.gradle.plugin.mpp.export.SwiftExportVisibility
import org.jetbrains.kotlin.gradle.swiftexport.ExperimentalSwiftExportDsl

// The Apple entry point: the Kotlin half of the SwiftUI app, exported to Swift and linked by
// `iosApp/Countries.xcodeproj`. Named `:apple` rather than `:ios` because one export serves
// iPhone, iPad and Mac.
//
// Deliberately NOT `id("kmp-library")`, for the same reason `:web` and `:desktop` are not: that
// convention exists for libraries. It adds android, jvm, js and wasmJs targets this module has no
// use for, and it never sets up an Apple binary — which is the only thing this module exists to
// produce.
//
// Unlike `:app`, `:web` and `:desktop`, this module *does* hold wiring. Those three read a
// finished graph and mount `CountriesApp`; here there is no Compose UI to mount, so the job of
// turning `CoreGraph` into something a Swift view can observe has to live somewhere. It lives
// here, not in the Xcode project, so Swift never constructs a Kotlin object graph by hand.
plugins {
  id("formatting")
  alias(libs.plugins.kotlin.multiplatform)
  // Molecule recomposes `presenter.present()`, which is a @Composable call, so this module needs
  // the Compose compiler even though it renders nothing.
  alias(libs.plugins.kotlin.compose)
  // So createGraph<CoreGraph>() resolves, exactly as in :app, :web and :desktop. The graph itself,
  // and every contribution to it, is aggregated on :shared's compile classpath — not here.
  alias(libs.plugins.metro)
  // For `toString()` and nothing else. @Redacted rewrites the generated toString of a data class;
  // it does NOT touch equals or hashCode, so it is not what keeps the event sinks out of the
  // equality that lets `StateFlow` conflate a frame — see `EventSink` in AppleUiState.kt for that.
  alias(libs.plugins.redacted)
  id("compose.stability")
  id("detekt")
  alias(libs.plugins.dependency.sorter)
}

// Matches the `import CountriesKit` in the Swift sources. Changing it means changing both.
val frameworkName = "CountriesKit"

kotlin {
  jvmToolchain(Versions.JVM_TOOLCHAIN)

  // Swift export emits Swift directly rather than going through an Obj-C framework. It went Beta in
  // Kotlin 2.5.0, with a new DSL: `export { swift { } }` replaces `swiftExport { }`, and
  // `rootPackage` replaces `flattenPackage`.
  //
  // **Every direct `api` dependency is now exported in full**, and everything else only as far as
  // it
  // leaks into this module's public API. There is no export list any more, so what used to be an
  // opt-in is now an opt-out: `configure(…, SwiftExportVisibility.HIDDEN)` below is what keeps a
  // dependency out.
  //
  // Exporting a module in full is only safe if *nothing* in it breaks the generator — see
  // `.claude/skills/apple-app/SKILL.md` for what the generator rejects.
  export {
    @OptIn(ExperimentalSwiftExportDsl::class)
    swift {
      moduleName = frameworkName
      rootPackage = "io.github.solcott.countries.apple"

      // Without `xcodeIntegration` no `embedSwiftExportForXcode` task is registered at all, and
      // Xcode's Run Script phase fails to find it.
      xcodeIntegration {
        // `rootPackage` is what removes an entire file of Swift typealiases. Without it every
        // Kotlin
        // type is spelled `ExportedKotlinPackages.io.github.solcott.countries.model.Country` at the
        // use site, because Swift export nests exported declarations under their Kotlin package.
        configure(libs.dataresult) {
          moduleName = "CountriesDataResult"
          rootPackage = "io.github.solcott.dataresult"
        }
        configure(project(":model")) {
          moduleName = "CountriesModel"
          rootPackage = "io.github.solcott.countries.model"
        }
        configure(libs.uistate) {
          moduleName = "CountriesUiState"
          rootPackage = "io.github.solcott.uistate"
        }

        // `api` below, so it would otherwise be exported in full — and it cannot be.
        // `CountryListScreen.State.nameStartsWithText` is a Compose `TextFieldState`, and Swift
        // export emits uncompilable Swift for Compose's `Saver`. HIDDEN exports it as shallow
        // declarations: enough to type-check what leaks, nothing Swift can use. The facade in
        // `AppleUiState.kt` is what Swift sees instead.
        //
        // Circuit is kept out a different way — as `implementation`, below, with nothing of it in
        // the public API. Neither HIDDEN nor a full export works for `circuit-runtime`; see
        // SwiftNavigator for both failures.
        configure(project(":presenter"), SwiftExportVisibility.HIDDEN)
      }
    }
  }

  // No `binaries.framework`, and no XCFramework. Swift export does not produce a framework at all:
  // `embedSwiftExportForXcode` emits Swift source, builds it as a synthetic SPM package, and copies
  // a static `libCountriesKit.a` plus the .swiftmodule interfaces into $BUILT_PRODUCTS_DIR. There
  // is
  // nothing to embed, nothing to sign, and no bundle — so `binaryOption("bundleId", …)` went with
  // it.
  //
  // `linkerOpts("-lsqlite3")` went too, and its job moved to the Xcode target's OTHER_LDFLAGS. A
  // Kotlin/Native static library records no linker options, so SQLiter's _sqlite3_* symbols now
  // resolve when the app links rather than when the framework did.
  //
  // No iosX64 and no macosX64: `kmp-library` declares Apple Silicon only, and a slice the library
  // modules cannot build is a slice this cannot link.
  iosArm64()
  iosSimulatorArm64()
  macosArm64()

  sourceSets {
    // With only Apple targets on the module, commonMain *is* appleMain — the same reasoning that
    // makes commonMain the web source set in `:web`. A src/appleMain would hold everything and
    // distinguish nothing.
    commonMain.dependencies {
      api(project(":model"))
      api(project(":presenter"))
      // `api` because Swift export exports a direct `api` dependency in full, which is what these
      // two
      // need: :model's data classes and the libraries' LoadStatus are reachable through the facade,
      // and the tests construct their members.
      api(libs.dataresult)
      api(libs.uistate)

      // CoreGraph, and the repositories it vends. Not exported — Swift never sees the graph, only
      // what CountriesKit hands back.
      implementation(project(":shared"))
      // `implementation`, never `api`: an `api` dependency is exported to Swift in full, and
      // circuit-runtime's generated bridge does not compile. SwiftNavigator keeps its Navigator
      // `internal` so that nothing of Circuit's leaks into the public API either.
      implementation(libs.circuit.runtime)
      implementation(libs.circuit.runtime.screen)
      // SubPresenter, because CountryListPresenterHolder composes SearchAndFilterPresenter itself
      // — there is no SubCircuitContent here to do it. This artifact also carries `SubUi`, which
      // references Compose `Modifier`; nothing in this module names it, so it stays out of the
      // linked binary. `implementation`, so Swift export emits only what leaks into the public API
      // —
      // and nothing does.
      implementation(libs.circuitx.subcircuit)
      implementation(libs.compose.runtime)
      implementation(libs.kotlinx.coroutines.core)
      implementation(libs.molecule.runtime)
    }

    // Wired up by hand rather than by `kmp-library`, which this module deliberately does not
    // apply. Tests run on iosSimulatorArm64Test and macosArm64Test, so they need Xcode.
    commonTest.dependencies {
      implementation(kotlin("test"))
      implementation(libs.kotlinx.coroutines.test)
      implementation(libs.turbine)
    }
  }
}
