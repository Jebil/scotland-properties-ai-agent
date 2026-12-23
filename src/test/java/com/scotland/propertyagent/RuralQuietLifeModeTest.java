package com.scotland.propertyagent;

import com.appplatform.scraping.HeadlessChromeService;
import com.scotland.propertyagent.controller.PropertyAgentController;
import com.scotland.propertyagent.entity.IndexedPropertyEntity;
import com.scotland.propertyagent.model.BuyerWorkflowState;
import com.scotland.propertyagent.model.ExtractedPropertyMetadata;
import com.scotland.propertyagent.model.RankedPropertyResponse;
import com.scotland.propertyagent.model.SearchFilterRequest;
import com.scotland.propertyagent.model.StationProfile;
import com.scotland.propertyagent.repository.IndexedPropertyRepository;
import com.scotland.propertyagent.security.CurrentUser;
import com.scotland.propertyagent.service.ai.HeuristicMetadataExtractor;
import com.scotland.propertyagent.service.ai.OllamaAgentService;
import com.scotland.propertyagent.service.app.BuyerWorkflowService;
import com.scotland.propertyagent.service.app.ScotlandSchoolAndAreaService;
import com.scotland.propertyagent.service.app.HomeReportAnalyzerService;
import com.scotland.propertyagent.service.app.OsmOverpassTransitClient;
import com.scotland.propertyagent.service.app.PropertyMetadataCache;
import com.scotland.propertyagent.service.app.PropertyScoringEngine;
import com.scotland.propertyagent.service.app.StationCommuteService;
import com.scotland.propertyagent.service.app.UkPostcodeGeocodingClient;
import com.scotland.propertyagent.service.app.UserProfileService;
import com.scotland.propertyagent.service.schedule.DailyScheduleConsolidator;
import com.scotland.propertyagent.service.scraping.OnTheMarketPortalClient;
import com.scotland.propertyagent.service.scraping.PortalListingCandidate;
import com.scotland.propertyagent.service.scraping.RightmovePortalClient;
import com.scotland.propertyagent.service.scraping.ScrapeJobCoordinator;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for Quiet Life & Country (RURAL_QUIET) buyer mode:
 * Cottage/Farmhouse classification, Scotland-only postcode validation & scraping,
 * land/outdoor/gated metadata extraction, rural scoring/ranking, preferences persistence,
 * and backward compatibility with COMMUTER mode.
 */
class RuralQuietLifeModeTest {

    private final ObjectMapper om = new ObjectMapper();

    @Test
    void propertyTypeNormalizationSupportsCottageAndFarmhouseWithoutBreakingExistingTypes() {
        assertEquals("Cottage", PortalListingCandidate.normalizePropertyType("Detached Cottage"));
        assertEquals("Cottage", PortalListingCandidate.normalizePropertyType("Stone Cottage", "2 bed cottage", ""));
        assertEquals("Cottage", PortalListingCandidate.normalizePropertyType("", "Traditional Crofthouse", ""));
        assertEquals("Farmhouse", PortalListingCandidate.normalizePropertyType("Detached Farmhouse"));
        assertEquals("Farmhouse", PortalListingCandidate.normalizePropertyType("Detached", "Converted Steading with 3 acres", ""));
        assertEquals("Farmhouse", PortalListingCandidate.normalizePropertyType("Smallholding"));

        // Existing regression guarantees
        assertEquals("Bungalow", PortalListingCandidate.normalizePropertyType("Detached Bungalow"));
        assertEquals("Terraced", PortalListingCandidate.normalizePropertyType("Semi-Detached", "3 bed end-terrace house", ""));
        assertEquals("Detached", PortalListingCandidate.normalizePropertyType("Detached"));

        Set<String> allowed = PortalListingCandidate.buildAllowedTypeSet(List.of("Detached", "Cottage", "Farmhouse"));
        assertEquals(Set.of("Detached", "Cottage", "Farmhouse"), allowed);
    }

    @Test
    void scottishPostcodeValidationAcceptsAllScottishAreasAndRejectsRestOfUk() {
        for (String pc : List.of("PH15 2AB", "IV2 3AA", "DG7 1AA", "AB35 5YN", "TD1 1AA",
                "FK8 3AA", "G83 8AA", "KY15 4AA", "KW1 4AA", "HS1 2AA", "ZE1 0AA",
                "DD8 1AA", "EH1 1YZ", "KA19 7AA", "ML11 7AA", "PA23 7AA", "PH15", "FK8")) {
            assertTrue(UkPostcodeGeocodingClient.isScottishPostcode(pc), "Expected Scottish postcode: " + pc);
        }
        for (String nonScot : List.of("SW1A 1AA", "M1 1AE", "CF10 1AA", "BT1 1AA", "LS1 1AA", "OX1 2JD")) {
            assertFalse(UkPostcodeGeocodingClient.isScottishPostcode(nonScot), "Expected non-Scottish postcode rejected: " + nonScot);
        }

        UkPostcodeGeocodingClient geocoder = new UkPostcodeGeocodingClient(om, false, "http://127.0.0.1:1");
        Optional<UkPostcodeGeocodingClient.PostcodeLookupResult> scotRes = geocoder.parsePostcodeResponse("""
            {"status":200,"result":{"postcode":"PH15 2AB","outcode":"PH15","latitude":56.621,"longitude":-3.867,"admin_district":"Perth and Kinross","country":"Scotland"}}
            """);
        assertTrue(scotRes.isPresent());
        assertEquals("Scotland", scotRes.get().country());
        assertTrue(UkPostcodeGeocodingClient.isScottishResult(scotRes.get()));

        Optional<UkPostcodeGeocodingClient.PostcodeLookupResult> engRes = geocoder.parsePostcodeResponse("""
            {"status":200,"result":{"postcode":"SW1A 1AA","outcode":"SW1A","latitude":51.501,"longitude":-0.141,"admin_district":"Westminster","country":"England"}}
            """);
        assertTrue(engRes.isPresent());
        assertFalse(UkPostcodeGeocodingClient.isScottishResult(engRes.get()));
    }

