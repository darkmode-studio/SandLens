# SandLens

Next-generation media discovery & 1-tap share app built with a **Warm Cream & Deep Teal** tactile neumorphic UI and a **Vercel TypeScript Edge Proxy** (zero phone-side HTML scraping).

## Structure
- `edge-proxy/` — Vercel serverless API (`/api/search`) fanning out to Openverse, Wikimedia, Pexels, Unsplash, Pixabay, and Google CSE.
- `android-app/` — Kotlin + Jetpack Compose Android app (`com.darkmodestudio.sandlens`) with Room, Coil 3, `UrlSafety` SSRF guard, and `ShareHelper` (`ACTION_SEND` + optional EXIF strip).
