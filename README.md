# TV Remote (Android)

Personal remote for a Samsung smart TV. Works straight from the phone, no laptop needed.
Phone and TV must be on the same Wi-Fi.

## Build the APK (free, on GitHub)
1. Create a new repository on github.com (private is fine).
2. Upload everything in this folder, including the `.github` folder.
3. Open the **Actions** tab. The "Build APK" run takes about 3-5 minutes.
4. Open the finished run. Under **Artifacts**, download **TV-Remote-APK**, then unzip it to get `app-debug.apk`.

## Install on the phone
Copy `app-debug.apk` to the phone (or download it there), tap it, and allow "Install unknown apps" when asked.

## First use
Enter the TV's IP address (TV: Settings > General > Network > Network Status > IP Settings), then press **Allow** on the TV.
