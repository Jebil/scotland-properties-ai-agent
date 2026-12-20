# UX Improvement Plan — Glasgow Property AI Agent

**Scope:** Desktop Web, Mobile Web, and Android Offline Companion App  
**Status:** Phases 1–4 **Implemented & Verified** (2026-12-18 — `mvn test` 203/203 passed; Android `testDebugUnitTest assembleDebug` passed)  
**Architecture Context:** Spring Boot 4.1.2 / Java 25 backend, Alpine.js + precompiled `vendor/tailwind.min.css` + custom CSS (`css/ui-polish.css`, `css/card-carousel.css`, `css/dark-mode.css`) under `src/main/resources/static/`, Docker CUDA `llama.cpp` inference (`:8081` chat/vision, `:8082` embeddings — no Ollama), and Kotlin Android WebView shell (`android/`) backed by `LocalBridgeServer` (`127.0.0.1:18080`) + SQLite offline cache.

---

## 1. Executive Summary & Core UX Principles

Recent UI work decluttered the desktop criteria pane and added swipeable photo carousels on property cards. However, inspecting the full web frontend (`src/main/resources/static/index.html`, `js/*.js`, `css/*.css`) and Android companion shell (`android/app/`) reveals significant friction during **property triage**, **side-by-side comparison**, **mobile filtering**, and **offline phone usage**.

This roadmap prioritizes changes into four phased tiers (**P0 → P3**) designed around four principles:

1. **Calm Density** — Put primary decision signals first (asking price, Scottish upfront cash, commute/rural fit, match score, photos) and organize dense detail (Home Report analysis, notes, raw description, vision logs) into scannable tabs.
2. **Thumb-First Mobile & Android** — Eliminate stacked chrome, replace inline accordion push-downs with drawers/sheets, and support natural touch gestures (swipe photos inside modals, horizontal comparison scroll, in-app pinch-to-zoom).
3. **Zero-Surprise Offline Mode** — Never let an Android user tap a PC-only AI/scrape control offline only to receive a 503 failure toast; surface `Home Wi-Fi` requirements upfront and default seamlessly to local filtering/ranking.
4. **Fearless Fast Triage** — Support 1-click Undo toasts for destructive/hide actions, modal-to-modal Next/Prev stepping without losing scroll position, unsaved-note protection, and desktop keyboard shortcuts.

### Non-Negotiable UX Preservations
- **Card Photo Carousel:** Keep the enlarged swipeable **photos-only** carousel on both desktop and mobile cards (no floorplan slides inside card carousels).
- **Separate Profile Criteria:** Keep distinct ranking criteria and defaults for `COMMUTER` vs `QUIET` search profiles.
- **Light & Dark Mode Parity:** Every new component, tab bar, drawer, badge, and overlay must work cleanly in both Light mode and `css/dark-mode.css` Dark mode.

---

## 2. Current UX Friction Audit

