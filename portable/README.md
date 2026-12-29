# PocketCam Portable

Run PocketCam-Portable-5.exe as your normal user on x64 Windows 10/11. Use PocketCam 6 on your phone on the same trusted Wi-Fi. Start the camera and leave the phone app open. Click **Find phones**, compare the four digits and tap **Allow** on the phone if they match. If discovery is blocked, use the complete phone link with **Connect**. The stream is unencrypted and intended for private networks. Close other viewers first.

Open Discord after starting PocketCam. Under Voice & Video choose PocketCam. If it is missing, fully exit Discord and open it again while the receiver stays open. The virtual camera works with DirectShow clients. Other capture systems and managed PCs can restrict discovery. Double-click the preview to hide controls and share just that window through Discord if needed. Double-click again to restore controls. Stop the phone camera separately.

The EXE bundles OpenH264 2.7.0 and libyuv. Press F1 for their licenses, also included in ThirdParty.txt. It extracts two embedded DirectShow filters under LocalAppData/PocketCam and registers PocketCam in the current user's 32-bit and 64-bit camera lists. Close video clients before exiting PocketCam so Windows can release the DLL files. Normal exit removes the registration and attempts to delete the DLLs. A crash or files still in use can leave remnants. The app does not require Python, OBS, administrator privileges or a separate driver download.

Build with LLVM-MinGW 20250613 MSVCRT on Linux. Put its bin directory and NASM on PATH and run ./build.sh. The first build uses curl, tar, make and sha256sum to fetch, verify and build the codec sources. Output is ../build/native/PocketCam-Portable.exe. The standalone test client checks a live test feed with an orange center pixel through DirectShow's sample grabber and null renderer.

    x86_64-w64-mingw32-clang++ -static -Os -o probe.exe test.cpp -lole32 -lstrmiids -loleaut32 -luuid

The Wine smoke test used an explicit test registry mapping for the 64-bit filter because the Wine prefix did not merge per-user COM registration. Windows enumeration and actual Discord calls need Windows validation.
