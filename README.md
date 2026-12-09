# Ultron – Voice Assistant (Android)

Poori tarah voice se chalne wala assistant. Hindi / Hinglish / English samajhta hai, emotion ke saath bolta hai,
aur phone par kaam karta hai.

## v5.8 — pehle jaisa sunna + noise cancellation
- **Sunna wapas v5.2 jaisa**: v5.3–5.7 ke saare awaaz-filter hata diye; dheemi/door ki awaaz bhi pakadta hai (insaani-awaaz jaanch, sakht server filter, do-kadam
  sunna). Wajah: zyada clips + do-kadam se Groq ki free limit bhar jaati thi, aur app 5 minute ke liye kamzor offline
  engine pe chala jaata tha. Ab rate-limit (429) par offline engine pe nahi jaata.
- Server ko phir se example sentence diya (Roman Hinglish, saaf command), naye shabdon ke saath taaki "aaj mausam" ko
  "Instagram" na sune. Agar sirf example jaisa text bane (shor se), to ek baar bina example ke jaanchta hai — "Ultron"
  na mile to nahi jaagta.
- **Noise cancellation** (Settings → Sunna, default ON): mic phone ke call-mode mein chalta hai jahan phone ki apni noise
  cancellation hoti hai, aur pankhe/AC/traffic ki bhinbhinahat (100 Hz se neeche) kaat di jaati hai.
- Test: 5 awaazein × 6 command (saaf, door se, pankhe ke shor mein) — sab "Ultron" ke saath sahi text; shor/baat-cheet
  par 0 baar "Ultron".

## v5.7 — command phir se achhe se sunta hai
- v5.3 ke shor-filter bahut sakht the, isliye asli command bhi chhoot jaate the. Ab:
  - Phone par awaaz ki had kam ki (door se / dheere bola bhi pakdta hai), insaani-awaaz wali jaanch dheeli ki
    (sirf hiss, khatkhat, click rokta hai).
  - Server par kam-bharose wala text phenkna lagbhag band (sirf saaf kachra hatata hai).
  - "Ultron" ke aur roop: Alton, Ultrone, उल्ट्रान, उल्ट्राउन, पुल्ट्रान, Urdu lipi (الٹرون).
  - **Do-kadam sunna**: pehle tez model pakka karta hai ki "Ultron" bola gaya (shor se ye kabhi nahi banta), phir bada
    model Hindi mein poora command dobara sunta hai — "ममी को कॉल करो", "टॉर्च ऑन कर दो" jaise shabd sahi aate hain.
  - Bina "Ultron" ke jo suna, wo screen par dikhta hai: `Suna: "…" — pehle 'Ultron' boliye`.
- Test (5 alag awaazein; saaf, door se/dheere, pankhe ke shor mein): "Ultron" 30/30 pakda, shor/baat-cheet par 0/11 baar jaaga.

## v5.6 — speaker call aur creator
- **Call seedha speaker par**: "Rahul ko call lagao" → call lagte hi speaker on (dialer ko speaker se shuru karne ko kehta hai,
  aur na ho to Accessibility call screen par Speaker button dabata hai; pehle se on ho to dobara nahi dabata). WhatsApp voice
  call aur Ultron se uthayi gayi call ("haan, utha lo") bhi speaker par.
- **Ultron ko kisne banaya**: koi bhi poochhe — "Mujhe Sadiq Khan ne banaya hai, Garhwa, Jharkhand se. Unka YouTube channel
  hai Blacky Series Chill" (Instagram: sadiq_khan0921). Ye jaankari server par hai (`CREATOR_INFO`), badalne ke liye naya APK nahi chahiye.
  "Sadiq kaun hai?" poochhne par London ke mayor nahi, apne creator ke baare mein batata hai.

## v5.5 — dil se baat
- **Asli emotion wali awaaz**: baat-cheet ke jawab ab ElevenLabs ke expressive model (eleven_v3) se bolte hain — khushi mein
  sach mein khush, dukh mein dheemi aur narm awaaz, aur zarurat ho to hasna [laughs], muskurana [chuckles], aah [sighs],
  dheere bolna [whispers]. Ye tag padhe nahi jaate, awaaz mein sunai dete hain. (Thoda dheema: ~1.5–2 second.)
- Chhote kaam wale jawab ("Instagram khol raha hoon") tez model (turbo) se, taaki turant bolein.
- Dimaag ko sikhaya: pehle react kare jaise dost karta hai ("Arre wah!", "Uff…", "Arey yaar"), aur user ke mood ke hisaab se bole.
- Expressive model kabhi fail ho to apne aap tez model se bolta hai; awaaz kabhi band nahi hoti.