| Area | Current Pain Point | Key Affected Files | Priority |
| :--- | :--- | :--- | :--- |
| **Property Detail Modal** | Single giant vertical scroll stacking 8 sections; no touch swipe on modal photos; no Prev/Next property stepping; closing with unsaved notes gives no warning; floorplan/photo zoom opens external tab. | `src/main/resources/static/index.html`, `js/app.js`, `js/state.js` | **P0** |
| **Triage Feedback & Cards** | Hiding a property or deleting a criterion has no Undo; card footer displays up to 7 buttons (`Inspect & HR`, `Commute AI`, `Shortlist`, `Compare`, `Map`, `Hide`, `Portal ↗`) wrapping awkwardly on mobile. | `src/main/resources/static/index.html`, `js/app.js`, `css/ui-polish.css` | **P0** |
| **Search & Bottom Bar Collision** | Separate `Ask AI` semantic search bar, toolbar `Quick Filter`, and bottom-right `💬 Ask AI` FAB create overlapping search concepts; Compare Bar (`z-[65]`), Toast Stack (`z-[65]`), and AI Chat FAB (`z-60`) compete for bottom-right viewport space on phones. | `src/main/resources/static/index.html`, `js/chat.js`, `css/ui-polish.css` | **P0** |
| **Comparison Modal** | Stacks vertically on mobile viewports instead of a scannable side-by-side matrix; lacks visual "winner" highlights for lowest upfront cash, fastest commute, or top score. | `src/main/resources/static/index.html`, `js/app.js` | **P1** |
| **Mobile Filters & Map Sizing** | Tapping `Filters & Budget` (`mobileFiltersOpen`) pushes listings down inline instead of opening a slide-over/bottom drawer; Map/Split views use fixed heights (`h-[32rem]` / `h-80`) rather than viewport-relative sizing; `.ai-chat-*` CSS lives in an inline `<style>` block in `index.html`. | `src/main/resources/static/index.html`, `js/state.js`, `js/map.js`, `css/ui-polish.css`, `sw.js` | **P1** |
| **Android Double Header Chrome** | Native `topSyncBar` (`46dp`) stacks directly above web `<header class="ui-topbar">`, `refreshBanner`, mobile filters card, AI search bar, and toolbar — consuming ~280px+ before the first listing on phones. | `android/.../res/layout/activity_main.xml`, `MainActivity.kt`, `LocalBridgeServer.kt`, `index.html`, `css/ui-polish.css` | **P2** |
| **Offline Capability Signaling** | While offline (`!homeWifiReachable`), PC-only controls (`Ask AI` FAB, `Commute AI`, `Home Report PDF`, `Portal Scraping`, `AI Search`) still look clickable and only fail with an error toast/503 after tapping. | `LocalBridgeServer.kt`, `js/state.js`, `js/api.js`, `index.html` | **P2** |
| **Android Native Chrome & Sharing** | `activity_main.xml` uses dated Android Holo drawables (`presence_offline`, `ic_menu_manage`), unrounded `pendingBadge`, and no inline sync progress bar; `dialog_sync_settings.xml` uses plain `EditText` without Material outlined fields or password toggle; no 1-tap Share summary or in-app zoom lightbox. | `activity_main.xml`, `dialog_sync_settings.xml`, `MainActivity.kt`, `SyncSettingsDialog.kt`, `index.html` | **P2** |
| **Keyboard Speed, Focus & Onboarding** | Desktop lacks keyboard triage shortcuts (`/`, `j`/`k`, `s`, `c`, `?`); modals lack focus trapping and trigger focus restoration; some emoji icon buttons lack `aria-label`; empty/unconfigured states lack a guided setup checklist. | `src/main/resources/static/index.html`, `js/app.js` | **P3** |

---

## 3. Prioritized Phased Implementation Roadmap

### Phase 1 — P0: High-Impact Quick Wins (Modal, Triage & Visual Clarity)
**Goal:** Make browsing, inspecting, and triaging properties dramatically faster and less error-prone with minimal architectural risk.  
**Estimated Effort:** Small–Medium | **Regression Risk:** Low

1. **Tabbed Property Detail Modal** (`index.html`, `js/app.js`, `js/state.js`, `css/ui-polish.css`)
   - Organize the 8 stacked modal sections into a sticky top tab bar with contextual badges:
     - **Overview & Photos** — Photo viewer, price/cash summary strip, key specs, shortlist/compare/share actions, AI vision/rural notes.
     - **Floorplan** — Dedicated floorplan viewer with dimension notes and zoom trigger (shows `"No floorplan"` empty state cleanly when absent).
     - **Costs & Home Report** — Scottish cash breakdown (LBTT, ADS, deposit, survey/legal), Home Report valuation/condition summary, PDF upload & paste controls.
     - **Notes & Commute** — Viewing status selector (`BOOKED`, `VIEWED`, etc.), viewing notes, buyer comments thread, and station/Commute AI breakdown.
   - Persist last active modal tab per session (reset to Overview or keep user preference optionally).

2. **Modal Touch Swipe & Prev/Next Property Stepping** (`index.html`, `js/app.js`)
   - Add `touchstart` / `touchend` horizontal swipe detection on the modal's main photo container (matching `card-carousel` threshold mechanics) so phone users can swipe through full-resolution gallery photos naturally.
   - Add `← Prev` and `Next →` buttons in the modal header (with position indicator, e.g., `4 / 28`) plus `ArrowUp`/`ArrowDown` or `[` / `]` stepping through the currently filtered/ranked list without closing the modal.

3. **Unsaved Notes Guard** (`index.html`, `js/app.js`)
   - Track initial values of `modalViewingNotes`, `modalViewingStatus`, and `newCommentBody` when opening a property.
   - Display a subtle `"Unsaved notes"` pill next to Save when dirty, and ask for quick confirmation (or highlight the Save button) before backdrop-click / Escape dismissal discards edits.

4. **Undoable Triage Toasts** (`index.html`, `js/app.js`)
   - Leverage the existing `triggerToastAction(toast)` hook in `js/app.js` and the toast action button in `index.html` to attach a **5-second `Undo` button** when:
     - Hiding a property (`HIDDEN` status)
     - Removing a property from Shortlist
     - Deleting a custom ranking criterion
   - Optimistically update the list immediately, then restore cleanly if the user taps `Undo`.

