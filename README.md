# Mona: fast, playful Telugu + English voice companion (online + offline)

## What's new compared to Vaani
- **Instant listening**: Google's speech recognition shows your words while you speak and stops as soon as you pause. With no internet, she switches to the phone's offline speech pack or Whisper.
- **Fast replies**: an online Gemini brain streams the answer, and Mona starts speaking after the first sentence.
- **Internet answers**: she uses Google Search for news, weather, prices, scores, timings and how-to questions, and solves problems step by step.
- **Offline fallback**: with no internet she uses the on-phone llama.cpp brain, so you're never stuck.
- **More playful**: witty, teasing and caring. Her memory, tasks, daily plan, check-ins and wake word are all still there.
- **Installs as a separate app** ("Mona"), so your old Vaani app isn't replaced.

## Build the APK on GitHub
1. In your repository (for example `vaani-app`), click **Add file → Upload files**.
2. Unzip `Mona.zip`, open the `Mona` folder, select **everything inside it** (including the hidden `.github` folder) and drag it in. Files with the same name are replaced. Click **Commit changes**.
   - If `.github` doesn't upload: Actions tab → **New workflow** → **set up a workflow yourself**, name it `build-apk.yml`, and paste in the contents of `.github/workflows/build-apk.yml`.
3. **Actions** tab → wait for the green ✓ (15–25 minutes) → download **Mona-APK** → unzip it → install **Mona.apk**.

## First run
1. Allow the permissions.
2. **Setup → Online brain**: tap **Get free key**, which opens Google AI Studio. Sign in with Google and create an API key. Copy it, paste it into Mona, and tap **Save & test**. You should see a ✓.
3. Speed: choose **Fastest** (default) or **Smarter**.
4. Optional, for no-internet times: Setup → *Offline brain* → **Get** Gemma 3 1B, and *Offline ears* → **Get** Whisper Base.
5. Pick her female voice in Setup → *Language & her voice*.

## Notes
- The free Gemini key has daily limits that are plenty for personal chatting. If you go over, Mona switches to the offline brain until the limit resets.
- Your API key and memories stay on your phone. Messages you speak while online go to Google (speech recognition and Gemini) to be answered.
- The wake word is still "Hey Jarvis". You can import your own "Hey Mona" model in Setup.
