# Playback fixtures

These silent moving test patterns are generated with FFmpeg's `testsrc2`.
They are packaged only in the instrumentation test APK.

Regenerate them from the repository root:

```bash
ffmpeg -v error -f lavfi -i 'testsrc2=size=360x640:rate=24:duration=20' -c:v libx264 -preset veryfast -crf 28 -pix_fmt yuv420p -movflags +faststart space/android/app/src/androidTest/assets/portrait.mp4
ffmpeg -v error -f lavfi -i 'testsrc2=size=640x360:rate=24:duration=20' -c:v libx264 -preset veryfast -crf 28 -pix_fmt yuv420p -movflags +faststart space/android/app/src/androidTest/assets/landscape.mp4
```

The native adaptive-stream test uses the same landscape video remuxed into
an HLS VOD playlist with fragmented MP4 segments:

```bash
ffmpeg -v error -i space/android/app/src/androidTest/assets/landscape.mp4 -map 0:v:0 -c copy -f hls -hls_playlist_type vod -hls_time 4 -hls_segment_type fmp4 -hls_fmp4_init_filename init.mp4 -hls_segment_filename space/android/app/src/androidTest/assets/hls/segment-%02d.m4s space/android/app/src/androidTest/assets/hls/master.m3u8
```

`PicoAdaptiveStreamTest` first verifies the direct manifest, then the same
manifest through an extensionless `/stream` queue redirect, matching the
application's route. It checks manifest, initialization and segment requests,
the decoded video format, and the native player's `READY` state. This is a
format compatibility check, not a frame-rate benchmark.