## v5.4 — call announcement theek
- **Call aate hi naam bolta hai**: ab phone ki ghanti seedhe phone system se pakdi jaati hai (pehle sirf dialer ki notification
  se, jo har brand — Samsung, Xiaomi, Oppo, Vivo — par alag hoti hai, isliye kai phones par announce hota hi nahi tha).
  Contact mein naam ho to naam ("Rahul ka call aa raha hai. Uthaun?"), warna "Anjaan number 98765 43210".
- Bolte waqt ringtone dheemi ho jaati hai taaki naam sunai de, phir wapas poori. Koi jawab na de to 7 second baad ek baar aur bolta hai.
- "Haan / utha lo" → call uthata hai, "Nahi / kaat do" → kaat deta hai. Aap khud utha lo ya kaat do to Ultron turant chup.
- WhatsApp call bhi announce hoti hai (Notification access chahiye); outgoing WhatsApp call ko ab galti se "call aa raha hai" nahi bolta.
- Nayi permission: **Phone** (call ki ghanti aur number jaanne ke liye). App kholte hi maangega — Allow dabaiye.

## v5.3 — shor sun ke nahi bolta
- **Bina "Ultron" bole kuch nahi**: pehle pankhe, hiss, music ya khatkhat ki awaaz par server galti se
  "Ultron, Instagram kholo" likh deta tha (Whisper ko diya example sentence hi likh deta tha), aur Ultron khud bol padta tha.
  Ab server ko koi example nahi diya jaata, aur kam-bharose wala text phenk diya jaata hai. Test: pankha, hiss, white noise,
  music, khatkhat, ulti awaaz, bheed — kisi mein "Ultron" nahi aaya; asli "Ultron" 4/4 pakda (shor ke saath bhi).
- **Sirf insaani awaaz server tak**: phone ab dekhta hai ki aawaz mein gale ki awaaz (pitch) hai ya nahi. Khatkhat, taali,
  pankha, hiss, traffic bheje hi nahi jaate.
- **Naam ki pakki pehchaan**: sirf "Ultron" (aur Altron, उल्ट्रॉन jaise iske roop) se jaagta hai. "Ultra HD", "button",
  "Alton", "patron" jaise shabd ab nahi jagaate.
- App ka icon ab Ultron ki photo hai, har launcher shape mein fit (v5.2).

## v5.1
- **Sabke liye ek hi awaaz**: Ultron hamesha aapki chuni hui ElevenLabs awaaz (Krishna, `AA997oQKgoifSmUaeVCr`) mein bolta hai.
  App se awaaz chunne, pitch aur speed ke saare options hata diye. Settings mein sirf "▶ Ultron ki awaaz suno".
- Chhote, baar-baar aane wale jawab ("Haan Boss, boliye?", "Ho gaya") phone pe save ho jaate hain: turant bajte hain aur
  ElevenLabs ki limit dobara kharch nahi hoti.
- Internet/server na ho ya ElevenLabs ki limit khatam ho jaaye, tabhi ek fixed mard ki phone awaaz bolti hai (taaki Ultron chup na ho).

## v5 mein naya
- **Sahi sunna (Whisper)**: phone khud pehchanta hai ki aap kab bol rahe ho (bina beep, mic hamesha on), aur sirf wahi
  hissa server ko bhejta hai jahan Groq Whisper use text banata hai. "Ultron", Hinglish, English shabd aur app ke naam
  sahi pakadta hai. Test: offline engine ne "Ultron" 4 mein se 0 baar pakda, Whisper ne 4/4 (0.3–0.7 second).
  Server na ho ya busy ho to apne aap offline engine pe chala jaata hai.
- **App band hone ke baad bhi sunta hai**: app kholte hi background listening chalu ho jaati hai (notification dikhta hai).
  Recents se app hatane par bhi chalta rehta hai, phone restart hone ke baad Accessibility service ise phir chalu karti hai
  (Android mana kare to "Ultron so raha hai — tap karo" notification aata hai). Band karna ho to notification mein **Stop**
  ya **Hands-free** button.
- Permissions mein naya: **Autostart / background allow** (Xiaomi, Oppo, Vivo, Realme… inke bina ye phone background app band kar dete hain).

## v4 mein naya — sab kuch backend pe
- App mein ab **koi API key, voice ID ya cloned-voice setting nahi** hai. Groq (dimaag) aur ElevenLabs (awaaz) ki keys
  sirf **Ultron backend** (Cloudflare Worker, free) mein rehti hain — APK kholne par bhi key nahi milegi.
