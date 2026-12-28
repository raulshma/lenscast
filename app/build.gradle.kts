plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

val installWebDeps by tasks.registering(Exec::class) {
    description = "Installs web UI npm dependencies if needed"
    group = "build"

    workingDir = file("${rootProject.projectDir}/web")
    // npm ci installs exactly the lockfile — the determinism F-Droid's
    // build-from-source recipe needs (and local rebuilds benefit too).
    val npmCommand = if (org.gradle.internal.os.OperatingSystem.current().isWindows) {
        listOf("cmd", "/c", "npm", "ci", "--no-fund", "--no-audit")
    } else {
        listOf("npm", "ci", "--no-fund", "--no-audit")
    }
    commandLine(npmCommand)

    inputs.file(file("${rootProject.projectDir}/web/package.json"))
    inputs.file(file("${rootProject.projectDir}/web/package-lock.json"))
    outputs.dir(file("${rootProject.projectDir}/web/node_modules"))
}

/**
 * Registers one `npm run <script>` Exec task for the web UI, sharing the
 * Windows cmd shim, the caching inputs, and the exit-code failure ladder.
 */
fun Project.npmScriptTask(
    name: String,
    script: String,
    description: String,
    dependsOnTask: TaskProvider<*>,
    failureHeading: String,
    failureCommand: String,
    failureFooter: String,
    /**
     * The stamp written after a successful run; with no declared output the
     * task can never be UP-TO-DATE and re-runs the (multi-second) npm
     * script on every Gradle invocation that reaches preBuild. The stamp
     * lives in the build dir, so `clean` (or wiping node_modules via
     * [installWebDeps]'s inputs) reruns honestly, and a failed run never
     * leaves one behind (deleted up front, written only past the exit-code
     * gate).
     */
    stampFile: File? = null,
    configureCache: Exec.() -> Unit,
): TaskProvider<Exec> = tasks.register(name, Exec::class) {
    this.description = description
    group = "build"

    dependsOn(dependsOnTask)

    workingDir = file("${rootProject.projectDir}/web")
    if (org.gradle.internal.os.OperatingSystem.current().isWindows) {
        commandLine("cmd", "/c", "npm", "run", script)
    } else {
        commandLine("npm", "run", script)
    }

    if (stampFile != null) {
        outputs.file(stampFile)
        doFirst { stampFile.delete() }
    }

    configureCache()

    isIgnoreExitValue = true

    doLast {
        val result = executionResult.get()
        if (result.exitValue != 0) {
            throw GradleException(
                """
                |$failureHeading (exit code ${result.exitValue}).
                |Make sure Node.js and npm are installed, then run:
                |  cd web && $failureCommand
                |$failureFooter
                """.trimMargin()
            )
        }
        stampFile?.apply { parentFile.mkdirs(); writeText("ok") }
    }
}

val checkWebUiTypes = npmScriptTask(
    name = "checkWebUiTypes",
    script = "typecheck",
    description = "Type-checks the web UI TypeScript (tsc --noEmit); fails the build on error",
    dependsOnTask = installWebDeps,
    failureHeading = "Web UI typecheck failed",
    failureCommand = "npm run typecheck",
    failureFooter = "and fix the reported type errors before rebuilding.",
    stampFile = layout.buildDirectory.file("webui-stamps/typecheck").get().asFile,
) {
    val webSrc = file("${rootProject.projectDir}/web/src")
    val webContract = file("${rootProject.projectDir}/web/contract")
    val webTsConfig = file("${rootProject.projectDir}/web/tsconfig.json")
    inputs.dir(webSrc)
    inputs.dir(webContract)
    inputs.file(webTsConfig)
    inputs.file(file("${rootProject.projectDir}/web/package.json"))
    // package-lock.json too: a lockfile-only dep bump reruns installWebDeps
    // (npm ci) but must also invalidate this stamp, or the typecheck result
    // is reported UP-TO-DATE against dependencies it never ran against.
    inputs.file(file("${rootProject.projectDir}/web/package-lock.json"))
}

val testWebUi = npmScriptTask(
    name = "testWebUi",
    script = "test",
    description = "Runs the web UI vitest suite (DTO contract fixtures + logic); fails the build on error",
    dependsOnTask = checkWebUiTypes,
    failureHeading = "Web UI tests failed",
    failureCommand = "npm run test",
    failureFooter = "and fix the reported failures before rebuilding.",
    stampFile = layout.buildDirectory.file("webui-stamps/test").get().asFile,
) {
    val webSrc = file("${rootProject.projectDir}/web/src")
    val webContract = file("${rootProject.projectDir}/web/contract")
    val webVitest = file("${rootProject.projectDir}/web/vitest.config.ts")
    val webTsConfig = file("${rootProject.projectDir}/web/tsconfig.json")
    inputs.dir(webSrc)
    inputs.dir(webContract)
    inputs.file(webVitest)
    inputs.file(webTsConfig)
    inputs.file(file("${rootProject.projectDir}/web/package.json"))
    // package-lock.json too (see checkWebUiTypes): a lockfile-only dep bump
    // must re-run the suite, not leave the test stamp UP-TO-DATE.
    inputs.file(file("${rootProject.projectDir}/web/package-lock.json"))
}