    @Test
    void geocodeEndpointRejectsNonScottishPostcodesWhenScotlandOnlyTrue() {
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        UkPostcodeGeocodingClient geocoder = new UkPostcodeGeocodingClient(om, true, "http://127.0.0.1:1");
        geocoder.cacheResult(new UkPostcodeGeocodingClient.PostcodeLookupResult(
            "PH15 2AB", true, 56.621, -3.867, "Perth and Kinross", "PH15", "", "test", "Scotland"
        ));
        IndexedPropertyRepository repo = (IndexedPropertyRepository) Proxy.newProxyInstance(
            IndexedPropertyRepository.class.getClassLoader(),
            new Class[]{IndexedPropertyRepository.class},
            (p, m, a) -> m.getReturnType().equals(long.class) ? 0L : List.of()
        );
        PropertyAgentController controller = new PropertyAgentController(
            repo, stationService,
            new OllamaAgentService(om, null, "http://127.0.0.1:1", "gemma4:e2b", "gemma4:e2b"),
            null, null, new PropertyMetadataCache(), om, null
        );
        controller.setPostcodeGeocodingClient(geocoder);

        ResponseEntity<?> nonScot = controller.geocodePostcode("SW1A 1AA", true);
        assertEquals(HttpStatus.BAD_REQUEST, nonScot.getStatusCode());

        ResponseEntity<?> scot = controller.geocodePostcode("PH15 2AB", true);
        assertEquals(HttpStatus.OK, scot.getStatusCode());
    }

    @Test
    void portalClientsMapCottageFarmhouseAndOuterScottishPostcodesCorrectly() {
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        UkPostcodeGeocodingClient geocoder = new UkPostcodeGeocodingClient(om, false, "http://127.0.0.1:1");
        geocoder.cacheResult(new UkPostcodeGeocodingClient.PostcodeLookupResult(
            "PH15 2AB", true, 56.621, -3.867, "Perth and Kinross", "PH15", "", "test", "Scotland"
        ));
        stationService.setPostcodeGeocodingClient(geocoder);

        class TestRightmovePortalClient extends RightmovePortalClient {
            TestRightmovePortalClient() {
                super(null, stationService, om, "TestAgent");
            }
            @Override
            protected RightmoveCorridor lookupRightmoveTypeahead(String rawLocation, double queryRadiusMiles) {
                if (rawLocation != null && rawLocation.toUpperCase().startsWith("PH15")) {
                    return new RightmoveCorridor("POSTCODE^999", "PH15 2AB", 56.621, -3.867, 5.0, queryRadiusMiles);
                }
                return super.lookupRightmoveTypeahead(rawLocation, queryRadiusMiles);
            }
        }

        TestRightmovePortalClient rmClient = new TestRightmovePortalClient();
        // Outer Scottish postcode should return ONLY the direct corridor without Greater Glasgow corridors
        List<RightmovePortalClient.RightmoveCorridor> corridors = rmClient.resolveCorridors("PH15 2AB", 20.0);
        assertEquals(1, corridors.size());
        assertEquals("POSTCODE^999", corridors.get(0).code());

        // Non-Scottish postcode rejected by Rightmove typeahead
        assertNull(rmClient.lookupRightmoveTypeahead("SW1A 1AA", 15.0));

        // Farmhouse maps to detached; Cottage maps to detached/semi/terraced/bungalow (not flat)
        String farmParams = rmClient.buildRightmoveQueryParams(List.of("Farmhouse"), 0, 750_000, 3);
        assertTrue(farmParams.contains("propertyTypes=detached"), farmParams);
        String cottageParams = rmClient.buildRightmoveQueryParams(List.of("Cottage"), 0, 450_000, 2);
        assertTrue(cottageParams.contains("detached") && !cottageParams.contains("flat"), cottageParams);

        // OnTheMarket URL mapping for Cottage + Farmhouse + Scottish outcode
        OnTheMarketPortalClient otmClient = new OnTheMarketPortalClient(om, "TestAgent");
        String otmSlug = otmClient.toLocationSlug("PH15 2AB");
        assertEquals("ph15", otmSlug);
        String otmUrl = otmClient.buildSearchUrl(otmSlug, 20.0, Set.of("Detached", "Cottage", "Farmhouse"), 650_000, 2, 0);
        assertTrue(otmUrl.contains("/for-sale/houses/ph15/?radius=20.0"), otmUrl);
    }

    @Test
    void heuristicExtractorParsesLandAcreageHectaresOutdoorSpaceGatedAndNegations() {
        HeuristicMetadataExtractor extractor = new HeuristicMetadataExtractor();

        ExtractedPropertyMetadata farmMeta = extractor.extract(
            "An idyllic detached farmhouse set in its own grounds extending to 2.5 acres with paddock, "
            + "electric gates to a sweeping driveway for 4 cars, detached barn and stables, wood-burning stove, "
            + "oil central heating, septic tank, no immediate neighbours and panoramic countryside views."
        );
        assertEquals(2.5, farmMeta.estimatedPlotAcres(), 0.01);
        assertEquals("Extensive (2+ acres)", farmMeta.landSizeCategory());
        assertEquals("Secluded / Rural", farmMeta.settingPrivacy());
        assertTrue(farmMeta.hasOutbuildingsOrLandUse());
        assertTrue(farmMeta.isGatedProperty());
        assertTrue(farmMeta.hasWoodStoveOrAga());
        assertTrue(farmMeta.ruralUtilitiesNote().contains("Oil CH"));
        assertTrue(farmMeta.ruralUtilitiesNote().contains("Septic tank"));

        ExtractedPropertyMetadata haMeta = extractor.extract(
            "Stone cottage with approx. 1 hectare of wrap-around gardens, plenty of outdoor space, gated driveway and log burner."
        );
        assertNotNull(haMeta.estimatedPlotAcres());
        assertEquals(2.47, haMeta.estimatedPlotAcres(), 0.02);
        assertTrue(haMeta.isGatedProperty());
        assertTrue(haMeta.hasWoodStoveOrAga());

        ExtractedPropertyMetadata halfAcreMeta = extractor.extract(
            "Detached villa in half an acre of mature private grounds, no electric gates, no outbuildings, multi-fuel stove."
        );
        assertEquals(0.5, halfAcreMeta.estimatedPlotAcres(), 0.01);
        assertEquals("Large (0.5-2 acres)", halfAcreMeta.landSizeCategory());
        assertFalse(halfAcreMeta.isGatedProperty(), "Negated 'no electric gates' must remain false");
        assertFalse(halfAcreMeta.hasOutbuildingsOrLandUse(), "Negated 'no outbuildings' must remain false");
        assertTrue(halfAcreMeta.hasWoodStoveOrAga());

        // Legacy backfill preserves existing fields while enriching rural metadata
        ExtractedPropertyMetadata legacy = new ExtractedPropertyMetadata(
            true, true, 2, "Rear", true, "Direct (Watch kids from sofa)",
            "Open-plan Kitchen/Diner", true, true, true, "Detached", true, "South",
            3, "Walk-in / Modern", "C", "Oil Central Heating", List.of("Sunny garden")
        );
        ExtractedPropertyMetadata enriched = extractor.enrichLegacyRuralFields(
            legacy,
            "Generous wrap-around grounds with plenty of outdoor space and gated entrance.",
            "4 Bed Detached House",
            "Detached"
        );
        assertEquals("Generous Plot / Outdoor Space", enriched.landSizeCategory());
        assertTrue(enriched.isGatedProperty());
    }

