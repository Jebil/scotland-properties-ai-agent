package com.scotland.propertyagent.controller;

import com.scotland.propertyagent.service.app.StationCommuteService;
import com.scotland.propertyagent.service.ai.PropertyEmbeddingService;
import com.scotland.propertyagent.service.schedule.DailyScheduleConsolidator;
import com.scotland.propertyagent.service.schedule.PropertyDailyFetchScheduler;
import com.scotland.propertyagent.service.scraping.PortalListingCandidate;
import com.scotland.propertyagent.service.scraping.RightmoveScraperService;
import com.scotland.propertyagent.service.scraping.ScrapeJobCoordinator;
import com.scotland.propertyagent.service.scraping.ScrapeQueueService;
import com.scotland.propertyagent.service.app.HomeReportAnalyzerService;
import com.scotland.propertyagent.service.app.ScotlandSchoolAndAreaService;
import com.scotland.propertyagent.service.app.PropertyMetadataCache;
import com.scotland.propertyagent.service.app.BuyerWorkflowService;
import com.scotland.propertyagent.service.ai.HeuristicMetadataExtractor;
import com.scotland.propertyagent.service.ai.OllamaAgentService;

import com.scotland.propertyagent.service.app.CommuteAdvisoryService;
import com.scotland.propertyagent.service.app.PriceHistoryService;
import com.scotland.propertyagent.service.app.UkPostcodeGeocodingClient;
import com.scotland.propertyagent.entity.IndexedPropertyEntity;
import com.scotland.propertyagent.model.BuyerWorkflowState;
import com.scotland.propertyagent.model.ExtractedPropertyMetadata;
import com.scotland.propertyagent.model.PriceHistoryEvent;
import com.scotland.propertyagent.model.RankedPropertyResponse;
import com.scotland.propertyagent.model.SearchFilterRequest;
import com.scotland.propertyagent.model.StationProfile;
import com.scotland.propertyagent.repository.IndexedPropertyRepository;
import com.scotland.propertyagent.security.CurrentUser;
import com.scotland.propertyagent.security.RequestUserContext;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.convert.support.DefaultConversionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.BeanPropertyRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.request.async.AsyncRequestTimeoutException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api/properties")
public class PropertyAgentController {


    /**
     * REF-04: Declarative RowMapper replacing 60+ lines of manual ResultSet extraction,
     * with safe primitive defaults and PostgreSQL TIMESTAMPTZ -> java.time.Instant conversion.
     */
    public static final RowMapper<IndexedPropertyEntity> CANDIDATE_ROW_MAPPER = createCandidateRowMapper();

    private static RowMapper<IndexedPropertyEntity> createCandidateRowMapper() {
        DefaultConversionService conversionService = new DefaultConversionService();
        conversionService.addConverter(Timestamp.class, Instant.class, Timestamp::toInstant);
        BeanPropertyRowMapper<IndexedPropertyEntity> mapper = new BeanPropertyRowMapper<>(IndexedPropertyEntity.class);
        mapper.setConversionService(conversionService);
        mapper.setPrimitivesDefaultedForNullValue(true);
        return mapper;
    }

    private final IndexedPropertyRepository repository;
    private final StationCommuteService stationService;
    private final OllamaAgentService ollamaAgent;
    private final RightmoveScraperService scraperService;
    private final PropertyEmbeddingService embeddingService;
    private final PropertyMetadataCache metadataCache;
    private final BuyerWorkflowService buyerWorkflowService;
    private final HomeReportAnalyzerService homeReportAnalyzerService;
    private final ScotlandSchoolAndAreaService schoolAndAreaService;
    private final CommuteAdvisoryService commuteAdvisoryService;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;
    private final JdbcClient jdbcClient;
    private final HeuristicMetadataExtractor sharedHeuristicExtractor = new HeuristicMetadataExtractor();

    private static final int MAX_SSE_EMITTERS = 64;

