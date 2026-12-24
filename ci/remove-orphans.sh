#!/usr/bin/env bash
# Removes what a cancelled job on the Forgejo runners left behind. A cancelled job does not get to its
# own clean-up, and its device container then keeps Gradle's lock on the shared cache volume: every
# later run ends after a minute with "Timeout waiting to lock journal cache".
#
# Our containers carry the id of the job they belong to in their name. One is removed only when that
# job is no longer running, so another job's containers are safe, and so are other projects'.
set -euo pipefail

docker ps -a --format '{{.Names}}' | while read -r name; do
  [[ "$name" =~ ^nitrosonic-(device-([0-9a-f]{12})|([0-9a-f]{12})-navidrome-1)$ ]] || continue
  job="${BASH_REMATCH[2]}${BASH_REMATCH[3]}"
  running="$(docker ps -q --no-trunc --filter "id=$job")"
  if [ -z "$running" ]; then
    echo "removing $name: job $job is gone"
    docker rm -fv "$name" >/dev/null
  fi
done
