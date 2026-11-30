# Real Image

**Real Image** is an Android project exploring camera-image development and perceptual/colourimetric matching.

## Current prototype

- Native Android app built with Kotlin and Jetpack Compose.
- App label: **Real Image**.
- Camera-and-mountain launcher icon.
- Separate upload selectors for:
  - Original DNG
  - Matching original JPEG
  - Post-processed image
- Persistent read access to selected document URIs where the document provider supports it.

The automatic development, image comparison, loss calculation, and learning engine are **not implemented yet**. The current app establishes the paired-input workflow only.

## Build

The GitHub Actions workflow builds:
- Debug APK
- Release APK signed with the repository's Android signing secrets

Required repository Actions secrets:
- `RI_KEYSTORE`: Base64-encoded JKS keystore
- `RI_PWD`: Keystore password
- `RI_PWD2`: Private-key password
- `RI_ALIAS`: Key alias

Never commit the keystore or passwords. Download APKs from the workflow run's Artifacts section.

## Android configuration

- Application ID: `com.sf12.realimage`
- Minimum SDK: 26
- Target SDK: 35
- Version: 0.1.0 (1)
- JDK: 17