- Kaunsa AI model, rate limit pe doosra model, kaunsi awaaz — sab backend decide karta hai. Badalne ke liye naya APK nahi chahiye.
- Backend ka address app GitHub repo ki `config/ultron.json` file se padhta hai.
- Backend band ho to: phone wale commands (call, apps, torch, reels…) chalte rehte hain, aur awaaz phone ki male awaaz pe aa jaati hai.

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

## v2 mein naya
- **Naya HUD interface**: purple DNA helix + gol circles. Ultron bolta hai to core hilta/chamakta hai, sunta hai to aapki awaaz pe react karta hai, sochta hai to rings tez ghoomti hain, chup ho to dheere-dheere saans leta rehta hai.
- **Profile button**: naam, Ultron aapko kya bulaye, apne baare mein, aur baat karne ka lehja. Ultron isi andaaz mein baat karta hai.
- **Bina beep, bina on/off**: offline Hindi engine mic ko lagataar sunta rehta hai.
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
- **Awaaz**: sabke liye ek hi (Ultron ki ElevenLabs awaaz). Koi option nahi.
- **Sunna**: Offline (bina beep, hamesha on) ya Google (zyada accurate, internet).
- **Message confirm** aur **call/message announce** on/off.

## Backend
Abhi chal raha hai: **https://ultron.gdesi3140.workers.dev** (Cloudflare worker `ultron`). Isme `GROQ_API_KEY`,
`ELEVENLABS_API_KEY`, `APP_TOKEN` secret hain aur `ELEVENLABS_VOICE_ID`. Address `config/ultron.json` mein hai.

### Naya backend lagana ho to (~10 minute, free)
Saari keys yahan jaati hain, app mein nahi.
1. https://dash.cloudflare.com pe free account banao.
2. **Workers & Pages → Create → Create Worker** → naam `ultron-backend` → **Deploy**.
3. **Edit code** → sab mita ke [`backend/worker.js`](backend/worker.js) ka poora code paste karo → **Deploy**.
4. Worker ki **Settings → Variables and Secrets → Add** (type: **Secret**):
   | Naam | Value |
   |---|---|
   | `GROQ_API_KEY` | Groq key (`gsk_...`) — zaroori |
   | `APP_TOKEN` | App ka token (APK ke saath diya gaya) — zaroori |
   | `ELEVENLABS_API_KEY` | ElevenLabs key — Ultron ki apni awaaz ke liye |
   | `ELEVENLABS_VOICE_ID` | (optional) doosri awaaz; default `AA997oQKgoifSmUaeVCr` |
5. Browser mein `https://ultron-backend.<aapka-naam>.workers.dev/health` kholo → `{"ok":true,"brain":true,...}` dikhna chahiye.
6. GitHub pe `config/ultron.json` edit karo:
   ```json
   { "backend": "https://ultron-backend.<aapka-naam>.workers.dev" }
   ```
   Commit karo. App 5–10 minute mein (ya band karke kholne par) naya address utha lega.

CLI se bhi kar sakte ho: `cd backend && npx wrangler deploy` aur `npx wrangler secret put GROQ_API_KEY` (aur baaki).

Groq free plan: har model 8,000 tokens/minute. Aam baat ~2,000 tokens, online search ~7,500.
Limit aaye to backend apne aap doosra model (`gpt-oss-20b`, `qwen`) use karta hai.

## APK build
`secrets.properties` (git mein nahi jaata) mein sirf `ULTRON_APP_TOKEN=...` (backend ke `APP_TOKEN` jaisa). Phir:
```bash
./gradlew assembleRelease
```
Code: `app/src/main/java/com/ultron/assistant/`
- `UltronCore.kt` – sunna → samajhna → karna → bolna (fast offline commands + message flow)
- `UltronBrain.kt` – backend se baat (phone tools + browser search), har user ki purani baatein
- `Backend.kt` – backend ka address (GitHub config se) aur awaaz
- `backend/worker.js` – server: Groq + ElevenLabs keys, model fallback
- `Mind.kt` – har user ka alag Mind (yaadein + pichli baat-cheet), `filesDir/minds/<user>.json`
- `PhoneActions.kt` – call, SMS/WhatsApp, apps, alarm, torch, volume, brightness, wifi/bluetooth, camera…
- `UltronAccessibilityService.kt` – swipe, like, back/home, typing, WhatsApp Send
- `Stt.kt` – offline Vosk (lagataar, bina beep) + Google recognizer
- `Speaker.kt` – Ultron ki ek fixed awaaz (backend/ElevenLabs), chhote jawab cache, emergency mein fixed phone awaaz
- `UltronHudView.kt` – animated HUD (DNA helix, rings)
- `UltronNotificationListener.kt` – call/message announce, notifications padhna
