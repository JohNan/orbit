# syntax=docker/dockerfile:1
# Stage 1: Build native orbit-server and orbit-hud binaries with Kotlin/Native
FROM --platform=$BUILDPLATFORM ubuntu:26.04 AS backend-builder

ARG TARGETARCH
ARG GITHUB_ACTOR=""
ENV DEBIAN_FRONTEND=noninteractive
ENV HOME=/root

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    openjdk-21-jdk-headless \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /build/backend
COPY backend/ .

RUN --mount=type=cache,id=orbit-backend-gradle,target=/root/.gradle,sharing=locked \
    --mount=type=cache,id=orbit-backend-konan,target=/root/.konan,sharing=locked \
    --mount=type=secret,id=gh_packages_token,required=false \
    --mount=type=secret,id=github_token,required=false \
    --mount=type=secret,id=gh_token_personal,required=false \
    for secret_file in /run/secrets/gh_packages_token /run/secrets/github_token /run/secrets/gh_token_personal; do \
        if [ -s "$secret_file" ]; then \
            TOKEN="$(tr -d '\r\n' < "$secret_file")"; \
            if [ -n "$TOKEN" ]; then \
                export GH_PACKAGES_TOKEN="$TOKEN"; \
                export GITHUB_TOKEN="$TOKEN"; \
                export GITHUB_ACTOR="${GITHUB_ACTOR:-token}"; \
                break; \
            fi; \
        fi; \
    done \
    && chmod +x ./gradlew \
    && ARCH="${TARGETARCH:-$(dpkg --print-architecture)}" \
    && if [ "$ARCH" = "arm64" ]; then \
           TARGET="linuxArm64"; \
           TASK="linkReleaseExecutableLinuxArm64"; \
       elif [ "$ARCH" = "amd64" ]; then \
           TARGET="linuxX64"; \
           TASK="linkReleaseExecutableLinuxX64"; \
       else \
           echo "Unsupported TARGETARCH: $ARCH" >&2; \
           exit 1; \
       fi \
    && ./gradlew ":server:$TASK" ":hud:$TASK" -PuseLocalTerminal=false -PtargetArch="$ARCH" --no-daemon \
    && SERVER_KEXE="server/build/bin/${TARGET}/releaseExecutable/orbit-server.kexe" \
    && if [ ! -f "$SERVER_KEXE" ]; then \
           SERVER_KEXE="$(ls server/build/bin/${TARGET}/releaseExecutable/*.kexe | head -n 1)"; \
       fi \
    && cp "$SERVER_KEXE" /build/orbit-server \
    && chmod 755 /build/orbit-server \
    && HUD_KEXE="hud/build/bin/${TARGET}/releaseExecutable/orbit-hud.kexe" \
    && if [ ! -f "$HUD_KEXE" ]; then \
           HUD_KEXE="$(ls hud/build/bin/${TARGET}/releaseExecutable/*.kexe | head -n 1)"; \
       fi \
    && cp "$HUD_KEXE" /build/orbit-hud \
    && chmod 755 /build/orbit-hud

# Stage 2: Runtime container image
FROM ubuntu:26.04

# Avoid tzdata interactive prompt during installation
ENV DEBIAN_FRONTEND=noninteractive
ENV LANG=C.UTF-8
ENV LC_ALL=C.UTF-8

# 1. Install slim core system dependencies from Ubuntu repositories
RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    curl \
    tini \
    git \
    unzip \
    gnupg \
    jq \
    && rm -rf /var/lib/apt/lists/*

# 2. Configure OSC 7/133 shell integration hooks in bashrc
RUN printf '__orbit_osc() { printf "\\e]%%s\\a" "$1"; }\n__orbit_prompt_cmd() { local ec=$?; __orbit_osc "133;D;$ec"; __orbit_osc "7;file://${HOSTNAME:-localhost}${PWD}"; __orbit_osc "133;A"; __orbit_osc "133;B"; return "$ec"; }\nPROMPT_COMMAND="__orbit_prompt_cmd${PROMPT_COMMAND:+;$PROMPT_COMMAND}"\nPS0=$'\''\\e]133;C\\a'\''\n' >> /etc/bash.bashrc

# 3. Set up global home directory and install Antigravity CLI
ENV HOME=/home/ubuntu
ENV PATH="/home/ubuntu/.local/bin:${PATH}"
RUN mkdir -p /home/ubuntu/.local/bin /home/ubuntu/.local/share \
    && curl -fsSL https://antigravity.google/cli/install.sh | bash \
    && chown -R ubuntu:ubuntu /home/ubuntu

# 4. Copy orbit-server, orbit-hud binaries, and runtime scripts
COPY --from=backend-builder --chmod=755 /build/orbit-server /usr/local/bin/orbit-server
COPY --from=backend-builder --chmod=755 /build/orbit-hud /usr/local/bin/orbit-hud
COPY --chmod=755 entrypoint.sh /entrypoint.sh
COPY --chmod=755 scripts/bootstrap-settings.sh /opt/orbit/scripts/bootstrap-settings.sh
COPY --chmod=755 scripts/install-addons.sh /opt/orbit/scripts/install-addons.sh

# 5. Install opt-in Orbit addons and standalone skills
ARG ORBIT_ADDONS=""
ARG ORBIT_SKILLS=""
COPY addons /opt/orbit/src/addons
COPY skills /opt/orbit/src/skills
RUN /opt/orbit/scripts/install-addons.sh && rm -rf /opt/orbit/src

# Expose orbit-server WebSocket PTY and workspace API ports
EXPOSE 7681 7682

# Set the entrypoint with tini init manager to handle signals and reap zombies
ENTRYPOINT ["/usr/bin/tini", "--", "/entrypoint.sh"]
