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

---

## 6. Release Flow & Signing Secrets

### Release Workflows

GitHub Actions workflows in `.github/workflows/` automate release drafting, builds, and publishing:

- **`release-drafter.yml`**: Maintains draft GitHub Releases and generated release notes on pushes to `main`.
- **`release.yml`**: Triggered on publishing a production GitHub Release (or manual `workflow_dispatch`); builds all release assets, publishes multi-arch GHCR images (`:X.Y.Z`, `:X.Y`, `:X`, `:latest`), and updates the release with `SHA256SUMS.txt` and the Downloads table.
- **`pre-release.yml`**: Manual `workflow_dispatch` with a `track` input (`alpha`, `beta`, `rc`, `snapshot`); publishes pre-release assets and track-tagged GHCR images without updating `:latest`.
- **`release-build.yml`**: Shared reusable build workflow invoked by `release.yml` and `pre-release.yml`.

### Required Android Signing Secrets

Release builds fail fast if any of these repository secrets are missing:

- `ANDROID_KEYSTORE_BASE64`: Base64-encoded JKS/PKCS12 release keystore
- `ANDROID_KEYSTORE_PASSWORD`: Keystore password
- `ANDROID_KEY_ALIAS`: Signing key alias inside the keystore
- `ANDROID_KEY_PASSWORD`: Signing key password

Generate a release keystore and encode it for GitHub Actions:

```bash
keytool -genkeypair -v \
  -keystore orbit-release.jks \
  -storetype PKCS12 \
  -keyalg RSA -keysize 4096 -validity 10000 \
  -alias orbit-release

base64 -w 0 orbit-release.jks
```

### Optional macOS Signing & Notarization Secrets

If unset, macOS TUI binaries fall back to ad-hoc signing and the release notes include a quarantine-free `curl` install snippet. To enable Developer ID signing and notarization, configure:

- `MACOS_CERTIFICATE_P12_BASE64`: Base64-encoded Developer ID Application `.p12` certificate
- `MACOS_CERTIFICATE_PASSWORD`: Password for the `.p12` certificate
- `MACOS_SIGNING_IDENTITY` *(optional)*: Explicit signing identity name
- `APPLE_NOTARY_KEY_P8_BASE64`: Base64-encoded App Store Connect API key (`.p8`)
- `APPLE_NOTARY_KEY_ID`: App Store Connect API Key ID
- `APPLE_NOTARY_ISSUER_ID`: App Store Connect API Issuer ID
