# Contributing to Orbit

Thank you for your interest in contributing to **Orbit**! We welcome contributions, bug fixes, architecture improvements, and new platform targets.

---

## 1. Code of Conduct

All contributors are expected to adhere to our [Code of Conduct](CODE_OF_CONDUCT.md).

---

## 2. Architecture & Design Principles

Orbit is organized into complementary multiplatform components:

*   **Orbit Server & Orchestrator** (`entrypoint.sh`, `session_entrypoint.sh`, `workspace_api.js`):
    - Multi-tenant `tmux` session orchestration inside Docker.
    - PTY exposure via `ttyd` over secure WebSockets.
    - Automated GitHub token detection and injection.
*   **Orbit Web** (`frontend/`):
    - Vite + TypeScript + xterm.js WebGL rendering frontend.
    - Tabbed workspace management with auto-copy selection and mobile toolbar.
*   **Orbit Android** (`android-app/`):
    - Native Jetpack Compose + Koin + Ktor WebSocket client.
    - Touch scroll disambiguation and tapjacking protection.

---

## 3. Development Toolchain & Setup

This repository uses [mise](https://mise.jdx.dev) to manage dev toolchains reproducibly (JDK 21, Android SDK 36, Node.js 20).

```bash
# Clone the repository
git clone https://github.com/JohNan/orbit.git
cd orbit

# Install toolchains
mise install
```

---

## 4. Building, Linting & Testing

### Web Frontend (`frontend/`)
```bash
cd frontend
mise exec -- npm install
mise exec -- npm run lint
mise exec -- npm run format
mise exec -- npm run build
```

### Android App (`android-app/`)
```bash
cd android-app
mise exec -- ./gradlew ktlintCheck
mise exec -- ./gradlew ktlintFormat
mise exec -- ./gradlew testDebugUnitTest
mise exec -- ./gradlew assembleDebug
```

---

## 5. Pull Request Guidelines

1. Create a feature branch from `main`:
   ```bash
   git checkout -b feature/my-feature
   ```
2. Ensure commit messages follow Conventional Commits (`feat:`, `fix:`, `docs:`, `refactor:`, `perf:`).
3. Ensure all linters and unit tests pass cleanly before submitting PRs.
