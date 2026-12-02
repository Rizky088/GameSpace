# `:hiddenapi-stubs`

`compileOnly` Java stubs for non-public Android framework classes referenced by GameSpace (`SystemProperties`, `ServiceManager`, `ActivityTaskManager`, `IActivityTaskManager`, `IProcessObserver`, `WindowConfiguration`, `IDeviceIdleController`, `ColorDisplayManager`, `BrightnessInfo`, `IWindowManager`, `WindowManagerGlobal`, `InputChannel`, `InputMonitor`, `InputEventReceiver`, `TaskFpsCallback`, `BackgroundBlurDrawable`).

## Design

- Linked with `compileOnly(project(":hiddenapi-stubs"))` in `app/build.gradle.kts`, so zero stub bytecode is packaged into the APK.
- At runtime on Android 14–17, `GameSpace.attachBaseContext` unlocks hidden APIs via `HiddenApiBypass.addHiddenApiExemptions("")` and classes resolve directly against the device's `framework.jar`.
- Hidden methods on *public* `android.jar` classes (e.g., `WindowManager.registerTaskFpsCallback`, `Display.getBrightnessInfo`, `ActivityOptions.setLaunchWindowingMode`) live in `FrameworkCompat.kt` via reflection so this module never shadows public SDK classes.