    @Test
    void ruralQuietModeBypassesTransitCutoffsEnforcesLandAndGatedAndRanksRuralHomesHigher() {
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        UkPostcodeGeocodingClient geocoder = new UkPostcodeGeocodingClient(om, false, "http://127.0.0.1:1");
        geocoder.cacheResult(new UkPostcodeGeocodingClient.PostcodeLookupResult(
            "FK8 3AA", true, 56.188, -4.205, "Stirling", "FK8", "", "test", "Scotland"
        ));
        stationService.setPostcodeGeocodingClient(geocoder);

        ScotlandSchoolAndAreaService schoolService = new ScotlandSchoolAndAreaService(om);
        PropertyScoringEngine scoringEngine = new PropertyScoringEngine(om, null, schoolService, new com.scotland.propertyagent.service.app.ScottishOfferAndLbttService());
        OllamaAgentService ollama = new OllamaAgentService(om, null, new HeuristicMetadataExtractor(), scoringEngine, "gemma4:e2b", "gemma4:e2b", 1280, 768, 4);

        IndexedPropertyRepository repo = (IndexedPropertyRepository) Proxy.newProxyInstance(
            IndexedPropertyRepository.class.getClassLoader(),
            new Class[]{IndexedPropertyRepository.class},
            (p, m, a) -> m.getReturnType().equals(long.class) ? 0L : List.of()
        );
        PropertyAgentController controller = new PropertyAgentController(
            repo, stationService, ollama, null, null, new PropertyMetadataCache(),
            new BuyerWorkflowService(), new HomeReportAnalyzerService(), schoolService, om, null
        );

        // Rural farmhouse 3 miles from FK8 3AA with 3 acres, gated entrance, stables & wood burner (far from Glasgow rail!)
        IndexedPropertyEntity farmhouse = new IndexedPropertyEntity();
        farmhouse.setListingId("RM-FARM-1");
        farmhouse.setTitle("4 Bed Farmhouse — Callander Road, FK8 3AB");
        farmhouse.setAddress("Callander Road, Thornhill, FK8 3AB");
        farmhouse.setPropertyType("Farmhouse");
        farmhouse.setPriceGbp(485_000);
        farmhouse.setBedrooms(4);
        farmhouse.setLatitude(56.175);
        farmhouse.setLongitude(-4.185);
        farmhouse.setNearestStationName("Dunblane");
        farmhouse.setDistanceToStationMiles(7.5);
        farmhouse.setEstimatedDoorToCentralMins(110);
        farmhouse.setRawDescription(
            "A secluded detached farmhouse set in 3 acres of private grounds with plenty of outdoor space, "
            + "electric gates, stone barn and stables, wood-burning stove, driveway for 4 cars, no immediate neighbours."
        );

        // Rural cottage 4 miles from FK8 3AA with generous grounds (no stated acres, not gated)
        IndexedPropertyEntity cottage = new IndexedPropertyEntity();
        cottage.setListingId("RM-COT-1");
        cottage.setTitle("3 Bed Cottage — Aberfoyle, FK8 3AC");
        cottage.setAddress("Main Road, Aberfoyle, FK8 3AC");
        cottage.setPropertyType("Cottage");
        cottage.setPriceGbp(340_000);
        cottage.setBedrooms(3);
        cottage.setLatitude(56.182);
        cottage.setLongitude(-4.260);
        cottage.setNearestStationName("Dunblane");
        cottage.setDistanceToStationMiles(12.0);
        cottage.setEstimatedDoorToCentralMins(125);
        cottage.setRawDescription(
            "Charming stone cottage with wrap-around gardens, plenty of outdoor space, log burner and countryside views."
        );

        // Suburban semi-detached inside radius with small garden (should fail requireSubstantialLand)
        IndexedPropertyEntity suburban = new IndexedPropertyEntity();
        suburban.setListingId("RM-SUB-1");
        suburban.setTitle("3 Bed Semi-Detached — Stirling, FK8 3AD");
        suburban.setAddress("10 Estate Road, Stirling, FK8 3AD");
        suburban.setPropertyType("Semi-Detached");
        suburban.setPriceGbp(260_000);
        suburban.setBedrooms(3);
        suburban.setLatitude(56.180);
        suburban.setLongitude(-4.190);
        suburban.setNearestStationName("Stirling");
        suburban.setDistanceToStationMiles(1.0);
        suburban.setEstimatedDoorToCentralMins(42);
        suburban.setRawDescription("Modern semi-detached home on a residential estate with small rear lawn.");

        List<IndexedPropertyEntity> allCandidates = List.of(farmhouse, cottage, suburban);

        // 1. Quiet Life filter requiring substantial land + strict transit limits in payload (should be bypassed!)
        SearchFilterRequest ruralReq = new SearchFilterRequest(
            "FK8 3AA", 15.0,
            List.of("Detached", "Cottage", "Farmhouse"),
            List.of("Train"), 6, 550_000, 2, 20, true, true,
            List.of(
                new SearchFilterRequest.CriterionWeight("Substantial land (>= 1 acre)", "MUST_HAVE"),
                new SearchFilterRequest.CriterionWeight("Gated entrance", "HIGH"),
                new SearchFilterRequest.CriterionWeight("Outbuildings / stables", "MEDIUM"),
                new SearchFilterRequest.CriterionWeight("Wood-burning stove", "NICE_TO_HAVE")
            ),
            "rightmove", false,
            null, 45, null, null, 15, false, false, 0, "ALL",
            "RURAL_QUIET", 0.0, true, false
        );

        List<RankedPropertyResponse> ruralRanked = controller.filterAndRankCandidates(
            ruralReq, allCandidates, Map.of(), allCandidates.size()
        );
        assertEquals(2, ruralRanked.size(), "Both Farmhouse and Cottage have substantial land/outdoor space and bypass transit cutoffs");
        assertEquals("RM-FARM-1", ruralRanked.get(0).listingId());
        assertEquals("RURAL_QUIET", ruralRanked.get(0).searchMode());
        assertTrue(ruralRanked.get(0).ruralScore() >= 20, "Farmhouse should earn high ruralScore: " + ruralRanked.get(0).ruralScore());
        assertTrue(ruralRanked.get(0).gatedProperty());
        assertEquals(3.0, ruralRanked.get(0).estimatedPlotAcres(), 0.01);
        assertTrue(ruralRanked.get(0).aiFamilyVerdict().contains("Land & setting:"));

        // 2. Require gated + >= 2 acres strictly filters down to Farmhouse only
        SearchFilterRequest gatedReq = new SearchFilterRequest(
            "FK8 3AA", 15.0,
            List.of("Detached", "Cottage", "Farmhouse"),
            List.of("Train"), 2, 550_000, 2, 45, false, false,
            List.of(), "rightmove", false,
            null, 45, null, null, 15, false, false, 0, "ALL",
            "RURAL_QUIET", 2.0, true, true
        );
        List<RankedPropertyResponse> gatedOnly = controller.filterAndRankCandidates(
            gatedReq, allCandidates, Map.of(), allCandidates.size()
        );
        assertEquals(1, gatedOnly.size());
        assertEquals("RM-FARM-1", gatedOnly.get(0).listingId());

        // 3. COMMUTER mode regression check: 110m commute is still filtered out by maxDoorToCentralCommuteMins=45
        SearchFilterRequest commuterReq = new SearchFilterRequest(
            "FK8 3AA", 15.0,
            List.of("Detached", "Semi-Detached", "Cottage", "Farmhouse"),
            List.of("Train"), 1, 550_000, 2, 45, false, false,
            List.of(), "rightmove", false
        );
        List<RankedPropertyResponse> commuterRanked = controller.filterAndRankCandidates(
            commuterReq, allCandidates, Map.of(), allCandidates.size()
        );
        assertTrue(commuterRanked.stream().noneMatch(r -> "RM-FARM-1".equals(r.listingId())),
            "COMMUTER mode must continue filtering out 110m door-to-target properties");
    }