val buildWebUi = npmScriptTask(
    name = "buildWebUi",
    script = "build",
    description = "Builds the SolidJS web UI into Android assets",
    dependsOnTask = testWebUi,
    failureHeading = "Web UI build failed",
    failureCommand = "npm install && npm run build",
    failureFooter = "Then rebuild the Android project.",
) {
    val webSrc = file("${rootProject.projectDir}/web/src")
    val webContract = file("${rootProject.projectDir}/web/contract")
    val webPkg = file("${rootProject.projectDir}/web/package.json")
    val webPackageLock = file("${rootProject.projectDir}/web/package-lock.json")
    val webVite = file("${rootProject.projectDir}/web/vite.config.ts")
    val webIndexHtml = file("${rootProject.projectDir}/web/index.html")
    val webPublic = file("${rootProject.projectDir}/web/public")
    val webTsConfig = file("${rootProject.projectDir}/web/tsconfig.json")
    inputs.dir(webSrc)
    // Runtime code imports contract JSON (lib/automation.ts,
    // lib/motionSuggestion.ts), so web/contract is a build input like it
    // already is for checkWebUiTypes/testWebUi — without it a fixture-only
    // change ships a stale bundle. With web/src, index.html and public/
    // that is Vite's real input set (plus package.json / package-lock.json /
    // vite.config.ts above — the lockfile so a lockfile-only dep bump, which
    // reruns installWebDeps' npm ci, cannot leave the bundle UP-TO-DATE):
    // tailwind.config.js is deliberately not an input — Tailwind
    // v4 is CSS-only here (`@import "tailwindcss"` + `@plugin` in
    // web/src/App.css, no `@config`), so the file is never consumed.
    inputs.dir(webContract)
    inputs.file(webPkg)
    inputs.file(webPackageLock)
    inputs.file(webVite)
    inputs.file(webIndexHtml)
    inputs.file(webTsConfig)
    inputs.dir(webPublic)
    outputs.dir(file("src/main/assets/webui"))
}

