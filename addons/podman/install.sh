#!/usr/bin/env bash
set -euo pipefail

apt-get update
apt-get install -y --no-install-recommends \
  podman \
  podman-docker \
  podman-compose \
  crun \
  fuse-overlayfs \
  slirp4netns \
  uidmap \
  iptables

grep -q "^ubuntu:" /etc/subuid || echo "ubuntu:100000:65536" >> /etc/subuid
grep -q "^ubuntu:" /etc/subgid || echo "ubuntu:100000:65536" >> /etc/subgid

mkdir -p /etc/containers
cat > /etc/containers/storage.conf <<'EOF'
[storage]
driver = "overlay"
[storage.options.overlay]
mount_program = "/usr/bin/fuse-overlayfs"
EOF

cat > /etc/containers/containers.conf <<'EOF'
[containers]
cgroups = "disabled"
keyring = false
apparmor_profile = "unconfined"

[network]
default_rootless_network_cmd = "slirp4netns"

[engine]
cgroup_manager = "cgroupfs"
events_logger = "file"
runtime = "crun"
EOF

cat > /etc/containers/registries.conf <<'EOF'
unqualified-search-registries = ["docker.io"]
EOF

touch /etc/containers/nodocker