    @Test
    void userProfileServiceAndCandidateRowMapperPersistAndHydrateRuralFields() throws Exception {
        UserProfileService profileService = new UserProfileService();
        UserProfileService.UserPreferencesDto saved = profileService.savePreferences(
            "rural-user",
            new UserProfileService.UserPreferencesDto(
                "PH15 2AB", 20.0, 45, List.of("Train"), 1,
                "", 45, List.of("Train"), 600_000, 3,
                List.of("Detached", "Cottage", "Farmhouse"), "all",
                false, false, 5, 20, false, false, 0,
                List.of(new SearchFilterRequest.CriterionWeight("1+ acre", "MUST_HAVE")),
                "light", true,
                "RURAL_QUIET", 1.0, true, true
            )
        );
        assertEquals("RURAL_QUIET", saved.searchMode());
        assertEquals(1.0, saved.minPlotAcres(), 0.01);
        assertTrue(saved.requireSubstantialLand());
        assertTrue(saved.requireGated());
        assertEquals(List.of("Detached", "Cottage", "Farmhouse"), saved.propertyTypes());

        UserProfileService.UserPreferencesDto reloaded = profileService.getPreferences("rural-user");
        assertEquals("RURAL_QUIET", reloaded.searchMode());
        assertEquals(1.0, reloaded.minPlotAcres(), 0.01);
        assertTrue(reloaded.requireGated());

        // Verify CANDIDATE_ROW_MAPPER maps rural columns (including gated_property alias)
        Map<String, Object> row = Map.ofEntries(
            Map.entry("listing_id", "RM-ROW-1"),
            Map.entry("title", "4 Bed Farmhouse"),
            Map.entry("address", "PH15 2AB"),
            Map.entry("property_type", "Farmhouse"),
            Map.entry("price_gbp", 450000),
            Map.entry("bedrooms", 4),
            Map.entry("latitude", 56.621),
            Map.entry("longitude", -3.867),
            Map.entry("estimated_plot_acres", 2.5),
            Map.entry("has_substantial_land", true),
            Map.entry("gated_property", true),
            Map.entry("rural_setting_tier", "SECLUDED_RURAL"),
            Map.entry("indexed_at", Timestamp.from(Instant.now()))
        );
        List<String> cols = List.copyOf(row.keySet());
        ResultSet rs = (ResultSet) Proxy.newProxyInstance(
            ResultSet.class.getClassLoader(),
            new Class[]{ResultSet.class},
            (p, method, args) -> {
                String name = method.getName();
                if ("getMetaData".equals(name)) {
                    return Proxy.newProxyInstance(
                        java.sql.ResultSetMetaData.class.getClassLoader(),
                        new Class[]{java.sql.ResultSetMetaData.class},
                        (mp, mm, ma) -> {
                            if ("getColumnCount".equals(mm.getName())) return cols.size();
                            if ("getColumnLabel".equals(mm.getName()) || "getColumnName".equals(mm.getName())) {
                                return cols.get(((Integer) ma[0]) - 1);
                            }
                            return null;
                        }
                    );
                }
                if ("findColumn".equals(name)) {
                    int idx = cols.indexOf(args[0]);
                    return idx + 1;
                }
                if (name.startsWith("get") && args != null && args.length == 1) {
                    Object val = args[0] instanceof Integer idx ? row.get(cols.get(idx - 1)) : row.get(args[0]);
                    if ("getObject".equals(name) || "getTimestamp".equals(name)) return val;
                    if ("getString".equals(name)) return val != null ? String.valueOf(val) : null;
                    if ("getInt".equals(name)) return val instanceof Number n ? n.intValue() : 0;
                    if ("getDouble".equals(name)) return val instanceof Number n ? n.doubleValue() : 0.0;
                    if ("getBoolean".equals(name)) return Boolean.TRUE.equals(val);
                    return val;
                }
                if ("wasNull".equals(name)) return false;
                return null;
            }
        );
        IndexedPropertyEntity mapped = PropertyAgentController.CANDIDATE_ROW_MAPPER.mapRow(rs, 1);
        assertNotNull(mapped);
        assertEquals(2.5, mapped.getEstimatedPlotAcres(), 0.01);
        assertTrue(mapped.isHasSubstantialLand());
        assertTrue(mapped.isGatedProperty());
        assertEquals("SECLUDED_RURAL", mapped.getRuralSettingTier());
    }

    @Test
    void commuterSuggestionsExcludeRuralOnlyHighlightsWhileRuralModeIncludesOutbuildings() {
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        IndexedPropertyRepository repo = (IndexedPropertyRepository) Proxy.newProxyInstance(
            IndexedPropertyRepository.class.getClassLoader(),
            new Class[]{IndexedPropertyRepository.class},
            (p, m, a) -> {
                if ("findAllMetadataJson".equals(m.getName())) {
                    return List.of("""
                        {"extractedHighlights":["Outbuildings / stables / workshop","Dedicated utility room","2+ acres private paddock"]}
                        """);
                }
                return m.getReturnType().equals(long.class) ? 0L : List.of();
            }
        );
        PropertyAgentController controller = new PropertyAgentController(
            repo, stationService,
            new OllamaAgentService(om, null, "http://127.0.0.1:1", "gemma4:e2b", "gemma4:e2b"),
            null, null, new PropertyMetadataCache(), om, null
        );

        List<String> commuterSuggestions = controller.getDynamicSuggestions("COMMUTER");
        assertTrue(commuterSuggestions.stream().noneMatch(s -> s.toLowerCase().contains("outbuilding")),
            "Commuter suggestions must not include rural outbuildings highlights");
        assertTrue(commuterSuggestions.stream().noneMatch(s -> s.toLowerCase().contains("acre")),
            "Commuter suggestions must not include rural acreage highlights");

        List<String> ruralSuggestions = controller.getDynamicSuggestions("RURAL_QUIET");
        assertTrue(ruralSuggestions.contains("Outbuildings, barn, stables or workshop"),
            "Rural mode suggestions should still include Outbuildings, barn, stables or workshop");
    }

