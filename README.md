# Joyride Anti

Joyride ka Antigravity wala variant: ChatGPT/OpenAI dimag
hata kar Google login (Antigravity / Code Assist v1internal)
wala dimag lagaya gaya hai, jaisa Kiwi app me hai. Haath-pair
wahi hain: Accessibility service (tap/swipe/type/back/home),
MediaProjection screen capture, aur upar status patti.

- Package: `inc.fun.joyride.antigravity` (purane Joyride ke
  saath reh sakta hai)
- App naam: Joyride Anti
- Loop: hukum (likha ya bola) -> screenshot + screen
  jaankari model ko -> action JSON -> Accessibility se
  chalao -> dobara screenshot, zyada se zyada 15 kadam.
  Jawab awaaz (TTS) se bhi bola jata hai.
- Model kataar: user ka chuna model, phir
  `gemini-2.5-flash`, `gemini-2.5-pro`, `gemini-4-hydrogen`.
  Model na mile toh agla apne aap; asal server galti UI me
  saaf dikhti hai.
- Refresh token Android Keystore tijori me rehta hai.
  Koi key/token repo me nahi hai.

## Istemaal

1. App kholo, **Google login karo** (browser me login hoga).
2. **Haath-pair on karo**: Accessibility me
   "Joyride Anti Controls" on karo.
3. **Screen ijazat do** (screenshot ke liye).
4. Hukum likho ya bol kar do, **Chalao** dabao.
   Rokna ho toh **Stop** ya upar wali patti tap karo.

## Build

GitHub Actions workflow (`.github/workflows/build.yml`)
push par release APK banata hai. Signing keystore repo ke
bahar rehta hai; CI me woh base64 secret se decode hota hai
(`JOYRIDE_ANTI_KEYSTORE_B64`, `JOYRIDE_ANTI_PASSWORD`,
`JOYRIDE_ANTI_ALIAS`). Local Gradle na chale toh
`tools/manual-build.sh` wahi APK aapt2 + kotlinc + d8 +
apksigner se banata hai (v1 APK isi se bana tha).

Seema sach: Code Assist v1internal Google ka andar wala
raasta hai, public API nahi — Google kabhi bhi badal sakta
hai. Phone par asal login + pehla action test baki hai.
