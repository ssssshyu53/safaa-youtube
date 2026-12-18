# Musicless size regression fixtures

Six-second synthetic fixtures, derived from the existing `musicless-spike.mp4` audio.
The device test uses the real separator and production download export, checks size
within 10%, and compares extracted video sample hashes to prove video copying.
It also exports a four-second VP9 clip, allowing codec fallback when encoding is
required, and checks its size, audio bitrate, video presence and duration.
Provision the verified Musicless models in the debug app before running.

Recreate from the repository root with FFmpeg:

```sh
out=app/src/androidTest/assets/musicless-size
ffmpeg -y -stream_loop -1 -i app/src/androidTest/assets/musicless-spike.mp4 -t 6 -vn -ac 1 -ar 44100 -c:a aac -b:a 48k "$out/aac48.m4a"
ffmpeg -y -f lavfi -i testsrc2=size=320x180:rate=15 -stream_loop -1 -i app/src/androidTest/assets/musicless-spike.mp4 -t 6 -map 0:v -map 1:a -c:v libx264 -b:v 180k -pix_fmt yuv420p -ac 2 -ar 44100 -c:a aac -b:a 48k "$out/h264.mp4"
ffmpeg -y -i "$out/h264.mp4" -c:v libvpx-vp9 -b:v 100k -c:a libopus -b:a 48k "$out/vp9.webm"
```