    @Test
    void userPreferencesPersistSeparateCommuterAndRuralCriteriaIndependently() {
        UserProfileService profileService = new UserProfileService();
        List<SearchFilterRequest.CriterionWeight> commuterList = List.of(
            new SearchFilterRequest.CriterionWeight("Public transport (Train/Subway/Bus) to target <= 25 mins", "MUST_HAVE"),
            new SearchFilterRequest.CriterionWeight("Downstairs WC present on ground floor", "MUST_HAVE")
        );
        List<SearchFilterRequest.CriterionWeight> ruralList = List.of(
            new SearchFilterRequest.CriterionWeight("1+ acre private plot / smallholding", "MUST_HAVE"),
            new SearchFilterRequest.CriterionWeight("Outbuildings, barn, stables or workshop", "MEDIUM")
        );

        // Save while in RURAL_QUIET with both mode criteria lists present
        UserProfileService.UserPreferencesDto ruralSaved = profileService.savePreferences(
            "dual-mode-user",
            new UserProfileService.UserPreferencesDto(
                "Glasgow Central", 15.0, 45, List.of("Train", "Subway", "Bus"), 2,
                "", 45, List.of("Train", "Subway", "Bus"), 500_000, 1,
                List.of("Detached", "Cottage", "Farmhouse"), "rightmove",
                false, false, null, 15, false, false, 0,
                ruralList, "light", true,
                "RURAL_QUIET", 1.0, true, false,
                commuterList, ruralList
            )
        );
        assertEquals("RURAL_QUIET", ruralSaved.searchMode());
        assertEquals(ruralList, ruralSaved.dynamicCriteria());
        assertEquals(commuterList, ruralSaved.commuterCriteria());
        assertEquals(ruralList, ruralSaved.ruralCriteria());

        // Switch back to COMMUTER without passing ruralCriteria; ruralCriteria must remain intact
        UserProfileService.UserPreferencesDto commuterSaved = profileService.savePreferences(
            "dual-mode-user",
            new UserProfileService.UserPreferencesDto(
                "Glasgow Central", 15.0, 45, List.of("Train", "Subway", "Bus"), 2,
                "", 45, List.of("Train", "Subway", "Bus"), 500_000, 1,
                List.of("Detached", "Semi-Detached", "Bungalow"), "rightmove",
                false, false, null, 15, false, false, 0,
                commuterList, "light", true,
                "COMMUTER", 0.0, false, false,
                commuterList, null
            )
        );
        assertEquals("COMMUTER", commuterSaved.searchMode());
        assertEquals(commuterList, commuterSaved.dynamicCriteria());
        assertEquals(commuterList, commuterSaved.commuterCriteria());
        assertEquals(ruralList, commuterSaved.ruralCriteria());
    }

    @Test
    void parsesChromeXmlAndLandingNextDataForOuterScottishPostcodesAndRefusesGlasgowFallback() {
        Set<String> hints = Set.of("scotland", "inverness", "highland");

        String chromeXmlDom = """
            <html xmlns="http://www.w3.org/1999/xhtml"><body>
            <div id="webkit-xml-viewer-source-xml">
              <TypeaheadDTO><matches>
                <matches><id>1220</id><type>OUTCODE</type><displayName>IV27</displayName></matches>
                <matches><id>1212</id><type>OUTCODE</type><displayName>IV2</displayName></matches>
              </matches></TypeaheadDTO>
            </div></body></html>
            """;
        RightmovePortalClient.RightmoveCorridor xmlMatched = RightmovePortalClient.parseLosTypeaheadPayload(
            chromeXmlDom, "IV2", true, hints, 57.468, -4.185, 40.0, om
        );
        assertNotNull(xmlMatched);
        assertEquals("OUTCODE^1212", xmlMatched.code());
        assertEquals("IV2", xmlMatched.displayName());
        assertEquals(40.0, xmlMatched.queryRadiusMiles(), 0.01);

        String wrappedJsonDom = """
            <html><body><pre>{"matches":[{"id":"1212","type":"OUTCODE","displayName":"IV2"}]}</pre></body></html>
            """;
        RightmovePortalClient.RightmoveCorridor jsonMatched = RightmovePortalClient.parseLosTypeaheadPayload(
            wrappedJsonDom, "IV2", true, hints, 57.468, -4.185, 40.0, om
        );
        assertNotNull(jsonMatched);
        assertEquals("OUTCODE^1212", jsonMatched.code());

        String landingHtml = """
            <html><head></head><body>
            <script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"searchResults":{"location":{"id":1212,"displayName":"IV2","locationType":"OUTCODE"}}}}}</script>
            </body></html>
            """;
        RightmovePortalClient.RightmoveCorridor landingIv2 = RightmovePortalClient.parseLocationFromSearchPageHtml(
            landingHtml, "IV2", true, hints, 57.468, -4.185, 40.0, om
        );
        assertNotNull(landingIv2);
        assertEquals("OUTCODE^1212", landingIv2.code());

        String invHtml = """
            <html><head></head><body>
            <script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"searchResults":{"location":{"id":687,"displayName":"Inverness, Inverness-Shire","locationType":"REGION"}}}}}</script>
            </body></html>
            """;
        RightmovePortalClient.RightmoveCorridor landingInv = RightmovePortalClient.parseLocationFromSearchPageHtml(
            invHtml, "Inverness", false, hints, 57.477, -4.225, 20.0, om
        );
        assertNotNull(landingInv);
        assertEquals("REGION^687", landingInv.code());

        // Resolve via stubbed HeadlessChromeService
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        UkPostcodeGeocodingClient geocoder = new UkPostcodeGeocodingClient(om, false, "http://127.0.0.1:1");
        geocoder.cacheResult(new UkPostcodeGeocodingClient.PostcodeLookupResult(
            "IV2", false, 57.468, -4.185, "Highland", "IV2", "", "test", "Scotland"
        ));
        stationService.setPostcodeGeocodingClient(geocoder);

        HeadlessChromeService stubChrome = new HeadlessChromeService(om) {
            @Override
            public boolean isChromeAvailable() {
                return true;
            }
            @Override
            public String fetchRenderedDom(String url, int timeoutSeconds) {
                if (url.contains("los.rightmove.co.uk/typeahead") && url.contains("IV2")) {
                    return chromeXmlDom;
                }
                return "";
            }
        };
        RightmovePortalClient chromeClient = new RightmovePortalClient(stubChrome, stationService, om, "TestAgent");
        List<RightmovePortalClient.RightmoveCorridor> resolved = chromeClient.resolveCorridors("IV2", 40.0);
        assertEquals(1, resolved.size());
        assertEquals("OUTCODE^1212", resolved.get(0).code());
        assertEquals("IV2", resolved.get(0).displayName());
        assertEquals(40.0, resolved.get(0).queryRadiusMiles(), 0.01);

        // When unresolvable (e.g., Chrome returns empty & offline HTTP), outer Scottish postcodes must NOT fall back to Greater Glasgow
        HeadlessChromeService emptyChrome = new HeadlessChromeService(om) {
            @Override
            public boolean isChromeAvailable() {
                return true;
            }
            @Override
            public String fetchRenderedDom(String url, int timeoutSeconds) {
                return "";
            }
        };
        RightmovePortalClient failingClient = new RightmovePortalClient(emptyChrome, stationService, om, "TestAgent");
        List<RightmovePortalClient.RightmoveCorridor> unresolved = failingClient.resolveCorridors("IV2", 40.0);
        assertTrue(unresolved.isEmpty(), "Expected empty corridor list instead of Greater Glasgow fallback, got: " + unresolved);
    }

