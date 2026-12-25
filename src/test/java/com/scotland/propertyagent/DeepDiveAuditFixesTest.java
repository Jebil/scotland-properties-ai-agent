package com.scotland.propertyagent;

import com.scotland.propertyagent.entity.IndexedPropertyEntity;
import com.scotland.propertyagent.entity.ScrapeJobRequestEntity;
import com.scotland.propertyagent.model.ExtractedPropertyMetadata;
import com.scotland.propertyagent.model.RankedPropertyResponse;
import com.scotland.propertyagent.model.SchoolAndAreaProfile;
import com.scotland.propertyagent.model.SearchFilterRequest;
import com.scotland.propertyagent.model.StationProfile;
import com.scotland.propertyagent.repository.ScrapeJobRequestRepository;
import com.scotland.propertyagent.security.LocalSessionAuthService;
import com.scotland.propertyagent.service.app.OsmOverpassTransitClient;
import com.scotland.propertyagent.service.app.PropertyScoringEngine;
import com.scotland.propertyagent.service.app.ReadOnlySqlExecutor;
import com.scotland.propertyagent.service.app.ScotlandSchoolAndAreaService;
import com.scotland.propertyagent.service.app.StationCommuteService;
import com.scotland.propertyagent.service.schedule.DailyFetchScheduleProperties;
import com.scotland.propertyagent.service.schedule.PropertyDailyFetchScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DeepDiveAuditFixesTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void readOnlySqlExecutorBlocksPgSystemTablesAndPrivateTableLiterals() {
        assertThrows(IllegalArgumentException.class, () -> ReadOnlySqlExecutor.validate("SELECT * FROM pg_shadow"));
        assertThrows(IllegalArgumentException.class, () -> ReadOnlySqlExecutor.validate("SELECT * FROM pg_stat_activity"));
        assertThrows(IllegalArgumentException.class, () -> ReadOnlySqlExecutor.validate("SELECT * FROM pg_settings"));
        assertThrows(IllegalArgumentException.class, () -> ReadOnlySqlExecutor.validate("SELECT * FROM pg_stats WHERE tablename = 'app_users'"));
        assertThrows(IllegalArgumentException.class, () -> ReadOnlySqlExecutor.validate("SELECT 'user_property_comments'"));

        String ok = ReadOnlySqlExecutor.validate("SELECT listing_id, price_gbp FROM indexed_properties WHERE price_gbp <= 400000 LIMIT 10");
        assertTrue(ok.toLowerCase().contains("indexed_properties"));
    }

    @Test
    void localSessionAuthRateLimitsHttpBasicAuthBruteForce() {
        LocalSessionAuthService svc = new LocalSessionAuthService(true, "admin", "StrongPass!99");
        String badToken = Base64.getEncoder().encodeToString("admin:wrong".getBytes(StandardCharsets.UTF_8));
        String goodToken = Base64.getEncoder().encodeToString("admin:StrongPass!99".getBytes(StandardCharsets.UTF_8));

        for (int i = 0; i < 8; i++) {
            MockHttpServletRequest badReq = new MockHttpServletRequest();
            badReq.setRemoteAddr("10.0.0.55");
            badReq.addHeader("Authorization", "Basic " + badToken);
            assertFalse(svc.isValidBasicAuth(badReq));
        }
        assertTrue(svc.isRateLimited("10.0.0.55"));

        // Even valid credentials must be blocked while locked out
        MockHttpServletRequest goodWhileLocked = new MockHttpServletRequest();
        goodWhileLocked.setRemoteAddr("10.0.0.55");
        goodWhileLocked.addHeader("Authorization", "Basic " + goodToken);
        assertFalse(svc.isValidBasicAuth(goodWhileLocked));

        // Different IP is unaffected
        MockHttpServletRequest otherIp = new MockHttpServletRequest();
        otherIp.setRemoteAddr("10.0.0.56");
        otherIp.addHeader("Authorization", "Basic " + goodToken);
        assertTrue(svc.isValidBasicAuth(otherIp));
    }

    @Test
    void schoolAndAreaServiceResolvesNonStrathclydeScottishPostcodesAndNeutralDefault() {
        ScotlandSchoolAndAreaService svc = new ScotlandSchoolAndAreaService(om);

        IndexedPropertyEntity edi = new IndexedPropertyEntity();
        edi.setAddress("12 High Street, Edinburgh, EH1 1RE");
        SchoolAndAreaProfile ediProfile = svc.resolveProfile(edi);
        assertEquals("Edinburgh & Lothians", ediProfile.councilArea());

        IndexedPropertyEntity inv = new IndexedPropertyEntity();
        inv.setAddress("4 Glen Road, Inverness, IV2 3AA");
        SchoolAndAreaProfile invProfile = svc.resolveProfile(inv);
        assertEquals("Highland (Inverness)", invProfile.councilArea());

        IndexedPropertyEntity ab = new IndexedPropertyEntity();
        ab.setAddress("8 Union Street, Aberdeen, AB10 1AA");
        SchoolAndAreaProfile abProfile = svc.resolveProfile(ab);
        assertEquals("Aberdeen & Aberdeenshire", abProfile.councilArea());

        SchoolAndAreaProfile def = ScotlandSchoolAndAreaService.defaultProfile();
        assertEquals("Scotland", def.councilArea());
        assertNotEquals("Strathclyde", def.councilArea());
    }

    @Test
    void dailyRunStatusAggregatesMultipleSweepsCorrectly() {
        ZoneId uk = ZoneId.of("Europe/London");
        Instant now = Instant.parse("2026-12-25T10:30:00Z");

        ScrapeJobRequestEntity failedNewest = new ScrapeJobRequestEntity();
        failedNewest.setJobId(2L);
        failedNewest.setSource(ScrapeJobRequestEntity.SOURCE_DAILY_SCHEDULE);
        failedNewest.setStatus(ScrapeJobRequestEntity.STATUS_FAILED);
        failedNewest.setCreatedAt(Instant.parse("2026-12-25T04:01:00Z"));

        ScrapeJobRequestEntity completedOlder = new ScrapeJobRequestEntity();
        completedOlder.setJobId(1L);
        completedOlder.setSource(ScrapeJobRequestEntity.SOURCE_DAILY_SCHEDULE);
        completedOlder.setStatus(ScrapeJobRequestEntity.STATUS_COMPLETED);
        completedOlder.setCreatedAt(Instant.parse("2026-12-25T04:00:00Z"));

        List<ScrapeJobRequestEntity> rows = List.of(failedNewest, completedOlder);
        ScrapeJobRequestRepository repoStub = (ScrapeJobRequestRepository) Proxy.newProxyInstance(
            ScrapeJobRequestRepository.class.getClassLoader(),
            new Class<?>[]{ScrapeJobRequestRepository.class},
            (p, m, a) -> switch (m.getName()) {
                case "findBySourceAndCreatedAtGreaterThanEqualOrderByCreatedAtDescJobIdDesc" -> rows;
                default -> null;
            }
        );

        DailyFetchScheduleProperties props = new DailyFetchScheduleProperties();
        props.setEnabled(true);
        props.setCron("0 0 4 * * *");
        PropertyDailyFetchScheduler scheduler = new PropertyDailyFetchScheduler(null, props);
        scheduler.setClock(Clock.fixed(now, uk));
        scheduler.setScrapeJobRequestRepository(repoStub);
        try {
            PropertyDailyFetchScheduler.DailyRunStatus st = scheduler.getDailyRunStatus();
            assertTrue(st.ranToday(), "Completed sweep #1 must keep ranToday=true even if sweep #2 failed");
            assertFalse(st.missedToday());
            assertFalse(st.inProgressToday());
            assertEquals("COMPLETED", st.lastDailyJobStatus());
        } finally {
            scheduler.shutdown();
        }
    }

    @Test
    void ruralFastPathDoesNotMislabelGlasgowTimesForNonGlasgowOrWholeScotlandTargets() {
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        StationProfile dunblane = stationService.resolveStation("Dunblane");

        IndexedPropertyEntity entity = new IndexedPropertyEntity();
        entity.setListingId("RM-RURAL-TEST");
        entity.setNearestStationName("Dunblane");
        entity.setDistanceToStationMiles(3.5);
        entity.setEstimatedDoorToCentralMins(75);
        entity.setLatitude(56.190);
        entity.setLongitude(-3.970);

        StationCommuteService.TransitEvaluation wsEval = stationService.evaluateRuralFastPath(
            entity, dunblane, "Whole Scotland", null
        );
        assertEquals(0.0, wsEval.distanceFromTargetMiles(), 0.001);
        assertEquals(0, wsEval.doorToTargetMins());
        assertEquals(0, wsEval.inVehicleMins());

        StationCommuteService.TransitEvaluation ediEval = stationService.evaluateRuralFastPath(
            entity, dunblane, "Edinburgh", stationService.resolveCenterCoordinates("Edinburgh")
        );
        assertTrue(ediEval.distanceFromTargetMiles() > 20.0);
        assertEquals(0, ediEval.doorToTargetMins());
        assertEquals(0, ediEval.inVehicleMins());
    }

    @Test
    void rankCapsAllImageUrlsToPreviewCountAndWithAllImageUrlsRestoresFullGallery() throws Exception {
        PropertyScoringEngine engine = new PropertyScoringEngine(om, null);
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        StationProfile station = stationService.resolveStation("Glasgow Central");

        List<String> tenPhotos = java.util.stream.IntStream.rangeClosed(1, 10)
            .mapToObj(i -> "/property-media/RM-IMG-CAP/photo_" + i + ".jpg")
            .toList();

        IndexedPropertyEntity entity = new IndexedPropertyEntity();
        entity.setListingId("RM-IMG-CAP");
        entity.setTitle("4 Bed Detached");
        entity.setAddress("10 Test Road, Glasgow, G1 1AA");
        entity.setPropertyType("Detached");
        entity.setPriceGbp(350_000);
        entity.setBedrooms(4);
        entity.setThumbnailUrl(tenPhotos.get(0));
        entity.setAllImagesJson(om.writeValueAsString(tenPhotos));
        entity.setDownloadedImageCount(10);
        entity.setNearestStationName("Glasgow Central");
        entity.setLatitude(55.860);
        entity.setLongitude(-4.258);

        ExtractedPropertyMetadata meta = new ExtractedPropertyMetadata(
            false, false, 1, "Rear", false, "None", "Separate", false,
            false, false, "None", false, "Unknown", 1, "Good", "C", "Gas",
            List.of(), null, null, null, false, false, false, ""
        );
        SearchFilterRequest filter = new SearchFilterRequest(
            "Glasgow Central", 15.0, List.of(), List.of("Train"),
            0, 0, 0, 60, false, false, List.of(), "all", true
        );
        StationCommuteService.TransitEvaluation transit = stationService.evaluateRuralFastPath(
            entity, station, "Glasgow Central", stationService.resolveCenterCoordinates("Glasgow Central")
        );

        RankedPropertyResponse ranked = engine.evaluateAndScoreProperty(entity, meta, station, transit, filter);
        assertEquals(PropertyScoringEngine.MAX_RANK_CARD_IMAGES, ranked.allImageUrls().size());
        assertEquals(tenPhotos.subList(0, PropertyScoringEngine.MAX_RANK_CARD_IMAGES), ranked.allImageUrls());
        assertEquals(10, ranked.downloadedImageCount());
        assertEquals(tenPhotos.get(0), ranked.thumbnailUrl());

        RankedPropertyResponse restored = ranked.withAllImageUrls(tenPhotos);
        assertEquals(10, restored.allImageUrls().size());
        assertEquals(tenPhotos, restored.allImageUrls());
    }
}
