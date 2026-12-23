# Scotland Properties — AI Commuter & Quiet Life Property Agent

A local **Spring Boot 4.1.2 (Java 25) + Docker `llama.cpp` (`gemma-4-E2B-it` & `nomic-embed-text-v1.5`)** web application that scrapes Rightmove and OnTheMarket listings across **all of Scotland** (16 postcode areas), extracts rich architectural and floorplan metadata **once per property** using a local Multimodal Vision/Text LLM, indexes 768-dim vector embeddings in **PostgreSQL 17 + pgvector 0.8.7**, enriches listings with deterministic multi-modal commute routing (**194 Scotland-wide ScotRail stations**, **198 official NTROD timetable nodes / 4,747 direct links**, **15 SPT Glasgow Subway stations**, and **NaPTAN bus stops**), models **Scottish Home Report valuations & Revenue Scotland LBTT/ADS upfront cash**, and provides an interactive web UI with a tool-augmented **AI Chat Assistant** and **Consolidated Daily Scraper**.

For detailed component, ingestion, ranking, chat tool-calling, auth, and database diagrams, see **[ARCHITECTURE.md](ARCHITECTURE.md)**.

---

## High-Level Architecture

```mermaid
flowchart LR
    UI["Web UI / PWA (Alpine.js + Tailwind + SSE)"]
    SEC["Security & Auth (Local Passcode / Optional Cloudflare Zero Trust)"]
    API["Spring Boot 4.1.2 API (Java 25, Virtual Threads)"]
    SCRAPE["Two-Phase Scraper (Rightmove + OTM -> scrape_queue)"]
    RANK["Parallel Ranking & Scottish Domain Engine"]
    AI_CHAT["platform-llama-chat (:8081, NVIDIA GPU CUDA)"]
    AI_EMB["platform-llama-embed (:8082, CPU-only)"]
    DB["PostgreSQL 17 + pgvector 0.8.7"]

    UI --> SEC --> API
    API --> SCRAPE
    API --> RANK
    SCRAPE --> AI_CHAT
    SCRAPE --> AI_EMB
    SCRAPE --> DB
    RANK --> DB
    API --> AI_CHAT
```

---

## Key Capabilities

1. **Two-Stage Decoupled AI Pipeline:**
   - **Stage 1 (Ingestion, Vision Inspection & Vector Indexing):** Scrapes Rightmove (headless Chrome) and OnTheMarket listings into a persistent PostgreSQL `scrape_queue`, downloads and deduplicates photos and floorplans, runs a local multimodal vision + text pass (`gemma-4-E2B-it`), persists structured `ExtractedPropertyMetadata` JSON in **PostgreSQL 17**, and indexes 768-dim semantic chunks (`nomic-embed-text-v1.5`) using **pgvector HNSW + GIN FTS**.
   - **Stage 2 (Dynamic Querying, Scottish Cash Reality & Hybrid Scoring):** Pre-filters properties deterministically (asking price, Scottish upfront cash cap, bedrooms, radius, property type, Partner A & Partner B commute limits, Park & Ride, step-free Category A, rural acreage/gated filters) and scores surviving candidates in parallel from 0 to 100 across Commute or Quiet Life (25 pts), Dynamic Layout & Semantic Criteria (60 pts), and Scottish Value/m² (15 pts).
2. **Two-Phase Persistent Scrape Queue & Live Filtering:**
   - Phase 1 discovery performs 4-stage deduplication (corridor ID, job + queued ID, existing DB snapshot/price delta, and cross-portal bedroom-bucket fuzzy matching) before inserting into `scrape_queue`.
   - Phase 2 processes queued listings asynchronously with **startup auto-resume** (`scrape.auto-resume-queue: true`), pushing live SSE counters while keeping all sidebar filters and AI chat filter updates unlocked. Ranking only runs on load, filter changes, and batch completion (no mid-batch auto-rank churn).
3. **Quiet Life & Whole Scotland Mode:**
   - Supports optional area centre selection — choose **Whole Scotland** to rank the best rural homes across all 16 postcode areas without a radius cutoff.
   - Scores acreage, substantial land, seclusion/privacy, gated entrances, outbuildings, and wood-burning stoves/Agas, using an **O(1) rural fast-path** that skips full multi-modal transit routing when transit is not used.
4. **Scotland-Wide Multi-Modal Transit Engine:**
   - **194 ScotRail stations** (`scotland-transit-network.json`) across Greater Glasgow/Strathclyde, Edinburgh & Lothians, Forth Valley, Fife, Tayside, Aberdeen & Aberdeenshire, Highlands, Ayrshire, Scottish Borders, and Dumfries & Galloway; **15 SPT Glasgow Subway stations**; and **NaPTAN/OSM bus stops**, including official NTROD timetable routing, peak frequency, Park & Ride availability, Category A/B/C step-free accessibility, and **Dual-Commuter (Partner A + Partner B)** routing.
5. **Scottish Home Buying & Workflow Tools:**
   - **Scottish Offers-Over & LBTT/ADS Upfront Cash Calculator:** Models area-specific Offers-Over premiums, lender LTV caps against Home Report valuation, cash-over-Home-Report gap, and Revenue Scotland LBTT (including First-Time Buyer relief and 8% Additional Dwelling Supplement).
   - **Home Report Single Survey Inspector:** Upload a Scottish Home Report PDF (or paste Single Survey text) to extract the chartered surveyor valuation, internal floor area (m²), EPC rating, and Category 2/3 repair warnings.
   - **Postcode-Sector School Catchment & SIMD Intelligence:** Maps Greater Glasgow postcodes to non-denominational and denominational secondary catchments and SIMD deciles, with council-area fallbacks across the rest of Scotland.