android {
    namespace = "com.raulshma.lenscast"
    compileSdk = 37

    // Only arm64 guarantees NEON. Other ABIs use the Kotlin rotation path.
    if ((project.findProperty("abiFilter") ?: "arm64-v8a") == "arm64-v8a") {
        ndkVersion = "27.0.12077973"
        externalNativeBuild.ndkBuild.path = file("src/main/jni/Android.mk")
        defaultConfig.externalNativeBuild.ndkBuild.abiFilters += "arm64-v8a"
    }

    signingConfigs {
        create("release") {
            val keystorePath = rootProject.file("lenscast-release.jks")
            val keystoreExists = keystorePath.exists()
            storeFile = if (keystoreExists) keystorePath else null
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = System.getenv("KEY_ALIAS")
            keyPassword = System.getenv("KEY_PASSWORD")
        }
    }

    defaultConfig {
        applicationId = "com.raulshma.lenscast"
        // 23 kept deliberately: MediaPipe Tasks Vision (the ML gate's 16 KB
        // -aligned detector) declares minSdk 24, so the manifest gate is
        // overridden (see AndroidManifest.xml) and the engine version-gates
        // the library — Android 6 runs the whole app minus the ML gate.
        minSdk = 23
        targetSdk = 36
        // Advance the x86_64 literal by 100 per stable release, starting
        // from 2063 (0.2.6). The workflows allocate 32 three-ABI betas
        // between stable releases. The updater compares versionName.
        //
        // CI passes the full code explicitly via -PversionCode together
        // with -PabiFilter. Without -PversionCode the code is derived from
        // -PabiFilter — which is how the F-Droid recipe builds, so the
        // recipe pins no version in gradleprops (pinning there would break
        // fdroidserver's auto-update). Literal-first so checkupdates'
        // parser (reads `versionCode = <int>` from this file) keeps
        // working; the literal is the x86_64 default (highest abiIndex =
        // the code checkupdates expects as "current"), and prop-less local
        // builds (all three ABIs) use it as-is.
        versionCode = 2163
        val propVersionCode = project.findProperty("versionCode")?.toString()?.toInt()
        val abiOffset = when (project.findProperty("abiFilter")) {
            "armeabi-v7a" -> 2
            "arm64-v8a" -> 1
            // x86_64 and prop-less local builds keep the literal above.
            else -> 0
        }
        versionCode = propVersionCode ?: (checkNotNull(versionCode) - abiOffset)
        // Literal-first for the same reason: fdroidserver's checkupdates
        // parser reads `versionName = <literal>` from this file.
        versionName = "0.2.7"
        project.findProperty("versionName")?.let { versionName = it as String }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Without -PabiFilter a plain local build packages all three ABIs;
        // release builds (CI and the F-Droid recipe) restrict to one ABI per
        // invocation. x86 (32-bit) stays excluded: no real device ships it.
        val abiFilter = project.findProperty("abiFilter") as String?
        ndk {
            abiFilters += abiFilter?.let { listOf(it) }
                ?: listOf("armeabi-v7a", "arm64-v8a", "x86_64")
        }
    }

    // The `fdroid` flavor ships without the self-updater: F-Droid policy
    // forbids both side-loading channels (REQUEST_INSTALL_PACKAGES) and
    // app-managed updates. The `play`/`ci` default flavor keeps it.
    flavorDimensions += "store"
    productFlavors {
        create("store") {
            dimension = "store"
            buildConfigField("boolean", "SELF_UPDATE", "true")
        }
        create("fdroid") {
            dimension = "store"
            buildConfigField("boolean", "SELF_UPDATE", "false")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // Deliberately ONE line: fdroidserver's remove_signing_keys()
            // patches this file, deleting the signingConfigs block above and
            // every `signingConfig = ...` line. Patched builds then have no
            // signing config (unsigned; fdroid re-signs) and this expression
            // never evaluates. Unpatched, it picks the release keystore when
            // the env vars are set, else the debug key.
            signingConfig = signingConfigs.findByName("release")?.takeIf { s -> s.storeFile != null && !s.storePassword.isNullOrEmpty() && !s.keyAlias.isNullOrEmpty() && !s.keyPassword.isNullOrEmpty() } ?: signingConfigs.findByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }

    // AGP embeds a Play-oriented dependency manifest in the APK signing
    // block ("Dependency metadata"); F-Droid's scanner rejects it.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    testOptions {
        unitTests {
            // Plain-JVM unit tests hit android.util.Log in the streaming
            // monitors; return defaults instead of throwing "not mocked".
            isReturnDefaultValues = true
            // Robolectric tests (automation receiver manifest-gate suite)
            // read the merged manifest and resources.
            isIncludeAndroidResources = true
        }
    }

    lint {
        // CI runs `:app:lintStoreDebug` with this checked-in baseline: the
        // findings the tree already carries stay absorbed in the baseline and
        // any NEW finding (error or warning) fails the build. When touching
        // new code, regenerate with `./gradlew :app:updateLintBaseline` and
        // commit the refreshed file alongside the change.
        baseline = file("lint-baseline.xml")
        abortOnError = true
    }
}

// Tests read companion contract fixtures via fixtureFile()
// (contracttest/ContractFixtures.kt → web/contract, outside this module)
// and SettingsDtosTest's fixtureText (the companion fixtures dir under
// src/test/java). Neither is a test resource/classpath input, so without
// declaring them a fixture-only edit leaves :app:test*UnitTest UP-TO-DATE
// locally / a cache hit in CI. (Motion .lcmf and hls fixtures under
// src/test/resources are already covered via the test classpath.)
tasks.withType<Test>().configureEach {
    inputs.dir(file("${rootProject.projectDir}/web/contract"))
    inputs.dir(file("src/test/java/com/raulshma/lenscast/companion/client/dto/fixtures"))
}

tasks.matching {
    it.name.startsWith("merge") && it.name.endsWith("Assets")
}.configureEach {
    dependsOn(buildWebUi)
}

tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(buildWebUi)
}

// ── Motion replay harness ──
// The harness lives with the unit tests (capture/motion/MotionReplayCli.kt)
// and runs on their compiled classes; these tasks put it on a command line.
// The committed fixtures are also checked by MotionFixtureReplayTest, so
// `check` needs none of these. See docs/motion-detection.md.

val motionReplayClasses =
    layout.buildDirectory.dir("intermediates/built_in_kotlinc/storeDebugUnitTest/compileStoreDebugUnitTestKotlin/classes")
val motionFixtureDirectory = layout.projectDirectory.dir("src/test/resources/motion")

// The unit-test task's own classpath: it carries the app's classes with the
// artifact attributes AGP selects for, where the bare configuration has none.
// Looked up when a task runs — AGP registers the test task after this script.
val motionReplayClasspath: FileCollection = files(
    motionReplayClasses,
    provider { tasks.named<Test>("testStoreDebugUnitTest").get().classpath },
)

