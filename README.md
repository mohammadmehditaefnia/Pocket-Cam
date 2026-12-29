# PocketCam 6

Install PocketCam-6.apk over the previous Android app. Keep using PocketCam-Portable-5.exe on Windows 10 or 11 x64. No separate OBS, Python or camera driver installation is needed for this receiver.

1. Connect the phone and PC to the same trusted Wi-Fi. Prefer 5 GHz or 6 GHz near the access point. Ethernet on the PC also works if both devices can reach each other. The session link is private but the stream is unencrypted.
2. Choose the front or rear camera, quality and target frame rate on the phone. Start with **720p · Smooth** at **30 fps**. You can change all three while sharing. PocketCam remembers your choices.
3. Tap **Start camera**, allow camera access and notifications, and keep the Android app visible. Click **Find phones** on Windows. Compare the four digits shown on both devices and tap **Allow** on the desired phone if the codes match. Video starts automatically. Close any browser previews first. Only one viewer can connect.
4. Check the codec, resolution and measured receive rate at the top of the desktop window. For best motion use H.264. If JPEG appears unexpectedly, check both app versions and try the Smooth preset. The phone can automatically switch to JPEG if Camera2 fails. If the link changes, use Find phones again.
5. Connect the receiver before opening Discord, then choose **PocketCam** under **Voice & Video**. The DirectShow filter chooses its output resolution when opened. To renegotiate output resolution after switching modes, toggle your camera off and on in Discord. The call service may limit its own resolution or frame rate. Use the laptop microphone.
6. Sharing continues when locked, subject to Android device policies. Stop on the phone or from the notification. Closing the PC preview alone leaves the camera running.

See [portable receiver notes](portable/README.md) for camera registration, troubleshooting, and Windows build details. Browser viewers and the older Python receiver use the compatibility MJPEG stream, which uses a small secondary camera stream during H.264 capture. The portable EXE is recommended.

## Changing video settings

Tap **Rear ⇄** or **Front ⇄** to switch cameras. Tap the resolution to select 480p, 720p or 1080p H.264, or 720p JPEG for compatibility. Tap **fps** to choose 15, 24 or 30 fps. Actual frame rate and resolution depend on the camera and lighting. For slower Wi-Fi, try 480p at 15 fps. For sharper detail, try 1080p at 30 fps.

Switching cameras or resolution may briefly pause video. The session link stays the same. If rotation or codec changes, the Windows receiver reconnects automatically. The Windows virtual camera still runs at 30 fps, repeating frames when the phone sends fewer.

## Local Wi-Fi with a VPN

PocketCam selects the phone's physical Wi-Fi for sharing. Discovery and video accept peers on the same local IPv4 subnet only. The app does not change VPN settings for other apps. If Wi-Fi disconnects or its address changes, start sharing again.

Keep your VPN on and enable **Allow LAN** or **Local network access** in its settings if needed. VPN policies that block local traffic can prevent pairing and video. Try the manual link if only discovery is blocked. Use a trusted network because the VPN does not encrypt this local stream.

## Nearby pairing

Start a search on Windows only when you want to connect. The PC broadcasts a temporary search ID and comparison code on private IPv4 networks for up to 30 seconds. When you tap Allow, the phone sends its current session token directly to the requesting PC. Only approve requests you started. The comparison code is a visual check. Pairing and video are unencrypted. Anyone who obtains the full link can reuse it until you stop sharing on the phone. Keep the link private.

If no prompt appears, keep the phone unlocked with PocketCam visible and check that both devices are on the same local network. Guest Wi-Fi, VPNs and firewalls may block broadcast discovery on UDP port 48085. You can still type the phone link as a single line and click **Connect**. Video uses TCP port 8080. Discovery stops when the app is hidden or connected. Locking after connecting is supported.

## Implementation and tests

The hardware-capable Android path sends camera surfaces to MediaCodec. The network writer holds at most three pending access units. If it falls behind, it discards the queued chain and asks for a fresh keyframe. Sustained congestion reduces target bitrate. A separate ImageReader feeds the viewfinder. The Windows receiver uses OpenH264 and libyuv, with an independent, filtered preview and a 30 fps DirectShow source. No microphone audio is recorded or sent.

Build Android with JDK 17, zip, Android platform 35 and Build Tools 35.0.0. Set ANDROID_HOME and run `./build.sh`. The output is build/PocketCam.apk. A local development signing key is generated in build/ and reused. A rebuild with a different key requires removing the existing app first.

    javac -d build/tests src/Stream.java src/Nearby.java src/LocalSubnet.java src/VideoSettings.java test/*.java
    java -cp build/tests local.pocketcam.StreamTest
    java -cp build/tests local.pocketcam.AvcTest
    java -cp build/tests local.pocketcam.NearbyTest
    java -cp build/tests local.pocketcam.SessionTest

For the optional legacy receiver test, use Python 3.12 with Tk, install windows/requirements.txt and run python test/receiver_test.py. VideoFeed.java serves test H.264 access units (four-byte big-endian size followed by Annex B bytes, IDR every 30 frames) with arguments for the local IP, sample file and clockwise rotation in degrees.
