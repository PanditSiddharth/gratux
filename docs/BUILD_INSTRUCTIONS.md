# Build Instructions

## Prerequisites
- JDK 17+
- Android SDK with platform android-35 and build-tools 34.0.0
- Gradle 8.10.2

## Build
```
export ANDROID_HOME=/path/to/android-sdk
export PATH=$ANDROID_HOME/platform-tools:$PATH
gradle :app:assembleDebug
```
APK: app/build/outputs/apk/debug/app-debug.apk
