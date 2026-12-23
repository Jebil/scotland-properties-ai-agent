# Scotland Properties AI Agent — Architecture & Flows

This document describes the system architecture, ingestion pipeline, ranking engine, AI chat tool-calling loop, authentication flow, data model, and caching strategy for **Scotland Properties AI Agent**.

---

## 1. System Architecture Overview

```mermaid
flowchart TB
    subgraph Client["Browser / PWA Client"]
        UI["index.html (Alpine.js + Tailwind CSS)"]
        JS["app.js, map.js, chat.js, workflow.js, api.js, state.js"]
        SW["sw.js (Service Worker Shell Cache)"]
        SSE["SSE EventSource (Live Scrape Status & Queue)"]
        UI --> JS
        JS --> SW
        SSE --> JS
    end

    subgraph Edge["Access & Security Layer"]
        CF["Cloudflare Tunnel (Optional)"]
        SH["SecurityHeadersFilter"]
        LRG["LocalRequestGuardFilter"]
        CFA["CloudflareAccessAuthFilter + CloudflareAccessJwtVerifier"]
        LSA["LocalSessionAuthService"]
        CTX["RequestUserContext"]
        CF --> SH
        SH --> LRG
        LRG --> CFA
        LRG --> LSA
        CFA --> CTX
        LSA --> CTX
    end

    subgraph App["Spring Boot 4.2.1 Backend (Java 25, Virtual Threads)"]
        subgraph Controllers["REST & SSE Controllers"]
            PAC["PropertyAgentController"]
            CC["ChatController"]
            BWC["BuyerWorkflowController"]
            UPC["UserProfileController"]
            LAC["LocalAuthController"]
            AC["AdminController"]
        end

        subgraph Ingestion["Two-Phase Ingestion & Scraping"]
            SJC["ScrapeJobCoordinator"]
            RSS["RightmoveScraperService"]
            RPC["RightmovePortalClient"]
            OTM["OnTheMarketPortalClient"]
            PIP["PropertyIngestionPipeline"]
            SQS["ScrapeQueueService"]
            PMS["PropertyMediaService"]
        end

        subgraph Domain["Ranking & Scottish Domain Engines"]
            SCS["StationCommuteService"]
            RJR["ScotRailJourneyRouter"]
            PSE["PropertyScoringEngine"]
            SOL["ScottishOfferAndLbttService"]
            SSA["ScotlandSchoolAndAreaService"]
            HRA["HomeReportAnalyzerService"]
            CAS["CommuteAdvisoryService"]
            PHS["PriceHistoryService"]
        end

        subgraph AI["AI & Semantic Search"]
            OAS["OllamaAgentService"]
            CHAT["ChatAssistantService"]
            CTSR["ChatToolSchemaRegistry"]
            PES["PropertyEmbeddingService"]
            HME["HeuristicMetadataExtractor"]
            WSC["WebSearchClient"]
            RSE["ReadOnlySqlExecutor"]
        end

        subgraph Sched["Scheduling"]
            PDFS["PropertyDailyFetchScheduler"]
            DSC["DailyScheduleConsolidator"]
            USS["UserScrapeScheduleService"]
        end
    end

    subgraph Data["Storage & Caching"]
        subgraph PG["PostgreSQL 17 + pgvector 0.8.7"]
            T1["indexed_properties"]
            T2["property_embeddings (HNSW + GIN FTS)"]
            T3["scrape_queue, scrape_job_requests, scrape_coverage_envelopes"]
            T4["property_price_history"]
            T5["app_users, user_property_state, user_property_comments"]
            T6["user_preferences, user_saved_stations, user_scrape_schedules"]
        end

        subgraph Cache["Bounded Caffeine Caches"]
            C1["PropertyMetadataCache (25,000 entries)"]
            C2["parsedListCache (50,000 entries)"]
            C3["criteriaBatchCache (250 + single-flight lock)"]
            C4["Target Transit Anchor Cache"]
        end

        subgraph Disk["Local Disk"]
            D1["data/property-images/"]
            D2["data/transit-cache/"]
            D3["scotland-transit-network.json"]
            D4["logs/property-agent.log"]
        end
    end

    subgraph External["Local AI Containers & External Data"]
        LC["platform-llama-chat (:8081, NVIDIA GPU CUDA -ngl 99, gemma-4-E2B-it + mmproj-F16)"]
        LE["platform-llama-embed (:8082, CPU-only -ngl 0, nomic-embed-text-v1.5 768-dim)"]
        EXT_RM["Rightmove (Headless Chrome)"]
        EXT_OTM["OnTheMarket"]
        EXT_PC["api.postcodes.io"]
        EXT_OSM["OpenStreetMap Overpass / NaPTAN"]
        EXT_NR["Network Rail NTROD Timetable"]
    end

    JS -->|"HTTPS / HTTP REST + SSE"| Edge
    CTX --> Controllers

    PAC --> SCS
    PAC --> PSE
    PAC --> OAS
    PAC --> SJC
    PAC --> RSS
    PAC --> PHS
    PAC --> C1
    CC --> CHAT
    BWC --> HRA
    AC --> SJC

    PDFS --> DSC
    DSC --> USS
    PDFS --> RSS
    SJC --> RSS
    RSS --> RPC
    RSS --> OTM
    RSS --> PIP
    RSS --> SQS
    PIP --> PMS
    PIP --> OAS
    PIP --> PES
    PIP --> SCS

    SCS --> RJR
    SCS --> C4
    PSE --> SOL
    PSE --> SSA
    PSE --> PES
    PSE --> C2
    PES --> C3

    CHAT --> CTSR
    CHAT --> RSE
    CHAT --> PES
    CHAT --> WSC
    CHAT --> LC
    OAS --> HME
    OAS --> LC
    PES --> LE

    RPC --> EXT_RM
    OTM --> EXT_OTM
    SCS --> EXT_PC
    SCS --> EXT_OSM
    RJR --> EXT_NR

    PIP --> T1
    PIP --> T4
    PES --> T2
    SQS --> T3
    BWC --> T5
    UPC --> T6
    RSE --> PG
    PMS --> D1
    SCS --> D2
    SCS --> D3
    App --> D4
```

