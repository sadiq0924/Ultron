# Ultron – Voice Assistant (Android)

Poori tarah voice se chalne wala assistant. Hindi / Hinglish / English samajhta hai, emotion ke saath bolta hai,
aur phone par kaam karta hai.

## v3 mein naya
- **Groq AI brain**: Claude ki jagah ab Groq (`openai/gpt-oss-120b`) sochta hai — tez jawab (aam taur pe 1–3 second), online search bhi Groq ke andar hi.
  Rate limit aaye to apne aap `gpt-oss-20b` / `qwen` model pe chala jaata hai.
- **Mind (yaaddasht)**: har user ka alag dimaag. Ultron baaton se khud yaad rakhta hai (mummy ka naam, birthday, pasand, plans…),
  aur app band karke kholne par bhi pichli baatein yaad rehti hain.
  - "Yaad rakhna, Papa ka birthday 12 March ko hai" → yaad ho gaya
  - "Mera birthday kab hai?" → yaad se jawab
  - "Office wali baat bhool jao" → bhool jaata hai
  - "Main Priya bol rahi hoon" → Priya ka alag Mind khulta hai (apna profile, apni yaadein)
  - **Mind** button: kya-kya yaad hai dekho, user badlo, naya user banao, ya sab bhula do.
- **Sirf "Ultron" bolne par jawab**: bina "Ultron" bole Ultron kuch nahi karta — na jawab ke baad khula rehta hai, na TV/baat-cheet pe react karta hai.
  "Ultron" sentence mein kahin bhi bol sakte ho: "Ultron, Instagram kholo" ya "Instagram kholo Ultron". Sirf "Ultron" bolo to "Haan, boliye?" pooch ke agla sentence sunta hai.
  Ultron ne khud sawaal poocha ho ("Kya message bhejna hai?", "Bhej doon?") to 25 second tak jawab bina "Ultron" ke de sakte ho. HUD tap karke bhi bina naam ke bol sakte ho.
- **Awaaz**: ElevenLabs voice ID `AA997oQKgoifSmUaeVCr` build mein default hai (ElevenLabs API key bhi chahiye).

## v2 mein naya
- **Naya HUD interface**: purple DNA helix + gol circles. Ultron bolta hai to core hilta/chamakta hai, sunta hai to aapki awaaz pe react karta hai, sochta hai to rings tez ghoomti hain, chup ho to dheere-dheere saans leta rehta hai.
- **Profile button**: naam, Ultron aapko kya bulaye, apne baare mein, aur baat karne ka lehja. Ultron isi andaaz mein baat karta hai.
- **Bina beep, bina on/off**: offline Hindi engine mic ko lagataar sunta rehta hai.
- **Mard ki bhaari awaaz**: Settings → Awaaz chuno + Pitch slider. Ya apni cloned awaaz (ElevenLabs).
- **API key ka setting hata diya**: keys build ke andar hi hoti hain.
- **Poora phone control**: neeche list dekho.

## Install
1. `Ultron.apk` phone mein copy karo aur kholo ("Install unknown apps" allow karna padega).
2. App kholo → saari permissions **Allow** karo (Mic, Call, Contacts, SMS, Notifications).
3. **Permissions** button → har line ko ✅ karo (Accessibility, Notification access, System settings, DND, Battery).
4. (Optional) Phone Settings → Apps → Default apps → **Digital assistant app** → Ultron (Permissions list mein bhi hai). Ab home button ya power button long-press karne par Ultron sunne lagega.

## Kaise use karein
- App khuli ho to bas **"Ultron …"** bolo, ya beech wale **HUD ko tap** karke seedha bolo (wake word ki zaroorat nahi), ya
- **Hands-free ON** karo → phir kisi bhi app mein bolo **"Ultron …"** (jaise Instagram chalate hue "Ultron agli reel").

