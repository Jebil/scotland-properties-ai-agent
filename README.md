# Scotland Properties — AI Commuter & Quiet Life Property Agent

A local **Spring Boot 4.1.2 (Java 25) + Docker `llama.cpp` (`gemma-4-E2B-it` & `nomic-embed-text-v1.5`)** web application that scrapes Rightmove and OnTheMarket listings across **all of Scotland** (16 postcode areas), extracts rich architectural and floorplan metadata **once per property** using a local Multimodal Vision/Text LLM, indexes 768-dim vector embeddings in **PostgreSQL 17 + pgvector 0.8.7**, enriches listings with deterministic multi-modal commute routing (**194 Scotland-wide ScotRail stations**, **198 official NTROD timetable nodes / 4,747 direct links**, **15 SPT Glasgow Subway stations**, and **NaPTAN bus stops**), models **Scottish Home Report valuations & Revenue Scotland LBTT/ADS upfront cash**, and provides an interactive web UI with a tool-augmented **AI Chat Assistant** and **Daily Scheduled Scraper**.

---

## Key Capabilities

1. **Two-Stage Decoupled AI Pipeline:**
   - **Stage 1 (Ingestion, Vision Inspection & Vector Indexing):** Scrapes Rightmove (headless Chrome) and OnTheMarket listings, downloads and deduplicates photos and floorplans, runs a local multimodal vision + text pass (`gemma-4-E2B-it`), persists structured `ExtractedPropertyMetadata` JSON in **PostgreSQL 17**, and indexes 768-dim semantic chunks (`nomic-embed-text-v1.5`) using **pgvector HNSW**.
   - **Stage 2 (Dynamic Querying, Scottish Cash Reality & Hybrid Scoring):** Pre-filters properties deterministically (asking price, Scottish upfront cash cap, bedrooms, radius, property type, Partner A & Partner B commute limits, Park & Ride, step-free Category A, rural acreage/gated filters) and scores surviving candidates from 0 to 100 across Commute or Quiet Life (25 pts), Dynamic Layout & Semantic Criteria (60 pts), and Scottish Value/m² (15 pts).
2. **Scotland-Wide Multi-Modal Transit Engine:**
   - **194 ScotRail stations** (`scotland-transit-network.json`) across Greater Glasgow/Strathclyde, Edinburgh & Lothians, Forth Valley, Fife, Tayside, Aberdeen & Aberdeenshire, Highlands, Ayrshire, Scottish Borders, and Dumfries & Galloway; **15 SPT Glasgow Subway stations**; and **NaPTAN/OSM bus stops**, including official NTROD timetable routing, peak frequency, Park & Ride availability, Category A/B/C step-free accessibility, and **Dual-Commuter (Partner A + Partner B)** routing.
3. **Scottish Home Buying & Workflow Tools:**
   - **Scottish Offers-Over & LBTT/ADS Upfront Cash Calculator:** Models area-specific Offers-Over premiums, lender LTV caps against Home Report valuation, cash-over-Home-Report gap, and Revenue Scotland LBTT (including First-Time Buyer relief and 8% Additional Dwelling Supplement).
   - **Home Report Single Survey Inspector:** Upload a Scottish Home Report PDF (or paste Single Survey text) to extract the chartered surveyor valuation, internal floor area (m²), EPC rating, and Category 2/3 repair warnings.
   - **Postcode-Sector School Catchment & SIMD Intelligence:** Maps Greater Glasgow postcodes to non-denominational and denominational secondary catchments and SIMD deciles, with graceful council-area fallbacks across the rest of Scotland.
4. **Interactive Web UI (`http://localhost:8080`) & AI Chat Assistant:**
   - **Interactive Transit & Catchment Canvas Map**, side-by-side comparison modal (up to 4 homes), shortlist & viewing tracker, and live SSE background scrape progress.
   - **Tool-Calling AI Chat Assistant (`/api/chat` & `/api/chat/stream`):** Can query PostgreSQL (`sql_query`), run hybrid semantic search (`search_properties`), inspect properties (`get_property_details`), update UI filters (`apply_filters`), manage shortlists (`update_workflow`), trigger background portal scrapes (`fetch_latest_listings`), and search the web (`web_search`).
   - **Daily Scheduled Refresh (`/api/scheduler`):** Configurable background cron job that automatically scrapes new listings, detects price drops, and records run history in `scheduled_scrape_history`.

---

## Prerequisites

1. **Java 25**, **Maven 3.9+**, and **Docker Desktop** (for PostgreSQL 17 + pgvector, `llama.cpp` CUDA/CPU containers, and optional Cloudflare Tunnel)
2. Local `llama.cpp` Docker containers started via `.\run-app.ps1` (or `.\start-llama-servers.ps1 -SkipDownload`):
   - `platform-llama-chat` on `http://127.0.0.1:8081` (Vision + Chat)
   - `platform-llama-embed` on `http://127.0.0.1:8082` (768-dim Embeddings)

---

## Running the Application

Start PostgreSQL (`scotland-properties-postgres` / `scotland_properties_db`) and launch Spring Boot:

```bash
docker compose up -d
mvn spring-boot:run
```

Then open **`http://localhost:8080`** (or use **`Scotland Properties (Tunnel)`** on the Desktop).
