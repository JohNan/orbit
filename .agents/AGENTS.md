# Antigravity CLI Web UI & Android App Coding Rules

When developing or refactoring files in this codebase, ensure the following style rules and architecture guidelines are strictly followed:

---

## 1. Web Frontend (TS / HTML / CSS)

### Code Quality & Linters
1. **ESLint Flat Config**: The project uses ESLint v9 Flat configuration (`frontend/eslint.config.js`). Do not declare unused variables or function parameters unless prefixed with an underscore (e.g., `_e`).
2. **Prettier Formatting**: Prettier is configured in `frontend/.prettierrc`. Ensure all frontend TS and HTML files are fully formatted before committing. Always run:
   ```bash
   npm run format
   ```
3. **No Unused Catch Parameters**: Use empty `catch {}` clauses instead of `catch (e) {}` when the caught error object is not used.

### Responsive Mobile Layouts
1. **Fold & Narrow Viewports**: Keep the top tab bar/header strictly on a single row regardless of screen width.
2. **Settings Modal**: Do not add text labels or select inputs directly to the header bar. Keep them inside the Settings modal dialog (`#settings-modal`), toggled by the settings gear button (`#settings-btn`).
3. **Viewport Resize Listeners**: Any changes to xterm.js dimensions must hook into the `visualViewport` event listener to ensure accurate height mapping when the mobile virtual keyboard is toggled.

### Web Terminal Performance & Network Health
1. **WebGL Renderer**: Always load the `@xterm/addon-webgl` addon for GPU-accelerated canvas renders, falling back gracefully to 2D canvas drawing on initialization failures.
2. **WebSocket Heartbeat**: Retain the 30-second ping loop sending `'0'` to keep WebSocket connections open behind idle reverse proxies.

---

## 2. Android App (Kotlin & Jetpack Compose)

### Architecture & State Management
1. **Concrete ViewModels**: Use concrete `ViewModel` classes (e.g., `AgyViewModel`). Do not create unnecessary `I...` interface prefixes or `Real...` implementation names for ViewModels.
2. **State Hoisting**:
   - Split screens into a **Stateful Entry Point** (e.g., `AgyApp(viewModel = koinViewModel())`) that collects `StateFlow` and passes callbacks, and a **Stateless Content Composable** (e.g., `AgyAppContent(uiState, onEvents...)`).
   - Compose `@Preview` functions must only preview stateless composables with plain data models, never requiring mock ViewModels.
3. **Single Source of Truth**: Expose a single immutable `StateFlow<UiState>` per feature using `stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), InitialState)`.
4. **Reactive Multi-Session Streams**: When combining multiple session flows (such as terminal screen buffers, connection states, and titles), use `flatMapLatest` and `combine` to ensure every incoming character and status transition triggers immediate UI recomposition.

### Settings & Input Performance
1. **Decouple Keystrokes from DataStore**: In settings modals and forms, maintain text input in local component state (`remember { mutableStateOf(...) }`) and only commit changes to DataStore on modal save/close or action completion. Do not write to disk or trigger WebSocket reconnection loops on every single keystroke.

### Networking & Security
1. **WebSocket Handshake & Auth**:
   - Support both inline credentials in the URL (`wss://user:pass@host/ws`) and dedicated Basic Auth settings.
   - Inject standard `Authorization: Basic <base64>` headers into the WebSocket handshake when credentials are provided.
   - Maintain the 30-second heartbeat ping loop to keep sessions alive across reverse proxies.
2. **Synchronous Disconnect State Reset**: When disconnecting or hot-swapping WebSocket endpoints, synchronously transition the internal state to `Disconnected` *before* launching suspending socket teardown to avoid race conditions with subsequent `connect()` calls.
3. **Cleartext Traffic**: Enable `android:usesCleartextTraffic="true"` in `AndroidManifest.xml` so local development endpoints (`ws://10.0.2.2`, `ws://192.168.x.x`, `ws://localhost`) are not blocked by Android's network security policy.

### Code Formatting & Verification
1. **Ktlint & Line Length**: Keep Kotlin line length <= 140 characters. Always run:
   ```bash
   mise exec -- ./gradlew ktlintFormat testDebugUnitTest
   ```
   and ensure all formatting checks and unit tests pass before committing.
2. **Monotonic Version Codes**: Maintain dynamic `versionCode = (System.currentTimeMillis() / 1000).toInt()` in `android-app/app/build.gradle.kts` to allow continuous APK upgrades during CI builds.
