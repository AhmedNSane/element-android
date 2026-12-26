# Element Voice for Android

Based on Element Classic 1.6.70, commit `06ae34f17c380325de2c6cdcd6ce11ba5d6dff88`.

## Recording length

Under Settings → Preferences → Message editor, choose a voice message recording limit of 5, 15, 30 or 60 minutes (default), or Unlimited. Unlimited removes the client timer only. The homeserver and proxy upload limits still apply.

## Using the player

Tap a voice message to start. The player sits below the room header and stays visible while you scroll. Tap the sender and time to return to the message. The previous and next buttons move through consecutive loaded notes, and the list icon next to speed toggles autoplay. A dimmed list icon means autoplay is off. Tap the cross to close the player or cancel a pending download.

Tap the speed label on any message or the player to cycle through 1×, 1.5× and 2×. Speed and autoplay are saved locally. Android 6 or later is needed for native speed control. The speaker button mutes this player. Use the device volume keys for level adjustments.

The existing room lifecycle stops playback when leaving the timeline or backgrounding the app. Autoplay follows chronological order within the loaded conversation and stops at text, stickers, other audio, broadcasts and undecrypted messages. Ordinary attachments and recording previews use normal speed.

## Personal builds

Use JDK 21, Android SDK 36 and this repository's Gradle wrapper. From the checkout root run

```sh
./gradlew :vector:testDebugUnitTest --tests im.vector.app.features.home.room.detail.VoicePlayerBarTest
./gradlew :vector-app:assembleFdroidRelease -PvoicePlayer
```

On Windows use `gradlew.bat`. The personal build uses the F-Droid flavor, a separate application ID (`im.vector.app.voice`), and no release obfuscation or resource shrinking. The APK under `vector-app/build/outputs/apk/fdroid/release/` must be signed before installation. Use the same private signing key for upgrades. Keep it outside this repository.

Element Voice has its own login and local storage. Keep your existing app available to verify the new session and check encrypted history before considering any changes to the old installation. Stock Element updates do not update this package. Rebuild and sign it when incorporating upstream fixes.