    @Test
    void wholeScotlandScopeHelpersDistinguishQuietLifeOptionalCenterFromCommuterMode() {
        assertTrue(SearchFilterRequest.isWholeScotlandLabel("Whole Scotland"));
        assertTrue(SearchFilterRequest.isWholeScotlandLabel("  whole   scotland "));
        assertTrue(SearchFilterRequest.isWholeScotlandLabel("All of Scotland"));
        assertTrue(SearchFilterRequest.isWholeScotlandLabel("Scotland"));
        assertTrue(SearchFilterRequest.isWholeScotlandLabel("scotland-wide"));
        assertFalse(SearchFilterRequest.isWholeScotlandLabel("Glasgow Central"));
        assertFalse(SearchFilterRequest.isWholeScotlandLabel("PH15 2AB"));
        assertFalse(SearchFilterRequest.isWholeScotlandLabel(""));
        assertFalse(SearchFilterRequest.isWholeScotlandLabel(null));

        SearchFilterRequest ruralBlank = new SearchFilterRequest(
            "", 15.0, List.of("Detached", "Cottage", "Farmhouse"), List.of(), 0, 600_000, 2, 45,
            false, false, List.of(), "rightmove", false,
            null, 45, null, null, 15, false, false, 0, "ALL",
            "RURAL_QUIET", 0.0, false, false
        );
        assertTrue(ruralBlank.isWholeScotland());

        SearchFilterRequest ruralNull = new SearchFilterRequest(
            null, 15.0, List.of("Detached"), List.of(), 0, 600_000, 2, 45,
            false, false, List.of(), "rightmove", false,
            null, 45, null, null, 15, false, false, 0, "ALL",
            "RURAL_QUIET", 0.0, false, false
        );
        assertTrue(ruralNull.isWholeScotland());

        SearchFilterRequest ruralExplicit = new SearchFilterRequest(
            "Scotland", 15.0, List.of("Detached"), List.of(), 0, 600_000, 2, 45,
            false, false, List.of(), "rightmove", false,
            null, 45, null, null, 15, false, false, 0, "ALL",
            "RURAL_QUIET", 0.0, false, false
        );
        assertTrue(ruralExplicit.isWholeScotland());

        SearchFilterRequest ruralPostcode = new SearchFilterRequest(
            "PH15 2AB", 15.0, List.of("Detached"), List.of(), 0, 600_000, 2, 45,
            false, false, List.of(), "rightmove", false,
            null, 45, null, null, 15, false, false, 0, "ALL",
            "RURAL_QUIET", 0.0, false, false
        );
        assertFalse(ruralPostcode.isWholeScotland());

        SearchFilterRequest commuterBlank = new SearchFilterRequest(
            "", 15.0, List.of("Detached"), List.of("Train"), 2, 500_000, 2, 45,
            false, false, List.of(), "rightmove", false
        );
        assertFalse(commuterBlank.isWholeScotland(), "Blank centerLocation in COMMUTER mode must not become Whole Scotland");
    }