fun Project.motionReplay(name: String, description: String, arguments: () -> List<String>): TaskProvider<JavaExec> =
    tasks.register<JavaExec>(name) {
        group = "verification"
        this.description = description
        dependsOn("compileStoreDebugUnitTestKotlin")
        classpath = motionReplayClasspath
        mainClass = "com.raulshma.lenscast.capture.motion.MotionReplayCliKt"
        // A relative path on the command line is against the repository root,
        // whatever directory the daemon happens to run in.
        workingDir = rootProject.projectDir
        // Read when a task runs: -P values are not there at configuration.
        doFirst { args = arguments() }
    }

fun Project.requiredProperty(name: String): String =
    (findProperty(name) as String?)?.takeIf { it.isNotBlank() } ?: throw GradleException("Pass -$name=<value>")

motionReplay("replayMotionFixtures", "Replays every committed motion fixture through the detector, against its sidecar: [-Pdir=<directory>] [-Preport]") {
    listOfNotNull("fixtures", (findProperty("dir") as String?) ?: motionFixtureDirectory.asFile.absolutePath, if (hasProperty("report")) "--report" else null)
}

motionReplay("replayMotionCapture", "Replays a motion capture through the detector: -PmotionCapture=<file.lcmo> [-Psensitivity=0..1]") {
    listOfNotNull("replay", requiredProperty("motionCapture"), findProperty("sensitivity") as String?)
}

motionReplay(
    "deriveMotionFixture",
    "Cuts a device capture down to the grids of a stretch of it, as a fixture: " +
        "-PmotionCapture=<file.lcmo> -Pfixture=<file.lcmf> [-Pfrom=SEC] [-Pto=SEC]",
) {
    buildList {
        addAll(listOf("derive", requiredProperty("motionCapture"), requiredProperty("fixture")))
        for (flag in listOf("from", "to")) {
            (findProperty(flag) as String?)?.let { add("--$flag"); add(it) }
        }
    }
}

motionReplay("writeMotionFixtures", "Rewrites the synthetic motion fixtures and their sidecars: [-Pdir=<directory>]") {
    listOf("write-synthetic", (findProperty("dir") as String?) ?: motionFixtureDirectory.asFile.absolutePath)
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    implementation(libs.compose.navigation)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.camerax.video)
    implementation(libs.camerax.extensions)

    implementation(libs.work.manager)
    // MediaPipe Tasks Vision for the ML object-detection gate (capture/ml/):
    // the maintained successor to the TensorFlow Lite Task Library, which is
    // frozen at 0.4.4 with native libs predating 16 KB page-size alignment
    // (mandatory on Play for apps targeting API 35+). Plain library — no
    // Play-services dependency — so the fdroid flavor gains nothing proprietary.
    implementation(libs.mediapipe.tasks.vision)
    // MediaPipe Tasks Audio for YAMNet sound-event classification (capture/ml/):
    // same plain-library story as tasks-vision above — no Play-services
    // dependency, fdroid-safe.
    implementation(libs.mediapipe.tasks.audio)
    // tasks-core queues usage statistics for upload to Google through
    // com.google.android.datatransport's CCT (Firebase logging) backend every
    // time a task runner is created (RemoteLoggingClient → COREML_ON_DEVICE_
    // SOLUTIONS log source). Strip the transport jars from every
    // configuration — tasks-core is their only consumer on the runtime
    // classpath — and satisfy the prebuilt AAR's linkage with the no-op
    // stubs under src/main/java/com/google/android/datatransport/, so the
    // events are dropped instead of transmitted. Verified after every bump
    // of the mediaPipe version by string-scanning the release APK for
    // transport-backend-cct / COREML_ON_DEVICE_SOLUTIONS.
    configurations.all { exclude(group = "com.google.android.datatransport") }
    implementation(libs.nanohttpd)
    implementation(libs.nanohttpd.ws)
    implementation(libs.datastore.preferences)
    implementation(libs.coroutines.guava)
    implementation(libs.moshi)
    ksp(libs.moshi.codegen)

    implementation(libs.coil.base)
    implementation(libs.coil.compose)
    implementation(libs.coil.video)

    implementation(libs.media3.exoplayer)
    // The companion HLS rung's media source: resolved reflectively by
    // DefaultMediaSourceFactory — absent from the classpath the rung
    // ClassNotFoundErrors into an instant demote (found on-device).
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.rtsp)
    implementation(libs.media3.ui)

    implementation(libs.zxing.core)

    // WebRTC stack for the WHIP egress (streaming/whip/): Stream's
    // maintained Apache-2.0 build of libwebrtc (BSD upstream).
    implementation(libs.stream.webrtc.android)

    // Companion mode's client stack — :app's first OkHttp use (the served
    // side stays NanoHTTPD): the remote device's HTTP/SSE lanes and the
    // auth'd OkHttp datasource for the HLS rung of the video ladder.
    // MockWebServer backs the client tests.
    implementation(libs.okhttp)
    implementation(libs.okhttp.sse)
    implementation(libs.media3.datasource.okhttp)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.okhttp.tls)

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.ui.test)
}