5. **Search Cohesion & Bottom-Bar De-Collision** (`index.html`, `css/ui-polish.css`)
   - Clarify search roles visually: keep local **Quick Filter** (`street, postcode, station...`, works offline instantly) prominent in the toolbar, and frame **AI Semantic Search** as an explicit toggle/pill (`Instant Filter` vs `AI Semantic`) or clearly labeled mode so users know why queries behave differently.
   - Fix fixed bottom overlay stacking/offsets (`compareIds` floating bar, toast stack, `.ai-chat-fab`, and `.ai-chat-drawer`) with explicit safe-area margins so Compare Bar + Toast + Chat FAB never overlap on `390px` screens.

6. **Cleaner Card Action Row** (`index.html`, `css/ui-polish.css`)
   - Keep the 3 high-frequency actions visible as clean primary controls on every card: **Inspect**, **Shortlist**, and **Compare**.
   - Move lower-frequency actions (**Commute AI**, **Map**, **Hide**, **Portal ↗**) into compact secondary icon buttons on desktop and a single thumb-friendly **`⋯` More** popover/row on mobile cards, preventing multi-row button wrap.

---

### Phase 2 — P1: Comparison, Mobile Filters & Map Ergonomics
**Goal:** Improve multi-property comparison, mobile filtering flow, map usability, and stylesheet maintainability.  
**Estimated Effort:** Medium | **Regression Risk:** Low–Medium

1. **Winner-Highlighted Side-by-Side Comparison** (`index.html`, `js/app.js`, `css/ui-polish.css`)
   - Replace the vertical stack on narrow viewports with a synchronized horizontal comparison table featuring a **sticky left metric column** (`Price`, `Total Upfront Cash`, `Est. Monthly`, `Home Report Value`, `Match Score`, `Fastest Commute`, `Nearest Station`, `Bedrooms`, `Plot / Outbuildings`, `Viewing Status`).
   - Automatically highlight the **"Best"** cell per comparable numeric metric (lowest upfront cash, fastest commute, highest score) with subtle emerald badges in both Light and Dark mode.

2. **Mobile Slide-Over / Bottom Filter Drawer** (`index.html`, `js/state.js`, `css/ui-polish.css`)
   - Convert the inline `mobileFiltersOpen` block into a fixed backdrop-dimmed slide-over drawer (`max-width: 90vw`) on mobile (`< lg`).
   - Include active filter summary chips with 1-tap `Clear All` and a **sticky bottom CTA button** showing real-time count: `"Show 14 Matching Homes"`.

3. **Viewport-Aware Map & Split View + Result Sync** (`index.html`, `js/map.js`, `css/ui-polish.css`)
   - Replace fixed `h-[32rem]` / `h-80` map sizing with responsive viewport-relative sizing (`min-height: 360px; height: calc(100dvh - 220px)` on `MAP` view, balanced split proportions on `SPLIT`).
   - Add a compact collapsible map legend (score tier pin colors, train stations, flood/school layers) and a **"Center on Results"** action button.
   - Highlight the corresponding map pin when hovering/focusing a property card in `SPLIT` mode.

4. **Stylesheet Hygiene & Dark Mode Token Audit** (`index.html`, `css/ui-polish.css`, `css/dark-mode.css`, `sw.js`)
   - Move the inline `.ai-chat-*` `<style>` block out of `index.html` into `src/main/resources/static/css/ui-polish.css` (or a dedicated `css/ai-chat.css` linked in `index.html` and precached in `sw.js`).
   - Audit all new chat, drawer, tab, and badge styles against `css/dark-mode.css` CSS variables so there are no bright white flashes or low-contrast grey labels in Dark mode.

---

### Phase 3 — P2: Android Companion App Native UX & Offline Polish
**Goal:** Make the Android app feel like a cohesive single-chrome offline-first native app rather than a web page wrapped in a toolbar.  
**Estimated Effort:** Medium–Large | **Regression Risk:** Medium (touches both Kotlin native shell and web bridge contract)

1. **Eliminate Double Top-Bar Chrome** (`MainActivity.kt`, `LocalBridgeServer.kt`, `index.html`, `css/ui-polish.css`)
   - Append a clear User-Agent marker (e.g. `GlasgowPropertyAndroid/1`) in `MainActivity.kt` and expose `isAndroidApp` + `homeWifiReachable` cleanly via `LocalBridgeServer.kt` (`/api/offline/status`).
   - When `ui-android-shell` is active on `<body>`:
     - Hide duplicate web top-bar status/title/admin clutter already represented in native `topSyncBar`.
     - Promote **Profile Mode (`Commuter` / `Quiet`)**, **Search**, and **View Switcher (`List`/`Map`)** into a single compact sub-bar, recovering **~110–140px of vertical above-the-fold space** so the first property card appears immediately.

