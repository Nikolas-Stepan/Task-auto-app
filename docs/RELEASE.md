# Release Spillway

## Build and verify Android

Build APK and AAB together from one commit. Keep the four values `SPILLWAY_KEYSTORE`, `SPILLWAY_KEY_ALIAS`, `SPILLWAY_STORE_PASSWORD`, and `SPILLWAY_KEY_PASSWORD` in protected storage and pass them as environment variables to Gradle. On the Windows workstation that holds the existing distribution identity, run `./tools/release-windows.ps1`. Its DPAPI credential only works under the originating Windows profile. Preserve a portable copy of the keystore and its password in separate protected backups before relying on this key for ongoing distribution. The signing helper refuses to replace an existing identity.

```sh
./gradlew :core:test :app:lintDebug :app:assembleRelease :app:bundleRelease
apksigner verify --verbose --print-certs app/build/outputs/apk/release/app-release.apk
zipalign -c -P 16 4 app/build/outputs/apk/release/app-release.apk
jarsigner -verify app/build/outputs/bundle/release/app-release.aab
java -jar bundletool.jar validate --bundle=app/build/outputs/bundle/release/app-release.aab
```

Run the ELF alignment check with `python tools/check-native-alignment.py app/build/outputs/apk/release/app-release.apk`. Include a run on a 16 KB Android device or emulator. Keep the application ID `app.spillway`, use the same release certificate for in-place APK updates, and increment the version code. Test clean install and updating over the last signed APK, including reminders, search, complete and undo, sharing, and backup and restore. Verify the SHA-256 after downloading the APK from GitHub. [Android 16 KB page size guidance](https://developer.android.com/guide/practices/page-sizes)

Publish the signed APK and its checksum as versioned release assets. Update the README’s versioned direct link. GitHub Actions provides a separate debug artifact when started manually. For Play use the AAB and keep it with the build records.

## Google Play submission

- Confirm the owner’s Play Console account, developer verification, contact email, app ownership, and distribution regions. Some new personal accounts must complete closed testing before applying for production access. [Google Play testing requirement](https://support.google.com/googleplay/android-developer/answer/14151465?hl=en) · [Android developer verification](https://developer.android.com/developer-verification)
- Configure Play App Signing. If users should move between the GitHub APK and Play without reinstalling, configure the same app signing certificate at enrollment and verify it through an internal-track update. The upload key may be separate. [Play App Signing](https://support.google.com/googleplay/android-developer/answer/9842756)
- Upload the validated AAB to internal testing. The manifest targets API 36. Recheck the target API requirement at time of submission. Complete the foreground-service declarations for the microphone and model downloads, with their user entry points and a screen recording if requested. Explain why reminders need exact alarm access and how they work without that permission. [Target API policy](https://support.google.com/googleplay/android-developer/answer/11926878?hl=en) · [Foreground service requirements](https://support.google.com/googleplay/android-developer/answer/13392821?hl=en-GB)
- Complete Data safety using the real build and owner-approved publishing configuration. Include Google ML Kit diagnostics and identifiers where applicable, plus optional forwarding to user-selected AI and search providers, calendar tool results, and any externally opened services. Check the classifications and exemptions in the console. Provide a public privacy policy and support details. [ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure) · [Data safety guidance](https://support.google.com/googleplay/android-developer/answer/10787469)
- Add the [listing copy and artwork](../store/). Finish the device screenshots, content rating, intended audience, and declarations from the Play Console before requesting review. [Play Store asset specifications](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en)

## App Store submission

- Configure Apple Developer membership, App Store Connect, and signing for the app, share extension and widgets. Register the identifiers in [project.yml](../ios/project.yml), the App Group and Keychain capabilities. Confirm the group works across installed targets. Archive in Xcode and validate the signed archive. [Apple submission SDK requirements](https://developer.apple.com/support/upcoming-requirements/requirement-20260428a)
- Verify the signed archive includes icon assets, the bundled third-party notices, and privacy manifests for the app and extensions. Run real device and TestFlight testing, including recording, reminders, restore, Share Sheet, and widgets. Test provider disclosure and consent before sending a task to third-party AI. [Required reason APIs](https://developer.apple.com/documentation/bundleresources/app-privacy-configuration/nsprivacyaccessedapitypes/nsprivacyaccessedapitype) · [App Review Guidelines](https://developer.apple.com/app-store/review/guidelines/)
- Set the App Privacy disclosures from the distributed build, including optional AI and calendar tools. Provide the public privacy and support URLs, contact details, required screenshots, age rating, and export compliance answers. Confirm third-party software and model licenses before distributing. [App privacy details](https://developer.apple.com/app-store/app-privacy-details/) · [Screenshot specifications](https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications/)

Store declarations and legal answers belong to the publisher. Review this checklist against the actual signed builds and the console before submitting.
