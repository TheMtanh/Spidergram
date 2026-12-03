#!/usr/bin/env bash
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$here/../.." && pwd)"
out="$(mktemp -d)"
trap 'rm -rf "$out"' EXIT
base="$root/TMessagesProj/src/main/java/org/telegram/messenger/spidergram"
javac --release 8 -d "$out" \
    "$base/SpiderMusicQueue.java" "$base/SpiderMusicPrefetchBudget.java" "$base/SpiderMusicLink.java" \
    "$here/SpiderMusicQueueTest.java" "$here/SpiderMusicPrefetchBudgetTest.java" "$here/SpiderMusicLinkTest.java"
java -cp "$out" org.telegram.messenger.spidergram.SpiderMusicQueueTest
java -cp "$out" org.telegram.messenger.spidergram.SpiderMusicPrefetchBudgetTest
java -cp "$out" org.telegram.messenger.spidergram.SpiderMusicLinkTest