2. **Offline-Aware Capability Gating** (`LocalBridgeServer.kt`, `js/state.js`, `js/api.js`, `index.html`)
   - Continuously reflect `homeWifiReachable` from `/api/offline/status` into Alpine state.
   - When offline in the Android app (`isAndroidApp && !homeWifiReachable`):
     - Render PC-only features (`Ask AI` chat assistant, `Commute AI`, `Upload Home Report PDF`, `Portal Scraping & DB Admin`, `AI Semantic Search`) as muted with a clear **`Home Wi-Fi`** pill (or show a helpful non-error info sheet explaining what syncs when back home).
     - Automatically lock search input to **Instant Local Filter** (which queries SQLite offline data via `OfflineRanker.kt` with zero latency).

3. **Modernize Native Android Chrome & Sync Settings** (`activity_main.xml`, `dialog_sync_settings.xml`, `MainActivity.kt`, `SyncSettingsDialog.kt`)
   - Replace dated Android Holo drawables (`@android:drawable/presence_offline` / `presence_online` / `ic_menu_manage`) with crisp custom rounded vector icons (connectivity pill dot + Material gear/settings vector).
   - Give `pendingBadge` a rounded pill drawable (`cornerRadius = 999dp`) instead of a flat square block.
   - Add a slim `2dp–3dp` horizontal `ProgressBar` directly beneath `topSyncBar` showing live sync/photo-download progress without opening Settings.
   - Upgrade `dialog_sync_settings.xml` to Material `TextInputLayout` (`Widget.MaterialComponents.TextInputLayout.OutlinedBox`) with a Passcode reveal toggle (`passwordToggleEnabled`) and clearer inline validation/test status chips.
   - Add subtle pull-to-refresh when WebView is at `scrollY == 0` (triggering incremental sync when on Home Wi-Fi) plus a floating web **"↑ Top"** button after scrolling past 4+ cards.

4. **In-App Pinch-to-Zoom Lightbox & 1-Tap Share** (`index.html`, `js/app.js`, `css/ui-polish.css`)
   - Replace `🔍 Full Size ↗` (which kicks Android users out to an external Chrome tab or fails on loopback URLs) with an **in-app fullscreen photo & floorplan lightbox** supporting pinch/double-tap zoom, swipe navigation, and a crisp `✕` close button.
   - Add a **1-Tap Share / Copy** button inside the property header and detail modal using `navigator.share` (with clipboard toast fallback) formatted cleanly: Address, Price (`Offers Over £...`), Match Score, Estimated Cash Needed, Nearest Station, and Rightmove/Zoopla link.

---

### Phase 4 — P3: Power-User Speed, Accessibility & Onboarding
**Goal:** Reward daily power users on desktop and ensure clean accessibility and first-run clarity.  
**Estimated Effort:** Small–Medium | **Regression Risk:** Low

1. **Desktop Keyboard Navigation** (`index.html`, `js/app.js`)
   - Add non-intrusive shortcuts (ignored when focus is inside `<input>`, `<textarea>`, `<select>`, or `contenteditable`):
     - `/` — Focus quick search input
     - `j` / `k` — Highlight next / previous property card
     - `Enter` — Open highlighted property modal
     - `s` — Toggle Shortlist on active card/modal
     - `c` — Toggle Compare on active card/modal
     - `h` — Hide active card (with 5s Undo toast)
     - `?` — Open compact Keyboard Shortcuts reference modal

2. **Modal Focus Management & Full ARIA Coverage** (`index.html`, `js/app.js`)
   - Save `document.activeElement` before opening `selectedProperty`, `showCompareModal`, or `showAdminPage`, move focus into the dialog, cycle Tab within modal bounds, and restore focus to the originating trigger on close.
   - Audit all emoji/icon-only controls (`✕`, `‹`, `›`, `⋯`, `↑`, theme toggle) to ensure descriptive `aria-label` attributes and minimum `44×44px` tap targets on mobile (`pointer: coarse`).

3. **Guided Empty & First-Run States** (`index.html`, `js/app.js`)
   - Replace bare empty-state text with actionable 3-step cards:
     - **Web (No Results / Empty DB):** Clear active filters CTA, or link to Scraping / Area Setup.
     - **Android (First Launch / 0 Cached Homes):** `1. Tap ⚙️ Settings` → `2. Enter PC URL & Passcode on Home Wi-Fi` → `3. Tap Sync to store homes & photos offline`.