    // REF-05: Event-driven SSE subscriber pool (zero idle background timer polling)
    private final Set<SseEmitter> sseEmitters = ConcurrentHashMap.newKeySet();
    private final Deque<SseEmitter> sseEmitterOrder = new ConcurrentLinkedDeque<>();
    private final Map<SseEmitter, CurrentUser> sseSubscribers = new ConcurrentHashMap<>();
    private final ExecutorService sseBroadcastExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "sse-status-broadcaster");
        t.setDaemon(true);
        return t;
    });
    private final ScheduledExecutorService sseKeepaliveScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sse-keepalive-pinger");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService sseSendExecutor = Executors.newVirtualThreadPerTaskExecutor();
    private final Set<String> commuteResearchActiveUsers = ConcurrentHashMap.newKeySet();
    private final Semaphore commuteResearchGlobalGate = new Semaphore(2);

    private PropertyDailyFetchScheduler scheduler;
    private volatile UkPostcodeGeocodingClient postcodeGeocodingClient;
    private volatile PriceHistoryService priceHistoryService;
    private volatile TransactionTemplate transactionTemplate;
    private volatile ScrapeJobCoordinator scrapeJobCoordinator;
    private volatile Runnable queueListenerUnsubscribe = () -> {};
    private volatile boolean autoResumeQueue = true;

    @Autowired(required = false)
    public void setScrapeJobCoordinator(ScrapeJobCoordinator scrapeJobCoordinator) {
        this.queueListenerUnsubscribe.run();
        this.scrapeJobCoordinator = scrapeJobCoordinator;
        this.queueListenerUnsubscribe = scrapeJobCoordinator != null
            ? scrapeJobCoordinator.subscribeQueueUpdates(this::broadcastQueueSnapshot)
            : () -> {};
    }

    @Value("${property-agent.scrape.auto-resume-queue:true}")
    public void setAutoResumeQueue(boolean autoResumeQueue) {
        this.autoResumeQueue = autoResumeQueue;
    }

    @Autowired(required = false)
    public void setTransactionManager(PlatformTransactionManager transactionManager) {
        this.transactionTemplate = transactionManager != null ? new TransactionTemplate(transactionManager) : null;
    }

    @Autowired(required = false)
    public void setDailyFetchScheduler(PropertyDailyFetchScheduler scheduler) {
        this.scheduler = scheduler;
    }

    @Autowired(required = false)
    public void setPostcodeGeocodingClient(UkPostcodeGeocodingClient postcodeGeocodingClient) {
        this.postcodeGeocodingClient = postcodeGeocodingClient;
    }

    @Autowired(required = false)
    public void setPriceHistoryService(PriceHistoryService priceHistoryService) {
        this.priceHistoryService = priceHistoryService;
    }

    public PropertyAgentController(
            IndexedPropertyRepository repository,
            StationCommuteService stationService,
            OllamaAgentService ollamaAgent,
            RightmoveScraperService scraperService,
            PropertyEmbeddingService embeddingService,
            PropertyMetadataCache metadataCache,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate) {
        this(
            repository, stationService, ollamaAgent, scraperService, embeddingService,
            metadataCache, new BuyerWorkflowService(), new HomeReportAnalyzerService(),
            new ScotlandSchoolAndAreaService(objectMapper),
            new CommuteAdvisoryService(stationService, ollamaAgent),
            objectMapper, jdbcTemplate
        );
    }

    public PropertyAgentController(
            IndexedPropertyRepository repository,
            StationCommuteService stationService,
            OllamaAgentService ollamaAgent,
            RightmoveScraperService scraperService,
            PropertyEmbeddingService embeddingService,
            PropertyMetadataCache metadataCache,
            BuyerWorkflowService buyerWorkflowService,
            HomeReportAnalyzerService homeReportAnalyzerService,
            ScotlandSchoolAndAreaService schoolAndAreaService,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate) {
        this(
            repository, stationService, ollamaAgent, scraperService, embeddingService,
            metadataCache, buyerWorkflowService, homeReportAnalyzerService,
            schoolAndAreaService, new CommuteAdvisoryService(stationService, ollamaAgent),
            objectMapper, jdbcTemplate
        );
    }

    @Autowired
    public PropertyAgentController(
            IndexedPropertyRepository repository,
            StationCommuteService stationService,
            OllamaAgentService ollamaAgent,
            RightmoveScraperService scraperService,
            PropertyEmbeddingService embeddingService,
            PropertyMetadataCache metadataCache,
            BuyerWorkflowService buyerWorkflowService,
            HomeReportAnalyzerService homeReportAnalyzerService,
            ScotlandSchoolAndAreaService schoolAndAreaService,
            CommuteAdvisoryService commuteAdvisoryService,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate) {
        this.repository = repository;
        this.stationService = stationService;
        this.ollamaAgent = ollamaAgent;
        this.scraperService = scraperService;
        this.embeddingService = embeddingService;
        this.metadataCache = metadataCache != null ? metadataCache : new PropertyMetadataCache();
        this.buyerWorkflowService = buyerWorkflowService != null ? buyerWorkflowService : new BuyerWorkflowService();
        this.homeReportAnalyzerService = homeReportAnalyzerService != null ? homeReportAnalyzerService : new HomeReportAnalyzerService();
        this.schoolAndAreaService = schoolAndAreaService != null ? schoolAndAreaService : new ScotlandSchoolAndAreaService(objectMapper);
        this.commuteAdvisoryService = commuteAdvisoryService != null
            ? commuteAdvisoryService
            : new CommuteAdvisoryService(stationService, ollamaAgent);
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
        this.jdbcClient = jdbcTemplate != null ? JdbcClient.create(jdbcTemplate) : null;
        if (this.scraperService != null) {
            this.scraperService.subscribeStatusUpdates(this::broadcastStatusSnapshot);
        }
        this.sseKeepaliveScheduler.scheduleAtFixedRate(this::sendSseKeepalives, 30, 30, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void shutdownSseBroadcaster() {
        queueListenerUnsubscribe.run();
        sseKeepaliveScheduler.shutdownNow();
        sseBroadcastExecutor.shutdownNow();
    }

    private void sendSseKeepalives() {
        if (sseEmitters.isEmpty()) return;
        for (SseEmitter emitter : List.copyOf(sseEmitters)) {
            try {
                synchronized (emitter) {
                    emitter.send(SseEmitter.event().comment("keepalive"));
                }
            } catch (Exception ex) {
                sseEmitters.remove(emitter);
                sseEmitterOrder.remove(emitter);
                sseSubscribers.remove(emitter);
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                }
            }
        }
    }

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void runStartupStationAndBusUpgrade() {
        boolean hasLock = scraperService != null;
        if (hasLock && !scraperService.tryAcquireMaintenanceLock()) {
            log.info("Skipping startup station/bus upgrade because another background job holds the maintenance lock.");
            return;
        }
        try {
            if (hasLock) {
                scraperService.beginMaintenanceJob(
                    "STARTUP_UPGRADE",
                    "Checking cached station/bus profiles...",
                    "Checking cached station/bus profiles..."
                );
            }
            Thread.ofVirtual().name("startup-station-bus-upgrade").start(() -> {
                long startMs = System.currentTimeMillis();
                try {
                    double[] centralCoords = stationService.resolveCenterCoordinates("Glasgow Central");
                    List<String> stationUpdatedIds = new ArrayList<>();
                    List<Object[]> stationBatchArgs = new ArrayList<>();
                    List<Object[]> busBatchArgs = new ArrayList<>();
                    List<IndexedPropertyRepository.StationUpgradeProjection> projections = repository.findAllStationUpgradeProjections();
                    int upgraded = 0;
                    for (IndexedPropertyRepository.StationUpgradeProjection p : projections) {
                        if (scraperService != null && scraperService.isCancelRequested()) {
                            log.info("Startup station/bus check cancelled early after {} ms.", System.currentTimeMillis() - startMs);
                            break;
                        }
                        if (p.getLatitude() == null || p.getLongitude() == null || p.getLatitude() == 0.0 || p.getLongitude() == 0.0) {
                            continue;
                        }
                        boolean changed = false;
                        StationCommuteService.NearestStationMatch match =
                            stationService.resolveNearestStation(p.getLatitude(), p.getLongitude(), p.getAddress());
                        StationProfile st = match.station();
                        int doorToCentral = stationService.evaluateSingleStationTrainOption(
                            st,
                            match.distanceToStationMiles(),
                            new double[]{p.getLatitude(), p.getLongitude()},
                            "Glasgow Central",
                            "glasgow central",
                            centralCoords
                        ).doorToTargetMins();
                        if (!Objects.equals(p.getNearestStationName(), st.stationName())
                                || Math.abs(p.getDistanceToStationMiles() - match.distanceToStationMiles()) > 0.05
                                || p.isStationFreeParking() != st.freeParkAndRide()
                                || !Objects.equals(p.getStationAccessibilityCategory(), st.accessibilityCategory())
                                || p.getFastestTrainMins() != st.fastestTrainToGlasgowCentralMins()
                                || p.getEstimatedDoorToCentralMins() != doorToCentral) {
                            if (jdbcTemplate != null) {
                                stationBatchArgs.add(new Object[]{
                                    st.stationName(),
                                    match.distanceToStationMiles(),
                                    st.fastestTrainToGlasgowCentralMins(),
                                    doorToCentral,
                                    st.freeParkAndRide(),
                                    st.accessibilityCategory(),
                                    p.getListingId()
                                });
                            } else {
                                repository.updateStationFields(
                                    p.getListingId(),
                                    st.stationName(),
                                    match.distanceToStationMiles(),
                                    st.fastestTrainToGlasgowCentralMins(),
                                    doorToCentral,
                                    st.freeParkAndRide(),
                                    st.accessibilityCategory()
                                );
                            }
                            stationUpdatedIds.add(p.getListingId());
                            changed = true;
                        }
                        if (p.getNearestBusStopName() == null || p.getNearestBusStopName().isBlank()) {
                            IndexedPropertyEntity stub = new IndexedPropertyEntity();
                            stub.setListingId(p.getListingId());
                            stub.setAddress(p.getAddress());
                            stub.setLatitude(p.getLatitude());
                            stub.setLongitude(p.getLongitude());
                            stub.setDistanceFromGlasgowCentralMiles(p.getDistanceFromGlasgowCentralMiles());
                            stub.setNearestStationName(st.stationName());
                            stationService.resolveCachedBusInfoOnly(stub);
                            if (stub.getNearestBusStopName() != null && !stub.getNearestBusStopName().isBlank()) {
                                if (jdbcTemplate != null) {
                                    busBatchArgs.add(new Object[]{
                                        stub.getNearestBusStopName(),
                                        stub.getDistanceToBusStopMiles(),
                                        stub.getWalkToBusStopMins(),
                                        stub.getBusFrequencyPeakPerHour(),
                                        stub.getBusRouteRefs(),
                                        stub.getBusPrimaryOperator(),
                                        stub.getBusOsmVerified(),
                                        p.getListingId()
                                    });
                                } else {
                                    repository.updateBusFields(
                                        p.getListingId(),
                                        stub.getNearestBusStopName(),
                                        stub.getDistanceToBusStopMiles(),
                                        stub.getWalkToBusStopMins(),
                                        stub.getBusFrequencyPeakPerHour(),
                                        stub.getBusRouteRefs(),
                                        stub.getBusPrimaryOperator(),
                                        stub.getBusOsmVerified()
                                    );
                                }
                                changed = true;
                            }
                        }
                        if (changed) {
                            upgraded++;
                        }
                    }
                    if (jdbcTemplate != null && (!stationBatchArgs.isEmpty() || !busBatchArgs.isEmpty() || !stationUpdatedIds.isEmpty())) {
                        Runnable flushBatches = () -> {
                            if (!stationBatchArgs.isEmpty()) {
                                jdbcTemplate.batchUpdate(
                                    "UPDATE indexed_properties SET nearest_station_name = ?, distance_to_station_miles = ?, "
                                        + "fastest_train_mins = ?, estimated_door_to_central_mins = ?, station_free_parking = ?, "
                                        + "station_accessibility_category = ? WHERE listing_id = ?",
                                    stationBatchArgs
                                );
                            }
                            if (!busBatchArgs.isEmpty()) {
                                jdbcTemplate.batchUpdate(
                                    "UPDATE indexed_properties SET nearest_bus_stop_name = ?, distance_to_bus_stop_miles = ?, "
                                        + "walk_to_bus_stop_mins = ?, bus_frequency_peak_per_hour = ?, bus_route_refs = ?, "
                                        + "bus_primary_operator = ?, bus_osm_verified = ? WHERE listing_id = ?",
                                    busBatchArgs
                                );
                            }
                            if (!stationUpdatedIds.isEmpty()) {
                                try {
                                    List<Object[]> batchIds = stationUpdatedIds.stream()
                                        .map(id -> new Object[]{id})
                                        .toList();
                                    jdbcTemplate.batchUpdate(
                                        "UPDATE property_embeddings SET embedding_stale = TRUE WHERE chunk_type = 'OVERVIEW' AND listing_id = ?",
                                        batchIds
                                    );
                                } catch (Exception staleEx) {
                                    log.debug("Could not mark updated OVERVIEW chunks stale: {}", staleEx.getMessage());
                                }
                            }
                        };
                        if (transactionTemplate != null) {
                            transactionTemplate.executeWithoutResult(s -> flushBatches.run());
                        } else {
                            flushBatches.run();
                        }
                    }
                    log.info("Startup station/bus check completed in {} ms ({} of {} properties updated).",
                        System.currentTimeMillis() - startMs, upgraded, projections.size());
                } catch (Exception ex) {
                    log.warn("Startup station/bus upgrade encountered non-fatal error: {}", ex.getMessage());
                } finally {
                    if (scraperService != null) {
                        int recovered = 0;
                        ScrapeQueueService.QueueStats qStats = null;
                        try {
                            recovered = scraperService.recoverStaleQueueItems();
                            qStats = scraperService.getQueueStats();
                        } catch (Exception qEx) {
                            log.warn("Startup scrape_queue recovery check skipped: {}", qEx.getMessage());
                        }
                        scraperService.releaseMaintenanceLock();
                        if (autoResumeQueue && qStats != null && qStats.queued() > 0) {
                            try {
                                log.info("Detected {} pending scrape_queue entries on startup ({} stale reset from IN_PROGRESS); auto-resuming Phase 2 queue...",
                                    qStats.queued(), recovered);
                                scraperService.startBackgroundResumeQueue(false);
                            } catch (Exception qEx) {
                                log.warn("Startup scrape_queue resume check skipped: {}", qEx.getMessage());
                            }
                        }
                    }
                }
            });
        } catch (Throwable t) {
            if (hasLock) {
                scraperService.releaseMaintenanceLock();
            }
            throw t;
        }
    }

    @PostMapping("/reconcile-metadata")
    public ResponseEntity<Map<String, Object>> reconcileMetadataEndpoint(HttpServletRequest httpRequest) {
        RequestUserContext.requireAdmin(httpRequest);
        if (embeddingService != null && embeddingService.isEmbeddingInProgress()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "reconciledCount", 0,
                "message", "Cannot reconcile metadata while vector embedding batch is running. Wait for it to finish."
            ));
        }
        boolean hasLock = scraperService != null;
        if (hasLock && !scraperService.tryAcquireMaintenanceLock()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "reconciledCount", 0,
                "message", "Cannot reconcile metadata while another background scrape/maintenance job is running."
            ));
        }
        try {
            if (hasLock) {
                scraperService.beginMaintenanceJob(
                    "METADATA_RECONCILE",
                    "Reconciling stored LLM metadata flags...",
                    "Reconciling stored LLM metadata..."
                );
            }
            int updatedCount = reconcileStoredLlmMetadata();
            return ResponseEntity.ok(Map.of(
                "reconciledCount", updatedCount,
                "message", "Reconciled hallucinated LLM boolean/parking flags across stored listings (" + updatedCount + " updated)."
            ));
        } finally {
            if (hasLock) {
                scraperService.releaseMaintenanceLock();
            }
        }
    }

    public int reconcileStoredLlmMetadata() {
        if (jdbcTemplate == null || ollamaAgent == null) {
            return 0;
        }
        record ReconciledRow(String listingId, String propertyType, ExtractedPropertyMetadata meta, String json, String updatedLog) {}
        final int[] scanned = {0};
        List<ReconciledRow> toUpdateWithLog = new ArrayList<>();
        List<ReconciledRow> toUpdateWithoutLog = new ArrayList<>();
        String sql = "SELECT listing_id, title, property_type, raw_description, llm_response_log, metadata_json, "
            + "has_downstairs_wc, has_master_ensuite, direct_garden_access_from_living "
            + "FROM indexed_properties "
            + "WHERE metadata_json IS NOT NULL AND metadata_json <> '' "
            + "AND (metadata_source IN ('VISION_LLM', 'TEXT_LLM') OR metadata_source IS NULL)";
        jdbcTemplate.query(sql, rs -> {
            scanned[0]++;
            String listingId = rs.getString("listing_id");
            String metaJson = rs.getString("metadata_json");
            if (listingId == null || metaJson == null || metaJson.isBlank()) {
                return;
            }
            try {
                ExtractedPropertyMetadata current = objectMapper.readValue(metaJson, ExtractedPropertyMetadata.class);
                String rawDesc = rs.getString("raw_description");
                String title = rs.getString("title");
                String propType = rs.getString("property_type");
                String llmLog = rs.getString("llm_response_log");
                ExtractedPropertyMetadata reconciled = ollamaAgent.reconcileLlmMetadata(current, rawDesc, llmLog);
                if (reconciled == null) {
                    return;
                }
                reconciled = new HeuristicMetadataExtractor().enrichLegacyRuralFields(reconciled, rawDesc, title, propType);
                boolean colWc = Boolean.TRUE.equals(rs.getObject("has_downstairs_wc"));
                boolean colEnsuite = Boolean.TRUE.equals(rs.getObject("has_master_ensuite"));
                boolean colGarden = Boolean.TRUE.equals(rs.getObject("direct_garden_access_from_living"));
                boolean changed = !reconciled.equals(current)
                    || colWc != reconciled.hasDownstairsWc()
                    || colEnsuite != reconciled.hasMasterEnsuite()
                    || colGarden != reconciled.directGardenAccessFromLiving();
                if (!changed) {
                    return;
                }
                String reconciledJson = objectMapper.writeValueAsString(reconciled);
                String updatedLog = rewriteLlmLogJsonFooter(llmLog, reconciledJson);
                ReconciledRow row = new ReconciledRow(listingId, propType, reconciled, reconciledJson, updatedLog);
                if (updatedLog != null) {
                    toUpdateWithLog.add(row);
                } else {
                    toUpdateWithoutLog.add(row);
                }
            } catch (Exception ex) {
                log.debug("Skipping metadata reconciliation for {}: {}", listingId, ex.getMessage());
            }
        });

        List<ReconciledRow> allReconciled = new ArrayList<>(toUpdateWithLog.size() + toUpdateWithoutLog.size());
        allReconciled.addAll(toUpdateWithLog);
        allReconciled.addAll(toUpdateWithoutLog);
        if (allReconciled.isEmpty()) {
            return 0;
        }

        Runnable applyBatch = () -> {
            if (!toUpdateWithLog.isEmpty()) {
                jdbcTemplate.batchUpdate(
                    "UPDATE indexed_properties SET metadata_json = ?, llm_response_log = ?, has_downstairs_wc = ?, "
                        + "has_master_ensuite = ?, direct_garden_access_from_living = ?, "
                        + "estimated_plot_acres = ?, has_substantial_land = ?, is_gated_property = ?, rural_setting_tier = ? "
                        + "WHERE listing_id = ?",
                    toUpdateWithLog,
                    100,
                    (ps, row) -> {
                        ps.setString(1, row.json());
                        ps.setString(2, row.updatedLog());
                        ps.setBoolean(3, row.meta().hasDownstairsWc());
                        ps.setBoolean(4, row.meta().hasMasterEnsuite());
                        ps.setBoolean(5, row.meta().directGardenAccessFromLiving());
                        if (row.meta().estimatedPlotAcres() != null) {
                            ps.setDouble(6, row.meta().estimatedPlotAcres());
                        } else {
                            ps.setNull(6, java.sql.Types.DOUBLE);
                        }
                        ps.setBoolean(7, HeuristicMetadataExtractor.isSubstantialLand(row.meta(), row.propertyType()));
                        ps.setBoolean(8, Boolean.TRUE.equals(row.meta().isGatedProperty()));
                        ps.setString(9, HeuristicMetadataExtractor.toRuralSettingTier(row.meta().settingPrivacy()));
                        ps.setString(10, row.listingId());
                    }
                );
            }
            if (!toUpdateWithoutLog.isEmpty()) {
                jdbcTemplate.batchUpdate(
                    "UPDATE indexed_properties SET metadata_json = ?, has_downstairs_wc = ?, "
                        + "has_master_ensuite = ?, direct_garden_access_from_living = ?, "
                        + "estimated_plot_acres = ?, has_substantial_land = ?, is_gated_property = ?, rural_setting_tier = ? "
                        + "WHERE listing_id = ?",
                    toUpdateWithoutLog,
                    100,
                    (ps, row) -> {
                        ps.setString(1, row.json());
                        ps.setBoolean(2, row.meta().hasDownstairsWc());
                        ps.setBoolean(3, row.meta().hasMasterEnsuite());
                        ps.setBoolean(4, row.meta().directGardenAccessFromLiving());
                        if (row.meta().estimatedPlotAcres() != null) {
                            ps.setDouble(5, row.meta().estimatedPlotAcres());
                        } else {
                            ps.setNull(5, java.sql.Types.DOUBLE);
                        }
                        ps.setBoolean(6, HeuristicMetadataExtractor.isSubstantialLand(row.meta(), row.propertyType()));
                        ps.setBoolean(7, Boolean.TRUE.equals(row.meta().isGatedProperty()));
                        ps.setString(8, HeuristicMetadataExtractor.toRuralSettingTier(row.meta().settingPrivacy()));
                        ps.setString(9, row.listingId());
                    }
                );
            }
            jdbcTemplate.batchUpdate(
                "UPDATE property_embeddings SET embedding_stale = TRUE WHERE listing_id = ?",
                allReconciled,
                100,
                (ps, row) -> ps.setString(1, row.listingId())
            );
        };
        if (transactionTemplate != null) {
            transactionTemplate.executeWithoutResult(status -> applyBatch.run());
        } else {
            applyBatch.run();
        }
        if (metadataCache != null) {
            for (ReconciledRow row : allReconciled) {
                metadataCache.put(row.listingId(), row.meta());
            }
        }
        if (embeddingService != null) {
            embeddingService.clearCriteriaBatchCache();
        }
        log.info("Reconciled hallucinated LLM metadata flags on {} of {} stored LLM properties.", allReconciled.size(), scanned[0]);
        return allReconciled.size();
    }

    private static String rewriteLlmLogJsonFooter(String llmLog, String reconciledJson) {
        if (llmLog == null || reconciledJson == null) {
            return null;
        }
        int markerIdx = llmLog.indexOf("=== FINAL SYNTHESIZED LLM JSON");
        if (markerIdx < 0) {
            return null;
        }
        int newlineAfterHeader = llmLog.indexOf('\n', markerIdx);
        if (newlineAfterHeader < 0) {
            return llmLog + "\n" + reconciledJson;
        }
        return llmLog.substring(0, newlineAfterHeader + 1) + reconciledJson;
    }

    @GetMapping("/stations")
    public Collection<StationProfile> getStations() {
        return stationService.getAllStations();
    }

    /**
     * FEAT-02: Serves all ScotRail stations (with coordinates & corridor groups), the 15-stop SPT Subway loop,
     * Greater Glasgow school/area hubs, and resolved coordinates for Partner A & Partner B target hubs.
     */
    @GetMapping("/transit-map-data")
    public Map<String, Object> getTransitMapData(
            @RequestParam(required = false) String center,
            @RequestParam(required = false) String secondCenter) {
        boolean wholeScotland = SearchFilterRequest.isWholeScotlandLabel(center);
        double[] primaryCoords = stationService.resolveCenterCoordinates(
            (center == null || center.isBlank()) ? "Glasgow Central" : center
        );
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("centerCoords", primaryCoords);
        payload.put("wholeScotland", wholeScotland);
        if (secondCenter != null && !secondCenter.isBlank()) {
            payload.put("secondCenterCoords", stationService.resolveCenterCoordinates(secondCenter));
        }
        payload.put("scotrailStations", stationService.getScotRailStationConfigs());
        payload.put("subwayHubs", stationService.getSubwayHubs());
        payload.put("schoolAreas", schoolAndAreaService.getAllAreaHubs());
        return payload;
    }

    /**
     * P3-02: Live UK postcode & outcode geocoding endpoint via postcodes.io (with offline/disabled handling).
     */
    @GetMapping("/geocode")
    public ResponseEntity<?> geocodePostcode(
            @RequestParam String q,
            @RequestParam(defaultValue = "false") boolean scotlandOnly) {
        if (q == null || q.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Query parameter 'q' is required"));
        }
        String trimmed = q.trim();
        if (scotlandOnly && UkPostcodeGeocodingClient.looksLikeUkPostcode(trimmed) && !UkPostcodeGeocodingClient.isScottishPostcode(trimmed)) {
            return ResponseEntity.badRequest().body(Map.of(
                "error", "Only Scottish postcodes are currently supported (e.g. G, PA, ML, KA, FK, EH, PH, IV, AB, DD, DG, TD, KY, KW, HS, ZE)."
            ));
        }
        if (postcodeGeocodingClient == null || !postcodeGeocodingClient.isEnabled()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(Map.of("error", "Live postcode geocoding is disabled or unavailable"));
        }
        Optional<UkPostcodeGeocodingClient.PostcodeLookupResult> res = postcodeGeocodingClient.extractFullPostcode(trimmed).isPresent()
            ? postcodeGeocodingClient.lookupPostcode(trimmed)
            : postcodeGeocodingClient.lookupOutcode(trimmed);
        if (res.isPresent() && scotlandOnly && !UkPostcodeGeocodingClient.isScottishResult(res.get())) {
            return ResponseEntity.badRequest().body(Map.of(
                "error", "Only Scottish postcodes are currently supported (resolved outside Scotland)."
            ));
        }
        return res.<ResponseEntity<?>>map(ResponseEntity::ok)
            .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Map.of("error", "UK postcode or outcode could not be resolved: " + trimmed)));
    }

    @GetMapping("/llm-status")
    public OllamaAgentService.LlmStatusReport getLlmStatus() {
        return ollamaAgent.getLlmStatus(true);
    }

    @GetMapping("/scrape-status")
    public RightmoveScraperService.ScrapeJobStatus getScrapeStatus() {
        return scraperService.getScrapeJobStatus();
    }

    /**
     * REF-05: Pure event-driven Server-Sent Events (SSE) stream for live scraping & LLM reanalysis progress.
     */
    @GetMapping(value = "/scrape-events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamScrapeEvents(HttpServletRequest request, HttpServletResponse response) {
        if (response != null) {
            response.setHeader("Cache-Control", "no-cache, no-transform");
            response.setHeader("X-Accel-Buffering", "no");
        }
        CurrentUser subscriber = RequestUserContext.fromRequest(request);
        SseEmitter emitter = new SseEmitter(1_800_000L); // 30 minutes timeout
        try {
            emitter.send(SseEmitter.event()
                .name("status")
                .data(scraperService.getScrapeJobStatus(), MediaType.APPLICATION_JSON));
            if (scrapeJobCoordinator != null) {
                emitter.send(SseEmitter.event()
                    .name("queue")
                    .data(scrapeJobCoordinator.getQueueSnapshotForUser(subscriber), MediaType.APPLICATION_JSON));
            }
        } catch (Exception e) {
            log.debug("Initial SSE scrape status send failed: {}", e.getMessage());
            try {
                emitter.complete();
            } catch (Exception completeEx) {
                log.debug("SSE complete failed after initial send error: {}", completeEx.getMessage());
            }
            return emitter;
        }
        Runnable removeEmitter = () -> {
            sseEmitters.remove(emitter);
            sseEmitterOrder.remove(emitter);
            sseSubscribers.remove(emitter);
        };
        emitter.onCompletion(removeEmitter);
        emitter.onTimeout(() -> {
            removeEmitter.run();
            try {
                emitter.complete();
            } catch (Exception timeoutEx) {
                log.debug("SSE complete failed on timeout: {}", timeoutEx.getMessage());
            }
        });
        emitter.onError(e -> removeEmitter.run());
        while (sseEmitters.size() >= MAX_SSE_EMITTERS) {
            SseEmitter oldest = sseEmitterOrder.pollFirst();
            if (oldest == null) {
                break;
            }
            sseEmitters.remove(oldest);
            sseSubscribers.remove(oldest);
            try {
                oldest.complete();
            } catch (Exception evictEx) {
                log.debug("Evicted oldest SSE emitter completion notice: {}", evictEx.getMessage());
            }
        }
        sseSubscribers.put(emitter, subscriber);
        sseEmitters.add(emitter);
        sseEmitterOrder.addLast(emitter);
        return emitter;
    }

    public void broadcastQueueSnapshot() {
        if (sseEmitters.isEmpty() || scrapeJobCoordinator == null) return;
        List<SseEmitter> snapshotEmitters = List.copyOf(sseEmitters);
        Runnable pushTask = () -> {
            List<CompletableFuture<Void>> sends = new ArrayList<>(snapshotEmitters.size());
            for (SseEmitter emitter : snapshotEmitters) {
                CurrentUser viewer = sseSubscribers.getOrDefault(emitter, CurrentUser.localAdmin());
                ScrapeJobCoordinator.ScrapeJobsSnapshot payload = scrapeJobCoordinator.getQueueSnapshotForUser(viewer);
                sends.add(CompletableFuture.runAsync(() -> {
                    try {
                        synchronized (emitter) {
                            emitter.send(SseEmitter.event()
                                .name("queue")
                                .data(payload, MediaType.APPLICATION_JSON));
                        }
                    } catch (Exception ex) {
                        sseEmitters.remove(emitter);
                        sseEmitterOrder.remove(emitter);
                        sseSubscribers.remove(emitter);
                        try {
                            emitter.complete();
                        } catch (Exception ignored) {
                        }
                    }
                }));
            }
            try {
                CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(150, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
            }
        };
        try {
            sseBroadcastExecutor.submit(pushTask).get(200, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.debug("SSE queue broadcast note: {}", ex.getMessage());
        }
    }

    @ExceptionHandler(AsyncRequestTimeoutException.class)
    public void handleAsyncRequestTimeoutException() {
        // Client automatically reconnects via EventSource if needed.
    }

    public void broadcastStatusSnapshot(RightmoveScraperService.ScrapeJobStatus status) {
        if (status != null && !status.running()) {
            if (metadataCache != null) {
                metadataCache.invalidateSuggestions();
            }
            if (commuteAdvisoryService != null) {
                commuteAdvisoryService.invalidateAll();
            }
        }
        if (sseEmitters.isEmpty() || status == null) return;
        List<SseEmitter> snapshotEmitters = List.copyOf(sseEmitters);
        Runnable pushTask = () -> {
            List<CompletableFuture<Void>> sends = new ArrayList<>(snapshotEmitters.size());
            for (SseEmitter emitter : snapshotEmitters) {
                sends.add(CompletableFuture.runAsync(() -> {
                    try {
                        synchronized (emitter) {
                            emitter.send(SseEmitter.event()
                                .name("status")
                                .data(status, MediaType.APPLICATION_JSON));
                        }
                    } catch (Exception ex) {
                        sseEmitters.remove(emitter);
                        sseEmitterOrder.remove(emitter);
                        sseSubscribers.remove(emitter);
                        try {
                            emitter.complete();
                        } catch (Exception completeEx) {
                            log.debug("SSE complete failed during broadcast cleanup: {}", completeEx.getMessage());
                        }
                    }
                }, sseSendExecutor));
            }
            try {
                CompletableFuture.allOf(sends.toArray(CompletableFuture[]::new)).get(150, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (Exception ignored) {
            }
        };
        try {
            sseBroadcastExecutor.submit(pushTask).get(200, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.debug("SSE async broadcast note: {}", ex.getMessage());
        }
    }

    @PostMapping("/reanalyze-llm")
    public ResponseEntity<RightmoveScraperService.ScrapeJobStatus> reanalyzeWithLlm(
            @RequestParam(defaultValue = "0") int limit,
            @RequestParam(defaultValue = "false") boolean onlyFailed,
            HttpServletRequest httpRequest) {
        RequestUserContext.requireAdmin(httpRequest);
        if (limit < 0) {
            throw new IllegalArgumentException("limit must be >= 0");
        }
        if (metadataCache != null) {
            metadataCache.invalidateSuggestions();
        }
        if (commuteAdvisoryService != null) {
            commuteAdvisoryService.invalidateAll();
        }
        RightmoveScraperService.ScrapeJobStatus status = scraperService.startBackgroundReanalyzeLlm(limit, onlyFailed);
        HttpStatus code = status.accepted() ? HttpStatus.ACCEPTED : HttpStatus.CONFLICT;
        return ResponseEntity.status(code).body(status);
    }

    public record CommuteResearchRequest(
        String targetLocation,
        List<String> transportModes
    ) {}

    @GetMapping("/{listingId}")
    public ResponseEntity<IndexedPropertyEntity> getPropertyDetail(@PathVariable String listingId) {
        return repository.findById(listingId)
            .map(ResponseEntity::ok)
            .orElse(ResponseEntity.notFound().build());
    }

    public ResponseEntity<RankedPropertyResponse> inspectProperty(
            @PathVariable String listingId,
            @Valid @RequestBody(required = false) SearchFilterRequest request) {
        return inspectProperty(listingId, request, null);
    }

    @PostMapping("/{listingId}/inspect")
    public ResponseEntity<RankedPropertyResponse> inspectProperty(
            @PathVariable String listingId,
            @Valid @RequestBody(required = false) SearchFilterRequest request,
            HttpServletRequest httpRequest) {
        Optional<IndexedPropertyEntity> opt = repository.findById(listingId);
        if (opt.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        IndexedPropertyEntity entity = opt.get();
        SearchFilterRequest effectiveRequest = request != null ? request : new SearchFilterRequest(
            "Glasgow Central", 15.0, List.of(), List.of("Train", "Subway", "Bus"),
            2, 500_000, 1, 45, false, false, List.of(), "rightmove", true
        );
        boolean hasSecondCommuter = effectiveRequest.secondCenterLocation() != null
            && !effectiveRequest.secondCenterLocation().isBlank();
        List<String> effectiveSecondModes = (effectiveRequest.secondTransportModes() != null
            && !effectiveRequest.secondTransportModes().isEmpty())
            ? effectiveRequest.secondTransportModes()
            : effectiveRequest.transportModes();
        String userId = RequestUserContext.fromRequest(httpRequest).userId();
        BuyerWorkflowState wf = buyerWorkflowService.loadStatesForListings(userId, List.of(listingId))
            .getOrDefault(listingId, BuyerWorkflowState.empty());
        RankedPropertyResponse ranked = evaluateCandidate(
            entity, wf, effectiveRequest, hasSecondCommuter, effectiveSecondModes
        );
        List<PriceHistoryEvent> history = priceHistoryService != null
            ? priceHistoryService.getHistory(listingId)
            : List.of();
        return ResponseEntity.ok(
            ranked.withDetailTexts(entity.getRawDescription(), entity.getLlmResponseLog())
                  .withAllImageUrls(parseFullImageUrls(entity))
                  .withPriceHistory(history)
        );
    }

    private List<String> parseFullImageUrls(IndexedPropertyEntity entity) {
        if (entity == null) {
            return List.of();
        }
        String json = entity.getAllImagesJson();
        if (json != null && !json.isBlank()) {
            try {
                List<String> parsed = objectMapper.readValue(json, new TypeReference<List<String>>() {});
                if (parsed != null && !parsed.isEmpty()) {
                    return List.copyOf(parsed);
                }
            } catch (Exception e) {
                log.debug("Failed parsing allImagesJson for {}: {}", entity.getListingId(), e.getMessage());
            }
        }
        String thumb = entity.getThumbnailUrl();
        return (thumb != null && !thumb.isBlank()) ? List.of(thumb) : List.of();
    }

    /**
     * P3-03: Full multi-event asking-price & qualifier history ledger for a listing.
     */
    @GetMapping("/{listingId}/price-history")
    public ResponseEntity<?> getPriceHistory(@PathVariable String listingId) {
        Optional<IndexedPropertyEntity> opt = repository.findById(listingId);
        int currentPrice = opt.map(IndexedPropertyEntity::getPriceGbp).orElse(0);
        List<PriceHistoryEvent> events = priceHistoryService != null
            ? priceHistoryService.getHistory(listingId)
            : List.of();
        if (opt.isEmpty() && events.isEmpty()) {
            return ResponseEntity.notFound().build();
        }
        int peak = priceHistoryService != null ? priceHistoryService.computePeakPrice(currentPrice, events) : currentPrice;
        int totalDrop = priceHistoryService != null ? priceHistoryService.computeTotalDropFromPeak(currentPrice, events) : 0;
        return ResponseEntity.ok(Map.of(
            "listingId", listingId,
            "currentPriceGbp", currentPrice,
            "eventCount", events.size(),
            "peakPriceGbp", peak,
            "totalPriceDropGbp", totalDrop,
            "events", events
        ));
    }

    @PostMapping("/{listingId}/commute-research")
    public OllamaAgentService.CommuteResearchReport researchPropertyCommute(
            @PathVariable String listingId,
            @RequestBody(required = false) CommuteResearchRequest req,
            HttpServletRequest httpRequest) {
        String userId = RequestUserContext.fromRequest(httpRequest).userId();
        if (!commuteResearchActiveUsers.add(userId)) {
            throw new org.springframework.web.server.ResponseStatusException(
                HttpStatus.TOO_MANY_REQUESTS, "A commute research request is already running for your account.");
        }
        if (!commuteResearchGlobalGate.tryAcquire()) {
            commuteResearchActiveUsers.remove(userId);
            throw new org.springframework.web.server.ResponseStatusException(
                HttpStatus.TOO_MANY_REQUESTS, "Commute research service is busy right now. Please try again shortly.");
        }
        try {
            IndexedPropertyEntity entity = repository.findById(listingId)
                .orElseThrow(() -> new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.NOT_FOUND, "Property not found: " + listingId));
            String target = (req != null && req.targetLocation() != null && !req.targetLocation().isBlank())
                ? req.targetLocation()
                : "Glasgow Central";
            List<String> modes = (req != null && req.transportModes() != null && !req.transportModes().isEmpty())
                ? req.transportModes()
                : List.of("Train", "Subway", "Bus");

            return commuteAdvisoryService.researchCommute(entity, target, modes);
        } finally {
            commuteResearchGlobalGate.release();
            commuteResearchActiveUsers.remove(userId);
        }
    }

    private volatile Path logFilePath = Path.of("logs", "property-agent.log");
    private final Object suggestionsLock = new Object();

    public void setLogFilePath(Path logFilePath) {
        this.logFilePath = logFilePath != null ? logFilePath : Path.of("logs", "property-agent.log");
    }

    @GetMapping("/logs")
    public Map<String, Object> getRecentLogs(
            @RequestParam(defaultValue = "180") int lines,
            HttpServletRequest httpRequest) {
        RequestUserContext.requireAdmin(httpRequest);
        Path logFile = this.logFilePath;
        int targetLines = Math.min(500, Math.max(10, lines));
        List<String> tail = readTailLines(logFile, targetLines);
        return Map.of(
            "logFilePath", "logs/property-agent.log",
            "totalIndexedCount", repository.count(),
            "lines", tail
        );
    }

    private static List<String> readTailLines(Path path, int maxLines) {
        if (!Files.exists(path)) return List.of("Log file ./logs/property-agent.log not created yet.");
        File file = path.toFile();
        long seekStart;
        byte[] buffer;
        int bytesRead = 0;

        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            long fileLength = raf.length();
            if (fileLength <= 0) return List.of();
            seekStart = Math.max(0L, fileLength - 131072L);
            int targetLen = (int) (fileLength - seekStart);
            buffer = new byte[targetLen];
            raf.seek(seekStart);
            while (bytesRead < targetLen) {
                int n = raf.read(buffer, bytesRead, targetLen - bytesRead);
                if (n < 0) break;
                bytesRead += n;
            }
        } catch (Exception e) {
            return List.of("Error reading log tail: " + e.getMessage());
        }
        if (bytesRead == 0) return List.of();

        String chunk = new String(buffer, 0, bytesRead, StandardCharsets.UTF_8);
        String[] split = chunk.split("\r?\n");
        List<String> result = new ArrayList<>();
        int start = (seekStart > 0 && split.length > 1) ? 1 : 0;
        for (int i = start; i < split.length; i++) {
            result.add(split[i]);
        }
        if (result.size() > maxLines) {
            result = result.subList(result.size() - maxLines, result.size());
        }
        return result;
    }

    @GetMapping("/suggestions")
    public List<String> getDynamicSuggestions(
            @RequestParam(required = false, defaultValue = "COMMUTER") String mode) {
        boolean isRuralMode = "RURAL_QUIET".equalsIgnoreCase(mode);
        List<String> preCached = isRuralMode ? metadataCache.getCachedRuralSuggestions() : metadataCache.getCachedSuggestions();
        if (preCached != null) {
            return preCached;
        }
        synchronized (suggestionsLock) {
            List<String> cached = isRuralMode ? metadataCache.getCachedRuralSuggestions() : metadataCache.getCachedSuggestions();
            if (cached != null) {
                return cached;
            }

            Set<String> baseSuggestions = isRuralMode
                ? new LinkedHashSet<>(List.of(
                    "Substantial land or plenty of outdoor space (>= 0.5 acres / extensive grounds)",
                    "1+ acre private plot / smallholding",
                    "2+ acres extensive land / paddock",
                    "Gated entrance or electric private gates",
                    "Secluded / quiet rural setting with countryside views",
                    "Outbuildings, barn, stables or workshop",
                    "Wood-burning stove / log burner or Aga",
                    "Private driveway for 2+ cars",
                    "Dedicated home office / study",
                    "Dedicated utility room",
                    "South or South-West facing garden",
                    "Walk-in condition (no major DIY)",
                    "Pantry / larder storage",
                    "Open plan kitchen with breakfast bar / island"
                ))
                : new LinkedHashSet<>(List.of(
                    "Public transport (Train/Subway/Bus) to target <= 25 mins",
                    "High frequency public transport (>= 6 services/hr)",
                    "Top-tier secondary school catchment (East Ren / Bearsden / Jordanhill / Lenzie)",
                    "High-amenity neighbourhood (SIMD decile >= 8)",
                    "Nearest station has Free Park & Ride",
                    "Station has Category A step-free lift access",
                    "Downstairs WC present on ground floor",
                    "Master bedroom has attached en-suite",
                    "Living room direct access & sightline to garden",
                    "Plot allows outward rear kitchen extension into garden",
                    "Dedicated off-street parking or private driveway",
                    "Enclosed child-safe flat rear lawn",
                    "South or South-West facing garden",
                    "Dedicated utility room",
                    "Dedicated home office / study",
                    "Driveway for 2+ cars",
                    "Quiet cul-de-sac location",
                    "Walk-in condition (no major DIY)",
                    "Built-in / fitted wardrobes in bedrooms",
                    "Under-stairs / integrated storage cupboard",
                    "Pantry / larder storage",
                    "Floored attic / eaves storage",
                    "Garden space for trampoline / kids play area",
                    "Open plan kitchen with breakfast bar / island"
                ));

            Map<String, Integer> highlightFreq = new HashMap<>();
            for (String metaJson : repository.findAllMetadataJson()) {
                ExtractedPropertyMetadata meta = null;
                try {
                    meta = objectMapper.readValue(metaJson, ExtractedPropertyMetadata.class);
                } catch (Exception e) {
                    log.debug("Skipping malformed metadata JSON while building dynamic suggestions: {}", e.getMessage());
                }
                if (meta != null && meta.extractedHighlights() != null) {
                    for (String h : meta.extractedHighlights()) {
                        if (h == null || h.isBlank() || h.length() < 10) continue;
                        String lower = h.toLowerCase(Locale.ROOT);
                        if (lower.startsWith("verified by") || lower.contains("sq ft") || lower.contains("floor area") || lower.contains("floorplan")) {
                            continue;
                        }
                        if (!isRuralMode && isRuralOnlySuggestionText(lower)) {
                            continue;
                        }
                        highlightFreq.merge(h.trim(), 1, Integer::sum);
                    }
                }
            }

            highlightFreq.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                .limit(35)
                .forEach(e -> baseSuggestions.add(e.getKey()));

            List<String> result = new ArrayList<>(baseSuggestions);
            if (isRuralMode) {
                metadataCache.setCachedRuralSuggestions(result);
            } else {
                metadataCache.setCachedSuggestions(result);
            }
            return result;
        }
    }

    private static boolean isRuralOnlySuggestionText(String lower) {
        return lower.contains("outbuilding")
            || lower.contains("barn")
            || lower.contains("stable")
            || lower.contains("paddock")
            || lower.contains("smallholding")
            || lower.contains("steading")
            || lower.contains("equestrian")
            || lower.contains("wood-burning stove")
            || lower.contains("log burner")
            || lower.contains("gated entrance")
            || lower.contains("substantial land")
            || lower.contains("acre");
    }

    @PostMapping("/cancel-job")
    public ResponseEntity<Map<String, Object>> cancelJob(HttpServletRequest httpRequest) {
        if (scrapeJobCoordinator != null) {
            CurrentUser user = RequestUserContext.fromRequest(httpRequest);
            scrapeJobCoordinator.cancelActiveJob(user);
        } else {
            scraperService.cancelJob();
        }
        return ResponseEntity.ok(Map.of("message", "Background job cancellation requested."));
    }

    @PostMapping("/scrape")
    public ResponseEntity<?> triggerScrape(
            @Valid @RequestBody SearchFilterRequest request,
            @RequestParam(defaultValue = "false") boolean force,
            HttpServletRequest httpRequest) {
        metadataCache.invalidateSuggestions();
        String provider = request.portalProvider() != null && !request.portalProvider().isBlank()
            ? request.portalProvider().trim().toLowerCase(Locale.ROOT)
            : "rightmove";
        String effectiveCenter = request.isWholeScotland()
            ? SearchFilterRequest.WHOLE_SCOTLAND_LABEL
            : request.centerLocation();

        if (scrapeJobCoordinator == null) {
            RightmoveScraperService.ScrapeJobStatus status = scraperService.startBackgroundScrape(
                effectiveCenter,
                request.radiusMiles(),
                provider,
                request.propertyTypes(),
                request.maxPrice(),
                request.minBedrooms()
            );
            HttpStatus code = status.accepted() ? HttpStatus.ACCEPTED : HttpStatus.CONFLICT;
            return ResponseEntity.status(code).body(status);
        }

        CurrentUser user = RequestUserContext.fromRequest(httpRequest);
        ScrapeJobCoordinator.SubmitOutcome outcome = scrapeJobCoordinator.submitScrapeRequest(
            user,
            new ScrapeJobCoordinator.ScrapeSubmitRequest(
                effectiveCenter,
                request.radiusMiles(),
                provider,
                request.propertyTypes(),
                request.maxPrice(),
                request.minBedrooms()
            ),
            force
        );
        RightmoveScraperService.ScrapeJobStatus currentStatus = scraperService.getScrapeJobStatus();
        @SuppressWarnings("unchecked")
        Map<String, Object> body = objectMapper.convertValue(currentStatus, LinkedHashMap.class);
        body.put("accepted", outcome.accepted());
        body.put("alreadyCovered", outcome.alreadyCovered());
        body.put("userLimitReached", outcome.userLimitReached());
        body.put("jobId", outcome.jobId());
        body.put("queuePosition", outcome.queuePosition());
        body.put("coveredAt", outcome.coveredAt());
        body.put("coveredByLabel", outcome.coveredByLabel());
        body.put("statusMessage", outcome.message());
        body.put("queueSnapshot", outcome.queueSnapshot());
        return ResponseEntity.status(outcome.httpStatus()).body(body);
    }

    @PostMapping("/scrape/coverage")
    public ScrapeJobCoordinator.CoverageCheckResult checkScrapeCoverage(
            @Valid @RequestBody SearchFilterRequest request,
            HttpServletRequest httpRequest) {
        CurrentUser user = RequestUserContext.fromRequest(httpRequest);
        String provider = request.portalProvider() != null && !request.portalProvider().isBlank()
            ? request.portalProvider().trim().toLowerCase(Locale.ROOT)
            : "rightmove";
        boolean isWholeScotland = request.isWholeScotland();
        String effectiveCenter = isWholeScotland
            ? SearchFilterRequest.WHOLE_SCOTLAND_LABEL
            : request.centerLocation();
        if (scrapeJobCoordinator == null) {
            return new ScrapeJobCoordinator.CoverageCheckResult(
                false, null, null, null, ScrapeJobCoordinator.USER_MAX_RADIUS_MILES,
                !user.isAdmin() && !isWholeScotland && request.radiusMiles() > ScrapeJobCoordinator.USER_MAX_RADIUS_MILES
            );
        }
        return scrapeJobCoordinator.checkCoverage(
            user,
            new ScrapeJobCoordinator.ScrapeSubmitRequest(
                effectiveCenter,
                request.radiusMiles(),
                provider,
                request.propertyTypes(),
                request.maxPrice(),
                request.minBedrooms()
            )
        );
    }

    @GetMapping("/scrape/jobs")
    public ScrapeJobCoordinator.ScrapeJobsSnapshot getScrapeJobs(HttpServletRequest httpRequest) {
        CurrentUser user = RequestUserContext.fromRequest(httpRequest);
        if (scrapeJobCoordinator == null) {
            return new ScrapeJobCoordinator.ScrapeJobsSnapshot(null, List.of(), 0, null, List.of());
        }
        return scrapeJobCoordinator.getQueueSnapshotForUser(user);
    }

    @DeleteMapping("/scrape/jobs/{jobId}")
    public ResponseEntity<?> cancelQueuedOrRunningJob(
            @PathVariable Long jobId,
            HttpServletRequest httpRequest) {
        CurrentUser user = RequestUserContext.fromRequest(httpRequest);
        if (scrapeJobCoordinator == null) {
            scraperService.cancelJob();
            return ResponseEntity.ok(Map.of("cancelled", true, "jobId", jobId));
        }
        ScrapeJobCoordinator.AnonymizedJobView cancelled = scrapeJobCoordinator.cancelJob(user, jobId);
        return ResponseEntity.ok(cancelled);
    }

    @GetMapping("/scrape/queue-stats")
    public ScrapeQueueService.QueueStats getScrapeQueueStats() {
        return scraperService.getQueueStats();
    }

    @PostMapping("/scrape/resume")
    public ResponseEntity<RightmoveScraperService.ScrapeJobStatus> resumeScrapeQueue(
            @RequestParam(defaultValue = "false") boolean includeFailed,
            HttpServletRequest httpRequest) {
        RequestUserContext.requireAdmin(httpRequest);
        metadataCache.invalidateSuggestions();
        RightmoveScraperService.ScrapeJobStatus status = scraperService.startBackgroundResumeQueue(includeFailed);
        if (!status.accepted()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(status);
        }
        return status.running()
            ? ResponseEntity.status(HttpStatus.ACCEPTED).body(status)
            : ResponseEntity.ok(status);
    }

    @GetMapping("/scrape/schedule")
    public ResponseEntity<?> getScheduleInfo() {
        if (scheduler == null) {
            return ResponseEntity.ok(Map.of("enabled", false, "status", "Scheduler not initialized in this environment"));
        }
        PropertyDailyFetchScheduler.ScheduleInfo info = scheduler.getScheduleInfo();
        @SuppressWarnings("unchecked")
        Map<String, Object> body = objectMapper.convertValue(info, LinkedHashMap.class);
        List<DailyScheduleConsolidator.ConsolidatedSweep> sweeps = scheduler.previewConsolidatedSweeps();
        List<Map<String, Object>> anonymizedSweeps = new ArrayList<>(sweeps.size());
        for (DailyScheduleConsolidator.ConsolidatedSweep s : sweeps) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("centerLocation", s.centerLocation());
            row.put("radiusMiles", s.radiusMiles());
            row.put("portalProvider", s.portalProvider());
            row.put("propertyTypes", s.propertyTypes());
            row.put("maxPrice", s.maxPrice());
            row.put("minBedrooms", s.minBedrooms());
            row.put("mergedScheduleCount", s.mergedScheduleCount());
            anonymizedSweeps.add(row);
        }
        body.put("consolidatedSweeps", anonymizedSweeps);
        PropertyDailyFetchScheduler.DailyRunStatus dailyStatus = scheduler.getDailyRunStatus();
        body.put("ranToday", dailyStatus.ranToday());
        body.put("inProgressToday", dailyStatus.inProgressToday());
        body.put("missedToday", dailyStatus.missedToday());
        body.put("todayUkDate", dailyStatus.todayUkDate());
        body.put("scheduledTimeUk", dailyStatus.scheduledTimeUk());
        body.put("lastDailyJobStatus", dailyStatus.lastDailyJobStatus());
        if (dailyStatus.effectiveLastRunTime() != null) {
            body.put("lastRunTime", dailyStatus.effectiveLastRunTime());
        }
        return ResponseEntity.ok(body);
    }

    @PostMapping("/scrape/schedule/trigger")
    public ResponseEntity<RightmoveScraperService.ScrapeJobStatus> triggerScheduledFetch(
            @RequestParam(defaultValue = "false") boolean force,
            HttpServletRequest httpRequest) {
        RequestUserContext.requireAdmin(httpRequest);
        if (scheduler == null) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).build();
        }
        metadataCache.invalidateSuggestions();
        RightmoveScraperService.ScrapeJobStatus status = scheduler.triggerManualFetch(force);
        HttpStatus code = status.accepted() ? HttpStatus.ACCEPTED : HttpStatus.CONFLICT;
        return ResponseEntity.status(code).body(status);
    }

    @DeleteMapping("/clear")
    public ResponseEntity<Map<String, Object>> clearAllProperties(
            @RequestParam(defaultValue = "false") boolean confirm,
            HttpServletRequest httpRequest) {
        RequestUserContext.requireAdmin(httpRequest);
        if (!confirm) {
            return ResponseEntity.badRequest().body(Map.of(
                "status", "Pass ?confirm=true to clear database."
            ));
        }
        if (embeddingService.isEmbeddingInProgress()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "deletedCount", 0L,
                "totalIndexedCount", repository.count(),
                "status", "Cannot clear database while vector embedding batch is running. Wait for it to finish."
            ));
        }
        if (!scraperService.tryAcquireMaintenanceLock()) {
            RightmoveScraperService.ScrapeJobStatus active = scraperService.getScrapeJobStatus();
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "deletedCount", 0L,
                "totalIndexedCount", active.totalIndexedCount(),
                "status", "Cannot clear database while background fetch/indexing is running (" + active.targetCenter() + ", " + active.targetRadiusMiles() + " mi). Wait for it to finish."
            ));
        }
        try {
            scraperService.beginMaintenanceClearJob();
            long countBefore = repository.count();
            Runnable dbDelete = () -> repository.deleteAllInBatch();
            if (transactionTemplate != null) {
                transactionTemplate.executeWithoutResult(status -> dbDelete.run());
            } else {
                dbDelete.run();
            }

            // Post-commit cleanup executed strictly inside the maintenance lock so concurrent scrapes cannot race.
            metadataCache.clear();
            commuteAdvisoryService.invalidateAll();
            embeddingService.clearCriteriaBatchCache();
            if (priceHistoryService != null) {
                priceHistoryService.clearAll();
            }
            scraperService.clearAllDownloadedMedia();
            scraperService.clearScrapeQueue();
            if (scrapeJobCoordinator != null) {
                scrapeJobCoordinator.clearCoverageEnvelopes();
            }
            scraperService.resetStateOnDatabaseClear();

            String msg = "Cleared " + countBefore + " properties and local downloaded images from PostgreSQL & disk (shortlist & Home Report notes preserved by listing ID).";
            log.info(msg);
            return ResponseEntity.ok(Map.of(
                "deletedCount", countBefore,
                "totalIndexedCount", 0L,
                "status", msg
            ));
        } finally {
            scraperService.releaseMaintenanceLock();
        }
    }

    @PostMapping("/rank")
    public List<RankedPropertyResponse> filterAndRank(
            @Valid @RequestBody SearchFilterRequest request,
            HttpServletRequest httpRequest) {
        String userId = RequestUserContext.fromRequest(httpRequest).userId();
        List<String> allowedTypesLower = (request.propertyTypes() == null || request.propertyTypes().isEmpty())
            ? List.of()
            : request.propertyTypes().stream().map(t -> t.toLowerCase(Locale.ROOT)).toList();

        String workflowTab = request.workflowFilter() != null ? request.workflowFilter().trim().toUpperCase(Locale.ROOT) : "ALL";
        boolean isDedicatedWorkflowTab = "SHORTLISTED".equals(workflowTab) || "HIDDEN".equals(workflowTab);
        boolean showAllInDb = Boolean.TRUE.equals(request.bypassHardFilters()) || isDedicatedWorkflowTab;

        List<String> filterListingIds = null;
        if (isDedicatedWorkflowTab) {
            filterListingIds = "SHORTLISTED".equals(workflowTab)
                ? buyerWorkflowService.getShortlistedListingIds(userId)
                : buyerWorkflowService.getHiddenListingIds(userId);
            if (filterListingIds.isEmpty()) {
                return List.of();
            }
        }

        boolean isRuralMode = "RURAL_QUIET".equalsIgnoreCase(request.searchMode());
        boolean isWholeScotland = request.isWholeScotland();
        double[] resolvedCenterCoords = isWholeScotland || showAllInDb
            ? null
            : stationService.resolveCenterCoordinatesOptional(request.centerLocation()).orElse(null);
        double minPlotAcres = request.minPlotAcres() != null ? request.minPlotAcres() : 0.0;
        boolean reqGated = Boolean.TRUE.equals(request.requireGated());

        List<IndexedPropertyEntity> candidates = queryCandidatesWithoutLlmLog(
            showAllInDb, allowedTypesLower, request.maxPrice(), request.minBedrooms(), filterListingIds,
            isWholeScotland, resolvedCenterCoords, request.radiusMiles(), isRuralMode, minPlotAcres, reqGated
        );
        long totalInDb = scraperService != null && scraperService.getScrapeJobStatus() != null
                && scraperService.getScrapeJobStatus().totalIndexedCount() > 0
            ? scraperService.getScrapeJobStatus().totalIndexedCount()
            : candidates.size();

        // FEAT-05: Single batch query for per-user buyer workflow & Home Report state across all candidates (zero N+1)
        List<String> candidateIds = candidates.stream().map(IndexedPropertyEntity::getListingId).toList();
        Map<String, BuyerWorkflowState> workflowMap = buyerWorkflowService.loadStatesForListings(userId, candidateIds);

        return filterAndRankCandidates(request, candidates, workflowMap, totalInDb);
    }

    /**
     * Evaluates a batch of property entities for mobile offline sync, preserving full detail texts
     * (rawDescription and llmResponseLog) and price history.
     */
    public List<RankedPropertyResponse> evaluatePropertiesForSync(
            SearchFilterRequest baseRequest,
            List<IndexedPropertyEntity> entities,
            Map<String, BuyerWorkflowState> workflowMap,
            long totalInDb) {
        if (entities == null || entities.isEmpty()) {
            return List.of();
        }
        List<RankedPropertyResponse> evaluated = filterAndRankCandidates(baseRequest, entities, workflowMap, totalInDb);
        Map<String, IndexedPropertyEntity> byId = new HashMap<>(entities.size());
        for (IndexedPropertyEntity e : entities) {
            if (e != null && e.getListingId() != null) {
                byId.put(e.getListingId(), e);
            }
        }
        List<RankedPropertyResponse> enriched = new ArrayList<>(evaluated.size());
        for (RankedPropertyResponse r : evaluated) {
            IndexedPropertyEntity entity = byId.get(r.listingId());
            if (entity != null) {
                enriched.add(r.withDetailTexts(entity.getRawDescription(), entity.getLlmResponseLog())
                    .withAllImageUrls(parseFullImageUrls(entity)));
            } else {
                enriched.add(r);
            }
        }
        return enriched;
    }

    public List<RankedPropertyResponse> filterAndRankCandidates(
            SearchFilterRequest request,
            List<IndexedPropertyEntity> candidates,
            Map<String, BuyerWorkflowState> workflowMap,
            long totalInDb) {
        long rankStartNanos = System.nanoTime();
        List<String> allowedTypesLower = (request.propertyTypes() == null || request.propertyTypes().isEmpty())
            ? List.of()
            : request.propertyTypes().stream().map(t -> t.toLowerCase(Locale.ROOT)).toList();

        int criteriaCount = request.dynamicCriteria() == null ? 0 : request.dynamicCriteria().size();
        List<String> ruleSummaries = request.dynamicCriteria() == null
            ? List.of()
            : request.dynamicCriteria().stream().map(c -> c.rule() + " [" + c.priority() + "]").toList();

        int minFreq = Math.max(0, request.minServicesPerHour());
        String workflowTab = request.workflowFilter() != null ? request.workflowFilter().trim().toUpperCase(Locale.ROOT) : "ALL";
        boolean isDedicatedWorkflowTab = "SHORTLISTED".equals(workflowTab) || "HIDDEN".equals(workflowTab);
        boolean showAllInDb = Boolean.TRUE.equals(request.bypassHardFilters()) || isDedicatedWorkflowTab;

        boolean isRuralMode = "RURAL_QUIET".equalsIgnoreCase(request.searchMode());
        boolean isWholeScotland = request.isWholeScotland();
        String effectiveCenter = isWholeScotland
            ? (isRuralMode ? SearchFilterRequest.WHOLE_SCOTLAND_LABEL : "Glasgow Central")
            : request.centerLocation();
        double minPlotAcres = request.minPlotAcres() != null ? request.minPlotAcres() : 0.0;
        boolean reqSubstantialLand = Boolean.TRUE.equals(request.requireSubstantialLand());
        boolean reqGated = Boolean.TRUE.equals(request.requireGated());

        boolean hasSecondCommuter = !isRuralMode && request.secondCenterLocation() != null && !request.secondCenterLocation().isBlank();
        List<String> effectiveSecondModes = (request.secondTransportModes() != null && !request.secondTransportModes().isEmpty())
            ? request.secondTransportModes()
            : request.transportModes();
        int maxSecondMins = request.maxSecondCommuteMins() != null && request.maxSecondCommuteMins() > 0
            ? request.maxSecondCommuteMins()
            : 45;
        int maxUpfrontCash = request.maxUpfrontCashGbp() != null ? request.maxUpfrontCashGbp() : 0;

        double[] resolvedCenterCoords = isWholeScotland
            ? null
            : resolveCenterCoordsWithMedianFallback(request.centerLocation(), candidates, showAllInDb);
        double[] prePrimaryTargetCoords = stationService.resolveCenterCoordinates(effectiveCenter);
        double[] preSecondTargetCoords = hasSecondCommuter
            ? stationService.resolveCenterCoordinates(request.secondCenterLocation())
            : null;

        Comparator<RankedPropertyResponse> rankComparator = isRuralMode
            ? (isWholeScotland
                ? Comparator.comparingInt(PropertyAgentController::countMissedMustHaves)
                    .thenComparing(Comparator.comparingInt(RankedPropertyResponse::overallScore).reversed())
                    .thenComparing(Comparator.comparingInt(RankedPropertyResponse::ruralScore).reversed())
                    .thenComparing((a, b) -> Double.compare(
                        b.estimatedPlotAcres() != null ? b.estimatedPlotAcres() : -1.0,
                        a.estimatedPlotAcres() != null ? a.estimatedPlotAcres() : -1.0))
                    .thenComparingInt(RankedPropertyResponse::priceGbp)
                : Comparator.comparingInt(PropertyAgentController::countMissedMustHaves)
                    .thenComparing(Comparator.comparingInt(RankedPropertyResponse::overallScore).reversed())
                    .thenComparing((a, b) -> Double.compare(
                        b.estimatedPlotAcres() != null ? b.estimatedPlotAcres() : -1.0,
                        a.estimatedPlotAcres() != null ? a.estimatedPlotAcres() : -1.0))
                    .thenComparingDouble(RankedPropertyResponse::distanceFromTargetMiles)
                    .thenComparingInt(RankedPropertyResponse::priceGbp))
            : Comparator.comparingInt(PropertyAgentController::countMissedMustHaves)
                .thenComparing(Comparator.comparingInt(RankedPropertyResponse::overallScore).reversed())
                .thenComparingInt(RankedPropertyResponse::doorToTargetMins)
                .thenComparing(Comparator.comparingInt(RankedPropertyResponse::servicesPerHourPeak).reversed())
                .thenComparingInt(RankedPropertyResponse::priceGbp);

        List<IndexedPropertyEntity> filteredCandidates = candidates.stream()
            .filter(p -> {
                BuyerWorkflowState wf = workflowMap.getOrDefault(p.getListingId(), BuyerWorkflowState.empty());
                return switch (workflowTab) {
                    case "SHORTLISTED" -> wf.shortlisted() && !wf.hidden();
                    case "HIDDEN" -> wf.hidden();
                    default -> !wf.hidden();
                };
            })
            .filter(p -> showAllInDb || allowedTypesLower.isEmpty() || (p.getPropertyType() != null && allowedTypesLower.contains(p.getPropertyType().toLowerCase(Locale.ROOT))))
            .filter(p -> showAllInDb || isWholeScotland || resolvedCenterCoords == null || request.radiusMiles() <= 0
                || stationService.calculateDistanceFromCoordsMiles(resolvedCenterCoords, p) <= request.radiusMiles())
            .filter(p -> showAllInDb || request.maxPrice() <= 0 || p.getPriceGbp() <= request.maxPrice())
            .filter(p -> showAllInDb || request.minBedrooms() <= 0 || p.getBedrooms() >= request.minBedrooms())
            .filter(p -> showAllInDb || isRuralMode || !request.requireFreeStationParking() || p.isStationFreeParking() || stationService.hasNearbyFreeParkingStation(p, 3.0))
            .filter(p -> showAllInDb || isRuralMode || !request.requireStepFreeCategoryA() || "A".equalsIgnoreCase(p.getStationAccessibilityCategory()) || stationService.hasNearbyCategoryAStation(p, 3.0))
            .toList();

        // Pre-warm semantic criteria batch cache sequentially before parallelStream()
        // so ForkJoinPool.commonPool() workers never block on HTTP/pgvector I/O.
        if (embeddingService != null && request.dynamicCriteria() != null && !request.dynamicCriteria().isEmpty()
                && filteredCandidates.size() >= 64) {
            for (SearchFilterRequest.CriterionWeight c : request.dynamicCriteria()) {
                if (c != null && c.rule() != null && !c.rule().isBlank()) {
                    try {
                        embeddingService.findBestMatchesForCriteriaBatch(c.rule());
                    } catch (Exception warmEx) {
                        log.debug("Criteria pre-warm skipped for '{}': {}", c.rule(), warmEx.getMessage());
                    }
                }
            }
        }

        List<RankedPropertyResponse> ranked = (filteredCandidates.size() >= 64
                ? filteredCandidates.parallelStream()
                : filteredCandidates.stream())
            .map(entity -> {
                BuyerWorkflowState wf = workflowMap.getOrDefault(entity.getListingId(), BuyerWorkflowState.empty());
                return evaluateCandidate(
                    entity, wf, request, hasSecondCommuter, effectiveSecondModes,
                    prePrimaryTargetCoords, preSecondTargetCoords
                );
            })
            .filter(r -> showAllInDb || isRuralMode || isWholeScotland || request.maxDoorToCentralCommuteMins() <= 0 || r.doorToTargetMins() <= request.maxDoorToCentralCommuteMins())
            .filter(r -> showAllInDb || isRuralMode || isWholeScotland || r.servicesPerHourPeak() >= minFreq)
            .filter(r -> showAllInDb || isRuralMode || !hasSecondCommuter || r.secondCommute() == null || r.secondCommute().doorToTargetMins() <= maxSecondMins)
            .filter(r -> showAllInDb || !isRuralMode || minPlotAcres <= 0.0 || (r.estimatedPlotAcres() != null && r.estimatedPlotAcres() >= minPlotAcres))
            .filter(r -> showAllInDb || !isRuralMode || !reqSubstantialLand || HeuristicMetadataExtractor.isSubstantialLand(r.metadata(), r.propertyType()))
            .filter(r -> showAllInDb || !isRuralMode || !reqGated || r.gatedProperty())
            .filter(r -> showAllInDb || maxUpfrontCash <= 0 || r.costBreakdown() == null || r.costBreakdown().totalUpfrontCashGbp() <= maxUpfrontCash)
            .sorted(rankComparator)
            .collect(Collectors.toList());

        if (priceHistoryService != null && !ranked.isEmpty()) {
            Map<String, List<PriceHistoryEvent>> priceHistoryMap = priceHistoryService.getHistoryForListings(
                ranked.stream().map(RankedPropertyResponse::listingId).toList()
            );
            if (!priceHistoryMap.isEmpty()) {
                for (int i = 0; i < ranked.size(); i++) {
                    RankedPropertyResponse r = ranked.get(i);
                    List<PriceHistoryEvent> events = priceHistoryMap.getOrDefault(r.listingId(), List.of());
                    if (!events.isEmpty()) {
                        ranked.set(i, r.withPriceHistory(events));
                    }
                }
            }
        }

        String topSummary = ranked.stream()
            .limit(3)
            .map(r -> r.address() + " (" + r.overallScore() + "/100 via " + r.bestTransitMode() + " " + r.doorToTargetMins() + "m)")
            .collect(Collectors.joining(", "));

        long elapsedMs = (System.nanoTime() - rankStartNanos) / 1_000_000L;
        log.info("Re-rank executed: tab={}, target='{}'{}, modes={}, minFreq={}/hr, {} active criteria {}{} -> {}/{} DB properties displayed ({} ms). Top 3: [{}]",
            workflowTab,
            effectiveCenter,
            hasSecondCommuter ? " + PartnerB='" + request.secondCenterLocation() + "'" : "",
            request.transportModes(),
            minFreq,
            criteriaCount,
            ruleSummaries,
            showAllInDb ? " (Bypassing hard cutoffs)" : "",
            ranked.size(),
            totalInDb,
            elapsedMs,
            topSummary);

        return ranked;
    }

    private static int countMissedMustHaves(RankedPropertyResponse r) {
        if (r == null || r.compromisedCriteria() == null || r.compromisedCriteria().isEmpty()) {
            return 0;
        }
        int missed = 0;
        for (String c : r.compromisedCriteria()) {
            if (c != null && c.contains("[MUST_HAVE Missing]")) {
                missed++;
            }
        }
        return missed;
    }

    private double[] resolveCenterCoordsWithMedianFallback(
            String centerLocation,
            List<IndexedPropertyEntity> candidates,
            boolean showAllInDb) {
        Optional<double[]> known = stationService.resolveCenterCoordinatesOptional(centerLocation);
        if (known.isPresent()) {
            return known.get();
        }
        if (showAllInDb) {
            return null;
        }
        List<Double> lats = new ArrayList<>();
        List<Double> lons = new ArrayList<>();
        for (IndexedPropertyEntity p : candidates) {
            double[] c = stationService.resolvePropertyCoordinates(p);
            if (StationCommuteService.isValidCoordinates(c[0], c[1])) {
                lats.add(c[0]);
                lons.add(c[1]);
            }
        }
        if (lats.isEmpty()) {
            log.warn("Unknown centerLocation '{}' and no valid candidate coordinates — skipping radius gate.", centerLocation);
            return null;
        }
        Collections.sort(lats);
        Collections.sort(lons);
        double medLat = lats.get(lats.size() / 2);
        double medLon = lons.get(lons.size() / 2);
        log.warn("Unknown centerLocation '{}' — falling back to median candidate coordinates ({}, {})", centerLocation, medLat, medLon);
        return new double[]{medLat, medLon};
    }

    private RankedPropertyResponse evaluateCandidate(
            IndexedPropertyEntity entity,
            BuyerWorkflowState wf,
            SearchFilterRequest request,
            boolean hasSecondCommuter,
            List<String> effectiveSecondModes) {
        return evaluateCandidate(entity, wf, request, hasSecondCommuter, effectiveSecondModes, null, null);
    }

    private RankedPropertyResponse evaluateCandidate(
            IndexedPropertyEntity entity,
            BuyerWorkflowState wf,
            SearchFilterRequest request,
            boolean hasSecondCommuter,
            List<String> effectiveSecondModes,
            double[] prePrimaryTargetCoords,
            double[] preSecondTargetCoords) {
        boolean isRuralMode = "RURAL_QUIET".equalsIgnoreCase(request.searchMode());
        ExtractedPropertyMetadata strictMeta = metadataCache.computeIfAbsent(entity.getListingId(), id -> {
            ExtractedPropertyMetadata stored = null;
            if (entity.getMetadataJson() != null && !entity.getMetadataJson().isBlank()) {
                try {
                    stored = objectMapper.readValue(entity.getMetadataJson(), ExtractedPropertyMetadata.class);
                    boolean isLlmVerified = "VISION_LLM".equalsIgnoreCase(entity.getMetadataSource())
                        || "TEXT_LLM".equalsIgnoreCase(entity.getMetadataSource())
                        || (entity.getMetadataSource() == null && stored.extractedHighlights() != null
                            && stored.extractedHighlights().stream().anyMatch(h -> h.startsWith("Verified by Ollama")));
                    if (isLlmVerified) {
                        if (stored.landSizeCategory() == null || stored.settingPrivacy() == null) {
                            return sharedHeuristicExtractor.enrichLegacyRuralFields(
                                stored, entity.getRawDescription(), entity.getTitle(), entity.getPropertyType()
                            );
                        }
                        return stored;
                    }
                } catch (Exception ex) {
                    log.debug("Could not parse metadata_json for {}: {}", entity.getListingId(), ex.getMessage());
                }
            }
            ExtractedPropertyMetadata heuristic = ollamaAgent.heuristicExtract(entity.getRawDescription());
            ExtractedPropertyMetadata resolved = heuristic;
            if (stored != null && stored.extractedHighlights() != null && !stored.extractedHighlights().isEmpty()) {
                Set<String> mergedHighlights = new LinkedHashSet<>(heuristic.extractedHighlights());
                mergedHighlights.addAll(stored.extractedHighlights());
                resolved = new ExtractedPropertyMetadata(
                    heuristic.hasDownstairsWc(),
                    heuristic.hasMasterEnsuite(),
                    heuristic.totalBathrooms(),
                    heuristic.livingRoomLocation(),
                    heuristic.directGardenAccessFromLiving(),
                    heuristic.gardenSightlineFromSofa(),
                    heuristic.kitchenLayout(),
                    heuristic.kitchenExtensionPotentialToRear(),
                    heuristic.hasUtilityRoom(),
                    heuristic.hasDedicatedStudyOrOffice(),
                    heuristic.garageType(),
                    heuristic.gardenEnclosedForKids(),
                    heuristic.gardenOrientation(),
                    heuristic.drivewayCarCapacity(),
                    heuristic.interiorCondition(),
                    heuristic.epcRating(),
                    heuristic.heatingType(),
                    new ArrayList<>(mergedHighlights),
                    heuristic.estimatedPlotAcres(),
                    heuristic.landSizeCategory(),
                    heuristic.settingPrivacy(),
                    heuristic.hasOutbuildingsOrLandUse(),
                    heuristic.isGatedProperty(),
                    heuristic.hasWoodStoveOrAga(),
                    heuristic.ruralUtilitiesNote()
                );
            }
            if (resolved != null && (resolved.landSizeCategory() == null || resolved.settingPrivacy() == null)) {
                resolved = sharedHeuristicExtractor.enrichLegacyRuralFields(
                    resolved, entity.getRawDescription(), entity.getTitle(), entity.getPropertyType()
                );
            }
            return resolved;
        });

        StationProfile defaultStation = stationService.resolveStation(entity.getNearestStationName());
        String effectiveTarget = request.isWholeScotland()
            ? (isRuralMode ? SearchFilterRequest.WHOLE_SCOTLAND_LABEL : "Glasgow Central")
            : request.centerLocation();
        StationCommuteService.TransitEvaluation transit = isRuralMode
            ? stationService.evaluateRuralFastPath(entity, defaultStation, effectiveTarget, prePrimaryTargetCoords)
            : stationService.evaluateBestPublicTransport(
                entity, defaultStation, effectiveTarget, request.transportModes(), prePrimaryTargetCoords
            );
        StationCommuteService.TransitEvaluation secondTransit = hasSecondCommuter
            ? stationService.evaluateBestPublicTransport(
                entity, defaultStation, request.secondCenterLocation(), effectiveSecondModes, preSecondTargetCoords)
            : null;
        StationProfile effectiveStation = transit.bestStation() != null ? transit.bestStation() : defaultStation;
        double[] resolvedCoords = stationService.resolvePropertyCoordinates(entity);

        return ollamaAgent.evaluateAndScoreProperty(
            entity, strictMeta, effectiveStation, transit, secondTransit, wf, resolvedCoords, request
        );
    }

    /**
     * IMP-01 & REF-04: Lightweight projection query excluding bulky llm_response_log (20-40KB/row),
     * executed via Spring JdbcClient + declarative CANDIDATE_ROW_MAPPER.
     */
    private List<IndexedPropertyEntity> queryCandidatesWithoutLlmLog(
            boolean showAllInDb,
            List<String> allowedTypesLower,
            int maxPrice,
            int minBedrooms,
            List<String> filterListingIds,
            boolean isWholeScotland,
            double[] resolvedCenterCoords,
            double radiusMiles,
            boolean isRuralMode,
            double minPlotAcres,
            boolean reqGated) {
        if (jdbcClient == null) {
            return repository != null ? repository.findAll() : List.of();
        }
        StringBuilder sql = new StringBuilder("""
            SELECT listing_id, title, address, property_type, price_gbp, previous_price_gbp,
                   price_qualifier, price_changed_at, last_seen_at, bedrooms,
                   distance_from_glasgow_central_miles, latitude, longitude,
                   rightmove_url, thumbnail_url, floorplan_url, raw_description,
                   nearest_station_name, distance_to_station_miles, fastest_train_mins,
                   estimated_door_to_central_mins, station_free_parking, station_accessibility_category,
                   nearest_bus_stop_name, distance_to_bus_stop_miles, walk_to_bus_stop_mins,
                   bus_frequency_peak_per_hour, bus_route_refs, bus_primary_operator, bus_osm_verified,
                   has_downstairs_wc, has_master_ensuite, direct_garden_access_from_living,
                   estimated_plot_acres, has_substantial_land, is_gated_property AS gated_property, rural_setting_tier,
                   metadata_json, all_images_json, all_floorplans_json, downloaded_image_count,
                   metadata_source, metadata_model, analyzed_at, indexed_at, '' AS llm_response_log
            FROM indexed_properties
            WHERE 1 = 1
        """);
        List<Object> params = new ArrayList<>();
        if (filterListingIds != null && !filterListingIds.isEmpty()) {
            String placeholders = filterListingIds.stream().map(id -> "?").collect(Collectors.joining(", "));
            sql.append(" AND listing_id IN (").append(placeholders).append(")");
            params.addAll(filterListingIds);
        }
        if (!showAllInDb && !allowedTypesLower.isEmpty() && allowedTypesLower.size() < PortalListingCandidate.ALL_PROPERTY_TYPE_COUNT) {
            String placeholders = allowedTypesLower.stream().map(t -> "?").collect(Collectors.joining(", "));
            sql.append(" AND LOWER(property_type) IN (").append(placeholders).append(")");
            params.addAll(allowedTypesLower);
        }
        if (!showAllInDb) {
            if (maxPrice > 0) {
                sql.append(" AND price_gbp <= ?");
                params.add(maxPrice);
            }
            if (minBedrooms > 1) {
                sql.append(" AND bedrooms >= ?");
                params.add(minBedrooms);
            }
            if (!isWholeScotland && resolvedCenterCoords != null && radiusMiles > 0.0
                    && StationCommuteService.isValidCoordinates(resolvedCenterCoords[0], resolvedCenterCoords[1])) {
                // Conservative lat/lon bounding box (+1.5 mi padding) so idx_prop_coords cuts I/O
                // while retaining zero-coordinate rows for station-location fallback.
                double padMiles = radiusMiles + 1.5;
                double dLat = padMiles / 69.0;
                double cosLat = Math.max(0.2, Math.cos(Math.toRadians(resolvedCenterCoords[0])));
                double dLon = padMiles / (69.0 * cosLat);
                sql.append(" AND (latitude = 0 OR longitude = 0 OR (latitude BETWEEN ? AND ? AND longitude BETWEEN ? AND ?))");
                params.add(resolvedCenterCoords[0] - dLat);
                params.add(resolvedCenterCoords[0] + dLat);
                params.add(resolvedCenterCoords[1] - dLon);
                params.add(resolvedCenterCoords[1] + dLon);
            }
            if (isRuralMode) {
                if (minPlotAcres > 0.0) {
                    sql.append(" AND (estimated_plot_acres IS NULL OR estimated_plot_acres >= ?)");
                    params.add(minPlotAcres);
                }
                if (reqGated) {
                    sql.append(" AND is_gated_property = TRUE");
                }
            }
        }

        return jdbcClient.sql(sql.toString())
            .params(params)
            .query(CANDIDATE_ROW_MAPPER)
            .list();
    }

    @GetMapping("/semantic-search")
    public ResponseEntity<?> semanticSearch(
            @RequestParam String q,
            @RequestParam(defaultValue = "0.50") double minSimilarity,
            @RequestParam(defaultValue = "20") int limit) {
        if (q == null || q.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "Query parameter 'q' is required"));
        }
        String cleanQuery = q.trim();
        if (cleanQuery.length() > 500) {
            cleanQuery = cleanQuery.substring(0, 500);
        }
        double safeMinSim = (Double.isNaN(minSimilarity) || Double.isInfinite(minSimilarity))
            ? 0.50
            : Math.max(0.0, Math.min(1.0, minSimilarity));
        int safeLimit = Math.max(1, Math.min(100, limit));
        List<PropertyEmbeddingService.SemanticSearchResult> results = embeddingService.semanticSearch(cleanQuery, safeMinSim, safeLimit);
        return ResponseEntity.ok(Map.of(
                "query", cleanQuery,
                "minSimilarity", safeMinSim,
                "count", results.size(),
                "results", results
        ));
    }

    @GetMapping("/embedding-stats")
    public PropertyEmbeddingService.EmbeddingStats getEmbeddingStats() {
        return embeddingService.getEmbeddingStats();
    }

    @PostMapping("/embed-all")
    public ResponseEntity<?> triggerEmbedAll(
            @RequestParam(defaultValue = "false") boolean force,
            HttpServletRequest httpRequest) {
        RequestUserContext.requireAdmin(httpRequest);
        if (embeddingService.isEmbeddingInProgress()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "status", "ALREADY_RUNNING",
                    "message", "Vector embedding batch process is already running."
            ));
        }
        if (scraperService.isJobRunning() || !scraperService.tryAcquireMaintenanceLock()) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                    "status", "BUSY",
                    "message", "Wait for active scrape/re-analysis job to complete before syncing embeddings."
            ));
        }
        try {
            scraperService.beginMaintenanceJob(
                "VECTOR_EMBED_BATCH",
                "Generating pgvector embeddings...",
                "Syncing property vector embeddings in background..."
            );
            Thread.ofVirtual().name("bg-property-embedder").start(() -> {
                try {
                    embeddingService.embedAllProperties(force);
                } catch (Exception e) {
                    log.error("Batch embedding task error: {}", e.getMessage(), e);
                } finally {
                    scraperService.releaseMaintenanceLock();
                }
            });
        } catch (Throwable t) {
            scraperService.releaseMaintenanceLock();
            throw t;
        }
        return ResponseEntity.accepted().body(Map.of(
                "status", "STARTED",
                "message", "Vector embedding batch process started in background."
        ));
    }
}