---

## 2. Two-Phase Ingestion & Persistent Queue Flow

Scraping is split into a **Phase 1 Discovery** pass (fast, deduplicated, persisted to `scrape_queue`) and a **Phase 2 Processing** pass (media download, transit enrichment, local Vision/Text LLM extraction, and `pgvector` indexing). Filters in the UI stay unlocked while Phase 2 runs in the background.

```mermaid
flowchart TD
    TRIG["Trigger: Manual UI / AI Chat / Daily Consolidated Scheduler / Startup Auto-Resume"]
    COV["ScrapeJobCoordinator: Check Coverage Envelopes"]
    PRE["Preload existingSnapshots (indexed_properties) and QUEUED IDs (scrape_queue)"]

    subgraph P1["Phase 1: Discovery & 4-Stage Deduplication"]
        CORR["Resolve Corridors (Radius around target OR Whole Scotland 16 postcode areas)"]
        FETCH["Fetch Rightmove (Headless Chrome) & OnTheMarket Search Pages"]
        D1["1. Corridor ID Dedupe (seenIdsInCorridor)"]
        D2["2. Job + Existing Queue ID Dedupe (seenIdsInJob)"]
        D3["3. DB Snapshot Check (existingSnapshots -> price delta + last_seen_at)"]
        D4["4. Cross-Portal Fuzzy Dedupe (bedroom buckets: RM vs OTM)"]
        ENQ["Persist New Candidates to scrape_queue (status: QUEUED, upsert by listing_id)"]
        CORR --> FETCH --> D1 --> D2 --> D3 --> D4 --> ENQ
    end

    subgraph P2["Phase 2: Enrichment, Local AI & Indexing"]
        INP["Mark scrape_queue IN_PROGRESS"]
        MEDIA["Download Photos & Floorplans (PropertyMediaService) + Filter Informative Photos"]
        TRANSIT["Async Station Match + Bus/NaPTAN Lookup"]
        LLM["Local llama.cpp (:8081) Vision + Text Extraction (gemma-4-E2B-it)"]
        SAVE["Upsert indexed_properties + Record property_price_history"]
        EMBED["Generate 768-dim Chunks (:8082 nomic-embed-text-v1.5) -> property_embeddings"]
        DONE["Mark scrape_queue COMPLETED (or FAILED on error)"]
        INP --> MEDIA --> TRANSIT --> LLM --> SAVE --> EMBED --> DONE
    end

    SSE["SSE Broadcast: Live Progress & Total Indexed Count (no mid-batch auto-rank)"]
    FINISH["Batch Complete -> UI Triggers Final POST /api/properties/rank"]

    TRIG --> COV --> PRE --> CORR
    ENQ --> INP
    DONE -->|"Next Queued Item"| INP
    DONE --> SSE
    DONE -->|"Queue Empty"| FINISH
```

