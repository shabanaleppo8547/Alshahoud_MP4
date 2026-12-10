#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="${1:-app/build/fixtures}"
mkdir -p "$out"
ffmpeg -v error -y -threads 2 -filter_threads 1 \
  -f lavfi -i 'color=c=0xd4e1d9:s=1920x1080:r=30:d=8' \
  -f lavfi -i 'aevalsrc=0.5*sin(2*PI*1200*t)*lt(mod(t\,2)\,0.12):s=48000:d=8' \
  -filter_script:v scripts/fixtures/board.filter -c:v libx264 -threads:v 2 -preset fast \
  -b:v 5M -minrate 5M -maxrate 5M -bufsize 5M -x264-params nal-hrd=cbr \
  -pix_fmt yuv420p -c:a aac -b:a 96k -movflags +faststart "$out/board-1080p-avc.mp4"
ffmpeg -v error -y -i "$out/board-1080p-avc.mp4" -t 3 -c copy \
  -movflags +faststart "$out/board-1080p-presets.mp4"
ffmpeg -v error -y -display_rotation:v:0 90 -i "$out/board-1080p-avc.mp4" -t 2 -c copy \
  "$out/board-portrait-rotation.mp4"
ffmpeg -v error -y -threads 2 -filter_threads 1 -i "$out/board-1080p-avc.mp4" -t 6 \
  -vf "scale=1280:720,select='if(lt(t,3),not(mod(n,2)),not(mod(n,3)))'" \
  -fps_mode vfr -c:v libx264 -threads:v 2 -preset fast -crf 29 -c:a aac -b:a 48k "$out/board-720p-vfr.mp4"
ffmpeg -v error -y -threads 2 -filter_threads 1 -i "$out/board-1080p-avc.mp4" -t 3 \
  -vf scale=1280:720 -c:v libx265 -preset fast -x265-params 'pools=2:frame-threads=1:log-level=error' \
  -c:a copy "$out/board-720p-hevc.mp4"
ffmpeg -v error -y -threads 2 -filter_threads 1 -i "$out/board-1080p-avc.mp4" -t 1 \
  -vf scale=3840:2160 -c:v libx264 -threads:v 2 -preset ultrafast -crf 19 \
  -c:a copy "$out/board-4k-avc.mp4"
ffmpeg -v error -y -i "$out/board-1080p-avc.mp4" -vn -t 2 -c:a copy "$out/short.m4a"
ffmpeg -v error -y -i "$out/board-1080p-avc.mp4" -i "$out/short.m4a" \
  -map 0:v -map 1:a -c copy "$out/board-short-audio.mp4"
ffmpeg -v error -y -i "$out/board-720p-vfr.mp4" -c copy -movflags +faststart \
  -metadata location='+48.8566+002.3522/' -f mov "$out/board-geotag.mov"
rm "$out/short.m4a"
ffmpeg -v error -y -threads 1 -filter_threads 1 \
  -f lavfi -i 'color=c=0xd4e1d9:s=320x180:r=1:d=3600' \
  -c:v libx264 -threads:v 1 -preset ultrafast -g 60 -crf 23 -pix_fmt yuv420p \
  -movflags +faststart "$out/lecture-one-hour.mp4"