| Bolo | Kya hoga |
|---|---|
| "Rahul ko call lagao" / "9876543210 pe call karo" | Seedha call |
| "Mummy ko WhatsApp message bhejo" → "Kya message bhejna hai?" → bolo → "Bhej doon?" → "Haan" | Type karke bhej dega |
| "Rahul ko message bhejo ki main late aaunga" | Ek hi baar mein |
| "Instagram kholo", "Camera kholo", "PhonePe open karo" | App khulega |
| "Agli reel", "pichli reel", "like karo" | Reel control |
| "Auto scroll karo 8 second" … "stop" | Har 8 sec mein agli reel |
| "Back jao", "home screen", "torch on", "volume badhao" | Phone control |
| "Type karo hello bhai" | Screen ke text box mein type |
| "Kal ka mausam kaisa hai?", "Aaj India ka match kaun jeeta?" | Online search karke voice mein jawab |
| "Subah 6 baje alarm lagao", "YouTube pe Arijit ke gaane chalao", "Connaught Place ka rasta dikhao" | AI ke tools se |
| "Gaana roko / agla gaana" | Music control |
| "Wifi on", "Bluetooth off", "Data on", "Hotspot", "Location on" | Toggle |
| "Brightness 50", "brightness kam", "Silent mode", "Vibrate", "DND on", "Auto rotate off" | Settings |
| "Screenshot lo", "Phone lock karo", "Recent apps", "Power menu" | System |
| "Selfie lo", "Photo kheecho" | Camera |
| "Notification padho", "WhatsApp messages sunao" | Padh ke sunata hai |
| (call aane pe) "Haan utha lo" / "Kaat do" | Call uthana / kaatna |
| "Battery kitni hai", "Time kya hua" | Turant jawab |
| "Note karo kal 5 baje meeting" / "Mere notes sunao" | Notes |
| "Instagram pe Virat ko search karo" | AI screen padh ke step-by-step karta hai |
| "Yaad rakhna mummy ka naam Sunita hai" / "Main Priya bol rahi hoon" | Mind |
| "Nayi baat" | Conversation reset |

Ultron har jawab mein emotion chunta hai (happy, excited, caring, sad, serious, funny…) aur awaaz ki pitch/speed usi hisaab se badalti hai.

## Settings
- **Awaaz chuno**: phone mein jitni Hindi/Indian awaaz hain unki list — tap karke suno, mard wali chuno.
- **Pitch** slider: left = bhaari awaaz. **Speed** slider.
- **Meri cloned awaaz**: jab ElevenLabs keys build mein hon.
- **Sunna**: Offline (bina beep, hamesha on) ya Google (zyada accurate, internet).
- **Message confirm** aur **call/message announce** on/off.

## Keys (build ke andar)
Project ke root mein `secrets.properties` (git mein nahi jaata):
```
GROQ_API_KEY=gsk_...
ELEVENLABS_API_KEY=...
ELEVENLABS_VOICE_ID=AA997oQKgoifSmUaeVCr
```
Phir build:
```bash
./gradlew assembleRelease
```
Groq free plan mein har model ki limit 8,000 tokens/minute hai. Aam baat-cheet ~2,000 tokens leti hai, online search ~7,500.
Zyada use ho to console.groq.com pe Dev tier le lo.

Code: `app/src/main/java/com/ultron/assistant/`
- `UltronCore.kt` – sunna → samajhna → karna → bolna (fast offline commands + message flow)
- `UltronBrain.kt` – Groq API (phone tools + browser search), har user ki purani baatein
- `Mind.kt` – har user ka alag Mind (yaadein + pichli baat-cheet), `filesDir/minds/<user>.json`
- `PhoneActions.kt` – call, SMS/WhatsApp, apps, alarm, torch, volume, brightness, wifi/bluetooth, camera…
- `UltronAccessibilityService.kt` – swipe, like, back/home, typing, WhatsApp Send
- `Stt.kt` – offline Vosk (lagataar, bina beep) + Google recognizer
- `Speaker.kt` – male/bhaari Android awaaz + ElevenLabs cloned awaaz, emotion ke saath
- `UltronHudView.kt` – animated HUD (DNA helix, rings)
- `UltronNotificationListener.kt` – call/message announce, notifications padhna