---

## 3. Dynamic Ranking & Scoring Pipeline Flow

Ranking (`POST /api/properties/rank`) is deterministic, cache-first, and runs in parallel across surviving candidates without calling the chat/vision LLM.

```mermaid
flowchart TD
    REQ["POST /api/properties/rank (SearchFilterRequest)"]
    SQL["JDBC Projection Query (excludes bulky llm_response_log)"]
    WF["Batch Load Per-User BuyerWorkflowState (zero N+1)"]

    subgraph PREFILTER["Sequential Pre-Filters"]
        PF1["Workflow Tab (ALL / SHORTLISTED / HIDDEN)"]
        PF2["Property Types, Price Cap, Min Bedrooms"]
        PF3["Radius Filter (skipped in Whole Scotland mode)"]
        PF4["Station Free Parking / Step-Free Category A (Commuter mode only)"]
        PF1 --> PF2 --> PF3 --> PF4
    end

    PAR["Evaluate Surviving Candidates (parallelStream if >= 64 rows)"]

    subgraph EVAL["Per-Candidate Evaluation"]
        META["PropertyMetadataCache (25,000): Parse metadata_json FIRST for VISION_LLM/TEXT_LLM rows"]
        HEUR["Fallback: HeuristicMetadataExtractor + Legacy Rural Enrichment"]
        MODE{"searchMode == RURAL_QUIET?"}
        RFAST["O(1) StationCommuteService.evaluateRuralFastPath (skip 194-station scan & Dijkstra)"]
        MULTI["Multi-Modal Evaluate: Train (194 stations + NTROD) / Subway (15 hubs) / Bus + Partner B"]
        SCORE["PropertyScoringEngine (0-100 pts)"]
        S1["25 pts: Commute OR Quiet Life / Land & Privacy"]
        S2["60 pts: Dynamic Criteria (rules + single-flight pgvector HNSW & GIN FTS hybrid match)"]
        S3["15 pts: Scottish Value, Offers-Over / LBTT / ADS & Home Report Alerts"]
        LISTS["Cached Image/Floorplan URL Lists (parsedListCache: 50,000)"]
        META -->|"Miss or Heuristic"| HEUR
        META --> MODE
        HEUR --> MODE
        MODE -->|"Yes"| RFAST --> SCORE
        MODE -->|"No"| MULTI --> SCORE
        SCORE --> S1
        SCORE --> S2
        SCORE --> S3
        SCORE --> LISTS
    end

    subgraph POST["Post-Filters, Sort & Response"]
        PO1["Commute Mins / Freq / Partner B OR Rural Acreage / Substantial Land / Gated"]
        PO2["Scottish Upfront Cash Cap (LBTT + ADS + Deposit + Cash Over HR)"]
        SORT["Mode-Specific Comparator Sort (Must-Have misses first)"]
        HIST["Batch Attach property_price_history"]
        RESP["Return RankedPropertyResponse[] + Log Elapsed ms"]
        PO1 --> PO2 --> SORT --> HIST --> RESP
    end

    REQ --> SQL --> WF --> PF1
    PF4 --> PAR --> EVAL --> PO1
```

---

## 4. AI Chat Assistant & Tool-Calling Flow

```mermaid
sequenceDiagram
    participant U as Browser (chat.js)
    participant C as ChatController (/api/chat/stream)
    participant S as ChatAssistantService
    participant L as llama.cpp Chat (:8081)
    participant T as Tools (SQL / Vector / Domain / Web)
    participant DB as PostgreSQL 17 + pgvector

    U->>C: POST /api/chat/stream (message + current UI filters)
    C->>S: Start SSE stream
    loop Tool-Calling Loop
        S->>L: Prompt + ChatToolSchemaRegistry definitions
        L-->>S: Tool call OR final streamed tokens
        alt Tool call requested
            S->>T: Execute tool (sql_query, search_properties, get_property_details, apply_filters, update_workflow, fetch_latest_listings, web_search)
            T->>DB: ReadOnlySqlExecutor / pgvector HNSW / Workflow update / Scrape submit
            DB-->>T: Structured result
            T-->>S: Tool output JSON
            S-->>U: SSE tool status event (and UI filter/workflow deltas if applicable)
        else Final response
            S-->>U: SSE token chunks
        end
    end
    S-->>U: SSE done event
```