6. **Interactive Web UI (`http://localhost:8080`) & AI Chat Assistant:**
   - **Interactive Transit & Catchment Canvas Map**, side-by-side comparison modal (up to 4 homes), shortlist & viewing tracker, and live SSE background scrape progress.
   - **Tool-Calling AI Chat Assistant (`/api/chat` & `/api/chat/stream`):** Queries PostgreSQL (`sql_query`), runs hybrid semantic search (`search_properties`), inspects properties (`get_property_details`), updates UI filters (`apply_filters`), manages shortlists (`update_workflow`), triggers background portal scrapes (`fetch_latest_listings`), and searches the web (`web_search`).
   - **Consolidated Daily Refresh:** Merges per-user schedules (`user_scrape_schedules`) via `DailyScheduleConsolidator` (default cron `0 0 4 * * *` / 4:00 AM daily) to minimize duplicate portal sweeps and record price drops in `property_price_history`.
7. **Multi-User Auth & Optional Cloudflare Tunnel / Zero Trust:**
   - Local passcode auth is enabled by default (`local-auth.enabled: true`), with optional LAN access and ready-to-enable **Cloudflare Zero Trust Access** JWT verification (`cf.access.enabled`). See [CLOUDFLARE_SETUP_GUIDE.md](CLOUDFLARE_SETUP_GUIDE.md) for setup steps.

---

## Prerequisites

1. **Java 25**, **Maven 3.9+**, **Docker Desktop** (for PostgreSQL 17 + pgvector, `llama.cpp` containers, and optional Cloudflare Tunnel), and the shared platform parent (`com.appplatform:platform-app-parent:1.1.1` / `C:\Dev\app-platform\infra\launcher-common.ps1` for launcher scripts).
2. Local `llama.cpp` Docker containers (started automatically by `run-app.ps1`, or manually with `.\start-llama-servers.ps1 -SkipDownload`; Docker is auto-selected when Windows Smart App Control is active, with `-Runtime Native` fallback):
   - **`platform-llama-chat`** (`http://127.0.0.1:8081`) — **NVIDIA GPU (CUDA)** (`--gpus all`, `-ngl 99`, `gemma-4-E2B-it-Q4_K_M.gguf` + `mmproj-F16.gguf`, 8192 ctx, `--flash-attn on`, `q8_0` KV cache, Vision preprocessing at `1280px` floorplan / `768px` photo / batch `4`).
   - **`platform-llama-embed`** (`http://127.0.0.1:8082`) — **CPU-only** (`-ngl 0`, `nomic-embed-text-v1.5.Q8_0.gguf`, 768-dim mean pooling) so 100% of GPU VRAM stays free for Vision/Chat.

---

## Running the Application

### Option 1: Windows Launcher Scripts (Recommended)

- **Local / LAN:** double-click `run-app.cmd` or run:
  ```powershell
  .\run-app.ps1
  ```
- **With Cloudflare Tunnel (optional Zero Trust):** double-click `run-app-tunnel.cmd` (configured via `cloudflare-tunnel.local.properties`; see `cloudflare-tunnel.local.properties.example` and [CLOUDFLARE_SETUP_GUIDE.md](CLOUDFLARE_SETUP_GUIDE.md)).

### Option 2: Manual Docker + Maven

```bash
docker compose up -d
mvn spring-boot:run
```

Then open **`http://localhost:8080`**.

---

## Key Configuration (Environment Variables)

| Variable | Default | Purpose |
| :--- | :--- | :--- |
| `AI_CHAT_PROVIDER` / `AI_EMBEDDING_PROVIDER` | `llamacpp` | Switch AI backend (`llamacpp`, `openai`, `gemini`, `bedrock`, `ollama`) |
| `LLAMACPP_CHAT_URL` / `LLAMACPP_EMBED_URL` | `http://127.0.0.1:8081` / `:8082` | Chat/Vision (GPU) and Embedding (CPU) endpoints |
| `LOCAL_AUTH_ENABLED` | `true` | Enable local passcode session login |
| `LOCAL_ADMIN_USERNAME` / `LOCAL_ADMIN_PASSWORD` | `admin` / `2026` | Local login credentials (override outside dev) |
| `ALLOW_LAN_ACCESS` / `ALLOWED_HOSTS` | `true` / *(empty)* | LAN binding and extra allowed `Host` values (e.g. tunnel domain) |
| `CF_ACCESS_ENABLED` | `false` | Enable Cloudflare Zero Trust JWT verification (`CF_ACCESS_TEAM_DOMAIN`, `CF_ACCESS_AUD`, `ADMIN_EMAILS`) |
| `SCRAPE_AUTO_RESUME_QUEUE` | `true` | Auto-resume pending `scrape_queue` items on startup |
| `WEB_SEARCH_PROVIDER` | `AUTO` | AI chat web search provider (`AUTO`, SearXNG, Brave, or Tavily) |

---

## Logging & Tests

- **Logging:** Extends `platform-logging-starter`'s `logback-platform-base.xml` via [logback-spring.xml](src/main/resources/logback-spring.xml). Full `INFO`/`DEBUG` logs roll to `./logs/property-agent.log`, while console output stays quiet at `WARN+` except for the `INFO` startup confirmation line from `PropertyAgentApplication`.
- **Run tests:**
  ```bash
  mvn test
  ```

---

## Documentation

- [ARCHITECTURE.md](ARCHITECTURE.md) — System architecture, runtime/hardware allocation, two-phase ingestion, ranking pipeline, AI chat tool-calling sequence, auth flow, Flyway schema, caching tables, and REST/SSE endpoints
- [CLOUDFLARE_SETUP_GUIDE.md](CLOUDFLARE_SETUP_GUIDE.md) — Current Cloudflare Tunnel setup, launcher config, and optional Zero Trust Access (Email OTP / Google OAuth)
