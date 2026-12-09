#!/usr/bin/env bash
# Renders the promo video's frames (PromoVideoTest) and encodes docs/promo.mp4 and docs/promo.gif.
set -euo pipefail
cd "$(dirname "$0")/.."
./gradlew :app:testDebugUnitTest --tests '*PromoVideoTest*' -Dpromo=true --rerun --console=plain -q
frames=app/build/screenshots/promo
ffmpeg -y -loglevel error -framerate 30 -i "$frames/%04d.png" \
  -c:v libx264 -preset slow -crf 18 -pix_fmt yuv420p -movflags +faststart docs/promo.mp4
ffmpeg -y -loglevel error -framerate 30 -i "$frames/%04d.png" \
  -vf "fps=25,scale=640:-1:flags=lanczos,split[a][b];[a]palettegen=max_colors=128:stats_mode=diff[p];[b][p]paletteuse=dither=bayer:bayer_scale=4:diff_mode=rectangle" \
  docs/promo.gif
ls -l docs/promo.mp4 docs/promo.gif
