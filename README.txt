THAI LIVE SUBS - build steps
1. Install Android Studio (free): https://developer.android.com/studio
2. File > Open > choose this ThaiLiveSubs folder. Wait for Gradle sync.
3. Plug in your Android phone (USB debugging on) and press the green Run button.
   (Or Build > Build APK(s) and install the APK.)
4. Get a Google Cloud API key:
   - console.cloud.google.com > create project > enable "Cloud Speech-to-Text API"
     and "Cloud Translation API" > Credentials > Create API key.
   - Billing must be linked (there is a free monthly quota).
5. Open the app, paste the key, set subtitle language code (en, ru, uz...), tap Start.
6. Open Instagram Live. Subtitles appear at the bottom of the screen.
Note: if Instagram blocks audio capture, subtitles will not appear (the overlay says "Listening..." only).
