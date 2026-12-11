# GlassPlayer — Beginner's Baby-Step Setup Guide

A plain-English, zero-jargon walkthrough so anyone can go from download to watching 4K HDR movies in under 5 minutes — **zero TV-remote typing**.

---

## First: What Is Free vs. What Costs Money?

| Piece | Cost | Why You Need It |
| :--- | :--- | :--- |
| **GlassPlayer App** | **100% Free** | The 4K HDR TV player itself (open-source, no account, no ads). |
| **TMDB Account** | **100% Free** | Loads movie posters, official logos, trailers, cast & ratings. |
| **Real-Debrid** | **~€3–€4 / month** *(prepaid, NO auto-renew)* | High-speed 4K streaming servers so movies play instantly with zero buffering. |

> **Real-Debrid NEVER auto-renews.** You buy a prepaid pass (for example, **30 days for €4** or **180 days for €16** — about $2.90/month). When your days run out, it simply stops until you choose to top up again. No hidden subscriptions!

---

## Step 0 · Install GlassPlayer on Your TV Box *(1 Minute — No Play Store Needed)*

![Step 0 · Install GlassPlayer via Downloader](setup/step0_install.jpg)

Works on **Google TV Streamer, Chromecast with Google TV, Onn 4K / 4K Pro, Nvidia Shield, Sony/TCL/Hisense Android TVs, and Fire TV**.
*(Using a Samsung or LG Smart TV? Plug any of those HDMI streaming boxes into your TV.)*

1. On your TV box, install the free app called **Downloader by AFTVnews** (orange icon):
   - **Google TV / Android TV / Nvidia Shield / Onn 4K:** Open the **Google Play Store** → search **Downloader**.
   - **Amazon Fire TV:** Open the **Amazon Appstore** → search **Downloader**.
2. In your device's Settings, allow **Install unknown apps** for **Downloader**.
3. Open **Downloader** and enter:
   `https://github.com/usegreymatter/glassplayer/releases/latest`
   *(Tip: You can also shorten that link at [aftv.news](https://aftv.news) to get a 6-digit number you just type like a TV channel!)*
4. Scroll down to **Assets**, tap **`app-release.apk`**, and tap **Install**.
5. **Done forever with Downloader** — future updates install in 1 click right from the **Update Now** banner on GlassPlayer's Home screen.

---

## Step 1 · Create & Pay for Real-Debrid, Then Copy Your Key *(2 Minutes)*

![Step 1A · Pick a Prepaid Real-Debrid Pass](setup/step1a_real_debrid_payment.jpg)

Do this right on your **phone**:

1. Open your phone browser and go to **https://real-debrid.com**.
2. Tap **Sign Up**, create an account, and click the confirmation link in your email.
3. Log in and tap **Premium Offers** in the top menu.
4. Pick a prepaid pass:
   - **15 Days — €3** *(great to test it out)*
   - **30 Days — €4**
   - **90 Days — €9**
   - **180 Days — €16** *(best value — ~$2.90/month)*
5. Pay with **Visa / Mastercard / Apple Pay / Amazon Pay / Crypto** *(one-time prepaid payment — zero auto-renewal)*.

![Step 1B · Copy Your Real-Debrid API Key](setup/step1b_real_debrid_key.jpg)

6. Once your account shows **Premium**, open **https://real-debrid.com/apitoken** on your phone.
7. Tap **Copy** next to your **API Private Token**.

> **One-Wi-Fi Rule:** Every TV, phone, and profile inside your **same house / same Wi-Fi** can safely share one Real-Debrid key. Just don't stream on two *different* internet connections (like home Wi-Fi + cellular data) at the exact same time.

---

## Step 2 · Get Your Free TMDB Key *(1 Minute)*

![Step 2 · Get a Free TMDB Key](setup/step2_tmdb_key.jpg)

Still on your **phone**:

1. Go to **https://www.themoviedb.org/signup** and create a free account (verify your email).
2. Tap your **Profile Circle** (top right) → **Settings** → **API** (left menu).
3. Tap **Create** → choose **Developer** → accept the terms.
4. Fill in the short personal-use form:
   - **Type of Use:** `Personal`
   - **Application Name:** `GlassPlayer`
   - **Application URL:** `http://localhost`
   - **Summary:** `Personal home TV media player`
5. Tap **Submit** — your free **API Key** appears right away!

---

## Step 3 · Scan the TV QR Code & Paste Everything from Your Phone *(30 Seconds)*

![Step 3 · Scan QR & Paste on Your Phone](setup/step3_qr_setup.jpg)

Make sure your **phone and TV are on the same Wi-Fi**:

1. Open **GlassPlayer** on your TV → open **Settings** (gear icon on the left rail) → **Setup & QR**.
2. Point your **phone camera** at the QR code on your TV and tap the link that pops up.
3. Paste your 3 items into the form on your phone:
   - **Real-Debrid API Key** *(from Step 1)*
   - **TMDB API Key** *(from Step 2)*
   - **Addon URL** *(your Stremio / AIOStreams manifest URL — the connector that finds stream links; if a friend shared GlassPlayer with you, ask them which addon URL they use)*
4. Tap **Save to TV**.

---

## Done! Press Play & Enjoy 4K HDR

![Done! · Press Play & Enjoy 4K HDR](setup/step4_ready_4k.jpg)

Press **Back** on your TV remote to return to Home, pick any movie or show, and press **▶ Play**!

- **100% Private:** Your keys are encrypted locally on your TV using Android Keystore AES-GCM (`allowBackup="false"`).
- **1-Click Updates:** Whenever a new version releases, tap **Update Available → Install in Settings** right on your TV.