---

## 5. Authentication & Remote Access Flow

```mermaid
flowchart LR
    REQ["Incoming HTTP Request"]
    HDR["SecurityHeadersFilter"]
    GUARD["LocalRequestGuardFilter (allow-lan-access / allowed-hosts)"]
    MODE{"cf.access.enabled?"}
    CF["CloudflareAccessAuthFilter + CloudflareAccessJwtVerifier (JWKS + AUD check)"]
    LOCAL["LocalSessionAuthService (local-auth.enabled passcode session cookie)"]
    CTX["RequestUserContext (CurrentUser + ADMIN/USER role)"]
    API["Protected Controllers (per-user preferences, workflows, schedules, admin actions)"]

    REQ --> HDR --> GUARD --> MODE
    MODE -->|"true (Remote Zero Trust)"| CF --> CTX
    MODE -->|"false (Default local / LAN)"| LOCAL --> CTX
    CTX --> API
```

---

## 6. Runtime Topology & Hardware Allocation

| Process / Container | Endpoint | Compute / Runtime | Key Settings |
| :--- | :--- | :--- | :--- |
| **Spring Boot App** | `0.0.0.0:8080` | Java 25 (Virtual Threads) | HikariCP 4–16, gzip, 20 MB/25 MB multipart (Home Report PDFs), private `/property-media/**` |
| **`platform-llama-chat`** | `127.0.0.1:8081` | **NVIDIA GPU (CUDA)** `ghcr.io/ggml-org/llama.cpp:server-cuda` | `--gpus all`, `-ngl 99`, `gemma-4-E2B-it-Q4_K_M.gguf` + `mmproj-F16.gguf`, 8192 ctx, `--flash-attn on`, `q8_0` KV cache, `--parallel 1`, 4 GB RAM cap |
| **`platform-llama-embed`** | `127.0.0.1:8082` | **CPU-only** `ghcr.io/ggml-org/llama.cpp:server` | `-ngl 0`, `nomic-embed-text-v1.5.Q8_0.gguf`, 2048 ctx/batch, mean pooling, 1 GB RAM cap (keeps 100% GPU VRAM free for Vision/Chat) |
| **`scotland-properties-postgres`** | `127.0.0.1:5432` | Docker `pgvector/pgvector:0.8.7-pg17-trixie` | `scotland_properties_db`, `shm_size: 256mb`, Flyway `V1`–`V13` |

**Key Runtime Notes:**
- **Docker vs. Native `llama.cpp`:** `start-llama-servers.ps1` auto-selects Docker when Windows Smart App Control is enforcing (supports `-Runtime Native` fallback for Windows CUDA 12.4 binaries).
- **Swappable AI Providers:** Chat and embedding providers can be switched via `AI_CHAT_PROVIDER` / `AI_EMBEDDING_PROVIDER` (`llamacpp`, `openai`, `gemini`, `bedrock`, `ollama`).
- **Vision Preprocessing:** Floorplans capped at `1280px`, photos at `768px`, `4` images per batch.
- **Shared Platform Modules:** Built on `com.appplatform:platform-app-parent:1.2.0` (`platform-postgres-starter`, `platform-scraping-starter`, `platform-uk-finance-lib`, `platform-logging-starter`, `platform-ai-starter`).
- **Daily Scrape Schedule:** Default cron `0 0 4 * * *` (4:00 AM daily) consolidating per-user schedules; startup auto-resumes unfinished `scrape_queue` rows (`scrape.auto-resume-queue: true`).

---

## 7. Data Model & Caching Reference

### PostgreSQL 17 Tables (Flyway `V1`–`V13`)

