package com.raulshma.lenscast.ui

import android.content.ComponentName
import androidx.activity.ComponentActivity
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows

/**
 * The Robolectric compose tests' harness-activity registration, shared by
 * every test that hosts a composable through `createComposeRule()`
 * (`DevicesContentTest`, `AddDevicePaneTest`, `CameraTopOverlayTest`,
 * `RoutesCameraRouteTest`).
 *
 * `createComposeRule()` launches `androidx.activity.ComponentActivity`,
 * which the test-scope manifest (`app/src/test/AndroidManifest.xml`)
 * declares — but AGP packages the *app* manifest (not the test-scope
 * merge) into the `apk-for-local-test` Robolectric boots from, so the
 * harness activity is not in the package manager the launch resolves
 * against (robolectric#4736's exact symptom). This rule registers it at
 * runtime. Direct instantiation is not an option:
 * `ActivityScenario` (inside `createComposeRule`) always goes through
 * `resolveActivityInfo`.
 *
 * Chain it OUTSIDE the compose rule —
 * `RuleChain.outerRule(registerHarnessActivity).around(composeRule)` —
 * so the registration lands before the compose rule's launch (a bare
 * pair of @Rule fields does not pin the order).
 */
val registerHarnessActivity: TestRule = TestRule { base, _ ->
    object : Statement() {
        override fun evaluate() {
            val app = RuntimeEnvironment.getApplication()
            Shadows.shadowOf(app.packageManager).addActivityIfNotPresent(
                ComponentName(app, ComponentActivity::class.java),
            )
            base.evaluate()
        }
    }
}
