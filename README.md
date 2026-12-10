# Parental Safety App

A modern Android parental safety and child monitoring application built with Kotlin, Jetpack Compose, and Firebase.

## Features
- **Two Modes:** Select Parent or Child mode on first launch.
- **Secure Pairing:** Pair a child device using a 6-digit PIN code.
- **Location Tracking:** Real-time background location tracking (using Android Foreground Service) and history logging.
- **Dashboard:** Parents can view the child's online status, battery percentage, and charging state.
- **SOS Alerts:** Child can trigger an SOS which sends a high-priority alert to the parent with their location.
- **Privacy First:** Clearly displays enabled monitoring permissions to the child to comply with Android safety guidelines.

## Prerequisites
- Android Studio Ladybug or later.
- A Firebase Project (with Firestore, Authentication, Storage, and Cloud Messaging enabled).

## Firebase Setup
1. Go to the [Firebase Console](https://console.firebase.google.com/).
2. Create a new project or select an existing one.
3. Add an Android app to the project with the package name: `com.aistudio.parentalsafety.vxmwzq`
4. Download the `google-services.json` file and place it in the `app/` directory of this project.
5. In the Firebase Console, enable **Anonymous Authentication** in the Authentication section.
6. Enable **Cloud Firestore** and deploy the provided `firestore.rules` file in the root directory to your Firebase project.
7. Enable **Firebase Storage** (for future SOS photo/audio uploads).

## Deployment
- Open the project in Android Studio.
- Run a Gradle sync to fetch dependencies.
- Build and run the app on an emulator or physical device.

## Architecture
- **Language:** Kotlin
- **UI Toolkit:** Jetpack Compose (Material 3)
- **Dependency Injection:** Manual DI (`AppContainer`) for simplicity and compatibility, built on a clean architectural pattern.
- **Background Work:** Android Foreground Service with FusedLocationProviderClient.
- **Backend:** Firebase (Auth, Firestore, Messaging).