    @Test
    void wholeScotlandQuietLifeRanksBestHomesAcrossAllRegionsWithoutRadiusCutoff() {
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        ScotlandSchoolAndAreaService schoolService = new ScotlandSchoolAndAreaService(om);
        PropertyScoringEngine scoringEngine = new PropertyScoringEngine(
            om, null, schoolService, new com.scotland.propertyagent.service.app.ScottishOfferAndLbttService()
        );
        OllamaAgentService ollama = new OllamaAgentService(
            om, null, new HeuristicMetadataExtractor(), scoringEngine, "gemma4:e2b", "gemma4:e2b", 1280, 768, 4
        );
        IndexedPropertyRepository repo = (IndexedPropertyRepository) Proxy.newProxyInstance(
            IndexedPropertyRepository.class.getClassLoader(),
            new Class[]{IndexedPropertyRepository.class},
            (p, m, a) -> m.getReturnType().equals(long.class) ? 0L : List.of()
        );
        PropertyAgentController controller = new PropertyAgentController(
            repo, stationService, ollama, null, null, new PropertyMetadataCache(),
            new BuyerWorkflowService(), new HomeReportAnalyzerService(), schoolService, om, null
        );

        IndexedPropertyEntity highlands = new IndexedPropertyEntity();
        highlands.setListingId("RM-SCOT-HIGHLAND");
        highlands.setTitle("5 Bed Farmhouse — Inverness, IV2 6AA");
        highlands.setAddress("Glen Lane, Inverness, IV2 6AA");
        highlands.setPropertyType("Farmhouse");
        highlands.setPriceGbp(520_000);
        highlands.setBedrooms(5);
        highlands.setLatitude(57.468);
        highlands.setLongitude(-4.185);
        highlands.setNearestStationName("Inverness");
        highlands.setRawDescription(
            "Secluded detached farmhouse set in 4 acres with electric gates, stables, barn, wood-burning stove, driveway for 4 cars."
        );

        IndexedPropertyEntity perthshire = new IndexedPropertyEntity();
        perthshire.setListingId("RM-SCOT-PERTH");
        perthshire.setTitle("4 Bed Detached — Aberfeldy, PH15 2AB");
        perthshire.setAddress("Loch Road, Aberfeldy, PH15 2AB");
        perthshire.setPropertyType("Detached");
        perthshire.setPriceGbp(460_000);
        perthshire.setBedrooms(4);
        perthshire.setLatitude(56.621);
        perthshire.setLongitude(-3.867);
        perthshire.setNearestStationName("Pitlochry");
        perthshire.setRawDescription(
            "Detached country home with 1.5 acres of private grounds, countryside views and log burner."
        );

        IndexedPropertyEntity galloway = new IndexedPropertyEntity();
        galloway.setListingId("RM-SCOT-GALLOWAY");
        galloway.setTitle("3 Bed Cottage — Castle Douglas, DG7 1AA");
        galloway.setAddress("Moor Lane, Castle Douglas, DG7 1AA");
        galloway.setPropertyType("Cottage");
        galloway.setPriceGbp(310_000);
        galloway.setBedrooms(3);
        galloway.setLatitude(54.941);
        galloway.setLongitude(-3.930);
        galloway.setNearestStationName("Dumfries");
        galloway.setRawDescription(
            "Stone cottage in a rural setting with generous wrap-around gardens and outdoor space."
        );

        List<IndexedPropertyEntity> allHomes = List.of(galloway, perthshire, highlands);

        SearchFilterRequest blankRuralReq = new SearchFilterRequest(
            "", 5.0, // small radius must be ignored for Whole Scotland
            List.of("Detached", "Cottage", "Farmhouse"),
            List.of("Train"), 6, 650_000, 2, 20, true, true,
            List.of(), "rightmove", false,
            null, 45, null, null, 15, false, false, 0, "ALL",
            "RURAL_QUIET", 0.0, false, false
        );

        List<RankedPropertyResponse> rankedBlank = controller.filterAndRankCandidates(
            blankRuralReq, allHomes, Map.of(), allHomes.size()
        );
        assertEquals(3, rankedBlank.size(), "All 3 homes across Highlands, Perthshire, and Galloway must pass without radius filtering");
        assertEquals("RM-SCOT-HIGHLAND", rankedBlank.get(0).listingId(), "Highest Quiet Life/land home should rank #1");
        assertEquals("Whole Scotland", rankedBlank.get(0).targetDestination());
        assertTrue(rankedBlank.get(0).aiFamilyVerdict().contains("Whole Scotland"));
        assertFalse(rankedBlank.get(0).aiFamilyVerdict().contains("mi from Glasgow Central"));
        assertTrue(rankedBlank.get(0).matchedCriteria().get(0).contains("Whole Scotland"));

        SearchFilterRequest explicitScotReq = new SearchFilterRequest(
            "Whole Scotland", 5.0,
            List.of("Detached", "Cottage", "Farmhouse"),
            List.of(), 0, 650_000, 2, 45, false, false,
            List.of(), "rightmove", false,
            null, 45, null, null, 15, false, false, 0, "ALL",
            "RURAL_QUIET", 0.0, false, false
        );
        List<RankedPropertyResponse> rankedExplicit = controller.filterAndRankCandidates(
            explicitScotReq, allHomes, Map.of(), allHomes.size()
        );
        assertEquals(rankedBlank.stream().map(RankedPropertyResponse::listingId).toList(),
            rankedExplicit.stream().map(RankedPropertyResponse::listingId).toList());
    }

    @Test
    void wholeScotlandPortalCorridorsAndUrlsCoverAllOfScotland() {
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        class StubScotlandRightmoveClient extends RightmovePortalClient {
            StubScotlandRightmoveClient() {
                super(null, stationService, om, "TestAgent");
            }
            @Override
            protected RightmoveCorridor lookupRightmoveTypeahead(String rawLocation, double queryRadiusMiles) {
                return switch (rawLocation) {
                    case "Highland" -> new RightmoveCorridor("REGION^61380", "Highland", 57.5, -4.5, 40.0, queryRadiusMiles);
                    case "Edinburgh" -> new RightmoveCorridor("REGION^475", "Edinburgh", 55.95, -3.19, 10.0, queryRadiusMiles);
                    case "Aberdeenshire" -> new RightmoveCorridor("REGION^61372", "Aberdeenshire", 57.2, -2.5, 30.0, queryRadiusMiles);
                    default -> null;
                };
            }
        }
        StubScotlandRightmoveClient rmClient = new StubScotlandRightmoveClient();
        List<RightmovePortalClient.RightmoveCorridor> corridors = rmClient.resolveCorridors("Whole Scotland", 15.0);
        assertTrue(corridors.stream().anyMatch(c -> "REGION^61380".equals(c.code())));
        assertTrue(corridors.stream().anyMatch(c -> "REGION^475".equals(c.code())));
        assertTrue(corridors.stream().anyMatch(c -> "REGION^61372".equals(c.code())));
        assertTrue(corridors.stream().anyMatch(c -> "REGION^550".equals(c.code())),
            "Greater Glasgow should be added when Glasgow typeahead returns null");

        OnTheMarketPortalClient otmClient = new OnTheMarketPortalClient(om, "TestAgent");
        assertEquals("scotland", otmClient.toLocationSlug("Whole Scotland"));
        List<String> slugs = otmClient.resolveCorridorSlugs("Whole Scotland", 15.0);
        assertTrue(slugs.contains("scotland") && slugs.contains("highland") && slugs.contains("dumfries-and-galloway"));

        String urlPage0 = otmClient.buildSearchUrl("scotland", 0.0, Set.of("Detached", "Cottage"), 500_000, 2, 0);
        assertFalse(urlPage0.contains("radius="), "radius= should be omitted when radiusMiles <= 0: " + urlPage0);
        assertTrue(urlPage0.contains("/for-sale/houses/scotland/?max-price=500000&min-bedrooms=2"), urlPage0);

        String urlPage1 = otmClient.buildSearchUrl("scotland", 0.0, Set.of("Detached"), 500_000, 2, 1);
        assertFalse(urlPage1.contains("radius="), urlPage1);
        assertTrue(urlPage1.contains("/for-sale/houses/scotland/?page=2&max-price=500000&min-bedrooms=2"), urlPage1);

        String localUrl = otmClient.buildSearchUrl("ph15", 20.0, Set.of("Detached"), 500_000, 2, 0);
        assertTrue(localUrl.contains("?radius=20.0&max-price=500000&min-bedrooms=2"), localUrl);
    }