| Table | Migration | Purpose |
| :--- | :--- | :--- |
| `indexed_properties` | `V1` (+ `V2`, `V12`) | Core listing fields, transit summary, price-delta tracking, rural attributes, `metadata_json`, media URLs, and full `llm_response_log` |
| `property_embeddings` | `V1` (+ `V4`) | 768-dim `pgvector` HNSW chunks + generated `chunk_tsv` GIN full-text index |
| `user_property_state` | `V3` (+ `V9`) | Per-user shortlist, hidden flag, viewing status, notes, and Home Report overrides |
| `property_price_history` | `V5` | Append-only ledger of asking price changes detected during delta scrapes |
| `scrape_queue` | `V7` | Durable queue (`QUEUED` -> `IN_PROGRESS` -> `COMPLETED` / `FAILED`) supporting pause/auto-resume |
| `app_users` | `V8` | Authenticated users and roles (`USER` / `ADMIN`) |
| `user_property_comments` | `V9` | Per-user comments on individual listings |
| `user_saved_stations` | `V9` | Per-user saved commute target stations |
| `user_preferences` | `V9` (+ `V12`, `V13`) | Saved search filters, mode profiles (`COMMUTER` / `RURAL_QUIET`), and theme preferences |
| `scrape_job_requests` | `V10` | Multi-user scrape job request history and status tracking |
| `scrape_coverage_envelopes` | `V10` | Spatial/provider envelopes used by `ScrapeJobCoordinator` to avoid duplicate sweeps |
| `user_scrape_schedules` | `V11` | Per-user daily scrape schedules merged by `DailyScheduleConsolidator` |

### Bounded Caffeine Caches

| Cache | Component | Max Size | Notes |
| :--- | :--- | ---: | :--- |
| Metadata cache | `PropertyMetadataCache` | 25,000 | Stores parsed/enriched `ExtractedPropertyMetadata`; avoids thrashing on Whole Scotland indexes; invalidated on re-analysis |
| Parsed URL list cache | `PropertyScoringEngine.parsedListCache` | 50,000 | Caches immutable parsed `all_images_json` and `all_floorplans_json` lists |
| Criteria batch cache | `PropertyEmbeddingService.criteriaBatchCache` | 250 | Canonical rule -> hybrid vector/FTS matches, guarded by per-key single-flight locks (`criteriaComputeLocks`) plus a 30s negative cache |
| Target anchor cache | `StationCommuteService` | — | Caches nearest rail/subway anchor lookup per commute destination coordinate bucket |

---

## 8. Key REST & SSE Endpoints

| Group | Routes | Purpose |
| :--- | :--- | :--- |
| **Ranking & Search** | `POST /api/properties/rank`, `GET /api/properties/{listingId}`, `GET /api/properties/semantic-search`, `GET /api/properties/suggestions`, `GET /api/properties/{listingId}/price-history` | Score/rank homes, fetch full details (`raw_description` + `llm_response_log`), hybrid vector/FTS search |
| **Transit & Status** | `GET /api/properties/stations`, `GET /api/properties/transit-map-data`, `GET /api/properties/geocode`, `GET /api/properties/llm-status`, `GET /api/properties/embedding-stats`, `POST /api/properties/embed-all` | Station lists, map overlays, geocoding, model health, vector backfill |
| **Scraping & Live SSE** | `POST /api/properties/scrape`, `/scrape/coverage`, `GET /scrape/jobs`, `/scrape/queue-stats`, `POST /scrape/resume`, `GET /scrape/schedule`, `POST /scrape/schedule/trigger`, `POST /cancel-job`, `GET /scrape-status`, `GET /scrape-events` (SSE) | Two-phase discovery/queue control, coverage checks, live SSE progress |
| **Buyer Workflow & Home Reports** | `GET /api/properties/workflow-summary`, `GET/POST /api/properties/{listingId}/comments`, `POST /api/properties/{listingId}/home-report` (`-text`), `POST /api/properties/{listingId}/inspect`, `POST /api/properties/{listingId}/commute-research` | Shortlists, notes, Home Report PDF/text extraction, single-listing re-inspect |
| **AI Chat** | `POST /api/chat`, `POST /api/chat/stream` (SSE) | Tool-calling chat assistant with streamed tokens & live filter/workflow actions |
| **User Profile** | `GET /api/me`, `GET/PUT /api/me/preferences`, `GET/POST/PUT/DELETE /api/me/saved-stations`, `GET/PUT /api/me/scrape-schedule` | Per-user settings, mode profiles, saved stations, daily schedules |
| **Auth** | `GET /api/auth/status`, `POST /api/auth/login`, `POST /api/auth/logout` | Local passcode session auth (when Zero Trust disabled) |
| **Admin** | `GET /api/admin/rail-schedule/status`, `POST /api/admin/rail-schedule/sync`, `/recompile`, `/recalculate-db`, `POST /api/properties/reconcile-metadata`, `POST /api/properties/reanalyze-llm` | Network Rail NTROD feed sync, DB recalculation, metadata maintenance |
