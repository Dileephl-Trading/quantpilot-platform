# QuantPilot for Android

The launcher opens the existing QuantPilot site at `https://trade.quantpilotplatform.com/` using an Android Trusted Web Activity. The website and Android app use the same frontend, backend, sign-in, and Web Push settings. Deploy Angular changes through the existing web pipeline. Android packaging changes require a new build.

## Install a preview

The preview uses a debug signing certificate and the separate package `com.quantpilotplatform.trade.preview`. For a local build, configure Android SDK Platform 36 and Build Tools 35.0.0, and run this from this directory with JDK 17 or newer.

```sh
./gradlew :app:assembleDebug
```

The APK is at `app/build/outputs/apk/debug/app-debug.apk`. Transfer it to an Android 7.0 or newer phone and open it to install, or run `adb install app/build/outputs/apk/debug/app-debug.apk`. Chrome is a supported browser for the launcher. The preview opens the website in a browser tab until the domain verifies the preview package and certificate.

## Sign and verify a release

The production application ID is `com.quantpilotplatform.trade`. Build with `./gradlew :app:assembleRelease`, then sign `app/build/outputs/apk/release/app-release-unsigned.apk` with the organization's release keystore using the Android SDK's `apksigner`. Keep the release keystore backed up and use the same signing identity for future sideload updates.

With the Android Build Tools directory on `PATH`, generate the domain association from the final signed APK.

```sh
./asset-links.sh QuantPilot.apk > assetlinks.json
```

Publish the JSON at `https://trade.quantpilotplatform.com/.well-known/assetlinks.json` as `application/json`, with a direct HTTPS 200 response. If an association file already exists, merge the new entry into its existing JSON array. For Google Play App Signing, use the Play app-signing certificate for the production entry.

On the phone, open **Live Monitor → Watch notifications → Enable mobile push**. Allow notifications when prompted. The server needs Web Push enabled and its VAPID keys configured. Verify sign-in, fullscreen launch, and an alert with the app closed on the installed release.