    @Test
    void wholeScotlandCoordinatorCoverageUserPreferencesAndScheduleConsolidation() {
        // 1. Coordinator allows standard user to submit Whole Scotland without 25 mi radius rejection
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        ScrapeJobCoordinator coordinator = new ScrapeJobCoordinator(null, stationService, om, false);
        CurrentUser stdUser = new CurrentUser("user-1", "u@example.com", "Buyer", "USER", "LOCAL_DEV");

        ScrapeJobCoordinator.SubmitOutcome outcome = coordinator.submitScrapeRequest(
            stdUser,
            new ScrapeJobCoordinator.ScrapeSubmitRequest("Whole Scotland", 40.0, "all", List.of("Detached", "Cottage"), 600_000, 2),
            false
        );
        assertTrue(outcome.accepted(), "Standard user should be allowed to queue Whole Scotland scrape");
        assertTrue(outcome.message().contains("Whole Scotland"), outcome.message());

        // Local sweep is covered by queued Whole Scotland sweep
        ScrapeJobCoordinator.CoverageCheckResult localCov = coordinator.checkCoverage(
            stdUser,
            new ScrapeJobCoordinator.ScrapeSubmitRequest("Glasgow Central", 15.0, "rightmove", List.of("Detached"), 500_000, 2)
        );
        assertTrue(localCov.covered(), "Local Glasgow sweep should be covered by Whole Scotland job");
        assertTrue(localCov.coveredByLabel().contains("Whole Scotland"), localCov.coveredByLabel());

        // Reverse: local-only coordinator must NOT cover Whole Scotland
        ScrapeJobCoordinator localOnlyCoord = new ScrapeJobCoordinator(null, stationService, om, false);
        localOnlyCoord.submitScrapeRequest(
            stdUser,
            new ScrapeJobCoordinator.ScrapeSubmitRequest("Glasgow Central", 20.0, "all", List.of(), 0, 0),
            false
        );
        ScrapeJobCoordinator.CoverageCheckResult wholeCov = localOnlyCoord.checkCoverage(
            stdUser,
            new ScrapeJobCoordinator.ScrapeSubmitRequest("Whole Scotland", 40.0, "all", List.of(), 0, 0)
        );
        assertFalse(wholeCov.covered(), "Local sweep must not cover Whole Scotland request");

        // 2. UserProfileService persists Whole Scotland for RURAL_QUIET and keeps Glasgow Central for COMMUTER
        UserProfileService profileService = new UserProfileService();
        UserProfileService.UserPreferencesDto ruralBlankSaved = profileService.savePreferences(
            "ws-rural-user",
            new UserProfileService.UserPreferencesDto(
                "", 15.0, 45, List.of("Train"), 1, "", 45, List.of("Train"),
                600_000, 2, List.of("Detached", "Cottage"), "all",
                false, false, null, 15, false, false, 0, List.of(), "light", true,
                "RURAL_QUIET", 0.0, false, false
            )
        );
        assertEquals("Whole Scotland", ruralBlankSaved.centerLocation());

        UserProfileService.UserPreferencesDto commuterBlankSaved = profileService.savePreferences(
            "ws-commuter-user",
            new UserProfileService.UserPreferencesDto(
                "", 15.0, 45, List.of("Train"), 2, "", 45, List.of("Train"),
                500_000, 2, List.of("Detached"), "rightmove",
                false, false, null, 15, false, false, 0, List.of(), "light", true,
                "COMMUTER", 0.0, false, false
            )
        );
        assertEquals("Glasgow Central", commuterBlankSaved.centerLocation());

        // 3. DailyScheduleConsolidator consolidates local sweeps into Whole Scotland (never vice versa)
        DailyScheduleConsolidator consolidator = new DailyScheduleConsolidator();
        List<DailyScheduleConsolidator.ConsolidatedSweep> sweeps = consolidator.consolidate(List.of(
            new DailyScheduleConsolidator.ScheduleSpec("user-local", "Glasgow Central", 55.8591, -4.2581, 20.0, "rightmove", List.of("Detached"), 450_000, 2),
            new DailyScheduleConsolidator.ScheduleSpec("user-scot", "Whole Scotland", 56.4907, -4.2026, 40.0, "onthemarket", List.of("Cottage", "Farmhouse"), 700_000, 1)
        ));
        assertEquals(1, sweeps.size(), "Whole Scotland should absorb local Glasgow sweep into 1 consolidated sweep");
        assertEquals("Whole Scotland", sweeps.get(0).centerLocation());
        assertEquals("all", sweeps.get(0).portalProvider());
        assertEquals(700_000, sweeps.get(0).maxPrice());
        assertEquals(1, sweeps.get(0).minBedrooms());
        assertEquals(2, sweeps.get(0).mergedScheduleCount());
    }

    @Test
    void ruralFastPathAndExpandedMetadataCacheSupportLargeWholeScotlandIndexes() {
        StationCommuteService stationService = new StationCommuteService(new OsmOverpassTransitClient(om), om);
        StationProfile dunblane = stationService.resolveStation("Dunblane");

        IndexedPropertyEntity entity = new IndexedPropertyEntity();
        entity.setListingId("RM-FAST-1");
        entity.setNearestStationName("Dunblane");
        entity.setDistanceToStationMiles(4.2);
        entity.setEstimatedDoorToCentralMins(75);
        entity.setLatitude(56.190);
        entity.setLongitude(-3.970);

        double[] glasgowCoords = stationService.resolveCenterCoordinates("Glasgow Central");
        StationCommuteService.TransitEvaluation fastEval = stationService.evaluateRuralFastPath(
            entity, dunblane, "Glasgow Central", glasgowCoords
        );
        assertEquals("Glasgow Central", fastEval.targetDestination());
        assertEquals("Train", fastEval.bestTransitMode());
        assertEquals("Dunblane", fastEval.transitStopName());
        assertEquals(4.2, fastEval.distanceToStationMiles(), 0.01);
        assertEquals(75, fastEval.doorToTargetMins());
        assertTrue(fastEval.distanceFromTargetMiles() > 20.0 && fastEval.distanceFromTargetMiles() < 35.0,
            "Expected realistic distance from Glasgow Central, got " + fastEval.distanceFromTargetMiles());
        assertTrue(fastEval.allOptions().isEmpty(), "Fast path should skip multi-modal option expansion");

        PropertyMetadataCache cache = new PropertyMetadataCache();
        ExtractedPropertyMetadata sample = new HeuristicMetadataExtractor().extract("3 bed cottage with 2 acres");
        for (int i = 0; i < 4_000; i++) {
            cache.put("RM-" + i, sample);
        }
        assertTrue(cache.size() >= 3_900, "Expanded metadata cache must retain >3,500 entries, got " + cache.size());
        assertNotNull(cache.get("RM-0"), "Earliest entry should still be retained without eviction at 4,000 items");
    }
}
