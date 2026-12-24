#!/usr/bin/env bash
# up | down: the real Navidrome for a job on the Forgejo runners, on the job's own localhost:4533.
# See `ci/navidrome.job.yml` for why `docker compose up` alone does not do it there.
set -euo pipefail
cd "$(dirname "$0")"

export JOB_CONTAINER="${JOB_CONTAINER:-$(cat /etc/hostname)}"
# Named after the job container, because several jobs share one dockerd.
compose=(docker compose -p "nitrosonic-$JOB_CONTAINER" -f navidrome.compose.yml -f navidrome.job.yml)

case "${1:-}" in
  up)
    "${compose[@]}" create
    "${compose[@]}" cp fixtures/Music/. navidrome:/music
    "${compose[@]}" cp fixtures/Audiobooks/. navidrome:/audiobooks
    "${compose[@]}" up -d --wait
    ;;
  down) "${compose[@]}" down -v ;;
  *) echo "usage: ${0##*/} up|down" >&2; exit 2 ;;
esac
