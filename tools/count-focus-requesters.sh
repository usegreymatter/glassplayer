#!/bin/sh
# Counts focus requester construction sites in the app's code at one revision.
#
# Usage: sh tools/count-focus-requesters.sh [rev]     (default: HEAD; reads git objects, not the working tree)
#
# Definition (source text sites, not runtime instances):
#   focus_requester    `FocusRequester()` in app/src/main/*.kt. Includes the default argument inside
#                      SafeFocusTarget. A site in a loop or `associateWith {}` counts once.
#   safe_focus_target  `SafeFocusTarget()` in app/src/main/*.kt, reported separately; each one builds a
#                      FocusRequester through that default argument.
# Tests and app/src/debug are not counted. Lines that are comments or imports are skipped; a trailing
# comment naming the constructor would be counted.
set -eu

rev=${1:-HEAD}
cd "$(dirname "$0")/.."
git rev-parse --verify -q "$rev^{commit}" >/dev/null || { echo "unknown revision: $rev" >&2; exit 2; }

count() {
    git grep -h -E "$1" "$rev" -- 'app/src/main/*.kt' |
        grep -vE '^[[:space:]]*(//|/\*|\*|import )' |
        grep -oE "$1" | wc -l | tr -d ' '
}

echo "rev=$(git rev-parse --short "$rev")"
echo "focus_requester=$(count '(^|[^A-Za-z0-9_])FocusRequester\(\)')"
echo "safe_focus_target=$(count '(^|[^A-Za-z0-9_])SafeFocusTarget\(\)')"