---

## 4. Technical Guardrails & Regression Constraints

Every UX implementation PR/commit MUST obey these existing repository safeguards:

1. **`FrontendAssetsRegressionTest` Precompiled Tailwind Rule** (`src/test/java/com/glasgow/propertyagent/FrontendAssetsRegressionTest.java`):
   - Every static `class="..."` and single-quoted `:class="..."` token in `src/main/resources/static/index.html` is checked against `src/main/resources/static/vendor/tailwind.min.css`.
   - **Rule:** Either reuse Tailwind utilities already present in `vendor/tailwind.min.css`, OR name new custom classes with prefixes **`ui-`** (defined in `css/ui-polish.css`), **`card-carousel`** (defined in `css/card-carousel.css`), or **`ai-chat`** (explicitly exempted by the test — avoid inventing unexempted prefixes).
   - **Also enforced by `FrontendAssetsRegressionTest`:**
     - Keep `.via-*` rules before `.to-*` rules in `vendor/tailwind.min.css` (do not edit `tailwind.min.css` casually).
     - Keep `src/main/resources/static/img/placeholder.svg` (never reference `/placeholder.jpg`).
     - Never use `@keydown.enter.prevent="if (!$event.shiftKey)` (must allow Shift+Enter newlines).
     - Modals must maintain `z-[70]` (above `z-60` chat FAB/drawer), `role="dialog"`, and `aria-modal="true"`.
     - Home Report `<input type="file">` must retain `class="sr-only"`.
2. **Backend & Admin Tests** (`AdminRailFeedAndSecurityTest.java`, controller/security tests):
   - Preserve expected API endpoints, roles, and structural HTML markers in `index.html`.
3. **Service Worker Cache Busting** (`src/main/resources/static/sw.js`):
   - Increment `CACHE_NAME` (currently `'glasgow-homes-shell-v3'`) whenever modifying `index.html`, JS, or CSS, and add any newly created stylesheet/image paths to `SHELL_ASSETS`.
4. **Android Bundled Web Assets** (`android/app/build.gradle.kts`):
   - Gradle's `syncWebAssets` task copies `src/main/resources/static` (excluding `sw.js`) into `android/app/src/main/assets/www` on `preBuild`. Always run Android unit tests + APK assembly after editing web assets.
5. **LocalStorage State Versioning** (`src/main/resources/static/js/state.js`):
   - Current key: `PANES_STORAGE_KEY = 'glasgow_property_panes_v2'`. Bump only when changing default pane visibility booleans.

---

## 5. Verification & QA Matrix

### Automated Verification (Run After Each Phase)
- **Backend & Frontend Regression Suite:**
  ```powershell
  mvn test
  ```
  Must pass 100%, including `FrontendAssetsRegressionTest` and `AdminRailFeedAndSecurityTest`.
- **Android Unit Tests & APK Build:**
  ```powershell
  cd android
  .\gradlew.bat testDebugUnitTest assembleDebug
  ```
  Must pass all JVM tests (including `OfflineRankerTest`) and produce `android/app/build/outputs/apk/debug/app-debug.apk`.

### Manual & Visual QA Checklist
| Scenario | What to Verify |
| :--- | :--- |
| **Desktop Web (`1440×900`)** | Light & Dark modes; modal tabs + Prev/Next stepping + unsaved-notes prompt; Undo toast on Hide; winner highlights in Compare matrix; keyboard shortcuts (`/`, `j`/`k`, `?`); `LIST` / `SPLIT` / `MAP` height & card-pin hover sync. |
| **Mobile Web (`390×844`)** | Card carousel swipe (photos only, no floorplan); `⋯` card overflow menu; slide-over Filter Drawer with `"Show N Matching Homes"` sticky CTA; modal photo touch swipe; zero overlap between Compare Bar, Toast Stack, and Chat FAB. |
| **Android App — Home Wi-Fi** | Unified header height (`ui-android-shell`); crisp Material icons + rounded `pendingBadge`; slim inline sync progress bar; Material outlined `SyncSettingsDialog` + password toggle; in-app lightbox pinch-zoom; 1-tap Share. |
| **Android App — Offline / Airplane Mode** | `Home Wi-Fi` badges on PC-only controls (`Ask AI`, `Commute AI`, `Home Report PDF`, `Admin`); instant local search works; Shortlist / Hide / Notes mutations increment `pendingBadge` and replay cleanly once back on Home Wi-Fi. |
